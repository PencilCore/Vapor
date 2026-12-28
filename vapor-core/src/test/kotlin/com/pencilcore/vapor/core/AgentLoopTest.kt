// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {
    private val userPrompt = UserMessage.ofText("hi")

    @After
    fun clearPauseGate() {
        RunPauseGate.resumeAll()
    }

    @Test
    fun pauseDuringResponseInvalidatesPlannedToolCalls() = runTest {
        var executed = 0
        val toolA = makeTool("a") { _, _, _, _ ->
            executed++
            okResult("A")
        }
        val scope = this
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                // 模型输出到一半用户点了「接管」：暂停后很快交还。
                RunPauseGate.pause(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
                scope.launch {
                    delay(60)
                    RunPauseGate.resume(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
                }
                toolCallFlow(listOf(ScriptedCall("1", "a", "{}")))
            } else {
                textFlow("recovered")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        // 暂停前生成的调用不能照旧执行：回填「未执行」错误，让模型重新观察后再决定。
        assertEquals(0, executed)
        val result = newMessages[3] as ToolResultMessage
        assertTrue(result.isError)
        assertTrue((result.content.first() as TextContent).text.contains("not executed"))
        assertEquals("recovered", (newMessages[4] as AssistantMessage).textContent)
        assertEquals(2, stream.contexts.size)
    }

    @Test
    fun readOnlyObservationCallIsNotDiscardedAsStaleAfterPause() = runTest {
        var observed = 0
        var tapped = 0
        val uiTool = makeTool("ui", pauseStaleExempt = { true }) { _, _, _, _ ->
            observed++
            okResult("tree")
        }
        val tapTool = makeTool("tap") { _, _, _, _ ->
            tapped++
            okResult("tapped")
        }
        val scope = this
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                // 模型输出到一半用户接管并交还：同一批里只读观察（ui）照常执行，会改状态的 tap 按旧计划作废。
                RunPauseGate.pause(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
                scope.launch {
                    delay(60)
                    RunPauseGate.resume(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
                }
                toolCallFlow(listOf(ScriptedCall("1", "ui", "{}"), ScriptedCall("2", "tap", "{}")))
            } else {
                textFlow("done")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(uiTool, tapTool)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        assertEquals(1, observed)
        assertEquals(0, tapped)
        val uiResult = newMessages[3] as ToolResultMessage
        val tapResult = newMessages[4] as ToolResultMessage
        assertFalse(uiResult.isError)
        assertEquals("tree", (uiResult.content.first() as TextContent).text)
        assertTrue(tapResult.isError)
        assertTrue((tapResult.content.first() as TextContent).text.contains("not executed"))
    }

    @Test
    fun pauseMidSequentialBatchSkipsRemainingStaleToolCalls() = runTest {
        val timeline = mutableListOf<String>()
        val toolA = makeTool("a", executionMode = ToolExecutionMode.SEQUENTIAL) { _, _, _, _ ->
            timeline.add("a")
            // 第一个工具执行期间用户接管并交还：这一批里剩下的调用都是暂停前的旧计划。
            RunPauseGate.pause(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
            RunPauseGate.resume(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
            okResult("A")
        }
        val toolB = makeTool("b", executionMode = ToolExecutionMode.SEQUENTIAL) { _, _, _, _ ->
            timeline.add("b")
            okResult("B")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                toolCallFlow(listOf(ScriptedCall("1", "a", "{}"), ScriptedCall("2", "b", "{}")))
            } else {
                textFlow("done")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA, toolB)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        assertEquals(listOf("a"), timeline)
        val r1 = newMessages[3] as ToolResultMessage
        val r2 = newMessages[4] as ToolResultMessage
        assertFalse(r1.isError)
        assertEquals("A", (r1.content.first() as TextContent).text)
        assertTrue(r2.isError)
        assertTrue((r2.content.first() as TextContent).text.contains("not executed"))
        assertEquals("done", (newMessages[5] as AssistantMessage).textContent)
    }

    @Test
    fun textOnlyReplyDuringTakeoverWaitsForHandBackThenContinues() = runTest {
        val scope = this
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                // 模型刚给出纯文本回复时用户接管：这一轮不能就此收尾退出，要挂起等交还后继续。
                RunPauseGate.pause(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
                scope.launch {
                    delay(60)
                    RunPauseGate.resume(RunPauseGate.DEFAULT_SCOPE, RunPauseGate.REASON_TAKEOVER)
                }
                textFlow("先这样，等你操作完")
            } else {
                textFlow("已重新确认画面，继续任务")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        // 没有直接结束任务：交还后又发了一轮请求，接着做同一件事。
        assertEquals(2, stream.contexts.size)
        assertEquals("已重新确认画面，继续任务", (newMessages.last() as AssistantMessage).textContent)
    }

    @Test
    fun takeoverPauseInAnotherConversationDoesNotBlockThisRun() = runTest {
        RunPauseGate.pause("conv-other", RunPauseGate.REASON_TAKEOVER)
        val stream = RecordingStreamFn { _, _ -> textFlow("done") }

        val newMessages = withContext(ConversationScope("conv-mine")) {
            runAgentLoop(
                prompts = listOf(userPrompt),
                context = AgentContext(),
                config = AgentLoopConfig(model = testModel),
                emit = {},
                streamFn = stream,
            )
        }

        assertEquals(1, stream.contexts.size)
        assertEquals("done", (newMessages.last() as AssistantMessage).textContent)
        assertTrue(RunPauseGate.isPausedFor("conv-other"))
        assertFalse(RunPauseGate.isPausedFor("conv-mine"))
    }

    @Test
    fun textOnlyRunEmitsLifecycleAndAppendsMessages() = runTest {
        val events = mutableListOf<AgentEvent>()
        val stream = RecordingStreamFn { _, _ -> textFlow("hello") }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(model = testModel),
            emit = { events.add(it) },
            streamFn = stream,
        )

        assertEquals(2, newMessages.size)
        assertEquals("user", newMessages[0].role)
        val assistant = newMessages[1] as AssistantMessage
        assertEquals("hello", assistant.textContent)
        assertEquals(StopReason.STOP, assistant.stopReason)

        assertSame(AgentEvent.AgentStart, events.first())
        assertEquals("TurnStart", events[1].let { it::class.simpleName })
        assertTrue(events.last() is AgentEvent.AgentEnd)
        assertEquals("TurnEnd", events[events.size - 2]::class.simpleName)
        assertTrue(events.count { it is AgentEvent.MessageUpdate } >= 3)
        assertEquals(1, stream.contexts.size)
    }

    @Test
    fun parallelToolCallsRunConcurrentlyAndKeepSourceOrder() = runTest {
        val timeline = mutableListOf<String>()
        val toolA = makeTool("a") { _, _, _, _ ->
            timeline.add("a-start")
            delay(50)
            timeline.add("a-end")
            okResult("A")
        }
        val toolB = makeTool("b") { _, _, _, _ ->
            timeline.add("b-start")
            delay(10)
            timeline.add("b-end")
            okResult("B")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                toolCallFlow(listOf(ScriptedCall("1", "a", "{}"), ScriptedCall("2", "b", "{}")))
            } else {
                textFlow("done")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA, toolB)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        // Parallel: b starts before a ends, b finishes first
        assertEquals(listOf("a-start", "b-start", "b-end", "a-end"), timeline)

        // system(tool declare), user, assistant(tool calls), toolResult a, toolResult b, assistant(done)
        assertEquals(6, newMessages.size)
        val system = newMessages[0] as SystemMessage
        assertEquals(listOf("a", "b"), system.toolsAdded?.map { it.name })
        val r1 = newMessages[3] as ToolResultMessage
        val r2 = newMessages[4] as ToolResultMessage
        assertEquals("a", r1.toolName)
        assertEquals("b", r2.toolName)
        assertEquals("A", (r1.content.first() as TextContent).text)
        assertEquals("B", (r2.content.first() as TextContent).text)
        assertFalse(r1.isError)
        assertEquals("done", (newMessages[5] as AssistantMessage).textContent)
        assertEquals(2, stream.contexts.size)
        assertTrue(stream.contexts[0].messages.first() is SystemMessage)
    }

    @Test
    fun sequentialModeHonorsPerToolExecutionMode() = runTest {
        val timeline = mutableListOf<String>()
        val toolA = makeTool("a", executionMode = ToolExecutionMode.SEQUENTIAL) { _, _, _, _ ->
            timeline.add("a-start")
            delay(20)
            timeline.add("a-end")
            okResult("A")
        }
        val toolB = makeTool("b") { _, _, _, _ ->
            timeline.add("b-start")
            timeline.add("b-end")
            okResult("B")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                toolCallFlow(listOf(ScriptedCall("1", "a", "{}"), ScriptedCall("2", "b", "{}")))
            } else {
                textFlow("done")
            }
        }

        runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA, toolB)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        assertEquals(listOf("a-start", "a-end", "b-start", "b-end"), timeline)
    }

    @Test
    fun independentBatchOfSequentialToolRunsConcurrentlyWithBatchContext() = runTest {
        val timeline = mutableListOf<String>()
        val seenBatchSizes = mutableListOf<Int?>()
        // 浏览器并发搜索的同款语义：整批 SEQUENTIAL 工具，但每条调用声明互相独立 → 应并发执行。
        val searchTool = makeTool(
            "browser",
            executionMode = ToolExecutionMode.SEQUENTIAL,
            independentBatch = { true },
        ) { _, params, _, _ ->
            val value = ((params as kotlinx.serialization.json.JsonObject)["value"] as kotlinx.serialization.json.JsonPrimitive).content
            timeline.add("$value-start")
            seenBatchSizes.add(currentCoroutineContext()[IndependentToolBatch]?.size)
            delay(if (value == "A") 50 else 10)
            timeline.add("$value-end")
            okResult(value)
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                toolCallFlow(
                    listOf(
                        ScriptedCall("1", "browser", "{\"value\":\"A\"}"),
                        ScriptedCall("2", "browser", "{\"value\":\"B\"}"),
                    ),
                )
            } else {
                textFlow("done")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(searchTool)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        // 并发：B 在 A 结束前就开始并先结束；结果仍按声明顺序回填。
        assertEquals(listOf("A-start", "B-start", "B-end", "A-end"), timeline)
        assertEquals(listOf(2, 2), seenBatchSizes)
        val r1 = newMessages[3] as ToolResultMessage
        val r2 = newMessages[4] as ToolResultMessage
        assertEquals("browser", r1.toolName)
        assertEquals("A", (r1.content.first() as TextContent).text)
        assertEquals("B", (r2.content.first() as TextContent).text)
    }

    @Test
    fun independentBatchFallsBackToSerialWhenAnyCallIsNotIndependent() = runTest {
        val timeline = mutableListOf<String>()
        var batchContextSeen = false
        // 只要有一条调用不满足独立判定（例如点击 / 快照这类有先后依赖的动作），整批仍按声明顺序串行。
        val searchTool = makeTool(
            "browser",
            executionMode = ToolExecutionMode.SEQUENTIAL,
            independentBatch = { it.toString().contains("\"value\":\"A\"") },
        ) { _, _, _, _ ->
            if (currentCoroutineContext()[IndependentToolBatch] != null) batchContextSeen = true
            timeline.add("start")
            delay(20)
            timeline.add("end")
            okResult("ok")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                toolCallFlow(
                    listOf(
                        ScriptedCall("1", "browser", "{\"value\":\"A\"}"),
                        ScriptedCall("2", "browser", "{\"value\":\"B\"}"),
                    ),
                )
            } else {
                textFlow("done")
            }
        }

        runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(searchTool)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        assertEquals(listOf("start", "end", "start", "end"), timeline)
        assertFalse(batchContextSeen)
    }

    @Test
    fun lengthStopFailsAllToolCallsWithoutExecuting() = runTest {
        var executed = false
        val toolA = makeTool("a") { _, _, _, _ ->
            executed = true
            okResult("A")
        }
        val toolB = makeTool("b") { _, _, _, _ ->
            executed = true
            okResult("B")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                toolCallFlow(
                    listOf(ScriptedCall("1", "a", "{}"), ScriptedCall("2", "b", "{}")),
                    stopReason = StopReason.LENGTH,
                )
            } else {
                textFlow("recovered")
            }
        }

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA, toolB)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        assertFalse(executed)
        val r1 = newMessages[3] as ToolResultMessage
        val r2 = newMessages[4] as ToolResultMessage
        assertTrue(r1.isError)
        assertTrue(r2.isError)
        assertTrue((r1.content.first() as TextContent).text.contains("output token limit"))
        assertEquals("recovered", (newMessages[5] as AssistantMessage).textContent)
    }

    @Test
    fun beforeToolCallCanBlockWithoutExecuting() = runTest {
        var executed = false
        val toolA = makeTool("a") { _, _, _, _ ->
            executed = true
            okResult("A")
        }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) toolCallFlow(listOf(ScriptedCall("1", "a", "{}"))) else textFlow("done")
        }
        val config = AgentLoopConfig(
            model = testModel,
            beforeToolCall = { context, _ ->
                if (context.toolCall.name == "a") BeforeToolCallResult(block = true, reason = "blocked by policy") else null
            },
        )

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA)),
            config = config,
            emit = {},
            streamFn = stream,
        )

        assertFalse(executed)
        val result = newMessages[3] as ToolResultMessage
        assertTrue(result.isError)
        assertEquals("blocked by policy", (result.content.first() as TextContent).text)
    }

    @Test
    fun afterToolCallOverridesContentAndFlags() = runTest {
        val toolA = makeTool("a") { _, _, _, _ -> okResult("raw") }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) toolCallFlow(listOf(ScriptedCall("1", "a", "{}"))) else textFlow("done")
        }
        val config = AgentLoopConfig(
            model = testModel,
            afterToolCall = { _, _ ->
                AfterToolCallResult(content = listOf(TextContent("overridden")), isError = true)
            },
        )

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(toolA)),
            config = config,
            emit = {},
            streamFn = stream,
        )

        val result = newMessages[3] as ToolResultMessage
        assertTrue(result.isError)
        assertEquals("overridden", (result.content.first() as TextContent).text)
    }

    @Test
    fun steeringMessagesAreInjectedBetweenTurns() = runTest {
        val steering = mutableListOf<AgentMessage>()
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                steering.add(UserMessage.ofText("steer!"))
                textFlow("one")
            } else {
                textFlow("two")
            }
        }
        val config = AgentLoopConfig(
            model = testModel,
            getSteeringMessages = {
                val drained = steering.toList()
                steering.clear()
                drained
            },
        )

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = config,
            emit = {},
            streamFn = stream,
        )

        assertEquals(4, newMessages.size)
        assertEquals("one", (newMessages[1] as AssistantMessage).textContent)
        assertEquals("steer!", (newMessages[2] as UserMessage).text)
        assertEquals("two", (newMessages[3] as AssistantMessage).textContent)
        val secondRequestTexts = stream.contexts[1].messages.filterIsInstance<UserMessage>().map { it.text }
        assertEquals(listOf("hi", "steer!"), secondRequestTexts)
    }

    @Test
    fun followUpMessagesContinueAfterAgentWouldStop() = runTest {
        val followUps = mutableListOf<AgentMessage>(UserMessage.ofText("follow up"))
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) textFlow("one") else textFlow("two")
        }
        val config = AgentLoopConfig(
            model = testModel,
            getFollowUpMessages = {
                val drained = followUps.toList()
                followUps.clear()
                drained
            },
        )

        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = config,
            emit = {},
            streamFn = stream,
        )

        assertEquals(4, newMessages.size)
        assertEquals("follow up", (newMessages[2] as UserMessage).text)
        assertEquals("two", (newMessages[3] as AssistantMessage).textContent)
        assertEquals(2, stream.contexts.size)
    }

    @Test
    fun declareToolChangesAnnouncesAddedAndRemovedTools() {
        val toolA = makeTool("a")
        val toolB = makeTool("b")
        val context = AgentContext(
            messages = mutableListOf(SystemMessage(toolsAdded = listOf(toToolDeclaration(toolA)))),
            tools = listOf(toolB),
        )

        val declared = declareToolChanges(context, listOf(userPrompt))

        assertEquals(2, declared.size)
        val system = declared[0] as SystemMessage
        assertEquals(listOf("b"), system.toolsAdded?.map { it.name })
        assertEquals(listOf("a"), system.toolsRemoved?.map { it.name })
        assertEquals("hi", (declared[1] as UserMessage).text)

        // unchanged tool state keeps pending messages untouched
        val unchangedContext = AgentContext(
            messages = mutableListOf(SystemMessage(toolsAdded = listOf(toToolDeclaration(toolA)))),
            tools = listOf(toolA),
        )
        val unchanged = declareToolChanges(unchangedContext, listOf(userPrompt))
        assertEquals(1, unchanged.size)
        assertEquals("hi", (unchanged[0] as UserMessage).text)
    }

    @Test
    fun toolArgumentValidatorCoercesPrimitiveValues() {
        val tool = makeTool(
            "calc",
            parameters = kotlinx.serialization.json.buildJsonObject {
                put("type", kotlinx.serialization.json.JsonPrimitive("object"))
                put(
                    "properties",
                    kotlinx.serialization.json.buildJsonObject {
                        put(
                            "count",
                            kotlinx.serialization.json.buildJsonObject {
                                put("type", kotlinx.serialization.json.JsonPrimitive("integer"))
                            },
                        )
                        put(
                            "verbose",
                            kotlinx.serialization.json.buildJsonObject {
                                put("type", kotlinx.serialization.json.JsonPrimitive("boolean"))
                            },
                        )
                        put(
                            "tags",
                            kotlinx.serialization.json.buildJsonObject {
                                put("type", kotlinx.serialization.json.JsonPrimitive("array"))
                                put(
                                    "items",
                                    kotlinx.serialization.json.buildJsonObject {
                                        put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                                    },
                                )
                            },
                        )
                        put(
                            "note",
                            kotlinx.serialization.json.buildJsonObject {
                                put("type", kotlinx.serialization.json.JsonPrimitive("string"))
                            },
                        )
                    },
                )
                put(
                    "required",
                    kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("count"))
                    },
                )
            },
        )

        val validated = ToolArgumentValidator.validateToolArguments(
            tool,
            ToolCallContent(
                id = "1",
                name = "calc",
                arguments = kotlinx.serialization.json.buildJsonObject {
                    put("count", kotlinx.serialization.json.JsonPrimitive("42"))
                    put("verbose", kotlinx.serialization.json.JsonPrimitive("true"))
                    put("tags", kotlinx.serialization.json.JsonPrimitive("x"))
                    put("note", kotlinx.serialization.json.JsonNull)
                },
            ),
        ) as kotlinx.serialization.json.JsonObject

        assertEquals("42", (validated["count"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse((validated["count"] as kotlinx.serialization.json.JsonPrimitive).isString)
        assertEquals("true", (validated["verbose"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse((validated["verbose"] as kotlinx.serialization.json.JsonPrimitive).isString)
        val tags = validated["tags"] as kotlinx.serialization.json.JsonArray
        assertEquals(1, tags.size)
        assertEquals("x", (tags[0] as kotlinx.serialization.json.JsonPrimitive).content)
        // null in an optional property is dropped
        assertFalse(validated.containsKey("note"))

        // missing required property raises with details
        val failure = runCatching {
            ToolArgumentValidator.validateToolArguments(
                tool,
                ToolCallContent(
                    id = "2",
                    name = "calc",
                    arguments = kotlinx.serialization.json.buildJsonObject {},
                ),
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message!!.contains("count: missing"))

        // argumentsError short-circuits
        val parseFailure = runCatching {
            ToolArgumentValidator.validateToolArguments(
                tool,
                ToolCallContent(
                    id = "3",
                    name = "calc",
                    arguments = kotlinx.serialization.json.JsonObject(emptyMap()),
                    argumentsError = "invalid JSON",
                ),
            )
        }.exceptionOrNull()
        assertTrue(parseFailure is IllegalArgumentException)
        assertTrue(parseFailure!!.message!!.contains("invalid JSON"))
    }

    @Test
    fun resolveToolHandlesToolMissingFromDeclaredListAndNullFallsBackToNotFound() = runTest {
        var hiddenExecuted = 0
        val hidden = makeTool("hidden_only") { _, _, _, _ ->
            hiddenExecuted++
            okResult("hidden ok")
        }
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "hidden_only", "{}")))
                1 -> toolCallFlow(listOf(ScriptedCall("2", "still_missing", "{}")))
                else -> textFlow("done")
            }
        }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = emptyList()),
            config = AgentLoopConfig(
                model = testModel,
                resolveTool = { name -> hidden.takeIf { it.name == name } },
            ),
            emit = {},
            streamFn = stream,
        )
        assertEquals(1, hiddenExecuted)
        val results = newMessages.filterIsInstance<ToolResultMessage>()
        assertEquals(2, results.size)
        assertFalse(results[0].isError)
        assertEquals("hidden ok", (results[0].content.first() as TextContent).text)
        // 解析器返回 null 的名字仍然走原来的 not-found 纠错提示。
        assertTrue(results[1].isError)
        assertTrue((results[1].content.first() as TextContent).text.contains("still_missing not found"))
    }

    @Test
    fun unfinishedStopReplyAutoContinuesWithoutToolCall() = runTest {
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) textFlow("答案是 D.示例选项。点击 D 选项继续：") else textFlow("已为你点击 D。")
        }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(
                model = testModel,
                incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(maxAutoContinues = 2),
            ),
            emit = {},
            streamFn = stream,
        )
        assertEquals(2, stream.contexts.size)
        val assistantReply = newMessages[1] as AssistantMessage
        assertEquals("答案是 D.示例选项。点击 D 选项继续：", assistantReply.textContent)
        // 自动续跑前注入的内部提醒是 user 消息，不显示为聊天气泡，但模型能看到。
        val reminder = newMessages[2] as UserMessage
        assertTrue(reminder.text.contains("did not call any tool"))
        assertEquals("已为你点击 D。", (newMessages[3] as AssistantMessage).textContent)
    }

    @Test
    fun unfinishedStopReplyAutoContinueStopsAtMaxCount() = runTest {
        val stream = RecordingStreamFn { _, _ -> textFlow("点击 D 选项继续：") }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(
                model = testModel,
                incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(maxAutoContinues = 2),
            ),
            emit = {},
            streamFn = stream,
        )
        // 首轮 + 最多 2 次自动续跑：不会无限循环。
        assertEquals(3, stream.contexts.size)
        assertEquals(3, newMessages.count { it is AssistantMessage })
    }

    @Test
    fun announcedActionWithoutToolCallAutoContinues() = runTest {
        // 复现现场：模型只说了「先查查浏览器叫什么名字～」，没有调用任何工具就 stop 了。
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) textFlow("哼～先查查浏览器叫什么名字～") else textFlow("已查到浏览器包名。")
        }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(
                model = testModel,
                incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(maxAutoContinues = 2),
            ),
            emit = {},
            streamFn = stream,
        )
        assertEquals(2, stream.contexts.size)
        val assistantReply = newMessages[1] as AssistantMessage
        assertEquals("哼～先查查浏览器叫什么名字～", assistantReply.textContent)
        // 自动续跑注入的提醒明确要求它直接调用工具动手，而不是继续描述下一步。
        val reminder = newMessages[2] as UserMessage
        assertTrue(reminder.text.contains("did not call any tool"))
        assertEquals("已查到浏览器包名。", (newMessages[3] as AssistantMessage).textContent)
    }

    @Test
    fun announcedActionAutoContinueCanBeDisabled() = runTest {
        val stream = RecordingStreamFn { _, _ -> textFlow("哼～先查查浏览器叫什么名字～") }
        runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(
                model = testModel,
                incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(
                    maxAutoContinues = 2,
                    autoContinueOnActionAnnouncement = false,
                ),
            ),
            emit = {},
            streamFn = stream,
        )
        // 聊天模式等场景关闭「只说不做」续跑后，不额外请求。
        assertEquals(1, stream.contexts.size)
    }

    @Test
    fun normalStopReplyDoesNotAutoContinue() = runTest {
        val stream = RecordingStreamFn { _, _ -> textFlow("好了，已经完成。") }
        runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(
                model = testModel,
                incompleteReplyAutoContinue = IncompleteReplyAutoContinueConfig(maxAutoContinues = 2),
            ),
            emit = {},
            streamFn = stream,
        )
        assertEquals(1, stream.contexts.size)
    }

    @Test
    fun autoContinueDisabledByDefault() = runTest {
        val stream = RecordingStreamFn { _, _ -> textFlow("点击 D 选项继续：") }
        runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )
        assertEquals(1, stream.contexts.size)
    }

    @Test
    fun retryRestartReplacesUnfinishedPartialInContext() = runTest {
        val stream = RecordingStreamFn { _, _ ->
            flow {
                val base = assistantBase()
                emit(AssistantMessageEvent.Start(base))
                emit(AssistantMessageEvent.TextStart(0, base.copy(content = listOf(TextContent("")))))
                emit(AssistantMessageEvent.TextDelta(0, "半截", base.copy(content = listOf(TextContent("半截")))))
                // 模型请求中途失败后自动重试：同一条响应从头重来，再次发出 Start。
                emit(AssistantMessageEvent.Start(base))
                emit(AssistantMessageEvent.TextStart(0, base.copy(content = listOf(TextContent("")))))
                val final = base.copy(content = listOf(TextContent("完整回答")), stopReason = StopReason.STOP)
                emit(AssistantMessageEvent.TextDelta(0, "完整回答", final))
                emit(AssistantMessageEvent.TextEnd(0, "完整回答", final))
                emit(AssistantMessageEvent.Done(StopReason.STOP, final))
            }
        }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )

        val assistants = newMessages.filterIsInstance<AssistantMessage>()
        assertEquals(1, assistants.size)
        assertEquals("完整回答", assistants.single().textContent)
        // 回传给模型的历史上下文里也只留最终这一条助手消息，不会多出上一次的半截输出。
        val sentContext = stream.contexts.last()
        assertEquals(1, sentContext.messages.count { it is AssistantMessage })
        assertEquals("完整回答", (sentContext.messages.last() as AssistantMessage).textContent)
    }
}