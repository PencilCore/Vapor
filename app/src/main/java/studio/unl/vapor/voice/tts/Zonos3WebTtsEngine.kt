// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.tts

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewAssetLoader
import com.k2fsa.sherpa.onnx.GeneratedAudio
import org.json.JSONObject
import studio.unl.vapor.VaporApplication
import studio.unl.vapor.VoiceSettings
import studio.unl.vapor.Zonos3Tuning
import studio.unl.vapor.voice.TtsEngine
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.Zonos3ModelCatalog
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * ZONOS3-Mini 本地合成引擎（官方 WebGPU 运行时，跑在应用内隐藏 WebView 里，纯本地推理）。
 *
 * - 运行时文件打包在 `assets/zonos3/web-engine/`（MIT，Zyphra/ZONOS3-Mini）；
 * - 模型权重由「设置 → 资源管理 / 离线语音」按需下载到 `filesDir/voice-models/tts-zonos3-mini-web/`
 *   （Apache-2.0，来自 Hugging Face `Zyphra/ZONOS3-Mini` 的 `web/` 核心子集，约 899 MB）；
 * - WebViewAssetLoader 用 `https://appassets.androidplatform.net/` 同时提供应用内页面和本地模型文件，
 *   同源 + 安全上下文满足 WebGPU、ES Module Worker 与 fetch 的要求；模型文件不再复制进 Cache Storage；
 * - JS 侧通过 `VaporZonos` 接口回调进度与 WAV 音频，Kotlin 侧用 [WavDecoder] 解码成 sherpa 的 GeneratedAudio。
 */
class Zonos3WebTtsEngine(
    private val context: Context,
    private val modelDir: File,
) : TtsEngine {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestSeq = AtomicLong(0)
    private val pending = ConcurrentHashMap<String, Pending>()
    private val generationSeq = AtomicLong(0)

    /** 一次 WebView 页面生命周期的初始化状态；重建 WebView 时整体替换，旧页面回调不会误唤醒新页面。 */
    private class InitState(val generation: Long) {
        val latch = CountDownLatch(1)
        @Volatile var error: String? = null
        @Volatile var ready = false
        /** 创建时刻：只用来打「一次 WebView 初始化花了多久」的时间线日志。 */
        val createdAt = System.nanoTime()
    }

    @Volatile private var initState = InitState(0L)
    @Volatile private var webView: WebView? = null
    @Volatile private var hostDecor: WeakReference<ViewGroup>? = null
    @Volatile private var started = false
    @Volatile private var released = false
    private val cancelEpoch = AtomicLong(0)

    /**
     * 最近一次「打断时还有请求正在 worker 里生成」的时刻（nanoTime）。
     * worker 侧不再硬中止正在生成的请求（硬中止会把 WebGPU 推理状态搞坏，导致这个 WebView 后续所有合成都不出声），
     * 而是让旧请求自然跑完、结果丢弃；紧接着的新请求要排在它后面，所以首包超时要多给一段等待预算。
     */
    @Volatile private var abandonedAtNanos = 0L
    private var lastStatusAtMs = 0L
    private var lastStatusText: String? = null

    /** 初始化阶段提示（null 表示已就绪/结束），供界面在「试听」按钮下方显示加载进度。 */
    @Volatile var onStatus: ((String?) -> Unit)? = null

    /** 合成调校参数：由 [studio.unl.vapor.voice.VoiceController] 在每次取引擎时写入，下一次合成立即生效。 */
    @Volatile var tuning: Zonos3Tuning = Zonos3Tuning()

    /**
     * 合成结果缓存（LRU）：同音色 + 同文本 + 同语种 + 同调校 + 同语速直接复用解码后的音频。
     * 试听反复点击、朗读里重复的句子、切换音色后再切回来都不必重新跑 WebGPU 推理。
     */
    private val audioCache = LinkedHashMap<String, GeneratedAudio>(16, 0.75f, true)
    private var audioCacheSamples = 0L

    private class Pending {
        val latch = CountDownLatch(1)
        @Volatile var error: String? = null
        @Volatile var success = false
        /** 被 [cancel] / [release] 主动打断：属于正常收尾，调用方按取消处理而不是失败。 */
        @Volatile var cancelled = false
        @Volatile var done = false
        @Volatile var sampleRate = 44100
        /** 流式合成时每收到一段 PCM 的回调；非流式调用为 null。 */
        @Volatile var pcmListener: ((GeneratedAudio) -> Unit)? = null

        /** 第一块 / 最近一块 PCM 到达时刻（nanoTime）：打时间线日志 + 流式中途断流看门狗。 */
        @Volatile var firstChunkAtNanos = 0L
        @Volatile var lastChunkAtNanos = 0L

        private val pcmParts = ArrayList<FloatArray>()
        private var pcmSamples = 0L

        @Synchronized fun appendPcm(samples: FloatArray) {
            if (samples.isEmpty() || cancelled || done) return
            pcmParts.add(samples)
            pcmSamples += samples.size
        }

        @Synchronized fun hasPcm(): Boolean = pcmSamples > 0L

        @Synchronized fun assemblePcm(): FloatArray {
            val total = pcmSamples
            if (total <= 0L) return FloatArray(0)
            val out = FloatArray(total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            var offset = 0
            for (part in pcmParts) {
                val n = minOf(part.size, out.size - offset)
                if (n <= 0) break
                System.arraycopy(part, 0, out, offset, n)
                offset += n
            }
            pcmParts.clear()
            return out
        }

        fun complete(ok: Boolean, message: String) {
            done = true
            success = ok
            error = if (ok) null else message.ifBlank { "ZONOS3 合成失败" }
            latch.countDown()
        }
    }

    override fun speakerCount(): Int = Zonos3ModelCatalog.VOICES.size

    /** ZONOS3-Mini 整段合成的语流最自然：不要按标点拆成多个请求，否则每个请求都会重置语气并产生句间静音。 */
    override val wholeUtterance: Boolean get() = true

    /** 官方 `/v2/generate` 默认 `stream: true`：前缀解码边生成边吐 float32 PCM，首段音频很快就能开播。 */
    override val streamingSynthesis: Boolean get() = true

    override fun synthesizeStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onPcm: (GeneratedAudio) -> Unit,
    ): GeneratedAudio = runSynthesis(text, speakerId, speed, onPcm)

    /**
     * 预热：提前创建隐藏 WebView 并加载页面，触发模型下载进显存 / 初始化，
     * 让用户第一次点「试听」时不再等 899 MB 权重初始化。
     */
    override fun prewarm() {
        if (released) return
        runCatching { startWebViewIfNeeded() }
    }

    override fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio =
        runSynthesis(text, speakerId, speed, null)

    private fun runSynthesis(
        text: String,
        speakerId: Int,
        speed: Float,
        onPcm: ((GeneratedAudio) -> Unit)?,
    ): GeneratedAudio {
        if (released) throw IOException("ZONOS3 引擎已释放")
        val voice = Zonos3ModelCatalog.VOICES.getOrElse(speakerId) {
            Zonos3ModelCatalog.VOICES.getOrElse(VoiceModels.ZONOS3_DEFAULT_SPEAKER) {
                Zonos3ModelCatalog.VOICES.first()
            }
        }
        // 换行 / 连续空白会被压成单个空格，避免换行符进入模型请求导致逐行截断或异常停顿。
        val speakText = text.replace(WHITESPACE, " ").trim()
        if (speakText.isEmpty()) throw IOException("ZONOS3 合成文本为空")
        val language = resolveLanguage(speakText)
        val rateBucket = speakingRateBucket(speed)
        val tuningSnapshot = tuning.normalized()
        val cacheKey = cacheKey(speakText, voice.id, language, tuningSnapshot, rateBucket)
        cacheGet(cacheKey)?.let { cached ->
            onPcm?.invoke(cached)
            return cached
        }
        // 首段音频超时 / 整段超时会重置 WebView 并自动重试一次（此时还没向播放侧送出任何音频，重试不会重复播报）。
        var attempt = 0
        while (true) {
            attempt += 1
            try {
                return synthesizeOnce(speakText, voice, language, cacheKey, speed, rateBucket, tuningSnapshot, onPcm)
            } catch (e: RetryableSynthesisException) {
                if (attempt > MAX_SYNTH_RETRIES || Thread.currentThread().isInterrupted) {
                    throw IOException(e.message ?: "ZONOS3 合成超时", e)
                }
                Log.w(TAG, "第 $attempt 次合成失败（${e.message}），引擎已重置，自动重试")
            }
        }
    }

    /** 单次流式合成：等引擎就绪 → 发 JS 请求 → 轮询等 PCM / 结束；带「首段音频」和「播报中途断流」两个看门狗。 */
    private fun synthesizeOnce(
        speakText: String,
        voice: Zonos3ModelCatalog.Voice,
        language: String,
        cacheKey: String,
        speed: Float,
        rateBucket: Int,
        tuningSnapshot: Zonos3Tuning,
        onPcm: ((GeneratedAudio) -> Unit)?,
    ): GeneratedAudio {
        val waitStartedAt = System.nanoTime()
        ensureReady()
        val readyWaitMs = (System.nanoTime() - waitStartedAt) / 1_000_000L
        val reqId = requestSeq.incrementAndGet().toString()
        val p = Pending()
        p.pcmListener = onPcm
        pending[reqId] = p
        val options = buildOptionsJson(speakText, speed, rateBucket, tuningSnapshot)
        val js = "window.vaporZonos.synthesize(${quote(reqId)}, ${quote(speakText)}, ${quote(voice.id)}, ${quote(language)}, ${quote(options)})"
        notifyStatus("正在合成语音…")
        mainHandler.post {
            if (!released) runCatching { webView?.evaluateJavascript(js, null) }
        }
        var finished = false
        var stalledWithoutAudio = false
        var stalledMidStream = false
        val startedAt = System.nanoTime()
        try {
            while (true) {
                if (p.latch.await(SYNTH_POLL_MS, TimeUnit.MILLISECONDS)) {
                    finished = true
                    break
                }
                val now = System.nanoTime()
                val elapsed = now - startedAt
                if (elapsed >= TimeUnit.SECONDS.toNanos(SYNTH_TIMEOUT_SECONDS)) break
                // Kotlin 侧看门狗：只靠 JS 里的定时器不够——WebView 渲染进程被系统冻结 / 回收后，
                // JS 回调和 setTimeout 都不会再执行，朗读请求会一直挂到 10 分钟总超时（表现就是「自动朗读 / 朗读没反应」）。
                if (onPcm != null) {
                    if (!p.hasPcm()) {
                        // 连第一块 PCM 都没回来：判引擎卡死，重置后自动重试。
                        // 刚打断过上一段合成时，新请求要排在它的自然收尾之后，超时上限相应放宽。
                        val firstAudioBudget = TimeUnit.SECONDS.toNanos(FIRST_AUDIO_TIMEOUT_SECONDS) + abandonedGraceNanos(startedAt)
                        if (elapsed >= firstAudioBudget) {
                            stalledWithoutAudio = true
                            break
                        }
                    } else {
                        // 已经出过声了：N 秒没有新的 PCM 视为中途断流（播放侧 1 秒缓冲早就放完了）。
                        val lastAt = p.lastChunkAtNanos
                        if (lastAt > 0L && now - lastAt >= TimeUnit.SECONDS.toNanos(STREAM_STALL_TIMEOUT_SECONDS)) {
                            stalledMidStream = true
                            break
                        }
                    }
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            pending.remove(reqId)
            notifyStatus(null)
            throw IOException("ZONOS3 合成被中断", e)
        }
        notifyStatus(null)
        pending.remove(reqId)
        if (stalledWithoutAudio) {
            p.cancelled = true
            mainHandler.post { runCatching { webView?.evaluateJavascript("window.vaporZonos.cancel(${quote(reqId)})", null) } }
            Log.w(TAG, "首段音频超时（${FIRST_AUDIO_TIMEOUT_SECONDS}s），重置 WebView 以便重试（req=$reqId）")
            resetEngineForRetry("ZONOS3 首段音频超时，已重置引擎")
            throw RetryableSynthesisException("ZONOS3 合成无响应，已重置语音引擎并重试")
        }
        if (stalledMidStream) {
            p.cancelled = true
            mainHandler.post { runCatching { webView?.evaluateJavascript("window.vaporZonos.cancel(${quote(reqId)})", null) } }
            Log.w(TAG, "播报中途 ${STREAM_STALL_TIMEOUT_SECONDS}s 没有新音频，重置 WebView（req=$reqId）")
            resetEngineForRetry("ZONOS3 播报中途卡住，已重置引擎")
            throw IOException("ZONOS3 播放中途卡住，已重置语音引擎，请重新试听")
        }
        if (!finished) {
            mainHandler.post { runCatching { webView?.evaluateJavascript("window.vaporZonos.cancel(${quote(reqId)})", null) } }
            resetEngineForRetry("ZONOS3 合成超时，已重置引擎")
            throw RetryableSynthesisException("ZONOS3 合成超时，请稍后重试")
        }
        if (p.cancelled) throw CancellationException("ZONOS3 合成已取消")
        if (!p.success) throw IOException(p.error ?: "ZONOS3 合成失败")
        if (!p.hasPcm()) throw IOException("ZONOS3 未返回音频")
        // 新请求已经正常出音频：说明旧请求早已收尾，不再给后续请求放宽首包超时。
        abandonedAtNanos = 0L
        val raw = GeneratedAudio(p.assemblePcm(), p.sampleRate)
        val audio = try {
            polishAudio(raw)
        } catch (e: Exception) {
            throw IOException("ZONOS3 音频处理失败：${e.message ?: "未知错误"}", e)
        }
        cachePut(cacheKey, audio)
        // 耗时时间线（logcat 标签 VaporZonos）：等待引擎 / 首包 / 总耗时 / 音频长度 / 实时率（>1 表示比实时慢）。
        val totalMs = (System.nanoTime() - startedAt) / 1_000_000L
        val firstMs = if (p.firstChunkAtNanos > 0L) (p.firstChunkAtNanos - startedAt) / 1_000_000L else -1L
        val audioSec = raw.samples.size / raw.sampleRate.coerceAtLeast(1).toFloat()
        val rtf = if (audioSec > 0.05f) totalMs / 1000f / audioSec else 0f
        Log.i(
            TAG,
            "合成完成 req=$reqId 等待引擎=${readyWaitMs}ms 首包=${firstMs}ms 总耗时=${totalMs}ms " +
                "音频=${"%.2f".format(audioSec)}s 实时率=${"%.2f".format(rtf)}x",
        )
        return audio
    }

    /** 还没向播放侧送出任何音频就失败（首段超时 / 整段超时）：重置引擎后自动重试一次。 */
    private class RetryableSynthesisException(message: String) : IOException(message)

    /**
     * 本次合成等首包时多给的等待预算：刚打断过一段还在生成的请求时，最多多等 [ABANDON_GRACE_SECONDS] 秒，
     * 让 worker 把旧请求自然跑完（结果丢弃）再轮到本次请求；从没打断过则为 0。
     */
    private fun abandonedGraceNanos(startedAtNanos: Long): Long {
        val at = abandonedAtNanos
        if (at <= 0L) return 0L
        val grace = TimeUnit.SECONDS.toNanos(ABANDON_GRACE_SECONDS)
        return (at + grace - startedAtNanos).coerceIn(0L, grace)
    }

    /**
     * 去掉合成音频首尾的纯静音并加极短淡入淡出：模型每次请求默认带约 0.2 秒前置静音，
     * 分块拼接时会把句间空隙明显放大；这里只裁掉首尾低于 -49 dB 的静音，保留 20 ms 起始余量与 60 ms 尾音余量，
     * 再各做 4 ms / 8 ms 线性淡入淡出防止拼接处爆音。
     */
    private fun polishAudio(audio: GeneratedAudio): GeneratedAudio {
        val samples = audio.samples
        val rate = audio.sampleRate
        if (samples.isEmpty() || rate <= 0) return audio
        val window = (rate * 0.01f).toInt().coerceAtLeast(1)
        val threshold = 0.0035f
        fun rmsAt(start: Int): Float {
            val end = minOf(start + window, samples.size)
            if (end <= start) return 0f
            var sum = 0.0
            for (i in start until end) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            return sqrt(sum / (end - start)).toFloat()
        }
        var first = 0
        while (first + window <= samples.size && rmsAt(first) < threshold) first += window
        var last = samples.size
        while (last - window >= first && rmsAt(last - window) < threshold) last -= window
        if (last - first < rate / 20) return audio
        val start = (first - (rate * 0.02f).toInt()).coerceAtLeast(0)
        val end = (last + (rate * 0.06f).toInt()).coerceAtMost(samples.size)
        if (end - start < rate / 20) return audio
        val out = samples.copyOfRange(start, end)
        val fadeIn = (rate * 0.004f).toInt().coerceIn(1, out.size / 2)
        for (i in 0 until fadeIn) out[i] *= i.toFloat() / fadeIn
        val fadeOut = (rate * 0.008f).toInt().coerceIn(1, out.size / 2)
        for (i in 0 until fadeOut) out[out.size - 1 - i] *= i.toFloat() / fadeOut
        return GeneratedAudio(out, rate)
    }

    /** 采样 / 种子 / 音色贴合度 / 语速条件桶 / 帧数上限 → /v2/generate 的扩展字段（默认值也显式发送，行为与官方默认一致）。 */
    private fun buildOptionsJson(text: String, speed: Float, rateBucket: Int, t: Zonos3Tuning): String {
        val obj = JSONObject()
        obj.put("temperature", t.temperature)
        obj.put("topk", t.topK)
        obj.put("top_p", t.topP)
        obj.put("repetition_penalty", t.repetitionPenalty)
        obj.put("speaker_cfg_scale", t.speakerCfgScale)
        if (t.seed >= 0) obj.put("seed", t.seed)
        if (rateBucket >= 0) {
            obj.put("condition_buckets", JSONObject().put("speaking_rate", rateBucket))
        }
        obj.put("max_tokens", maxTokensFor(text, speed))
        return obj.toString()
    }

    /**
     * 按文本长度给本次合成的帧数上限（每帧 2940/44100 ≈ 66.7 ms 音频）。
     * 官方默认 2000 帧（≈133 秒），模型偶尔不吐结束符时会白跑到上限；按「3 秒 + 每字 0.5 秒」再留 1.8 倍余量足够正常语速，
     * 语速调慢（0.5x）时上限同步放大，避免长句被截断。
     */
    private fun maxTokensFor(text: String, speed: Float): Int {
        val chars = text.count { !it.isWhitespace() }
        val rate = if (speed.isFinite()) speed.coerceIn(VoiceSettings.MIN_SPEED, VoiceSettings.MAX_SPEED) else 1f
        val estSeconds = (BASE_SPEECH_SECONDS + chars * SECONDS_PER_CHAR) / rate
        val frames = (estSeconds * TOKEN_HEADROOM / FRAME_SECONDS).toInt()
        return frames.coerceIn(MIN_MAX_TOKENS, MAX_MAX_TOKENS)
    }

    /**
     * 把全局语速倍率（0.5x..2.0x）映射到 checkpoint 的 speaking_rate 条件桶（共 30 桶，0 最慢、29 最快）。
     * 1.0x 不发送条件（unknown 桶），保持模型自然语速。
     */
    private fun speakingRateBucket(speed: Float): Int {
        if (!speed.isFinite()) return -1
        val s = speed.coerceIn(VoiceSettings.MIN_SPEED, VoiceSettings.MAX_SPEED)
        if (abs(s - 1f) < 0.01f) return -1
        // 对数映射：0.5x → 0，1.0x → 14.5，2.0x → 29。
        val t = ln(s.toDouble()) / ln(2.0)
        val bucket = ((t + 1.0) / 2.0 * (SPEAKING_RATE_BUCKETS - 1)).roundToInt()
        return bucket.coerceIn(0, SPEAKING_RATE_BUCKETS - 1)
    }

    private fun cacheKey(text: String, voiceId: String, language: String, tuning: Zonos3Tuning, rateBucket: Int): String =
        "$voiceId|$language|$rateBucket|$tuning|${text.length}|$text"

    private fun cacheGet(key: String): GeneratedAudio? = synchronized(audioCache) { audioCache[key] }

    private fun cachePut(key: String, audio: GeneratedAudio) {
        val samples = audio.samples.size.toLong()
        if (samples <= 0L || samples > MAX_CACHE_SAMPLES_TOTAL) return
        synchronized(audioCache) {
            audioCache.remove(key)?.let { audioCacheSamples -= it.samples.size.toLong() }
            audioCache[key] = audio
            audioCacheSamples += samples
            val iterator = audioCache.entries.iterator()
            while ((audioCache.size > MAX_CACHE_ENTRIES || audioCacheSamples > MAX_CACHE_SAMPLES_TOTAL) && iterator.hasNext()) {
                val oldest = iterator.next()
                audioCacheSamples -= oldest.value.samples.size.toLong()
                iterator.remove()
            }
        }
    }

    override fun cancel() {
        cancelEpoch.incrementAndGet()
        val snapshot = pending.entries.toList()
        // 还有请求在 worker 里跑（没有 done）：它不会在 worker 侧被硬中止，会自然收尾后结果丢弃。
        if (snapshot.any { !it.value.done }) abandonedAtNanos = System.nanoTime()
        for ((_, p) in snapshot) {
            p.cancelled = true
            p.complete(false, "已取消")
        }
        Log.i(TAG, "cancel: pending=${snapshot.size} started=$started")
        notifyStatus(null)
        mainHandler.post {
            runCatching { webView?.evaluateJavascript("window.vaporZonos.cancelAll()", null) }
        }
    }

    override fun release() {
        if (released) return
        released = true
        cancelEpoch.incrementAndGet()
        val snapshot = pending.entries.toList()
        for ((_, p) in snapshot) {
            p.cancelled = true
            p.complete(false, "ZONOS3 引擎已释放")
        }
        pending.clear()
        val old = initState
        old.error = old.error ?: "ZONOS3 引擎已释放"
        old.latch.countDown()
        notifyStatus(null)
        mainHandler.post {
            val view = webView
            webView = null
            hostDecor = null
            destroyWebView(view)
        }
    }

    /** WebView 必须在主线程创建；首次合成前才开始创建并加载页面。 */
    private fun ensureReady() {
        val epoch = cancelEpoch.get()
        startWebViewIfNeeded()
        val state = initState
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(INIT_TIMEOUT_SECONDS)
        while (true) {
            if (state.latch.await(200, TimeUnit.MILLISECONDS)) break
            if (cancelEpoch.get() != epoch) throw CancellationException("ZONOS3 初始化已取消")
            if (System.nanoTime() >= deadline) {
                Log.w(TAG, "初始化超时（${INIT_TIMEOUT_SECONDS}s），重置 WebView 以便重试")
                resetEngineForRetry("ZONOS3-Mini 加载超时")
                if (cancelEpoch.get() != epoch) throw CancellationException("ZONOS3 初始化已取消")
                throw IOException("ZONOS3-Mini 加载超时：请确认模型已下载完整，且设备可用内存充足")
            }
        }
        if (cancelEpoch.get() != epoch) throw CancellationException("ZONOS3 初始化已取消")
        state.error?.let { err ->
            Log.e(TAG, "初始化失败：$err")
            // 失败后重置引擎，下一次试听重新创建页面再试，而不是一直卡在上一次错误/挂起的页面上。
            if (!released) resetEngineForRetry(err)
            if (cancelEpoch.get() != epoch) throw CancellationException("ZONOS3 初始化已取消")
            throw IOException("ZONOS3-Mini 初始化失败：$err")
        }
        if (!state.ready) throw IOException("ZONOS3-Mini 初始化未完成")
    }

    private fun startWebViewIfNeeded() {
        if (released) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            ensureWebViewOnMain()
        } else {
            val latch = CountDownLatch(1)
            var failure: Throwable? = null
            mainHandler.post {
                try {
                    ensureWebViewOnMain()
                } catch (t: Throwable) {
                    failure = t
                } finally {
                    latch.countDown()
                }
            }
            if (!latch.await(30, TimeUnit.SECONDS)) throw IOException("ZONOS3 WebView 启动超时")
            failure?.let { throw IOException("ZONOS3 WebView 启动失败：${it.message ?: it.javaClass.simpleName}", it) }
        }
    }

    /**
     * 保证 WebView 已创建且还挂在当前窗口上：
     * - 已就绪且宿主窗口没变（页面内跳转、切后台等）→ 复用，不重新加载 899 MB 权重；
     * - 宿主 Activity 已销毁/重建导致旧 WebView 脱离窗口 → 销毁并按新窗口重建，避免初始化永远等不到回调；
     * - 首次调用 → 创建并加载页面。
     * 必须在主线程调用。
     */
    private fun ensureWebViewOnMain() {
        if (released) return
        val current = webView
        if (started && current != null) {
            val activity = (context.applicationContext as? VaporApplication)?.currentActivity()
            val decor = activity?.window?.decorView as? ViewGroup
            val host = hostDecor?.get()
            when {
                decor != null && host === decor && current.parent === decor -> return
                decor == null && current.isAttachedToWindow -> return
                else -> {
                    Log.w(TAG, "宿主窗口已变化，重建 ZONOS3 WebView（attached=${current.isAttachedToWindow}）")
                    resetEngineForRetry("宿主窗口已变化，重新初始化")
                }
            }
        } else if (started && current == null) {
            resetEngineForRetry("WebView 已释放")
        }
        createWebViewOnMain()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebViewOnMain() {
        if (started || released) return
        val app = context.applicationContext as? VaporApplication
        val activity = app?.currentActivity()
        val web = WebView(activity ?: context)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        web.setBackgroundColor(Color.TRANSPARENT)
        web.isFocusable = false
        web.isClickable = false
        web.alpha = 0.01f
        // 让渲染进程始终保持 IMPORTANT 优先级（不因 WebView 只有 1x1 / 被遮挡而降级冻结），
        // 朗读和流式合成靠它持续跑 WebGPU，避免中途被系统冻结后「不出声」。
        runCatching { web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                val level = consoleMessage.messageLevel()?.name ?: "LOG"
                Log.i(TAG, "JS[$level] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})")
                return true
            }
        }
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .addPathHandler("/zonos-models/", WebViewAssetLoader.InternalStoragePathHandler(context, modelDir))
            .build()
        val state = initState
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val response = assetLoader.shouldInterceptRequest(request.url)
                if (response == null && request.url.host == "appassets.androidplatform.net") {
                    Log.w(TAG, "未拦截到本地资源：${request.url}")
                }
                return response
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                Log.e(TAG, "WebView 加载错误（main=${request.isForMainFrame}）：${error.description} ${request.url}")
                if (request.isForMainFrame) failInit(state.generation, "页面加载失败：${error.description}")
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                Log.w(TAG, "WebView HTTP ${errorResponse.statusCode}：${request.url}")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.e(TAG, "WebView 渲染进程退出（didCrash=${detail.didCrash()}）")
                if (!released) resetEngineForRetry("WebView 渲染进程退出")
                failAll("ZONOS3 渲染进程退出，请重新朗读")
                return true
            }
        }
        web.addJavascriptInterface(Bridge(state.generation), "VaporZonos")
        // 1x1 透明附着在宿主窗口上，保证 WebView 进入渲染进程并拿到 GPU 适配器；
        // 不拦截触摸且几乎不可见。没有前台 Activity 时退化为未附着的 WebView。
        val decor = activity?.window?.decorView as? ViewGroup
        if (decor != null) {
            val added = runCatching {
                decor.addView(
                    web,
                    FrameLayout.LayoutParams(1, 1).apply { gravity = Gravity.TOP or Gravity.START },
                )
            }.isSuccess
            if (added) hostDecor = WeakReference(decor) else Log.w(TAG, "WebView 附着宿主窗口失败")
        } else {
            Log.w(TAG, "没有前台 Activity，ZONOS3 WebView 以未附着方式启动")
        }
        webView = web
        started = true
        notifyStatus("正在启动 ZONOS3-Mini 推理引擎…")
        Log.i(TAG, "创建 ZONOS3 WebView（generation=${state.generation}，attached=${decor != null}）")
        web.loadUrl(PAGE_URL)
    }

    private fun startInit(generation: Long) {
        if (released) return
        val base = MODEL_BASE_URL
        mainHandler.post {
            if (generation != initState.generation) return@post
            runCatching {
                webView?.evaluateJavascript("window.vaporZonos.init(${quote(base)})", null)
            }.onFailure { failInit(generation, "初始化脚本执行失败：${it.message ?: it.javaClass.simpleName}") }
        }
    }

    private fun failInit(generation: Long, message: String) {
        val s = initState
        if (s.generation != generation) return
        s.error = if (s.error == null) message else s.error
        s.latch.countDown()
        notifyStatus(null)
    }

    private fun completeInitReady(generation: Long) {
        val s = initState
        if (s.generation != generation) return
        s.error = null
        s.ready = true
        s.latch.countDown()
        notifyStatus(null)
        Log.i(TAG, "ZONOS3 引擎就绪（generation=$generation，加载耗时 ${(System.nanoTime() - s.createdAt) / 1_000_000L}ms）")
    }

    private fun failAll(message: String) {
        for ((_, p) in pending.entries.toList()) p.complete(false, message)
    }

    /**
     * 重置 WebView 与初始化状态：旧页面等待者立即收到原因，下一次合成用新的 [InitState] 重新创建页面。
     * 可在任意线程调用；WebView 销毁切回主线程执行。
     */
    private fun resetEngineForRetry(reason: String) {
        val view: WebView?
        synchronized(this) {
            if (released) return
            val old = initState
            if (old.error == null) old.error = reason
            old.latch.countDown()
            if (initState !== old) return
            val next = InitState(generationSeq.incrementAndGet())
            initState = next
            started = false
            view = webView
            webView = null
            hostDecor = null
        }
        notifyStatus(null)
        if (view != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) destroyWebView(view) else mainHandler.post { destroyWebView(view) }
        }
    }

    private fun destroyWebView(view: WebView?) {
        if (view == null) return
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        runCatching { view.stopLoading() }
        runCatching { view.destroy() }
    }

    /** 初始化进度 / 阶段文案（节流：同一文案或 200ms 内的更新不重复通知）。 */
    @Synchronized
    private fun notifyStatus(text: String?) {
        if (text == null) {
            lastStatusText = null
            lastStatusAtMs = 0L
            runCatching { onStatus?.invoke(null) }
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (text == lastStatusText) return
        if (now - lastStatusAtMs < 200L && lastStatusText != null) return
        lastStatusText = text
        lastStatusAtMs = now
        runCatching { onStatus?.invoke(text) }
    }

    private fun formatMb(bytes: Long): Int = (bytes / (1024 * 1024)).toInt().coerceAtLeast(0)

    private fun quote(value: String): String = JSONObject.quote(value)

    private fun resolveLanguage(text: String): String {
        val hasKana = text.any { it in '\u3040'..'\u30FF' }
        val hasCjk = text.any { it in '\u4E00'..'\u9FFF' }
        return when {
            hasKana -> "ja"
            hasCjk -> "cmn"
            else -> "en_us"
        }
    }

    private inner class Bridge(private val generation: Long) {
        private fun isCurrent(): Boolean = generation == initState.generation && !released

        @JavascriptInterface
        fun onPageReady(@Suppress("UNUSED_PARAMETER") unused: String) {
            if (!isCurrent()) return
            Log.i(TAG, "页面已加载，开始初始化（generation=$generation）")
            startInit(generation)
        }

        @JavascriptInterface
        fun onProgress(json: String) {
            if (!isCurrent()) return
            val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
            val loaded = obj.optLong("loaded", -1L)
            val total = obj.optLong("total", 0L)
            val text = if (total > 0L && loaded >= 0L) {
                val pct = (loaded * 100L / total).coerceIn(0L, 100L)
                "正在加载 ZONOS3-Mini 模型 $pct%（${formatMb(loaded)} / ${formatMb(total)} MB）"
            } else {
                "正在加载 ZONOS3-Mini 模型…"
            }
            notifyStatus(text)
        }

        @JavascriptInterface
        fun onReady(@Suppress("UNUSED_PARAMETER") message: String) {
            if (!isCurrent()) return
            completeInitReady(generation)
        }

        @JavascriptInterface
        fun onInitError(message: String) {
            if (!isCurrent()) return
            failInit(generation, message.ifBlank { "WebGPU 初始化失败" })
        }

        @JavascriptInterface
        fun onFatal(message: String) {
            Log.e(TAG, "引擎致命错误：$message")
            failAll(message.ifBlank { "ZONOS3 引擎异常" })
        }

        @JavascriptInterface
        fun onPcmStart(reqId: String, sampleRate: Int) {
            val p = pending[reqId] ?: return
            if (sampleRate in 8000..96000) p.sampleRate = sampleRate
            notifyStatus(null)
            Log.i(TAG, "开始收到音频：req=$reqId sampleRate=${p.sampleRate}")
        }

        /** JS 侧把 `/v2/generate` 流式返回的 float32 LE PCM 按块回传，立刻转成 float 数组回调给播放侧。 */
        @JavascriptInterface
        fun onPcmChunk(reqId: String, chunk: String) {
            val p = pending[reqId] ?: return
            if (p.cancelled || p.done) return
            val bytes = try {
                Base64.decode(chunk, Base64.DEFAULT)
            } catch (_: IllegalArgumentException) {
                return
            }
            val usable = bytes.size - (bytes.size % 4)
            if (usable <= 0) return
            val floats = FloatArray(usable / 4)
            ByteBuffer.wrap(bytes, 0, usable).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
            p.appendPcm(floats)
            val now = System.nanoTime()
            if (p.firstChunkAtNanos == 0L) p.firstChunkAtNanos = now
            p.lastChunkAtNanos = now
            p.pcmListener?.let { listener ->
                try {
                    listener(GeneratedAudio(floats, p.sampleRate))
                } catch (_: Throwable) {
                    // 播放侧被取消 / 停止：不再回调，合成本身由 cancel() 收尾。
                }
            }
        }

        @JavascriptInterface
        fun onResult(reqId: String, ok: Boolean, message: String) {
            val p = pending[reqId] ?: return
            if (!ok) Log.e(TAG, "合成失败：req=$reqId $message")
            if (ok) p.complete(true, "") else p.complete(false, message)
        }
    }

    companion object {
        private const val TAG = "VaporZonos"
        private const val PAGE_URL = "https://appassets.androidplatform.net/assets/zonos3/index.html"
        private const val MODEL_BASE_URL = "https://appassets.androidplatform.net/zonos-models/"

        /** 首次加载要读约 899 MB 权重并预热 WebGPU，给足 3 分钟。 */
        private const val INIT_TIMEOUT_SECONDS = 180L

        /** 流式合成按整段请求最长可跑 10 分钟；单段长文本的最坏推理时间留足余量。 */
        private const val SYNTH_TIMEOUT_SECONDS = 600L

        /** 轮询等待合成的粒度：让首段音频看门狗能在卡死时尽快触发。 */
        private const val SYNTH_POLL_MS = 500L

        /**
         * 引擎已就绪后，流式合成发出请求到收到第一块 PCM 的最长等待。
         * 正常情况下首段音频 1 秒内就会回来（实测重启引擎初始化完成后 <1s）；超过这个时间说明
         * WebView / worker 已卡死（被冻结、渲染进程被回收等），判失败并重置引擎后自动重试一次。
         */
        private const val FIRST_AUDIO_TIMEOUT_SECONDS = 10L

        /** 已经出过声之后，超过这么久没有新的 PCM 就判定播报中途卡死（播放侧只有 1 秒缓冲，早就放完了）。 */
        private const val STREAM_STALL_TIMEOUT_SECONDS = 8L

        /** 打断了一段仍在生成的请求后，下一条请求等首包最多额外放宽的秒数（等旧请求在 worker 里自然收尾）。 */
        private const val ABANDON_GRACE_SECONDS = 30L

        /** 首段超时 / 整段超时后自动重试的次数（重试前已重置 WebView）。 */
        private const val MAX_SYNTH_RETRIES = 1

        /** max_tokens 估算：每帧 2940 采样 @44.1 kHz ≈ 66.7 ms 音频。 */
        private const val FRAME_SECONDS = 2940f / 44100f
        private const val BASE_SPEECH_SECONDS = 3.0
        private const val SECONDS_PER_CHAR = 0.5
        private const val TOKEN_HEADROOM = 1.8
        private const val MIN_MAX_TOKENS = 80
        private const val MAX_MAX_TOKENS = 2000
        private const val DEFAULT_SAMPLE_RATE = 44100

        /** backbone manifest 里 speaking_rate 条件的桶数量（0 最慢 … 29 最快）。 */
        private const val SPEAKING_RATE_BUCKETS = 30

        /** 合成缓存上限：最多 16 段、总采样不超过约 90 秒（44.1 kHz 单声道 Float ≈ 15.9 MB）。 */
        private const val MAX_CACHE_ENTRIES = 16
        private const val MAX_CACHE_SAMPLES_TOTAL = 44100L * 90L

        private val WHITESPACE = Regex("\\s+")
    }
}