// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.voice.TtsText

/** 一条正在朗读的消息里，某个已渲染文本块的登记信息（纯文本 + 在窗口里的位置）。 */
data class ReadingBlock(
    val text: String,
    val bounds: Rect? = null,
)

/**
 * 朗读跟随会话：ChatScreen 持有并更新当前朗读句；朗读中的那条消息把正文里每个已渲染文本块登记进来，
 * 用于「读到哪里、显示到哪里」——没读到的块隐藏，读到哪一块就浮现哪一块，并把聊天列表滚到当前块。
 */
@Stable
class ReadingFollowSession {
    private var _sentence by mutableStateOf("")

    /** 当前正在朗读的句子（已清洗成朗读文本，不含 Markdown 符号）；更新时自动重新定位到正文里的对应文本块。 */
    var sentence: String
        get() = _sentence
        set(value) {
            if (_sentence == value) return
            _sentence = value
            resolveAnchor()
        }

    /** 当前读到的文本块 id 与已显示到的字符位置（下标不含），正文渲染层据此只显示到此处。 */
    var anchorId by mutableStateOf<Any?>(null)
        private set
    var anchorEnd by mutableStateOf(0)
        private set
    /** 当前朗读块的完整文本：块被列表回收重建后按内容仍能认回当前块，避免闪现一帧再重新浮现。 */
    var anchorText by mutableStateOf("")
        private set

    private val blocks = mutableStateMapOf<Any, ReadingBlock>()
    private val orders = HashMap<Any, Int>()
    private var nextOrder = 0
    private var anchorOrder by mutableStateOf(Int.MAX_VALUE)

    /** 已经读完的文本块内容：列表回收后重新组合出来的旧块凭内容直接按已读完显示。 */
    private val revealedTexts = mutableStateMapOf<String, Boolean>()

    fun register(id: Any, text: String) {
        if (id !in orders) orders[id] = nextOrder++
        val old = blocks[id]
        if (old != null && old.text == text) return
        blocks[id] = ReadingBlock(text, old?.bounds)
        resolveAnchor()
    }

    fun updateBounds(id: Any, bounds: Rect) {
        val old = blocks[id] ?: return
        if (old.bounds == bounds) return
        blocks[id] = old.copy(bounds = bounds)
    }

    fun unregister(id: Any) {
        blocks.remove(id)
    }

    /** 这一块是否已经读完（或正在读）；读完的整块正常显示，还没读到的块不占位不显示。 */
    fun isTextRevealed(text: String): Boolean = revealedTexts.containsKey(text)

    /** 这一块是不是当前正在朗读的块。 */
    fun isAnchor(id: Any): Boolean = anchorId === id

    /** 这一块是不是当前朗读块（按块内容兜底：块重建换了 id 也还能认出来）。 */
    fun isAnchorText(text: String): Boolean = anchorText.isNotEmpty() && anchorText == text

    /** 非文字块（代码块 / 图片 / 公式等）：当前位置已经读过它（它在当前朗读块之前）才显示。 */
    fun isOrderPassed(id: Any): Boolean {
        if (anchorOrder == Int.MAX_VALUE) {
            // 还没定位到任何文字块：消息里有正文就先全部藏住（避免开读第一帧图片 / 代码块先露一下再收起）；
            // 整条消息压根没有文字块（纯图片 / 代码）时则正常显示。
            return blocks.values.none { it.text.isNotEmpty() }
        }
        val order = orders[id] ?: return true
        return order < anchorOrder
    }

    fun clear() {
        blocks.clear()
        orders.clear()
        revealedTexts.clear()
        nextOrder = 0
        anchorOrder = Int.MAX_VALUE
        anchorId = null
        anchorEnd = 0
        anchorText = ""
        _sentence = ""
    }

    /** 当前朗读句落在哪个已渲染文本块里：返回该块在窗口坐标里的矩形；还没排版出来或匹配不到时返回 null。 */
    @Suppress("UNUSED_PARAMETER")
    fun findBounds(sentence: String): Rect? {
        val id = anchorId
        if (id != null) blocks[id]?.bounds?.let { return it }
        val text = anchorText
        if (text.isEmpty()) return null
        return blocks.values.firstOrNull { it.text == text }?.bounds
    }

    /**
     * 按当前朗读句重新定位到正文中的文本块；只在块文本变化 / 句子变化 / 新块登记时调用。
     * 进度只往前走（块顺序、块内字符位置都不回退），避免直播文本更新 / 块重建时来回跳导致闪烁。
     */
    private fun resolveAnchor() {
        val text = _sentence
        if (text.isBlank()) return
        val first = anchorId == null
        var bestId: Any? = null
        var bestOrder = Int.MAX_VALUE
        var bestEnd = 0
        var bestLen = 0
        for ((id, block) in blocks) {
            if (block.text.isEmpty()) continue
            val order = orders[id] ?: continue
            if (!first && order < anchorOrder) continue
            val from = if (id === anchorId) anchorEnd else 0
            var match = ReadingHighlightText.match(block.text, text, from)
            if (match == null && id === anchorId && from > 0) match = ReadingHighlightText.match(block.text, text, 0)
            match ?: continue
            val end = match.range.last + 1
            // 同一块没有往前走（同一句重新登记 / 文本追加但还没读到后面）：保持当前锚点不动。
            if (!first && id === anchorId && order == anchorOrder && end <= anchorEnd) continue
            val len = end - match.range.first
            if (bestId == null || len > bestLen || (len == bestLen && order < bestOrder)) {
                bestId = id
                bestOrder = order
                bestEnd = end
                bestLen = len
            }
        }
        val id = bestId ?: return
        if (!first) {
            if (bestOrder < anchorOrder) return
            if (bestOrder == anchorOrder && bestEnd <= anchorEnd) return
        }
        if (first || bestOrder > anchorOrder) {
            // 走到后面的块了（或首次定位直接落在后面的块）：前面所有文字块都算读完，保留完整显示。
            for ((otherId, block) in blocks) {
                val otherOrder = orders[otherId] ?: continue
                if (otherOrder < bestOrder && block.text.isNotEmpty()) revealedTexts[block.text] = true
            }
        }
        anchorId = id
        anchorOrder = bestOrder
        anchorEnd = bestEnd
        anchorText = blocks[id]?.text.orEmpty()
    }
}

/** 只有正在跟随朗读的那条消息正文会 provide 会话；其它消息 / 未开启跟随时为 null，不产生任何额外开销。 */
val LocalReadingFollow = compositionLocalOf<ReadingFollowSession?> { null }

/**
 * 包住不经过 [InlineText] 的块（代码块 / 图片 / 公式 / HTML 卡片等）：跟随朗读时按块在文档中的顺序登记，
 * 轮到朗读进度经过它（或还没定位到任何文字块）才显示，避免后面的图 / 代码块提前露出来。
 */
@Composable
fun ReadingRevealGate(content: @Composable () -> Unit) {
    val follow = LocalReadingFollow.current
    if (follow == null) {
        content()
        return
    }
    val id = remember { Any() }
    DisposableEffect(follow, id) {
        follow.register(id, "")
        onDispose { follow.unregister(id) }
    }
    val passed = follow.isOrderPassed(id)
    val enter = remember { Animatable(if (passed) 1f else 0f) }
    LaunchedEffect(passed) {
        if (passed) {
            if (enter.value < 1f) {
                enter.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 460, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)),
                )
            }
        } else {
            enter.snapTo(0f)
        }
    }
    if (!passed) return
    Box(
        modifier = Modifier.graphicsLayer {
            val p = enter.value.coerceIn(0f, 1f)
            alpha = p
            translationY = (1f - p) * 10.dp.toPx()
        },
    ) {
        content()
    }
}

/** 文本匹配：把朗读句（清洗后的纯文本）对应回 Markdown 渲染后的正文文字范围。 */
object ReadingHighlightText {
    data class Match(val range: IntRange)

    private val openToClose = mapOf('（' to '）', '(' to ')', '【' to '】', '[' to ']')
    private val closers = openToClose.values.toSet()

    /**
     * 在渲染后的文本块 [display] 里定位当前朗读句 [sentence]，返回原文下标范围；匹配不到返回 null。
     * [fromChar] 用来从上一句读到的位置往后找（同一句 / 相同短句在正文里重复出现时继续往后走）。
     */
    fun match(display: String, sentence: String, fromChar: Int = 0): Match? {
        val target = normalize(sentence)
        if (target.isEmpty() || target.none { it.isLetterOrDigit() }) return null
        val (compact, map) = compact(display)
        if (compact.isEmpty() || map.isEmpty()) return null
        val startIdx = if (fromChar <= 0) {
            0
        } else {
            val idx = map.indexOfFirst { it >= fromChar }
            if (idx < 0) return null else idx
        }
        val exact = compact.indexOf(target, startIndex = startIdx)
        if (exact >= 0) return Match(map[exact]..map[exact + target.length - 1])

        // 朗读切句会在换行 / 分块处补逗号或停顿标点（渲染文本里没有），去掉尾部标点再精确匹配一次。
        val trimmedTarget = target.trimEnd { it in "，,、：:；;。！？!?…—~ " }
        if (trimmedTarget.length >= 2 && trimmedTarget.length < target.length) {
            val idx = compact.indexOf(trimmedTarget, startIndex = startIdx)
            if (idx >= 0) {
                var end = idx + trimmedTarget.length - 1
                // 渲染文本里本来就带着句尾标点的话，把标点一起算进当前句范围内，避免句号晚一拍才出现。
                while (end + 1 < compact.length && compact[end + 1] in "，,、：:；;。！？!?…—~ ") end += 1
                return Match(map[idx]..map[end])
            }
        }

        // 句子的最长前缀：句子从这一块开始、后面跨到下一块（列表项 / 多段落）时只显示本块里的那一截。
        val limit = minOf(target.length - 1, 96)
        var len = limit
        while (len >= 2) {
            val idx = compact.indexOf(target.substring(0, len), startIndex = startIdx)
            if (idx >= 0) return Match(map[idx]..map[idx + len - 1])
            len -= 1
        }
        // 句子的最长后缀：当前块是句子的后半截。
        len = limit
        while (len >= 2) {
            val idx = compact.indexOf(target.substring(target.length - len), startIndex = startIdx)
            if (idx >= 0) return Match(map[idx]..map[idx + len - 1])
            len -= 1
        }
        // 整个块只是这句话的一小部分（例如短列表项）：整块属于当前句，整块显示。
        val trimmed = compact.trim()
        if (startIdx == 0 && trimmed.length >= 2 && trimmed.any { it.isLetterOrDigit() } && target.contains(trimmed)) {
            val idx = compact.indexOf(trimmed)
            return Match(map[idx]..map[idx + trimmed.length - 1])
        }
        return null
    }

    /** 朗读态文本归一化：去括号内容、空白折叠成单个空格、去首尾。 */
    private fun normalize(text: String): String {
        val stripped = TtsText.stripBracketed(text)
        val out = StringBuilder(stripped.length)
        for (c in stripped) {
            if (c.isWhitespace() || c == '\u00A0') {
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
            } else {
                out.append(c)
            }
        }
        return out.toString().trim()
    }

    /** 渲染文本 → 可比对文本（跳过括号内容、折叠空白），并记录每个比对字符在原文里的下标。 */
    private fun compact(display: String): Pair<String, IntArray> {
        val out = StringBuilder(display.length)
        val map = ArrayList<Int>(display.length)
        var depth = 0
        for ((i, c) in display.withIndex()) {
            if (c in openToClose) {
                depth++
                continue
            }
            if (c in closers) {
                if (depth > 0) {
                    depth--
                    continue
                }
            } else if (depth > 0) {
                continue
            }
            val ch = if (c.isWhitespace() || c == '\u00A0') ' ' else c
            if (ch == ' ') {
                if (out.isEmpty() || out.last() == ' ') continue
            }
            out.append(ch)
            map.add(i)
        }
        while (out.isNotEmpty() && out.last() == ' ') {
            out.setLength(out.length - 1)
            map.removeAt(map.size - 1)
        }
        return out.toString() to map.toIntArray()
    }
}

/** 朗读时浮在输入区上方的「跟随朗读」开关：开启后读到哪里高亮到哪里并自动滚到那一句。 */
@Composable
fun ReadingFollowToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = modifier
            .clip(VaporCorners.Pill)
            .background(VaporColors.GlassSurfaceStrong)
            .border(1.dp, VaporColors.GlassBorder, VaporCorners.Pill)
            .vaporClickable(interaction) { onCheckedChange(!checked) }
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VaporText(
            text = "跟随朗读",
            style = VaporType.Caption,
            color = VaporColors.OnSurfaceVariant,
        )
        VaporSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = VaporI18n.localize("跟随朗读"),
        )
    }
}