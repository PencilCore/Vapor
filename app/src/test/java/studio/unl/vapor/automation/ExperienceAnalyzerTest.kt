// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperienceAnalyzerTest {

    @Test
    fun parsesFencedJsonIntoDraft() {
        val raw = """
            ```json
            {"useful":true,"title":"用浏览器查网页并总结","trigger":"用户要求打开网页看内容时","keywords":["浏览器","网页","总结"],"preconditions":"已开启内置浏览器","steps":["1. 用 browser 打开目标网址","2. 读取页面正文","3. 整理要点回答"],"pitfalls":["页面未加载完就读取会得到空内容"],"verification":"最终回答包含网页关键信息","confidence":0.82}
            ```
        """.trimIndent()
        val result = ExperienceAnalyzer.parse(raw)
        assertTrue(result is ExperienceExtraction.Draft)
        val draft = result as ExperienceExtraction.Draft
        assertEquals("用浏览器查网页并总结", draft.title)
        assertEquals("用户要求打开网页看内容时", draft.trigger)
        assertEquals(listOf("浏览器", "网页", "总结"), draft.keywords)
        assertEquals("已开启内置浏览器", draft.preconditions)
        assertEquals(3, draft.steps.size)
        assertEquals("用 browser 打开目标网址", draft.steps[0])
        assertEquals(listOf("页面未加载完就读取会得到空内容"), draft.pitfalls)
        assertEquals("最终回答包含网页关键信息", draft.verification)
        assertEquals(0.82f, draft.confidence, 0.0001f)
    }

    @Test
    fun usefulFalseIsNotUseful() {
        assertEquals(ExperienceExtraction.NotUseful, ExperienceAnalyzer.parse("""{"useful":false}"""))
        assertEquals(ExperienceExtraction.NotUseful, ExperienceAnalyzer.parse("""```json
            {"useful":"false"}
        ```""".trimIndent()))
    }

    @Test
    fun missingTitleTriggerOrStepsIsInvalid() {
        assertEquals(
            ExperienceExtraction.Invalid,
            ExperienceAnalyzer.parse("""{"useful":true,"trigger":"场景","steps":["a","b"]}"""),
        )
        assertEquals(
            ExperienceExtraction.Invalid,
            ExperienceAnalyzer.parse("""{"useful":true,"title":"标题","steps":["a","b"]}"""),
        )
        assertEquals(
            ExperienceExtraction.Invalid,
            ExperienceAnalyzer.parse("""{"useful":true,"title":"标题","trigger":"场景","steps":[]}"""),
        )
    }

    @Test
    fun nonJsonOrBlankIsInvalid() {
        assertEquals(ExperienceExtraction.Invalid, ExperienceAnalyzer.parse(""))
        assertEquals(ExperienceExtraction.Invalid, ExperienceAnalyzer.parse("这次任务没有可复用的经验"))
        // 空对象视为「没有可复用经验」。
        assertEquals(ExperienceExtraction.NotUseful, ExperienceAnalyzer.parse("{}"))
    }

    @Test
    fun clampsConfidenceAndAcceptsStringifiedFields() {
        val raw = """{"useful":"true","title":"给联系人发短信","trigger":["用户要求发短信","需要指定联系人"],"keywords":"短信, 联系人","steps":"打开短信应用\n选择联系人\n输入内容发送","confidence":"0.99"}"""
        val result = ExperienceAnalyzer.parse(raw)
        assertTrue(result is ExperienceExtraction.Draft)
        val draft = result as ExperienceExtraction.Draft
        assertEquals("用户要求发短信\n需要指定联系人", draft.trigger)
        assertEquals(listOf("短信", "联系人"), draft.keywords)
        assertEquals(3, draft.steps.size)
        assertEquals(0.95f, draft.confidence, 0.0001f)

        val low = ExperienceAnalyzer.parse(
            """{"useful":true,"title":"标题","trigger":"场景","steps":["步骤"],"confidence":0.01}"""
        ) as ExperienceExtraction.Draft
        assertEquals(0.3f, low.confidence, 0.0001f)
    }

    @Test
    fun systemPromptMentionsRequiredSchemaFields() {
        val prompt = ExperienceAnalyzer.buildSystemPrompt()
        listOf("useful", "title", "trigger", "steps", "pitfalls", "verification", "keywords", "confidence").forEach {
            assertTrue("missing $it", prompt.contains(it))
        }
    }
}