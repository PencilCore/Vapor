// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import studio.unl.vapor.voice.sha256Hex

internal class LinuxDownloadException(message: String) : IOException(message)

/**
 * Ubuntu Base 根文件系统的断点续传下载器：
 * - 暂存文件 `*.part` 持久保留，暂停 / 网络中断 / 进程被杀后，下次从已有字节数发 `Range: bytes=N-` 续传；
 * - 服务器返回 206 就追加，返回 200（不支持 Range）就从头覆盖；
 * - 一条线路失败自动换下一个镜像，镜像间共享同一个 `.part`；
 * - 下载完成按固定的字节数与 SHA-256 校验，不一致则丢弃重下。
 */
class LinuxRootfsDownloader(
    private val client: OkHttpClient = defaultClient(),
) {
    suspend fun download(
        mirrors: List<LinuxMirror>,
        part: File,
        onProgress: suspend (downloadedBytes: Long, speedBytesPerSec: Long, resumedFrom: Long, mirror: LinuxMirror) -> Unit,
    ): LinuxMirror = withContext(Dispatchers.IO) {
        require(mirrors.isNotEmpty()) { "没有可用的镜像源" }
        part.parentFile?.mkdirs()
        var existing = if (part.isFile) part.length() else 0L
        if (existing >= LinuxSandboxSpec.BASE_BYTES) {
            if (existing == LinuxSandboxSpec.BASE_BYTES && sha256Hex(part) == LinuxSandboxSpec.BASE_SHA256) {
                return@withContext mirrors.first()
            }
            part.delete()
            existing = 0L
        }
        val failures = mutableListOf<String>()
        for (mirror in mirrors) {
            for (attempt in 0 until MAX_ATTEMPTS_PER_MIRROR) {
                coroutineContext.ensureActive()
                val start = if (part.isFile) part.length() else 0L
                if (start == LinuxSandboxSpec.BASE_BYTES) {
                    if (sha256Hex(part) == LinuxSandboxSpec.BASE_SHA256) return@withContext mirror
                    part.delete()
                }
                try {
                    downloadOnce(mirror, part, onProgress)
                    coroutineContext.ensureActive()
                    val length = if (part.isFile) part.length() else 0L
                    if (length != LinuxSandboxSpec.BASE_BYTES) {
                        throw IOException("文件大小不符（$length / ${LinuxSandboxSpec.BASE_BYTES}）")
                    }
                    if (sha256Hex(part) != LinuxSandboxSpec.BASE_SHA256) {
                        part.delete()
                        throw IOException("SHA-256 校验失败")
                    }
                    return@withContext mirror
                } catch (e: CancellationException) {
                    // 暂停 / 取消：保留 .part，下次从断点继续。
                    throw e
                } catch (e: Exception) {
                    // 已写入的字节留在 .part 里；换线路或重试都从断点继续。
                    val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    failures += "${mirror.name}: $detail"
                    // 暂停/取消时 call.cancel() 会让阻塞读取抛 IOException，这里立刻把取消继续向上传播。
                    coroutineContext.ensureActive()
                }
            }
        }
        val tail = failures.takeLast(3).joinToString("；")
        throw LinuxDownloadException(if (tail.isBlank()) "下载失败" else "下载失败（$tail）")
    }

    private suspend fun downloadOnce(
        mirror: LinuxMirror,
        part: File,
        onProgress: suspend (downloadedBytes: Long, speedBytesPerSec: Long, resumedFrom: Long, mirror: LinuxMirror) -> Unit,
    ) {
        var existing = if (part.isFile) part.length() else 0L
        if (existing > LinuxSandboxSpec.BASE_BYTES) {
            part.delete()
            existing = 0L
        }
        val builder = Request.Builder()
            .url(mirror.baseFileUrl)
            .header("User-Agent", "Vapor-Android")
            .header("Accept-Encoding", "identity")
            .get()
        if (existing > 0L) builder.header("Range", "bytes=$existing-")
        val call = client.newCall(builder.build())
        // 协程取消时同步取消底层 HTTP 调用，避免暂停要等 readTimeout 才生效。
        val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause -> if (cause is CancellationException) call.cancel() }
        try {
            call.execute().use { response ->
                when (response.code) {
                    416 -> {
                        val length = if (part.isFile) part.length() else 0L
                        if (length == LinuxSandboxSpec.BASE_BYTES && sha256Hex(part) == LinuxSandboxSpec.BASE_SHA256) return
                        part.delete()
                        throw IOException("续传位置无效（HTTP 416）")
                    }
                    206 -> {
                        val contentRange = response.header("Content-Range").orEmpty()
                        if (existing <= 0L || !contentRange.startsWith("bytes $existing-")) {
                            throw IOException("续传响应不匹配（${contentRange.ifBlank { "无 Content-Range" }}）")
                        }
                    }
                    200 -> {
                        // 服务器忽略了 Range：从 0 覆盖。
                        existing = 0L
                    }
                    else -> throw IOException("HTTP ${response.code}")
                }
                val append = response.code == 206 && existing > 0L
                val resumedFrom = if (append) existing else 0L
                if (!append && part.exists()) part.delete()
                var downloaded = if (append) existing else 0L
                var speed = 0L
                var windowTime = System.currentTimeMillis()
                var windowBytes = downloaded
                var lastReport = 0L
                response.body.byteStream().use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            if (call.isCanceled()) throw IOException("已取消")
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded > LinuxSandboxSpec.BASE_BYTES) {
                                throw IOException("响应超出预期大小")
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= PROGRESS_INTERVAL_MS) {
                                val elapsed = now - windowTime
                                if (elapsed >= 200L) {
                                    val instant = ((downloaded - windowBytes) * 1000L / elapsed).coerceAtLeast(0L)
                                    speed = if (speed <= 0L) instant else (speed * 2 + instant) / 3
                                    windowTime = now
                                    windowBytes = downloaded
                                }
                                lastReport = now
                                onProgress(downloaded, speed, resumedFrom, mirror)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, speed, resumedFrom, mirror)
                if (downloaded < LinuxSandboxSpec.BASE_BYTES) {
                    throw IOException("连接提前断开（已保存 $downloaded 字节，可断点续传）")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } finally {
            cancelHook?.dispose()
        }
    }

    companion object {
        private const val PROGRESS_INTERVAL_MS = 150L
        private const val MAX_ATTEMPTS_PER_MIRROR = 2

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }
}
