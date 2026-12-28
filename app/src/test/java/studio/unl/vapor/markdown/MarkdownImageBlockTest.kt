// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownImageBlockTest {

    @Test
    fun parsesStandaloneMarkdownImageBetweenParagraphs() {
        val doc = VaporMarkdownParser.parse("看这张图：\n\n![一只猫](https://example.com/cat.png)\n\n完成了")
        assertEquals(3, doc.blocks.size)
        assertTrue(doc.blocks[0] is MdBlock.Para)
        val image = doc.blocks[1] as MdBlock.Image
        assertEquals("https://example.com/cat.png", image.url)
        assertEquals("一只猫", image.alt)
        assertTrue(doc.blocks[2] is MdBlock.Para)
    }

    @Test
    fun imageLineBreaksFollowingParagraph() {
        val doc = VaporMarkdownParser.parse("![图](a.png)\n后面的文字")
        assertEquals(2, doc.blocks.size)
        assertEquals("a.png", (doc.blocks[0] as MdBlock.Image).url)
        assertTrue(doc.blocks[1] is MdBlock.Para)
    }

    @Test
    fun parsesTitleWrappedUrlAndParenthesesInUrl() {
        val withTitle = VaporMarkdownParser.parse("![alt](https://example.com/a.png \"标题\")")
        assertEquals("https://example.com/a.png", (withTitle.blocks.single() as MdBlock.Image).url)
        assertEquals("alt", (withTitle.blocks.single() as MdBlock.Image).alt)

        val angled = VaporMarkdownParser.parse("![alt](<https://example.com/a b.png>)")
        assertEquals("https://example.com/a b.png", (angled.blocks.single() as MdBlock.Image).url)

        val parens = VaporMarkdownParser.parse("![alt](https://example.com/x_(1).png)")
        assertEquals("https://example.com/x_(1).png", (parens.blocks.single() as MdBlock.Image).url)
    }

    @Test
    fun parsesHtmlImgTag() {
        val doc = VaporMarkdownParser.parse("<img src=\"https://example.com/x.jpg\" alt=\"示例\" width=\"200\">")
        val image = doc.blocks.single() as MdBlock.Image
        assertEquals("https://example.com/x.jpg", image.url)
        assertEquals("示例", image.alt)

        val single = VaporMarkdownParser.parse("<img src='local.png'>")
        assertEquals("local.png", (single.blocks.single() as MdBlock.Image).url)
        assertEquals("", (single.blocks.single() as MdBlock.Image).alt)
    }

    @Test
    fun inlineImageInsideParagraphStaysAsText() {
        val doc = VaporMarkdownParser.parse("前文 ![x](https://a.png) 后文")
        assertTrue(doc.blocks.single() is MdBlock.Para)
    }

    @Test
    fun imageInsideQuoteBecomesNestedBlock() {
        val doc = VaporMarkdownParser.parse("> ![图](a.png)")
        val quote = doc.blocks.single() as MdBlock.Quote
        assertEquals("a.png", (quote.blocks.single() as MdBlock.Image).url)
    }

    @Test
    fun invalidImageMarkdownIsNotAnImageBlock() {
        val doc = VaporMarkdownParser.parse("![没有地址]()\n下一行")
        assertTrue(doc.blocks.none { it is MdBlock.Image })
    }

    @Test
    fun consecutiveImageLinesBecomeSeparateBlocks() {
        val doc = VaporMarkdownParser.parse("![一](1.png)\n![二](2.png)")
        assertEquals(2, doc.blocks.size)
        assertEquals("1.png", (doc.blocks[0] as MdBlock.Image).url)
        assertEquals("2.png", (doc.blocks[1] as MdBlock.Image).url)
    }
}