// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** 单个镜像源的延迟探测结果；[latencyMs] 为 null 表示不可达。 */
data class LinuxMirrorProbe(
    val mirror: LinuxMirror,
    val latencyMs: Long?,
    val error: String? = null,
) {
    val reachable: Boolean get() = latencyMs != null
}

/**
 * 镜像源测速：并行对每个镜像的 Ubuntu Base 文件发一个 1 字节的 Range 请求，
 * 以「建立连接 + 收到响应」的耗时作为延迟。只用于排序参考，不代替下载校验。
 */
object LinuxMirrorProber {

    fun probeClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun probeAll(
        mirrors: List<LinuxMirror> = LinuxSandboxSpec.MIRRORS,
        client: OkHttpClient = probeClient(),
    ): List<LinuxMirrorProbe> = withContext(Dispatchers.IO) {
        coroutineScope {
            mirrors.map { mirror ->
                async { probeOnce(mirror, client) }
            }.awaitAll()
        }.sortedWith(compareBy<LinuxMirrorProbe> { if (it.reachable) 0 else 1 }.thenBy { it.latencyMs ?: Long.MAX_VALUE })
    }

    fun probeOnce(mirror: LinuxMirror, client: OkHttpClient = probeClient()): LinuxMirrorProbe {
        val request = Request.Builder()
            .url(mirror.baseFileUrl)
            .header("User-Agent", "Vapor-Android")
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-0")
            .get()
            .build()
        val started = System.nanoTime()
        return try {
            client.newCall(request).execute().use { response ->
                if (response.code != 200 && response.code != 206) {
                    return LinuxMirrorProbe(mirror, null, "HTTP ${response.code}")
                }
                // 把 1 字节响应体读掉，避免连接池里留下半开的流。
                runCatching { response.body.byteStream().use { it.read() } }
                val elapsed = (System.nanoTime() - started) / 1_000_000L
                LinuxMirrorProbe(mirror, elapsed.coerceAtLeast(1L))
            }
        } catch (e: Exception) {
            LinuxMirrorProbe(mirror, null, e.message?.takeIf { it.isNotBlank() } ?: "不可达")
        }
    }

    /** 按探测结果把镜像排成「可达的按延迟升序，其次不可达」；未探测的镜像保持原顺序排在可达之后。 */
    fun orderByLatency(
        probes: List<LinuxMirrorProbe>,
        fallback: List<LinuxMirror> = LinuxSandboxSpec.MIRRORS,
    ): List<LinuxMirrorProbe> {
        val known = probes.associateBy { it.mirror.id }
        val all = fallback.map { mirror -> known[mirror.id] ?: LinuxMirrorProbe(mirror, null, null) }
        return all.sortedWith(
            compareBy<LinuxMirrorProbe> {
                when {
                    it.latencyMs != null -> 0
                    it.error == null -> 1
                    else -> 2
                }
            }.thenBy { it.latencyMs ?: Long.MAX_VALUE },
        )
    }
}
