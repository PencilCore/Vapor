// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 聊天流里的「展开类」轻量按钮：无背景、无边框，整行可点的居中一行。
 * 水平居中排布：一行文字 + 向下箭头；平时完全透明不打断正文，只有按压时的 vaporPressOverlay 反馈。
 */
@Composable
internal fun ChatMoreButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(fontSize = 13.sp),
            color = VaporColors.Primary,
            maxLines = 1,
        )
        Spacer(Modifier.width(4.dp))
        VaporIcon(
            imageVector = ChatGlyphs.ArrowDown,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = VaporColors.Primary,
        )
    }
}