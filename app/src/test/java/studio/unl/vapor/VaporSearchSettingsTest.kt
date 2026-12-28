// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** vapor_search_settings：按关键词查设置键（键名 / 类型 / 允许值 / 范围 / 说明），替代常驻 208 个键的旧 schema。 */
class VaporSearchSettingsTest {

    private fun run(query: String, limit: Int? = null): AgentToolResult<*> = runBlocking {
        val args = buildJsonObject {
            put("query", query)
            if (limit != null) put("limit", limit)
        }
        vaporSearchSettingsEntry().tool.execute("call_1", args, null, null)
    }

    private fun textOf(result: AgentToolResult<*>): String =
        result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }

    @Test
    fun keywordFindsKeyWithTypeAllowedValuesAndDescription() {
        val result = run("theme")
        assertFalse(result.isError)
        val text = textOf(result)
        assertTrue(text, text.contains("appearance.theme"))
        assertTrue(text, text.contains("one of: dark | light | system"))
    }

    @Test
    fun keyFragmentMatchesIgnoringCaseAndSeparators() {
        val text = textOf(run("speedMode"))
        assertTrue(text, text.contains("speedMode"))
    }

    @Test
    fun dynamicToolKeysAreSearchable() {
        val text = textOf(run("tools.tool"))
        assertTrue(text, text.contains("tools.tool.<name>"))
    }

    @Test
    fun limitCapsRowsAndSaysHowManyMatched() {
        val all = textOf(run("appearance", limit = 50))
        val capped = textOf(run("appearance", limit = 2))
        assertTrue(capped, capped.contains("显示前 2 个"))
        assertTrue(all.length > capped.length)
    }

    @Test
    fun noMatchAndBlankQueryAreHandled() {
        val none = run("zzzz_not_a_setting")
        assertFalse(none.isError)
        assertTrue(textOf(none).contains("没有匹配"))
        val blank = run("   ")
        assertTrue(blank.isError)
    }

    @Test
    fun chineseKeywordsFindEnglishDescribedSettings() {
        val theme = textOf(run("主题"))
        assertTrue(theme, theme.contains("appearance.theme"))
        val speed = textOf(run("加速模式"))
        assertTrue(speed, speed.contains("speedMode"))
        val approval = textOf(run("审批"))
        assertTrue(approval, approval.contains("toolApproval.mode"))
    }
}