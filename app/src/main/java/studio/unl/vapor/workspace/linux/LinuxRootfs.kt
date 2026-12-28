// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File
import java.nio.file.Files
import java.util.Locale

/** 文件管理页的一行：类型、大小、修改时间都在 IO 线程预先算好，组合期不再碰磁盘。 */
data class LinuxFileEntry(
    val name: String,
    val guestPath: String,
    val isDirectory: Boolean,
    val isSymlink: Boolean,
    val isBrokenSymlink: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
)

/** 一次目录读取的结果。失败单独成态，权限不足或目录被删时不会再伪装成「空文件夹」。 */
sealed interface LinuxDirState {
    data object Loading : LinuxDirState
    data class Ready(val entries: List<LinuxFileEntry>) : LinuxDirState
    data class Failed(val reason: String) : LinuxDirState
}

/** 新建 / 重命名这类会改名的操作需要区分「重名」和「名称非法」，方便界面给出准确提示。 */
enum class LinuxFileOpResult { Ok, Exists, InvalidName, Failed }

/** 文本预览最多读取的字节数；超过部分截断并标记 truncated，避免大文件把内存吃满。 */
const val LINUX_PREVIEW_MAX_BYTES = 64 * 1024

/** 文件管理页的文本预览结果：可读文本 / 二进制文件 / 读取失败（带原因）。 */
sealed interface LinuxTextPreview {
    data class Text(val text: String, val truncated: Boolean) : LinuxTextPreview
    data object Binary : LinuxTextPreview
    data class Failed(val reason: String) : LinuxTextPreview
}

/**
 * Linux 沙盒 rootfs 的访客视图：路径一律用访客视角的绝对路径（如 `/root/workspace`）。
 *
 * 为什么不用 [File.getCanonicalFile]：rootfs 里既有 `bin -> usr/bin` 这样的相对软链，
 * 也有 `var/run -> /run` 这样的绝对软链；后者交给宿主机解析会指到 Android 自己的 `/run`。
 * 这里逐段解析软链，绝对软链重新锚定到 rootfs 根目录，同时限制跳转次数并禁止越出 rootfs。
 */
class LinuxRootfs(rootDir: File, mounts: Map<String, File> = emptyMap()) {
    val root: File = runCatching { rootDir.canonicalFile }.getOrDefault(rootDir.absoluteFile)

    /** 额外的宿主机挂载点：guest 路径前缀 → 宿主机目录（如 `/root/workspace` → 当前会话的沙盒工作区）。 */
    private val mountTable: List<Pair<String, File>> = mounts.mapNotNull { (guest, dir) ->
        val normalizedGuest = normalize(guest)
        if (normalizedGuest == "/") null else normalizedGuest to dir.absoluteFile
    }.sortedByDescending { it.first.length }

    /** 允许访问的宿主机根目录：沙盒 rootfs 本身 + 工作区挂载源目录。
     *  不做 canonicalFile：`/data/user/0` 与 `/data/data` 可能互为软链，和 resolve 出来的路径前缀保持同一写法。 */
    private val allowedRoots: List<File> = listOf(root) + mountTable.map { it.second.absoluteFile }

    private fun mountFor(normalizedPath: String): Pair<String, File>? =
        mountTable.firstOrNull { normalizedPath == it.first || normalizedPath.startsWith(it.first + "/") }

    /** 规范化访客路径：补前导 `/`，折叠空段、`.` 与 `..`（`..` 到根目录为止）。 */
    fun normalize(path: String): String {
        val parts = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(segment)
            }
        }
        return if (parts.isEmpty()) "/" else parts.joinToString(separator = "/", prefix = "/")
    }

    /** `/root/workspace` -> `/root`；根目录没有上一级，返回 null。 */
    fun parentOf(path: String): String? {
        val normalized = normalize(path)
        if (normalized == "/") return null
        val cut = normalized.lastIndexOf('/')
        return if (cut <= 0) "/" else normalized.substring(0, cut)
    }

    /** 把 [parent] 下的 [name] 拼成访客路径。 */
    fun join(parent: String, name: String): String {
        val base = normalize(parent)
        return if (base == "/") "/$name" else "$base/$name"
    }

    /** 找到 [path] 自身或最近一个存在的上级目录，用作初始目录或失效路径的回退。 */
    fun nearestExistingDirectory(path: String): String {
        var current = normalize(path)
        while (true) {
            if (resolve(current)?.isDirectory == true) return current
            current = parentOf(current) ?: return "/"
        }
    }

    /**
     * 把访客路径解析为 rootfs 内的真实 [File]，沿途跟随软链。
     * 路径不存在、软链成环、或解析结果越出 rootfs 时返回 null。
     */
    fun resolve(path: String): File? {
        val normalized = normalize(path)
        if (normalized == "/") return root
        val mount = mountFor(normalized)
        val start = mount?.second ?: root
        if (mount != null && !start.exists()) return null
        var current = start
        val pending = ArrayDeque<String>()
        val relative = if (mount != null) normalized.removePrefix(mount.first).trimStart('/') else normalized.trimStart('/')
        for (segment in relative.split('/')) {
            if (segment.isNotEmpty()) pending.addLast(segment)
        }
        var hops = 0
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            when (name) {
                ".", "" -> continue
                ".." -> {
                    current = current.parentFile?.takeIf { it.isInsideAllowed() } ?: start
                    continue
                }
            }
            val candidate = File(current, name)
            if (isSymlink(candidate)) {
                if (++hops > MAX_SYMLINK_HOPS) return null
                val target = runCatching { Files.readSymbolicLink(candidate.toPath()).toString() }.getOrNull()
                if (target.isNullOrEmpty()) return null
                if (target.startsWith("/")) current = root
                val parts = target.split('/').filter { it.isNotEmpty() }
                for (index in parts.indices.reversed()) pending.addFirst(parts[index])
            } else {
                if (!candidate.exists()) return null
                current = candidate
            }
        }
        return current.takeIf { it.isInsideAllowed() }
    }

    /** 读取目录：在 IO 线程调用，返回可直接渲染的快照。 */
    fun readDirectory(path: String): LinuxDirState = runCatching {
        val normalized = normalize(path)
        val dir = resolve(normalized) ?: return@runCatching LinuxDirState.Failed("目录不存在或无法访问")
        if (!dir.isDirectory) return@runCatching LinuxDirState.Failed("这不是文件夹")
        val children = dir.listFiles() ?: return@runCatching LinuxDirState.Failed("没有读取这个目录的权限")
        val entries = children
            .map { describe(it, normalized) }
            .sortedWith(compareBy<LinuxFileEntry> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
        LinuxDirState.Ready(entries)
    }.getOrElse { LinuxDirState.Failed("读取失败") }

    /**
     * 读取文本预览：最多读 [maxBytes] 字节；含 NUL 或大量控制字符的按二进制处理，
     * 交给界面决定是否按图片等其它方式展示。只在 IO 线程调用。
     */
    fun readTextPreview(path: String, maxBytes: Int = LINUX_PREVIEW_MAX_BYTES): LinuxTextPreview {
        val limit = maxBytes.coerceIn(1, 4 * 1024 * 1024)
        val file = resolve(path) ?: return LinuxTextPreview.Failed("文件不存在或无法访问")
        if (!file.isFile) return LinuxTextPreview.Failed("这不是文件")
        val total = runCatching { file.length() }.getOrDefault(0L)
        val bytes = runCatching {
            val size = if (total in 0..limit.toLong()) total.toInt() else limit
            val buffer = ByteArray(size)
            var read = 0
            file.inputStream().use { input ->
                while (read < size) {
                    val count = input.read(buffer, read, size - read)
                    if (count < 0) break
                    read += count
                }
            }
            if (read == buffer.size) buffer else buffer.copyOf(read)
        }.getOrElse { return LinuxTextPreview.Failed("读取失败") }
        val sampleSize = minOf(bytes.size, 8192)
        var control = 0
        for (index in 0 until sampleSize) {
            val value = bytes[index].toInt() and 0xFF
            if (value == 0) return LinuxTextPreview.Binary
            if (value < 0x20 && value != 0x09 && value != 0x0A && value != 0x0D && value != 0x0C) control++
        }
        if (sampleSize > 0 && control * 10 > sampleSize) return LinuxTextPreview.Binary
        return LinuxTextPreview.Text(
            text = String(bytes, Charsets.UTF_8),
            truncated = total > bytes.size.toLong(),
        )
    }

    /** 在目录下新建文件夹。 */
    fun createDirectory(parentPath: String, name: String): LinuxFileOpResult {
        if (!isValidLinuxName(name)) return LinuxFileOpResult.InvalidName
        val parent = resolve(parentPath)?.takeIf { it.isDirectory } ?: return LinuxFileOpResult.Failed
        val dir = File(parent, name)
        if (linuxEntryExists(dir)) return LinuxFileOpResult.Exists
        return if (runCatching { dir.mkdir() }.getOrDefault(false)) LinuxFileOpResult.Ok else LinuxFileOpResult.Failed
    }

    /** 重命名目录项本身（软链只改名链接，不跟随到目标）。 */
    fun rename(path: String, newName: String): LinuxFileOpResult {
        if (!isValidLinuxName(newName)) return LinuxFileOpResult.InvalidName
        val normalized = normalize(path)
        if (normalized == "/") return LinuxFileOpResult.Failed
        val source = resolveDirent(normalized) ?: return LinuxFileOpResult.Failed
        if (source.name == newName) return LinuxFileOpResult.Ok
        val parent = source.parentFile?.takeIf { it.isInsideAllowed() } ?: return LinuxFileOpResult.Failed
        val dest = File(parent, newName)
        if (linuxEntryExists(dest)) return LinuxFileOpResult.Exists
        return if (runCatching { source.renameTo(dest) }.getOrDefault(false)) LinuxFileOpResult.Ok else LinuxFileOpResult.Failed
    }

    /** 删除目录项；软链只删链接本身，真实目录递归删除时同样不跟随内部软链。 */
    fun delete(path: String): Boolean {
        val normalized = normalize(path)
        if (normalized == "/") return false
        val target = resolveDirent(normalized) ?: return false
        return deleteTree(target)
    }

    /** 在目录里为导入文件分配一个不冲突的文件名，返回目标文件；目录不可用时返回 null。 */
    fun allocateFile(parentPath: String, rawName: String): File? {
        val parent = resolve(parentPath)?.takeIf { it.isDirectory } ?: return null
        return uniqueLinuxChild(parent, sanitizeLinuxFileName(rawName))
    }

    /** 只解析到目录项本身，不跟随最后一段软链（重命名 / 删除软链时应操作链接本身）。 */
    private fun resolveDirent(path: String): File? {
        val normalized = normalize(path)
        if (normalized == "/") return root
        val mount = mountFor(normalized)
        if (mount != null && normalized == mount.first) {
            return mount.second.takeIf { linuxEntryExists(it) }
        }
        val parentPath = parentOf(normalized) ?: return null
        val name = normalized.substringAfterLast('/')
        if (!isValidLinuxName(name)) return null
        val parent = resolve(parentPath) ?: return null
        if (!parent.isDirectory) return null
        val child = File(parent, name)
        return child.takeIf { linuxEntryExists(it) }
    }

    private fun describe(child: File, parentPath: String): LinuxFileEntry {
        val path = join(parentPath, child.name)
        val link = isSymlink(child)
        // 不跟随最后一段软链时 child 是链接本身；挂载点（如 /root/workspace）要通过 resolve 映射到宿主工作区看真实属性。
        val target = if (link) resolve(path) else (resolve(path) ?: child)
        val isDir = target?.isDirectory == true
        return LinuxFileEntry(
            name = child.name,
            guestPath = path,
            isDirectory = isDir,
            isSymlink = link,
            isBrokenSymlink = link && target == null,
            sizeBytes = if (isDir || target == null) 0L else runCatching { target.length() }.getOrDefault(0L),
            lastModifiedMs = runCatching { target?.lastModified() ?: child.lastModified() }.getOrDefault(0L),
        )
    }

    private fun deleteTree(file: File): Boolean {
        if (isSymlink(file)) return runCatching { Files.deleteIfExists(file.toPath()) }.getOrDefault(false)
        if (file.isDirectory) {
            val children = file.listFiles().orEmpty()
            var allDeleted = true
            for (child in children) {
                if (!deleteTree(child)) allDeleted = false
            }
            if (!allDeleted) return false
        }
        return runCatching { Files.deleteIfExists(file.toPath()) }.getOrDefault(false)
    }

    private fun File.isInsideAllowed(): Boolean {
        val path = absolutePath
        return allowedRoots.any { base ->
            path == base.path || path.startsWith(base.path + File.separator)
        }
    }

    private companion object {
        const val MAX_SYMLINK_HOPS = 40
    }
}

internal fun isSymlink(file: File): Boolean =
    runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)

/** 存在性判断要连失效软链一起算：失效软链也是目录项，重名检查不能把它当成空位。 */
internal fun linuxEntryExists(file: File): Boolean = file.exists() || isSymlink(file)

internal fun isValidLinuxName(name: String): Boolean {
    if (name.isBlank() || name == "." || name == "..") return false
    if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
    return true
}

internal fun sanitizeLinuxFileName(raw: String): String {
    val cleaned = raw.map { ch ->
        if (ch == '/' || ch == '\\' || ch == '\u0000') '_' else ch
    }.joinToString("").trim()
    val safe = if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "imported_${System.currentTimeMillis()}" else cleaned
    return safe.take(120)
}

internal fun uniqueLinuxChild(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!linuxEntryExists(candidate)) return candidate
    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var index = 1
    while (linuxEntryExists(candidate)) {
        candidate = File(dir, "$base ($index)$ext")
        index++
    }
    return candidate
}