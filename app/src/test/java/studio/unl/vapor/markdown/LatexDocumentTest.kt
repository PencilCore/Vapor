// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.ui.text.style.TextAlign
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.markdown.MdBlock.Bullets
import studio.unl.vapor.markdown.MdBlock.Fence
import studio.unl.vapor.markdown.MdBlock.Formula
import studio.unl.vapor.markdown.MdBlock.Grid
import studio.unl.vapor.markdown.MdBlock.Heading
import studio.unl.vapor.markdown.MdBlock.Para
import studio.unl.vapor.markdown.MdBlock.Quote
import studio.unl.vapor.markdown.MdBlock.Title
import studio.unl.vapor.markdown.Piece.Math
import studio.unl.vapor.markdown.Piece.Word

class LatexDocumentTest {

    private fun textOf(pieces: List<Piece>): String = pieces.joinToString("") { piece ->
        when (piece) {
            is Word -> piece.text
            is Math -> piece.raw
        }
    }

    private fun parseDocument(body: String, preamble: String = ""): List<MdBlock> {
        val source = "$preamble\n\\begin{document}\n$body\n\\end{document}"
        return VaporMarkdownParser.parse("```latex\n$source\n```").blocks
    }

    @Test
    fun completeSkeletonBecomesTypesetBlocks() {
        val source = """
            \documentclass{article}
            \usepackage{amsmath}
            \usepackage{booktabs}

            \title{我的论文}
            \author{某人}
            \date{\today}

            \begin{document}
            \maketitle
            \section{引言}
            这是一段引言文字。
            \begin{equation}
              \nabla \cdot \mathbf{E} = \frac{\rho}{\varepsilon_0}
            \end{equation}
            \end{document}
        """.trimIndent()

        val blocks = VaporMarkdownParser.parse("```latex\n$source\n```").blocks
        assertEquals(4, blocks.size)

        val title = blocks[0] as Title
        assertEquals("我的论文", textOf(title.title))
        assertEquals("某人", textOf(title.author))
        assertTrue(textOf(title.date).contains("年"))

        val heading = blocks[1] as Heading
        assertEquals(1, heading.level)
        assertEquals("1  引言", textOf(heading.pieces))

        assertEquals("这是一段引言文字。", textOf((blocks[2] as Para).pieces))

        val formula = blocks[3] as Formula
        assertEquals(
            "\\begin{equation}\n\\nabla \\cdot \\mathbf{E} = \\frac{\\rho}{\\varepsilon_0}\n\\end{equation}",
            formula.latex,
        )
        assertTrue(formula.raw.startsWith("\\begin{equation}"))
    }

    @Test
    fun dateCommandResolvesTodayWithInjectedDate() {
        val source = """
            \title{题名}
            \author{作者}
            \date{\today}
            \begin{document}
            \maketitle
            \end{document}
        """.trimIndent()
        val blocks = LatexDocumentParser.parse(source, LocalDate.of(2026, 12, 22))
        val title = blocks!!.single() as Title
        assertEquals("题名", textOf(title.title))
        assertEquals("作者", textOf(title.author))
        assertEquals("2026年12月22日", textOf(title.date))
    }

    @Test
    fun missingDateDefaultsToTodayAndEmptyDateIsOmitted() {
        val noDate = listOf(
            "\\title{题名}",
            "\\begin{document}",
            "\\maketitle",
            "\\end{document}",
        ).joinToString("\n")
        val defaulted = LatexDocumentParser.parse(noDate, LocalDate.of(2026, 1, 2))!!.single() as Title
        assertEquals("2026年1月2日", textOf(defaulted.date))

        val blankDate = """
            \title{题名}
            \date{}
            \begin{document}
            \maketitle
            \end{document}
        """.trimIndent()
        val blank = LatexDocumentParser.parse(blankDate, LocalDate.of(2026, 1, 2))!!.single() as Title
        assertTrue(blank.date.isEmpty())
    }

    @Test
    fun sectionNumberingFollowsLatexCounters() {
        val blocks = parseDocument(
            """
            \section{引言}
            \subsection{背景}
            \subsubsection{细节}
            \section*{致谢}
            \section{方法}
            \subsection{数据}
            """.trimIndent(),
        )
        val headings = blocks.filterIsInstance<Heading>()
        assertEquals(listOf(1, 2, 3, 1, 1, 2), headings.map { it.level })
        assertEquals(
            listOf("1  引言", "1.1  背景", "1.1.1  细节", "致谢", "2  方法", "2.1  数据"),
            headings.map { textOf(it.pieces) },
        )
    }

    @Test
    fun itemizeEnumerateAndInlineFormatting() {
        val blocks = parseDocument(
            """
            \begin{itemize}
              \item 第一项含 \textbf{粗体} 与 ${'$'}x^2$
              \item 第二项
              \begin{enumerate}
                \item 子项甲
                \item 子项乙
              \end{enumerate}
            \end{itemize}
            """.trimIndent(),
        )
        val list = blocks.single() as Bullets
        assertFalse(list.ordered)
        assertEquals(2, list.items.size)

        val firstPara = list.items[0].single() as Para
        assertEquals("第一项含 粗体 与 \$x^2\$", textOf(firstPara.pieces))
        val bold = firstPara.pieces.filterIsInstance<Word>().single { it.bold }
        assertEquals("粗体", bold.text)
        assertEquals("x^2", firstPara.pieces.filterIsInstance<Math>().single().latex)

        val nested = list.items[1].filterIsInstance<Bullets>().single()
        assertTrue(nested.ordered)
        assertEquals(2, nested.items.size)
        assertEquals("子项甲", textOf((nested.items[0].single() as Para).pieces))
    }

    @Test
    fun abstractQuoteCaptionAndTabular() {
        val blocks = parseDocument(
            """
            \begin{abstract}
            本文研究……
            \end{abstract}
            \begin{table}[htbp]
            \centering
            \caption{结果汇总}
            \begin{tabular}{lcr}
            \toprule
            名称 & 数量 & 说明 \\
            \midrule
            甲 & 1 & 第一 \\
            乙 & 20 & 第二 \\
            \bottomrule
            \end{tabular}
            \end{table}
            """.trimIndent(),
        )
        val quote = blocks[0] as Quote
        assertEquals("本文研究……", textOf((quote.blocks.single() as Para).pieces))

        val caption = blocks[1] as Para
        assertTrue(caption.pieces.all { it is Word && it.italic })
        assertEquals("结果汇总", textOf(caption.pieces))

        val grid = blocks[2] as Grid
        assertEquals(listOf(TextAlign.Start, TextAlign.Center, TextAlign.End), grid.align)
        assertEquals(listOf("名称", "数量", "说明"), grid.head.map { textOf(it) })
        assertEquals(2, grid.rows.size)
        assertEquals(listOf("乙", "20", "第二"), grid.rows[1].map { textOf(it) })
    }

    @Test
    fun tabularHandlesCmidruleMulticolumnEscapesAndMakecell() {
        val blocks = parseDocument(
            """
            \begin{tabular}{lcc}
            \toprule
            名称 & \multicolumn{2}{c}{结果} \\
            \cmidrule(lr){2-3}
             & 数值 & 说明 \\
            \midrule
            R\&D & 1 & \makecell{甲 \\ 乙} \\
            \bottomrule
            \end{tabular}
            """.trimIndent(),
        )
        val grid = blocks.single() as Grid
        assertEquals(listOf("名称", "结果", ""), grid.head.map { textOf(it) })
        assertEquals(2, grid.rows.size)
        assertEquals(listOf("", "数值", "说明"), grid.rows[0].map { textOf(it) })
        assertEquals("R&D", textOf(grid.rows[1][0]))
        assertEquals("1", textOf(grid.rows[1][1]))
        assertEquals("甲\n乙", textOf(grid.rows[1][2]))
    }

    @Test
    fun multirowKeepsFollowingColumnsAligned() {
        val blocks = parseDocument(
            """
            \begin{tabular}{ll}
            \toprule
            组别 & 项目 \\
            \midrule
            \multirow{2}{*}{甲组} & 子项一 \\
             & 子项二 \\
            \bottomrule
            \end{tabular}
            """.trimIndent(),
        )
        val grid = blocks.single() as Grid
        assertEquals(listOf("组别", "项目"), grid.head.map { textOf(it) })
        assertEquals(listOf("甲组", "子项一"), grid.rows[0].map { textOf(it) })
        assertEquals(listOf("", "子项二"), grid.rows[1].map { textOf(it) })
    }

    @Test
    fun longtableWithCaptionAndEndheadBecomesGrid() {
        val blocks = parseDocument(
            """
            \begin{longtable}{lr}
            \caption{长表标题} \\
            \hline
            名称 & 数量 \\
            \hline
            \endhead
            甲 & 1 \\
            乙 & 2 \\
            \hline
            \end{longtable}
            """.trimIndent(),
        )
        val caption = blocks[0] as Para
        assertTrue(caption.pieces.all { it is Word && it.italic })
        assertEquals("长表标题", textOf(caption.pieces))
        val grid = blocks[1] as Grid
        assertEquals(listOf("名称", "数量"), grid.head.map { textOf(it) })
        assertEquals(2, grid.rows.size)
        assertEquals(listOf("乙", "2"), grid.rows[1].map { textOf(it) })
    }

    @Test
    fun resizeboxWrappedTabularRendersAsTable() {
        val blocks = parseDocument(
            """
            \begin{table}
            \centering
            \caption{缩放表}
            \resizebox{\linewidth}{!}{
            \begin{tabular}{lc}
            甲 & 1 \\
            乙 & 2 \\
            \end{tabular}
            }
            \end{table}
            """.trimIndent(),
        )
        assertEquals("缩放表", textOf((blocks[0] as Para).pieces))
        val grid = blocks[1] as Grid
        assertEquals(listOf("甲", "1"), grid.head.map { textOf(it) })
        assertEquals(listOf("乙", "2"), grid.rows.single().map { textOf(it) })
    }

    @Test
    fun multlineAndEqnarrayAreRewrittenForRatex() {
        val blocks = parseDocument(
            """
            \begin{multline}
            a + b \\
              + c
            \end{multline}
            \begin{eqnarray}
            x &=& y + 1 \\
            z &=& w
            \end{eqnarray}
            """.trimIndent(),
        )
        val multline = blocks[0] as Formula
        assertTrue(multline.latex.startsWith("\\begin{aligned}"))
        assertTrue(multline.latex.contains("a + b"))

        val eqnarray = blocks[1] as Formula
        assertTrue(eqnarray.latex.startsWith("\\begin{aligned}"))
        assertTrue(eqnarray.latex.contains("x &= y + 1"))
        assertFalse(eqnarray.latex.contains("&=&"))
    }

    @Test
    fun verbatimEnvironmentBecomesCodeFenceWithoutStrippingComments() {
        val blocks = parseDocument(
            """
            \begin{verbatim}
            int a = 1; % 100% 注释
            \textbf{原样}
            \end{verbatim}
            """.trimIndent(),
        )
        val fence = blocks.single() as Fence
        assertEquals("", fence.lang)
        assertTrue(fence.code.contains("% 100% 注释"))
        assertTrue(fence.code.contains("\\textbf{原样}"))
    }

    @Test
    fun bibliographyBecomesOrderedList() {
        val blocks = parseDocument(
            """
            \begin{thebibliography}{9}
            \bibitem{knuth} Donald Knuth. \textit{The TeXbook}.
            \bibitem{lamport} Leslie Lamport. LaTeX.
            \end{thebibliography}
            """.trimIndent(),
        )
        val list = blocks.single() as Bullets
        assertTrue(list.ordered)
        assertEquals(2, list.items.size)
        val first = list.items[0].single() as Para
        assertTrue(textOf(first.pieces).contains("Donald Knuth."))
        assertEquals("The TeXbook.", first.pieces.filterIsInstance<Word>().single { it.italic }.text)
        assertEquals(
            "Leslie Lamport. LaTeX.",
            textOf((list.items[1].single() as Para).pieces),
        )
    }

    @Test
    fun commentsEscapesAndFootnoteInline() {
        val blocks = parseDocument(
            """
            \section{说明}
            百分之五十 \% 的利润\footnote{来源} 是\textbf{重点}，
            第二行接着写。% 行尾注释不显示
            """.trimIndent(),
        )
        val heading = blocks[0] as Heading
        assertEquals("1  说明", textOf(heading.pieces))

        val para = blocks[1] as Para
        val text = textOf(para.pieces)
        assertTrue(text.contains("百分之五十 % 的利润"))
        assertTrue(text.contains("（来源）"))
        assertTrue(text.contains("第二行接着写。"))
        assertFalse(text.contains("行尾注释"))
        assertEquals("重点", para.pieces.filterIsInstance<Word>().single { it.bold }.text)
    }

    @Test
    fun hrefUrlAndTextColorInline() {
        val blocks = parseDocument(
            "链接：\\href{https://example.com}{示例}，网址 \\url{https://example.org}，\\textcolor{red}{红色}与~不换行。",
        )
        val para = blocks.single() as Para
        val link = para.pieces.filterIsInstance<Word>().single { it.href == "https://example.com" }
        assertEquals("示例", link.text)
        val url = para.pieces.filterIsInstance<Word>().single { it.text == "https://example.org" }
        assertEquals("https://example.org", url.href)
        assertTrue(textOf(para.pieces).contains("红色与\u00A0不换行。"))
    }

    @Test
    fun incompleteDocumentStillFallsBackToFormula() {
        val missingEnd = "```latex\n\\documentclass{article}\n\\begin{document}\nhello\n```"
        val fallback = VaporMarkdownParser.parse(missingEnd).blocks.single()
        assertTrue(fallback is Formula)
        assertTrue((fallback as Formula).latex.contains("\\documentclass"))

        val mathFence = "```math\n\\frac{a}{b}\n```"
        val formula = VaporMarkdownParser.parse(mathFence).blocks.single() as Formula
        assertEquals("\\frac{a}{b}", formula.latex)
    }

    @Test
    fun plainFormulaInLatexFenceStaysFormula() {
        val blocks = VaporMarkdownParser.parse("```latex\n\\begin{aligned}\na &= b\n\\end{aligned}\n```").blocks
        val formula = blocks.single() as Formula
        assertTrue(formula.latex.contains("\\begin{aligned}"))
    }
}