// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.sqrt

/**
 * 播报期间的「开口打断」检测器（半双工语音操控用）：
 * - TTS 播报时用 VOICE_COMMUNICATION 音源 + 系统 AEC（声学回声消除）一边说话一边听麦克风；
 * - 只做能量检测（不跑 ASR、不申请音频焦点、不静音媒体音量），连续 3 帧（约 120ms）超过自适应阈值才判定为「用户在说话」；
 * - 命中后回调 [onBargeIn]，由调用方立刻 stopSpeaking() 并进入下一轮收音；
 * - 自己的录音 sessionId 会登记到 [MicConflictWatcher]，不会被「别的应用占用麦克风就闭嘴」的保护误杀。
 *
 * 注意：需要 RECORD_AUDIO 权限（语音操控模式已有麦克风权限）。
 */
internal object BargeInDetector {
    private const val SAMPLE_RATE = 16000
    private const val FRAME = 640 // 40ms
    private const val CALIBRATE_FRAMES = 6 // 前 240ms 估计回声/底噪
    private const val TRIGGER_STREAK = 3 // 连续 120ms
    private const val MIN_RMS = 0.065f
    private const val FLOOR_FACTOR = 2.2f

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile
    private var generation = 0

    @Volatile
    var running: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun start(
        /** 日志前缀用途：「播报」「思考」等，只用于日志区分。 */
        label: String = "打断",
        /** 触发所需的最低 RMS：播报时 AEC 下有回声残留，用低阈值；安静思考时可调高一点防环境噪音误打断。 */
        minRms: Float = MIN_RMS,
        /** 连续多少帧（40ms/帧）超过阈值才触发。 */
        requiredStreak: Int = TRIGGER_STREAK,
        onEvent: (String) -> Unit,
        onBargeIn: (Float) -> Unit,
    ) {
        stop()
        val gen = ++generation
        running = true
        job = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufferBytes = maxOf(minBuf, FRAME * 2 * 10)
            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull()
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                if (generation == gen) running = false
                onEvent("开口打断检测不可用：录音器初始化失败（只能手动打断）")
                return@launch
            }
            val sessionId = runCatching { recorder.audioSessionId }.getOrDefault(0)
            MicConflictWatcher.registerOwnSession(sessionId)
            val aec = runCatching { AcousticEchoCanceler.create(sessionId) }.getOrNull()
            val aecOn = runCatching {
                aec?.enabled = true
                aec?.enabled == true
            }.getOrDefault(false)
            val ns = runCatching { NoiseSuppressor.create(sessionId) }.getOrNull()
            runCatching { ns?.enabled = true }
            val buf = ShortArray(FRAME)
            val calib = FloatArray(CALIBRATE_FRAMES)
            var frames = 0
            var floor = 0f
            var streak = 0
            var peak = 0f
            var triggered = false
            try {
                recorder.startRecording()
                onEvent("${label}开口打断检测已启动（VOICE_COMMUNICATION，AEC=${if (aecOn) "开" else "不可用"}，阈值=${"%.3f".format(minRms)}，连续${requiredStreak}帧）")
                while (isActive && generation == gen) {
                    val n = recorder.read(buf, 0, FRAME)
                    if (n <= 0) break
                    var sum = 0.0
                    for (i in 0 until n) {
                        val v = buf[i] / 32768f
                        sum += v * v
                    }
                    val rms = sqrt(sum / maxOf(1, n)).toFloat()
                    if (rms > peak) peak = rms
                    if (frames < CALIBRATE_FRAMES) {
                        // 校准期只估回声/底噪水平（取中位数），不允许触发：避免把 TTS 刚起声的那一下当成用户开口。
                        calib[frames] = rms
                        frames++
                        if (frames == CALIBRATE_FRAMES) {
                            val sorted = calib.copyOf().also { it.sort() }
                            floor = sorted[CALIBRATE_FRAMES / 2]
                            streak = 0
                        }
                    } else {
                        // 噪声底缓慢自适应（TTS 停顿处回声会掉下来）。
                        floor = floor * 0.99f + rms * 0.01f
                        val threshold = maxOf(minRms, floor * FLOOR_FACTOR)
                        if (rms > threshold) streak++ else streak = 0
                        if (streak >= requiredStreak) {
                            triggered = true
                            onEvent(
                                "${label}开口打断检测：命中用户人声 rms=${"%.2f".format(rms)} floor=${"%.2f".format(floor)} " +
                                    "peak=${"%.2f".format(peak)} frames=$frames aec=$aecOn",
                            )
                            if (generation == gen) onBargeIn(peak)
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                running = false
                if (!triggered && generation == gen) {
                    onEvent(
                        "开口打断检测结束（未触发）peak=${"%.2f".format(peak)} floor=${"%.2f".format(floor)} " +
                            "frames=$frames aec=$aecOn",
                    )
                }
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                MicConflictWatcher.unregisterOwnSession(sessionId)
            }
        }
    }

    fun stop() {
        generation++
        running = false
        job?.cancel()
        job = null
    }

    /** 停止并等录音器释放完（最多等 [timeoutMs]），避免下一轮 startListening 抢不到麦克风。 */
    suspend fun stopAndWait(timeoutMs: Long = 200L) {
        val j = job
        stop()
        if (j != null) runCatching { withTimeoutOrNull(timeoutMs) { j.join() } }
    }
}