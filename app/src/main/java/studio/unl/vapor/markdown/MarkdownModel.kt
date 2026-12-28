// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign

/** 一条消息解析后的轻量文档模型：纯 Kotlin 数据，后台线程解析完再交给组合层渲染。 */
@Immutable
data class MarkdownDoc(val blocks: List<MdBlock>)

sealed interface MdBlock {
    /** 普通段落。 */
    data class Para(val pieces: List<Piece>) : MdBlock

    /** `#` 标题，level 1..6。 */
    data class Heading(val level: Int, val pieces: List<Piece>) : MdBlock

    /** 围栏代码块；lang 为空表示未标注语言。 */
    data class Fence(val lang: String, val code: String) : MdBlock

    /** `>` 引用，内部可继续嵌套块。 */
    data class Quote(val blocks: List<MdBlock>) : MdBlock

    /** 有序 / 无序列表，每个条目本身是一组子块（支持嵌套列表与段落）。 */
    data class Bullets(val ordered: Boolean, val start: Int, val items: List<List<MdBlock>>) : MdBlock

    /** GFM 管道表格。 */
    data class Grid(
        val align: List<TextAlign>,
        val head: List<List<Piece>>,
        val rows: List<List<List<Piece>>>,
    ) : MdBlock

    /** 独占一块的公式：latex 为交给排版引擎的源码，raw 为带原始定界符的原文（失败回退用）。 */
    data class Formula(val latex: String, val raw: String) : MdBlock

    /** 完整 LaTeX 文档 `\maketitle` 生成的标题区：标题、作者、日期居中排列。 */
    data class Title(
        val title: List<Piece>,
        val author: List<Piece> = emptyList(),
        val date: List<Piece> = emptyList(),
    ) : MdBlock

    /** 独占一行的图片：`![alt](url)` 或 `<img src="url">`；url 可以是 http(s)、data: URI 或本地文件路径。 */
    data class Image(val url: String, val alt: String = "") : MdBlock

    /**
     * 简单 HTML `<div style="…">…</div>` 卡片块（角色扮演状态栏等模型常用写法）。
     * 只解析常见 CSS 内联样式（背景、文字色、圆角、内边距、字号、粗细、描边），未提供或认不出的字段为 null / 0，
     * 渲染时回退到正文主题；尺寸单位为 CSS px，渲染层按 1px = 1dp / 1sp 映射。[blocks] 是 div 内部按 Markdown 解析的子块。
     */
    data class HtmlBox(
        val blocks: List<MdBlock>,
        val background: Color? = null,
        val textColor: Color? = null,
        val cornerRadius: Float = 0f,
        val paddingTop: Float = 0f,
        val paddingEnd: Float = 0f,
        val paddingBottom: Float = 0f,
        val paddingStart: Float = 0f,
        val fontSize: Float? = null,
        val bold: Boolean = false,
        val borderWidth: Float = 0f,
        val borderColor: Color? = null,
    ) : MdBlock

    /** 分隔线。 */
    data object Rule : MdBlock
}

sealed interface Piece {
    /** 带内联样式的文本片段。 */
    data class Word(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val strike: Boolean = false,
        val code: Boolean = false,
        val href: String? = null,
    ) : Piece

    /** 行内公式。 */
    data class Math(val latex: String, val raw: String) : Piece
}