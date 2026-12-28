// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt

/**
 * 界面缩放 / 字体大小的根组合入口：按外观设置覆写 [LocalDensity] 与 [LocalConfiguration]。
 * - uiScale：整体缩放 dp，所有界面元素与文字一起变大变小；100% 按 [UI_SCALE_BASELINE] 渲染；
 * - fontScale：只缩放文字（sp），不影响按钮、间距等 dp 尺寸。
 * 需要跟随缩放的界面（主界面、系统小帮手浮层）都套这一层。
 */
@Composable
fun VaporDisplayScale(
    uiScale: Float,
    fontScale: Float,
    content: @Composable () -> Unit,
) {
    val baseDensity = LocalDensity.current
    val baseConfig = LocalConfiguration.current
    val scale = effectiveUiScale(uiScale)
    val density = remember(baseDensity, scale, fontScale) {
        if (scale == 1f && fontScale == 1f) {
            baseDensity
        } else {
            Density(
                density = baseDensity.density * scale,
                fontScale = baseDensity.fontScale * fontScale,
            )
        }
    }
    // Configuration 里的屏幕尺寸仍是未缩放的 dp；按界面缩放同步折算，保证「屏幕高度 × 比例」这类
    // 用 Configuration 估算尺寸再换算 dp/px 的地方与实际可用空间一致。
    val configuration = remember(baseConfig, scale) {
        if (scale == 1f) {
            baseConfig
        } else {
            Configuration(baseConfig).apply {
                screenWidthDp = (baseConfig.screenWidthDp / scale).roundToInt()
                screenHeightDp = (baseConfig.screenHeightDp / scale).roundToInt()
                smallestScreenWidthDp = (baseConfig.smallestScreenWidthDp / scale).roundToInt()
            }
        }
    }
    CompositionLocalProvider(
        LocalDensity provides density,
        LocalConfiguration provides configuration,
        content = content,
    )
}