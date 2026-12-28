// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.wake

import android.content.Context

/**
 * 语音唤醒开关（默认关闭）：只保存用户意图，服务是否真的在跑以 [WakeRuntime.serviceRunning] 为准。
 *
 * [chargeOnly]：仅充电时监听——拔电立刻释放麦克风（状态栏麦克风图标消失），插电自动恢复监听。
 */
data class WakeSettings(
    val enabled: Boolean = false,
    val chargeOnly: Boolean = false,
)

class WakeStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_wake", Context.MODE_PRIVATE)

    fun load(): WakeSettings = WakeSettings(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        chargeOnly = prefs.getBoolean(KEY_CHARGE_ONLY, false),
    )

    fun save(settings: WakeSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putBoolean(KEY_CHARGE_ONLY, settings.chargeOnly)
            .apply()
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_CHARGE_ONLY = "charge_only"
    }
}