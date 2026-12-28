// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.markdown.MdBlock.HtmlBox
import studio.unl.vapor.markdown.MdBlock.Para
import studio.unl.vapor.markdown.Piece.Word

class HtmlDivBlockTest {

    private fun blocks(src: String) = VaporMarkdownParser.parse(src).blocks

    private fun paraText(block: MdBlock): String =
        (block as Para).pieces.filterIsInstance<Word>().joinToString("") { it.text }

    @Test
    fun parsesStyledStatusBarDivAsCardBlock() {
        val src = "<div style='background:#f3f7ef;border-radius:10px;padding:8px 12px;color:#4a5a44;font-size:14px'>" +
            "📍 伞骨巷·你的杂货铺 · 上午九点，阴｜✋ 她手里的东西：一盆仙人掌，刺朝着你</div>\n\n" +
            "*开张的红纸屑还没扫干净。*"
        val result = blocks(src)
        assertEquals(2, result.size)
        val box = result[0] as HtmlBox
        assertEquals(Color(0xFFF3F7EF), box.background)
        assertEquals(Color(0xFF4A5A44), box.textColor)
        assertEquals(10f, box.cornerRadius, 0f)
        assertEquals(8f, box.paddingTop, 0f)
        assertEquals(8f, box.paddingBottom, 0f)
        assertEquals(12f, box.paddingStart, 0f)
        assertEquals(12f, box.paddingEnd, 0f)
        assertEquals(14f, box.fontSize)
        assertFalse(box.bold)
        val innerText = paraText(box.blocks.single())
        assertTrue(innerText.startsWith("📍 伞骨巷·你的杂货铺"))
        assertTrue(innerText.endsWith("刺朝着你"))
        assertFalse(innerText.contains("<div"))
        assertFalse(innerText.contains("</div>"))
        // 后续正文不受影响。
        assertTrue(result[1] is Para)
    }

    @Test
    fun unclosedDivStaysPlainTextForStreaming() {
        val partial = blocks("<div style='background:#f3f7ef'>📍 伞骨巷 · 上午九点")
        assertTrue(partial.single() is Para)
        assertTrue(paraText(partial.single()).startsWith("<div style='background:#f3f7ef'>"))

        val closed = blocks("<div style='background:#f3f7ef'>📍 伞骨巷 · 上午九点</div>")
        assertTrue(closed.single() is HtmlBox)
    }

    @Test
    fun divLineBreaksPrecedingParagraph() {
        val result = blocks("正文一段\n<div style='color:#333'>状态</div>\n后文")
        assertEquals(3, result.size)
        assertEquals("正文一段", paraText(result[0]))
        assertTrue(result[1] is HtmlBox)
        assertEquals("后文", paraText(result[2]))
    }

    @Test
    fun multiLineDivSupportsNestedDivAndLineBreaks() {
        val src = "<div style=\"background-color:#eef4ff;border-radius:12px;padding:4px 8px 6px 10px\">\n" +
            "📍 雨棚下 · 阴<br>✋ 手里：红布\n" +
            "<div style='color:gray'>**加粗**</div>\n" +
            "</div>"
        val box = blocks(src).single() as HtmlBox
        assertEquals(Color(0xFFEEF4FF), box.background)
        assertEquals(12f, box.cornerRadius, 0f)
        assertEquals(4f, box.paddingTop, 0f)
        assertEquals(8f, box.paddingEnd, 0f)
        assertEquals(6f, box.paddingBottom, 0f)
        assertEquals(10f, box.paddingStart, 0f)
        assertNull(box.textColor)
        // 第一块是 <br> 拆出的两行文字，第二块是嵌套的灰字 div。
        assertEquals(2, box.blocks.size)
        val head = (box.blocks[0] as Para).pieces.filterIsInstance<Word>().joinToString("") { it.text }
        assertEquals("📍 雨棚下 · 阴\n✋ 手里：红布", head)
        val nested = box.blocks[1] as HtmlBox
        assertEquals(Color(0xFF808080), nested.textColor)
        // 没写 padding / 背景的嵌套 div 不补内边距。
        assertEquals(0f, nested.paddingTop, 0f)
        val nestedWord = (nested.blocks.single() as Para).pieces.filterIsInstance<Word>().first { it.bold }
        assertEquals("加粗", nestedWord.text)
    }

    @Test
    fun divWithoutStyleKeepsContentAndInheritsTheme() {
        val box = blocks("<div>**重点** 与普通文字</div>").single() as HtmlBox
        assertNull(box.background)
        assertNull(box.textColor)
        assertNull(box.fontSize)
        assertEquals(0f, box.cornerRadius, 0f)
        assertEquals(0f, box.paddingTop, 0f)
        assertEquals(0f, box.paddingStart, 0f)
        val pieces = (box.blocks.single() as Para).pieces.filterIsInstance<Word>()
        assertTrue(pieces.any { it.bold && it.text == "重点" })
    }

    @Test
    fun styledDivWithoutPaddingGetsReadableDefaultPadding() {
        val box = blocks("<div style='background:#fff3cd'>提醒</div>").single() as HtmlBox
        assertEquals(8f, box.paddingTop, 0f)
        assertEquals(8f, box.paddingBottom, 0f)
        assertEquals(12f, box.paddingStart, 0f)
        assertEquals(12f, box.paddingEnd, 0f)
        // 写了任一边长写内边距时以声明为准，不再补默认值。
        val custom = blocks("<div style='background:#fff3cd;padding-left:20px'>提醒</div>").single() as HtmlBox
        assertEquals(20f, custom.paddingStart, 0f)
        assertEquals(0f, custom.paddingTop, 0f)
    }

    @Test
    fun parsesBorderAndFontWeight() {
        val box = blocks("<div style='border:1px solid #d0d8c8;font-weight:600;color:rgb(20, 30, 40)'>卡片</div>")
            .single() as HtmlBox
        assertEquals(1f, box.borderWidth, 0f)
        assertEquals(Color(0xFFD0D8C8), box.borderColor)
        assertTrue(box.bold)
        assertEquals(Color(0xFF141E28), box.textColor)
        assertEquals(8f, box.paddingTop, 0f)
    }

    @Test
    fun parsesCssColorFormats() {
        assertEquals(Color(0xFFAABBCC), parseCssColor("#abc"))
        assertEquals(Color(0xFFAABBCC), parseCssColor("#AABBCC"))
        assertEquals(Color(0x80AABBCC), parseCssColor("#aabbcc80"))
        assertEquals(Color(0xDDAABBCC), parseCssColor("#abcd"))
        assertEquals(Color(0xFF102030), parseCssColor("rgb(16, 32, 48)"))
        assertEquals(Color(128, 16, 32, 48), parseCssColor("rgba(16,32,48,0.5)"))
        assertEquals(Color(0x00000000), parseCssColor("transparent"))
        assertEquals(Color(0xFFFFFFFF), parseCssColor("white"))
        assertNull(parseCssColor("not-a-color"))
        assertNull(parseCssColor("linear-gradient(#fff,#000)"))
    }

    @Test
    fun unsupportedDeclarationsAreIgnored() {
        val box = blocks("<div style='background:linear-gradient(#fff,#000);box-shadow:0 2px 4px #000;float:left'>字</div>")
            .single() as HtmlBox
        assertNull(box.background)
        assertEquals(0f, box.cornerRadius, 0f)
        assertEquals(0f, box.paddingTop, 0f)
        assertEquals("字", paraText(box.blocks.single()))
    }

    @Test
    fun divInsideQuoteBecomesNestedCard() {
        val quote = blocks("> <div style='background:#eee'>引用里的状态</div>").single() as MdBlock.Quote
        val box = quote.blocks.single() as HtmlBox
        assertEquals(Color(0xFFEEEEEE), box.background)
        assertEquals("引用里的状态", paraText(box.blocks.single()))
    }

    @Test
    fun charCountIncludesDivContent() {
        val box = blocks("<div style='background:#eee'>一二三四五</div>").single() as HtmlBox
        assertEquals(5 + 4, markdownBlockCharCount(box))
    }
}