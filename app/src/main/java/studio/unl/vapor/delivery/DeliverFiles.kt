// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.delivery

import com.pencilcore.vapor.android.DeviceLogic
import com.pencilcore.vapor.core.ConversationScope
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.chat.DELIVERED_KIND_FILE
import studio.unl.vapor.chat.DELIVERED_KIND_IMAGE
import studio.unl.vapor.chat.DeliveredFile
import studio.unl.vapor.workspace.linux.LinuxRootfs
import studio.unl.vapor.workspace.linux.sanitizeLinuxFileName

internal const val DELIVER_FILES_TOOL_NAME = "deliver_files"

/** 一次调用最多交付的文件数。 */
internal const val DELIVER_FILES_MAX_PER_CALL = 10

/** 单个交付文件大小上限（超过的产物不让复制，避免把私有目录撑爆）。 */
internal const val DELIVER_FILE_MAX_BYTES = 100L * 1024 * 1024

/** Linux 沙盒里的默认工作目录（`env=linux` 的终端 cwd）；项目会话下绑定到项目文件夹。 */
internal const val LINUX_SANDBOX_WORK_DIR = "/root/workspace"

/** 交付文件的副本目录（files/delivered/<id>/<name>）；与 AttachmentStore.deliveredDir 保持一致。 */
internal const val DELIVERED_DIR_NAME = "delivered"

/** 可解码成位图、适合直接铺开预览的图片扩展名（svg 不算，走文件卡片）。 */
private val PREVIEWABLE_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif")

/**
 * 把模型给出的路径（相对 / Android 绝对 / Linux 沙盒访客路径）解析成真实可读文件。
 * - 相对路径依次在项目文件夹、Android 终端工作目录、Linux 沙盒工作区、应用 files 目录（含 "files/..." 这类提示词里的写法）下查找；
 * - 绝对路径先按 Android 真实路径判断，不存在再按 Linux 沙盒访客路径映射：
 *   /root/workspace 落到当前会话的沙盒工作区（项目会话是项目文件夹，普通会话是全局共用的沙盒工作区），其余路径经 [LinuxRootfs] 安全解析（软链不越出 rootfs）；
 * - 只接受普通文件，目录 / 不存在 / 不可读一律返回 null。
 */
internal fun resolveDeliverableSource(
    rawPath: String,
    projectDir: File?,
    terminalDir: File?,
    filesDir: File?,
    rootfs: File?,
    /** 当前会话 /root/workspace 对应的宿主机目录：项目会话是项目文件夹，普通会话是全局共用的沙盒工作区。 */
    linuxWorkspaceDir: File? = null,
): File? {
    val path = rawPath.trim().trim('"', '\'').removePrefix("file://").trim()
    if (path.isEmpty()) return null
    // 普通会话的 /root/workspace 通过 bind 挂到全局共用的沙盒工作区；项目会话直接用项目文件夹。
    val linuxWorkspace = linuxWorkspaceDir?.takeIf { it.isDirectory }
    if (path.startsWith("/")) {
        val direct = File(path)
        if (direct.isFile && direct.canRead()) return direct
        if (projectDir != null && (path == LINUX_SANDBOX_WORK_DIR || path.startsWith("$LINUX_SANDBOX_WORK_DIR/"))) {
            val rel = path.removePrefix(LINUX_SANDBOX_WORK_DIR).trimStart('/')
            val candidate = if (rel.isEmpty()) projectDir else File(projectDir, rel)
            if (candidate.isFile && candidate.canRead()) return candidate
        }
        if (rootfs != null && rootfs.isDirectory) {
            val mounts = if (projectDir == null && linuxWorkspace != null) {
                mapOf(LINUX_SANDBOX_WORK_DIR to linuxWorkspace)
            } else {
                emptyMap()
            }
            val guest = LinuxRootfs(rootfs, mounts = mounts).resolve(path) ?: return null
            if (guest.isFile && guest.canRead()) return guest
        }
        return null
    }
    val bases = buildList {
        projectDir?.let(::add)
        terminalDir?.let(::add)
        linuxWorkspace?.let(::add)
        filesDir?.let(::add)
        // 提示词里把项目文件夹写成 "files/projects/<id>/"（相对 data 目录），这里允许模型照抄。
        filesDir?.parentFile?.let(::add)
        if (rootfs != null && rootfs.isDirectory) {
            add(when {
                projectDir != null -> projectDir
                linuxWorkspace != null -> linuxWorkspace
                else -> File(rootfs, "root/workspace")
            })
        }
    }
    for (base in bases) {
        val candidate = File(base, path)
        if (candidate.isFile && candidate.canRead()) return candidate
    }
    return null
}

/** 按扩展名猜 MIME；未知类型回退 application/octet-stream。 */
internal fun deliverMimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "bmp" -> "image/bmp"
    "heic", "heif" -> "image/heic"
    "svg" -> "image/svg+xml"
    "pdf" -> "application/pdf"
    "doc" -> "application/msword"
    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "xls" -> "application/vnd.ms-excel"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "ppt" -> "application/vnd.ms-powerpoint"
    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "txt", "log" -> "text/plain"
    "md", "markdown" -> "text/markdown"
    "csv" -> "text/csv"
    "tsv" -> "text/tab-separated-values"
    "json" -> "application/json"
    "xml" -> "application/xml"
    "html", "htm" -> "text/html"
    "css" -> "text/css"
    "js", "mjs", "cjs", "ts", "tsx", "jsx" -> "text/javascript"
    "kt", "java", "py", "c", "cpp", "h", "sh" -> "text/plain"
    "yaml", "yml" -> "application/yaml"
    "zip" -> "application/zip"
    "rar" -> "application/vnd.rar"
    "7z" -> "application/x-7z-compressed"
    "tar" -> "application/x-tar"
    "gz" -> "application/gzip"
    "apk" -> "application/vnd.android.package-archive"
    "mp3" -> "audio/mpeg"
    "wav" -> "audio/wav"
    "m4a" -> "audio/mp4"
    "ogg" -> "audio/ogg"
    "mp4" -> "video/mp4"
    "webm" -> "video/webm"
    "mov" -> "video/quicktime"
    "mkv" -> "video/x-matroska"
    else -> "application/octet-stream"
}

internal fun isDeliverableImage(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in PREVIEWABLE_IMAGE_EXTS

/** 交付副本在 files/delivered/<id>/ 下的文件名：去掉路径分隔符与控制字符，限制长度。 */
internal fun sanitizeDeliveredName(raw: String): String = sanitizeLinuxFileName(raw)

// ---------------------------------------------------------------- 参数与结果 JSON

/**
 * 参数归一化：兼容模型常见的几种写法——`paths` 数组、单个 `path` / `file` / `file_path` 字符串、
 * `files` 数组（字符串或 {path} 对象），统一整理成 `{"paths": [...]}`。
 */
internal fun normalizeDeliverArguments(raw: JsonElement): JsonObject {
    val obj = raw as? JsonObject ?: return JsonObject(emptyMap())
    val paths = obj["paths"]
    if (paths != null) {
        if (paths is JsonPrimitive) {
            val single = paths.contentOrNull?.trim().orEmpty()
            return if (single.isNotEmpty()) buildJsonObject { put("paths", buildJsonArray { add(JsonPrimitive(single)) }) } else obj
        }
        return obj
    }
    val single = listOf("path", "file", "file_path").firstNotNullOfOrNull { key ->
        (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
    if (single != null) {
        return buildJsonObject { put("paths", buildJsonArray { add(JsonPrimitive(single)) }) }
    }
    val files = obj["files"] as? JsonArray ?: return obj
    val collected = buildList {
        files.forEach { element ->
            when (element) {
                is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                is JsonObject -> (element["path"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                else -> Unit
            }
        }
    }
    return buildJsonObject { put("paths", buildJsonArray { collected.forEach { add(JsonPrimitive(it)) } }) }
}

/** 从（已归一化的）参数里取出要交付的路径列表：去空、去重、保持原顺序。 */
internal fun parseDeliverPaths(params: JsonElement): List<String> {
    val rawList = when (val paths = (params as? JsonObject)?.get("paths")) {
        is JsonArray -> paths.mapNotNull { element ->
            when (element) {
                is JsonPrimitive -> element.contentOrNull
                is JsonObject -> (element["path"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }
        }
        is JsonPrimitive -> listOf(paths.contentOrNull ?: "")
        else -> emptyList()
    }
    return rawList.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

/** 工具结果 details：把交付成功的文件写进 `deliveredFiles`，ChatViewModel 据此挂到消息上展示。 */
internal fun deliveredFilesDetails(delivered: List<DeliveredFile>): JsonObject? {
    if (delivered.isEmpty()) return null
    return buildJsonObject {
        put("deliveredFiles", buildJsonArray {
            delivered.forEach { file ->
                add(
                    buildJsonObject {
                        put("id", file.id)
                        put("kind", file.kind)
                        put("name", file.name)
                        put("mimeType", file.mimeType)
                        put("sizeBytes", file.sizeBytes)
                        put("localPath", file.localPath)
                        put("sourcePath", file.sourcePath)
                        put("width", file.width)
                        put("height", file.height)
                    },
                )
            }
        })
    }
}

/** 反向解析 [deliveredFilesDetails] 的结果（兼容缺字段的旧数据）。 */
internal fun parseDeliveredFilesDetails(details: JsonElement?): List<DeliveredFile> {
    val array = (details as? JsonObject)?.get("deliveredFiles") as? JsonArray ?: return emptyList()
    return array.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        fun str(key: String): String? = (obj[key] as? JsonPrimitive)?.contentOrNull
        val id = str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val name = str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val localPath = str("localPath")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        DeliveredFile(
            id = id,
            kind = str("kind")?.takeIf { it == DELIVERED_KIND_IMAGE } ?: DELIVERED_KIND_FILE,
            name = name,
            mimeType = str("mimeType")?.takeIf { it.isNotBlank() } ?: deliverMimeFor(name),
            sizeBytes = (obj["sizeBytes"] as? JsonPrimitive)?.longOrNull ?: 0L,
            localPath = localPath,
            sourcePath = str("sourcePath").orEmpty(),
            width = (obj["width"] as? JsonPrimitive)?.intOrNull ?: 0,
            height = (obj["height"] as? JsonPrimitive)?.intOrNull ?: 0,
        )
    }
}

/** 当前工具运行所在会话的 id（由 AgentLoop 的 [ConversationScope] 提供）。 */
internal suspend fun currentDeliverConversationId(): String =
    coroutineContext[ConversationScope]?.conversationId.orEmpty()

// ---------------------------------------------------------------- 特权 shell 兜底

/**
 * 应用进程读不到、但可以交给特权 shell（Shizuku / Root）代拷的绝对路径；不适合代拷时返回 null。
 * - 只处理 Android 侧绝对路径（/sdcard、/storage、/data/local/tmp 等）；
 * - Linux 沙盒访客路径（/root/workspace、/home、/tmp 等）交给 rootfs 映射，不走 shell；
 * - 相对路径由项目 / 终端目录解析，也不代拷。
 */
internal fun deliverableStagePath(rawPath: String): String? {
    val path = rawPath.trim().trim('"', '\'').removePrefix("file://").trim()
    if (!path.startsWith("/") || path == "/") return null
    if (path == LINUX_SANDBOX_WORK_DIR || path.startsWith("$LINUX_SANDBOX_WORK_DIR/")) return null
    val sandboxOnly = listOf("/root", "/home", "/tmp", "/var", "/usr", "/bin", "/sbin", "/lib", "/lib64", "/opt", "/etc", "/proc", "/sys", "/dev")
    if (sandboxOnly.any { path == it || path.startsWith("$it/") }) return null
    return path
}

/** 让特权 shell 把 [source] 复制到应用私有暂存路径 [dest]，并尽量放开读权限。 */
internal fun buildPrivilegedStageCommand(source: String, dest: String): String {
    val parent = dest.substringBeforeLast('/', "")
    return buildString {
        if (parent.isNotEmpty()) append("mkdir -p ${DeviceLogic.shellQuote(parent)} && ")
        append("cp ${DeviceLogic.shellQuote(source)} ${DeviceLogic.shellQuote(dest)}")
        append(" && chmod 644 ${DeviceLogic.shellQuote(dest)} 2>/dev/null")
    }
}

/**
 * 交付失败时给模型看的说明：区分「不存在」与「存在但应用进程读不到」，并给出可执行的下一步，
 * 不再只回一句 file not found or not readable 让模型反复重试同一路径。
 */
internal fun deliverFailureMessage(
    rawPath: String,
    terminalDir: File?,
    privilegedCopyError: String? = null,
): String {
    val raw = rawPath.trim()
    if (raw.endsWith("/")) return "$raw: that is a directory; pass individual files (or archive the folder first)"
    val path = raw.trim('"', '\'').removePrefix("file://").trim()
    if (!path.startsWith("/")) {
        return "$raw: file not found or not readable (relative paths resolve in the project folder / terminal working directory — " +
            "save the file there or pass a path that exists)"
    }
    val workDir = terminalDir?.absolutePath?.takeIf { it.isNotBlank() }
    val copyHint = if (workDir != null) {
        "用 shell 把它复制到终端工作目录后再交付（cp ${DeviceLogic.shellQuote(path)} ${DeviceLogic.shellQuote("$workDir/")}，然后把副本路径传给 deliver_files）"
    } else {
        "用 shell 把它复制到终端工作目录后再交付"
    }
    return buildString {
        append("$raw: file not found or not readable — Vapor 应用进程读不到这个路径（Android 上 /sdcard 需要开启「所有文件访问」才可读，chmod 在共享存储上不生效）")
        if (!privilegedCopyError.isNullOrBlank()) {
            append("；特权 shell 兜底复制也失败（${privilegedCopyError.trim().take(120)}）")
        }
        append("。请先确认文件存在：$copyHint；或在系统设置给 Vapor 开启「所有文件访问」")
    }
}