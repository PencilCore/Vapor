// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import studio.unl.vapor.PowerLevel

/**
 * 全局视觉效果开关：关闭后所有实时模糊（边缘渐变模糊、毛玻璃弹层背景）都不再挂 RenderEffect；
 * 壁纸模糊为一次性预渲染位图，不受此开关影响。
 * 由 MainActivity 根据「禁用模糊」「省电模式下自动禁用」与省电策略统一更新。
 */
object VaporEffects {
    var blurEnabled by mutableStateOf(true)

    /** 省电策略当前档位（由 MainActivity 按省电策略 + 系统状态统一计算）：Logo / 壁纸 / 虚拟屏等据此降档。 */
    var powerSaveLevel by mutableStateOf(PowerLevel.NORMAL)

    /** 是否处于任一省电档（智能或极致）。 */
    val powerSave: Boolean get() = powerSaveLevel != PowerLevel.NORMAL
}

/** 监听系统省电模式（Battery Saver）状态，进入/退出省电模式时自动触发重组。 */
@Composable
fun rememberPowerSaveMode(): Boolean {
    val context = LocalContext.current.applicationContext
    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }
    var powerSave by remember(powerManager) { mutableStateOf(powerManager?.isPowerSaveMode == true) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                powerSave = powerManager?.isPowerSaveMode == true
            }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return powerSave
}