// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import kotlin.math.roundToInt

/**
 * 视觉模型输入策略（给模型的读屏图与屏幕同分辨率、绝不缩放，和界面树共用「读屏图坐标系」）：
 * - **给模型的读屏图 = 屏幕原分辨率 1:1 截图**（[VISION_IMAGE_MAX_SIDE] = 0 = 不缩放；1080×2376 的屏幕就是 1080×2376，
 *   文字清晰、所见即坐标）；落盘给用户看的截图始终也是原分辨率；
 * - **读屏图坐标系（模型空间）= 屏幕像素**：给模型的坐标就是屏幕的像素坐标（原点左上角，x 向右、y 向下，
 *   范围 0..屏宽-1 / 0..屏高-1），附图本身就是同尺寸的原始截图，所见即坐标。同一块屏的界面树文本（中心坐标、bounds、
 *   窗口范围、主屏几何行）与输入框摘要都按源屏尺寸换算到读屏图像素空间再下发（[treeToModelSpace]，1:1 时原样返回）；
 *   模型照抄树里的坐标，或直接给目标在截图里的像素位置，工具入口再按同一比例换算回源屏像素
 *   （AgentDisplay.modelToSourceX/Y、ForegroundModelSpace）。没有附图的文本模型坐标空间同样是源屏像素（1:1）；
 * - **识图（视觉）模型永远「界面树 + 截图」一起下发**：每次把屏幕观察交给视觉模型（ui / screenshot /
 *   open_app 首屏 / restart / rotate / 每次动作后检查或 sequence 结果），都同时附带当前界面树与一张读屏画面
 *   （见 VirtualDisplayManager.autoVisionShot / afterAction），不看界面树是否充足、不去重限频；
 *   文本模型看不到图，只给界面树，行为不变；
 * - 附带截图时同样带界面树：ui / 动作后给完整或增量界面树，screenshot 给精简界面树（[compactTreeForVision]，
 *   丢掉装饰文字、id 与超长文字，限制行数与字数）。
 *
 * 纯内存字符串处理，方便单测（辅助 helper 侧也复用 DisplayTreeCompaction 做第一层去重）。
 */
object DisplayVisionPolicy {
    /**
     * 给模型看的读屏图长边上限（px）：0 = 不缩放（原图，与屏幕分辨率 1:1 一致）——屏幕缩放必须和屏幕一致，
     * 读屏图不再按 1280 降采样。保留该常量与 [visionImageSize] 只是给纯函数换算/单测用。
     */
    const val VISION_IMAGE_MAX_SIDE = 0

    /** 读屏图 JPEG 质量：95（全分辨率下文字边缘清晰）。 */
    const val VISION_IMAGE_QUALITY = 95

    /**
     * 模型坐标空间 = 最近一次给模型看的读屏图的像素尺寸（宽 [modelWidth] × 高 [modelHeight]）。
     * 界面树与输入框摘要按 [sourceToModelX]/[sourceToModelY] 换算到这张图里再给模型；
     * 模型传回的坐标按 [modelToSourceX]/[modelToSourceY] 换算回源屏像素。
     * 文本模型没有附图：调用方把模型尺寸当成源屏尺寸，1:1 原样使用。
     */
    fun modelScaleX(modelWidth: Int, srcWidth: Int): Float =
        if (srcWidth > 0 && modelWidth > 0) modelWidth.toFloat() / srcWidth else 1f

    fun modelScaleY(modelHeight: Int, srcHeight: Int): Float =
        if (srcHeight > 0 && modelHeight > 0) modelHeight.toFloat() / srcHeight else 1f

    /** 单个源屏 X 坐标 → 读屏图坐标（四舍五入并夹在 [0, 图宽-1]）。 */
    fun sourceToModelX(v: Int, srcWidth: Int, modelWidth: Int): Int {
        if (srcWidth <= 0 || modelWidth <= 0) return v.coerceAtLeast(0)
        return modelX(v, modelScaleX(modelWidth, srcWidth), modelWidth)
    }

    /** 单个源屏 Y 坐标 → 读屏图坐标（四舍五入并夹在 [0, 图高-1]）。 */
    fun sourceToModelY(v: Int, srcHeight: Int, modelHeight: Int): Int {
        if (srcHeight <= 0 || modelHeight <= 0) return v.coerceAtLeast(0)
        return modelY(v, modelScaleY(modelHeight, srcHeight), modelHeight)
    }

    /** 模型传入的读屏图像素 X → 源屏像素（夹在读屏图与源屏范围内）。 */
    fun modelToSourceX(x: Float, modelWidth: Int, srcWidth: Int): Float {
        if (srcWidth <= 0) return 0f
        val maxSrc = (srcWidth - 1).coerceAtLeast(0).toFloat()
        if (modelWidth <= 0) return x.coerceIn(0f, maxSrc)
        val cx = x.coerceIn(0f, (modelWidth - 1).coerceAtLeast(0).toFloat())
        return (cx / modelWidth * srcWidth).coerceIn(0f, maxSrc)
    }

    /** 模型传入的读屏图像素 Y → 源屏像素（夹在读屏图与源屏范围内）。 */
    fun modelToSourceY(y: Float, modelHeight: Int, srcHeight: Int): Float {
        if (srcHeight <= 0) return 0f
        val maxSrc = (srcHeight - 1).coerceAtLeast(0).toFloat()
        if (modelHeight <= 0) return y.coerceIn(0f, maxSrc)
        val cy = y.coerceIn(0f, (modelHeight - 1).coerceAtLeast(0).toFloat())
        return (cy / modelHeight * srcHeight).coerceIn(0f, maxSrc)
    }

    /** 把源屏坐标的界面树整棵换算到读屏图坐标（模型空间）；模型尺寸缺省或与源屏 1:1 时原样返回。 */
    fun treeToModelSpace(treeText: String, srcWidth: Int, srcHeight: Int, modelWidth: Int, modelHeight: Int): String {
        if (treeText.isEmpty() || srcWidth <= 0 || srcHeight <= 0) return treeText
        val mw = if (modelWidth > 0) modelWidth else srcWidth
        val mh = if (modelHeight > 0) modelHeight else srcHeight
        if (mw == srcWidth && mh == srcHeight) return treeText
        return scaleTreeToModelSpace(
            treeText,
            modelScaleX(mw, srcWidth),
            modelScaleY(mh, srcHeight),
            mw,
            mh,
        )
    }

    /** 主屏树首行的几何信息行（ScreenGeometry.toHeaderLine）。 */
    private val SCREEN_HEADER = Regex("""screen=(\d+)x(\d+) status_bar=(\d+) nav_bar=(\d+) cutout=(\d+)""")

    /** 窗口头行的范围：bounds=(l,t,r,b)。 */
    private val BOUNDS_INLINE = Regex("""bounds=\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)""")

    /**
     * 读屏图尺寸：把 [srcWidth]x[srcHeight] 按长边不超过 [maxSide] 等比缩小（maxSide<=0 或本来就不超过 → 原尺寸）。
     * helper 编码截图（HostDisplay）与界面树坐标空间共用同一套取整规则，保证「图上的像素」与「树里的坐标」逐一对应。
     */
    fun visionImageSize(srcWidth: Int, srcHeight: Int, maxSide: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0) return srcWidth.coerceAtLeast(0) to srcHeight.coerceAtLeast(0)
        val longSide = maxOf(srcWidth, srcHeight)
        if (maxSide <= 0 || longSide <= maxSide) return srcWidth to srcHeight
        val scale = maxSide.toFloat() / longSide
        val w = (srcWidth * scale).roundToInt().coerceIn(1, srcWidth)
        val h = (srcHeight * scale).roundToInt().coerceIn(1, srcHeight)
        return w to h
    }

    /** 单个源屏 X 坐标 → 读屏图坐标（四舍五入并夹在 [0, 图宽-1]）。 */
    fun modelX(v: Int, scaleX: Float, modelWidth: Int): Int = (v * scaleX).roundToInt().coerceIn(0, (modelWidth - 1).coerceAtLeast(0))

    /** 单个源屏 Y 坐标 → 读屏图坐标（四舍五入并夹在 [0, 图高-1]）。 */
    fun modelY(v: Int, scaleY: Float, modelHeight: Int): Int = (v * scaleY).roundToInt().coerceIn(0, (modelHeight - 1).coerceAtLeast(0))

    /**
     * 把一行界面树里的源屏像素坐标换算到读屏图坐标系（模型空间）：
     * - 行尾 `(cx,cy)`：节点中心坐标；
     * - 行尾 `[l,t,r,b]`：可交互节点的范围；
     * - 行内 `bounds=(l,t,r,b)`：窗口头行的范围；
     * - 主屏树首行几何：`screen=WxH status_bar=S nav_bar=N cutout=C`。
     * 只动行尾 / bounds / 几何头行里的数字，标签与提示文字（「…」内）保持原样；结果四舍五入并夹在图尺寸范围内。
     */
    fun scaleTreeLineToModelSpace(line: String, scaleX: Float, scaleY: Float, modelWidth: Int, modelHeight: Int): String {
        if (line.isEmpty() || modelWidth <= 0 || modelHeight <= 0) return line
        if (scaleX == 1f && scaleY == 1f) return line
        val maxX = (modelWidth - 1).coerceAtLeast(0)
        val maxY = (modelHeight - 1).coerceAtLeast(0)
        fun sx(v: Int): Int = (v * scaleX).roundToInt().coerceIn(0, maxX)
        fun sy(v: Int): Int = (v * scaleY).roundToInt().coerceIn(0, maxY)
        var out = line
        // 1) 行尾 [l,t,r,b]：先摘下来，换完中心坐标再拼回
        var boundsTail = ""
        if (out.endsWith("]")) {
            val open = out.lastIndexOf('[')
            if (open >= 0) {
                val parts = out.substring(open + 1, out.length - 1).split(',')
                if (parts.size == 4) {
                    val v = parts.map { it.trim().toIntOrNull() }
                    if (v.all { it != null }) {
                        boundsTail = "[${sx(v[0]!!)},${sy(v[1]!!)},${sx(v[2]!!)},${sy(v[3]!!)}]"
                        out = out.substring(0, open)
                    }
                }
            }
        }
        // 2) 行尾 (cx,cy)
        if (out.endsWith(")")) {
            val open = out.lastIndexOf('(')
            if (open >= 0) {
                val parts = out.substring(open + 1, out.length - 1).split(',')
                if (parts.size == 2) {
                    val v = parts.map { it.trim().toIntOrNull() }
                    if (v.all { it != null }) {
                        out = out.substring(0, open) + "(${sx(v[0]!!)},${sy(v[1]!!)})"
                    }
                }
            }
        }
        out += boundsTail
        // 3) 行内 bounds=(l,t,r,b)
        if (out.contains("bounds=(")) {
            out = BOUNDS_INLINE.replace(out) { m ->
                val g = m.groupValues
                "bounds=(${sx(g[1].toInt())},${sy(g[2].toInt())},${sx(g[3].toInt())},${sy(g[4].toInt())})"
            }
        }
        // 4) 主屏树首行几何信息
        if (out.contains("screen=")) {
            out = SCREEN_HEADER.replace(out) { m ->
                val g = m.groupValues
                val x = { v: Int -> (v * scaleX).roundToInt().coerceIn(0, modelWidth) }
                val y = { v: Int -> (v * scaleY).roundToInt().coerceIn(0, modelHeight) }
                "screen=${x(g[1].toInt())}x${y(g[2].toInt())} status_bar=${y(g[3].toInt())} nav_bar=${y(g[4].toInt())} cutout=${y(g[5].toInt())}"
            }
        }
        return out
    }

    /** 把整棵界面树文本的坐标换算到读屏图坐标系（模型空间）；比例为 1:1 时原样返回。 */
    fun scaleTreeToModelSpace(treeText: String, scaleX: Float, scaleY: Float, modelWidth: Int, modelHeight: Int): String {
        if (treeText.isEmpty() || modelWidth <= 0 || modelHeight <= 0) return treeText
        if (scaleX == 1f && scaleY == 1f) return treeText
        return treeText.lineSequence().joinToString("\n") { scaleTreeLineToModelSpace(it, scaleX, scaleY, modelWidth, modelHeight) }
    }

    /** 随截图附带的精简界面树：最多行数、最大字符数。 */
    const val VISION_TREE_MAX_LINES = 70
    const val VISION_TREE_MAX_CHARS = 2600

    /** 精简界面树里单行文字标签 / 输入框提示的最大字数（超出截断加 …）。 */
    const val VISION_TREE_LABEL_CHARS = 36
    const val VISION_TREE_HINT_CHARS = 16

    /** 节点行标记块，例如 [可点击]、[可点击|可输入]、[未勾选|已聚焦]；兼容旧的单字写法 [点]、[点输]。 */
    private val FLAG_BLOCK = Regex("\\[([^\\[\\]()]+)\\]")
    private val FLAG_WORDS = setOf(
        "可点击", "可长按", "可输入", "可滚动", "已勾选", "未勾选", "已选中", "已聚焦", "禁用",
    )
    private const val LEGACY_FLAG_CHARS = "点长输滚勾未选焦禁"

    /** 纯标点/符号的装饰文字（与 DisplayTreeCompaction 同一判定）。 */
    private val DECORATIVE_ONLY = Regex("^[\\p{P}\\p{S}\\s]+$")

    /** viewId 片段（#btn_send 这类）；精简树里省掉，模型用文字 + 坐标即可操作。 */
    private val ID_TOKEN = Regex("#[^\\s\\[\\]<()（）]+")

    private fun labelOf(line: String): String {
        if (!line.startsWith("「")) return ""
        val end = line.indexOf('」', 1)
        if (end <= 1) return ""
        return line.substring(1, end).trim()
    }

    private fun hasInteractiveFlag(line: String): Boolean = FLAG_BLOCK.findAll(line).any { match ->
        val block = match.groupValues[1].trim()
        when {
            block.isEmpty() -> false
            block.all { it in LEGACY_FLAG_CHARS } -> true // 旧格式：[点]、[点输]
            else -> block.split('|', '/', '、', ' ').any { it in FLAG_WORDS }
        }
    }

    /**
     * 界面树是否「信息不足 / 自绘无节点界面」判据（现在只用于判自绘界面：卡住时不自动重启等；
     * 视觉模型无论树是否充足都永远界面树 + 截图一起下发，不再用它来决定是否附图）：
     * - 没有窗口 / 树为空（游戏、自绘界面、WebView 外壳等没有把内容暴露给无障碍节点）；
     * - 整屏没有任何可读文字标签；
     * - 有文字的节点 ≤ 2 且可交互节点 ≤ 1（启动页、引导页等几乎只有图形）；
     * - 有可交互但完全没文字的图标节点，且整屏有文字节点 ≤ 1。
     * 普通列表 / 设置页 / 聊天页等文字充足的页面返回 false。
     */
    fun treeNeedsVision(windowCount: Int, treeText: String): Boolean {
        if (windowCount <= 0) return true
        val lines = treeText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return true
        var labeled = 0
        var interactive = 0
        var bareInteractive = 0
        for (line in lines) {
            if (line.startsWith("窗口 ") || line.startsWith("（")) continue
            val label = labelOf(line)
            val hasLabel = label.isNotEmpty() && !DECORATIVE_ONLY.matches(label)
            val interactiveLine = hasInteractiveFlag(line)
            if (hasLabel) labeled++
            if (interactiveLine) {
                interactive++
                if (!hasLabel) bareInteractive++
            }
        }
        if (labeled == 0) return true
        if (labeled <= 2 && interactive <= 1) return true
        if (labeled <= 1 && bareInteractive >= 1) return true
        return false
    }

    /**
     * 把完整界面树裁成随截图附带的精简版：
     * - 跳过窗口行与占位说明行；只保留「有文字标签」或「有操作标记」的节点；
     * - 丢弃纯符号装饰文字；
     * - 去掉 #id；文字标签超过 [maxLabelChars]、输入框提示超过 [maxHintChars] 截断；
     * - 缩进压到最多 4 级；超出 [maxLines] 行或 [maxChars] 字符时截断并注明。
     * 返回空串表示这棵树没有可用节点。
     */
    fun compactTreeForVision(
        treeText: String,
        maxLines: Int = VISION_TREE_MAX_LINES,
        maxChars: Int = VISION_TREE_MAX_CHARS,
        maxLabelChars: Int = VISION_TREE_LABEL_CHARS,
        maxHintChars: Int = VISION_TREE_HINT_CHARS,
    ): String {
        val rawLines = treeText.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.toList()
        if (rawLines.isEmpty()) return ""
        val out = ArrayList<String>()
        var used = 0
        var truncated = false
        for (raw in rawLines) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("窗口 ") || trimmed.startsWith("（")) continue
            val label = labelOf(trimmed)
            val interactive = hasInteractiveFlag(trimmed)
            if (label.isEmpty() && !interactive) continue
            if (label.isNotEmpty() && DECORATIVE_ONLY.matches(label) && !interactive) continue
            var content = shortenLine(trimmed, maxLabelChars, maxHintChars)
            // 去掉 #id（只处理标签之后的那个 token，避免误伤文字里的 #）
            val bodyStart = if (content.startsWith("「")) {
                val end = content.indexOf('」', 1)
                if (end > 0) end + 1 else 0
            } else {
                0
            }
            val rest = content.substring(bodyStart)
            if (rest.startsWith("#")) content = content.substring(0, bodyStart) + rest.replaceFirst(ID_TOKEN, "")
            val indent = (raw.length - raw.trimStart().length).coerceAtMost(4)
            val line = " ".repeat(indent) + content
            if (out.size >= maxLines || used + line.length + 1 > maxChars) {
                truncated = true
                break
            }
            out.add(line)
            used += line.length + 1
        }
        if (out.isEmpty()) return ""
        val sb = StringBuilder(out.joinToString("\n"))
        if (truncated) sb.append("\n…（已精简，原界面树共 ").append(rawLines.size).append(" 行）")
        return sb.toString()
    }

    private fun shortenLine(content: String, maxLabelChars: Int, maxHintChars: Int): String {
        var out = content
        if (out.startsWith("「")) {
            val end = out.indexOf('」', 1)
            if (end > 1) {
                val label = out.substring(1, end)
                if (label.length > maxLabelChars) {
                    out = "「" + label.take(maxLabelChars) + "…」" + out.substring(end + 1)
                }
            }
        }
        val hintAt = out.indexOf("提示「")
        if (hintAt >= 0) {
            val hs = hintAt + 3
            val he = out.indexOf('」', hs)
            if (he > hs) {
                val hint = out.substring(hs, he)
                if (hint.length > maxHintChars) {
                    out = out.substring(0, hs) + hint.take(maxHintChars) + "…" + out.substring(he)
                }
            }
        }
        return out
    }
}