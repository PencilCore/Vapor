// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.TranscriptContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

/** 每会话模型：编排器每次发起模型请求前都按协程上下文里的会话作用域解析模型，不同会话互不串台。 */
class ScopedModelTest {
    private class ModelCapturingStreamFn : StreamFn {
        val models = mutableListOf<Model>()
        val optionsList = mutableListOf<StreamOptions>()

        override fun stream(model: Model, context: TranscriptContext, options: StreamOptions): Flow<AssistantMessageEvent> {
            models += model
            optionsList += options
            return textFlow("ok", model)
        }
    }

    @Test
    fun eachConversationRequestUsesItsOwnScopedModel() = runTest {
        val fallback = testModel
        val alpha = Model(id = "model-alpha", name = "Alpha", provider = "test", baseUrl = "http://alpha")
        val beta = Model(id = "model-beta", name = "Beta", provider = "test", baseUrl = "http://beta")
        val stream = ModelCapturingStreamFn()
        val orchestrator = VaporOrchestrator(
            modelProvider = { fallback },
            scopedModelProvider = {
                when (kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId) {
                    "conv-a" -> alpha
                    "conv-b" -> beta
                    else -> fallback
                }
            },
            streamFn = stream,
        )
        val agentA = orchestrator.createAgent()
        val agentB = orchestrator.createAgent()

        withContext(ConversationScope("conv-a")) { agentA.prompt("hi a") }
        withContext(ConversationScope("conv-b")) { agentB.prompt("hi b") }

        // 两个会话各自用自己作用域里的模型发请求（模型 / baseUrl / 品牌都跟着会话走）。
        assertEquals(listOf("model-alpha", "model-beta"), stream.models.map { it.id })
        assertEquals(listOf("http://alpha", "http://beta"), stream.models.map { it.baseUrl })
        // 消息快照也记的是各自会话的模型。
        val replyA = agentA.state.messages.last() as AssistantMessage
        val replyB = agentB.state.messages.last() as AssistantMessage
        assertEquals("model-alpha", replyA.model)
        assertEquals("model-beta", replyB.model)
    }

    @Test
    fun requestWithoutConversationScopeFallsBackToGlobalModel() = runTest {
        val fallback = testModel
        val alpha = Model(id = "model-alpha", name = "Alpha", provider = "test", baseUrl = "http://alpha")
        val stream = ModelCapturingStreamFn()
        val orchestrator = VaporOrchestrator(
            modelProvider = { fallback },
            scopedModelProvider = {
                if (kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId == "conv-a") alpha else fallback
            },
            streamFn = stream,
        )
        val agent = orchestrator.createAgent()
        // 不带会话作用域（子代理 / 测试等）：退回构造时的全局 modelProvider。
        agent.prompt("hi")
        assertEquals(listOf("test-model"), stream.models.map { it.id })
    }

    @Test
    fun thinkingOverrideStillAppliesAlongsideScopedModel() = runTest {
        val fallback = testModel
        val alpha = Model(
            id = "model-alpha",
            name = "Alpha",
            provider = "test",
            baseUrl = "http://alpha",
            reasoning = true,
        )
        val stream = ModelCapturingStreamFn()
        var thinkingLevel = ThinkingLevel.LOW
        val orchestrator = VaporOrchestrator(
            modelProvider = { fallback },
            scopedModelProvider = { alpha },
            thinkingLevelProvider = { thinkingLevel },
            streamFn = stream,
        )
        val agent = orchestrator.createAgent()
        thinkingLevel = ThinkingLevel.HIGH
        agent.prompt("hi")
        assertEquals(listOf("model-alpha"), stream.models.map { it.id })
        // 会话模型和思考强度一起更新：不会因为换了模型把思考强度丢掉。
        assertEquals(ThinkingLevel.HIGH, stream.optionsList.single().reasoning)
    }
}