// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AgentTool
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 新建页聊天框下方 token 估算：必须按首轮真实请求口径（系统提示 + 全部下发工具声明）统计，并随模式 / 人格变化。 */
class FirstRequestTokenEstimateTest {
    private fun composeSmsTool(): AgentTool = AgentTool(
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
            put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("number")) })
        },
    ) { _, _, _, _ -> okResult("ok") }

    private fun orchestratorWith(vararg tools: AgentTool): VaporOrchestrator {
        val registry = ToolRegistry().apply {
            tools.forEach { register(it, group = "actions", exposure = ToolExposure.DIRECT) }
        }
        return VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
            corePrompts = CorePrompts.generic(),
        )
    }

    @Test
    fun taskModeEstimateIncludesSystemPromptAndEveryVisibleTool() {
        val orchestrator = orchestratorWith(composeSmsTool())
        val estimate = orchestrator.estimateFirstRequestTokens(chatOnly = false)
        // 系统提示 + tool_search + subagent + compose_sms：真实首轮一定会带上这几坨，不能只算提示词正文。
        assertEquals(3, estimate.toolCount)
        assertTrue(estimate.messageTokens > 0)
        assertTrue(estimate.toolTokens > 0)
        assertEquals(estimate.messageTokens + estimate.toolTokens, estimate.total)
    }

    @Test
    fun disabledToolAndMetaSwitchesShrinkEstimate() {
        val orchestrator = orchestratorWith(composeSmsTool())
        val full = orchestrator.estimateFirstRequestTokens()
        orchestrator.enableToolSearch = false
        orchestrator.enableSubagent = false
        val trimmed = orchestrator.estimateFirstRequestTokens()
        assertEquals(1, trimmed.toolCount)
        assertTrue(trimmed.toolTokens < full.toolTokens)

        orchestrator.registry.setEnabled("compose_sms", false)
        val disabled = orchestrator.estimateFirstRequestTokens()
        assertEquals(0, disabled.toolCount)
        assertEquals(0, disabled.toolTokens)
        assertTrue(disabled.total < trimmed.total)
    }

    @Test
    fun chatModeDoesNotPayForTaskTools() {
        val orchestrator = orchestratorWith(composeSmsTool())
        val task = orchestrator.estimateFirstRequestTokens(chatOnly = false)
        val chat = orchestrator.estimateFirstRequestTokens(chatOnly = true)
        assertEquals(0, chat.toolCount)
        assertEquals(0, chat.toolTokens)
        assertEquals(chat.messageTokens, chat.total)
        assertTrue(chat.total < task.total)
    }

    @Test
    fun personaPromptIsCounted() {
        val orchestrator = orchestratorWith(composeSmsTool())
        val plain = orchestrator.estimateFirstRequestTokens(chatOnly = true)
        val persona = orchestrator.estimateFirstRequestTokens(chatOnly = true, personaPrompt = "你是编程搭档，回答要直接、简洁、讲重点。")
        assertTrue(persona.messageTokens > plain.messageTokens)
        assertTrue(persona.total > plain.total)
    }

    @Test
    fun estimateDoesNotTouchExistingAgentToolTable() = runTest {
        val orchestrator = orchestratorWith(composeSmsTool())
        val agent = orchestrator.createAgent()
        val before = agent.state.tools.map { it.name }.toSet()
        orchestrator.estimateFirstRequestTokens(chatOnly = false)
        orchestrator.estimateFirstRequestTokens(chatOnly = true)
        val after = agent.state.tools.map { it.name }.toSet()
        assertEquals(before, after)
    }

    @Test
    fun staticContextPrefixEqualsInitialSystemMessageContribution() = runTest {
        // 上下文估算在转录里没有 SystemMessage 时补的静态前缀，必须与真实 Agent 首条系统消息（提示词 + 工具声明）同一口径。
        val orchestrator = orchestratorWith(composeSmsTool())
        val agent = orchestrator.createAgent()
        val initialSystem = listOf(agent.state.messages.first())
        val prefix = orchestrator.estimateStaticContextTokens()
        assertTrue(prefix > 0)
        assertEquals(ContextCompactor.estimateTokens(initialSystem), prefix)
        // 聊天模式不带任务工具，前缀（提示词 + 工具声明）应明显更小。
        assertTrue(orchestrator.estimateStaticContextTokens(chatOnly = true) < prefix)
    }
}