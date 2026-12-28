// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager

/** 一轮普通对话运行的 CPU 唤醒锁上限：到点自动释放，避免异常时一直耗电。 */
private const val AGENT_RUN_WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L
private const val AGENT_RUN_WAKE_LOCK_TAG = "vapor:agent-run"

/** 前台保活服务：只在任务运行期间显示常驻通知，并持有 CPU 唤醒锁防止锁屏后进程被挂起。不承载业务数据。 */
class AgentRunService : android.app.Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        wakeLock = runCatching {
            getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, AGENT_RUN_WAKE_LOCK_TAG)?.apply {
                setReferenceCounted(false)
            }
        }.getOrNull()
    }

    /** 锁屏/熄屏后 CPU 会进入深度休眠，模型请求、流式输出和虚拟屏调度线程都被冻结；运行期间用 PARTIAL_WAKE_LOCK 保持 CPU 清醒。 */
    private fun ensureWakeLock() {
        val lock = wakeLock ?: return
        runCatching {
            if (!lock.isHeld) lock.acquire(AGENT_RUN_WAKE_LOCK_TIMEOUT_MS)
        }
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = RunNotice.create(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(RunNotice.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(RunNotice.NOTIFICATION_ID, notification)
            }
            ensureWakeLock()
        } catch (_: Throwable) {
            // 系统拒绝前台化（如后台启动限制）时不要崩溃：退化为尽力而为的后台执行，任务本身挂在 ViewModel 上照常收尾。
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        super.onDestroy()
    }
}

internal fun startAgentRunService(context: Context) {
    context.startForegroundService(Intent(context, AgentRunService::class.java))
}

internal fun stopAgentRunService(context: Context) {
    context.stopService(Intent(context, AgentRunService::class.java))
}