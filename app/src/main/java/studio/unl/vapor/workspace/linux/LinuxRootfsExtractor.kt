// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

internal class LinuxExtractException(message: String) : IOException(message)

/**
 * Ubuntu Base `.tar.gz` 的 rootfs 解压器（纯 Kotlin，不依赖系统 tar / root）。
 *
 * 安全约束：归档路径不得是绝对路径或包含 `..`；文件先落盘、符号链接和硬链接最后创建，
 * 避免后续条目借链接写到 rootfs 之外；设备节点与 FIFO 直接跳过（由 proot 的 `/dev` 绑定提供）。
 */
object LinuxRootfsExtractor {
    private const val MAX_EXPANDED_BYTES = 3L * 1024 * 1024 * 1024
    private const val MAX_ENTRIES = 200_000

    suspend fun extract(
        archive: File,
        destination: File,
        onProgress: suspend (entries: Int, bytes: Long, currentPath: String) -> Unit = { _, _, _ -> },
    ): Unit = withContext(Dispatchers.IO) {
        if (!destination.mkdirs() && !destination.isDirectory) {
            throw LinuxExtractException("无法创建 rootfs 目录")
        }
        val root = destination.canonicalFile
        val rootPath = root.toPath()
        val pendingLinks = mutableListOf<Triple<File, String, Boolean>>()
        var totalBytes = 0L
        var entries = 0
        var lastReport = 0L
        val copyBuffer = ByteArray(128 * 1024)
        var lastSpaceCheck = 0L
        archive.inputStream().buffered().use { raw ->
            GZIPInputStream(raw, 128 * 1024).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val entry = tar.nextEntry ?: break
                        entries++
                        if (entries > MAX_ENTRIES) throw LinuxExtractException("归档条目过多")
                        val relative = normalizedArchivePath(entry.name) ?: continue
                        val target = safePath(root, rootPath, relative)
                        if (entry.size < 0 || entry.size > MAX_EXPANDED_BYTES - totalBytes) {
                            throw LinuxExtractException("归档展开大小超限")
                        }
                        totalBytes += entry.size
                        when {
                            entry.isDirectory -> {
                                if (!target.isDirectory && !target.mkdirs()) {
                                    if (!target.isDirectory) throw LinuxExtractException("无法创建目录：$relative")
                                }
                            }
                            entry.isSymbolicLink || entry.isLink -> {
                                pendingLinks += Triple(target, entry.linkName, entry.isLink)
                            }
                            entry.isFile -> {
                                val parent = target.parentFile
                                if (parent != null && !parent.isDirectory && !parent.mkdirs()) {
                                    if (!parent.isDirectory) throw LinuxExtractException("无法创建目录：$relative")
                                }
                                if (entries - lastSpaceCheck >= 128) {
                                    lastSpaceCheck = entries.toLong()
                                    val available = root.usableSpace
                                    if (available > 0L && entry.size + 32L * 1024 * 1024 > available) {
                                        throw LinuxExtractException("存储空间不足，无法解压 rootfs")
                                    }
                                }
                                if (Files.isSymbolicLink(target.toPath())) Files.delete(target.toPath())
                                target.outputStream().use { output ->
                                    var remaining = entry.size
                                    while (remaining > 0) {
                                        coroutineContext.ensureActive()
                                        val read = tar.read(copyBuffer, 0, minOf(copyBuffer.size.toLong(), remaining).toInt())
                                        if (read < 0) throw LinuxExtractException("归档内容不完整")
                                        output.write(copyBuffer, 0, read)
                                        remaining -= read
                                    }
                                }
                                target.setReadable(true, true)
                                target.setWritable(true, true)
                                if (entry.mode and 0b001001001 != 0) target.setExecutable(true, false)
                            }
                            entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO -> Unit
                            else -> throw LinuxExtractException("不支持的归档条目：$relative")
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 150L) {
                            lastReport = now
                            onProgress(entries, totalBytes, relative)
                        }
                    }
                }
            }
        }
        // 硬链接最后解析：目标文件必须在 rootfs 内且不是符号链接。
        val pendingHardlinks = pendingLinks.filter { it.third }.toMutableList()
        while (pendingHardlinks.isNotEmpty()) {
            coroutineContext.ensureActive()
            var resolved = false
            val iterator = pendingHardlinks.iterator()
            while (iterator.hasNext()) {
                val (target, linkName) = iterator.next()
                val relative = normalizedArchivePath(linkName) ?: continue
                val source = safePath(root, rootPath, relative)
                if (!source.isFile || Files.isSymbolicLink(source.toPath())) continue
                val parent = target.parentFile
                if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                    throw LinuxExtractException("无法创建目录")
                }
                Files.deleteIfExists(target.toPath())
                // Android 的应用数据目录受 SELinux 限制，可能拒绝 link(2)；此时退化为复制，
                // 保持内容与可执行位一致即可（归档里只有 perl / gunzip 等极少数硬链接）。
                val linked = runCatching { Files.createLink(target.toPath(), source.toPath()) }.isSuccess
                if (!linked) {
                    Files.copy(
                        source.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                    target.setReadable(true, true)
                    target.setWritable(true, true)
                    if (source.canExecute()) target.setExecutable(true, false)
                }
                iterator.remove()
                resolved = true
            }
            if (!resolved) throw LinuxExtractException("归档硬链接目标不存在或形成循环")
        }
        // 符号链接最后落盘，并校验链接目标不越出 rootfs。
        for ((target, linkName) in pendingLinks.filterNot { it.third }) {
            coroutineContext.ensureActive()
            if (linkName.isEmpty() || '\u0000' in linkName) throw LinuxExtractException("归档链接无效")
            val source = if (linkName.startsWith('/')) {
                File(root, linkName.removePrefix("/"))
            } else {
                File(target.parentFile, linkName)
            }
            val normalized = source.toPath().normalize()
            if (!normalized.startsWith(rootPath)) throw LinuxExtractException("归档链接越界：$linkName")
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw LinuxExtractException("无法创建目录")
            }
            Files.deleteIfExists(target.toPath())
            // parent 理论上不会为 null（target 必在 root 下且非 root 本身）；退回 root 只为消除可空平台类型。
            val linkParentPath = (parent ?: root).toPath()
            Files.createSymbolicLink(target.toPath(), linkParentPath.relativize(normalized))
        }
        onProgress(entries, totalBytes, "")
    }

    private fun normalizedArchivePath(raw: String): String? {
        if (raw.isEmpty()) return null
        val cleaned = raw.removePrefix("./")
        if (cleaned.startsWith('/') || '\u0000' in cleaned) throw LinuxExtractException("归档路径无效：$raw")
        val segments = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) throw LinuxExtractException("归档路径越界：$raw")
        return segments.joinToString("/").takeIf { it.isNotEmpty() }
    }

    private fun safePath(root: File, rootPath: java.nio.file.Path, relative: String): File {
        val path = File(root, relative).canonicalFile
        if (path == root || !path.toPath().startsWith(rootPath)) {
            throw LinuxExtractException("归档路径越界：$relative")
        }
        return path
    }

    @Suppress("unused")
    private fun existsNoFollow(file: File): Boolean = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
}
