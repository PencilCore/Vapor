// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.markdown.MdBlock.Fence
import studio.unl.vapor.markdown.MdBlock.Formula
import studio.unl.vapor.markdown.MdBlock.Grid
import studio.unl.vapor.markdown.MdBlock.Heading
import studio.unl.vapor.markdown.MdBlock.Para
import studio.unl.vapor.markdown.MdBlock.Quote
import studio.unl.vapor.markdown.MdBlock.Rule
import studio.unl.vapor.markdown.Piece.Math
import studio.unl.vapor.markdown.Piece.Word

class VaporMarkdownParserTest {

    private fun blocks(src: String) = VaporMarkdownParser.parse(src).blocks

    private fun singleParagraph(src: String): List<Piece> {
        val list = blocks(src)
        assertEquals("expected exactly one block: $list", 1, list.size)
        return (list.single() as Para).pieces
    }

    @Test
    fun inlineDollarMathSplitsNeighbouringText() {
        val pieces = singleParagraph("质能方程 \$E = mc^2\$ 很著名")
        assertEquals(3, pieces.size)
        assertEquals("质能方程 ", (pieces[0] as Word).text)
        assertEquals("E = mc^2", (pieces[1] as Math).latex)
        assertEquals("\$E = mc^2\$", (pieces[1] as Math).raw)
        assertEquals(" 很著名", (pieces[2] as Word).text)
    }

    @Test
    fun inlineMathTouchingCjkAndBracketsIsRecognized() {
        val pieces = singleParagraph("当\$x > 0\$时成立")
        assertEquals(3, pieces.size)
        assertEquals("x > 0", (pieces[1] as Math).latex)

        val interval = singleParagraph("取值 \$[0, 1)\$ 区间")
        assertEquals("[0, 1)", (interval[1] as Math).latex)
    }

    @Test
    fun currencyDollarsStayAsPlainText() {
        val pieces = singleParagraph("价格 \$4 和 \$20 之间")
        assertEquals(1, pieces.size)
        assertEquals("价格 \$4 和 \$20 之间", (pieces.single() as Word).text)

        val range = singleParagraph("价格 \$4-\$20")
        assertTrue(range.none { it is Math })
    }

    @Test
    fun escapedDollarIsNotMath() {
        val pieces = singleParagraph("单价 \\\$5 不含税")
        assertEquals(1, pieces.size)
        assertEquals("单价 \$5 不含税", (pieces.single() as Word).text)
    }

    @Test
    fun parenAndBracketTexDelimitersAreRecognized() {
        val inline = singleParagraph("设 \\(a_i + b_j = \\frac{1}{2}\\) 则成立")
        assertEquals(3, inline.size)
        assertEquals("a_i + b_j = \\frac{1}{2}", (inline[1] as Math).latex)

        val display = blocks("\\[\n\\sum_{i=1}^{n} a_i = \\{x \\mid x > 0\\}\n\\]").single() as Formula
        assertEquals("\\sum_{i=1}^{n} a_i = \\{x \\mid x > 0\\}", display.latex)
        assertTrue(display.raw.startsWith("\\["))
        assertTrue(display.raw.endsWith("\\]"))
    }

    @Test
    fun singleLineDisplayMathBecomesOwnBlock() {
        val result = blocks("推导如下：\n\$\$ E = mc^2 \$\$")
        assertEquals(2, result.size)
        assertTrue(result[0] is Para)
        val formula = result[1] as Formula
        assertEquals("E = mc^2", formula.latex)
    }

    @Test
    fun multiLineDisplayMathPreservesMarkdownSyntaxInside() {
        val src = "\$\$\n\\begin{aligned}\n- a &= b \\\\\n+ c &= d\n\\end{aligned}\n\$\$"
        val formula = blocks(src).single() as Formula
        assertTrue(formula.latex.contains("- a &= b"))
        assertTrue(formula.latex.contains("+ c &= d"))
    }

    @Test
    fun unclosedDisplayMathStaysPlainTextUntilClosed() {
        val partial = blocks("看这里\n\$\$\nE = mc^2")
        assertTrue(partial.none { it is Formula })
        val complete = blocks("看这里\n\$\$\nE = mc^2\n\$\$")
        assertTrue(complete.last() is Formula)
        assertEquals("E = mc^2", (complete.last() as Formula).latex)
    }

    @Test
    fun fencedCodeProtectsDollarAndMathFenceIsFormula() {
        val fence = blocks("```kotlin\nval price = \"\$x\$ + \$y\$\"\n```").single() as Fence
        assertEquals("kotlin", fence.lang)
        assertEquals("val price = \"\$x\$ + \$y\$\"", fence.code)

        val mathFence = blocks("```math\n\\frac{a}{b}\n```").single() as Formula
        assertEquals("\\frac{a}{b}", mathFence.latex)
    }

    @Test
    fun inlineStylesAndCodeSpan() {
        val pieces = singleParagraph("**粗体** 与 *斜体* 与 ~~删除~~ 与 `code \$x\$` 与 [链接](https://example.com)")
        val bold = pieces.first { it is Word && it.bold } as Word
        assertEquals("粗体", bold.text)
        assertTrue(pieces.any { it is Word && it.italic && it.text == "斜体" })
        assertTrue(pieces.any { it is Word && it.strike && it.text == "删除" })
        assertTrue(pieces.any { it is Word && it.code && it.text == "code \$x\$" })
        val link = pieces.first { it is Word && it.href != null } as Word
        assertEquals("链接", link.text)
        assertEquals("https://example.com", link.href)
        assertTrue("code span must not produce math", pieces.none { it is Math })
    }

    @Test
    fun boldContainingInlineMathKeepsFormula() {
        val pieces = singleParagraph("**能量 \$E = mc^2\$ 守恒**")
        val math = pieces.filterIsInstance<Math>().single()
        assertEquals("E = mc^2", math.latex)
        val words = pieces.filterIsInstance<Word>()
        assertTrue(words.all { it.bold })
    }

    @Test
    fun headingsListsQuoteTableAndRule() {
        val src = """
            # 标题
            正文

            - 第一项
            - 第二项
              - 子项

            1. 甲
            2. 乙

            > 引用 ${'$'}a+b${'$'}

            | 名称 | 公式 |
            |:---|---:|
            | 能量 | ${'$'}E=mc^2${'$'} |

            ---
        """.trimIndent()
        val result = blocks(src)
        val heading = result.first() as Heading
        assertEquals(1, heading.level)
        assertEquals("标题", (heading.pieces.single() as Word).text)

        val bullets = result.filterIsInstance<MdBlock.Bullets>()
        assertEquals(2, bullets.size)
        assertFalse(bullets[0].ordered)
        assertEquals(2, bullets[0].items.size)
        assertEquals(1, bullets[0].items[1].count { it is MdBlock.Bullets })
        assertTrue(bullets[1].ordered)
        assertEquals(1, bullets[1].start)

        val quote = result.filterIsInstance<Quote>().single()
        val quotedMath = ((quote.blocks.single() as Para).pieces.filterIsInstance<Math>()).single()
        assertEquals("a+b", quotedMath.latex)

        val grid = result.filterIsInstance<Grid>().single()
        assertEquals(2, grid.head.size)
        assertEquals(1, grid.rows.size)
        assertNotNull(grid.rows.single()[1].filterIsInstance<Math>().singleOrNull())
        assertTrue(result.any { it is Rule })
    }

    @Test
    fun alignedEnvironmentInsideDoubleDollarBecomesFormula() {
        val src = "解得：\n\$\$\n\\begin{aligned}\nx &= \\frac{-b \\pm \\sqrt{b^2-4ac}}{2a} \\\\\ny &= 2x + 1\n\\end{aligned}\n\$\$"
        val formula = blocks(src).last() as Formula
        assertTrue(formula.latex.startsWith("\\begin{aligned}"))
        assertTrue(formula.latex.contains("\\\\"))
        assertTrue(formula.latex.endsWith("\\end{aligned}"))
    }

    @Test
    fun bareAlignEnvironmentBecomesDisplayFormula() {
        val src = "\\begin{align}\na &= b + c \\\\\nd &= e\n\\end{align}"
        val formula = blocks(src).single() as Formula
        assertEquals(src, formula.latex)
    }

    @Test
    fun singleLineBareEnvironmentWithTrailingTextIsNotSwallowed() {
        val result = blocks("\\begin{aligned} a &= b \\end{aligned} 之后")
        assertTrue(result.none { it is Formula })
    }

    @Test
    fun unclosedBareEnvironmentStaysText() {
        val result = blocks("\\begin{align}\na &= b")
        assertTrue(result.none { it is Formula })
    }

    @Test
    fun displayMathOpeningAtEndOfTextLineSplitsPrefix() {
        val src = "推导如下：\$\$\n\\begin{aligned}\na &= b\n\\end{aligned}\n\$\$"
        val result = blocks(src)
        assertEquals(2, result.size)
        assertEquals("推导如下：", (result[0] as Para).pieces.joinToString("") { (it as Word).text })
        assertTrue((result[1] as Formula).latex.startsWith("\\begin{aligned}"))
    }

    @Test
    fun singleLineDisplayMathWithTrailingTextStaysInline() {
        val result = blocks("\$\$a=1\$\$ 其中 a 是常数")
        assertEquals(1, result.size)
        val pieces = (result.single() as Para).pieces
        assertTrue(pieces.any { it is Math && it.latex == "a=1" })
        assertTrue(pieces.filterIsInstance<Word>().joinToString("") { it.text }.contains("其中"))
    }

    @Test
    fun singleDollarAlignedInlineStaysOneMathPiece() {
        val pieces = singleParagraph("即 \$\\begin{aligned} a &= b \\\\ c &= d \\end{aligned}\$ 完成")
        val math = pieces.filterIsInstance<Math>().single()
        assertTrue(math.latex.startsWith("\\begin{aligned}"))
        assertTrue(math.latex.endsWith("\\end{aligned}"))
    }

    @Test
    fun bareCasesAndAlignatStarEnvironmentsBecomeFormulas() {
        val cases = blocks("\\begin{dcases}\n x & x > 0 \\\\\n -x & x \\le 0\n\\end{dcases}").single()
        assertTrue(cases is Formula && cases.latex.startsWith("\\begin{dcases}"))
        val alignat = blocks("\\begin{alignat*}{2}\na &= 1 & b &= 2\n\\end{alignat*}").single()
        assertTrue(alignat is Formula && alignat.latex.startsWith("\\begin{alignat*}"))
        // RaTeX 不支持 eqnarray，不应被当成公式块
        assertTrue(blocks("\\begin{eqnarray}\na &=& 1\n\\end{eqnarray}").none { it is Formula })
    }

    @Test
    fun engineNormalizationDropsLabelsAndRewritesRefs() {
        val src = "\\begin{align} x &= 1 \\label{eq:a} \\\\ y &= 2 \\label {eq:b}\\end{align}"
        val cleaned = normalizeFormulaForEngine(src)
        assertFalse(cleaned.contains("\\label"))
        assertTrue(cleaned.contains("\\begin{align} x &= 1"))
        assertTrue(cleaned.contains("y &= 2"))
        assertEquals("由 (?) 与 (?) 得", normalizeFormulaForEngine("由 \\eqref{eq:1} 与 \\ref{eq:2} 得"))
        assertEquals("a \\\\ b", normalizeFormulaForEngine("a \\\\ b"))
        assertEquals("\\frac{1}{2}", normalizeFormulaForEngine("\\frac{1}{2}"))
        // 花括号不配对时保持原样，交给引擎报错回退
        assertEquals("\\label{broken", normalizeFormulaForEngine("\\label{broken"))
    }

    @Test
    fun bareUrlsBecomeClickableLinks() {
        val httpsPieces = singleParagraph("文档见 https://example.com/guide 了解详情")
        val link = httpsPieces.filterIsInstance<Word>().single { it.href != null }
        assertEquals("https://example.com/guide", link.text)
        assertEquals("https://example.com/guide", link.href)

        // 句末标点与不成对的右括号不并入链接；成对括号保留（维基式链接），www 开头的补 https 协议。
        val punctuation = singleParagraph("参考 (https://example.com/a). 与 https://example.com/wiki/Foo_(bar)，以及 www.example.org/x。")
        val links = punctuation.filterIsInstance<Word>().filter { it.href != null }
        assertEquals(
            listOf("https://example.com/a", "https://example.com/wiki/Foo_(bar)", "www.example.org/x"),
            links.map { it.text },
        )
        assertEquals(
            listOf("https://example.com/a", "https://example.com/wiki/Foo_(bar)", "https://www.example.org/x"),
            links.map { it.href },
        )

        // 汉字紧贴链接也能识别；行内代码里的不识别，Markdown 链接标签不被裸链识别覆盖。
        val touching = singleParagraph("详见https://example.com/cn")
        assertEquals("https://example.com/cn", (touching.last() as Word).href)

        val codeAndLabel = singleParagraph("`https://example.com` 与 [链接](https://example.com/label)")
        assertEquals(null, codeAndLabel.filterIsInstance<Word>().first { it.code }.href)
        assertEquals("https://example.com/label", codeAndLabel.filterIsInstance<Word>().single { it.href != null }.href)
    }

    @Test
    fun unclosedStructuresDuringStreamingDoNotCrash() {
        val partials = listOf(
            "\$\$",
            "\$\$\\frac{a}{",
            "\\[ x",
            "```kotlin\nval a = 1",
            "- 列表项\n  - 子",
            "| a | b",
            "**未闭合",
            "\$x +",
        )
        for (partial in partials) {
            val doc = VaporMarkdownParser.parse(partial)
            assertTrue(doc.blocks.isNotEmpty() || partial.isBlank())
        }
    }
}