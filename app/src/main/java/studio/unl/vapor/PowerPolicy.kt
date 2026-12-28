// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** 省电策略求值结果：NORMAL 正常 / SAVER 智能省电 / ULTRA 极致省电。 */
enum class PowerLevel(val label: String) {
    NORMAL("正常"),
    SAVER("省电中"),
    ULTRA("极致省电"),
}

/**
 * 省电策略求值 + 系统状态探测（无副作用，便于单测）。
 *
 * 规则：
 * - OFF：不启用 App 省电策略；系统自带省电模式（Battery Saver）仍按既有行为降级（返回 SAVER），保持旧版体验；
 * - 所有非 OFF 档位在插电且 [PowerSaveSettings.exitWhenCharging] 时退出省电（返回 NORMAL）；
 * - ULTRA：常驻最强省电；
 * - SMART：[PowerSaveSettings.followSystem] 且系统省电模式开启，或电量 ≤ [PowerSaveSettings.batteryThreshold]
 *   （阈值 > 0）时进入 SAVER；否则 NORMAL。
 */
object PowerPolicy {
    fun evaluate(
        settings: PowerSaveSettings,
        systemPowerSave: Boolean,
        batteryPercent: Int,
        charging: Boolean,
    ): PowerLevel {
        val s = settings.normalized()
        if (s.mode == PowerSaveSettings.MODE_OFF) {
            return if (systemPowerSave) PowerLevel.SAVER else PowerLevel.NORMAL
        }
        if (s.exitWhenCharging && charging) return PowerLevel.NORMAL
        if (s.mode == PowerSaveSettings.MODE_ULTRA) return PowerLevel.ULTRA
        if (s.followSystem && systemPowerSave) return PowerLevel.SAVER
        if (s.batteryThreshold > 0 && batteryPercent in 0..s.batteryThreshold) return PowerLevel.SAVER
        return PowerLevel.NORMAL
    }

    /** 读当前系统状态（系统省电模式 / 电量 / 充电）并求值。 */
    fun current(context: Context, settings: PowerSaveSettings): PowerLevel {
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        return evaluate(
            settings = settings,
            systemPowerSave = power?.isPowerSaveMode == true,
            batteryPercent = batteryPercent(app),
            charging = isCharging(app),
        )
    }

    /**
     * 前台屏恒亮判定：省电策略开启「前台屏时恒亮屏」且 Agent 正在操作真实主屏（前台屏）时，持有屏幕常亮锁。
     * 只看开关与前台操作状态，不随省电档位 / 电量 / 系统省电模式变化（由用户显式开关决定）。
     */
    fun shouldKeepForegroundScreenOn(settings: PowerSaveSettings, foregroundActive: Boolean): Boolean =
        foregroundActive && settings.normalized().keepScreenOnForeground

    /** 电量百分比：优先用粘性电池广播（兼容性最好），失败回退 BatteryManager，再失败按 100 处理（不触发低电量）。 */
    private fun batteryPercent(context: Context): Int {
        val sticky = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        if (sticky != null) {
            val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) return (level * 100 / scale).coerceIn(0, 100)
        }
        val capacity = context.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        return if (capacity in 0..100) capacity else 100
    }

    private fun isCharging(context: Context): Boolean =
        context.getSystemService(BatteryManager::class.java)?.isCharging == true
}

/**
 * 在 Compose 里订阅省电策略的实时档位：监听系统省电模式与电池 / 充电状态广播，任一变化重新求值；
 * 策略设置本身变化时也会重建接收器并立即重算。
 */
@Composable
fun rememberPowerLevel(settings: PowerSaveSettings): PowerLevel {
    val context = LocalContext.current.applicationContext
    var level by remember(settings) { mutableStateOf(PowerPolicy.current(context, settings)) }
    DisposableEffect(context, settings) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                level = PowerPolicy.current(context, settings)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return level
}