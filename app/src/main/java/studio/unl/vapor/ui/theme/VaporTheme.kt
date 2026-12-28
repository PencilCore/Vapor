// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle

/** Vapor 文字默认内容色；用 `VaporText` 或显式传色读取。 */
val LocalVaporContentColor = staticCompositionLocalOf { VaporColors.OnSurface }

/** Vapor 文字默认样式；未指定样式时使用正文 16/25。 */
val LocalVaporTextStyle = staticCompositionLocalOf { VaporType.Body }

/** Vapor 主题的内容色与默认文字样式容器；深浅色由 VaporColors 令牌决定，不写死明暗。 */
@Composable
fun VaporTheme(
    contentColor: Color = VaporColors.OnSurface,
    textStyle: TextStyle = VaporType.Body,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalVaporContentColor provides contentColor,
        LocalVaporTextStyle provides textStyle,
        content = content,
    )
}
