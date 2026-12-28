// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.wake

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import studio.unl.vapor.BuildConfig
import studio.unl.vapor.MainActivity
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.resources.ResourceManager
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.toResourceSpec

/**
 * 语音唤醒常驻前台服务（foregroundServiceType=microphone）。
 *
 * 低占用策略见 [WakeRuntime.shouldListen]：只在「亮屏已解锁 + 非省电模式 + 非通话 + App 不在前台 + 语音模块空闲」
 * 时打开 AudioRecord 并加载 3M 参数 int8 KWS 小模型；其余时间（息屏 / 省电 / 前台使用中 / 语音输入或朗读中）
 * 立即释放录音与引擎，且全程不持有唤醒锁——息屏待机零耗电。
 * 唤醒词命中后先放掉麦克风，再通过 [WakeLauncher] 拉起系统小帮手浮层（与系统默认助理同一个入口）。
 */
class WakeWordService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var engine: KeywordSpotterEngine? = null
    private var recorder: AudioRecord? = null

    override fun onCreate() {
        super.onCreate()
        // 服务真正在 onStartCommand 里 startForeground 成功后才置为 true，避免 UI 误判
        WakeRuntime.serviceRunning = false
        WakeRuntime.listening = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DEBUG_HIT -> if (BuildConfig.DEBUG) {
                // 调试构建专用（只有 debug 清单里的 DebugWakeReceiver 会发）：不走麦克风，直接验证「命中后的动作」。
                if (ensureForeground()) {
                    WakeRuntime.serviceRunning = true
                    WakeRuntime.listening = false
                    scope.launch { simulateWake() }
                }
                return START_NOT_STICKY
            }
        }
        if (!ensureForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        WakeRuntime.serviceRunning = true
        WakeRuntime.startFailures = 0
        WakeRuntime.lastError = null
        if (loopJob?.isActive != true) {
            loopJob = scope.launch { runLoop() }
        }
        // 进程被系统回收后不自动重启（Android 15 起也不允许后台重新拉起 microphone 前台服务），
        // 由 App 回到前台时按开关静默恢复（见 ChatViewModel.restoreWakeOnForeground）。
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        WakeRuntime.serviceRunning = false
        WakeRuntime.listening = false
        loopJob?.cancel()
        loopJob = null
        releaseCapture()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureForeground(): Boolean {
        return try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            WakeRuntime.lastError = e.message?.takeIf { it.isNotBlank() } ?: "系统拒绝启动语音唤醒服务"
            WakeRuntime.serviceRunning = false
            WakeRuntime.startFailures++
            false
        }
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager?.getNotificationChannel(CHANNEL_ID) == null) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, VaporI18n.localize("语音唤醒"), NotificationManager.IMPORTANCE_LOW).apply {
                    description = VaporI18n.localize("语音唤醒开启时显示：说「嘿 Vapor」或「小V」呼出小帮手")
                    setShowBadge(false)
                },
            )
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(VaporI18n.localize("Vapor 语音唤醒已开启"))
            .setContentText(VaporI18n.localize("说「嘿 Vapor」或「小V」呼出小帮手 · 亮屏空闲时监听"))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    // ---------------------------------------------------------------- 监听循环

    private suspend fun runLoop() {
        val chunk = ShortArray(CHUNK_SAMPLES)
        val samples = FloatArray(CHUNK_SAMPLES)
        var cooldownUntil = 0L
        try {
            while (currentCoroutineContext().isActive) {
                val ctx = applicationContext
                if (!WakeRuntime.shouldListen(ctx)) {
                    // 息屏 / 省电 / 前台使用中 / 语音模块忙：立刻放掉麦克风与模型，不持有任何唤醒锁
                    releaseCapture()
                    WakeRuntime.listening = false
                    delay(IDLE_POLL_MS)
                    continue
                }
                if (!WakeRuntime.modelReady(ctx)) {
                    // 模型没下载或正在下载 / 被删除：等它回来（下载在资源管理里进行，就绪后本循环自动恢复监听）
                    releaseCapture()
                    WakeRuntime.listening = false
                    delay(IDLE_POLL_MS)
                    continue
                }
                if (engine == null) {
                    val created = try {
                        KeywordSpotterEngine(
                            modelDir = ResourceManager.get(ctx).dirOf(VoiceModels.WAKE.toResourceSpec()),
                            keywordsFile = WakeKeywords.ensureFile(ctx),
                        )
                    } catch (e: Exception) {
                        WakeRuntime.lastError = "唤醒引擎加载失败：${e.message ?: "未知错误"}"
                        releaseCapture()
                        delay(RETRY_MS)
                        continue
                    }
                    engine = created
                }
                if (recorder == null) {
                    val opened = openRecorder()
                    if (opened == null) {
                        WakeRuntime.lastError = "无法启动录音（麦克风可能被其他应用占用）"
                        releaseCapture()
                        delay(RETRY_MS)
                        continue
                    }
                    recorder = opened
                    runCatching { opened.startRecording() }
                    if (opened.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                        WakeRuntime.lastError = "录音启动失败（麦克风不可用）"
                        releaseCapture()
                        delay(RETRY_MS)
                        continue
                    }
                }
                WakeRuntime.listening = true
                if (WakeRuntime.lastError != null) WakeRuntime.lastError = null
                val read = try {
                    recorder!!.read(chunk, 0, chunk.size)
                } catch (e: Exception) {
                    -1
                }
                if (read <= 0) {
                    releaseRecorder()
                    delay(POLL_MS)
                    continue
                }
                if (SystemClock.elapsedRealtime() < cooldownUntil) continue
                for (i in 0 until read) samples[i] = chunk[i] / 32768f
                val buffer = if (read == samples.size) samples else samples.copyOf(read)
                val keyword = try {
                    engine?.accept(buffer, KeywordSpotterEngine.SAMPLE_RATE)
                } catch (e: Exception) {
                    WakeRuntime.lastError = "唤醒检测异常：${e.message ?: "未知错误"}"
                    releaseCapture()
                    null
                }
                if (!keyword.isNullOrBlank()) {
                    // 命中：先放掉麦克风再拉起小帮手，避免与浮层里的语音输入抢麦
                    releaseCapture()
                    WakeRuntime.listening = false
                    WakeRuntime.lastKeyword = keyword
                    WakeRuntime.lastWakeAt = System.currentTimeMillis()
                    cooldownUntil = SystemClock.elapsedRealtime() + WAKE_COOLDOWN_MS
                    triggerWake(keyword)
                    delay(WAKE_SETTLE_MS)
                    if (!WakeRuntime.appForeground) {
                        // 系统静默拦截了后台弹出界面：把原因给给权限中心那行展示
                        WakeRuntime.lastError = "已听到唤醒词，但系统拦截了界面弹出（可在系统设置里允许 Vapor 后台弹出界面 / 关闭电池优化）"
                    }
                }
            }
        } finally {
            releaseCapture()
            WakeRuntime.listening = false
        }
    }

    private suspend fun simulateWake() {
        WakeRuntime.lastKeyword = "DEBUG"
        WakeRuntime.lastWakeAt = System.currentTimeMillis()
        triggerWake("DEBUG")
        delay(WAKE_SETTLE_MS)
    }

    private fun triggerWake(keyword: String) {
        val ok = WakeLauncher.launchHelper(this)
        if (!ok) {
            WakeRuntime.lastError = "唤醒成功，但系统不允许后台弹出界面"
        } else if (WakeRuntime.lastError?.contains("拦截") == true) {
            WakeRuntime.lastError = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(): AudioRecord? {
        val sampleRate = KeywordSpotterEngine.SAMPLE_RATE
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return null
        val bufferBytes = maxOf(minBuffer, sampleRate * 2 * 2)
        val opened = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        }.getOrNull() ?: return null
        if (opened.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { opened.release() }
            return null
        }
        return opened
    }

    private fun releaseRecorder() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        runCatching { r.release() }
    }

    private fun releaseCapture() {
        releaseRecorder()
        val e = engine
        engine = null
        runCatching { e?.release() }
    }

    companion object {
        const val CHANNEL_ID = "vapor_wake"
        const val NOTIFICATION_ID = 1002
        const val ACTION_START = "studio.unl.vapor.wake.START"
        const val ACTION_STOP = "studio.unl.vapor.wake.STOP"
        const val ACTION_DEBUG_HIT = "studio.unl.vapor.wake.DEBUG_HIT"

        /** 每次读 0.1 秒（1600 采样，16kHz/16bit 单声道）。 */
        private const val CHUNK_SAMPLES = 1600
        /** 空闲时轮询条件（是否该收音 / 模型是否就绪）的间隔：只做几次布尔判断，不碰麦克风。 */
        private const val IDLE_POLL_MS = 400L
        private const val POLL_MS = 60L
        private const val RETRY_MS = 3_000L
        /** 唤醒后冷却：给浮层启动、语音输入接管麦克风给出时间，避免同一句话重复触发。 */
        private const val WAKE_COOLDOWN_MS = 4_000L
        /** 拉起浮层后的复核等待：超过这个时间 App 还没到前台就认为被系统拦截了。 */
        private const val WAKE_SETTLE_MS = 1_100L
    }
}