// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.resources

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import studio.unl.vapor.voice.sha256Hex
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** 单个模型资源的下载 / 安装状态。 */
sealed interface ResourceStatus {
    data object NotDownloaded : ResourceStatus
    data class Downloading(val progress: Float, val downloadedBytes: Long, val totalBytes: Long) : ResourceStatus
    /** 全部文件下载完成，正在校验 / 搬到正式目录。 */
    data object Installing : ResourceStatus
    data object Ready : ResourceStatus
    data class Failed(val message: String) : ResourceStatus
}

/** 下载内容与目录登记的 SHA-256 / 字节数不一致：丢掉已下内容，换一条线路重来。 */
internal class ResourceChecksumException(message: String) : IOException(message)

/**
 * 本机模型资源的统一仓库（进程内单例，语音等模型共用同一套下载 / 校验 / 删除逻辑）：
 * - 逐文件下载，每个文件都有大小与 SHA-256 校验；
 * - 每条线路依次尝试（国内镜像 / 官方原站），校验失败自动换线；
 * - 支持 Range 断点续传：取消或网络中断后保留 `.part`，下次从断点继续；
 * - 全部文件校验通过后才替换到 `filesDir/<dirName>/<资源 id>/`，不会留下“半个可用”的模型；
 * - 并发安全的状态表 [status] 以资源 id 为键，涵盖 [ResourceCatalog.ALL] 里的所有资源。
 */
class ResourceManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val filesRoot = appContext.filesDir
    private val cacheRoot = appContext.cacheDir
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val calls = ConcurrentHashMap<String, Call>()

    private val _status = MutableStateFlow<Map<String, ResourceStatus>>(emptyMap())
    val status: StateFlow<Map<String, ResourceStatus>> = _status.asStateFlow()

    init {
        ResourceCatalog.ALL.forEach { spec ->
            _status.update { it + (spec.id to initialStatus(spec)) }
        }
        // 旧版抹茶 Matcha 与 Melo 合成引擎已下线：清掉之前下载到本机的模型目录，释放约 322 MB。
        scope.launch(Dispatchers.IO) {
            for (legacyId in LEGACY_TTS_IDS) {
                runCatching { File(File(filesRoot, "voice-models"), legacyId).deleteRecursively() }
                runCatching { File(File(cacheRoot, "voice-models-tmp"), legacyId).deleteRecursively() }
            }
        }
    }

    fun dirOf(spec: ResourceSpec): File = File(File(filesRoot, spec.dirName), spec.id)

    fun fileOf(spec: ResourceSpec, name: String): File = File(dirOf(spec), name)

    /** 下载中的暂存目录（.part 与已完成待搬移的文件都在这里，取消后保留以便续传）。 */
    fun stagingDirOf(spec: ResourceSpec): File = File(File(cacheRoot, "${spec.dirName}-tmp"), spec.id)

    fun totalBytes(spec: ResourceSpec): Long = spec.files.sumOf { it.sizeBytes }

    /** 必需文件齐全且大小正确才算就绪；资源被删除或下载失败后这里立即变为 false。 */
    fun isReady(spec: ResourceSpec): Boolean = spec.requiredFiles.all { name ->
        val expected = spec.files.firstOrNull { it.name == name }?.sizeBytes
        val file = File(dirOf(spec), name)
        file.isFile && file.length() > 0L && (expected == null || file.length() == expected)
    }

    fun statusOf(spec: ResourceSpec): ResourceStatus =
        _status.value[spec.id] ?: initialStatus(spec)

    /** 已下载到本机的占用字节数（未就绪返回 0）。 */
    fun usedBytes(spec: ResourceSpec): Long = if (isReady(spec)) dirSize(dirOf(spec)) else 0L

    /** 重新扫描磁盘：进程重启后恢复已下载状态（正在下载的任务不受影响）。 */
    fun refresh() {
        _status.update { current ->
            val next = current.toMutableMap()
            ResourceCatalog.ALL.forEach { spec ->
                val state = next[spec.id]
                if (state is ResourceStatus.Downloading || state is ResourceStatus.Installing) return@forEach
                next[spec.id] = initialStatus(spec)
            }
            next
        }
    }

    private fun initialStatus(spec: ResourceSpec): ResourceStatus =
        if (isReady(spec)) ResourceStatus.Ready else ResourceStatus.NotDownloaded

    /** 用户点「下载」：后台下载并安装，失败时状态变为 Failed 并保留原因。 */
    fun download(spec: ResourceSpec) {
        val current = statusOf(spec)
        if (current is ResourceStatus.Downloading || current is ResourceStatus.Installing) return
        if (isReady(spec)) {
            update(spec, ResourceStatus.Ready)
            return
        }
        jobs.remove(spec.id)?.cancel()
        calls.remove(spec.id)?.cancel()
        val total = totalBytes(spec)
        val already = partialBytes(spec)
        update(
            spec,
            ResourceStatus.Downloading(
                progress = if (total > 0L) (already.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f,
                downloadedBytes = already,
                totalBytes = total,
            ),
        )
        jobs[spec.id] = scope.launch {
            runDownload(spec)
        }
    }

    /** 删除已下载的资源（或中断正在进行的下载并丢弃未完成的暂存文件），释放存储空间。 */
    fun delete(spec: ResourceSpec) {
        jobs.remove(spec.id)?.cancel()
        calls.remove(spec.id)?.cancel()
        dirOf(spec).deleteRecursively()
        stagingDirOf(spec).deleteRecursively()
        update(spec, ResourceStatus.NotDownloaded)
    }

    /** 进程退出/切换账号时停止全部下载（共享实例由系统回收，正常使用期间不调用）。 */
    fun shutdown() {
        calls.values.forEach { runCatching { it.cancel() } }
        calls.clear()
        jobs.values.forEach { runCatching { it.cancel() } }
        jobs.clear()
        scope.cancel()
    }

    private fun partialBytes(spec: ResourceSpec): Long {
        val staging = stagingDirOf(spec)
        var sum = 0L
        for (file in spec.files) {
            val dest = File(staging, file.name)
            val part = File(staging, file.name + ".part")
            sum += when {
                dest.isFile && dest.length() == file.sizeBytes -> file.sizeBytes
                part.isFile -> part.length().coerceIn(0L, file.sizeBytes)
                else -> 0L
            }
        }
        return sum
    }

    private suspend fun runDownload(spec: ResourceSpec) {
        val staging = stagingDirOf(spec)
        val total = totalBytes(spec)
        try {
            staging.mkdirs()
            var completed = 0L
            for (file in spec.files) {
                currentCoroutineContext().ensureActive()
                val dest = File(staging, file.name)
                val part = File(staging, file.name + ".part")
                if (dest.isFile && dest.length() == file.sizeBytes && runCatching { sha256Hex(dest) }.getOrNull() == file.sha256) {
                    completed += file.sizeBytes
                    emitProgress(spec, completed, total)
                    continue
                }
                dest.delete()
                var lastError: String? = null
                var ok = false
                for (url in file.urls) {
                    currentCoroutineContext().ensureActive()
                    var freshRetry = true
                    while (true) {
                        val resumed = part.isFile && part.length() > 0L
                        try {
                            downloadAndVerify(spec, url, part, file, completed, total)
                            ok = true
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: ResourceChecksumException) {
                            // 续传拼接出来的内容不对：丢掉 .part，同一条线路从头再试一次。
                            part.delete()
                            lastError = e.message?.takeIf { it.isNotBlank() } ?: "校验失败"
                            if (freshRetry && resumed) {
                                freshRetry = false
                                continue
                            }
                            break
                        } catch (e: Exception) {
                            // 网络类错误保留 .part，换下一条线路时从断点续传。
                            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                            break
                        } finally {
                            calls.remove(spec.id)
                        }
                    }
                    if (ok) break
                }
                currentCoroutineContext().ensureActive()
                if (!ok) throw IOException(lastError ?: "下载失败，请检查网络后重试")
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                completed += file.sizeBytes
                emitProgress(spec, completed, total)
            }
            currentCoroutineContext().ensureActive()
            update(spec, ResourceStatus.Installing)
            withContext(Dispatchers.IO) { install(spec, staging) }
            if (!isReady(spec)) throw IOException("模型文件不完整，请重试")
            staging.deleteRecursively()
            update(spec, ResourceStatus.Ready)
        } catch (e: CancellationException) {
            // 取消时保留暂存目录里的 .part，下次下载可以接着传。
            update(spec, ResourceStatus.NotDownloaded)
            throw e
        } catch (e: Exception) {
            val stillActive = currentCoroutineContext().isActive
            update(
                spec,
                if (stillActive) ResourceStatus.Failed(e.message?.takeIf { it.isNotBlank() } ?: "下载失败")
                else ResourceStatus.NotDownloaded,
            )
        } finally {
            calls.remove(spec.id)
            jobs.remove(spec.id)
        }
    }

    private fun emitProgress(spec: ResourceSpec, completed: Long, total: Long) {
        update(
            spec,
            ResourceStatus.Downloading(
                progress = if (total > 0L) (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f,
                downloadedBytes = completed.coerceAtMost(total),
                totalBytes = total,
            ),
        )
    }

    /**
     * 下载单个文件到 [part] 并校验大小与 SHA-256。
     * 已有 .part 时带 `Range: bytes=<已有字节>-` 续传；服务器回 206 就追加，回 200 就重下。
     */
    private fun downloadAndVerify(
        spec: ResourceSpec,
        url: String,
        part: File,
        file: ResourceFile,
        completedBase: Long,
        total: Long,
    ) {
        var existing = if (part.isFile) part.length() else 0L
        if (existing >= file.sizeBytes) {
            if (existing == file.sizeBytes && sha256Hex(part) == file.sha256) return
            part.delete()
            existing = 0L
        }
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "Vapor-Android")
        if (existing > 0L) builder.header("Range", "bytes=$existing-")
        val call = http.newCall(builder.build())
        calls[spec.id] = call
        call.execute().use { response ->
            if (response.code == 416) {
                part.delete()
                throw IOException("续传位置无效，请重试")
            }
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val append = response.code == 206 && existing > 0L
            if (!append) part.delete()
            var downloaded = if (append) existing else 0L
            // 嵌套文件（如 Kokoro 的 dict/pos_dict/xxx）需要先建好父目录。
            part.parentFile?.mkdirs()
            response.body.byteStream().use { input ->
                FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var lastReport = 0L
                    while (true) {
                        if (call.isCanceled()) throw IOException("已取消")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 150L) {
                            lastReport = now
                            val overall = (completedBase + downloaded).coerceAtMost(total)
                            update(
                                spec,
                                ResourceStatus.Downloading(
                                    progress = if (total > 0L) (overall.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f,
                                    downloadedBytes = overall,
                                    totalBytes = total,
                                ),
                            )
                        }
                    }
                    output.flush()
                }
            }
        }
        if (part.length() < file.sizeBytes) {
            // 连接被提前掐断：保留 .part，下一次从断点继续。
            throw IOException("${file.name} 下载未完成")
        }
        if (part.length() != file.sizeBytes) {
            throw ResourceChecksumException("${file.name} 大小不符（${part.length()} / ${file.sizeBytes}）")
        }
        if (sha256Hex(part) != file.sha256) {
            throw ResourceChecksumException("${file.name} SHA-256 校验失败")
        }
    }

    /** 校验全部通过后，把暂存目录整体替换为正式资源目录。 */
    private fun install(spec: ResourceSpec, staging: File) {
        val target = dirOf(spec)
        target.parentFile?.mkdirs()
        if (target.exists()) target.deleteRecursively()
        if (!staging.renameTo(target)) {
            staging.copyRecursively(target, overwrite = true)
            staging.deleteRecursively()
        }
    }

    private fun update(spec: ResourceSpec, status: ResourceStatus) {
        _status.update { it + (spec.id to status) }
    }

    companion object {
        /** 已移除的旧合成模型 id（抹茶 Matcha、Melo），仅用于启动时清理旧下载目录。 */
        private val LEGACY_TTS_IDS = listOf("tts-matcha-baker", "tts-melo-zh-en")

        @Volatile
        private var instance: ResourceManager? = null

        fun get(context: Context): ResourceManager =
            instance ?: synchronized(this) {
                instance ?: ResourceManager(context.applicationContext).also { instance = it }
            }
    }
}