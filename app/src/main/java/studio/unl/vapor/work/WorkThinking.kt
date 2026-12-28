// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.AnnotationInk
import studio.unl.vapor.ThoughtTextFontSizeSp
import studio.unl.vapor.annotationInkRegion
import studio.unl.vapor.chat.ChatGlyphs
import studio.unl.vapor.chat.ChatIconAction
import studio.unl.vapor.chat.chatLeading
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.chat.rememberCopiedFlag
import studio.unl.vapor.markdown.LocalStreamCharPop
import studio.unl.vapor.markdown.LocalStreamGlintClock
import studio.unl.vapor.markdown.VaporMarkdown
import studio.unl.vapor.markdown.rememberStreamGlintClock
import studio.unl.vapor.rememberAnnotationHalo
import studio.unl.vapor.rememberAnnotationInkState
import studio.unl.vapor.tint
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

private const val ThoughtWindowRatio = 0.25f

/** 思考正文基准不透明度：直接压在页面底色上，比旧版 0.92 更实，避免在壁纸上发灰看不清。 */
private const val ThoughtBodyAlpha = 0.96f

/** 思考状态行（「思考已完成 · 用时 X 秒」等）基准不透明度。 */
private const val ThoughtLabelAlpha = 0.94f

private data class ScrollSample(
    val offset: Int,
    val ceiling: Int,
    val dragging: Boolean,
)

/**
 * 工作过程里的紧凑思考块：一行状态文案，正文最多占屏幕高度的四分之一。
 * 流式期间默认展开并自动追尾；用户点过之后按手动选择固定。
 * 思考过程不铺底板 / 描边，文字直接落在页面底色上；按实时背景推导自适应墨色（亮 / 花背景自动提亮、加柔光或转深墨）。
 */
@Composable
internal fun ThoughtRow(
    entryKey: String,
    text: String,
    streaming: Boolean,
    seconds: Int?,
    /** 同一轮里的第二段及之后的思考块：标题改叫「继续思考」，不再重复「思考已完成」。 */
    continued: Boolean = false,
) {
    // 0 = 默认展开（用户可手动收起），1 = 手动展开，2 = 手动收起
    var mode by rememberSaveable(entryKey) { mutableIntStateOf(0) }
    val open = mode != 2
    val autoTail = mode == 0
    val screen = LocalConfiguration.current.screenHeightDp
    val heightCap = if (screen > 0) (screen * ThoughtWindowRatio).dp else 200.dp
    val fallbackScroll = rememberScrollState()
    val label = when {
        streaming -> if (continued) "继续思考…" else "正在思考…"
        continued -> "继续思考"
        else -> seconds?.takeIf { it > 0 }?.let { "思考已完成 · 用时 $it 秒" } ?: "思考已完成"
    }
    // 状态行与正文都直接压在页面底色上：整块上报位置，实时采样正后方背景推导墨色 / 柔光。
    val inkState = rememberAnnotationInkState()
    val ink = inkState.ink
    val halo = rememberAnnotationHalo(ink, LocalDensity.current)
    val labelStyle = VaporType.BodySmall.copy(fontSize = 13.5.sp, shadow = halo)
    val context = LocalContext.current
    val copied = rememberCopiedFlag()

    Column(modifier = Modifier.fillMaxWidth().annotationInkRegion(inkState)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = RailRowHeight)
                .clickable { mode = if (open) 2 else 1 },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShimmerCaption(
                text = label,
                live = streaming,
                style = labelStyle,
                tint = ink.tint(VaporColors.OnSurface, baseAlpha = ThoughtLabelAlpha),
                liveAlpha = 0.94f,
                sheenTint = ink.tint(VaporColors.OnSurface, baseAlpha = 1f),
                modifier = Modifier.weight(1f, fill = false),
            )
            if (text.isNotBlank()) {
                // 思考过程单独提供复制入口：头部小按钮整段复制 + 正文长按进入系统文本选择（可选片段复制）。
                ChatIconAction(
                    icon = if (copied.show) ChatGlyphs.Copied else ChatGlyphs.Copy,
                    contentDescription = VaporI18n.localize(if (copied.show) "已复制" else "复制思考过程"),
                    tint = if (copied.show) {
                        VaporColors.Success
                    } else {
                        ink.tint(VaporColors.OnSurface, baseAlpha = 0.86f)
                    },
                    buttonSize = 28.dp,
                    iconSize = 15.dp,
                    onClick = { if (context.copyToClipboard(text)) copied.trigger() },
                )
            }
            FoldChevron(
                open = open,
                contentDescription = VaporI18n.localize(if (open) "收起思考过程" else "展开思考过程"),
                modifier = Modifier.padding(start = 2.dp, end = 4.dp),
                tint = ink.tint(VaporColors.OnSurface, baseAlpha = 0.66f, muted = true),
            )
        }
        AnimatedVisibility(
            visible = open && text.isNotBlank(),
            enter = UnfoldEnter,
            exit = FoldExit,
        ) {
            // 思考过程不要底板 / 描边：正文与状态行同列直接落在页面底色上，背景不足时由实时墨色（提亮 / 深墨 / 柔光）补齐可读性。
            val bodyModifier = Modifier
                .fillMaxWidth()
                .padding(end = 4.dp, top = 1.dp, bottom = 8.dp)
            val contentCap = heightCap.coerceAtLeast(72.dp)
            if (autoTail) {
                FollowingViewport(
                    maxHeight = contentCap,
                    modifier = bodyModifier,
                ) {
                    ThoughtBody(text, streaming, ink, halo)
                }
            } else {
                Box(
                    modifier = bodyModifier
                        .heightIn(max = contentCap)
                        .verticalScroll(fallbackScroll),
                ) {
                    ThoughtBody(text, streaming, ink, halo)
                }
            }
        }
    }
}

/** 思考正文：长按进入系统文本选择，可拖手柄选片段复制；整段复制用头部复制按钮；流式期间叠一层向右扫出的流光。 */
@Composable
private fun ThoughtBody(text: String, streaming: Boolean, ink: AnnotationInk, halo: Shadow?) {
    ThoughtText(text, streaming, ink, halo)
}

@Composable
internal fun ThoughtText(
    text: String,
    streaming: Boolean = false,
    ink: AnnotationInk = AnnotationInk.Baseline,
    halo: Shadow? = null,
) {
    val glintClock = rememberStreamGlintClock(streaming)
    CompositionLocalProvider(
        LocalStreamGlintClock provides glintClock,
        // 思考过程流式期间每个新字淡入上移：先快后缓的曲线，不回弹不缩放，文字到达即全部可见。
        LocalStreamCharPop provides streaming,
    ) {
        VaporMarkdown(
            text = text,
            style = VaporType.BodySmall.copy(
                fontSize = ThoughtTextFontSizeSp.sp,
                letterSpacing = 0.sp,
                shadow = halo,
            ).chatLeading(),
            color = ink.tint(VaporColors.OnSurface, baseAlpha = ThoughtBodyAlpha),
            selectable = true,
        )
    }
}

/**
 * 固定高度的流式正文窗口：内容增长时贴住底部；用户向上拖动后暂停跟随，滑回底部恢复。
 * 顶部用 DstIn 渐隐提示上方还有被裁掉的内容。
 */
@Composable
private fun FollowingViewport(
    modifier: Modifier = Modifier,
    maxHeight: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val cap = maxHeight.coerceAtLeast(96.dp)
    val scroller = rememberScrollState()
    var pinned by remember { mutableStateOf(true) }

    LaunchedEffect(scroller) {
        snapshotFlow {
            ScrollSample(
                offset = scroller.value,
                ceiling = scroller.maxValue,
                dragging = scroller.isScrollInProgress,
            )
        }.collect { sample ->
            if (sample.dragging) {
                pinned = sample.ceiling - sample.offset <= 4
            } else if (pinned && sample.offset < sample.ceiling) {
                scroller.scrollTo(sample.ceiling)
            }
        }
    }

    val edgeFade = Modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (scroller.canScrollBackward) {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black),
                        startY = 0f,
                        endY = size.height * 0.3f,
                        tileMode = TileMode.Clamp,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

    Box(
        modifier = modifier
            .heightIn(max = cap)
            .clipToBounds()
            .then(edgeFade),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scroller),
        ) {
            content()
        }
    }
}