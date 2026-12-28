// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/** 内联提示的语气：决定左侧色块、描边与文字颜色。 */
enum class InlineNoticeTone {
    Info,
    Success,
    Warning,
    Error,
}

private val InlineNoticeTone.color: Color
    get() = when (this) {
        InlineNoticeTone.Info -> VaporColors.OnSurfaceVariant
        InlineNoticeTone.Success -> VaporColors.Success
        InlineNoticeTone.Warning -> VaporColors.Warning
        InlineNoticeTone.Error -> VaporColors.Error
    }

/** Unified inline notice: 12dp semantic card, rounded tone marker, optional action and dismiss. */
@Composable
fun VaporInlineNotice(
    text: String,
    modifier: Modifier = Modifier,
    tone: InlineNoticeTone = InlineNoticeTone.Error,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    dismissLabel: String? = "知道了",
    onDismiss: (() -> Unit)? = null,
    maxLines: Int = 4,
) {
    val accent = tone.color
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, accent.copy(alpha = 0.32f), VaporCorners.Soft)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(width = 4.dp, height = 16.dp)
                .clip(VaporCorners.Pill)
                .background(accent),
        )
        Spacer(Modifier.width(8.dp))
        VaporText(
            text = text,
            modifier = Modifier.weight(1f),
            style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = if (tone == InlineNoticeTone.Info) VaporColors.OnSurfaceVariant else accent,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(8.dp))
            NoticeTextAction(
                text = actionLabel,
                color = VaporColors.Primary,
                onClick = onAction,
            )
        }
        if (dismissLabel != null && onDismiss != null) {
            Spacer(Modifier.width(8.dp))
            NoticeTextAction(
                text = dismissLabel,
                color = VaporColors.OnSurfaceVariant,
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun NoticeTextAction(
    text: String,
    color: Color,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    VaporText(
        text = text,
        modifier = Modifier
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        style = VaporType.Caption.copy(fontWeight = FontWeight.Medium),
        color = color,
        maxLines = 1,
    )
}