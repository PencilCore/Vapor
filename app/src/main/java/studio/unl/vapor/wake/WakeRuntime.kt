// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.wake

import android.Manifest
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import studio.unl.vapor.VaporApplication
import studio.unl.vapor.assistant.SystemHelperActivity
import studio.unl.vapor.assistant.SystemHelperOverlay
import studio.unl.vapor.assistant.SystemHelperStore
import studio.unl.vapor.PowerLevel
import studio.unl.vapor.PowerPolicy
import studio.unl.vapor.SettingsStore
import studio.unl.vapor.resources.ResourceManager
import studio.unl.vapor.resources.ResourceStatus
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.toResourceSpec
import java.util.concurrent.CopyOnWriteArrayList

/** 系统小帮手设置页「语音唤醒」卡片的状态快照（每次读取时现算，不走 Flow）。 */
data class WakeStatus(
    val enabled: Boolean,
    val micGranted: Boolean,
    val notificationsGranted: Boolean,
    val batteryUnrestricted: Boolean,
    val modelReady: Boolean,
    val modelStatus: ResourceStatus,
    val serviceRunning: Boolean,
    val listening: Boolean,
    val lastError: String?,
    val chargeOnly: Boolean = false,
    val charging: Boolean = false,
) {
    /** 打开开关所需的四枚状态点都亮：麦克风、通知、电池优化白名单、唤醒模型。 */
    val prerequisiteReady: Boolean
        get() = micGranted && notificationsGranted && batteryUnrestricted && modelReady

    /** 开关真正生效：开关开着、服务在跑、权限齐。 */
    val active: Boolean
        get() = enabled && serviceRunning && micGranted && notificationsGranted
}

/**
 * 语音唤醒链路上各组件共享的轻量状态（不持有 Context、不创建 ChatViewModel）：
 * - 前台服务（[WakeWordService]）写：serviceRunning / listening / lastKeyword / lastWakeAt / lastError / startFailures；
 * - VaporApplication 的 ActivityLifecycleCallbacks 写：appForeground；
 * - VoiceController 注册：语音输入 / 朗读 / 校正期间让出麦克风；
 * - 系统小帮手设置页读 [snapshot] 展示状态点。
 */
object WakeRuntime {
    /** 应用是否在前台（任一 Activity 处于 started，含系统小帮手浮层）。 */
    @Volatile
    var appForeground: Boolean = false

    /** 前台服务是否存活（由 [WakeWordService] 维护）。 */
    @Volatile
    var serviceRunning: Boolean = false

    /** 服务此刻是否真的在收音检测（亮屏、空闲、模型已加载）。 */
    @Volatile
    var listening: Boolean = false
    @Volatile
    var lastKeyword: String = ""
    @Volatile
    var lastWakeAt: Long = 0L

    /** 最近一次收到 root 侧热词 hook 触发的时间（[SystemClock.elapsedRealtime]），0 表示从未收到。 */
    @Volatile
    var lastHookAt: Long = 0L
    @Volatile
    var lastError: String? = null

    /** 最近一次请求拉起服务的时间（防抖：避免界面轮询时反复 startForegroundService）。 */
    @Volatile
    var lastStartRequestAt: Long = 0L

    /** 连续启动失败次数（例如系统拒绝 microphone 前台服务）；服务成功启动后清零。 */
    @Volatile
    var startFailures: Int = 0

    private val voiceBusyProbes = CopyOnWriteArrayList<() -> Boolean>()

    /** VoiceController 注册「语音忙」探针：自身 busy 期间唤醒服务让出麦克风。 */
    fun registerVoiceBusy(probe: () -> Boolean) {
        if (!voiceBusyProbes.any { it === probe }) voiceBusyProbes.add(probe)
    }

    fun unregisterVoiceBusy(probe: () -> Boolean) {
        voiceBusyProbes.removeAll { it === probe }
    }

    fun isVoiceBusy(): Boolean = voiceBusyProbes.any { probe -> runCatching { probe() }.getOrDefault(false) }

    fun modelReady(context: Context): Boolean = ResourceManager.get(context).isReady(VoiceModels.WAKE.toResourceSpec())

    fun micGranted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun notificationsGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun batteryUnrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** 设备是否正在充电（含无线充电 / 反向充电）。 */
    fun isCharging(context: Context): Boolean =
        context.getSystemService(android.os.BatteryManager::class.java)?.isCharging == true

    /**
     * 是否应当收音。低占用策略——只在这几个条件同时满足时监听：
     * 服务在跑、App 不在前台、语音模块空闲（没在语音输入 / 朗读 / 校正）、亮屏且已解锁、非省电模式、非通话；
     * 用户打开「仅充电时监听」时还要求正在充电（拔电立刻释放麦克风，插电自动恢复）。
     * 息屏 / 锁屏时系统随时会冻结进程并收回麦克风，这里直接释放 AudioRecord 与引擎，也不持有唤醒锁：零待机耗电。
     */
    fun shouldListen(context: Context): Boolean {
        if (!serviceRunning) return false
        if (appForeground) return false
        if (isVoiceBusy()) return false
        // App 省电策略（设置 → 性能 → 省电策略）：智能 / 极致档暂停唤醒收音，退出省电后自动恢复监听。
        if (PowerPolicy.current(context, SettingsStore(context).load().powerSave) != PowerLevel.NORMAL) return false
        if (WakeStore(context).load().chargeOnly && !isCharging(context)) return false
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        if (!power.isInteractive) return false
        if (power.isPowerSaveMode) return false
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null && (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION)) {
            return false
        }
        return true
    }

    fun snapshot(context: Context, enabled: Boolean, chargeOnly: Boolean = false): WakeStatus {
        val rm = ResourceManager.get(context)
        val spec = VoiceModels.WAKE.toResourceSpec()
        return WakeStatus(
            enabled = enabled,
            micGranted = micGranted(context),
            notificationsGranted = notificationsGranted(context),
            batteryUnrestricted = batteryUnrestricted(context),
            modelReady = rm.isReady(spec),
            modelStatus = rm.statusOf(spec),
            serviceRunning = serviceRunning,
            listening = listening,
            lastError = lastError,
            chargeOnly = chargeOnly,
            charging = isCharging(context),
        )
    }

    /** 仅前台（App 界面里）调用：拉起语音唤醒前台服务。 */
    fun startService(context: Context) {
        val app = context.applicationContext
        lastStartRequestAt = SystemClock.elapsedRealtime()
        runCatching { app.startForegroundService(Intent(app, WakeWordService::class.java)) }
            .onFailure { lastError = it.message ?: "无法启动语音唤醒服务" }
    }

    fun stopService(context: Context) {
        val app = context.applicationContext
        runCatching { app.stopService(Intent(app, WakeWordService::class.java)) }
        serviceRunning = false
        listening = false
    }
}

/**
 * 唤醒后拉起系统小帮手：与系统默认助理入口同一个 Intent（ACTION_ASSIST → [SystemHelperActivity]）。
 *
 * 服务在后台直接 startActivity 会被 Android 10+ 的后台启动限制拦下；
 * Android 14+ 用官方通道：自己创建 PendingIntent 时声明 MODE_BACKGROUND_ACTIVITY_START_ALLOWED（creator），
 * 发送时同样声明 allowed（sender），系统就允许这次后台拉 Activity。旧系统直接 startActivity。
 */
object WakeLauncher {
    private const val REQUEST_WAKE = 0x7A4E
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 语音唤醒后显示小帮手：无障碍服务在线时直接挂无障碍浮层（[SystemHelperOverlay]），不启动 Activity——
     * 省掉一次 Activity 启动（呼出更快），也完全不碰任务栈；无障碍未连接 / 挂窗失败时再退回
     * ACTION_ASSIST → [SystemHelperActivity] 的老路。
     *
     * @return true 表示已直接显示浮层，或后台启动请求已成功发出（系统仍可能静默拦截，调用方可通过 [WakeRuntime.appForeground] 复核）。
     */
    fun launchHelper(context: Context): Boolean {
        val app = context.applicationContext
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (showOverlayHelper(app)) return true
            return launchHelperActivity(app)
        }
        // 回调线程：切到主线程挂浮层（挂不上再退回 Activity），不等结果直接返回已受理。
        mainHandler.post { if (!showOverlayHelper(app)) launchHelperActivity(app) }
        return true
    }

    /** 无障碍在线时直接在主线程把小帮手挂成无障碍浮层；挂不上（服务未连接等）返回 false，由调用方走 Activity。 */
    private fun showOverlayHelper(app: Context): Boolean {
        val vaporApp = app as? VaporApplication ?: return false
        return runCatching {
            val vm = vaporApp.chatViewModel()
            val autoListen = SystemHelperStore(app).load().autoListen
            SystemHelperOverlay.show(app, vm, autoListen = autoListen, keyboardHint = false)
        }.getOrDefault(false)
    }

    private fun launchHelperActivity(context: Context): Boolean {
        val intent = Intent(Intent.ACTION_ASSIST).apply {
            setClassName(context.packageName, SystemHelperActivity::class.java.name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val viaPendingIntent = runCatching { sendViaPendingIntent(context, intent) }.isSuccess
            if (viaPendingIntent) return true
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    private fun sendViaPendingIntent(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val creatorOptions = ActivityOptions.makeBasic().apply {
            setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        val pending = PendingIntent.getActivity(
            context,
            REQUEST_WAKE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            creatorOptions.toBundle(),
        )
        val senderOptions = ActivityOptions.makeBasic().apply {
            setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        }
        pending.send(context, 0, null, null, null, null, senderOptions.toBundle())
    }
}