// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.delivery

import android.content.Context
import android.graphics.BitmapFactory
import com.pencilcore.vapor.android.RootAccess
import com.pencilcore.vapor.android.RootState
import com.pencilcore.vapor.android.ShellRunner
import com.pencilcore.vapor.android.ShellTier
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import studio.unl.vapor.chat.DELIVERED_KIND_FILE
import studio.unl.vapor.chat.DELIVERED_KIND_IMAGE
import studio.unl.vapor.chat.DeliveredFile
import studio.unl.vapor.chat.AttachmentStore
import studio.unl.vapor.chat.formatAttachmentSize

/**
 * deliver_files：把模型产出的文件 / 图片发给用户（像聊天应用一样在聊天里直接出现图片预览和文件卡片）。
 *
 * 模型只负责给路径，工具把这些文件复制到应用私有交付目录 files/delivered/<id>/<name>，
 * 并把交付结果写进结果的 details.deliveredFiles；ChatViewModel 收到 ToolResultMessage 后
 * 把 details 解析成 [DeliveredFile] 挂到助手消息上，聊天里即可查看、打开、分享。
 *
 * 路径解析支持：相对路径（项目文件夹 → Android 终端工作目录 → Linux 沙盒工作区 → files 目录）、
 * Android 绝对路径、Linux 沙盒访客路径（/root/workspace 映射到当前会话的沙盒工作区，其余经 rootfs 解析）。
 */
internal class DeliverFilesTool(
    private val context: Context,
    /** 当前会话所属项目的文件夹（非项目会话返回 null）。 */
    private val projectDirResolver: (String) -> File?,
    /** 当前会话 Android 终端的工作目录。 */
    private val terminalDirResolver: (String) -> File?,
    /** 当前会话 Linux 沙盒 /root/workspace 对应的宿主机目录（项目文件夹或全局共用工作区）。 */
    private val linuxWorkspaceDirResolver: (String) -> File?,
    /** Linux 沙盒 rootfs 目录；未安装 / 未就绪时返回 null。 */
    private val rootfsDirProvider: () -> File?,
) {
    val tool: AgentTool = AgentTool(
        name = DELIVER_FILES_TOOL_NAME,
        description =
            "Send files or images you have produced to the user. Each file is shown in the chat as an image preview " +
                "or a file card that the user can open, share or save — like an attachment in a chat app.\n" +
                "Call this whenever a task produces files for the user (documents, reports, slides, spreadsheets, images, " +
                "charts, exports, archives, code files) and they actually exist on disk. Pass every file in one call when possible " +
                "(at most $DELIVER_FILES_MAX_PER_CALL per call).\n" +
                "Paths can be relative (to the project folder or the terminal working directory), absolute Android paths, " +
                "or Linux sandbox paths such as /root/workspace/report.docx (only when the Linux sandbox is available).\n" +
                "On Android the app process can read /sdcard only when Vapor has All-files access; the tool tries to copy " +
                "unreadable absolute paths through the privileged shell, and if that fails, save or copy the file into the " +
                "project folder or the terminal working directory first.\n" +
                "Do not just write the path in plain text: call this tool so the user actually receives the files. " +
                "Do not use it for directories, temp files, or files the user did not ask to receive.",
        label = "发送文件",
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("paths", buildJsonObject {
                    put("type", "array")
                    put(
                        "description",
                        "Paths of the files to send to the user. Relative paths resolve in the project folder / " +
                            "terminal working directory; absolute Android paths are accepted, and Linux sandbox paths " +
                            "(/root/workspace/...) only when the Linux sandbox is available.",
                    )
                    put("items", buildJsonObject { put("type", "string") })
                })
            })
            put("required", buildJsonArray { add(JsonPrimitive("paths")) })
        },
        prepareArguments = ::normalizeDeliverArguments,
    ) { _, params, _, _ ->
        withContext(Dispatchers.IO) { execute(params) }
    }

    private suspend fun execute(params: JsonElement): AgentToolResult<Any?> {
        val rawPaths = parseDeliverPaths(params)
        if (rawPaths.isEmpty()) {
            return errorResult("No file path given. Call deliver_files with paths: [\"...\"] — one or more files to send to the user.")
        }
        if (rawPaths.size > DELIVER_FILES_MAX_PER_CALL) {
            return errorResult(
                "Too many files in one call (${rawPaths.size}). Pass at most $DELIVER_FILES_MAX_PER_CALL files per call; " +
                    "call deliver_files again for the rest.",
            )
        }
        val convId = currentDeliverConversationId()
        val projectDir = runCatching { projectDirResolver(convId) }.getOrNull()
        val terminalDir = runCatching { terminalDirResolver(convId) }.getOrNull()
        val linuxWorkspaceDir = runCatching { linuxWorkspaceDirResolver(convId) }.getOrNull()
        val rootfs = runCatching { rootfsDirProvider() }.getOrNull()
        val delivered = mutableListOf<DeliveredFile>()
        val failures = mutableListOf<String>()
        var totalBytes = 0L
        for (raw in rawPaths) {
            var staged: File? = null
            try {
                var source = resolveDeliverableSource(raw, projectDir, terminalDir, context.filesDir, rootfs, linuxWorkspaceDir)
                if (source == null) {
                    // 应用进程读不到（没开「所有文件访问」/ root 写入的 600 文件）：
                    // 让 Shizuku / Root 代拷到应用可读的暂存目录再交付。
                    val (stagedCopy, stageError) = stageViaPrivilegedShell(raw)
                    if (stagedCopy == null) {
                        failures += deliverFailureMessage(raw, terminalDir, stageError)
                        continue
                    }
                    staged = stagedCopy
                    source = stagedCopy
                }
                val sourceFile = source ?: continue
                val size = sourceFile.length()
                if (size > DELIVER_FILE_MAX_BYTES) {
                    failures += "$raw: too large (${formatAttachmentSize(size)} > ${formatAttachmentSize(DELIVER_FILE_MAX_BYTES)})"
                    continue
                }
                if (totalBytes + size > DELIVER_FILE_MAX_BYTES * 2) {
                    failures += "$raw: skipped (total size of one deliver_files call is capped at ${formatAttachmentSize(DELIVER_FILE_MAX_BYTES * 2)})"
                    continue
                }
                val copied = runCatching { copyDeliveredFile(sourceFile) }.getOrNull()
                if (copied == null) {
                    failures += "$raw: could not be copied (read error or storage full)"
                    continue
                }
                totalBytes += copied.sizeBytes
                delivered += copied
            } finally {
                staged?.parentFile?.let { dir -> runCatching { dir.deleteRecursively() } }
            }
        }
        val details = deliveredFilesDetails(delivered)
        val text = buildString {
            if (delivered.isNotEmpty()) {
                val noun = if (delivered.size == 1) "file" else "files"
                appendLine(
                    "Delivered ${delivered.size} $noun to the user — ${if (delivered.size == 1) "it is" else "they are"} now shown " +
                        "in the chat as ${if (delivered.size == 1) "a card" else "cards"} the user can open, share or save:",
                )
                delivered.forEach { file ->
                    val kindLabel = if (file.kind == DELIVERED_KIND_IMAGE) "image" else "file"
                    val dims = if (file.width > 0 && file.height > 0) ", ${file.width}x${file.height}" else ""
                    appendLine("- ${file.name} ($kindLabel$dims, ${formatAttachmentSize(file.sizeBytes)})")
                }
                append("In your reply, briefly tell the user the file is ready and what it is. Do not paste local paths.")
            }
            if (failures.isNotEmpty()) {
                if (delivered.isNotEmpty()) appendLine()
                appendLine("Not delivered:")
                failures.forEach { appendLine("- $it") }
                append(
                    "Check the path (or archive directories) and call deliver_files again if these files are needed. " +
                        "If the same path has already failed more than once, do not keep retrying it — fix the location first " +
                        "(copy the file into the project folder or terminal working directory) or tell the user where the file is saved.",
                )
            }
        }
        return AgentToolResult<Any?>(
            content = listOf(TextContent(text.trim())),
            details = details,
            isError = delivered.isEmpty(),
        )
    }

    /** 应用进程读不到绝对路径时，用 Shizuku / Root 把文件复制到应用可读的暂存目录；返回 (暂存文件, 失败原因)。 */
    private suspend fun stageViaPrivilegedShell(raw: String): Pair<File?, String?> {
        val sourcePath = deliverableStagePath(raw) ?: return null to null
        val name = sanitizeDeliveredName(sourcePath.substringAfterLast('/'))
        val stageRoot: File? = context.externalCacheDir ?: context.cacheDir
        if (stageRoot == null) return null to "应用没有可用的暂存目录"
        val stageDir = File(stageRoot, "deliver_stage/${UUID.randomUUID().toString().take(8)}")
        val dest = File(stageDir, name)
        val command = buildPrivilegedStageCommand(sourcePath, dest.absolutePath)
        val outcome = runCatching {
            val preferred = if (RootAccess.cachedState() == RootState.GRANTED) ShellTier.ROOT else null
            ShellRunner.exec(context, command, preferred = preferred, timeoutMs = 20_000L)
        }.getOrNull()
        if (dest.isFile && dest.canRead() && dest.length() > 0L) return dest to null
        val reason = outcome?.let { out ->
            out.error?.takeIf { it.isNotBlank() }
                ?: out.text.takeIf { it.isNotBlank() }
                ?: "退出码 ${out.exitCode}"
        } ?: "特权 shell 调用失败"
        return null to reason
    }

    private fun copyDeliveredFile(source: File): DeliveredFile {
        val name = sanitizeDeliveredName(source.name)
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val destDir = File(AttachmentStore.deliveredDir(context), id)
        if (!destDir.mkdirs() && !destDir.isDirectory) error("cannot create delivery directory")
        val dest = File(destDir, name)
        try {
            source.copyTo(dest, overwrite = true)
        } catch (error: Exception) {
            runCatching { destDir.deleteRecursively() }
            throw error
        }
        val mimeType = deliverMimeFor(name)
        val isImage = isDeliverableImage(name)
        val (width, height) = if (isImage) imageDimensions(dest) else 0 to 0
        return DeliveredFile(
            id = id,
            kind = if (isImage) DELIVERED_KIND_IMAGE else DELIVERED_KIND_FILE,
            name = name,
            mimeType = mimeType,
            sizeBytes = dest.length(),
            localPath = dest.absolutePath,
            sourcePath = source.absolutePath,
            width = width,
            height = height,
        )
    }

    private fun imageDimensions(file: File): Pair<Int, Int> {
        return runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, options)
            val w = options.outWidth.coerceAtLeast(0)
            val h = options.outHeight.coerceAtLeast(0)
            w to h
        }.getOrDefault(0 to 0)
    }

    private fun errorResult(text: String): AgentToolResult<Any?> =
        AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true)
}