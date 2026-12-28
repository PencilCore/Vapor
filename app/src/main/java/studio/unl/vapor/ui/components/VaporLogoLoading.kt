// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.theme.VaporColors

/**
 * Vapor 加载转圈：只让外圈云朵匀速转圈、眼睛保持正立不动（对应新建动画 [VaporLogoState.Loading]）。
 * 列表 / 页面还没加载出来时用它占位，替代纯文字「加载中…」。
 */
@Composable
fun VaporLogoLoading(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    tint: Color = VaporColors.LogoAccent,
) {
    VaporLogo(
        modifier = modifier
            .size(size)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
        state = VaporLogoState.Loading,
        tint = tint,
        contentDescription = VaporI18n.localize("加载中"),
    )
}

/** 列表 / 页面加载占位的居中排版：云朵转圈 Logo。 */
@Composable
fun VaporLogoLoadingState(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    tint: Color = VaporColors.LogoAccent,
    verticalPadding: Dp = 40.dp,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        VaporLogoLoading(size = size, tint = tint)
    }
}