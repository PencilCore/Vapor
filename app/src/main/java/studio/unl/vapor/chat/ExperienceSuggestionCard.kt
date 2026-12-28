// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

/**
 * 聊天流末尾的内联经验卡建议：跟在助手正文后面、随 LazyColumn 一起滚动，
 * 不再弹居中确认框打断用户。点「提炼为经验卡」才真正请求模型，点「暂不提炼」或右上角关闭即收起。
 */
@Composable
internal fun ExperienceSuggestionCard(
    stepCount: Int,
    threshold: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = VaporCorners.Soft
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VaporColors.ComposerSurface, shape)
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VaporIcon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = VaporColors.Primary,
            )
            VaporText(
                text = "要把这次任务沉淀为经验卡吗？",
                style = VaporType.BodySmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurface,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            val closeInteraction = rememberVaporInteractionSource()
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(VaporCorners.Floating)
                    .vaporPressOverlay(closeInteraction)
                    .vaporClickable(closeInteraction, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = VaporI18n.localize("暂不提炼"),
                    modifier = Modifier.size(16.dp),
                    tint = VaporColors.OnSurfaceVariant,
                )
            }
        }
        VaporText(
            text = "本次任务共执行 $stepCount 步工具调用",
            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = VaporColors.OnSurfaceVariant,
            modifier = Modifier.padding(end = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExperienceSuggestionTextButton(text = "暂不提炼", primary = false, onClick = onDismiss)
            ExperienceSuggestionTextButton(text = "提炼为经验卡", primary = true, onClick = onConfirm)
        }
    }
}

@Composable
private fun ExperienceSuggestionTextButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .height(34.dp)
            .widthIn(min = 56.dp)
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(
                fontSize = 13.sp,
                fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (primary) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}