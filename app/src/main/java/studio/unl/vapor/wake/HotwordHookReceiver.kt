// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.wake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Root 侧热词 hook（Frida / Zygisk / SoundTrigger HAL）触发后的统一入口，替代软件 KWS 的命中回调。
 *
 * 外部（adb shell / root）通过显式广播唤起，例如：
 *   am broadcast -n studio.unl.vapor/.wake.HotwordHookReceiver \
 *       -a studio.unl.vapor.action.HOTWORD_HOOK --es keyword "Hey Google"
 *
 * 收到后与 [WakeWordService] 命中时走同一条链路：先记录唤醒状态，再经 [WakeLauncher] 拉起系统小帮手浮层。
 */
class HotwordHookReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_HOOK) return
        val app = context.applicationContext
        val keyword = intent.getStringExtra(EXTRA_KEYWORD)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_KEYWORD
        WakeRuntime.lastKeyword = keyword
        WakeRuntime.lastWakeAt = System.currentTimeMillis()
        WakeRuntime.lastHookAt = SystemClock.elapsedRealtime()
        val ok = WakeLauncher.launchHelper(app)
        if (!ok) {
            WakeRuntime.lastError = "热词 hook 已触发，但系统不允许后台弹出界面"
        } else if (WakeRuntime.lastError?.contains("拦截") == true) {
            WakeRuntime.lastError = null
        }
    }

    companion object {
        const val ACTION_HOOK = "studio.unl.vapor.action.HOTWORD_HOOK"
        const val EXTRA_KEYWORD = "keyword"
        const val DEFAULT_KEYWORD = "Hey Google"
    }
}