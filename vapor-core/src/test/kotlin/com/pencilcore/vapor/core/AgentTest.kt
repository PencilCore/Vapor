// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTest {
    @Test
    fun initialStateBuildsSystemMessageFromPromptAndTools() = runTest {
        val toolA = makeTool("a")
        val stream = RecordingStreamFn { _, _ -> textFlow("hello") }
        val agent = Agent(
            AgentOptions(
                initialState = AgentInitialState(
                    systemPrompt = "be nice",
                    model = testModel,
                    tools = listOf(toolA),
                ),
                streamFn = stream,
            ),
        )

        assertEquals(1, agent.state.messages.size)
        val system = agent.state.messages[0] as SystemMessage
        assertEquals("be nice", system.content)
        assertEquals(listOf("a"), system.toolsAdded?.map { it.name })
        assertEquals("be nice", agent.state.systemPrompt)
        assertEquals(testModel, agent.state.model)

        val events = mutableListOf<AgentEvent>()
        val unsubscribe = agent.subscribe { event, _ -> events.add(event) }

        agent.prompt("hi")

        assertEquals(3, agent.state.messages.size)
        assertEquals("user", agent.state.messages[1].role)
        val assistant = agent.state.messages[2] as AssistantMessage
        assertEquals("hello", assistant.textContent)
        assertFalse(agent.state.isStreaming)
        assertEquals(null, agent.state.errorMessage)
        assertTrue(events.first() is AgentEvent.AgentStart)
        assertTrue(events.last() is AgentEvent.AgentEnd)
        assertEquals(1, stream.contexts.size)
        unsubscribe()

        agent.reset()
        assertEquals(1, agent.state.messages.size)
        assertTrue(agent.state.messages[0] is SystemMessage)
    }

    @Test
    fun steerDuringRunIsInjectedIntoNextTurn() = runTest {
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                flow {
                    delay(100)
                    emitAll(textFlow("one"))
                }
            } else {
                textFlow("two")
            }
        }
        val agent = Agent(
            AgentOptions(
                initialState = AgentInitialState(model = testModel),
                streamFn = stream,
            ),
        )

        val job = launch { agent.prompt("hi") }
        delay(10)
        assertTrue(agent.state.isStreaming)
        agent.steer(UserMessage.ofText("steer"))
        assertTrue(agent.hasQueuedMessages())
        job.join()

        assertFalse(agent.state.isStreaming)
        // system?, user, assistant one, user steer, assistant two
        val roles = agent.state.messages.map { it.role }
        val texts = agent.state.messages.mapNotNull {
            when (it) {
                is UserMessage -> it.text
                is AssistantMessage -> it.textContent
                else -> null
            }
        }
        assertEquals(listOf("hi", "one", "steer", "two"), texts)
        assertEquals(2, roles.count { it == "assistant" })
    }

    @Test
    fun abortProducesAbortedAssistantMessage() = runTest {
        val stream = RecordingStreamFn { _, _ ->
            flow {
                emit(AssistantMessageEvent.Start(assistantBase()))
                awaitCancellation()
            }
        }
        val agent = Agent(
            AgentOptions(
                initialState = AgentInitialState(model = testModel),
                streamFn = stream,
            ),
        )

        val job = launch { agent.prompt("hi") }
        delay(10)
        assertTrue(agent.state.isStreaming)
        assertNotNull(agent.signal)
        agent.abort()
        job.join()

        assertFalse(agent.state.isStreaming)
        assertNotNull(agent.state.errorMessage)
        val last = agent.state.messages.last() as AssistantMessage
        assertEquals(StopReason.ABORTED, last.stopReason)
        assertNotNull(last.errorMessage)
        assertEquals("aborted", last.stopReason.wire)
    }
}