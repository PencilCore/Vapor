// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolArgumentValidator
import com.pencilcore.vapor.core.ToolCallContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskQuestionToolTest {
    @Test
    fun parsesNestedQuestionsAndOptions() {
        val params = Json.parseToJsonElement(
            """
            {
              "questions": [
                {
                  "header": "范围",
                  "question": "要处理哪些文件？",
                  "multiSelect": true,
                  "options": [
                    {"label": "全部", "description": "处理目录下所有文件"},
                    {"label": "仅首页"}
                  ]
                },
                {
                  "question": "想用什么风格？",
                  "options": ["简洁", "复古"]
                }
              ]
            }
            """.trimIndent(),
        )
        val parsed = parseAskQuestions(params) as AskQuestionParseResult.Ok
        assertEquals(2, parsed.questions.size)
        val first = parsed.questions[0]
        assertEquals("范围", first.header)
        assertEquals("要处理哪些文件？", first.question)
        assertTrue(first.multiSelect)
        assertEquals(2, first.options.size)
        assertEquals("全部", first.options[0].label)
        assertEquals("处理目录下所有文件", first.options[0].description)
        val second = parsed.questions[1]
        assertEquals(listOf("简洁", "复古"), second.options.map { it.label })
    }

    @Test
    fun acceptsOpenEndedQuestionWithoutOptions() {
        val params = Json.parseToJsonElement(
            """{"questions":[{"question":"你想叫它什么？"}]}""",
        )
        val parsed = parseAskQuestions(params) as AskQuestionParseResult.Ok
        assertEquals(1, parsed.questions.size)
        assertTrue(parsed.questions[0].options.isEmpty())
    }

    @Test
    fun rejectsEmptyOrTooManyQuestions() {
        assertTrue(parseAskQuestions(Json.parseToJsonElement("""{"questions":[]}""")) is AskQuestionParseResult.Error)
        val tooMany = (1..5).joinToString(",") { """{"question":"问题 $it" }""" }
        assertTrue(parseAskQuestions(Json.parseToJsonElement("""{"questions":[$tooMany]}""")) is AskQuestionParseResult.Error)
        assertTrue(parseAskQuestions(Json.parseToJsonElement("""{"questions":[{"options":[]}]}""")) is AskQuestionParseResult.Error)
    }

    @Test
    fun schemaValidatesAndWrapsSingleQuestionArguments() = runBlocking {
        val received = mutableListOf<List<AskQuestionItem>>()
        val tool = AskQuestionTool { questions ->
            received += questions
            AskOutcome(answers = listOf(AskAnswer(question = questions.first().question, selected = listOf("A"))))
        }.tool
        val raw = Json.parseToJsonElement(
            """{"question":"选哪个？","options":[{"label":"A","description":"方案 A"},{"label":"B"}]}""",
        )
        val wrapped = tool.prepareArguments!!.invoke(raw)
        val validated = ToolArgumentValidator.validateToolArguments(
            tool,
            ToolCallContent(id = "call_1", name = tool.name, arguments = wrapped),
        ) as JsonObject
        val result = tool.execute("call_1", validated, null, null)
        assertFalse(result.isError)
        assertEquals(1, received.size)
        assertEquals("选哪个？", received.first().first().question)
        assertTrue((result.content.first() as TextContent).text.startsWith("User answered: A"))
    }

    @Test
    fun skippedQuestionReturnsClearNonErrorResult() = runBlocking {
        val tool = AskQuestionTool { AskOutcome(skipped = true) }.tool
        val params = Json.parseToJsonElement("""{"questions":[{"question":"继续吗？"}]}""")
        val result = tool.execute("call_2", params, null, null)
        assertFalse(result.isError)
        assertTrue((result.content.first() as TextContent).text.contains("skipped the questions"))
    }

    @Test
    fun formatsAnswersForModelAndTimelineSummary() {
        val text = formatAskOutcome(
            AskOutcome(
                answers = listOf(
                    AskAnswer(
                        question = "要处理哪些文件？",
                        header = "范围",
                        selected = listOf("全部", "仅首页"),
                    ),
                    AskAnswer(
                        question = "想用什么风格？",
                        custom = "像 Mac 那样轻巧",
                    ),
                ),
            ),
        )
        assertTrue(text.startsWith("User answered: 全部, 仅首页 (+1 more questions)"))
        assertTrue(text.contains("[范围] 要处理哪些文件？"))
        assertTrue(text.contains("Selected: 全部, 仅首页"))
        assertTrue(text.contains("Custom answer: 像 Mac 那样轻巧"))
    }
}