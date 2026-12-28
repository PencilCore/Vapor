// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pencilcore.vapor.android.AppResolver
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.k2fsa.sherpa.onnx.GeneratedAudio
import studio.unl.vapor.OnlineAsrConfig
import studio.unl.vapor.OnlineTtsConfig
import studio.unl.vapor.VoiceSettings
import studio.unl.vapor.resources.ResourceManager
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.voice.VoiceModels.STREAM
import studio.unl.vapor.voice.correction.APP_LEXICON_WEIGHT
import studio.unl.vapor.voice.correction.AsrCorrector
import studio.unl.vapor.voice.correction.CorrectionContext
import studio.unl.vapor.voice.correction.CorrectionResult
import studio.unl.vapor.voice.correction.LexiconEntry
import studio.unl.vapor.voice.tts.ImportedTtsModel
import studio.unl.vapor.voice.tts.OnlineTtsEngine
import studio.unl.vapor.voice.tts.RemoteTtsConfig
import studio.unl.vapor.voice.tts.RemoteTtsEngine
import studio.unl.vapor.voice.tts.TtsModelPackage
import studio.unl.vapor.voice.tts.UserTtsModelManager
import studio.unl.vapor.voice.tts.Zonos3WebTtsEngine
import studio.unl.vapor.wake.WakeRuntime
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** 语音反馈的严重级别：决定输入框上方提示条的颜色。 */
enum class VoiceFeedbackSeverity {
    /** 没有可处理的内容等中性提醒。 */
    Info,
    /** 需要用户先完成的动作，如未下载模型 / 正在下载。 */
    Warning,
    /** 权限被拒、引擎加载失败、录音或识别失败。 */
    Error,
}

/** 输入框上方的一次性反馈：未下载模型、缺少权限、识别失败等。 */
data class VoiceFeedback(
    val message: String,
    val severity: VoiceFeedbackSeverity = VoiceFeedbackSeverity.Warning,
    val actionLabel: String? = null,
    /** 点击操作按钮时要打开并高亮的模型 id。 */
    val actionModelId: String? = null,
)

/** 播放协程里流转的一段音频分片（句子时间线在合成侧按实际帧数登记）。 */
private data class TtsPlaybackSlice(
    val audio: GeneratedAudio,
    val chunkIndex: Int,
)

/** 已送进 AudioTrack 的一个（或一段）chunk 的朗读时间线：按真实播放帧位置把句子逐句推进。 */
private data class SpokenChunk(
    val startFrame: Long,
    val sampleRate: Int,
    val sentences: List<String>,
    val cumulativeFractions: FloatArray,
    val totalWeight: Float,
    val learnRate: Boolean,
) {
    var frames: Long = 0L
    var complete: Boolean = false
}

/**
 * 离线语音总控：
 * - 模型选择下载 / 删除（[VoiceModelManager]，逐文件 SHA-256 校验 + 断点续传）
 * - 聊天框语音输入：
 *   * 下载了 Paraformer 流式模型 → 边说边出字实时回填输入框；每说完一句先由流式结果定稿显示，
 *     若还下载了 SenseVoice 整句模型，则由它在后台按句定稿并替换对应这一句（结果明显更短时保留流式文本）；
 *   * 只下载了 SenseVoice → 说话时只对当前这一句做预览识别，停顿后逐句定稿，停录只补最后一段；
 *   * 两个都没下载 → 不录音，给出「去下载」反馈；
 * - 助手消息朗读：按设置选中的合成引擎（Kokoro 中英双语 / VITS）合成 → AudioTrack 播放，可随时停止。
 * - 语音输入期间静音其他应用的媒体音量，朗读回复期间申请音频焦点让其他应用闪避（见 [VoiceAudioDucker]）。
 * 所有人声检测都由内置的 assets/voice/silero_vad.onnx 完成，不需要单独下载。
 */
class VoiceController(private val context: Context) {
    val models = VoiceModelManager(context)
    /** 用户自行导入的 TTS 模型包（ZIP / 文件夹）。 */
    val userTts = UserTtsModelManager(context)
    /** 统一资源仓库（设置 → 资源管理共用）。 */
    val resources: ResourceManager get() = ResourceManager.get(context)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            android.util.Log.e("VaporVoice", "语音协程未捕获异常", t)
        },
    )
    private val mainHandler = Handler(Looper.getMainLooper())
    private val offlineMutex = Mutex()
    private val audioDucker = VoiceAudioDucker(context)
    private var inputDuckToken: Any? = null

    var recording by mutableStateOf(false)
        private set
    var transcribing by mutableStateOf(false)
        private set
    /** 录音结束后仍在后台用整句模型校正上一句（边说边出字模式）。 */
    var correcting by mutableStateOf(false)
        private set
    var elapsedMs by mutableStateOf(0L)
        private set
    /** 这次录音是否会由内置 VAD 在说完后自动停止。 */
    var autoStopOnSilence by mutableStateOf(false)
        private set
    /** 当前这次语音输入是否边走字边回填（Paraformer 流式实时预览，或 SenseVoice 边说边刷新预览）。 */
    var streaming by mutableStateOf(false)
        private set
    /** 这次语音输入是否按住说话（按下开始、松开结束）；小帮手模式点按切换，为 false。 */
    var holdToTalk by mutableStateOf(false)
        private set
    /** 录音时的实时音量（0..1，带峰值衰减的平滑值），用于输入框里的声波反馈。 */
    var level by mutableStateOf(0f)
        private set

    var speaking by mutableStateOf(false)
        private set
    /** 慢引擎（ZONOS3-Mini WebGPU）首次加载进度，如「正在加载 ZONOS3-Mini 模型 42%（380 / 899 MB）」；就绪或失败后为 null。 */
    var ttsPreparing by mutableStateOf<String?>(null)
        private set
    var speakingPreview by mutableStateOf("")
        private set
    /** 当前正在朗读的句子原文（供朗读控制条展示，逐句播放时更新）。 */
    var speakingSentence by mutableStateOf("")
        private set
    /** 当前正在朗读的句子序号（从 0 开始，仅用于展示「第几句」与进度条）。 */
    var speakingIndex by mutableIntStateOf(0)
        private set
    /** 整段朗读的总句数；实时播报时文本还没写完，为 0 表示进度未知（不画进度条）。 */
    var speakingTotal by mutableIntStateOf(0)
        private set
    /** 是否处于「边生成边朗读」的实时会话中（阶段正文 / 回答随模型输出即时播报）。 */
    var liveSpeaking by mutableStateOf(false)
        private set

    var feedback by mutableStateOf<VoiceFeedback?>(null)
        private set

    /** 最近一次语音定稿的纠错结果（自动纠正 + 低置信候选），供界面反馈与自动发送判断。 */
    var lastCorrection by mutableStateOf<CorrectionResult?>(null)
        private set

    /** 调试追踪（实时语音操控模式挂上）：各关键点耗时回调；默认 null 不产生开销。 */
    var trace: ((String) -> Unit)? = null

    /**
     * 实时语音操控（L1 语音线）：说完后的短静音达到预定时间时回调一次，
     * 上层用它并发启动 L2 屏幕线预取界面树。持续说话/重新开口会重置，不回调。
     */
    var onSilenceTail: (() -> Unit)? = null

    /** 本次会话的 VAD 人声阈值（默认 0.6；实时语音操控模式用更低阈值提升小音量灵敏度）。 */
    private var sessionVadThreshold: Float = VAD_THRESHOLD_DEFAULT

    /** 本次会话说完后静音多久自动停止录音（默认 1800ms）。 */
    private var sessionAutoStopSilenceMs: Long = STREAM_AUTO_STOP_SILENCE_MS

    /** startListening 受理时刻，用于记录「受理→录音器真正开始采集」的启动耗时。 */
    @Volatile
    private var sessionAcceptedAt: Long = 0L

    private fun traceEvent(message: String) {
        runCatching { trace?.invoke(message) }
    }

    /** 语音槽位纠错器：词表用当前启动器里的应用名，首次真正用到时再构造（避免拖慢冷启动）。 */
    private val asrCorrector: AsrCorrector by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val apps = runCatching { AppResolver.launcherApps(context).map { it.second } }
            .getOrDefault(emptyList())
            .map { it.trim() }
            .filter { it.length in 2..24 }
            .distinct()
        AsrCorrector(apps.map { LexiconEntry(it, weight = APP_LEXICON_WEIGHT, source = "app") })
    }

    /** 最近确认（真正发出）的用户话语，旧话在前、新话在后，最多 5 条；用于纠错时做前文索引。 */
    private val recentConfirmedTexts = ArrayDeque<String>()

    /** 「语音忙」探针：录音 / 识别 / 后台校正 / 朗读任何一项进行中，语音唤醒服务都让出麦克风并暂停监听。 */
    private val voiceBusyProbe: () -> Boolean = { recording || transcribing || correcting || speaking || liveSpeaking }

    /** 最近一次语音活动（开始收音 / 加载识别或合成引擎 / 正在播音）的时间戳；空闲超过阈值后释放常驻模型。 */
    private val lastVoiceActivityAt = AtomicLong(0L)

    init {
        WakeRuntime.registerVoiceBusy(voiceBusyProbe)
        startIdleReleaser()
    }

    private var senseEngine: OfflineAsrEngine? = null
    private var senseEngineId: String? = null
    private var streamEngine: StreamingParaformerEngine? = null
    /** 当前已加载的合成引擎；同一时刻只保留一个，切换引擎或删除模型时释放。 */
    private var ttsEngine: TtsEngine? = null
    private var ttsEngineModelId: String? = null
    /**
     * 本地合成引擎的串行释放队列。sherpa-onnx 的 `generate()` 阻塞在 native 里时不可中断，
     * `release()` 必须等它跑完（见 VoiceEngines.kt 的 SafeOfflineTts）；而 releaseTts 可能从主线程调用，
     * 不能同步等，所以统一排到这条后台线程上。
     */
    private val ttsReleaseExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "VaporTtsRelease").apply { isDaemon = true }
    }

    private var listenJob: Job? = null
    private var correctionJob: Job? = null
    private var speakJob: Job? = null

    // ---- 边生成边朗读（实时朗读阶段输出）的会话状态 ----
    /** 正在朗读的句子队列：文本增量按句切好之后塞进来，播放协程逐句合成。 */
    private var liveChannel: Channel<String>? = null
    /** 当前实时朗读会话的归属标识：发起方凭它追加 / 结束自己的会话，旧会话不会误伤新会话。 */
    private var liveOwner: Any? = null
    /** 当前这段模型输出的标识（每一轮新的 AssistantMessage 换一个）；null 表示还没开始。 */
    private var liveToken: Any? = null
    /** 当前这段模型输出到目前为止的完整原文与已送去朗读的位置。 */
    private var liveRaw = StringBuilder()
    private var liveEmitted = 0
    /** 朗读预览累积（凑满 [PREVIEW_LENGTH] 字就停），供状态条与消息高亮匹配。 */
    private val livePreviewBuf = StringBuilder()
    /** 朗读会话代数：新一轮朗读开始后旧协程的收尾不能把新会话的状态清掉。 */
    @Volatile
    private var speechSession = 0

    @Volatile
    private var sessionSeq = 0L
    /** 本次语音会话开始时抓到的界面标签快照，供该会话内的纠错复用，避免每次定稿都去等主线程。 */
    @Volatile
    private var sessionScreenLabels: List<String> = emptyList()
    /** 本次语音会话的自定义热词与输入框草稿（会话开始时固定，供纠错词表使用）。 */
    @Volatile
    private var sessionHotwords: List<String> = emptyList()
    @Volatile
    private var sessionDraftText: String = ""
    @Volatile
    private var stopRecordingRequested = false
    @Volatile
    private var stopSpeakingRequested = false
    @Volatile
    private var activeTrack: AudioTrack? = null
    /** 朗读期间监听别的应用是否占用麦克风（占用就立刻闭嘴）。 */
    private val micConflictWatcher = MicConflictWatcher(context)
    private var micGuardJob: Job? = null

    fun isStreamAsrReady(): Boolean = models.isReady(STREAM)

    /**
     * 预热流式识别引擎 + VAD（实时语音操控模式一进去就调）：
     * 冷加载 Paraformer 要 ~2 秒，以前第一句开口时才开始加载，前 2 秒的话会被缓冲/误识别；
     * 提前在后台加载好，第一句起振时引擎已经就绪。同时把整句定稿引擎（SenseVoice）也热起来。
     */
    fun prewarmListening() {
        scope.launch {
            runCatching {
                if (models.isReady(STREAM)) {
                    streamEngine()
                    val vad = createSileroVad(
                        assets = context.assets,
                        minSilenceDuration = STREAM_VAD_SILENCE_SECONDS,
                        maxSpeechDuration = STREAM_VAD_MAX_SPEECH_SECONDS,
                        threshold = VAD_THRESHOLD_DEFAULT,
                        minSpeechDuration = VAD_MIN_SPEECH_SECONDS,
                    )
                    runCatching { vad.release() }
                }
            }
        }
        // 实时语音操控的整句定稿引擎（FireRedASR2 / SenseVoice）也一起预热：
        // 之前只热了流式引擎，第一句结束时才临时加载 FireRed，实测整句定稿多等 2.6 秒；
        // 提前和流式引擎并行加载，第一句收尾就能直接解码。低内存设备跳过，避免两份模型同时常驻。
        val wholeSpec = when {
            models.isReady(VoiceModels.ASR) -> VoiceModels.ASR
            models.isReady(VoiceModels.SENSE) -> VoiceModels.SENSE
            else -> null
        }
        if (wholeSpec != null && !isLowRamDevice()) {
            scope.launch {
                runCatching {
                    val at = System.currentTimeMillis()
                    senseEngine(wholeSpec)
                    traceEvent("预热整句定稿引擎 ${wholeSpec.title} 耗时=${System.currentTimeMillis() - at}ms")
                }.onFailure {
                    traceEvent("预热整句定稿引擎失败：${it.javaClass.simpleName}: ${it.message}")
                }
            }
        }
    }

    /** 整句定稿模型是否已就绪：传 asrModelId 时看选中的模型，不传时看默认 SenseVoice。 */
    fun isAsrReady(modelId: String? = null): Boolean = models.isReady(VoiceModels.asrById(modelId))

    /** 当前语音输入配置是否可用：在线收音看接口配置，离线收音看本地识别模型。 */
    fun canListen(settings: VoiceSettings?): Boolean {
        val normalized = settings?.normalized() ?: return isStreamAsrReady() || isAsrReady()
        if (normalized.isOnlineAsr) return normalized.onlineAsr.isConfigured()
        return isStreamAsrReady() || isAsrReady(normalized.asrModelId)
    }

    /** 设置里选中的合成引擎是否已就绪：在线语音看接口配置；离线下内置模型看资源下载，导入模型看本地目录，远端服务看地址配置。 */
    fun isTtsReady(modelId: String? = null, settings: VoiceSettings? = null): Boolean {
        if (settings != null && settings.isOnlineTts) return settings.onlineTts.normalized().isConfigured()
        val id = modelId ?: VoiceModels.KOKORO_TTS_ID
        if (VoiceModels.isRemoteTtsId(id)) return settings?.remoteTts?.normalized()?.isConfigured() == true
        if (VoiceModels.isUserTtsId(id)) {
            val imported = userTts.byId(id) ?: return false
            return imported.packageInfo.isLocallyPlayable() && userTts.dirOf(imported).isDirectory
        }
        return models.isReady(VoiceModels.ttsById(id))
    }

    /** 某个合成引擎是否已就绪（供 UI 逐项判断）。 */
    fun isTtsModelReady(spec: VoiceModelSpec): Boolean = models.isReady(spec)
    /** VAD 已随安装包内置，始终可用。 */
    fun isVadReady(): Boolean = true

    /** 进入聊天页后后台预热主识别引擎，避免第一次点麦克风才开始加载模型。 */
    fun prewarmAsr(settings: VoiceSettings? = null) {
        val streamReady = isStreamAsrReady()
        val offlineSpec = VoiceModels.asrById(settings?.normalized()?.asrModelId)
        val senseReady = models.isReady(offlineSpec)
        if (!streamReady && !senseReady) return
        scope.launch {
            runCatching {
                if (streamReady) {
                    streamEngine()
                    // 两个模型都下载了：把选中的整句定稿引擎也预热，第一句定稿时不用临时加载模型；
                    // 低内存设备跳过，别为了预热让两份模型同时常驻内存。
                    if (senseReady && !isLowRamDevice()) senseEngine(offlineSpec)
                } else {
                    senseEngine(offlineSpec)
                }
            }
        }
    }

    private fun isLowRamDevice(): Boolean =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true

    fun dismissFeedback() {
        feedback = null
    }

    /** 记录一条用户确认发送的文本（自动去重、只留最近 5 条），供后续语音识别纠错做前文索引。 */
    @Synchronized
    fun rememberConfirmedText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        if (recentConfirmedTexts.lastOrNull() == text) return
        recentConfirmedTexts.addLast(text)
        while (recentConfirmedTexts.size > 5) recentConfirmedTexts.removeFirst()
    }

    /** 纠错上下文：本次会话开始时的界面快照 + 自定义热词 + 输入框草稿 + 最近已确认的用户话语（新的在前）。 */
    private fun buildCorrectionContext(): CorrectionContext = CorrectionContext(
        screenTexts = sessionScreenLabels,
        recentConfirmedTexts = synchronized(this) { recentConfirmedTexts.toList().asReversed() },
        userHotwords = sessionHotwords,
        draftText = sessionDraftText,
    )

    /** 无障碍已连接时读取主屏其他应用的短标签；读取放主线程并给 120ms 上限，读不到或超时直接放弃。只在会话开始时异步抓一次。 */
    private fun currentScreenLabels(): List<String> {
        if (!VaporAccessibilityService.isConnected()) return emptyList()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // 只在这一刻短暂升到完整订阅（抓完马上还回省电档）：整个录音会话期间保持完整订阅会被
            // 聊天/内容类富界面应用的 WINDOW_CONTENT_CHANGED 事件洪流拖卡主线程，界面树/字幕/工具全都变慢。
            return runCatching {
                VaporAccessibilityService.holdRich("voice_labels")
                try {
                    VaporAccessibilityService.activeScreenLabels()
                } finally {
                    VaporAccessibilityService.releaseRich("voice_labels")
                }
            }.getOrDefault(emptyList())
        }
        val latch = CountDownLatch(1)
        var labels: List<String> = emptyList()
        val posted = mainHandler.post {
            labels = runCatching {
                VaporAccessibilityService.holdRich("voice_labels")
                try {
                    VaporAccessibilityService.activeScreenLabels()
                } finally {
                    VaporAccessibilityService.releaseRich("voice_labels")
                }
            }.getOrDefault(emptyList())
            latch.countDown()
        }
        if (posted) runCatching { latch.await(120, TimeUnit.MILLISECONDS) }
        return labels
    }

    /**
     * 对定稿文本做槽位纠错并返回纠正后的文本；同时把结果发到主线程更新 [lastCorrection] 与提示条。
     * 任何异常都退回原文，绝不阻塞或打断识别主流程。
     */
    private fun correctFinalText(raw: String, session: Long): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return raw
        val result = runCatching { asrCorrector.correct(trimmed, buildCorrectionContext()) }.getOrNull() ?: return raw
        postMain {
            if (sessionSeq != session) return@postMain
            lastCorrection = result
            when {
                result.hasUncertainty -> {
                    feedback = VoiceFeedback(
                        result.confirmationPrompt() ?: "语音识别有不确定词，请先确认后再发送",
                        severity = VoiceFeedbackSeverity.Warning,
                    )
                }
                result.applied.isNotEmpty() -> {
                    val changes = result.applied.joinToString("；") { "${it.original} → ${it.replacement}" }
                    feedback = VoiceFeedback("已按词表纠正：$changes", severity = VoiceFeedbackSeverity.Info)
                }
                // 这一次没问题：清掉此前分句留下的低置信/纠错提示，避免提示与定稿不一致。
                else -> feedback = null
            }
        }
        return result.correctedText
    }

    // ---------------------------------------------------------------- 模型管理

    fun downloadModel(spec: VoiceModelSpec) {
        if (speaking || liveSpeaking) stopSpeaking()
        feedback = null
        models.download(spec)
    }

    fun deleteModel(spec: VoiceModelSpec) {
        when (spec.kind) {
            VoiceModelKind.STREAMING_ASR -> {
                if (recording || transcribing) cancelListening()
                releaseStreamEngine()
            }
            VoiceModelKind.ASR -> {
                if (recording || transcribing) cancelListening()
                releaseSenseEngineDeferred()
            }
            VoiceModelKind.TTS -> {
                stopSpeaking()
                releaseTts(spec.id)
            }
            // 唤醒引擎归语音唤醒前台服务所有：服务循环发现模型被删会自行释放引擎并等待重新下载。
            VoiceModelKind.KWS -> Unit
        }
        models.delete(spec)
    }

    // ---------------------------------------------------------------- 语音输入

    /** 麦克风权限被拒或不可用时给出提示。 */
    fun reportMicUnavailable() {
        feedback = VoiceFeedback(
            "没有麦克风权限，无法语音输入；请在系统设置里允许 Vapor 使用麦克风",
            severity = VoiceFeedbackSeverity.Error,
        )
    }

    /**
     * 开始一次语音输入。模型未下载时不录音，直接给出「未下载」反馈（带「去下载」动作）。
     * [onUpdate] 会在主线程被调用：边说边出字期间传入当前累计文本，定稿 / 后台校正后也会再次传入最新全文；
     * 取消时不会再调用。调用方应把文本接在开始录音前的输入框内容后面。
     * [draftText] 是开始录音前输入框里已有的草稿（抽专名候选用），[hotwords] 是设置里的自定义热词。
     */
    fun startListening(
        silenceAutoStop: Boolean = true,
        pressAndHold: Boolean = false,
        draftText: String = "",
        hotwords: List<String> = emptyList(),
        voiceSettings: VoiceSettings? = null,
        /** VAD 人声阈值（null = 默认 0.6）；调低更容易检出小声/远场说话。 */
        vadThreshold: Float? = null,
        /** 说完后连续静音多久自动收尾（null = 默认 1800ms）；调短更快进入识别定稿。 */
        autoStopSilenceMs: Long? = null,
        /**
         * 收尾是否做「整句合并」（SenseVoice 整句定稿替换流式结果 + 拼音/字形模糊纠错）。
         * 传 false 时：流式识别出什么就是什么，flush 回来的退化文本（纯标点/明显变短）直接保留已显示的中间字幕，
         * 不做整句重识别覆盖、不做模糊纠错。实时语音操控模式传 false。
         */
        finalMerge: Boolean = true,
        /**
         * 整句定稿（实时语音操控模式）：流式 Paraformer 只负责边说边出字幕，录音截断后把整段音频交给
         * 已安装的整句高精度模型（优先 FireRedASR2-CTC，其次设置里选的整句模型）定稿，以整句结果为准；
         * 不做按句槽位覆盖、不做模糊纠错。
         */
        wholeUtteranceFinal: Boolean = false,
        onUpdate: (String) -> Unit,
    ) {
        if (recording || transcribing) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            reportMicUnavailable()
            return
        }
        val normalizedSettings = voiceSettings?.normalized()
        val onlineAsr = normalizedSettings?.takeIf { it.isOnlineAsr }?.let { cfg ->
            cfg.onlineAsr.normalized().takeIf { it.isConfigured() }
        }
        if (normalizedSettings != null && normalizedSettings.isOnlineAsr && onlineAsr == null) {
            feedback = VoiceFeedback(
                "请先在「设置 → 语音」配置在线收音（服务地址与模型名）",
                VoiceFeedbackSeverity.Warning,
            )
            return
        }
        val streamReady = onlineAsr == null && isStreamAsrReady()
        val configuredSpec = VoiceModels.asrById(normalizedSettings?.asrModelId)
        // 实时语音操控：整句定稿优先用 FireRedASR2-CTC（已安装时），否则退回设置的整句模型（如 SenseVoice）。
        val offlineSpec = if (wholeUtteranceFinal && onlineAsr == null && models.isReady(VoiceModels.ASR)) {
            VoiceModels.ASR
        } else {
            configuredSpec
        }
        val offlineReady = onlineAsr == null && models.isReady(offlineSpec)
        if (onlineAsr == null && !streamReady && !offlineReady) {
            feedback = missingAsrFeedback()
            return
        }
        // 开始录音前先闭嘴：也包括还没出声、正在等模型吐字的实时朗读会话。
        if (speaking || liveSpeaking) stopSpeaking()
        feedback = null
        lastCorrection = null
        stopRecordingRequested = false
        markVoiceActivity()
        elapsedMs = 0L
        level = 0f
        // 离线两种模式都边说边出字：Paraformer 流式直出；只装了 SenseVoice 时由它在录音期间反复识别当前整段做预览。
        // 在线收音是整段上传转写，录音期间只有声波与计时，没有实时文字预览。
        streaming = onlineAsr == null
        holdToTalk = pressAndHold
        autoStopOnSilence = silenceAutoStop
        sessionVadThreshold = (vadThreshold ?: VAD_THRESHOLD_DEFAULT).coerceIn(0.05f, 0.95f)
        sessionAutoStopSilenceMs = (autoStopSilenceMs ?: STREAM_AUTO_STOP_SILENCE_MS).coerceIn(300L, 10_000L)
        recording = true
        correcting = false
        traceEvent(
            "startListening 受理：模式=" + when {
                onlineAsr != null -> "在线整段"
                streamReady -> "流式Paraformer"
                else -> "整句SenseVoice"
            } + "，VAD阈值=$sessionVadThreshold，静音收尾=${sessionAutoStopSilenceMs}ms，recording=true 已置位",
        )
        beginInputDuck()
        sessionAcceptedAt = System.currentTimeMillis()
        val session = ++sessionSeq
        // 界面标签在会话开始时抓一次快照（异步，不阻塞录音）：录音中途切句纠错时不再去等主线程。
        sessionScreenLabels = emptyList()
        sessionDraftText = draftText
        sessionHotwords = hotwords
        // finalMerge=false（实时语音操控）不用整句纠错，也就不需要在录音起振同时抓无障碍界面标签，
        // 免得 holdRich 与录音器起振抢无障碍服务，把起录和首条字幕拖慢。
        if (finalMerge) {
            scope.launch {
                val labels = currentScreenLabels()
                if (sessionSeq == session) sessionScreenLabels = labels
            }
        }
        listenJob?.cancel()
        // 上一轮的整段重识别还在跑就让路，别和新的流式解码抢 CPU。
        correctionJob?.cancel()
        correctionJob = null
        listenJob = scope.launch {
            when {
                onlineAsr != null -> runOnlineSession(session, onlineAsr, onUpdate, silenceAutoStop)
                streamReady -> runStreamingSession(session, onUpdate, silenceAutoStop, offlineSpec, finalMerge, wholeUtteranceFinal)
                else -> runBatchSession(session, onUpdate, silenceAutoStop, offlineSpec)
            }
        }
    }

    /** 再点一次麦克风：结束录音并定稿（流式模式会冲刷尾部再出最终文本）。 */
    fun stopListening() {
        if (recording) stopRecordingRequested = true
    }

    /** 取消本次语音输入：不再回填任何文本。 */
    fun cancelListening() {
        sessionSeq++
        stopRecordingRequested = true
        listenJob?.cancel()
        listenJob = null
        correctionJob?.cancel()
        correctionJob = null
        postMain {
            recording = false
            transcribing = false
            correcting = false
            elapsedMs = 0L
            autoStopOnSilence = false
            streaming = false
            level = 0f
            endInputDuck()
        }
    }

    /** 语音输入开始时静音其他应用的媒体音量；识别收尾结束或取消时恢复。 */
    private fun beginInputDuck() {
        // 上一次会话若因异常没走到收尾，先释放旧 token，避免媒体音量一直被静音。
        endInputDuck()
        // 注意：语音输入会话期间**不**再长期持完整无障碍订阅（原 holdRich("voice")）。
        // 完整订阅会订阅 WINDOW_CONTENT_CHANGED 等高频事件、并让节点树暴涨，听写时主线程被拖死，
        // 字幕/定稿延迟好几秒、界面树也慢。抓界面标签改为 currentScreenLabels() 里短暂升档后立即归还。
        val token = Any()
        inputDuckToken = token
        audioDucker.acquire(token, muteMediaVolume = true)
    }

    private fun endInputDuck() {
        val token = inputDuckToken ?: return
        inputDuckToken = null
        audioDucker.release(token)
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(sampleRate: Int): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // 声道内部缓冲留 2 秒：冷启动加载识别模型（Paraformer ~1s）期间麦克风已开始采集，
        // 缓冲足够大才不会把用户开口的头几个字冲掉（之前只有 0.4 秒，必丢首字）。
        val bufferBytes = maxOf(minBuffer, sampleRate * 2 * 2)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrNull()
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder?.release() }
            return null
        }
        return recorder
    }

/**
     * 流式模式：Paraformer 边说边出字 + VAD 切句。
     * 每切出一句立刻定稿显示，同时把这一句的音频交给 SenseVoice 在后台整句定稿（逐句替换，不再等停录后整段重识别）；
     * 松手时按 [StopTailPolicy] 补录尾音，并把最后一句也送去定稿。
     */
    @SuppressLint("MissingPermission")
    private suspend fun runStreamingSession(
        session: Long,
        onUpdate: (String) -> Unit,
        silenceAutoStop: Boolean,
        offlineSpec: VoiceModelSpec,
        finalMerge: Boolean,
        wholeUtteranceFinal: Boolean = false,
    ) = coroutineScope {
        val sampleRate = StreamingParaformerEngine.SAMPLE_RATE
        val window = 512
        val sensePrerollSamples = sampleRate * SENSE_PREROLL_MS / 1000
        val recorder = openRecorder(sampleRate)
        if (recorder == null) {
            failListening("无法启动录音，请检查麦克风是否被其他应用占用", session)
            return@coroutineScope
        }
        // 先把录音开起来：引擎初始化期间麦克风已经开始采集，避免用户开口的前几秒被吞掉。
        try {
            recorder.startRecording()
        } catch (e: Exception) {
            runCatching { recorder.release() }
            failListening("无法启动录音，请检查麦克风是否被其他应用占用", session)
            return@coroutineScope
        }
        traceEvent("录音器已开始采集（${sampleRate}Hz，受理→起录 ${System.currentTimeMillis() - sessionAcceptedAt}ms）")
        val engine = try {
            streamEngine()
        } catch (e: Exception) {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            failListening("流式识别模型加载失败：${e.message ?: "未知错误"}", session)
            return@coroutineScope
        }
        traceEvent("流式识别引擎就绪")
        val offlineReady = models.isReady(offlineSpec)
        val vad = runCatching {
            createSileroVad(
                assets = context.assets,
                minSilenceDuration = STREAM_VAD_SILENCE_SECONDS,
                maxSpeechDuration = STREAM_VAD_MAX_SPEECH_SECONDS,
                threshold = sessionVadThreshold,
                minSpeechDuration = VAD_MIN_SPEECH_SECONDS,
            )
        }.getOrNull()
        if (vad == null) postMain { if (sessionSeq == session) autoStopOnSilence = false }
        traceEvent("VAD 就绪（threshold=$sessionVadThreshold，切句静音=${STREAM_VAD_SILENCE_SECONDS}s）")

        val stream = engine.createStream()
        val state = StreamSession(session, onUpdate)
        val agc = MicAgc()
        val shortBuffer = ShortArray(1024)
        val pending = FloatArray(window)
        var pendingFill = 0
        // 整场录音（AGC 后）：按句切给 SenseVoice 定稿，不再等停录后整段重识别。
        val sessionSamples = SampleBuffer(sampleRate * 70)

        // 每句的 SenseVoice 定稿队列：按序处理，先说的句子先替换；只替换对应槽位，不会改到别的句子。
        // finalMerge=false（实时语音操控）时整条整句合并/模糊纠错链路都不启用：流式结果就是最终结果。
        val senseJobs: Channel<SenseJob>? = if (finalMerge && offlineReady) Channel(Channel.UNLIMITED) else null
        val senseWorker = senseJobs?.let { jobs ->
            launch {
                val loadAt = System.currentTimeMillis()
                val offline = runCatching { senseEngine(offlineSpec) }.getOrElse { err ->
                    traceEvent("SenseVoice 引擎加载失败（${offlineSpec.id}）：${err.javaClass.simpleName}: ${err.message}")
                    android.util.Log.w("VaporVoice", "sense engine load failed", err)
                    return@launch
                }
                traceEvent("SenseVoice 引擎就绪（加载 ${System.currentTimeMillis() - loadAt}ms）")
                for (job in jobs) {
                    if (sessionSeq != session) break
                    val startedDecode = System.currentTimeMillis()
                    val raw = runCatching {
                        offlineMutex.withLock {
                            offline.transcribe(padForOfflineAsr(job.audio, sampleRate), sampleRate)
                        }
                    }.getOrElse { err ->
                        traceEvent("SenseVoice 识别出错 slot=${job.slot}：${err.javaClass.simpleName}: ${err.message}")
                        ""
                    }.trim()
                    val costMs = System.currentTimeMillis() - startedDecode
                    android.util.Log.i(
                        "VaporVoice",
                        "sense sentence ${job.slot} [${offlineSpec.id}]: ${job.audio.size * 1000 / sampleRate}ms audio in ${costMs}ms",
                    )
                    if (sessionSeq != session) break
                    val cleaned = if (raw.isNotEmpty()) {
                        cleanOfflineResult(collapseRepeats(raw), offlineSpec.id)
                    } else {
                        ""
                    }
                    traceEvent("SenseVoice 整句定稿 slot=${job.slot} 耗时=${costMs}ms（录音 ${job.audio.size * 1000 / sampleRate}ms）→「$cleaned」")
                    if (cleaned.isNotEmpty()) {
                        android.util.Log.i("VaporVoice", "sense result [${offlineSpec.id}]: $cleaned")
                        state.replaceSegment(job.slot, cleaned)
                    }
                }
            }
        }

        val startedAt = System.currentTimeMillis()
        var lastTick = startedAt
        var lastLevelTick = startedAt
        var smoothedLevel = 0f
        // 最近一次 VAD 判定为“正在说话”的时刻（喂的是 AGC 之前的原始采样），用于说完自动停止与松手补尾音。
        var lastSpeechAt = 0L
        var firstSpeechAt = 0L
        // 原始能量（AGC 前）判停：Silero VAD 的 isSpeechDetected 带 hangover，只靠它会让「说完」被拖慢最多 1 秒。
        // 能量一掉下去就是真的说完了，静音计时从能量最后一次超过自适应门限开始算。
        var rawFloor = 0f
        var agcFloor = 0f
        var lastLoudAt = 0L
        var energySpeechSeen = false
        var energyLogged = false
        // 本次会话里第一段/最后一段人声在 sessionSamples 里的样本下标：整句定稿只截这一段，
        // 不再把开头十几秒静音也喂给 FireRedASR2（否则又慢又容易吐空/误识）。
        var firstVoiceSample = -1
        var lastVoiceSample = -1
        // ---- L1 语音线：静音确认窗口里并发预定稿（整句模型），避免说完后再空等一次完整解码 ----
        // 只在“纯静音已经持续一段时间”后启动；用户重新开口则自然淘汰旧版本（按 lastVoiceSample 对齐）。
        val speculativeSilenceMs = 300L
        val specLock = Any()
        var specJob: Job? = null
        var specForVoice = -1
        var specVoiceSample = -1
        var specText: String? = null
        var tailSignaled = false

        suspend fun decodeWholeSpan(firstVoice: Int, lastVoice: Int, endSample: Int): Triple<String, Long, Long> {
            val pre = sampleRate * 300 / 1000
            val post = sampleRate * 450 / 1000
            val from = (firstVoice - pre).coerceAtLeast(0)
            val to = (lastVoice + post).coerceAtMost(endSample)
            val span = sessionSamples.copyRange(from, to)
            val audio = trimSilence(span, sampleRate)
            val audioMs = audio.size * 1000L / sampleRate
            if (audio.size < sampleRate * 0.15f) return Triple("", 0L, audioMs)
            val started = System.currentTimeMillis()
            val raw = runCatching {
                val offline = senseEngine(offlineSpec)
                val input = if (offlineSpec.id == VoiceModels.ASR_ID) audio else padForOfflineAsr(audio, sampleRate)
                offlineMutex.withLock { offline.transcribe(input, sampleRate) }
            }.onFailure {
                traceEvent("整句定稿识别出错（${offlineSpec.id}）：${it.javaClass.simpleName}: ${it.message}")
            }.getOrNull()?.trim().orEmpty()
            val costMs = System.currentTimeMillis() - started
            val cleaned = if (raw.isNotEmpty()) cleanOfflineResult(collapseRepeats(raw), offlineSpec.id).trim() else ""
            return Triple(cleaned, costMs, audioMs)
        }
        // 松手后补录的状态：stopRequestedAt 为 0 表示用户还没要求停止。
        var stopRequestedAt = 0L
        var tailCaptureMs = 0L
        var lastCutSample = 0
        var error: String? = null
        try {
            loop@ while (sessionSeq == session) {
                if (stopRecordingRequested && stopRequestedAt == 0L) {
                    stopRequestedAt = System.currentTimeMillis()
                    tailCaptureMs = StopTailPolicy.tailMs(stopRequestedAt, lastSpeechAt)
                }
                if (stopRequestedAt != 0L && System.currentTimeMillis() - stopRequestedAt >= tailCaptureMs) break@loop
                val read = recorder.read(shortBuffer, 0, shortBuffer.size)
                if (read <= 0) break
                val amplitude = rmsLevel(shortBuffer, read)
                smoothedLevel = maxOf(amplitude, smoothedLevel * 0.74f)
                var offset = 0
                while (offset < read) {
                    val take = minOf(window - pendingFill, read - offset)
                    var i = 0
                    while (i < take) {
                        pending[pendingFill + i] = shortBuffer[offset + i] / 32768f
                        i++
                    }
                    pendingFill += take
                    offset += take
                    if (pendingFill == window) {
                        pendingFill = 0
                        // 先用 AGC 之前的原始采样算能量，作为「说完立刻截断」的判据。
                        var rawSum = 0.0
                        for (i in 0 until window) {
                            val v = pending[i]
                            rawSum += v * v
                        }
                        val rawRms = kotlin.math.sqrt(rawSum / window).toFloat()
                        val nowEnergy = System.currentTimeMillis()
                        val windowStartSample = sessionSamples.size
                        // 底噪只跟踪更安静的方向（快降慢升）：实时语音操控（wholeUtteranceFinal）门限从 max(0.02, 底噪×2.2)
                        // 降到 max(0.008, 底噪×1.8)；实测轻声/远场原始 RMS 只有 0.01~0.02，旧门限根本不会点亮人声。
                        rawFloor = if (rawFloor <= 0f) rawRms else minOf(rawRms, rawFloor * 1.02f + 0.0002f)
                        val energyThreshold = if (wholeUtteranceFinal) {
                            maxOf(0.008f, rawFloor * 1.8f)
                        } else {
                            maxOf(0.02f, rawFloor * 2.2f)
                        }
                        if (rawRms >= energyThreshold) {
                            lastLoudAt = nowEnergy
                            if (firstVoiceSample < 0) firstVoiceSample = windowStartSample
                            lastVoiceSample = windowStartSample + window
                            if (!energySpeechSeen) {
                                energySpeechSeen = true
                                if (!energyLogged) {
                                    energyLogged = true
                                    traceEvent("能量检测到人声（原始RMS=${"%.3f".format(rawRms)}，门限=${"%.3f".format(energyThreshold)}）")
                                }
                            }
                        }
                        // VAD 用 AGC 之前的原始采样：增益抬高底噪会让 VAD 误触发、把句子切碎。
                        if (vad != null) {
                            vad.acceptWaveform(pending.copyOf())
                            if (vad.isSpeechDetected()) {
                                val nowSpeech = System.currentTimeMillis()
                                lastSpeechAt = nowSpeech
                                // 只记录人声范围，不覆盖能量判停时刻：Silero 带 1s hangover，覆盖会把「说完」拖慢。
                                if (firstVoiceSample < 0) firstVoiceSample = windowStartSample
                                lastVoiceSample = windowStartSample + window
                                if (firstSpeechAt == 0L) {
                                    firstSpeechAt = nowSpeech
                                    traceEvent("VAD 首次检测到人声（音量=${"%.2f".format(rmsLevel(shortBuffer, read))}）")
                                }
                            }
                        }
                        agc.process(pending)
                        // 第二道「轻声」门限（仅实时语音操控）：在 AGC 之后的采样上再算一次能量（AGC 会把小声抬到 0.05~0.09）。
                        // 原始 RMS 低于 0.008 的耳语/远场，靠这一道也能检出并触发静音收尾。
                        if (wholeUtteranceFinal) {
                            var agcSum = 0.0
                            for (i in 0 until window) {
                                val v = pending[i]
                                agcSum += v * v
                            }
                            val agcRms = kotlin.math.sqrt(agcSum / window).toFloat()
                            agcFloor = if (agcFloor <= 0f) agcRms else minOf(agcRms, agcFloor * 1.02f + 0.0002f)
                            val agcThreshold = maxOf(0.015f, agcFloor * 2.0f)
                            if (agcRms >= agcThreshold) {
                                lastLoudAt = nowEnergy
                                if (firstVoiceSample < 0) firstVoiceSample = windowStartSample
                                lastVoiceSample = windowStartSample + window
                                if (!energySpeechSeen) {
                                    energySpeechSeen = true
                                    if (!energyLogged) {
                                        energyLogged = true
                                        traceEvent("AGC 能量检测到轻声人声（增益后RMS=${"%.3f".format(agcRms)}，门限=${"%.3f".format(agcThreshold)}，原始RMS=${"%.3f".format(rawRms)}）")
                                    }
                                }
                            }
                        }
                        engine.acceptWaveform(stream, pending)
                        sessionSamples.add(pending)
                        if (vad != null && !vad.empty()) {
                            val segment = vad.front()
                            val segmentSamples = segment.samples.size
                            vad.pop()
                            // 这一句到此结束：流式结果立刻定稿，同时把本句音频交给 SenseVoice 在后台整句定稿。
                            val text = engine.decodeReady(stream)
                            engine.reset(stream)
                            val slot = state.endSentence(text)
                            val end = sessionSamples.size
                            lastCutSample = end
                            if (slot >= 0 && senseJobs != null) {
                                val from = (end - segmentSamples - sensePrerollSamples).coerceAtLeast(0)
                                senseJobs.trySend(SenseJob(slot, sessionSamples.copyRange(from, end)))
                            }
                        }
                    }
                }
                state.preview(engine.decodeReady(stream))
                val now = System.currentTimeMillis()
                // 说完自动结束：优先用原始能量判停（能量掉下去即视为说完，不受 VAD hangover 拖累）；
                // 只有全程没触发能量门限（极小声）时才退回 VAD 的 lastSpeechAt。
                val voiceRefAt = if (energySpeechSeen) lastLoudAt else lastSpeechAt
                val silenceMs = if (voiceRefAt > 0L) now - voiceRefAt else 0L
                // L1/L2 两条并发线：静音达到预定时间（还没到最终收尾）时提前启动整句预定稿和界面树预取；
                // 用户重新开口（silenceMs 掉回 0）会重置，旧预定稿因 lastVoiceSample 不一致自动作废。
                if (wholeUtteranceFinal) {
                    if (silenceMs < 150L) tailSignaled = false
                    if (offlineReady && silenceAutoStop && voiceRefAt > 0L &&
                        silenceMs >= speculativeSilenceMs && firstVoiceSample >= 0 && lastVoiceSample > firstVoiceSample
                    ) {
                        if (!tailSignaled) {
                            tailSignaled = true
                            runCatching { onSilenceTail?.invoke() }
                            traceEvent("静音 ${silenceMs}ms：并发触发 L2 屏幕预取 + L1 整句预定稿")
                        }
                        if (specJob?.isActive != true && specForVoice != lastVoiceSample) {
                            val voiceAtLaunch = lastVoiceSample
                            val firstAtLaunch = firstVoiceSample
                            val endAtLaunch = sessionSamples.size
                            specForVoice = voiceAtLaunch
                            specJob = launch {
                                val (text, cost, audioMs) = decodeWholeSpan(firstAtLaunch, voiceAtLaunch, endAtLaunch)
                                synchronized(specLock) {
                                    specText = text
                                    specVoiceSample = voiceAtLaunch
                                }
                                traceEvent("L1 预定稿耗时=${cost}ms（录音 ${audioMs}ms）→「$text」")
                            }
                        }
                    }
                }
                if (silenceAutoStop && voiceRefAt > 0L && now - voiceRefAt >= sessionAutoStopSilenceMs) {
                    traceEvent("静音收尾：说完→停止录音 ${now - voiceRefAt}ms（能量判停=${energySpeechSeen}，阈值 ${sessionAutoStopSilenceMs}ms）")
                    break@loop
                }
                if (now - lastTick >= 100L) {
                    lastTick = now
                    postMain { if (sessionSeq == session) elapsedMs = now - startedAt }
                }
                if (now - lastLevelTick >= 50L) {
                    lastLevelTick = now
                    val snapshot = smoothedLevel.coerceIn(0f, 1f)
                    postMain { if (sessionSeq == session) level = snapshot }
                }
                if (now - startedAt >= MAX_RECORD_MS_STREAM) break@loop
            }
            // 把不足一个 VAD 窗口的尾巴也喂给识别器。
            if (pendingFill > 0) {
                val tail = pending.copyOf(pendingFill)
                agc.process(tail)
                engine.acceptWaveform(stream, tail)
                sessionSamples.add(tail)
                pendingFill = 0
            }
        } catch (e: Exception) {
            error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { vad?.release() }
        }

        if (sessionSeq != session) {
            senseJobs?.close()
            runCatching { stream.release() }
            return@coroutineScope
        }
        if (error != null) {
            senseJobs?.close()
            runCatching { stream.release() }
            failListening("录音出错：$error", session)
            return@coroutineScope
        }
        postMain {
            if (sessionSeq == session) {
                recording = false
                transcribing = true
                correcting = senseJobs != null
                level = 0f
            }
        }
        traceEvent("录音结束→开始转写定稿（flush 尾音；${if (senseJobs != null) "逐句定稿" else "等待整句定稿"}）")
        // flush 会补一段静音让流式模型吐出最后几个字；flush 出错时退回当前预览文本。
        val tailText = runCatching { engine.flush(stream) }.getOrNull()
        traceEvent("流式引擎 flush 完成")
        runCatching { stream.release() }
        val tailSlot = state.endSentence(tailText ?: "")
        if (senseJobs != null) {
            if (tailSlot >= 0) {
                val end = sessionSamples.size
                val from = (lastCutSample - sensePrerollSamples).coerceAtLeast(0)
                // 最后一句的音频从上次切句之后算起（前面多带 0.25s 前导）；裁掉首尾静音后太短就不送。
                val tailAudio = trimSilence(sessionSamples.copyRange(from, end), sampleRate)
                if (tailAudio.size >= sampleRate * 0.2f) senseJobs.trySend(SenseJob(tailSlot, tailAudio))
            }
            senseJobs.close()
            senseWorker?.join()
            traceEvent("SenseVoice 整句定稿全部返回")
        }
        if (sessionSeq != session) return@coroutineScope

        // 实时语音操控：整段录音交给整句高精度模型（FireRedASR2-CTC / SenseVoice）定稿，以它为准。
        var wholeFinal: String? = null
        if (wholeUtteranceFinal && offlineReady) {
            var reusedSpec = false
            val usableVoice = firstVoiceSample >= 0 && lastVoiceSample > firstVoiceSample
            // 预定稿人声末点允许比最终末点落后最多 0.9 秒：静音尾的轻微尾音/呼吸会让 lastVoiceSample 继续往前走几十到几百毫秒，
            // 之前要求逐采样严格相等，导致日志里每句预定稿都被判“旧人声末点”作废，并发完全白跑。
            val specTailGap = if (usableVoice && specForVoice > 0) lastVoiceSample - specForVoice else Int.MAX_VALUE
            val specAcceptable = usableVoice && specTailGap in 0..(sampleRate * 9 / 10)
            if (specJob != null && !specAcceptable) {
                traceEvent("L1 预定稿落后太多（预定稿末点=$specForVoice，当前末点=$lastVoiceSample），取消并回退常规定稿")
                specJob?.cancel()
            }
            val pendingSpec = specJob?.takeIf { specAcceptable }
            if (pendingSpec != null) {
                // L1 语音线：静音到 300ms 时就启动的预定稿；收尾时等它最多 1.2s，成功后直接复用，不再重新解码。
                withTimeoutOrNull(1200L) { pendingSpec.join() }
                val (textAt, voiceAt) = synchronized(specLock) { specText to specVoiceSample }
                if (voiceAt == specForVoice && !pendingSpec.isActive) {
                    if (!textAt.isNullOrEmpty()) {
                        wholeFinal = textAt
                        reusedSpec = true
                        traceEvent("整句定稿复用 L1 预定稿（${offlineSpec.title}，尾差 ${specTailGap.coerceAtLeast(0)} 采样）→「$textAt」（收尾未重新解码）")
                    } else {
                        traceEvent("L1 预定稿为空，回退常规整句定稿")
                    }
                } else {
                    traceEvent("L1 预定稿不可用（预定稿末点=$voiceAt，期望=$specForVoice，active=${pendingSpec.isActive}），回退常规整句定稿")
                    pendingSpec.cancel()
                }
            }
            if (!reusedSpec) {
                val allSamples = sessionSamples.toFloatArray()
                // 只截真正有人声的那段（前后各留 0.3s / 0.45s 余量），避免把等待期间十几秒静音喂给整句模型。
                val voiceSpan = if (usableVoice) {
                    val pre = sampleRate * 300 / 1000
                    val post = sampleRate * 450 / 1000
                    val from = (firstVoiceSample - pre).coerceAtLeast(0)
                    val to = (lastVoiceSample + post).coerceAtMost(allSamples.size)
                    allSamples.copyOfRange(from, to)
                } else {
                    allSamples
                }
                val audio = trimSilence(voiceSpan, sampleRate)
                val audioMs = audio.size * 1000 / sampleRate
                if (audio.size >= sampleRate * 0.15f) {
                    postMain { if (sessionSeq == session) correcting = true }
                    val startedWhole = System.currentTimeMillis()
                    val raw = runCatching {
                        val offline = senseEngine(offlineSpec)
                        // FireRedASR2-CTC 已经自带前后余量（trimSilence 两端各留 0.25s），不用再垫 0.48s 静音，
                        // 省掉这段多余音频的解码时间；SenseVoice 仍保留垫静音。
                        val input = if (offlineSpec.id == VoiceModels.ASR_ID) audio else padForOfflineAsr(audio, sampleRate)
                        offlineMutex.withLock { offline.transcribe(input, sampleRate) }
                    }.onFailure {
                        traceEvent("整句定稿识别出错（${offlineSpec.id}）：${it.javaClass.simpleName}: ${it.message}")
                    }.getOrNull()?.trim().orEmpty()
                    val costMs = System.currentTimeMillis() - startedWhole
                    val cleaned = if (raw.isNotEmpty()) cleanOfflineResult(collapseRepeats(raw), offlineSpec.id).trim() else ""
                    traceEvent("整句定稿（${offlineSpec.title}，录音 ${audioMs}ms）耗时=${costMs}ms →「$cleaned」")
                    if (cleaned.isNotEmpty()) wholeFinal = cleaned
                } else {
                    traceEvent("整句定稿跳过：有效录音只有 ${audioMs}ms")
                }
            }
        }

        // 所有句子的定稿都回来了：finalMerge=true 时对全文做一次槽位纠错，再和「识别结束」同一块主线程更新；
        // finalMerge=false 时流式定稿原样输出，不做 SenseVoice 覆盖、也不做模糊纠错（避免说话好好的被改残）。
        val composed = state.snapshot()
        val finalText = when {
            wholeUtteranceFinal -> wholeFinal ?: composed
            composed.isBlank() -> ""
            finalMerge -> correctFinalText(composed, session)
            else -> composed
        }
        traceEvent(
            when {
                wholeUtteranceFinal && wholeFinal != null -> "定稿完成（以整句 ${offlineSpec.id} 为准）：全文=「$finalText」"
                wholeUtteranceFinal -> "定稿完成（整句定稿为空，退回流式）：全文=「$finalText」"
                finalMerge -> "定稿完成（含整句合并/纠错）：全文=「$finalText」"
                else -> "定稿完成（仅流式，未做整句合并/模糊纠错）：全文=「$finalText」"
            },
        )
        postMain {
            if (sessionSeq == session) {
                transcribing = false
                correcting = false
                elapsedMs = 0L
                autoStopOnSilence = false
                streaming = false
                endInputDuck()
                // 没识别到内容（静音 / 纯噪音）时静默收尾，不弹提示。
                if (finalText.isNotEmpty()) state.replaceAll(finalText)
            }
        }
    }

    /**
     * 整句模式（只下载了 SenseVoice）：VAD 按句切分。
     * - 说话过程中只对“当前这一句”（带 0.5s 前导）做预览识别，间隔按上次耗时自适应；
     * - 一句话停顿够了就立刻定稿并追加到全文；
     * - 停录后只补最后一段，不再把整段反复重识别。
     */
    @SuppressLint("MissingPermission")
    private suspend fun runBatchSession(
        session: Long,
        onUpdate: (String) -> Unit,
        silenceAutoStop: Boolean,
        offlineSpec: VoiceModelSpec,
    ) = coroutineScope {
        val sampleRate = SenseVoiceEngine.SAMPLE_RATE
        val window = 512
        val recorder = openRecorder(sampleRate)
        if (recorder == null) {
            failListening("无法启动录音，请检查麦克风是否被其他应用占用", session)
            return@coroutineScope
        }
        val vad = runCatching {
            createSileroVad(
                assets = context.assets,
                minSilenceDuration = BATCH_VAD_SILENCE_SECONDS,
                maxSpeechDuration = BATCH_VAD_MAX_SPEECH_SECONDS,
                threshold = sessionVadThreshold,
                minSpeechDuration = VAD_MIN_SPEECH_SECONDS,
            )
        }.getOrNull()
        if (vad == null) postMain { if (sessionSeq == session) autoStopOnSilence = false }
        traceEvent("VAD 就绪·整句模式（threshold=$sessionVadThreshold，切句静音=${BATCH_VAD_SILENCE_SECONDS}s）")

        val state = BatchSession(session, onUpdate)
        val agc = MicAgc()
        // 当前这一句的音频（AGC 后）：开口时带入 0.5s 前导，句子定稿后清空。
        val sentence = SampleBuffer(sampleRate * 32)
        val sentenceLock = Any()
        val sentenceGen = AtomicInteger(0)
        val captureDone = AtomicBoolean(false)
        val previewCostMs = AtomicLong(0L)
        val previewSignals = Channel<Unit>(Channel.CONFLATED)
        val finalQueue = Channel<FloatArray>(Channel.UNLIMITED)

        // 预览只解当前句；结果回来时核对句子代数，句子已经定稿就丢掉，不覆盖新内容。
        val previewJob = launch {
            for (ignored in previewSignals) {
                if (sessionSeq != session || stopRecordingRequested || captureDone.get()) continue
                val gen = sentenceGen.get()
                val snapshot = synchronized(sentenceLock) { sentence.toFloatArray() }
                if (snapshot.size < sampleRate * 0.35f) continue
                val startedPreview = System.currentTimeMillis()
                val raw = runCatching {
                    val engine = senseEngine(offlineSpec)
                    offlineMutex.withLock { engine.transcribe(trimSilence(snapshot, sampleRate), sampleRate) }
                }.getOrNull()?.trim().orEmpty()
                previewCostMs.set((System.currentTimeMillis() - startedPreview).coerceAtLeast(1L))
                if (sessionSeq != session || stopRecordingRequested || captureDone.get()) continue
                if (gen != sentenceGen.get()) continue
                // 预览还没定稿时不带句末标点，避免输入框里凭空多出句号。
                val cleaned = raw.trimEnd('。', '.')
                if (cleaned.isNotEmpty()) state.showPreview(cleaned)
            }
        }
        // 句子定稿串行处理，保证先说的句子先追加。
        val finalError = AtomicReference<String?>(null)
        val finalJob = launch {
            val engine = try {
                senseEngine(offlineSpec)
            } catch (e: Exception) {
                finalError.set(e.message ?: "模型加载异常")
                return@launch
            }
            for (audio in finalQueue) {
                if (sessionSeq != session) break
                val startedDecode = System.currentTimeMillis()
                val raw = try {
                    offlineMutex.withLock { engine.transcribe(audio, sampleRate) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    finalError.set(e.message ?: "模型加载异常")
                    break
                }
                val costMs = System.currentTimeMillis() - startedDecode
                android.util.Log.i(
                    "VaporVoice",
                    "batch sentence ${audio.size * 1000 / sampleRate}ms audio in ${costMs}ms",
                )
                if (sessionSeq != session) break
                val trimmed = raw.trim()
                val cleaned = if (trimmed.isNotEmpty()) {
                    cleanOfflineResult(collapseRepeats(trimmed).trim(), offlineSpec.id)
                } else {
                    ""
                }
                if (cleaned.isNotEmpty()) {
                    android.util.Log.i("VaporVoice", "batch result [${offlineSpec.id}]: $cleaned")
                }
                state.addSentence(cleaned)
            }
        }

        val shortBuffer = ShortArray(1024)
        val pending = FloatArray(window)
        var pendingFill = 0
        val leadRing = ArrayDeque<FloatArray>()
        val leadWindowCount = maxOf(1, (sampleRate / 2) / window)
        var sentenceActive = false
        var previewedSamples = 0
        var speechSeen = false
        var lastSpeechAt = 0L
        var stopRequestedAt = 0L
        var tailCaptureMs = 0L
        var error: String? = null
        val startedAt = System.currentTimeMillis()
        var lastTick = startedAt
        var lastLevelTick = startedAt
        var smoothedLevel = 0f

        // 当前句结束：清空缓冲、推进代数（让在途预览作废），把本句音频送定稿队列。
        fun finishSentence() {
            val audio: FloatArray
            synchronized(sentenceLock) {
                sentenceGen.incrementAndGet()
                audio = sentence.toFloatArray()
                sentence.clear()
            }
            sentenceActive = false
            previewedSamples = 0
            leadRing.clear()
            if (audio.size >= sampleRate * 0.2f) finalQueue.trySend(trimSilence(audio, sampleRate))
        }

        try {
            recorder.startRecording()
            loop@ while (sessionSeq == session) {
                if (stopRecordingRequested && stopRequestedAt == 0L) {
                    stopRequestedAt = System.currentTimeMillis()
                    tailCaptureMs = StopTailPolicy.tailMs(stopRequestedAt, lastSpeechAt)
                }
                if (stopRequestedAt != 0L && System.currentTimeMillis() - stopRequestedAt >= tailCaptureMs) break@loop
                val read = recorder.read(shortBuffer, 0, shortBuffer.size)
                if (read <= 0) break
                val amplitude = rmsLevel(shortBuffer, read)
                smoothedLevel = maxOf(amplitude, smoothedLevel * 0.74f)
                var offset = 0
                while (offset < read) {
                    val take = minOf(window - pendingFill, read - offset)
                    var i = 0
                    while (i < take) {
                        pending[pendingFill + i] = shortBuffer[offset + i] / 32768f
                        i++
                    }
                    pendingFill += take
                    offset += take
                    if (pendingFill == window) {
                        pendingFill = 0
                        // VAD 用 AGC 之前的原始采样，避免增益抬高底噪造成误触发。
                        val inSpeech = if (vad != null) {
                            vad.acceptWaveform(pending.copyOf())
                            val detected = vad.isSpeechDetected()
                            if (detected) {
                                if (!speechSeen) traceEvent("VAD 首次检测到人声")
                                speechSeen = true
                                lastSpeechAt = System.currentTimeMillis()
                            }
                            detected
                        } else {
                            true
                        }
                        agc.process(pending)
                        val windowCopy = pending.copyOf()
                        if (inSpeech) {
                            if (!sentenceActive) {
                                sentenceActive = true
                                synchronized(sentenceLock) {
                                    sentenceGen.incrementAndGet()
                                    for (lead in leadRing) sentence.add(lead)
                                }
                                leadRing.clear()
                            }
                            synchronized(sentenceLock) { sentence.add(windowCopy) }
                        } else if (sentenceActive) {
                            // 句中短停顿：继续累积，等 VAD 真正切句再定稿。
                            synchronized(sentenceLock) { sentence.add(windowCopy) }
                        } else {
                            leadRing.addLast(windowCopy)
                            while (leadRing.size > leadWindowCount) leadRing.removeFirst()
                        }
                        if (vad != null && !vad.empty()) {
                            vad.pop()
                            finishSentence()
                        }
                    }
                }
                // 预览只解当前句；新语音不足 max(800ms, 上次耗时×4) 就不重复解码，避免空转。
                if (sentenceActive && !stopRecordingRequested && sessionSeq == session) {
                    val size = synchronized(sentenceLock) { sentence.size }
                    val intervalMs = maxOf(BATCH_PREVIEW_MIN_INTERVAL_MS, previewCostMs.get() * 4)
                    if (size - previewedSamples >= sampleRate * intervalMs / 1000) {
                        previewedSamples = size
                        previewSignals.trySend(Unit)
                    }
                }
                val now = System.currentTimeMillis()
                // 说完自动结束：VAD 检到过语音，且从最后一次说话起连续静音达到阈值。
                if (silenceAutoStop && speechSeen && lastSpeechAt > 0L && now - lastSpeechAt >= sessionAutoStopSilenceMs) {
                    traceEvent("静音收尾：说完→停止录音 ${now - lastSpeechAt}ms（阈值 ${sessionAutoStopSilenceMs}ms）")
                    break@loop
                }
                if (now - lastTick >= 100L) {
                    lastTick = now
                    postMain { if (sessionSeq == session) elapsedMs = now - startedAt }
                }
                if (now - lastLevelTick >= 50L) {
                    lastLevelTick = now
                    val snapshot = smoothedLevel.coerceIn(0f, 1f)
                    postMain { if (sessionSeq == session) level = snapshot }
                }
                if (now - startedAt >= MAX_RECORD_MS_BATCH) break@loop
            }
            // 把不足一个 VAD 窗口的尾巴也喂进当前句。
            if (pendingFill > 0) {
                val tail = pending.copyOf(pendingFill)
                agc.process(tail)
                if (sentenceActive) synchronized(sentenceLock) { sentence.add(tail) }
                pendingFill = 0
            }
            // 冲刷 VAD：最后一句可能还在静音缓冲里没切出来；之后当前句缓冲里剩的也一并定稿。
            if (vad != null) {
                runCatching { vad.flush() }
                if (!vad.empty()) {
                    vad.pop()
                    finishSentence()
                }
            }
            if (sentenceActive) finishSentence()
        } catch (e: Exception) {
            error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        } finally {
            captureDone.set(true)
            previewSignals.close()
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { vad?.release() }
        }

        if (sessionSeq != session) {
            finalQueue.close()
            previewJob.cancel()
            finalJob.cancel()
            return@coroutineScope
        }
        if (error != null) {
            finalQueue.close()
            previewJob.cancel()
            finalJob.cancel()
            failListening("录音出错：$error", session)
            return@coroutineScope
        }
        postMain {
            if (sessionSeq == session) {
                recording = false
                transcribing = true
                correcting = true
                level = 0f
            }
        }
        previewJob.cancel()
        finalQueue.close()
        finalJob.join()
        if (sessionSeq != session) return@coroutineScope
        val decodeError = finalError.get()
        if (decodeError != null) {
            failListening("识别失败：$decodeError", session)
            return@coroutineScope
        }

        val composed = state.snapshot()
        val finalText = if (composed.isBlank()) "" else correctFinalText(composed, session)
        postMain {
            if (sessionSeq == session) {
                transcribing = false
                correcting = false
                elapsedMs = 0L
                autoStopOnSilence = false
                streaming = false
                endInputDuck()
                // 没识别到内容（静音 / 纯噪音）时静默收尾，不弹提示。
                if (finalText.isNotEmpty()) state.replaceAll(finalText)
            }
        }
    }

    /**
     * 在线收音：本地只负责录音（16kHz / 单声道 PCM + AGC），松手 / 静音自动结束 / 到上限后，
     * 把整段采样封成 WAV 上传在线转写接口；返回的文本走与离线相同的纠错与回填流程。
     * 录音期间没有边说边出的预览（接口是整段转写），界面只显示声波与计时。
     */
    @SuppressLint("MissingPermission")
    private suspend fun runOnlineSession(
        session: Long,
        config: OnlineAsrConfig,
        onUpdate: (String) -> Unit,
        silenceAutoStop: Boolean,
    ) = coroutineScope {
        val sampleRate = OnlineAsrClient.SAMPLE_RATE
        val recorder = openRecorder(sampleRate)
        if (recorder == null) {
            failListening("无法启动录音，请检查麦克风是否被其他应用占用", session)
            return@coroutineScope
        }
        val vad = runCatching {
            createSileroVad(
                assets = context.assets,
                minSilenceDuration = BATCH_VAD_SILENCE_SECONDS,
                maxSpeechDuration = BATCH_VAD_MAX_SPEECH_SECONDS,
                threshold = sessionVadThreshold,
                minSpeechDuration = VAD_MIN_SPEECH_SECONDS,
            )
        }.getOrNull()
        if (vad == null) postMain { if (sessionSeq == session) autoStopOnSilence = false }
        traceEvent("VAD 就绪·在线整段（threshold=$sessionVadThreshold）")

        val state = BatchSession(session, onUpdate)
        val agc = MicAgc()
        val samples = SampleBuffer(sampleRate * 64)
        val window = 512
        val shortBuffer = ShortArray(1024)
        val pending = FloatArray(window)
        var pendingFill = 0
        var speechSeen = false
        var lastSpeechAt = 0L
        var stopRequestedAt = 0L
        var tailCaptureMs = 0L
        var error: String? = null
        val startedAt = System.currentTimeMillis()
        var lastTick = startedAt
        var lastLevelTick = startedAt
        var smoothedLevel = 0f

        try {
            recorder.startRecording()
            loop@ while (sessionSeq == session) {
                if (stopRecordingRequested && stopRequestedAt == 0L) {
                    stopRequestedAt = System.currentTimeMillis()
                    tailCaptureMs = StopTailPolicy.tailMs(stopRequestedAt, lastSpeechAt)
                }
                if (stopRequestedAt != 0L && System.currentTimeMillis() - stopRequestedAt >= tailCaptureMs) break@loop
                val read = recorder.read(shortBuffer, 0, shortBuffer.size)
                if (read <= 0) break
                val amplitude = rmsLevel(shortBuffer, read)
                smoothedLevel = maxOf(amplitude, smoothedLevel * 0.74f)
                var offset = 0
                while (offset < read) {
                    val take = minOf(window - pendingFill, read - offset)
                    var i = 0
                    while (i < take) {
                        pending[pendingFill + i] = shortBuffer[offset + i] / 32768f
                        i++
                    }
                    pendingFill += take
                    offset += take
                    if (pendingFill == window) {
                        pendingFill = 0
                        // VAD 用 AGC 之前的原始采样，避免增益抬高底噪造成误触发；只用来判断有没有开始说话和何时静音结束。
                        if (vad != null) {
                            vad.acceptWaveform(pending.copyOf())
                            val detected = vad.isSpeechDetected()
                            if (detected) {
                                if (!speechSeen) traceEvent("VAD 首次检测到人声")
                                speechSeen = true
                                lastSpeechAt = System.currentTimeMillis()
                            }
                            if (!vad.empty()) runCatching { vad.pop() }
                        }
                        agc.process(pending)
                        samples.add(pending)
                    }
                }
                val now = System.currentTimeMillis()
                // 说完自动结束：识到过语音后连续静音达到阈值就收尾上传。
                if (silenceAutoStop && speechSeen && lastSpeechAt > 0L && now - lastSpeechAt >= sessionAutoStopSilenceMs) {
                    traceEvent("静音收尾：说完→停止录音 ${now - lastSpeechAt}ms（阈值 ${sessionAutoStopSilenceMs}ms）")
                    break@loop
                }
                if (now - lastTick >= 100L) {
                    lastTick = now
                    postMain { if (sessionSeq == session) elapsedMs = now - startedAt }
                }
                if (now - lastLevelTick >= 50L) {
                    lastLevelTick = now
                    val snapshot = smoothedLevel.coerceIn(0f, 1f)
                    postMain { if (sessionSeq == session) level = snapshot }
                }
                if (now - startedAt >= MAX_RECORD_MS_ONLINE) break@loop
            }
            if (pendingFill > 0) {
                val tail = pending.copyOf(pendingFill)
                agc.process(tail)
                samples.add(tail)
                pendingFill = 0
            }
        } catch (e: Exception) {
            error = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
            runCatching { vad?.release() }
        }

        if (sessionSeq != session) return@coroutineScope
        if (error != null) {
            failListening("录音出错：$error", session)
            return@coroutineScope
        }
        val audio = trimSilence(samples.toFloatArray(), sampleRate)
        if (audio.size < sampleRate / 5) {
            failListening("没有录到声音，再说一次试试", session)
            return@coroutineScope
        }
        postMain {
            if (sessionSeq == session) {
                recording = false
                transcribing = true
                correcting = true
                level = 0f
            }
        }
        val result = runCatching {
            withContext(Dispatchers.IO) { OnlineAsrClient.transcribe(audio, sampleRate, config) }
        }
        if (sessionSeq != session) return@coroutineScope
        val failure = result.exceptionOrNull()
        if (failure != null) {
            if (failure is CancellationException) throw failure
            failListening("在线收音失败：${failure.message ?: failure.javaClass.simpleName}", session)
            return@coroutineScope
        }
        val raw = result.getOrDefault("").trim()
        val cleaned = if (raw.isNotEmpty()) collapseRepeats(raw).trim() else ""
        val finalText = if (cleaned.isBlank()) "" else correctFinalText(cleaned, session)
        postMain {
            if (sessionSeq == session) {
                transcribing = false
                correcting = false
                elapsedMs = 0L
                autoStopOnSilence = false
                streaming = false
                endInputDuck()
                // 没识别到内容（静音 / 纯噪音）时静默收尾，不弹提示。
                if (finalText.isNotEmpty()) state.replaceAll(finalText)
            }
        }
    }

    private fun failListening(message: String, session: Long? = null) {
        postMain {
            if (session != null && sessionSeq != session) return@postMain
            recording = false
            transcribing = false
            correcting = false
            elapsedMs = 0L
            autoStopOnSilence = false
            streaming = false
            level = 0f
            endInputDuck()
            lastCorrection = null
            feedback = VoiceFeedback(message, VoiceFeedbackSeverity.Error)
        }
    }

    /** 把一帧 16-bit 采样的 RMS 映射成 0..1 的声波能量（普通人声约 0.1~0.5）。 */
    private fun rmsLevel(buffer: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sum = 0f
        for (i in 0 until count) {
            val v = buffer[i] / 32768f
            sum += v * v
        }
        return (kotlin.math.sqrt(sum / count) * 7f).coerceIn(0f, 1f)
    }

    private data class SenseJob(val slot: Int, val audio: FloatArray)

    /** 流式会话里的一句：raw 是流式即时结果，finalized 是 SenseVoice 回来后替换的整句定稿。 */
    private class SentenceSegment(val raw: String) {
        var finalized: String? = null
    }

    /**
     * 流式输入的文本状态：已定稿的句子（每句可被 SenseVoice 整句结果替换）+ 当前句的流式预览。
     * 每句定稿立刻把全文发给输入框；全部定稿后再由调用方整体纠错覆盖。
     */
    private inner class StreamSession(val id: Long, val onUpdate: (String) -> Unit) {
        private val lock = Any()
        private val segments = ArrayList<SentenceSegment>()
        private var preview = ""
        private val previewStabilizer = PreviewStabilizer()

        /** 当前句的流式预览（边说边出字）；变短时先收拢片刻，避免输入框文字来回跳。 */
        fun preview(text: String) {
            val cleaned = text.trim()
            val full: String
            synchronized(lock) {
                val shown = previewStabilizer.offer(cleaned, System.currentTimeMillis())
                if (shown == null) return
                if (shown == preview) return
                preview = shown
                full = composeLocked()
            }
            emit(full)
        }

        /**
         * 一句话结束：流式文本立刻定稿，返回该句槽位号（供 SenseVoice 后台替换）；空句返回 -1。
         * 停录时喂静音 flush 出来的文本有时会退化（变成纯标点如「。」，或比已经显示的中间字幕更短且毫无重叠，
         * 比如中间字幕是「点击搜」、flush 回来却是「我。」）：这种情况保留已经显示的中间字幕，别把识别结果冲掉。
         */
        fun endSentence(text: String): Int {
            val cleaned = text.trim()
            val full: String
            val index: Int
            synchronized(lock) {
                val prev = preview
                fun meaningful(s: String) = s.filter { it.isLetterOrDigit() || Character.isIdeographic(it.code) }
                val cleanedCore = meaningful(cleaned)
                val prevCore = meaningful(prev)
                val useCleaned = when {
                    cleanedCore.isEmpty() -> false
                    prevCore.isEmpty() -> true
                    else -> {
                        val shares = cleanedCore.any { it in prevCore }
                        shares || cleanedCore.length >= prevCore.length
                    }
                }
                val raw = if (useCleaned) cleaned else prev
                preview = ""
                previewStabilizer.reset()
                if (raw.isEmpty()) return -1
                segments.add(SentenceSegment(raw))
                index = segments.size - 1
                full = composeLocked()
            }
            emit(full)
            return index
        }

        /** SenseVoice 的整句定稿替换对应槽位；明显比流式结果短时保留流式文本。 */
        fun replaceSegment(index: Int, senseText: String) {
            val full: String
            synchronized(lock) {
                val segment = segments.getOrNull(index) ?: return
                if (senseText.isEmpty() || segment.finalized == senseText) return
                // 保守规则：整句模型去掉语气词、重复和英文空格后常比流式短，50% 只是防异常截断；
        // 早期 70% 会把 FireRedASR2 的正常结果误判成“太短”而丢弃，界面看起来就像 FireRed 不准。
        if (senseText.length * 10 < segment.raw.length * 5) {
            android.util.Log.i(
                "VaporVoice",
                "replace slot $index REJECTED raw=${segment.raw.length} final=${senseText.length} rawText='${segment.raw}' finalText='$senseText'",
            )
            return
        }
        android.util.Log.i(
            "VaporVoice",
            "replace slot $index OK raw=${segment.raw.length} final=${senseText.length} rawText='${segment.raw}' finalText='$senseText'",
        )
        segment.finalized = senseText
                full = composeLocked()
            }
            emit(full)
        }

        fun snapshot(): String = synchronized(lock) { composeLocked() }

        /** 所有句子定稿后的最终全文覆盖之前内容（调用方已完成纠错）。 */
        fun replaceAll(text: String) {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return
            val full: String
            synchronized(lock) {
                segments.clear()
                preview = ""
                previewStabilizer.reset()
                segments.add(SentenceSegment(cleaned))
                full = composeLocked()
            }
            emit(full)
        }

        private fun composeLocked(): String {
            var out = ""
            for (segment in segments) out = appendRecognizedText(out, segment.finalized ?: segment.raw)
            out = appendRecognizedText(out, preview)
            return out
        }

        private fun emit(full: String) {
            if (sessionSeq != id) return
            postMain { if (sessionSeq == id) onUpdate(full) }
        }
    }

    /**
     * 整句输入的文本状态：已定稿的句子 + 当前句预览。
     * 句子定稿后追加并清掉预览；无内容的定稿也会清掉残留预览。
     */
    private inner class BatchSession(val id: Long, val onUpdate: (String) -> Unit) {
        private val lock = Any()
        private val committed = ArrayList<String>()
        private var preview = ""

        fun addSentence(text: String) {
            val changed: Boolean
            synchronized(lock) {
                changed = preview.isNotEmpty() || text.isNotBlank()
                preview = ""
                if (text.isNotBlank()) committed.add(text.trim())
            }
            if (changed) emit()
        }

        fun showPreview(text: String) {
            synchronized(lock) {
                if (preview == text) return
                preview = text
            }
            emit()
        }

        fun snapshot(): String = synchronized(lock) { composeLocked() }

        fun replaceAll(text: String) {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) return
            synchronized(lock) {
                committed.clear()
                committed.add(cleaned)
                preview = ""
            }
            emit()
        }

        private fun composeLocked(): String {
            var out = ""
            for (sentence in committed) out = appendRecognizedText(out, sentence)
            out = appendRecognizedText(out, preview)
            return out
        }

        private fun emit() {
            if (sessionSeq != id) return
            val full = snapshot()
            postMain { if (sessionSeq == id) onUpdate(full) }
        }
    }

    @Synchronized
    private fun senseEngine(spec: VoiceModelSpec): OfflineAsrEngine {
        val current = senseEngine
        if (current != null && senseEngineId == spec.id) {
            markVoiceActivity()
            return current
        }
        if (current != null) {
            // 切换整句模型：旧引擎先释放，避免两份大模型同时常驻内存。
            senseEngine = null
            senseEngineId = null
            runCatching { current.release() }
        }
        val engine: OfflineAsrEngine = if (spec.id == VoiceModels.ASR_ID) {
            FireRedAsr2CtcEngine(models.dirOf(spec))
        } else {
            SenseVoiceEngine(models.dirOf(spec))
        }
        senseEngine = engine
        senseEngineId = spec.id
        markVoiceActivity()
        return engine
    }

    @Synchronized
    private fun streamEngine(): StreamingParaformerEngine {
        streamEngine?.let { markVoiceActivity(); return it }
        val engine = StreamingParaformerEngine(models.dirOf(STREAM))
        streamEngine = engine
        markVoiceActivity()
        return engine
    }

    private fun markVoiceActivity() {
        lastVoiceActivityAt.set(SystemClock.elapsedRealtime())
    }

    /** 空闲回收：每 60 秒检查一次，语音引擎空闲超过 [VOICE_IDLE_RELEASE_MS] 没有活动就释放回系统。 */
    private fun startIdleReleaser() {
        scope.launch {
            while (isActive) {
                delay(60_000L)
                runCatching { releaseIfIdle() }
            }
        }
    }

    private fun releaseIfIdle() {
        val now = SystemClock.elapsedRealtime()
        val busy = recording || transcribing || correcting || speaking || liveSpeaking || ttsPreparing != null
        if (busy) {
            // 正在收音 / 识别 / 朗读：活跃时间随之刷新，结束后再开始计空闲。
            lastVoiceActivityAt.set(now)
            return
        }
        val last = lastVoiceActivityAt.get()
        if (last == 0L || now - last < VOICE_IDLE_RELEASE_MS) return
        lastVoiceActivityAt.set(0L)
        releaseAsrEngines()
        // ZONOS3-Mini 的隐藏 WebView 光加载 899 MB 权重就要几十秒，空闲回收只放识别引擎，合成引擎继续留着。
        releaseTts(keepZonosWarm = true)
    }

    /** 释放已加载的离线识别引擎（流式 + 整句）；下次按麦克风时按需重新加载。 */
    private fun releaseAsrEngines() {
        val streaming = synchronized(this) {
            val e = streamEngine
            streamEngine = null
            e
        }
        val offline = synchronized(this) {
            val e = senseEngine
            senseEngine = null
            senseEngineId = null
            e
        }
        if (streaming == null && offline == null) return
        scope.launch {
            offlineMutex.withLock {
                runCatching { streaming?.release() }
                runCatching { offline?.release() }
            }
        }
    }

    /**
     * 退到后台 / 内存吃紧：释放常驻的识别与合成引擎，把 native 内存还给系统。
     * 正在收音 / 识别 / 朗读时不打断；结束后由空闲回收兜底。回到前台第一次用时按需重新加载。
     * ZONOS3-Mini 例外：重建隐藏 WebView 要重新加载 899 MB 权重（几十秒），普通退后台先留着，
     * 回前台直接能用；只有系统内存吃紧（[aggressive] = true，TRIM_MEMORY_MODERATE 以上）才真的释放。
     */
    fun releaseForBackground(aggressive: Boolean = false) {
        if (recording || transcribing || correcting || speaking || liveSpeaking || ttsPreparing != null) return
        lastVoiceActivityAt.set(0L)
        releaseAsrEngines()
        releaseTts(keepZonosWarm = !aggressive)
    }

    /** 等正在进行的整句识别/校正结束后再释放原生识别器，避免释放后仍有线程在解码。 */
    private fun releaseSenseEngineDeferred() {
        val engine = synchronized(this) {
            val current = senseEngine
            senseEngine = null
            senseEngineId = null
            current
        } ?: return
        scope.launch {
            offlineMutex.withLock { runCatching { engine.release() } }
        }
    }

    private fun releaseStreamEngine() {
        val engine = synchronized(this) {
            val current = streamEngine
            streamEngine = null
            current
        }
        runCatching { engine?.release() }
    }

    // ---------------------------------------------------------------- 语音朗读

    /** 这段原文是否正在朗读（消息操作条据此在朗读 / 停止图标之间切换）。 */
    fun isSpeakingText(rawText: String): Boolean {
        if (!speaking && !liveSpeaking) return false
        val preview = speakingPreview
        if (preview.isEmpty()) return false
        val plain = TtsText.toSpeakable(rawText)
        if (plain.isBlank()) return false
        val head = plain.take(PREVIEW_LENGTH)
        if (preview == head) return true
        // 实时朗读按句拼接出来的预览与整段清洗结果在换行 / 空格处可能差一个空白字符，比较时忽略空白，避免跟随开关被抖掉。
        val previewCompact = preview.filterNot { it.isWhitespace() }
        val plainCompact = plain.filterNot { it.isWhitespace() }
        if (previewCompact.isEmpty()) return false
        if (previewCompact == head.filterNot { it.isWhitespace() }) return true
        return liveSpeaking && plainCompact.startsWith(previewCompact)
    }

    /** 聊天里点朗读图标：同一段内容正在读则停止，否则开始朗读（模型未下载时给出「去下载」反馈）。 */
    fun toggleSpeak(rawText: String, settings: VoiceSettings) {
        val plain = TtsText.toSpeakable(rawText)
        if (plain.isBlank()) {
            feedback = VoiceFeedback("这条内容没有可朗读的文字", VoiceFeedbackSeverity.Info)
            return
        }
        if ((speaking || liveSpeaking) && isSpeakingText(rawText)) {
            stopSpeaking()
            return
        }
        speak(rawText, settings)
    }

    /** 朗读一段文本（Markdown 会先清洗为纯文本）；按设置选中的合成引擎合成，未下载对应模型时不会加载引擎。 */
    fun speak(rawText: String, settings: VoiceSettings) {
        val plain = TtsText.toSpeakable(rawText)
        if (plain.isBlank()) return
        val normalized = settings.normalized()
        val target = resolveTtsTarget(normalized)
        if (!ttsTargetReady(target)) {
            feedback = ttsMissingFeedback(target)
            return
        }
        // 别的应用正在用麦克风：直接闭嘴，不开始朗读。
        if (micConflictWatcher.isOtherAppUsingMic()) {
            feedback = VoiceFeedback("检测到其他应用正在使用麦克风，已停止朗读", VoiceFeedbackSeverity.Info)
            return
        }
        // 不管上一轮是在出声、还在等模型吐字，还是卡在合成里：先彻底收掉，避免残留「正在朗读」状态或旧队列。
        stopSpeaking()
        stopSpeakingRequested = false
        feedback = null
        speakJob?.cancel()
        val session = ++speechSession
        resetSpokenTimeline(session, normalized.ttsSpeed)
        val busToken = Any()
        // 朗读期间申请音频焦点闪避（AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK），让其他应用自动压低音量。
        val duckToken = Any()
        audioDucker.acquire(duckToken, muteMediaVolume = false)
        speakJob = scope.launch {
            var track: AudioTrack? = null
            var trackSampleRate = 0
            var writtenFrames = 0L
            try {
                // 已经点过停止（刚点朗读就点了停止 / 被新一轮顶掉）：还没开口就不要再把「正在朗读」挂回界面。
                if (stopSpeakingRequested) return@launch
                // 整段合成引擎（ZONOS3-Mini）标点和换行都不拆句：只有整段太长时才按句子打包成大块；
                // 其他引擎仍按句切块，让第一句尽快出声。引擎要在切块前拿到，才能按引擎能力决定切法。
                val engine = ttsEngine(target.id, normalized) ?: run {
                    postMain { feedback = ttsLoadFailedFeedback(target) }
                    return@launch
                }
                // Kokoro、远端 Style-Bert-VITS2 和声明支持英文的导入模型直接读中英混排；纯中文 VITS 才走英文近似读音兜底。
                val spoken = if (usesLatinFallback(target)) TtsLatin.readable(plain) else plain
                val chunks = if (engine.wholeUtterance) {
                    TtsText.splitForUtterance(spoken)
                } else {
                    TtsText.splitForSpeech(spoken)
                }
                // 朗读控制条展示用原文切块：VITS 把英文换成中文近似读音只用于合成，不适合展示给用户看。
                val displayChunks = if (spoken == plain) chunks else TtsText.splitForSpeech(plain)
                postMain {
                    if (speechSession == session && !stopSpeakingRequested) {
                        speaking = true
                        speakingPreview = plain.take(PREVIEW_LENGTH)
                        // 整段合成引擎的第一个 chunk 往往打包整段多句：初始也先只卡在第一句 / 分句，别把整块当当前句。
                        speakingSentence = if (engine.wholeUtterance && spoken == plain) {
                            TtsText.splitForSpeech(displayChunks.firstOrNull().orEmpty()).firstOrNull().orEmpty()
                        } else {
                            displayChunks.firstOrNull().orEmpty()
                        }
                        speakingIndex = 0
                        speakingTotal = chunks.size
                        VoiceSpeechBus.started(busToken, ::stopSpeaking)
                        beginMicGuard()
                    }
                }
                // Kokoro 选 55 种中文女声之一（sid 3..57）；其余本地模型按引擎音色数上限取；远端音色由服务端配置决定。
                val speaker = resolveSpeakerId(target, normalized, engine)
                // 边合成边播放：当前句在播时，后台协程已提前合成下一句，消除逐句之间的停顿。
                val wholeTimeline = engine.wholeUtterance && spoken == plain
                // 播放缓冲给足（512 个分片 ≈ 几十秒音频）：流式合成可以尽快跑完拿到真实总音频时长，
                // 不用被 1 秒 AudioTrack 缓冲卡着只能边播边合成、始终猜不准总长。
                val audioFlow = produce<TtsPlaybackSlice>(capacity = 512) {
                    val out = this
                    var index = 0
                    val timelineLock = Any()
                    var timelineCursor = 0L
                    for (chunk in chunks) {
                        if (stopSpeakingRequested || !isActive) break
                        val displayText = displayChunks.getOrElse(index) { displayChunks.lastOrNull().orEmpty() }
                        if (engine.streamingSynthesis) {
                            // 流式合成（ZONOS3-Mini）：第一段 PCM 一到就登记时间线并送给播放协程；
                            // 回调里用 runBlocking send 做背压，队列满时才让 WebView 侧暂停读取，不丢样本。
                            var timeline: SpokenChunk? = null
                            synthesizeStreamForPlayback(engine, chunk, speaker, normalized.ttsSpeed) { partial ->
                                if (partial.samples.isNotEmpty() && !stopSpeakingRequested) {
                                    var slice: TtsPlaybackSlice? = null
                                    synchronized(timelineLock) {
                                        var current = timeline
                                        if (current == null) {
                                            current = createSpokenChunk(
                                                session = session,
                                                startFrame = timelineCursor,
                                                sampleRate = partial.sampleRate,
                                                displayText = displayText,
                                                splitSentences = wholeTimeline,
                                                speed = normalized.ttsSpeed,
                                            )
                                            timeline = current
                                        }
                                        if (current != null) {
                                            extendSpokenChunk(current, partial.samples.size)
                                            timelineCursor += partial.samples.size
                                            slice = TtsPlaybackSlice(partial, index)
                                        }
                                    }
                                    val ready = slice
                                    if (ready != null) {
                                        try {
                                            runBlocking { out.send(ready) }
                                        } catch (_: Exception) {
                                            // 播放被停止 / 通道关闭：忽略后续流式片段。
                                        }
                                    }
                                }
                            }
                            // 这一段音频已经全部合成完：切到真实总帧数。
                            val doneTimeline = synchronized(timelineLock) { timeline }
                            finishSpokenChunk(doneTimeline, session)
                            index += 1
                        } else {
                            val audio = synthesizeForPlayback(engine, chunk, speaker, normalized.ttsSpeed) ?: break
                            if (audio.samples.isNotEmpty()) {
                                synchronized(timelineLock) {
                                    val current = createSpokenChunk(
                                        session = session,
                                        startFrame = timelineCursor,
                                        sampleRate = audio.sampleRate,
                                        displayText = displayText,
                                        splitSentences = wholeTimeline,
                                        speed = normalized.ttsSpeed,
                                    )
                                    if (current != null) {
                                        extendSpokenChunk(current, audio.samples.size)
                                        finishSpokenChunk(current, session)
                                        timelineCursor += audio.samples.size
                                    }
                                }
                                send(TtsPlaybackSlice(audio, index))
                            }
                            index += 1
                        }
                    }
                }
                try {
                    // 播放协程只负责把音频按顺序写进同一条 AudioTrack；句子时间线已由合成侧按真实帧数登记，
                    // ticker 根据播放头位置推进，合成排队再快也不会提前显示后文。
                    var timelineChunk = -1
                    for (slice in audioFlow) {
                        if (stopSpeakingRequested || !isActive) break
                        if (slice.chunkIndex != timelineChunk) {
                            timelineChunk = slice.chunkIndex
                            val chunkIndex = slice.chunkIndex
                            postMain {
                                if (speechSession == session && !stopSpeakingRequested) {
                                    speakingIndex = chunkIndex
                                    speakingTotal = chunks.size
                                }
                            }
                        }
                        val audio = slice.audio
                        if (audio.samples.isEmpty()) continue
                        if (track == null) {
                            val created = createStreamPlayer(audio.sampleRate)
                            track = created
                            trackSampleRate = audio.sampleRate
                            activeTrack = created
                            created.play()
                        }
                        val player = track ?: break
                        val samples = audio.samples
                        var offset = 0
                        while (offset < samples.size && !stopSpeakingRequested) {
                            val written = player.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
                            if (written <= 0) break
                            offset += written
                        }
                        writtenFrames += offset
                        if (offset < samples.size || stopSpeakingRequested) break
                    }
                    if (!stopSpeakingRequested && writtenFrames > 0 && track != null) {
                        awaitPlayback(track, trackSampleRate, writtenFrames)
                    }
                } finally {
                    audioFlow.cancel()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 停止朗读会取消远端的进行中请求（IOException）：旧会话的失败不要弹到新会话上。
                postMain {
                    if (speechSession == session && !stopSpeakingRequested) {
                        feedback = VoiceFeedback("朗读失败：${e.message ?: "未知错误"}", VoiceFeedbackSeverity.Error)
                    }
                }
            } finally {
                if (activeTrack === track) activeTrack = null
                if (track != null) {
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    if (speechSession == session) {
                        cancelSentenceTicker()
                        speaking = false
                        speakingPreview = ""
                        speakingSentence = ""
                        speakingIndex = 0
                        speakingTotal = 0
                        VoiceSpeechBus.finished(busToken)
                        endMicGuard()
                    }
                    audioDucker.release(duckToken)
                }
            }
        }
    }

    // ---------------------------------------------------------------- 边生成边朗读

    /**
     * 开始一次「边生成边朗读」会话：模型一边流式输出阶段正文 / 回答，这边一边按句合成播报，
     * 不必等整轮结束。返回本次会话的归属标识（追加 / 结束时凭它确认是自己的会话）；
     * 模型未下载时返回 null（调用方回落到完成后整段朗读，由 [speak] 给出下载提示）。
     */
    fun beginLiveSpeak(settings: VoiceSettings): Any? {
        val normalized = settings.normalized()
        val target = resolveTtsTarget(normalized)
        if (!ttsTargetReady(target)) return null
        if (micConflictWatcher.isOtherAppUsingMic()) return null
        // 上一段朗读（哪怕还在等模型吐字、并没有出声）先彻底停掉，旧协程不会一直挂在队列上。
        stopSpeaking()
        stopSpeakingRequested = false
        feedback = null
        speakJob?.cancel()
        val owner = Any()
        val channel = Channel<String>(Channel.UNLIMITED)
        liveOwner = owner
        liveChannel = channel
        liveToken = null
        liveRaw = StringBuilder()
        liveEmitted = 0
        livePreviewBuf.setLength(0)
        liveSpeaking = true
        val session = ++speechSession
        resetSpokenTimeline(session, normalized.ttsSpeed)
        startLivePlayback(channel, normalized, target, session, Any())
        return owner
    }

    /**
     * 喂入当前这段模型输出的最新全文：[rawText] 是这一段到目前为止的完整 Markdown，[done] 表示这段已写完。
     * [owner] 是 [beginLiveSpeak] 返回的会话标识，不属于当前会话（已停止 / 被替换）时直接忽略。
     * 每换一个 [token] 就当作新的一段输出（上一段没读完的尾巴先冲刷掉）。
     * 只在句末标点（。！？；… 或换行）处切句送出，代码块围栏里的内容不朗读。
     */
    fun appendLiveSpeak(owner: Any?, token: Any, rawText: String, done: Boolean = false) {
        if (!liveSpeaking || owner == null || owner !== liveOwner) return
        if (liveToken !== token) {
            if (liveRaw.isNotEmpty() && liveEmitted < liveRaw.length) emitLiveChunks(flush = true)
            liveToken = token
            liveRaw = StringBuilder(rawText)
            liveEmitted = 0
        } else {
            val current = liveRaw.toString()
            if (rawText.length >= current.length && rawText.startsWith(current)) {
                if (rawText.length > current.length) liveRaw = StringBuilder(rawText)
            } else if (rawText != current) {
                // 输出被改写 / 截断：从头对齐到新文本，已经读出去的收不回来，后续从安全位置继续
                liveRaw = StringBuilder(rawText)
                if (liveEmitted > rawText.length) liveEmitted = rawText.length
            }
        }
        emitLiveChunks(flush = done)
    }

    /** 这一轮的模型输出已经全部结束：冲刷最后一句（没有句末标点也读完），然后让播放协程自然收尾。 */
    fun endLiveSpeak(owner: Any?) {
        if (owner == null || owner !== liveOwner) return
        if (liveRaw.isNotEmpty() && liveEmitted < liveRaw.length) emitLiveChunks(flush = true)
        liveSpeaking = false
        val channel = liveChannel
        liveChannel = null
        if (channel != null) runCatching { channel.close() }
    }

    /** 中止实时朗读（轮次失败 / 被停止 / 用户点停止 / 切走会话）：剩余文字不再播报。 */
    fun cancelLiveSpeak(owner: Any?) {
        if (owner == null || owner !== liveOwner) return
        liveSpeaking = false
        stopSpeaking()
    }

    /** 把已凑成完整句子的新增原文切成适合朗读的纯文本，送进朗读队列。 */
    private fun emitLiveChunks(flush: Boolean) {
        if (!liveSpeaking) return
        val raw = liveRaw.toString()
        if (liveEmitted >= raw.length) return
        val fenceEnd = liveSafeEnd(raw, liveEmitted)
        if (fenceEnd <= liveEmitted) return
        // 括号还没闭合就先攒着：等右括号到了再整段跳过，断句也不在括号里面切。
        val safeEnd = TtsText.safeEndOutsideBrackets(raw, liveEmitted, fenceEnd)
        if (safeEnd <= liveEmitted) return
        var cut = TtsText.lastBracketAwareCut(raw, liveEmitted, safeEnd, LIVE_SENTENCE_ENDERS)
        if (cut < 0) {
            when {
                flush -> cut = safeEnd
                safeEnd - liveEmitted >= LIVE_MAX_PENDING_CHARS -> {
                    // 长时间没有句末标点：退到最近的软停顿处，实在没有就硬切，避免一直不出声
                    val soft = TtsText.lastBracketAwareCut(raw, liveEmitted, safeEnd, LIVE_SOFT_BREAKS)
                    cut = if (soft > liveEmitted) soft else safeEnd
                }
            }
        }
        if (cut <= liveEmitted) return
        val piece = TtsText.toSpeakable(raw.substring(liveEmitted, cut))
        liveEmitted = cut
        if (piece.isBlank() || piece.none { it.isLetterOrDigit() }) return
        val channel = liveChannel ?: return
        channel.trySend(piece)
        if (livePreviewBuf.length < PREVIEW_LENGTH) {
            livePreviewBuf.append(piece)
            val preview = livePreviewBuf.toString().take(PREVIEW_LENGTH)
            postMain { if (liveSpeaking) speakingPreview = preview }
        }
    }

    /** 从 [from] 起算，返回第一个未闭合代码块围栏（```）之前的位置；没有未闭合围栏就返回原文长度。 */
    private fun liveSafeEnd(raw: String, from: Int): Int {
        var openFence = -1
        var idx = from
        while (true) {
            val f = raw.indexOf("```", idx)
            if (f < 0) break
            openFence = if (openFence < 0) f else -1
            idx = f + 3
        }
        return if (openFence >= 0) openFence else raw.length
    }

    /** 实时朗读的播放协程：从队列里逐句取文本 → 合成 → 流式写入同一条 AudioTrack（边合成边播，句间无缝）。 */
    private fun startLivePlayback(
        channel: Channel<String>,
        normalized: VoiceSettings,
        target: TtsTarget,
        session: Int,
        busToken: Any,
    ) {
        // 朗读期间申请音频焦点闪避（AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK），让其他应用自动压低音量。
        val duckToken = Any()
        audioDucker.acquire(duckToken, muteMediaVolume = false)
        // 注意：这里先不把 speaking 置 true。实时朗读在模型思考 / 调工具 / 合成还没出声之前，
        // 队列里可能一句话都没有——「正在朗读」只在真的开始播声音时才亮。
        speakJob = scope.launch {
            var track: AudioTrack? = null
            var trackSampleRate = 0
            var writtenFrames = 0L
            var playbackStarted = false
            // 一句都没播出来就失败的兜底文本：收尾后用整段朗读再试一次（见下方 catch）。
            var fallbackRaw = ""
            try {
                val engine = ttsEngine(target.id, normalized) ?: run {
                    postMain { feedback = ttsLoadFailedFeedback(target) }
                    return@launch
                }
                val speaker = resolveSpeakerId(target, normalized, engine)
                val audioFlow = produce<TtsPlaybackSlice>(capacity = 512) {
                    val out = this
                    var chunkIndex = 0
                    val timelineLock = Any()
                    var timelineCursor = 0L
                    if (engine.wholeUtterance) {
                        // 整段合成引擎（ZONOS3-Mini）：把流式文本攒成一段再合成，避免逐句推理把语流切碎；
                        // 攒满 LIVE_BATCH_CHARS 或模型停顿超过 LIVE_BATCH_QUIET_MS 就先播这一批。
                        val batch = StringBuilder()
                        var quietDeadline = 0L
                        var closed = false
                        while (!stopSpeakingRequested && isActive) {
                            var piece: String? = null
                            if (!closed) {
                                try {
                                    piece = withTimeoutOrNull(LIVE_BATCH_POLL_MS) { channel.receive() }
                                } catch (e: ClosedReceiveChannelException) {
                                    closed = true
                                }
                            }
                            if (piece != null) {
                                if (batch.isNotEmpty()) batch.append('\n')
                                batch.append(piece)
                                quietDeadline = System.currentTimeMillis() + LIVE_BATCH_QUIET_MS
                            }
                            if (closed && batch.isEmpty()) break
                            val due = batch.isNotEmpty() && (
                                closed ||
                                    batch.length >= LIVE_BATCH_CHARS ||
                                    (quietDeadline > 0L && System.currentTimeMillis() >= quietDeadline)
                                )
                            if (!due) continue
                            val text = batch.toString().trim()
                            batch.setLength(0)
                            quietDeadline = 0L
                            for (chunk in TtsText.splitForUtterance(text)) {
                                if (stopSpeakingRequested || !isActive) break
                                // 展示文本用这一个 chunk 的完整纯文本（可能含多句），由时间线按播放头逐句推进。
                                val chunkDisplay = chunk
                                val displayIndex = chunkIndex
                                if (engine.streamingSynthesis) {
                                    var timeline: SpokenChunk? = null
                                    synthesizeStreamForPlayback(engine, chunk, speaker, normalized.ttsSpeed) { partial ->
                                        if (partial.samples.isNotEmpty() && !stopSpeakingRequested) {
                                            var slice: TtsPlaybackSlice? = null
                                            synchronized(timelineLock) {
                                                var current = timeline
                                                if (current == null) {
                                                    current = createSpokenChunk(
                                                        session = session,
                                                        startFrame = timelineCursor,
                                                        sampleRate = partial.sampleRate,
                                                        displayText = chunkDisplay,
                                                        splitSentences = true,
                                                        speed = normalized.ttsSpeed,
                                                    )
                                                    timeline = current
                                                }
                                                if (current != null) {
                                                    extendSpokenChunk(current, partial.samples.size)
                                                    timelineCursor += partial.samples.size
                                                    slice = TtsPlaybackSlice(partial, displayIndex)
                                                }
                                            }
                                            val ready = slice
                                            if (ready != null) {
                                                try {
                                                    runBlocking { out.send(ready) }
                                                } catch (_: Exception) {
                                                    // 播放被停止 / 通道关闭：忽略后续流式片段。
                                                }
                                            }
                                        }
                                    }
                                    val doneTimeline = synchronized(timelineLock) { timeline }
                                    finishSpokenChunk(doneTimeline, session)
                                } else {
                                    val audio = synthesizeForPlayback(engine, chunk, speaker, normalized.ttsSpeed) ?: break
                                    if (audio.samples.isNotEmpty()) {
                                        synchronized(timelineLock) {
                                            val current = createSpokenChunk(
                                                session = session,
                                                startFrame = timelineCursor,
                                                sampleRate = audio.sampleRate,
                                                displayText = chunkDisplay,
                                                splitSentences = true,
                                                speed = normalized.ttsSpeed,
                                            )
                                            if (current != null) {
                                                extendSpokenChunk(current, audio.samples.size)
                                                finishSpokenChunk(current, session)
                                                timelineCursor += audio.samples.size
                                            }
                                        }
                                        send(TtsPlaybackSlice(audio, displayIndex))
                                    }
                                }
                                chunkIndex += 1
                            }
                            if (closed) break
                        }
                    } else {
                        for (piece in channel) {
                            if (stopSpeakingRequested || !isActive) break
                            // Kokoro / 远端 / 支持英文的导入模型直接读中英混排；纯中文 VITS 才需要把英文转成中文近似读音。
                            val spoken = if (usesLatinFallback(target)) TtsLatin.readable(piece) else piece
                            for (chunk in TtsText.splitForSpeech(spoken)) {
                                if (stopSpeakingRequested || !isActive) break
                                val audio = synthesizeForPlayback(engine, chunk, speaker, normalized.ttsSpeed) ?: break
                                if (audio.samples.isNotEmpty()) {
                                    synchronized(timelineLock) {
                                        val current = createSpokenChunk(
                                            session = session,
                                            startFrame = timelineCursor,
                                            sampleRate = audio.sampleRate,
                                            displayText = piece,
                                            splitSentences = false,
                                            speed = normalized.ttsSpeed,
                                        )
                                        if (current != null) {
                                            extendSpokenChunk(current, audio.samples.size)
                                            finishSpokenChunk(current, session)
                                            timelineCursor += audio.samples.size
                                        }
                                    }
                                    send(TtsPlaybackSlice(audio, chunkIndex))
                                }
                                chunkIndex += 1
                            }
                        }
                    }
                }
                try {
                    // 播放协程只负责顺序写入同一条 AudioTrack；句子时间线已由合成侧按真实帧数登记，
                    // ticker 按播放头推进，合成/排队再快也不会提前显示后文。
                    var timelineChunk = -1
                    for (slice in audioFlow) {
                        if (stopSpeakingRequested || !isActive) break
                        if (slice.chunkIndex != timelineChunk) {
                            timelineChunk = slice.chunkIndex
                            val chunkIndex = slice.chunkIndex
                            postMain {
                                if (speechSession == session && !stopSpeakingRequested) {
                                    speakingIndex = chunkIndex
                                    speakingTotal = 0
                                }
                            }
                        }
                        val audio = slice.audio
                        if (audio.samples.isEmpty()) continue
                        if (track == null) {
                            val created = createStreamPlayer(audio.sampleRate)
                            track = created
                            trackSampleRate = audio.sampleRate
                            activeTrack = created
                            created.play()
                            // 第一条音频真正开始播：这时才挂上「正在朗读」、总线状态与麦克风守护。
                            if (!playbackStarted) {
                                playbackStarted = true
                                postMain {
                                    if (speechSession == session && !stopSpeakingRequested) {
                                        speaking = true
                                        VoiceSpeechBus.started(busToken, ::stopSpeaking)
                                        beginMicGuard()
                                    }
                                }
                            }
                        }
                        val player = track ?: break
                        val samples = audio.samples
                        var offset = 0
                        while (offset < samples.size && !stopSpeakingRequested) {
                            val written = player.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
                            if (written <= 0) break
                            offset += written
                        }
                        writtenFrames += offset
                        if (offset < samples.size || stopSpeakingRequested) break
                    }
                    if (!stopSpeakingRequested && writtenFrames > 0 && track != null) {
                        awaitPlayback(track, trackSampleRate, writtenFrames)
                    }
                } finally {
                    audioFlow.cancel()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 停止朗读会取消远端的进行中请求（IOException）：旧会话的失败不要弹到新会话上。
                postMain {
                    if (speechSession == session && !stopSpeakingRequested) {
                        feedback = VoiceFeedback("朗读失败：${e.message ?: "未知错误"}", VoiceFeedbackSeverity.Error)
                    }
                }
                // 自动朗读兜底：边生成边朗读一句都没播出来就失败了（引擎卡死被看门狗重置 / 初始化失败 / 首段音频超时），
                // 记下这段输出的全文，收尾后用整段朗读再试一次（那时引擎会在新的 WebView 上重新初始化），
                // 避免开了「自动朗读」却整轮一句都听不到。
                if (!playbackStarted && !stopSpeakingRequested) {
                    val raw = liveRaw.toString()
                    if (raw.isNotBlank()) fallbackRaw = raw
                }
            } finally {
                if (activeTrack === track) activeTrack = null
                if (track != null) {
                    runCatching { track.stop() }
                    runCatching { track.release() }
                }
                runCatching { channel.cancel() }
                if (liveChannel === channel) liveChannel = null
                withContext(NonCancellable + Dispatchers.Main) {
                    if (speechSession == session) {
                        cancelSentenceTicker()
                        liveSpeaking = false
                        liveOwner = null
                        speaking = false
                        speakingPreview = ""
                        speakingSentence = ""
                        speakingIndex = 0
                        speakingTotal = 0
                        VoiceSpeechBus.finished(busToken)
                        endMicGuard()
                    }
                    audioDucker.release(duckToken)
                    // 实时朗读没出声就失败的整段兜底：仅在会话未被停止 / 未被新会话顶掉时触发一次。
                    if (fallbackRaw.isNotBlank() && !playbackStarted && !stopSpeakingRequested && speechSession == session) {
                        speak(fallbackRaw, normalized)
                    }
                }
            }
        }
    }

    private suspend fun synthesizeStreamForPlayback(
        engine: TtsEngine,
        chunk: String,
        speaker: Int,
        speed: Float,
        onPcm: (GeneratedAudio) -> Unit,
    ): GeneratedAudio? {
        return try {
            engine.synthesizeStreaming(chunk, speaker, speed, onPcm)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (stopSpeakingRequested || !currentCoroutineContext().isActive) return null
            throw e
        }
    }

    /**
     * 合成一句供朗读播放。停止朗读 / 协程取消时，合成引擎会主动打断进行中的合成
     * （ZONOS3 抛 IOException("已取消")，远端引擎抛 OkHttp 的 IOException），
     * 这属于正常收尾：返回 null 让调用方安静结束，绝不能把非取消异常抛到已取消的协程外，否则会直接崩溃。
     */
    private suspend fun synthesizeForPlayback(
        engine: TtsEngine,
        chunk: String,
        speaker: Int,
        speed: Float,
    ): GeneratedAudio? {
        return try {
            engine.synthesize(chunk, speaker, speed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (stopSpeakingRequested || !currentCoroutineContext().isActive) return null
            throw e
        }
    }

    /**
     * 整段合成引擎（ZONOS3-Mini 等）一次合成会打包好几句话，`speakingSentence` 不能只停在整包文本上。
     * 这里按 AudioTrack 的**真实播放帧位置**推进 `speakingSentence`：一个 chunk 内按每句权重分摊音频时长，
     * 播放头走到哪一句才显示哪一句；流式合成还没收完的 chunk 先用已学到的语速估算总帧数，收完后切回真实总帧数；
     * 同一 chunk 内句序只前进不回退，避免边界重算时文字闪烁或提前跑完全文。
     */
    private var sentenceTicker: Runnable? = null
    private val spokenLock = Any()
    private val spokenChunks = ArrayList<SpokenChunk>()
    private var spokenTimelineSession = -1
    private var spokenSpeed = 1f
    private var spokenShownChunk: SpokenChunk? = null
    private var spokenShownIndex = 0
    /** 每个权重单位对应的播放秒数（按 speed=1 归一化），由已收完的 chunk 实际音频时长滚动学习。 */
    private var spokenSecondsPerWeight = 0.34f
    private var spokenRateInitialized = false

    private fun cancelSentenceTicker() {
        sentenceTicker?.let { mainHandler.removeCallbacks(it) }
        sentenceTicker = null
    }

    private fun resetSpokenTimeline(session: Int, speed: Float) {
        cancelSentenceTicker()
        // 旧会话还没跑完的收尾协程可能还握着旧 AudioTrack：先断掉 activeTrack 引用，
        // 新会话的播放头 ticker 在真正建出新轨之前不要读到旧轨的播放位置。
        activeTrack = null
        synchronized(spokenLock) {
            spokenChunks.clear()
            spokenTimelineSession = session
            spokenSpeed = speed.coerceAtLeast(0.25f)
            spokenShownChunk = null
            spokenShownIndex = 0
        }
    }

    private fun displaySentenceUnits(text: String): List<String> =
        TtsText.splitForSpeech(text).map { it.trim() }.filter { it.any(Char::isLetterOrDigit) }

    private fun sentenceWeight(text: String): Float {
        var weight = 0f
        for (c in text) {
            weight += when {
                c.isWhitespace() -> 0.25f
                c in "，,、：:—…" -> 0.7f
                c in "。！？.!?；;" -> 1.3f
                else -> 1f
            }
        }
        return weight.coerceAtLeast(0.5f)
    }

    /** 播放协程（IO 线程）登记一个 chunk 的第一段音频：按绝对帧位置建立句子时间线。 */
    private fun createSpokenChunk(
        session: Int,
        startFrame: Long,
        sampleRate: Int,
        displayText: String,
        splitSentences: Boolean,
        speed: Float,
    ): SpokenChunk? {
        if (stopSpeakingRequested || sampleRate <= 0) return null
        val sentences = if (splitSentences) {
            displaySentenceUnits(displayText)
        } else {
            listOf(displayText.trim()).filter { it.isNotEmpty() }
        }
        if (sentences.isEmpty()) return null
        val weights = sentences.map { sentenceWeight(it) }
        val totalWeight = weights.sum().coerceAtLeast(0.01f)
        val cumulative = FloatArray(sentences.size)
        var acc = 0f
        for (i in weights.indices) {
            acc += weights[i] / totalWeight
            cumulative[i] = acc
        }
        val chunk = SpokenChunk(
            startFrame = startFrame,
            sampleRate = sampleRate,
            sentences = sentences,
            cumulativeFractions = cumulative,
            totalWeight = totalWeight,
            learnRate = splitSentences,
        )
        synchronized(spokenLock) {
            if (spokenTimelineSession != session) return null
            spokenChunks.add(chunk)
        }
        val firstSentence = sentences.first()
        postMain {
            if (speechSession == session && !stopSpeakingRequested) {
                ensureSpokenTicker(session, speed, firstSentence)
            }
        }
        return chunk
    }

    private fun extendSpokenChunk(chunk: SpokenChunk?, sampleCount: Int) {
        if (chunk == null || sampleCount <= 0) return
        synchronized(spokenLock) { chunk.frames += sampleCount }
    }

    /** 当前 chunk 的音频已全部合成完：切到真实总帧数，并用实际音频时长更新语速学习值。 */
    private fun finishSpokenChunk(chunk: SpokenChunk?, session: Int) {
        if (chunk == null) return
        synchronized(spokenLock) {
            if (chunk.complete) return
            chunk.complete = true
            val actualFrames = chunk.frames
            val sampleRate = chunk.sampleRate
            val totalWeight = chunk.totalWeight
            if (spokenTimelineSession == session && chunk.learnRate && actualFrames > 0L && sampleRate > 0 && totalWeight > 0f) {
                val actualSeconds = actualFrames.toFloat() / sampleRate
                val sample = actualSeconds * spokenSpeed.coerceAtLeast(0.25f) / totalWeight
                val blended = if (spokenRateInitialized) spokenSecondsPerWeight * 0.55f + sample * 0.45f else sample
                spokenSecondsPerWeight = blended.coerceIn(0.10f, 1.20f)
                spokenRateInitialized = true
            }
        }
    }

    /** 必须在 Main 线程调用：启动按播放头推进句子的轮询（每个朗读会话只启动一次）。 */
    private fun ensureSpokenTicker(session: Int, speed: Float, initialSentence: String) {
        if (speechSession != session || stopSpeakingRequested) return
        if (sentenceTicker != null) return
        speakingSentence = initialSentence
        val tick = object : Runnable {
            override fun run() {
                if (sentenceTicker !== this) return
                if (speechSession != session || stopSpeakingRequested) {
                    sentenceTicker = null
                    return
                }
                updateSpokenSentenceFromPlayback()
                mainHandler.postDelayed(this, 40L)
            }
        }
        sentenceTicker = tick
        mainHandler.postDelayed(tick, 40L)
    }

    /** 在 Main 线程读取 AudioTrack 播放头，算出当前正在读的句子并更新 speakingSentence。 */
    private fun updateSpokenSentenceFromPlayback() {
        val track = activeTrack ?: return
        val played = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
        var target: SpokenChunk? = null
        var sentenceIndex = -1
        synchronized(spokenLock) {
            if (spokenChunks.isEmpty()) return
            var selected = spokenChunks.first()
            for (i in 1 until spokenChunks.size) {
                if (played >= spokenChunks[i].startFrame) selected = spokenChunks[i] else break
            }
            target = selected
            val local = (played - selected.startFrame).coerceAtLeast(0L)
            val totalFrames = if (selected.complete) {
                selected.frames.toFloat().coerceAtLeast(1f)
            } else {
                val estimated = selected.totalWeight * spokenSecondsPerWeight * selected.sampleRate /
                    spokenSpeed.coerceAtLeast(0.25f)
                maxOf(selected.frames.toFloat(), estimated).coerceAtLeast(1f)
            }
            val fraction = (local / totalFrames).coerceIn(0f, 0.9999f)
            var found = 0
            while (found < selected.sentences.size - 1 && fraction >= selected.cumulativeFractions[found]) {
                found += 1
            }
            if (spokenShownChunk === selected) {
                found = maxOf(found, spokenShownIndex)
            }
            spokenShownChunk = selected
            spokenShownIndex = found
            sentenceIndex = found
        }
        val chunk = target ?: return
        if (sentenceIndex !in chunk.sentences.indices) return
        val sentence = chunk.sentences[sentenceIndex]
        if (sentence != speakingSentence) speakingSentence = sentence
    }

    fun stopSpeaking() {
        val hadSpeech = speaking || liveSpeaking
        stopSpeakingRequested = true
        cancelSentenceTicker()
        // 远端引擎：取消正在等待的 HTTP 合成请求（本地 sherpa 引擎的 cancel 是空操作）。
        runCatching { ttsEngine?.cancel() }
        liveSpeaking = false
        liveOwner = null
        // 只有本实例确实在朗读时才清总线状态：空闲实例（比如小帮手自己的控制器）被 shutdown 时
        // 不能把别的控制器（聊天页 vm.voice）正在朗读的悬浮条 / 停止入口一并清掉。
        if (hadSpeech) VoiceSpeechBus.silenced()
        val channel = liveChannel
        liveChannel = null
        if (channel != null) runCatching { channel.close() }
        val track = activeTrack
        if (track != null) runCatching {
            track.pause()
            track.flush()
        }
        // 不等播放协程从阻塞的合成 / 写入里退出：立刻把界面上的「正在朗读」收掉。
        speaking = false
        speakingPreview = ""
        speakingSentence = ""
        speakingIndex = 0
        speakingTotal = 0
    }

    fun isSpeaking(): Boolean = speaking

    /** 朗读期间盯着麦克风：别的应用一开始用麦克风，Vapor 立刻闭嘴。 */
    private fun beginMicGuard() {
        endMicGuard()
        micConflictWatcher.start {
            // 回调线程不固定，统一切到主线程处理朗读状态。
            postMain { if (speaking) onMicConflict() }
        }
        micGuardJob = scope.launch {
            while (isActive) {
                delay(200L)
                if (!speaking) break
                if (micConflictWatcher.isOtherAppUsingMic()) {
                    postMain { if (speaking) onMicConflict() }
                    break
                }
            }
        }
    }

    private fun onMicConflict() {
        if (!speaking) return
        feedback = VoiceFeedback("其他应用正在使用麦克风，已停止朗读", VoiceFeedbackSeverity.Info)
        stopSpeaking()
    }

    private fun endMicGuard() {
        micGuardJob?.cancel()
        micGuardJob = null
        micConflictWatcher.stop()
    }

    /** TTS 目标：在线语音接口 / 内置模型 / 用户导入模型 / Style-Bert-VITS2 远端服务。 */
    private data class TtsTarget(
        val id: String,
        val title: String,
        val builtin: VoiceModelSpec? = null,
        val imported: ImportedTtsModel? = null,
        val remote: RemoteTtsConfig? = null,
        val online: OnlineTtsConfig? = null,
    )

    /** 按设置的引擎 id 解析实际目标：在线语音模式优先 → 远端固定 id → 用户导入的 `user-tts-` 目录 → 内置 Kokoro/VITS（未知 id 回退 Kokoro）。 */
    private fun resolveTtsTarget(settings: VoiceSettings): TtsTarget {
        if (settings.isOnlineTts) {
            return TtsTarget(id = ONLINE_TTS_ID, title = ONLINE_TTS_TITLE, online = settings.onlineTts.normalized())
        }
        val id = settings.ttsModelId
        if (VoiceModels.isRemoteTtsId(id)) {
            return TtsTarget(id = id, title = REMOTE_TTS_TITLE, remote = settings.remoteTts.normalized())
        }
        if (VoiceModels.isUserTtsId(id)) {
            userTts.byId(id)?.let { imported ->
                return TtsTarget(id = id, title = imported.title, imported = imported)
            }
        }
        val spec = VoiceModels.ttsById(id)
        return TtsTarget(id = spec.id, title = spec.title, builtin = spec)
    }

    private fun ttsTargetReady(target: TtsTarget): Boolean = when {
        target.online != null -> target.online.isConfigured()
        target.remote != null -> target.remote.isConfigured()
        target.imported != null ->
            target.imported.packageInfo.isLocallyPlayable() && userTts.dirOf(target.imported).isDirectory
        target.builtin != null -> models.isReady(target.builtin)
        else -> false
    }

    private fun ttsMissingFeedback(target: TtsTarget): VoiceFeedback = when {
        target.online != null -> VoiceFeedback(
            "请先在「设置 → 语音」配置在线语音（服务地址与模型名）",
            VoiceFeedbackSeverity.Warning,
        )
        target.remote != null -> VoiceFeedback(
            "请先在「设置 → 语音」配置远端服务地址",
            VoiceFeedbackSeverity.Warning,
        )
        target.imported != null && !target.imported.packageInfo.isLocallyPlayable() -> VoiceFeedback(
            "「${target.title}」需在 PC 端加载，请配置远端服务",
            VoiceFeedbackSeverity.Info,
        )
        target.imported != null -> VoiceFeedback(
            "「${target.title}」的模型目录已不存在，请在「语音」里重新导入",
            VoiceFeedbackSeverity.Warning,
        )
        target.builtin != null -> missingFeedback(target.builtin)
        else -> VoiceFeedback("合成引擎不可用", VoiceFeedbackSeverity.Warning)
    }

    private fun ttsLoadFailedFeedback(target: TtsTarget): VoiceFeedback = when {
        target.online != null -> VoiceFeedback(
            "「${target.title}」连接失败，请检查服务地址、Key 与网络",
            VoiceFeedbackSeverity.Error,
        )
        target.remote != null -> VoiceFeedback(
            "「${target.title}」连接失败，请检查服务和网络",
            VoiceFeedbackSeverity.Error,
        )
        target.imported != null -> VoiceFeedback(
            "「${target.title}」加载失败，请检查模型文件",
            VoiceFeedbackSeverity.Error,
        )
        else -> VoiceFeedback("「${target.title}」加载失败，请删除后重新下载", VoiceFeedbackSeverity.Error)
    }

    /** 纯中文 VITS 内置模型才需要把英文换成中文近似读音；Kokoro、ZONOS3-Mini、远端服务和声明中英混读的导入模型都直接读原文。 */
    private fun usesLatinFallback(target: TtsTarget): Boolean {
        target.builtin?.let { return it.id != VoiceModels.KOKORO_TTS_ID && it.id != VoiceModels.ZONOS3_TTS_ID }
        target.imported?.let { imported ->
            val info = imported.packageInfo
            val langs = info.supportedLanguages
            if (info.mixedLanguage) return false
            return "zh" in langs && "en" !in langs
        }
        return false
    }

    private fun resolveSpeakerId(target: TtsTarget, settings: VoiceSettings, engine: TtsEngine): Int = when {
        target.online != null -> 0
        target.remote != null -> 0
        target.builtin?.id == VoiceModels.KOKORO_TTS_ID -> settings.ttsSpeakerId.coerceIn(
            VoiceModels.KOKORO_FEMALE_SIDS.first,
            VoiceModels.KOKORO_FEMALE_SIDS.last,
        )
        else -> settings.ttsSpeakerId.coerceIn(0, (engine.speakerCount() - 1).coerceAtLeast(0))
    }

    private fun createEngineFor(target: TtsTarget, settings: VoiceSettings): TtsEngine? = when {
        target.online != null -> OnlineTtsEngine(target.online)
        target.remote != null -> RemoteTtsEngine(target.remote)
        target.imported != null -> createImportedTtsEngine(target.imported.packageInfo, userTts.dirOf(target.imported))
        target.builtin?.id == VoiceModels.ZONOS3_TTS_ID ->
            Zonos3WebTtsEngine(context, models.dirOf(target.builtin)).also { engine ->
                engine.tuning = settings.zonos3
                engine.onStatus = { status -> postMain { ttsPreparing = status } }
            }
        target.builtin != null -> createTtsEngine(target.builtin, models.dirOf(target.builtin))
        else -> null
    }

    /** 引擎缓存 key：在线语音与远端服务把整份配置算进 key，改了地址 / 模型 / 音色会自动重建；本地模型只用 id。 */
    private fun ttsEngineKey(settings: VoiceSettings): String {
        if (settings.isOnlineTts) return "online:${settings.onlineTts.normalized().hashCode()}"
        val remote = settings.remoteTts.normalized()
        return if (VoiceModels.isRemoteTtsId(settings.ttsModelId)) "remote:${remote.hashCode()}"
        else "local:${settings.ttsModelId}"
    }

    /** 加载指定合成引擎；已加载的是同一目标 + 同一配置就直接复用，否则先释放旧引擎再加载。 */
    @Synchronized
    private fun ttsEngine(modelId: String, settings: VoiceSettings): TtsEngine? {
        val normalized = settings.normalized().copy(ttsModelId = modelId)
        val key = ttsEngineKey(normalized)
        ttsEngine?.let {
            if (ttsEngineModelId == key) {
                // 引擎缓存不按调校参数重建：命中时把最新调校写进 ZONOS3 引擎，下一次合成立即生效。
                (it as? Zonos3WebTtsEngine)?.tuning = normalized.zonos3
                markVoiceActivity()
                return it
            }
        }
        val oldReleased = releaseTts()
        // ttsEngine 只从协程 IO 线程调用：等旧引擎真正释放完再加载新模型，避免两份本地模型同时常驻把内存打爆。
        runCatching { oldReleased?.get(15, TimeUnit.SECONDS) }
        val target = resolveTtsTarget(normalized)
        val engine = runCatching { createEngineFor(target, normalized) }.getOrNull() ?: return null
        ttsEngine = engine
        ttsEngineModelId = key
        markVoiceActivity()
        return engine
    }

    /**
     * 预热当前合成引擎：目前仅 ZONOS3-Mini 需要（提前创建隐藏 WebView 并加载约 899 MB 权重），
     * 进入音色选择页或切换调校后调用，第一次试听 / 朗读不必再等初始化。其他引擎为空操作。
     */
    fun prewarmTts(settings: VoiceSettings) = prewarmTts(settings, retries = PREWARM_ACTIVITY_RETRIES)

    private fun prewarmTts(settings: VoiceSettings, retries: Int) {
        val normalized = settings.normalized()
        val target = resolveTtsTarget(normalized)
        if (target.builtin?.id != VoiceModels.ZONOS3_TTS_ID) return
        if (!ttsTargetReady(target)) return
        // 预热要挂在宿主 Activity 窗口上才能拿到 GPU 适配器；onStart 时 Activity 还没 resumed，隔 500ms 重试几次。
        val app = context.applicationContext as? studio.unl.vapor.VaporApplication
        if (app?.currentActivity() == null) {
            if (retries > 0) mainHandler.postDelayed({ prewarmTts(settings, retries - 1) }, 500L)
            return
        }
        scope.launch {
            runCatching { ttsEngine(target.id, normalized)?.prewarm() }
        }
    }

    /**
     * 释放已加载的合成引擎；传 [modelId] 时只释放该本地模型对应的引擎，避免误伤另一个已加载的引擎。
     * [keepZonosWarm] 为 true 时保留 ZONOS3-Mini 的 WebView（后台 / 空闲回收用），只有内存吃紧或切引擎才释放。
     */
    @Synchronized
    private fun releaseTts(modelId: String? = null, keepZonosWarm: Boolean = false): CompletableFuture<Void>? {
        if (modelId != null && ttsEngineModelId != "local:$modelId" && ttsEngineModelId != modelId) return null
        if (keepZonosWarm && ttsEngine is Zonos3WebTtsEngine) {
            markVoiceActivity()
            return null
        }
        val old = ttsEngine
        ttsEngine = null
        ttsEngineModelId = null
        postMain { ttsPreparing = null }
        if (old == null) return null
        val done = CompletableFuture<Void>()
        runCatching {
            ttsReleaseExecutor.execute {
                try {
                    old.release()
                } catch (_: Throwable) {
                    // native 释放失败不能再抛到主线程 / 协程外
                } finally {
                    done.complete(null)
                }
            }
        }.onFailure { done.complete(null) }
        return done
    }

    /** 删除用户导入模型：先停朗读、释放引擎，再删目录和索引。 */
    suspend fun deleteUserTtsModel(modelId: String): Result<Unit> {
        stopSpeaking()
        releaseTts(modelId)
        return userTts.delete(modelId)
    }

    /** 指定合成引擎的音色数：已加载时读原生引擎；未加载时 Kokoro 按 103、VITS 按 187、导入模型按清单、远端为 1。 */
    fun ttsSpeakerCount(modelId: String = VoiceModels.KOKORO_TTS_ID): Int {
        if (VoiceModels.isRemoteTtsId(modelId)) return 1
        if (VoiceModels.isUserTtsId(modelId)) {
            val imported = userTts.byId(modelId) ?: return 1
            val loaded = ttsEngine
            if (loaded != null && ttsEngineModelId == "local:$modelId") {
                return runCatching { loaded.speakerCount() }.getOrDefault(1).coerceAtLeast(1)
            }
            val fromManifest = imported.packageInfo.speakerCount.takeIf { it > 0 }
                ?: imported.packageInfo.speakers.maxOfOrNull { it.id + 1 }
                ?: 0
            return fromManifest.coerceAtLeast(1)
        }
        val spec = VoiceModels.ttsById(modelId)
        val loaded = ttsEngine
        if (loaded != null && ttsEngineModelId == "local:${spec.id}") {
            return runCatching { loaded.speakerCount() }.getOrDefault(1).coerceAtLeast(1)
        }
        return when {
            spec.id == VoiceModels.KOKORO_TTS_ID -> VoiceModels.KOKORO_SPEAKER_COUNT
            spec.id == VoiceModels.ZONOS3_TTS_ID -> VoiceModels.ZONOS3_VOICES.size.coerceAtLeast(1)
            else -> 187
        }
    }

    /** 一次朗读只创建一个流式 AudioTrack，避免每句重新建轨带来的句间空隙；阻塞写入在 IO 协程里调用。 */
    private fun createStreamPlayer(sampleRate: Int): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val bufferBytes = maxOf(
            (if (minBuffer > 0) minBuffer * 2 else 0),
            sampleRate * 4, // 约 1 秒缓冲，吸收下一句合成与播放之间的抖动
            4096,
        )
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** 写完最后一句后等待缓冲区里剩余音频播完，避免立刻 stop/release 把尾音截断。 */
    private fun awaitPlayback(track: AudioTrack, sampleRate: Int, totalFrames: Long) {
        val deadline = System.nanoTime() +
            totalFrames * 1_000_000_000L / sampleRate + 500_000_000L
        while (!stopSpeakingRequested && System.nanoTime() < deadline) {
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) break
            val played = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
            if (played >= totalFrames) break
            Thread.sleep(15)
        }
    }

    // ---------------------------------------------------------------- 反馈与生命周期

    private fun missingAsrFeedback(): VoiceFeedback {
        val specs = listOf(VoiceModels.STREAM) + VoiceModels.ASR_MODELS
        val active = specs.firstOrNull {
            val status = models.statusOf(it)
            status is ResourceStatus.Downloading || status is ResourceStatus.Installing
        }
        if (active != null) return missingFeedback(active)
        val failed = specs.firstOrNull { models.statusOf(it) is ResourceStatus.Failed }
        if (failed != null) return missingFeedback(failed)
        return VoiceFeedback(
            "请先下载语音识别模型",
            actionLabel = "去下载",
            actionModelId = STREAM.id,
        )
    }

    private fun missingFeedback(spec: VoiceModelSpec): VoiceFeedback {
        val status = models.statusOf(spec)
        val what = when (spec.kind) {
            VoiceModelKind.STREAMING_ASR, VoiceModelKind.ASR -> "语音输入"
            VoiceModelKind.TTS -> "朗读回复"
            VoiceModelKind.KWS -> "语音唤醒"
        }
        return when (status) {
            is ResourceStatus.Downloading ->
                VoiceFeedback(
                    "「${spec.title}」正在下载（${downloadPercent(status)}%），完成后才能$what",
                    actionLabel = "查看进度",
                    actionModelId = spec.id,
                )
            is ResourceStatus.Installing ->
                VoiceFeedback(
                    "「${spec.title}」正在校验安装，稍等一下",
                    actionLabel = "查看进度",
                    actionModelId = spec.id,
                )
            is ResourceStatus.Failed ->
                VoiceFeedback(
                    "「${spec.title}」上次下载失败（${status.message}），需要重新下载才能$what",
                    severity = VoiceFeedbackSeverity.Error,
                    actionLabel = "重新下载",
                    actionModelId = spec.id,
                )
            else ->
                VoiceFeedback(
                    "离线${spec.kind.label}模型还没下载（${spec.title}，${spec.sizeLabel}），下载后才能$what",
                    actionLabel = "去下载",
                    actionModelId = spec.id,
                )
        }
    }

    private fun downloadPercent(status: ResourceStatus): Int = when (status) {
        is ResourceStatus.Downloading -> (status.progress * 100).toInt().coerceIn(0, 100)
        is ResourceStatus.Installing -> 100
        else -> 0
    }

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /** ViewModel 销毁时释放所有原生引擎与线程。 */
    fun shutdown() {
        WakeRuntime.unregisterVoiceBusy(voiceBusyProbe)
        sessionSeq++
        stopRecordingRequested = true
        listenJob?.cancel()
        correctionJob?.cancel()
        stopSpeaking()
        endMicGuard()
        speakJob?.cancel()
        inputDuckToken = null
        audioDucker.releaseAll()
        releaseStreamEngine()
        runCatching { senseEngine?.release() }
        senseEngine = null
        senseEngineId = null
        releaseTts()
        runCatching { ttsReleaseExecutor.shutdown() }
        models.shutdown()
        scope.cancel()
    }

    companion object {
        /** 远端 Style-Bert-VITS2 引擎在设置与朗读提示里显示的名称。 */
        private const val REMOTE_TTS_TITLE = "Style-Bert-VITS2 二次元远端"
        /** 在线语音（OpenAI 兼容 /audio/speech）在提示与缓存里使用的标识与名称。 */
        const val ONLINE_TTS_ID = "tts-online"
        private const val ONLINE_TTS_TITLE = "在线语音"

        private const val MAX_RECORD_MS_STREAM = 60_000L
        private const val MAX_RECORD_MS_BATCH = 30_000L
        /** 语音引擎空闲这么久（无收音 / 识别 / 朗读）就释放常驻模型，避免退到聊天页后长期占着数百 MB native 内存。 */
        private const val VOICE_IDLE_RELEASE_MS = 5 * 60_000L
        /** 在线收音单次录音上限：整段上传，不宜过长（60 秒）。 */
        private const val MAX_RECORD_MS_ONLINE = 60_000L
        /** 流式模式：停顿 1.0 秒才算一句说完（0.75 秒偏急，容易把长句切碎）；连续说话最迟 20 秒切一段。 */
        const val STREAM_VAD_SILENCE_SECONDS = 1.0f
        const val STREAM_VAD_MAX_SPEECH_SECONDS = 20.0f
        /** 流式模式：最后一句说完后累计静音这么久就自动停止录音（VAD 1.0s 切句后再等约 0.8s）。 */
        const val STREAM_AUTO_STOP_SILENCE_MS = 1_800L
        /** 整句模式：停顿 1.0 秒切句 / 自动停止；最长 30 秒。 */
        const val BATCH_VAD_SILENCE_SECONDS = 1.0f
        const val BATCH_VAD_MAX_SPEECH_SECONDS = 30.0f
        /** silero VAD 最短有效语音：0.12 秒（默认 0.25 秒会把句首的单字 / 短语气词吞掉）。 */
        const val VAD_MIN_SPEECH_SECONDS = 0.12f
        /** 默认 VAD 人声阈值（与 silero 默认 0.6 一致）；实时语音操控模式可传更低值（如 0.45）提升小声说话灵敏度。 */
        const val VAD_THRESHOLD_DEFAULT = 0.6f
        /** 句子音频送 SenseVoice 定稿前，向前多切这么多毫秒，避免 VAD 起点切掉第一个字的声母。 */
        private const val SENSE_PREROLL_MS = 250
        /** 整句模式预览：新语音至少攒这么久（且不少于上次识别耗时的 4 倍）才刷新一次预览。 */
        private const val BATCH_PREVIEW_MIN_INTERVAL_MS = 800L
        private const val PREVIEW_LENGTH = 40
        /** 实时朗读在哪些字符后切句（和 TtsText.splitForSpeech 的句末标点保持一致；换行不算断句，避免语音被截断）。 */
        private val LIVE_SENTENCE_ENDERS = setOf('。', '！', '？', '；', '!', '?', ';', '…')
        /** 长时间没有句末标点时的软停顿位置（换行不参与断句，避免逐行截断）。 */
        private val LIVE_SOFT_BREAKS = setOf('，', '、', ',', '：', ':', ' ')
        /** 实时朗读一段话迟迟没有句末标点时最多攒这么多字就先读出去。 */
        private const val LIVE_MAX_PENDING_CHARS = 72
        /** 整段合成引擎在实时朗读时每次攒多少字符再合成；140 字左右（约 25~30 秒语料）既不成句切碎，第一声也能更快出来。 */
        private const val LIVE_BATCH_CHARS = 140
        /** 实时朗读流式文本停顿这么久就先把已攒的一批合成出来（流结束会立即刷新，不靠这个等待）。 */
        private const val LIVE_BATCH_QUIET_MS = 700L

        /** 预热时没有前台 Activity（onStart 阶段）最多隔 500ms 重试几次。 */
        private const val PREWARM_ACTIVITY_RETRIES = 6
        /** 实时朗读攒批时的轮询间隔。 */
        private const val LIVE_BATCH_POLL_MS = 120L
    }
}