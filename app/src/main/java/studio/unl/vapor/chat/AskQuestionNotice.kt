// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.PendingAskNotice
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

/**
 * 其他会话挂起的 ask_question 应用内提醒列表：每条带会话名与问题要点，
 * 点击整条切到对应会话作答；系统通知作为后台兜底，这里是前台可见的主入口。
 */
@Composable
internal fun AskQuestionNoticeHost(
    notices: List<PendingAskNotice>,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (notices.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        notices.forEach { notice ->
            AskQuestionNoticeBanner(
                notice = notice,
                onClick = { onOpen(notice.convId) },
            )
        }
    }
}

@Composable
private fun AskQuestionNoticeBanner(
    notice: PendingAskNotice,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VaporColors.GlassSurfaceStrong)
            .border(1.dp, VaporColors.GlassBorder, shape)
            .vaporClickable(interaction, onClick = onClick)
            .padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(VaporColors.Primary),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            if (notice.conversationTitle.isNotBlank()) {
                VaporText(
                    text = VaporI18n.t(
                        "来自「${notice.conversationTitle}」",
                        "From “${notice.conversationTitle}”",
                    ),
                    style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
                    color = VaporColors.Primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
            }
            VaporText(
                text = notice.question,
                style = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 19.sp),
                color = VaporColors.OnSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (notice.questionCount > 1) {
                Spacer(Modifier.height(2.dp))
                VaporText(
                    text = VaporI18n.t(
                        "共 ${notice.questionCount} 个问题",
                        "${notice.questionCount} questions in total",
                    ),
                    style = VaporType.Caption,
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        VaporIcon(
            imageVector = VaporIcons.ChevronRight,
            contentDescription = "查看会话",
            modifier = Modifier.size(18.dp),
            tint = VaporColors.Primary,
        )
    }
}
