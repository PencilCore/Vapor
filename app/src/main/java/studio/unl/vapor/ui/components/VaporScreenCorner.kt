// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView

/**
 * 读取屏幕物理的底部圆角半径（px，取左下 / 右下较大者）。
 * 直角屏或 Android 12 以下返回 0；窗口尺寸变化（旋转、分屏）时重新读取。
 */
@Composable
fun rememberScreenBottomCornerRadiusPx(): Int {
    val view = LocalView.current
    var radiusPx by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        fun read() {
            radiusPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val display = view.display
                if (display == null) {
                    0
                } else {
                    maxOf(
                        display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
                        display.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0,
                    )
                }
            } else {
                0
            }
        }
        read()
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> read() }
        view.addOnLayoutChangeListener(listener)
        onDispose {
            view.removeOnLayoutChangeListener(listener)
        }
    }
    return radiusPx
}