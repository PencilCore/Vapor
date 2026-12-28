// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 离线整句识别引擎的统一接口：输入 16kHz 单声道 float 采样，返回整句文本。 */
interface OfflineAsrEngine {
    fun transcribe(samples: FloatArray, sampleRate: Int = 16000): String
    fun release()
}

/** 离线整句识别：sherpa-onnx + FireRedASR2-CTC int8（中英 + 20 多种方言），输入 16kHz 单声道 float 采样。 */
class FireRedAsr2CtcEngine(modelDir: File) : OfflineAsrEngine {
    private val recognizer: OfflineRecognizer = OfflineRecognizer(
        assetManager = null,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                fireRedAsrCtc = OfflineFireRedAsrCtcModelConfig(
                    model = File(modelDir, "model.int8.onnx").absolutePath,
                ),
                tokens = File(modelDir, "tokens.txt").absolutePath,
                numThreads = minOf(6, Runtime.getRuntime().availableProcessors().coerceAtLeast(2)),
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        ),
    )

    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            return cleanOfflineResult(recognizer.getResult(stream).text.trim(), VoiceModels.ASR_ID)
        } finally {
            stream.release()
        }
    }

    override fun release() {
        runCatching { recognizer.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}

/** 离线整句识别：sherpa-onnx + SenseVoice-Small int8，输入 16kHz 单声道 float 采样，带标点与 ITN。 */
class SenseVoiceEngine(modelDir: File) : OfflineAsrEngine {
    private val recognizer: OfflineRecognizer = OfflineRecognizer(
        assetManager = null,
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = File(modelDir, "model.int8.onnx").absolutePath,
                    // 固定中文：SenseVoice 自动检测会把 0.5 秒左右、电话音质的普通话误判成日语（实测最高约 23%）。
                    // 识别中文为主，模型本身仍可混读英文，只是不再让模型猜语种。
                    language = "zh",
                    useInverseTextNormalization = true,
                ),
                tokens = File(modelDir, "tokens.txt").absolutePath,
                numThreads = 4,
                debug = false,
            ),
            decodingMethod = "greedy_search",
        ),
    )

    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun release() {
        runCatching { recognizer.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}

/**
 * 中英流式识别：sherpa-onnx + Paraformer streaming int8（encoder + decoder）。
 * 边录边喂 16kHz 单声道采样，[decodeReady] 随时可取当前句子的最新文字（边说边出字），
 * 句子边界由外部的 Silero VAD 决定，到界后调用 [reset] 开始下一句。
 */
class StreamingParaformerEngine(modelDir: File) {
    private val recognizer: OnlineRecognizer = OnlineRecognizer(
        assetManager = null,
        config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                paraformer = OnlineParaformerModelConfig(
                    encoder = File(modelDir, "encoder.int8.onnx").absolutePath,
                    decoder = File(modelDir, "decoder.int8.onnx").absolutePath,
                ),
                tokens = File(modelDir, "tokens.txt").absolutePath,
                numThreads = 4,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
            // 断句完全交给 VAD：关掉识别器内部的端点规则，避免模型在句中被强制截断。
            enableEndpoint = false,
        ),
    )

    fun createStream(): OnlineStream = recognizer.createStream()

    fun acceptWaveform(stream: OnlineStream, samples: FloatArray, sampleRate: Int = SAMPLE_RATE) {
        if (samples.isEmpty()) return
        stream.acceptWaveform(samples, sampleRate)
    }

    /** 把当前已经可解码的块全部解完，返回这一句此刻的最新文本（可能为空）。 */
    fun decodeReady(stream: OnlineStream): String {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return recognizer.getResult(stream).text.trim()
    }

    /** 停录时喂一小段静音把尾块冲出来，再取最终文本。 */
    fun flush(stream: OnlineStream, trailingSilenceSeconds: Float = 0.8f): String {
        val pad = FloatArray((SAMPLE_RATE * trailingSilenceSeconds).toInt())
        stream.acceptWaveform(pad, SAMPLE_RATE)
        return decodeReady(stream)
    }

    fun reset(stream: OnlineStream) = recognizer.reset(stream)

    fun release() {
        runCatching { recognizer.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16000
    }
}

/** 可切换的语音合成引擎：朗读与试听只依赖这三个方法，具体模型由设置里的引擎 id 决定。 */
interface TtsEngine {
    fun speakerCount(): Int
    fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio
    /** true 表示一次合成整段文字最自然：调用方不再按标点拆句，只在文本很长时按大块切分（ZONOS3-Mini）。 */
    val wholeUtterance: Boolean get() = false
    /**
     * true 表示支持边合成边回调 PCM（[synthesizeStreaming]）：调用方可以拿到第一段就立刻写 AudioTrack，
     * 不必等整段合成完再播（官方 ZONOS3-Mini `/v2/generate` 默认就是流式 PCM，前缀解码边生成边吐）。
     */
    val streamingSynthesis: Boolean get() = false
    /**
     * 流式合成：每解出一段 PCM 立即回调 [onPcm]（回调线程由引擎决定，回调里可以做背压阻塞），返回完整音频供缓存。
     * 不支持流式的引擎默认退回整段 [synthesize] 并回调一次。
     */
    fun synthesizeStreaming(
        text: String,
        speakerId: Int,
        speed: Float,
        onPcm: (GeneratedAudio) -> Unit,
    ): GeneratedAudio {
        val audio = synthesize(text, speakerId, speed)
        onPcm(audio)
        return audio
    }
    /** 预热引擎（提前加载模型 / 初始化运行时），让第一次合成更快；本地同步引擎无需处理。 */
    fun prewarm() {}
    /** 停止朗读时取消正在进行的合成（远端 HTTP 请求、ZONOS3 WebView 合成等）；本地 sherpa 引擎无需处理。 */
    fun cancel() {}
    fun release()
}

/** 按模型规格创建对应引擎：Kokoro 中英双语大模型（103 音色）或 VITS fanchen-C 中文。 */
fun createTtsEngine(spec: VoiceModelSpec, modelDir: File): TtsEngine =
    if (spec.id == VoiceModels.KOKORO_TTS_ID) KokoroTtsEngine.create(modelDir) else VitsTtsEngine.create(modelDir)

/**
 * 为用户导入的 Sherpa-ONNX 模型创建引擎：
 * - `sherpa-kokoro`（含 voices.bin）：复用 Kokoro 推理；
 * - `sherpa-vits` / `piper` / `custom`（.onnx + tokens.txt）：复用 VITS 推理，按清单里的模型文件名、
 *   lexicon、词典目录与规则 FST 加载；
 * - Bert-VITS2 / Style-Bert-VITS2 权重（.safetensors/.pth）不能在手机端直接推理，返回 null。
 */
fun createImportedTtsEngine(info: studio.unl.vapor.voice.tts.TtsModelPackage, modelDir: File): TtsEngine? {
    return when {
        info.engine == studio.unl.vapor.voice.tts.TtsModelPackage.ENGINE_SHERPA_KOKORO ->
            runCatching { KokoroTtsEngine.create(modelDir) }.getOrNull()
        info.isLocallyPlayable() -> {
            val modelFile = info.modelFile.takeIf { it.isNotBlank() && !it.contains("..") }
                ?: modelDir.listFiles()?.filter { it.isFile && it.extension.equals("onnx", true) }
                    ?.singleOrNull()?.name
                ?: return null
            if (!File(modelDir, modelFile).isFile) return null
            val dictDir = info.dictDir.takeIf { it.isNotBlank() && !it.contains("..") }?.let { File(modelDir, it) }
            val rules = info.ruleFsts.filter { it.isNotBlank() && !it.contains("..") && File(modelDir, it).isFile }
            runCatching {
                VitsTtsEngine.createCustom(
                    modelDir = modelDir,
                    modelFile = modelFile,
                    dictDir = dictDir,
                    ruleNames = rules,
                    lexiconName = info.lexiconFile.ifBlank { "lexicon.txt" },
                    tokensName = info.tokensFile.ifBlank { "tokens.txt" },
                )
            }.getOrNull()
        }
        else -> null
    }
}

/**
 * 本地 sherpa-onnx [OfflineTts] 的线程安全壳。
 *
 * 两个硬约束（之前本地 Kokoro / VITS 朗读直接 SIGABRT 的原因）：
 * 1. `generate()` 还在 native 里跑的时候调用 `release()`，onnxruntime 会报
 *    `FORTIFY: pthread_mutex_lock called on a destroyed mutex` 然后整个进程闪退；
 * 2. 同一个 `OfflineTts` 实例不允许两路 `generate()` 并发（连续朗读 / 上一轮还没退出就开新一轮）。
 *
 * 这里用同一把锁把合成与释放串行化：合成进行中释放会等它跑完；释放后禁止再合成。
 */
private class SafeOfflineTts(private val tts: OfflineTts) {
    private val lock = ReentrantLock()
    @Volatile
    private var released = false

    /** 构造时读一次缓存下来：UI / 协程随时可能问音色数，避免和后台释放线程同时摸 native 对象。 */
    private val speakers: Int = runCatching { tts.numSpeakers() }.getOrDefault(0)

    fun numSpeakers(): Int = speakers

    fun generate(text: String, sid: Int, speed: Float): GeneratedAudio = lock.withLock {
        if (released) throw IOException("语音合成引擎已释放")
        tts.generate(text = text, sid = sid, speed = speed)
    }

    fun release() {
        lock.withLock {
            if (released) return
            released = true
            runCatching { tts.release() }
        }
    }
}

/**
 * Kokoro v1.1-zh 中英双语合成（sherpa-onnx + Kokoro，83M 参数，103 种音色）。
 * 英文用 lexicon-us-en.txt、中文用 lexicon-zh.txt + Jieba dict/，中英混排整句直接合成，24kHz 输出。
 */
class KokoroTtsEngine private constructor(private val tts: SafeOfflineTts) : TtsEngine {
    override fun speakerCount(): Int = tts.numSpeakers().takeIf { it > 0 } ?: VoiceModels.KOKORO_SPEAKER_COUNT

    override fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio =
        tts.generate(text, speakerId, speed)

    override fun release() {
        tts.release()
    }

    companion object {
        private val KOKORO_RULES = listOf("date-zh.fst", "phone-zh.fst", "number-zh.fst")

        fun create(modelDir: File): KokoroTtsEngine {
            val first = runCatching { open(modelDir, withRules = true) }
            val tts = first.getOrNull() ?: open(modelDir, withRules = false)
            return KokoroTtsEngine(SafeOfflineTts(tts))
        }

        private fun open(modelDir: File, withRules: Boolean): OfflineTts {
            val rules = if (withRules) {
                KOKORO_RULES
                    .map { File(modelDir, it) }
                    .filter { it.isFile }
                    .joinToString(",") { it.absolutePath }
            } else {
                ""
            }
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = File(modelDir, "model.onnx").absolutePath,
                        voices = File(modelDir, "voices.bin").absolutePath,
                        tokens = File(modelDir, "tokens.txt").absolutePath,
                        dataDir = "",
                        lexicon = File(modelDir, "lexicon-us-en.txt").absolutePath + "," +
                            File(modelDir, "lexicon-zh.txt").absolutePath,
                        lang = "",
                        dictDir = File(modelDir, "dict").takeIf { it.isDirectory }?.absolutePath ?: "",
                        lengthScale = 1.0f,
                    ),
                    // 83M 逐句推理，4 线程保证手机上合成快于朗读、减少句间停顿。
                    numThreads = 4,
                    debug = false,
                    provider = "cpu",
                ),
                ruleFsts = rules,
                maxNumSentences = 1,
                silenceScale = 0.2f,
            )
            return OfflineTts(assetManager = null, config = config)
        }
    }
}

/** 离线语音合成：sherpa-onnx + VITS 模型（fanchen-C 中文），支持语速与 187 种音色。 */
class VitsTtsEngine private constructor(private val tts: SafeOfflineTts) : TtsEngine {
    override fun speakerCount(): Int = tts.numSpeakers().takeIf { it > 0 } ?: 1

    override fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio =
        tts.generate(text, speakerId, speed)

    override fun release() {
        tts.release()
    }

    companion object {
        private const val MODEL_FILE = "vits-zh-hf-fanchen-C.onnx"
        private val VITS_RULES = listOf("number.fst", "phone.fst")

        /** VITS fanchen-C（纯中文、187 音色）：优先带 number/phone 规整规则，不兼容时退回无规则。 */
        fun create(modelDir: File): VitsTtsEngine = open(modelDir, MODEL_FILE, dictDir = null, ruleNames = VITS_RULES)

        /** 用户导入的 VITS/Piper 模型：模型文件名、lexicon、tokens、词典与规则 FST 都由 model.json 指定。 */
        fun createCustom(
            modelDir: File,
            modelFile: String,
            dictDir: File?,
            ruleNames: List<String>,
            lexiconName: String = "lexicon.txt",
            tokensName: String = "tokens.txt",
        ): VitsTtsEngine = open(modelDir, modelFile, dictDir, ruleNames, lexiconName, tokensName)

        private fun open(
            modelDir: File,
            modelFile: String,
            dictDir: File?,
            ruleNames: List<String>,
            lexiconName: String = "lexicon.txt",
            tokensName: String = "tokens.txt",
        ): VitsTtsEngine {
            val first = runCatching { createTts(modelDir, modelFile, dictDir, ruleNames, lexiconName, tokensName, withRules = true) }
            val tts = first.getOrNull() ?: createTts(modelDir, modelFile, dictDir, ruleNames, lexiconName, tokensName, withRules = false)
            return VitsTtsEngine(SafeOfflineTts(tts))
        }

        private fun createTts(
            modelDir: File,
            modelFile: String,
            dictDir: File?,
            ruleNames: List<String>,
            lexiconName: String,
            tokensName: String,
            withRules: Boolean,
        ): OfflineTts {
            val rules = if (withRules) {
                ruleNames
                    .map { File(modelDir, it) }
                    .filter { it.isFile }
                    .joinToString(",") { it.absolutePath }
            } else {
                ""
            }
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(modelDir, modelFile).absolutePath,
                        lexicon = File(modelDir, lexiconName).takeIf { it.isFile }?.absolutePath.orEmpty(),
                        tokens = File(modelDir, tokensName).absolutePath,
                        dictDir = dictDir?.takeIf { it.isDirectory }?.absolutePath ?: "",
                        noiseScale = 0.667f,
                        noiseScaleW = 0.8f,
                        lengthScale = 1.0f,
                    ),
                    // VITS 是逐句整段推理，2 线程在手机上容易跟不上播放速度，4 线程可让合成快于朗读、消除句间停顿。
                    numThreads = 4,
                    debug = false,
                    provider = "cpu",
                ),
                ruleFsts = rules,
                maxNumSentences = 1,
                silenceScale = 0.2f,
            )
            return OfflineTts(assetManager = null, config = config)
        }
    }
}

/**
 * 构建内置 Silero VAD（assets/voice/silero_vad.onnx）。
 * 阈值 0.6、最短语音 0.15 秒；[minSilenceDuration] 决定“停顿多久算说完一句”，
 * [maxSpeechDuration] 决定连续说话最迟多久强制切一段。
 */
fun createSileroVad(
    assets: AssetManager,
    minSilenceDuration: Float,
    maxSpeechDuration: Float,
    threshold: Float = 0.6f,
    minSpeechDuration: Float = 0.15f,
): Vad = Vad(
    assetManager = assets,
    config = VadModelConfig(
        sileroVadModelConfig = SileroVadModelConfig(
            model = VoiceModels.VAD_ASSET,
            threshold = threshold,
            minSilenceDuration = minSilenceDuration,
            minSpeechDuration = minSpeechDuration,
            windowSize = 512,
            maxSpeechDuration = maxSpeechDuration,
        ),
        sampleRate = FireRedAsr2CtcEngine.SAMPLE_RATE,
        numThreads = 1,
        provider = "cpu",
        debug = false,
    ),
)