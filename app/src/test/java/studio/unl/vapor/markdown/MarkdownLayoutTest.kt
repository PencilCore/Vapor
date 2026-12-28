// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.markdown.MdBlock.Grid
import studio.unl.vapor.markdown.Piece.Math
import studio.unl.vapor.markdown.Piece.Word

class MarkdownLayoutTest {

    private fun words(vararg rows: List<String>): Grid = Grid(
        align = emptyList(),
        head = rows.first().map { listOf(Word(it)) },
        rows = rows.drop(1).map { row -> row.map { listOf(Word(it)) } },
    )

    @Test
    fun wideGlyphsCountDouble() {
        assertEquals(2f, tableDemandUnits("中"), 0.001f)
        assertEquals(4f, tableDemandUnits("中文"), 0.001f)
        assertEquals(4f, tableDemandUnits("ab中"), 0.001f)
        // 多行取最宽的一行，不把换行长度叠加。
        assertEquals(4f, tableDemandUnits("中文\nab"), 0.001f)
        assertEquals(6f, tableDemandUnits("ab\n中文ab"), 0.001f)
    }

    @Test
    fun inlineCodeIsMeasuredWiderThanProse() {
        val plain = tableCellUnits(listOf(Word("run_command")))
        val code = tableCellUnits(listOf(Word("run_command", code = true)))
        assertEquals(11f, plain, 0.001f)
        assertTrue("code span should reserve mono width + padding: $code", code > 11f * 1.1f)
    }

    @Test
    fun mathRoughlyCountsLatexLength() {
        val units = tableCellUnits(listOf(Math("x^2", "\$x^2\$")))
        assertEquals(3f * 1.05f, units, 0.01f)
    }

    @Test
    fun columnNaturalsFollowLongestCellInEachColumn() {
        val naturals = tableColumnNaturals(
            words(
                listOf("#", "说明"),
                listOf("1", "这是很长很长的一段说明文字"),
                listOf("2", "短"),
            ),
            fontSizeDp = 15f,
            paddingHorizontalDp = 10f,
        )
        assertEquals(2, naturals.size)
        assertTrue("long column should be wider: $naturals", naturals[1] > naturals[0] * 2f)
        // (1 char × 7.5dp + 20dp) 与 (13 个汉字 = 26 units × 7.5dp + 20dp)
        assertEquals(27.5f, naturals[0], 0.01f)
        assertEquals(26f * 7.5f + 20f, naturals[1], 0.01f)
    }

    @Test
    fun headerContributesToColumnWidth() {
        val naturals = tableColumnNaturals(
            words(
                listOf("组件名", "a"),
                listOf("x", "y"),
            ),
            fontSizeDp = 15f,
            paddingHorizontalDp = 10f,
        )
        assertTrue("header text should widen its column: $naturals", naturals[0] > naturals[1])
    }

    @Test
    fun tableFillsAvailableWidthWhenContentFits() {
        // 自然宽度 100 + 160 = 260，剩余 70 按可伸展部分 28:88 分配。
        val metrics = measureTableColumns(listOf(100f, 160f), availableDp = 330f, minColumnDp = 72f)
        assertEquals(330f, metrics.widthDp, 0.001f)
        assertEquals(330f, metrics.columnsDp.sum(), 0.01f)
        assertEquals(100f + 70f * 28f / 116f, metrics.columnsDp[0], 0.05f)
        assertEquals(160f + 70f * 88f / 116f, metrics.columnsDp[1], 0.05f)
    }

    @Test
    fun shortColumnsAreProtectedWhileLongProseAbsorbsSqueeze() {
        // 编号列 50dp、工具名列 128dp（放 run_command）、说明列自然 400dp；可用 330、最小 72。
        val metrics = measureTableColumns(listOf(50f, 128f, 400f), availableDp = 330f, minColumnDp = 72f)
        assertEquals(3, metrics.columnsDp.size)
        assertEquals(72f, metrics.columnsDp[0], 0.05f)
        assertEquals(128f, metrics.columnsDp[1], 0.05f)
        assertEquals(130f, metrics.columnsDp[2], 0.05f)
        assertEquals(330f, metrics.columnsDp.sum(), 0.05f)
    }

    @Test
    fun equalLongColumnsShareTheShortfallEqually() {
        val metrics = measureTableColumns(listOf(400f, 400f, 400f), availableDp = 330f, minColumnDp = 72f)
        assertEquals(330f, metrics.columnsDp.sum(), 0.05f)
        assertTrue(metrics.columnsDp.all { kotlin.math.abs(it - 110f) < 0.05f })
    }

    @Test
    fun manyColumnsOverflowIntoHorizontalScroll() {
        val naturals = List(5) { 100f }
        val metrics = measureTableColumns(naturals, availableDp = 330f, minColumnDp = 72f)
        assertEquals(500f, metrics.widthDp, 0.001f)
        assertTrue(metrics.columnsDp.all { kotlin.math.abs(it - 100f) < 0.01f })

        // 超长单列在滚动模式下封顶为可用宽度的 60%，不会撑出离谱的横向长度。
        val capped = measureTableColumns(listOf(120f, 120f, 120f, 120f, 900f), availableDp = 330f, minColumnDp = 72f)
        assertEquals(4 * 120f + 330f * 0.6f, capped.widthDp, 0.01f)
    }

    @Test
    fun invalidAvailableWidthFallsBackToMinimumTable() {
        val metrics = measureTableColumns(listOf(40f, 40f), availableDp = Float.POSITIVE_INFINITY, minColumnDp = 80f)
        assertEquals(160f, metrics.widthDp, 0.001f)
        assertEquals(160f, metrics.columnsDp.sum(), 0.01f)
    }

    @Test
    fun formulaCellsAreAtomicButProseWithSymbolsIsNot() {
        assertTrue(isAtomicTableCell(listOf(Word("(A ∧ B) ∨ C"))))
        assertTrue(isAtomicTableCell(listOf(Word("（A ∨ B）"))))
        assertTrue(isAtomicTableCell(listOf(Math("x^2", "\$x^2\$"))))
        assertTrue(isAtomicTableCell(listOf(Word("run_command", code = true))))
        assertTrue(isAtomicTableCell(listOf(Word("x = 1 + 2"))))
        // 含汉字的句子哪怕夹着数学符号，也按普通文字折行。
        assertFalse(isAtomicTableCell(listOf(Word("括号里全 ∧，所有变量都出现"))))
        assertFalse(isAtomicTableCell(listOf(Word("普通说明文字"))))
        assertFalse(isAtomicTableCell(emptyList()))
    }

    @Test
    fun formulaColumnsKeepNaturalWidthAndScrollInsteadOfBreaking() {
        // 对应「析取合取与范式概念」那张表：中间列是纯公式，两边是中文说明。
        val grid = Grid(
            align = emptyList(),
            head = listOf("名字", "符号样子（A、B）", "一句话记").map { listOf(Word(it)) },
            rows = listOf(
                listOf("析取范式", "(A ∧ B) ∨ C", "括号之间是 ∨"),
                listOf("合取范式", "(A ∨ B) ∧ C", "括号之间是 ∧"),
                listOf("主析取范式", "(A ∧ B) ∨ (A ∧ ¬B) ∨ (¬A ∧ B)", "括号里全 ∧，所有变量都出现"),
                listOf("主合取范式", "(A ∨ B) ∧ (A ∨ ¬B) ∧ (¬A ∨ B)", "括号里全 ∨，所有变量都出现"),
            ).map { row -> row.map { listOf(Word(it)) } },
        )
        val naturals = tableColumnNaturals(grid, fontSizeDp = 14.72f, paddingHorizontalDp = 10f)
        assertEquals(listOf(false, true, false), tableProtectedColumns(grid))

        val metrics = measureTableColumns(
            naturals,
            availableDp = 348f,
            minColumnDp = 72f,
            protectedColumns = tableProtectedColumns(grid),
        )
        // 挤不下时整张表横向滚动，公式列保持自然宽度 + 余量，不被压窄。
        assertTrue("table should scroll instead of squeezing formulas: ${metrics.widthDp}", metrics.widthDp > 348f)
        assertEquals(naturals.sum() + 3 * 6f, metrics.widthDp, 0.1f)
        assertEquals(naturals[1] + 6f, metrics.columnsDp[1], 0.1f)
        assertEquals(naturals[2] + 6f, metrics.columnsDp[2], 0.1f)
    }

    @Test
    fun formulaColumnStaysIntactWhileProseColumnAbsorbsSqueeze() {
        // 公式列自然 180、说明列自然 400，可用 330：说明列吃掉全部压缩，公式列保持 180。
        val metrics = measureTableColumns(
            listOf(180f, 400f),
            availableDp = 330f,
            minColumnDp = 72f,
            protectedColumns = listOf(true, false),
        )
        assertEquals(330f, metrics.widthDp, 0.01f)
        assertEquals(180f, metrics.columnsDp[0], 0.01f)
        assertEquals(150f, metrics.columnsDp[1], 0.01f)
    }

    @Test
    fun headerFormulaDoesNotProtectAColumnOfProse() {
        val grid = Grid(
            align = emptyList(),
            head = listOf(listOf(Word("x = A ∨ B")), listOf(Word("说明"))),
            rows = listOf(
                listOf(listOf(Word("第一段很长的中文说明文字")), listOf(Word("普通文字"))),
            ),
        )
        assertEquals(listOf(false, false), tableProtectedColumns(grid))
    }

    @Test
    fun codeLabelFallsBackAndNormalizes() {
        assertEquals("代码", codeBlockLabel(""))
        assertEquals("代码", codeBlockLabel("   "))
        assertEquals("kotlin", codeBlockLabel("  Kotlin "))
        assertEquals(20, codeBlockLabel("averyveryverylonglanguagename").length)
        assertTrue(codeBlockLabel("averyveryverylonglanguagename").endsWith("…"))
    }
}