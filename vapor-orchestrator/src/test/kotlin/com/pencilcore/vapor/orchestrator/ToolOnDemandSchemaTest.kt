// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.getCurrentTools
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按需工具索引 / tool_search 结果必须带参数签名，否则模型第一次直接按名字调用只能猜字段名。 */
class ToolOnDemandSchemaTest {
    private fun smsTool(): AgentTool = AgentTool(
        name = "compose_sms",
        description = "Open the SMS compose screen with recipient and body pre-filled (does not auto-send).",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("number", buildJsonObject { put("type", "string"); put("description", "Recipient phone number.") })
                    put("body", buildJsonObject { put("type", "string"); put("description", "Optional SMS body.") })
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("number")) })
        },
    ) { _, _, _, _ -> okResult("ok") }

    private fun alarmTool(): AgentTool = AgentTool(
        name = "set_alarm",
        description = "Open the clock app to set an alarm.",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("hour", buildJsonObject { put("type", "integer") })
                    put("minute", buildJsonObject { put("type", "integer") })
                    put("label", buildJsonObject { put("type", "string") })
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("hour")); add(JsonPrimitive("minute")) })
        },
    ) { _, _, _, _ -> okResult("ok") }

    private fun zeroArgTool(): AgentTool = AgentTool(
        name = "get_uptime",
        description = "How long the device has been running.",
        parameters = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) },
    ) { _, _, _, _ -> okResult("ok") }

    @Test
    fun onDemandIndexListsParameterSignaturesForDeferredTools() {
        val registry = ToolRegistry().apply {
            register(smsTool(), group = "actions", exposure = ToolExposure.DEFERRED)
            register(alarmTool(), group = "actions", exposure = ToolExposure.DEFERRED)
            register(zeroArgTool(), group = "system", exposure = ToolExposure.DEFERRED)
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
            corePrompts = CorePrompts.generic(),
        )
        val agent = orchestrator.createAgent()
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("## Tools on demand"))
        // 必填参数在前、可选参数省略为 …、非字符串类型带短类型名；零参数工具保持纯名字。
        assertTrue(prompt.contains("- actions: compose_sms(number, …), set_alarm(hour: int, minute: int, …)"))
        assertTrue(prompt.contains("- system: get_uptime"))
        assertTrue(prompt.contains("use these exact parameter names"))
        assertTrue(prompt.contains("tool_search is the default") || prompt.contains("default way to reach one is tool_search"))
        // 索引里不再出现可选参数名（完整参数表由 tool_search 返回）。
        assertFalse(prompt.contains("body?"))
        assertFalse(prompt.contains("label?"))
        // 按需工具仍然不在 tools 列表里（没被直接下发 schema），只是索引里多了签名。
        assertFalse(agent.state.tools.any { it.name == "compose_sms" })
    }

    @Test
    fun hiddenToolCalledWithGuessedArgumentsGetsSchemaHintAndSucceedsOnRetry() = runTest {
        var smsCalls = 0
        val base = smsTool()
        val counting = AgentTool(
            name = base.name,
            description = base.description,
            parameters = base.parameters,
        ) { _, _, _, _ ->
            smsCalls++
            okResult("已打开发送短信界面：10086")
        }
        val registry = ToolRegistry().register(
            counting,
            group = "actions",
            exposure = ToolExposure.DEFERRED,
            keywords = listOf("短信"),
        )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "compose_sms", """{"address":"10086","text":"查话费"}""")))
                1 -> toolCallFlow(listOf(ScriptedCall("2", "compose_sms", """{"number":"10086","body":"查话费"}""")))
                else -> textFlow("好了")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply { enableSubagent = false }
        val agent = orchestrator.createAgent()
        // 第一轮系统提示的按需索引里已经带了 compose_sms(number, …)（可选参数省略）。
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("compose_sms(number, …)"))

        agent.prompt("给 10086 发条短信查话费")

        assertEquals(1, smsCalls)
        val results = agent.state.messages.filterIsInstance<ToolResultMessage>()
        assertEquals(2, results.size)
        assertTrue(results[0].isError)
        val hint = (results[0].content.first() as TextContent).text
        assertTrue(hint.contains("number: missing"))
        assertTrue(hint.contains("Call compose_sms again using these exact parameter names"))
        assertTrue(hint.contains("- number (string, required): Recipient phone number."))
        assertTrue(hint.contains("- body (string, optional): Optional SMS body."))
        assertFalse(results[1].isError)
        assertEquals("已打开发送短信界面：10086", (results[1].content.first() as TextContent).text)
        // 第一次被点名调用后工具已激活：第二轮请求的工具表里带上了完整 schema。
        assertTrue(getCurrentTools(stream.contexts[1].messages).any { it.name == "compose_sms" })
    }

    @Test
    fun toolSearchResultShowsParameterSignature() = runTest {
        val registry = ToolRegistry().apply {
            register(smsTool(), group = "actions", exposure = ToolExposure.DEFERRED)
        }
        val search = registry.createToolSearchTool()
        val result = search.execute(
            "call-1",
            buildJsonObject { put("query", "compose_sms") },
            null,
            null,
        )
        val text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
        assertTrue(text.contains("Activated tools (available from the next turn):"))
        assertTrue(text.contains("compose_sms(number, body?):"))
        assertTrue(text.contains("Open the SMS compose screen"))
    }

    @Test
    fun toolSearchReportsAlreadyActiveToolWithSignature() = runTest {
        val registry = ToolRegistry().apply {
            register(smsTool(), group = "actions", exposure = ToolExposure.DEFERRED)
        }
        val search = registry.createToolSearchTool()
        search.execute("call-1", buildJsonObject { put("query", "sms") }, null, null)
        val again = search.execute("call-2", JsonObject(mapOf("query" to JsonPrimitive("sms"))), null, null)
        val text = again.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
        assertTrue(text.contains("No unloaded tools match"))
        assertTrue(text.contains("compose_sms(number, body?):"))
    }

    @Test
    fun toolSearchAlsoReturnsSkillHintsWithoutActivatingTools() = runTest {
        val registry = ToolRegistry().apply {
            register(smsTool(), group = "actions", exposure = ToolExposure.DEFERRED)
        }
        val catalog = SkillCatalog(listOf(Skill("bookkeeping", "Record expenses", "BODY", keywords = listOf("记账"))))
        val search = registry.createToolSearchTool(skillSearch = { query -> catalog.searchHints(query) })

        // 只有技能命中：直接返回技能提示，不要用「没有工具匹配」把提示盖掉。
        val skillOnly = search.execute("call-1", buildJsonObject { put("query", "记账") }, null, null)
        val skillText = skillOnly.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
        assertTrue(skillText.contains("- bookkeeping: Record expenses"))
        assertTrue(skillText.contains("load_skill"))
        assertFalse(skillText.contains("No unloaded tools match"))
        assertTrue(registry.activeDeferredNames().isEmpty())

        // 工具命中时照常激活工具，技能提示附在后面。
        val both = search.execute("call-2", buildJsonObject { put("query", "sms record") }, null, null)
        val bothText = both.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
        assertTrue(bothText.contains("Activated tools (available from the next turn):"))
        assertTrue(bothText.contains("- bookkeeping: Record expenses"))
        assertEquals(setOf("compose_sms"), registry.activeDeferredNames())
    }

    @Test
    fun promptBudgetReportCountsPromptIndexAndResidentTools() {
        val registry = ToolRegistry().apply {
            register(zeroArgTool(), group = "system", exposure = ToolExposure.DIRECT)
            register(smsTool(), group = "actions", exposure = ToolExposure.DEFERRED)
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
        )
        val report = orchestrator.promptBudgetReport()
        val prompt = orchestrator.previewSystemPrompt()
        assertEquals(prompt.length, report.systemPromptChars)
        assertEquals(1, report.residentToolCount)
        assertEquals(listOf("get_uptime"), report.residentTools.map { it.id })
        assertTrue(report.residentToolChars > 0)
        assertEquals(1, report.deferredToolCount)
        assertTrue(report.deferredToolChars > 0)
        assertEquals(prompt.substringAfter("## Tools on demand\n").length, report.onDemandIndexChars)
        assertEquals(report.systemPromptChars + report.residentToolChars, report.staticChars)
        assertEquals(report.staticChars / 3.8, report.estimatedTokens.toDouble(), 1.0)
    }
}