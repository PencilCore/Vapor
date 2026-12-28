// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

/**
 * 「推测三个问题」：跟在最后一条助手正文后面的三条可点击追问，随 LazyColumn 一起滚动，
 * 不打断阅读。每条都是一整行可点的轻卡片，点任意一条直接把它作为下一条用户消息发出。
 */
@Composable
internal fun FollowUpSuggestionsCard(
    questions: List<String>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (questions.isEmpty()) return
    val shape = VaporCorners.Soft
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VaporColors.ComposerSurface, shape)
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VaporIcon(
                imageVector = VaporGhostIcons.Sparkle,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = VaporColors.Primary,
            )
            VaporText(
                text = "猜你想问",
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
        questions.forEach { question ->
            FollowUpSuggestionRow(question = question, onClick = { onSelect(question) })
        }
    }
}

@Composable
private fun FollowUpSuggestionRow(
    question: String,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Small)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = question,
            modifier = Modifier.weight(1f),
            style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 19.sp),
            color = VaporColors.OnSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        VaporIcon(
            imageVector = VaporIcons.Send,
            contentDescription = null,
            modifier = Modifier
                .padding(start = 8.dp)
                .size(14.dp),
            tint = VaporColors.TextTertiary,
        )
    }
}