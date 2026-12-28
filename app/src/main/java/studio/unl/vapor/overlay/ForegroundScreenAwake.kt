// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import android.app.Application
import android.content.Context
import android.os.PowerManager
import com.pencilcore.vapor.android.ForegroundOverlayBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import studio.unl.vapor.PowerPolicy
import studio.unl.vapor.PowerSaveSettings
import studio.unl.vapor.SettingsStore

/**
 * 省电策略 · 前台屏时恒亮屏：
 * 当前正在操作真实主屏（[ForegroundOverlayBus] 激活 = foreground 工具 / 无障碍主屏动作进行中）
 * 且设置里「前台屏时恒亮屏」开启时，持有一把屏幕常亮唤醒锁，让整个前台操作期间（含模型思考间隔）
 * 主屏按系统屏幕超时也不会熄灭；前台操作结束（任务结束 / 停止 / 回到 Vapor / 无障碍断开使总线 dismiss）
 * 或关掉开关后立即释放。与悬浮球是否显示 / 被隐藏无关；不随省电档位 / 电量 / 系统省电模式变化。
 */
internal object ForegroundScreenAwakeHost {
    private const val WAKE_LOCK_TAG = "vapor:foreground-screen"

    /** 安全上限：即使极端情况下总线长时间没被 dismiss，到点也自动释放，不会一直耗电。 */
    private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L

    @Volatile
    private var installed = false

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    /** 省电策略设置快照：判定只看 keepScreenOnForeground，其余字段保持默认即可。 */
    private val powerSaveFlow = MutableStateFlow(PowerSaveSettings())

    /** 应用进程入口调用：全局只安装一次。 */
    fun install(app: Application) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val application = app.applicationContext
            powerSaveFlow.value = runCatching { SettingsStore(application).load().powerSave.normalized() }
                .getOrDefault(PowerSaveSettings())
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            scope.launch {
                combine(ForegroundOverlayBus.state, powerSaveFlow) { fg, powerSave ->
                    PowerPolicy.shouldKeepForegroundScreenOn(powerSave, foregroundActive = fg.active)
                }.collect { hold -> apply(application, hold) }
            }
        }
    }

    /** 设置变化后立即同步：关掉立刻释放；开启且前台操作进行中立刻持有。 */
    fun setKeepScreenOnForeground(enabled: Boolean) {
        powerSaveFlow.update { it.copy(keepScreenOnForeground = enabled) }
    }

    private fun apply(context: Context, hold: Boolean) {
        if (hold) acquire(context) else release()
    }

    @Suppress("DEPRECATION")
    private fun acquire(context: Context) {
        val lock = wakeLock ?: runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, WAKE_LOCK_TAG)
                ?.apply { setReferenceCounted(false) }
        }.getOrNull()?.also { wakeLock = it } ?: return
        runCatching {
            if (!lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun release() {
        val lock = wakeLock ?: return
        runCatching { if (lock.isHeld) lock.release() }
    }
}