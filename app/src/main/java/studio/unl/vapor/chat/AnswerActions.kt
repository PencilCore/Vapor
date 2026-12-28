// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.annotationInkRegion
import studio.unl.vapor.tint
import studio.unl.vapor.rememberAnnotationHalo
import studio.unl.vapor.rememberAnnotationInkState
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import java.util.Locale

/** 聊天区通用的小号图标操作按钮：无 ripple、按压白色叠加层。 */
@Composable
internal fun ChatIconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = VaporColors.OnSurfaceVariant,
    enabled: Boolean = true,
    buttonSize: Dp = 36.dp,
    iconSize: Dp = 18.dp,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = modifier
            .size(buttonSize)
            .vaporPressOverlay(interaction, enabled)
            .vaporClickable(interaction, enabled, onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = if (enabled) tint else tint.copy(alpha = 0.38f),
        )
    }
}

/** 分支切换的小箭头（‹ / ›）：无底色、按压反馈，比消息操作条图标按钮略窄，给右侧页码省出宽度。 */
@Composable
private fun SwipeArrowButton(
    label: String,
    description: String,
    onClick: () -> Unit,
    tint: Color = VaporColors.OnSurfaceVariant,
    shadow: Shadow? = null,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .size(28.dp)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = label,
            style = VaporType.Body.copy(fontSize = 18.sp, lineHeight = 20.sp, shadow = shadow),
            color = tint,
            maxLines = 1,
        )
    }
}

/** 本条回答消耗的 Token 展示：紧凑纯数字，不带 “tokens” 字样（999 / 1.2k / 12.3k / 123k / 1.2M）。 */
internal fun formatMessageTokens(tokens: Long): String {
    if (tokens < 1_000L) return tokens.toString()
    if (tokens < 1_000_000L) {
        val k = tokens / 1_000.0
        val text = if (k >= 100.0) {
            String.format(Locale.US, "%.0f", k)
        } else {
            String.format(Locale.US, "%.1f", k).removeSuffix(".0")
        }
        return if (text == "1000") "1M" else "${text}k"
    }
    val m = tokens / 1_000_000.0
    return String.format(Locale.US, "%.1f", m).removeSuffix(".0") + "M"
}

/** 本条回答耗时：紧凑纯数字，不带中文单位（1.2s / 12s / 1:05），毫秒级（<0.1 秒）不显示。 */
internal fun formatMessageElapsed(elapsedMs: Long?): String? {
    if (elapsedMs == null || elapsedMs < 100L) return null
    return when {
        elapsedMs < 60_000L -> {
            val seconds = String.format(Locale.ROOT, "%.1f", elapsedMs / 1000.0).removeSuffix(".0")
            "${seconds}s"
        }
        else -> String.format(Locale.US, "%d:%02d", elapsedMs / 60_000L, (elapsedMs % 60_000L) / 1000L)
    }
}

/**
 * 消息左下角的操作条：复制、复制全文、朗读、重新生成、删除本轮靠左排成一排；
 * 最右侧依次是本条回答的紧凑数字（耗时 + Token 消耗量）和分支切换 ‹ 2/2 ›（页码在最右端）。
 * 复制成功后图标短暂变成对勾并给出文字反馈。
 */
@Composable
internal fun MessageActionBar(
    text: String,
    modifier: Modifier = Modifier,
    fullText: String? = null,
    showTurnActions: Boolean = false,
    showCopy: Boolean = true,
    /** 是否显示朗读按钮（仅带正文的助手消息）。 */
    showSpeak: Boolean = false,
    /** 这条消息是否正在朗读：图标切到停止样式。 */
    speaking: Boolean = false,
    onSpeak: () -> Unit = {},
    /** 本条回答的真实墙钟耗时（毫秒）；没有记录时不显示。 */
    elapsedMs: Long? = null,
    /** 本条回答消耗的 Token 总量；0 / null 不显示。 */
    tokens: Long? = null,
    /** 同级分支（候选回复 / 开场白）的当前序号（从 0 起）与总数；总数 ≤ 1 时不显示切换箭头。 */
    swipeIndex: Int = -1,
    swipeCount: Int = 0,
    onSwipePrev: () -> Unit = {},
    onSwipeNext: () -> Unit = {},
    onRegenerate: () -> Unit = {},
    onDelete: () -> Unit = {},
) {
    val context = LocalContext.current
    val copied = rememberCopiedFlag()
    val copiedAll = rememberCopiedFlag()
    // 操作条图标 / 分支页码 / 耗时与 Token 都直接画在页面底色上：接入实时可读性适配，
    // 固定灰字在透出壁纸的亮底上会发灰发糊；亮底自动提亮成近白主墨或换深墨，并补字缘柔光。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)
    // 层级：分支切换箭头与操作图标走 IconAccent（浅色强调色 / 深色墨白，略柔）；耗时 / Token 与页码数字仍是中性墨色。
    val pagerArrowTint = ink.tint(VaporColors.IconAccent, baseAlpha = 0.94f)
    val pagerTint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.94f)
    val actionTint = ink.tint(VaporColors.IconAccent, baseAlpha = 0.88f)
    val metaTint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.72f, muted = true)
    // 操作条按钮统一缩成 32dp：6 个图标 + 数字耗时/Token + 右侧分支页码，窄屏也要能一行放下不截断。
    val actionButtonSize = 32.dp
    Row(
        modifier = modifier
            .fillMaxWidth()
            .annotationInkRegion(inkState),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        if (showCopy) {
            ChatIconAction(
                icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                contentDescription = VaporI18n.localize(if (copied.show) "已复制" else "复制"),
                tint = if (copied.show) ink.tint(VaporColors.Success) else actionTint,
                onClick = { if (context.copyToClipboard(text)) copied.trigger() },
                buttonSize = actionButtonSize,
                // 32dp 按压热区里图标居中会内缩 7dp：左移同样的距离，让第一个图标与正文左缘真对齐。
                modifier = Modifier.offset(x = (-7).dp),
            )
            if (fullText != null) {
                ChatIconAction(
                    icon = if (copiedAll.show) ChatGlyphs.Copied else ChatGlyphs.FullCopy,
                    contentDescription = VaporI18n.localize(if (copiedAll.show) "已复制全文" else "复制含思考过程的全文"),
                    tint = if (copiedAll.show) ink.tint(VaporColors.Success) else actionTint,
                    onClick = { if (context.copyToClipboard(fullText)) copiedAll.trigger() },
                    buttonSize = actionButtonSize,
                )
            }
        }
        if (showSpeak) {
            ChatIconAction(
                icon = if (speaking) ChatGlyphs.StopSpeaking else ChatGlyphs.Speak,
                contentDescription = VaporI18n.localize(if (speaking) "停止朗读" else "朗读"),
                tint = if (speaking) VaporColors.Primary else actionTint,
                onClick = onSpeak,
                buttonSize = actionButtonSize,
            )
        }
        if (showTurnActions) {
            ChatIconAction(
                icon = ChatGlyphs.Retry,
                contentDescription = VaporI18n.localize("重新生成本轮回答"),
                tint = actionTint,
                onClick = onRegenerate,
                buttonSize = actionButtonSize,
            )
            ChatIconAction(
                icon = ChatGlyphs.Delete,
                contentDescription = VaporI18n.localize("删除本轮对话"),
                tint = actionTint,
                onClick = onDelete,
                buttonSize = actionButtonSize,
            )
        }
        if (copied.show || copiedAll.show) {
            VaporText(
                text = if (copiedAll.show) "已复制全文" else "已复制",
                modifier = Modifier.padding(start = 4.dp),
                style = VaporType.Caption.copy(shadow = halo),
                color = ink.tint(VaporColors.Success),
                maxLines = 1,
            )
        }
        val elapsedText = formatMessageElapsed(elapsedMs)
        val tokenText = tokens?.takeIf { it > 0L }?.let { formatMessageTokens(it) }
        Spacer(Modifier.weight(1f))
        if (elapsedText != null || tokenText != null) {
            // 右侧两行纯数字小字：耗时（1.2s）+ Token 用量（1.2k）。不再带中文单位，字号收紧一档，窄屏也不会被挤成省略号。
            Column(
                modifier = Modifier.padding(start = 2.dp, end = 2.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.Center,
            ) {
                elapsedText?.let {
                    VaporText(
                        text = it,
                        style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 13.sp, shadow = halo),
                        color = metaTint,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.End,
                    )
                }
                tokenText?.let {
                    VaporText(
                        text = it,
                        style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 13.sp, shadow = halo),
                        color = metaTint,
                        maxLines = 1,
                        softWrap = false,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        // 分支页码固定在最右端：‹ 2/2 ›；28dp 箭头热区里的字形居中内缩约 11dp，右移同样距离让 › 贴齐正文右缘。
        if (swipeCount > 1 && swipeIndex >= 0) {
            Row(
                modifier = Modifier.offset(x = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SwipeArrowButton(label = "‹", description = "上一条候选回复", onClick = onSwipePrev, tint = pagerArrowTint, shadow = halo)
                VaporText(
                    text = "${swipeIndex + 1}/$swipeCount",
                    style = VaporType.Caption.copy(fontWeight = FontWeight.Medium, shadow = halo),
                    color = pagerTint,
                    maxLines = 1,
                    softWrap = false,
                )
                SwipeArrowButton(label = "›", description = "下一条候选回复", onClick = onSwipeNext, tint = pagerArrowTint, shadow = halo)
            }
        }
    }
}