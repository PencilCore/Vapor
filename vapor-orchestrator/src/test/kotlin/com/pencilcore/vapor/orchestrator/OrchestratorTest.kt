// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AbortSignal
import com.pencilcore.vapor.core.AgentAbortException
import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.StreamFn
import com.pencilcore.vapor.core.StreamOptions
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.ThinkingLevel
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.TranscriptContext
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.core.getCurrentTools
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchestratorTest {

    @Test
    fun promptBuilderOrdersSectionsByPriorityAndSkipsBlank() {
        val builder = PromptBuilder()
            .section("later", priority = 200) { "Later body" }
            .section("blank", priority = 10) { "  " }
            .section("first", priority = 0, title = "First") { "Do X" }
            .section("first", priority = 0, title = "First") { "Do Y" }

        assertEquals("## First\nDo Y\n\nLater body", builder.build())
        builder.remove("first")
        assertEquals("Later body", builder.build())
    }

    @Test
    fun registryFiltersAndActivatesTools() = runTest {
        val registry = ToolRegistry()
            .register(makeTool("get_time"), group = "device")
            .register(makeTool("web_search", description = "Search the web"), group = "web", exposure = ToolExposure.DEFERRED)
            .register(makeTool("vibrate"), group = "device", exposure = ToolExposure.DEFERRED, enabled = false)

        assertEquals(listOf("get_time"), registry.visibleTools().map { it.name })
        assertEquals(listOf("web_search"), registry.searchDeferred("search").map { it.tool.name })
        assertEquals(listOf("web_search"), registry.searchDeferred("").map { it.tool.name })

        val searchTool = registry.createToolSearchTool()
        val result = searchTool.execute("call1", buildJsonObject { put("query", "search") }, null, null)
        val text = (result.content.first() as TextContent).text
        assertTrue(text.contains("web_search"))
        // 激活回执只给名字和一句话说明，不再重复贴 JSON Schema。
        assertFalse(text.contains("parameters:"))
        assertEquals(listOf("get_time", "web_search"), registry.visibleTools().map { it.name })
        assertFalse(registry.isSensitive("get_time"))

        registry.setGroupEnabled("device", false)
        assertEquals(listOf("web_search"), registry.visibleTools().map { it.name })
    }

    @Test
    fun setExposureMovesToolsBetweenDirectAndDeferredScopes() = runTest {
        val registry = ToolRegistry()
            .register(makeTool("get_time"), group = "time")
            .register(makeTool("browser_drag"), group = "browser", exposure = ToolExposure.DEFERRED)
        val scope = registry.newActivationScope()

        // 默认：常用直接可见，按需工具激活后才可见。
        assertEquals(listOf("get_time"), registry.visibleTools(scope).map { it.name })
        registry.activateDeferred(listOf("browser_drag"), scope)
        assertEquals(listOf("get_time", "browser_drag"), registry.visibleTools(scope).map { it.name })

        // 把按需工具改成常用：无需激活直接可见；改回按需会清掉旧激活。
        assertTrue(registry.setExposure("browser_drag", ToolExposure.DIRECT))
        scope.clear()
        assertEquals(listOf("get_time", "browser_drag"), registry.visibleTools(scope).map { it.name })
        registry.activateDeferred(listOf("get_time"), scope)
        assertTrue(registry.setExposure("get_time", ToolExposure.DEFERRED))
        assertFalse(scope.isActive("get_time"))
        assertTrue(registry.setExposure("browser_drag", ToolExposure.DEFERRED))
        assertEquals(emptyList<String>(), registry.visibleTools(scope).map { it.name })
        assertFalse(registry.setExposure("missing", ToolExposure.DIRECT))
    }

    @Test
    fun skillCatalogParsesFrontMatterAndLoadsBodyOnDemand() = runTest {
        val markdown = """
            ---
            name: daily-brief
            description: Summarize the day in three bullets
            allowed-tools: get_time, web_search
            ---
            # Daily brief
            Use three bullets.
        """.trimIndent()

        val skill = Skill.parseMarkdown(markdown)
        assertEquals("daily-brief", skill.name)
        assertEquals("Summarize the day in three bullets", skill.description)
        assertTrue(skill.body.startsWith("# Daily brief"))
        assertEquals(listOf("get_time", "web_search"), skill.allowedTools)

        val catalog = SkillCatalog(listOf(skill))
        assertTrue(catalog.indexText().contains("daily-brief: Summarize the day"))

        val loadTool = catalog.createLoadTool()
        val loaded = loadTool.execute("c1", buildJsonObject { put("name", "daily-brief") }, null, null)
        assertFalse(loaded.isError)
        assertTrue((loaded.content.first() as TextContent).text.contains("Use three bullets."))

        val missing = loadTool.execute("c2", buildJsonObject { put("name", "nope") }, null, null)
        assertTrue(missing.isError)

        val plain = Skill.parseMarkdown("# Just a body", "plain")
        assertEquals("plain", plain.name)
        assertEquals("", plain.description)
    }

    @Test
    fun orchestratorKeepsSkillsOnDemandAndFindsThemThroughToolSearch() = runTest {
        val registry = ToolRegistry().register(makeTool("get_time"))
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
            skills = SkillCatalog(listOf(Skill("daily-brief", "Summarize the day", "BODY", keywords = listOf("记账")))),
        )

        val agent = orchestrator.createAgent()
        val system = agent.state.messages.first() as SystemMessage
        // 技能按需加载：系统提示不列技能索引（名称 / 描述都不出现），只给「tool_search 找 → load_skill 取正文」的指引。
        assertTrue(system.content.contains("## Skills"))
        assertFalse(system.content.contains("daily-brief"))
        assertFalse(system.content.contains("Summarize the day"))
        assertTrue(system.content.contains("tool_search"))
        assertTrue(system.content.contains("load_skill"))
        val names = system.toolsAdded?.map { it.name } ?: emptyList()
        assertTrue(names.containsAll(listOf("get_time", "load_skill", "tool_search", "subagent")))

        // 同一个 tool_search 按关键词找到技能：只回名称 + 一行简述 + load_skill 指引，不激活任何工具。
        val searchTool = agent.state.tools.first { it.name == "tool_search" }
        val found = searchTool.execute("s1", buildJsonObject { put("query", "记账") }, null, null)
        val foundText = (found.content.first() as TextContent).text
        assertTrue(foundText.contains("- daily-brief: Summarize the day"))
        assertTrue(foundText.contains("load_skill"))
        assertTrue(orchestrator.registry.activeDeferredNames().isEmpty())

        // 关闭 tool_search 时回退为完整索引，模型仍能知道有哪些技能。
        orchestrator.enableToolSearch = false
        orchestrator.refreshSystemPrompt(agent)
        val fallback = (agent.state.messages.first() as SystemMessage).content
        assertTrue(fallback.contains("daily-brief: Summarize the day"))
    }

    @Test
    fun sensitiveToolsRequireApprovalAndDenialIsReportedToModel() = runTest {
        var dangerousRuns = 0
        val registry = ToolRegistry().register(
            makeTool("danger") { _, _, _, _ ->
                dangerousRuns++
                okResult("boom")
            },
            sensitive = true,
        )
        val requests = mutableListOf<ApprovalRequest>()
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { index, _ ->
                if (index == 0) toolCallFlow(listOf(ScriptedCall("1", "danger", "{}"))) else textFlow("done")
            },
            registry = registry,
            approvalGate = { request ->
                requests.add(request)
                false
            },
        ).apply { enableSubagent = false }

        val agent = orchestrator.createAgent()
        agent.prompt("do it")

        assertEquals(1, requests.size)
        assertEquals("danger", requests[0].toolName)
        assertEquals(0, dangerousRuns)
        val result = agent.state.messages.filterIsInstance<ToolResultMessage>().single()
        assertTrue(result.isError)
        assertTrue((result.content.first() as TextContent).text.contains("User denied approval for tool \"danger\""))
        assertEquals("done", (agent.state.messages.last() as AssistantMessage).textContent)

        // Same setup with an approving gate executes the tool.
        val allowing = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { index, _ ->
                if (index == 0) toolCallFlow(listOf(ScriptedCall("1", "danger", "{}"))) else textFlow("done")
            },
            registry = ToolRegistry().register(
                makeTool("danger") { _, _, _, _ ->
                    dangerousRuns++
                    okResult("boom")
                },
                sensitive = true,
            ),
            approvalGate = ApprovalGate.ALLOW_ALL,
        ).apply { enableSubagent = false }
        allowing.createAgent().prompt("do it")
        assertEquals(1, dangerousRuns)
    }

    @Test
    fun systemPromptHasPrinciplesAndStyleAndNoVolatileToolSearchNotice() {
        val registry = ToolRegistry()
            .register(makeTool("get_time"))
            .register(makeTool("roll_dice"), exposure = ToolExposure.DEFERRED)
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
        ).apply { enableSubagent = false }

        val system = orchestrator.createAgent().state.messages.first() as SystemMessage
        assertTrue(system.content.contains("## Principles"))
        assertTrue(system.content.contains("## Style"))
        assertFalse(system.content.contains("Some tools are not loaded yet"))
        assertFalse(system.content.contains("Today is"))
        // tool_search 自身仍在工具列表里，由它的描述承担“还有工具可按需加载”的说明。
        assertTrue(system.toolsAdded?.any { it.name == "tool_search" } == true)
    }

    @Test
    fun toolSearchActivationIsScopedToTheAgentAndPromptStaysStable() = runTest {
        val registry = ToolRegistry()
        registry.register(
            makeTool("weather") { _, _, _, _ -> okResult("sunny") },
            group = "web",
            exposure = ToolExposure.DEFERRED,
        )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "tool_search", """{"query":"weather"}""")))
                else -> textFlow("done")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply { enableSubagent = false }

        val agentA = orchestrator.createAgent()
        val agentB = orchestrator.createAgent()
        val promptBefore = agentA.state.systemPrompt
        assertEquals(promptBefore, agentB.state.systemPrompt)

        agentA.prompt("weather?")

        // A 拿到了新工具；A 的系统提示全文没有因为激活而改变。
        val toolsAfter = getCurrentTools(stream.contexts.last().messages).map { it.name }
        assertTrue(toolsAfter.contains("weather"))
        assertEquals(promptBefore, agentA.state.systemPrompt)

        // B 与注册表的无 scope 视图都不受影响。
        val bTools = agentB.state.messages.first().let { (it as SystemMessage).toolsAdded.orEmpty().map { t -> t.name } }
        assertFalse(bTools.contains("weather"))
        assertFalse(registry.visibleTools().any { it.name == "weather" })
        assertTrue(registry.activeDeferredNames().isEmpty())

        val fresh = orchestrator.createAgent()
        val freshTools = fresh.state.messages.first().let { (it as SystemMessage).toolsAdded.orEmpty().map { t -> t.name } }
        assertFalse(freshTools.contains("weather"))
    }

    @Test
    fun toolSearchActivatesDeferredToolForTheNextTurn() = runTest {
        val registry = ToolRegistry()
        var weatherExecuted = 0
        registry.register(
            makeTool("weather") { _, _, _, _ ->
                weatherExecuted++
                okResult("sunny 22C")
            },
            group = "web",
            exposure = ToolExposure.DEFERRED,
        )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "tool_search", """{"query":"weather"}""")))
                1 -> toolCallFlow(listOf(ScriptedCall("2", "weather", "{}")))
                else -> textFlow("It is sunny.")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply { enableSubagent = false }

        val agent = orchestrator.createAgent()
        val initialSystem = agent.state.messages[0] as SystemMessage
        assertEquals(listOf("tool_search"), initialSystem.toolsAdded?.map { it.name })

        agent.prompt("what's the weather?")

        assertEquals(1, weatherExecuted)
        val thirdRequest = stream.contexts[2]
        val declaredTools = getCurrentTools(thirdRequest.messages).map { it.name }
        assertEquals(listOf("tool_search", "weather"), declaredTools)
        assertTrue(
            thirdRequest.messages.filterIsInstance<SystemMessage>().any { sys ->
                sys.toolsAdded?.any { it.name == "weather" } == true
            },
        )
        assertEquals("It is sunny.", (agent.state.messages.last() as AssistantMessage).textContent)
    }

    @Test
    fun callingDeferredToolByNameDirectlyActivatesItWithoutToolSearchOrNotFound() = runTest {
        val registry = ToolRegistry()
        var weatherExecuted = 0
        registry.register(
            makeTool("weather") { _, _, _, _ ->
                weatherExecuted++
                okResult("sunny 22C")
            },
            group = "web",
            exposure = ToolExposure.DEFERRED,
        )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "weather", "{}")))
                else -> textFlow("It is sunny.")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply { enableSubagent = false }

        val agent = orchestrator.createAgent()
        // 初始未下发 weather，但按需索引里列出了名字。
        assertFalse(agent.state.tools.any { it.name == "weather" })
        assertTrue(agent.state.systemPrompt.contains("weather"))

        agent.prompt("what's the weather?")

        // 第一次点名调用就直接执行成功，工具结果不是 not found 错误。
        assertEquals(1, weatherExecuted)
        val result = agent.state.messages.filterIsInstance<ToolResultMessage>().single()
        assertFalse(result.isError)
        assertTrue((result.content.first() as TextContent).text.contains("sunny"))
        // 激活后下一步请求已带上它的 schema；系统提示保持稳定（按需索引仍列出该工具名，
        // 不因激活改写首条 system，避免前缀缓存失效）。
        assertTrue(getCurrentTools(stream.contexts[1].messages).any { it.name == "weather" })
        assertTrue(orchestrator.visibleToolNames(agent).any { it == "weather" })
        val beforeRefresh = (agent.state.messages.first() as SystemMessage).content
        orchestrator.refreshSystemPrompt(agent)
        val afterRefresh = (agent.state.messages.first() as SystemMessage).content
        assertEquals(beforeRefresh, afterRefresh)
        assertTrue(afterRefresh.contains("\n- web: weather"))
    }

    @Test
    fun activatedDeferredToolStaysCallableOnTheNextUserTurn() = runTest {
        val registry = ToolRegistry()
        var weatherExecuted = 0
        registry.register(
            makeTool("weather") { _, _, _, _ ->
                weatherExecuted++
                okResult("sunny 22C")
            },
            group = "web",
            exposure = ToolExposure.DEFERRED,
        )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "tool_search", """{"query":"weather"}""")))
                1 -> textFlow("weather tool is ready")
                2 -> toolCallFlow(listOf(ScriptedCall("2", "weather", "{}")))
                else -> textFlow("It is sunny again.")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply { enableSubagent = false }

        val agent = orchestrator.createAgent()
        agent.prompt("load the weather tool")
        assertEquals("weather tool is ready", (agent.state.messages.last() as AssistantMessage).textContent)

        // 新一轮用户消息前，ChatViewModel 会调用 refreshSystemPrompt：此时运行时工具表必须带上已激活的延迟工具。
        orchestrator.refreshSystemPrompt(agent)
        assertTrue(agent.state.tools.any { it.name == "weather" })
        agent.prompt("what's the weather now?")

        assertEquals(1, weatherExecuted)
        assertEquals("It is sunny again.", (agent.state.messages.last() as AssistantMessage).textContent)
    }

    @Test
    fun toolSearchMatchesChineseKeywordsAndReportsAlreadyActiveTools() = runTest {
        val registry = ToolRegistry().register(
            makeTool("vapor_read_conversation", description = "Read a stored conversation log."),
            group = "vapor",
            exposure = ToolExposure.DEFERRED,
            keywords = listOf("会话", "历史", "消息", "记录"),
        )
        assertEquals(
            listOf("vapor_read_conversation"),
            registry.searchDeferred("读取会话历史记录").map { it.tool.name },
        )

        val searchTool = registry.createToolSearchTool()
        val first = searchTool.execute("c1", buildJsonObject { put("query", "读取会话历史记录") }, null, null)
        assertTrue((first.content.first() as TextContent).text.contains("vapor_read_conversation"))

        val again = searchTool.execute("c2", buildJsonObject { put("query", "历史 会话 记录") }, null, null)
        val againText = (again.content.first() as TextContent).text
        assertTrue(againText.contains("already active and callable"))
        assertTrue(againText.contains("vapor_read_conversation"))
        assertTrue(againText.contains("do not search again"))
    }

    @Test
    fun subagentRunsInItsOwnContextAndReturnsOnlyFinalText() = runTest {
        val registry = ToolRegistry().register(makeTool("echo"))
        val stream = RecordingStreamFn { index, context ->
            val isSubagentRequest = context.messages.any { it is SystemMessage && it.content.contains("focused sub-agent") }
            when {
                isSubagentRequest -> textFlow("sub result")
                index == 0 -> toolCallFlow(listOf(ScriptedCall("1", "subagent", """{"task":"say hi via sub"}""")))
                else -> textFlow("final answer")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply { maxSubagentTurns = 3 }

        val agent = orchestrator.createAgent()
        agent.prompt("please delegate")

        assertEquals(3, stream.contexts.size)
        assertTrue(
            stream.contexts[1].messages.filterIsInstance<SystemMessage>().any { it.content.contains("focused sub-agent") },
        )
        val subResult = agent.state.messages.filterIsInstance<ToolResultMessage>().single()
        assertEquals("subagent", subResult.toolName)
        assertFalse(subResult.isError)
        assertEquals("sub result", (subResult.content.first() as TextContent).text)
        assertEquals("final answer", (agent.state.messages.last() as AssistantMessage).textContent)

        // The sub-agent's internal prompt must never leak into the parent transcript.
        assertTrue(
            stream.contexts[2].messages.filterIsInstance<UserMessage>().none { it.text.contains("say hi via sub") },
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun abortingParentAbortsRunningSubagent() = runTest {
        var subagentSignal: AbortSignal? = null
        val stream = StreamFn { _, context, options ->
            val isSubagentRequest = context.messages.any { it is SystemMessage && it.content.contains("focused sub-agent") }
            if (isSubagentRequest) {
                flow {
                    subagentSignal = options.signal
                    emit(AssistantMessageEvent.Start(assistantBase()))
                    // 模拟挂起的流式响应：只有收到中止信号才会退出。
                    suspendCancellableCoroutine<Unit> { cont ->
                        options.signal?.onAbort { cont.cancel(AgentAbortException()) }
                    }
                }
            } else {
                toolCallFlow(listOf(ScriptedCall("1", "subagent", """{"task":"hang until aborted"}""")))
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = ToolRegistry().register(makeTool("echo")),
        )
        val agent = orchestrator.createAgent()
        val job = launch { runCatching { agent.prompt("delegate") } }
        runCurrent()

        assertNotNull("sub-agent should have started streaming", subagentSignal)
        assertFalse(subagentSignal!!.isAborted)

        agent.abort()
        job.join()

        // 父级中止必须把中止信号转达给子 Agent，子 Agent 自己的信号也要处于已中止状态。
        assertTrue(subagentSignal!!.isAborted)
    }

    @Test
    fun systemPromptDoesNotAskForProgressNotes() = runTest {
        val stream = RecordingStreamFn { _, _ -> textFlow("hi") }
        val orchestrator = VaporOrchestrator(modelProvider = { testModel }, streamFn = stream)
        val prompt = orchestrator.createAgent().state.systemPrompt
        // 默认核心已改为产品中立（见 CorePromptsTest.genericCoreIsProductNeutral），这里只验证身份段来自 CorePrompts.generic()。
        assertTrue(prompt.startsWith(CorePrompts.generic().identity.substringBefore("\n")))
        assertFalse(prompt.contains("progress line"))
        assertFalse(prompt.contains("Progress notes"))
    }

    @Test
    fun compactorSummarizesOlderMessagesWhenOverBudget() = runTest {
        var summarizedCount = 0
        val compactor = ContextCompactor(
            maxTokens = 40,
            keepRecentMessages = 2,
            summarize = { older, _ ->
                summarizedCount = older.size
                "SUMMARY"
            },
        )
        val messages = listOf(
            SystemMessage(content = "sys"),
            UserMessage.ofText("first question " + "x".repeat(100)),
            AssistantMessage(content = listOf(TextContent("first answer " + "y".repeat(100)))),
            ToolResultMessage(toolCallId = "t1", toolName = "t", content = listOf(TextContent("tool out " + "z".repeat(100)))),
            UserMessage.ofText("recent question"),
            AssistantMessage(content = listOf(TextContent("recent answer"))),
        )

        val compacted = compactor.compact(messages)
        assertEquals(4, compacted.size)
        assertTrue(compacted[0] is SystemMessage)
        val summary = compacted[1] as UserMessage
        assertTrue(summary.text.startsWith("[Summary of earlier conversation]"))
        assertTrue(summary.text.contains("SUMMARY"))
        assertEquals(3, summarizedCount)
        assertEquals("recent question", (compacted[2] as UserMessage).text)
        assertEquals("recent answer", (compacted[3] as AssistantMessage).textContent)

        val small = listOf(SystemMessage(content = "s"), UserMessage.ofText("hi"))
        assertSame(small, compactor.compact(small))
    }

    @Test
    fun compactorReusesCachedSummaryAndOnlySummarizesDeltaIncrementally() = runTest {
        var calls = 0
        val requests = mutableListOf<Pair<Int, String?>>()
        val compactor = ContextCompactor(
            maxTokens = 120,
            keepRecentMessages = 2,
            summarize = { older, previous ->
                calls++
                requests += older.size to previous
                "S$calls"
            },
        )
        val system = SystemMessage(content = "sys")
        val history = ArrayList<AgentMessage>().apply {
            add(system)
            add(UserMessage.ofText("turn1 " + "a".repeat(200)))
            add(AssistantMessage(content = listOf(TextContent("answer1 " + "b".repeat(200)))))
            add(UserMessage.ofText("turn2 " + "c".repeat(60)))
            add(AssistantMessage(content = listOf(TextContent("answer2 " + "d".repeat(60)))))
        }
        val key = Any()
        val first = compactor.compact(history, key)
        assertEquals(1, calls)
        // 第一次是完整摘要：覆盖到最近窗口之前的所有消息（system 之外的 2 条）。
        assertEquals(2, requests[0].first)
        assertNull(requests[0].second)
        assertTrue((first[1] as UserMessage).text.contains("S1"))

        // 同一段对话再请求一次：复用缓存摘要，不再调用模型。
        val second = compactor.compact(history, key)
        assertEquals(1, calls)
        assertEquals(first.size, second.size)
        assertTrue((second[1] as UserMessage).text.contains("S1"))

        // 追加新消息但仍在上限内：继续复用缓存摘要，不调用模型。
        history += AssistantMessage(content = listOf(TextContent("more")))
        history += UserMessage.ofText("turn3")
        val third = compactor.compact(history, key)
        assertEquals(1, calls)
        assertTrue((third[1] as UserMessage).text.contains("S1"))

        // 继续增长到超限：只把窗口外新增的消息 + 已有摘要交给模型做增量合并。
        history += AssistantMessage(content = listOf(TextContent("e".repeat(400))))
        history += UserMessage.ofText("turn4")
        val fourth = compactor.compact(history, key)
        assertEquals(2, calls)
        assertEquals("S1", requests[1].second)
        // 缓存视图超限后按剩余预算收窄最近窗口：turn2 / answer2 / more / turn3 以及超大的 400 字回复都进增量摘要，
        // 只留最后一条 turn4，保证压缩后的视图回到 maxTokens 以内。
        assertEquals(5, requests[1].first)
        assertTrue((fourth[1] as UserMessage).text.contains("S2"))

        // 前缀失配（分支切换 / 编辑重发）：缓存作废，从零重新摘要。
        val branched = listOf(
            system,
            UserMessage.ofText("edited " + "x".repeat(200)),
            AssistantMessage(content = listOf(TextContent("old reply"))),
        ) + history.takeLast(2)
        val fifth = compactor.compact(branched, key)
        assertEquals(3, calls)
        assertNull(requests[2].second)
        assertTrue((fifth[1] as UserMessage).text.contains("S3"))
    }

    @Test
    fun compactorPrunesOldToolResultsButKeepsRecentOnesIntact() = runTest {
        val compactor = ContextCompactor(
            maxTokens = 100000,
            keepRecentMessages = 2,
            summarize = { _, _ -> "S" },
        )
        fun toolResult(text: String, withImage: Boolean = false): ToolResultMessage = ToolResultMessage(
            toolCallId = "t",
            toolName = "browser",
            content = buildList {
                add(TextContent(text))
                if (withImage) add(com.pencilcore.vapor.core.ImageContent("AA==", "image/png"))
            },
        )
        val messages = listOf(
            SystemMessage(content = "sys"),
            UserMessage.ofText("hi"),
            AssistantMessage(content = listOf(TextContent("calling"))),
            toolResult("OLD1 " + "a".repeat(500), withImage = true),
            AssistantMessage(content = listOf(TextContent("calling again"))),
            toolResult("OLD2 " + "b".repeat(500)),
            AssistantMessage(content = listOf(TextContent("calling last"))),
            toolResult("NEW " + "c".repeat(500)),
        )
        val pruned = compactor.compact(messages)
        assertEquals(messages.size, pruned.size)
        val firstTool = pruned[3] as ToolResultMessage
        val firstText = firstTool.content.filterIsInstance<TextContent>().joinToString("") { it.text }
        assertTrue(firstText.startsWith("OLD1"))
        assertTrue(firstText.contains("Earlier tool output omitted"))
        assertFalse(firstText.contains("a".repeat(300)))
        // 旧工具结果的截图也要省略（provider 本来就只发最近两张工具截图，留着只会虚增 token 估算）。
        assertEquals(0, firstTool.content.count { it is com.pencilcore.vapor.core.ImageContent })
        assertTrue(firstText.contains("Earlier tool screenshots omitted"))
        val secondTool = pruned[5] as ToolResultMessage
        assertEquals("OLD2 " + "b".repeat(500), (secondTool.content.first() as TextContent).text)
        // 最近一条工具结果保持原样（包括图片）。
        val newest = pruned[7] as ToolResultMessage
        assertEquals("NEW " + "c".repeat(500), (newest.content.first() as TextContent).text)
    }

    @Test
    fun compactorBatchesAndSticksToolResultPruningForPromptCacheStability() = runTest {
        val compactor = ContextCompactor(
            maxTokens = 100000,
            keepRecentMessages = 8,
            summarize = { _, _ -> "S" },
            keepRecentToolResults = 2,
            keepRecentTokenBudget = 0,
        )
        val key = Any()
        fun toolText(message: AgentMessage): String =
            (message as ToolResultMessage).content.filterIsInstance<TextContent>().joinToString("") { it.text }
        fun history(n: Int): List<AgentMessage> = buildList {
            add(SystemMessage(content = "sys"))
            add(UserMessage.ofText("hi"))
            for (i in 1..n) {
                add(AssistantMessage(content = listOf(TextContent("calling $i"))))
                add(ToolResultMessage(toolCallId = "t$i", toolName = "display", content = listOf(TextContent("T$i " + "x".repeat(400)))))
            }
        }
        // 5 条工具结果（keep 2 + slack 3）以内不裁剪，避免每步滑一刀。
        val five = compactor.compact(history(5), key)
        assertFalse(toolText(five[3]).contains("Earlier tool output omitted"))

        // 第 6 条时一次性把前 4 条裁掉，保留最近 2 条全文。
        val six = compactor.compact(history(6), key)
        for (i in 1..4) assertTrue(toolText(six[3 + (i - 1) * 2]).contains("Earlier tool output omitted"))
        assertFalse(toolText(six[11]).contains("Earlier tool output omitted")) // t5
        assertFalse(toolText(six[13]).contains("Earlier tool output omitted")) // t6

        // 之后每条新结果不再改旧消息：t1..t4 保持裁剪，t5 仍然完整；直到攒够下一批（第 10 条）才裁 t5..t8。
        val seven = compactor.compact(history(7), key)
        assertEquals(toolText(six[3]), toolText(seven[3]))
        assertEquals(toolText(five[11]), toolText(seven[11])) // t5 视图不变
        val nine = compactor.compact(history(9), key)
        assertFalse(toolText(nine[11]).contains("Earlier tool output omitted")) // t5 仍完整
        val ten = compactor.compact(history(10), key)
        assertTrue(toolText(ten[11]).contains("Earlier tool output omitted")) // 第 10 条才把 t5..t8 一起裁掉
        assertFalse(toolText(ten[19]).contains("Earlier tool output omitted")) // t9
        assertFalse(toolText(ten[21]).contains("Earlier tool output omitted")) // t10
    }

    @Test
    fun compactorKeepsDisplayReceiptsAndNeverPrunesGoalResults() = runTest {
        val compactor = ContextCompactor(
            maxTokens = 100000,
            keepRecentMessages = 8,
            summarize = { _, _ -> "S" },
            keepRecentToolResults = 2,
            keepRecentTokenBudget = 0,
        )
        val displayText = buildString {
            append("vd-1005 界面树：每行=缩进「文字」[标记]<类型>(x,y)提示「输入框提示」；标记 点 输 滚 勾 未 选 焦 禁。\n")
            append("每行=缩进「文字」[标记]<类型>(x,y)提示「输入框提示」；行格式与 display(action=\"ui\") 相同。\n")
            append("已点击 (500,312)\n")
            append("[自动检查] 界面已变化：界面新增「处理结果」。\n")
            append("[动作后界面树] vd-1005 界面树\n")
            repeat(40) { append("「列表项$it」[点](100,${100 + it * 10})\n") }
        }
        val goalText = "[goal] objective=五份作业 progress=12/100 " + "g".repeat(700)
        fun toolResult(id: String, name: String, text: String) = ToolResultMessage(
            toolCallId = id, toolName = name, content = listOf(TextContent(text)),
        )
        fun textOf(message: AgentMessage): String =
            (message as ToolResultMessage).content.filterIsInstance<TextContent>().joinToString("") { it.text }
        val messages = buildList {
            add(SystemMessage(content = "sys"))
            add(UserMessage.ofText("hi"))
            add(AssistantMessage(content = listOf(TextContent("goal"))))
            add(toolResult("g", "update_goal", goalText))
            for (i in 1..6) {
                add(AssistantMessage(content = listOf(TextContent("calling $i"))))
                add(toolResult("t$i", "display", displayText))
            }
        }
        val pruned = compactor.compact(messages)
        // Goal / 进度类工具结果永不裁剪。
        assertEquals(goalText, textOf(pruned[3]))
        // display 旧结果不能只剩图例：保留动作/自动检查结论与可见文字摘要。
        val firstDisplay = textOf(pruned[5])
        assertTrue(firstDisplay.contains("[旧工具回执·display]"))
        assertTrue(firstDisplay.contains("已点击 (500,312)"))
        assertTrue(firstDisplay.contains("[自动检查]"))
        assertTrue(firstDisplay.contains("可见文字"))
        assertTrue(firstDisplay.contains("Earlier tool output omitted"))
        assertFalse(firstDisplay.startsWith("vd-1005 界面树：每行=缩进"))
    }

    @Test
    fun compactorNeverStartsWithOrphanToolResult() = runTest {
        val compactor = ContextCompactor(
            maxTokens = 120,
            keepRecentMessages = 1, // 原始窗口起点会落在最后 1 条（ToolResult）上
            summarize = { _, _ -> "SUM" },
            keepRecentTokenBudget = 0,
        )
        val messages = listOf(
            SystemMessage(content = "sys"),
            UserMessage.ofText("u " + "a".repeat(200)),
            AssistantMessage(content = listOf(TextContent("a " + "b".repeat(200)))),
            AssistantMessage(
                content = listOf(
                    TextContent("calling"),
                    com.pencilcore.vapor.core.ToolCallContent(id = "t1", name = "display", arguments = kotlinx.serialization.json.JsonObject(emptyMap())),
                ),
            ),
            ToolResultMessage(toolCallId = "t1", toolName = "display", content = listOf(TextContent("result " + "c".repeat(200)))),
        )
        val compacted = compactor.compact(messages)
        val summary = compacted[1] as UserMessage
        assertTrue(summary.text.contains("SUM"))
        // 最近窗口不能以孤立的 ToolResultMessage 开头：发起调用的 assistant 必须一起保留。
        assertTrue(compacted[2] is AssistantMessage)
        assertTrue((compacted[2] as AssistantMessage).toolCalls.isNotEmpty())
        assertTrue(compacted[3] is ToolResultMessage)
    }

    @Test
    fun manualSplitUsesSameRecentWindowRulesAsAutoCompaction() {
        val compactor = ContextCompactor(
            maxTokens = 300,
            keepRecentMessages = 8,
            summarize = { _, _ -> "SUM" },
            keepRecentTokenBudget = 150,
        )
        fun big(label: String) = label + "x".repeat(600)
        val conversation = listOf(
            UserMessage.ofText(big("u1")),
            AssistantMessage(content = listOf(TextContent(big("a1")))),
            UserMessage.ofText(big("u2")),
            AssistantMessage(content = listOf(TextContent(big("a2")))),
        )
        val (older, recent) = compactor.splitForManualCompaction(conversation)
        // 与 compactorShrinksRecentWindowToTokenBudget 一致：最近窗口只保留最后 1 条。
        assertEquals(3, older.size)
        assertEquals(listOf(conversation.last()), recent)
    }

    @Test
    fun manualSplitStillCompressesWhenContextIsShort() {
        val compactor = ContextCompactor(
            maxTokens = 100_000,
            keepRecentMessages = 8,
            summarize = { _, _ -> "SUM" },
            keepRecentTokenBudget = 100_000,
        )
        val conversation = listOf(
            UserMessage.ofText("u1"),
            AssistantMessage(content = listOf(TextContent("a1"))),
            UserMessage.ofText("u2"),
            AssistantMessage(content = listOf(TextContent("a2"))),
        )
        val (older, recent) = compactor.splitForManualCompaction(conversation)
        // 上下文很短、常规窗口切不出旧消息时，用户主动压缩照常执行：只保留最后 1 条，其余拿去摘要。
        assertEquals(conversation.dropLast(1), older)
        assertEquals(listOf(conversation.last()), recent)

        // 最后一条是工具结果时，连同发起调用的 assistant 一起保留，不产生孤立 ToolResult。
        val withTool = listOf(
            UserMessage.ofText("u"),
            AssistantMessage(
                content = listOf(
                    TextContent("call"),
                    com.pencilcore.vapor.core.ToolCallContent(id = "t1", name = "display", arguments = kotlinx.serialization.json.JsonObject(emptyMap())),
                ),
            ),
            ToolResultMessage(toolCallId = "t1", toolName = "display", content = listOf(TextContent("result"))),
        )
        val (toolOlder, toolRecent) = compactor.splitForManualCompaction(withTool)
        assertEquals(listOf(withTool[0]), toolOlder)
        assertEquals(listOf(withTool[1], withTool[2]), toolRecent)

        // 只有 1 条消息时没有可压缩的旧内容。
        assertEquals(emptyList<AgentMessage>() to conversation.take(1), compactor.splitForManualCompaction(conversation.take(1)))
    }

    @Test
    fun summaryTranscriptKeepsNewestMessagesWhenBudgetIsTight() {
        val messages = listOf(
            UserMessage.ofText("OLDEST " + "x".repeat(100)),
            AssistantMessage(content = listOf(TextContent("MIDDLE " + "y".repeat(100)))),
            UserMessage.ofText("NEWEST " + "z".repeat(100)),
        )
        val transcript = ContextCompactor.buildSummaryTranscript(messages, maxChars = 180)
        assertTrue(transcript.contains("NEWEST"))
        assertFalse(transcript.contains("OLDEST"))
        assertTrue(transcript.contains("earlier messages omitted"))

        // 已有摘要截断保留首尾，不再只留开头把「未完成 / 关键事实」切掉。
        val longSummary = "HEAD " + "m".repeat(500) + " TAIL"
        val clipped = ContextCompactor.clipMiddle(longSummary, maxChars = 100)
        assertTrue(clipped.startsWith("HEAD"))
        assertTrue(clipped.endsWith("TAIL"))
        assertTrue(clipped.contains("omitted in the middle"))
    }

    @Test
    fun adoptedSummaryIsReusedByAutoCompactionWithoutResummarizing() = runTest {
        var calls = 0
        val compactor = ContextCompactor(
            maxTokens = 120,
            keepRecentMessages = 2,
            summarize = { _, _ ->
                calls++
                "S$calls"
            },
            keepRecentTokenBudget = 0,
        )
        val key = Any()
        val summaryMessage = UserMessage(content = listOf(TextContent(ContextCompactor.SUMMARY_PREFIX + "\nMANUAL")))
        val recent = listOf(
            UserMessage.ofText("recent question " + "x".repeat(80)),
            AssistantMessage(content = listOf(TextContent("recent answer " + "y".repeat(80)))),
        )
        compactor.adoptSummary(key, listOf(summaryMessage), "MANUAL")
        val history = mutableListOf<AgentMessage>(SystemMessage(content = "sys"), summaryMessage)
        history += recent
        // 预算内：直接复用手动摘要，不调用模型。
        val compacted = compactor.compact(history, key)
        assertEquals(0, calls)
        assertTrue((compacted[1] as UserMessage).text.contains("MANUAL"))
        assertEquals(4, compacted.size)
        // 继续增长到超限：只做一次增量摘要。
        history += AssistantMessage(content = listOf(TextContent("extra " + "z".repeat(400))))
        history += UserMessage.ofText("last")
        val grown = compactor.compact(history, key)
        assertEquals(1, calls)
        assertTrue((grown[1] as UserMessage).text.contains("S1"))
    }

    @Test
    fun tokenEstimateIgnoresThinkingThatIsNeverSentBack() {
        val plain = AssistantMessage(content = listOf(TextContent("hi")))
        val withThinking = AssistantMessage(
            content = listOf(
                com.pencilcore.vapor.core.ThinkingContent("t".repeat(4000)),
                TextContent("hi"),
            ),
        )
        assertEquals(
            ContextCompactor.estimateMessageTokens(plain),
            ContextCompactor.estimateMessageTokens(withThinking),
        )
    }

    @Test
    fun textTokenEstimateCountsCjkCharsAsWholeTokens() {
        // ASCII 4 字 1 token；CJK 1 字 1 token（旧实现一律 /4，中文被低估约 4 倍）。
        assertEquals(1, ContextCompactor.estimateTextTokens("abcd"))
        assertEquals(4, ContextCompactor.estimateTextTokens("你好世界"))
        assertEquals(3, ContextCompactor.estimateTextTokens("你好abcd"))
        assertEquals(0, ContextCompactor.estimateTextTokens(""))
    }

    @Test
    fun imageBlocksUseRealisticTokenEstimate() {
        val textOnly = ToolResultMessage(
            toolCallId = "t",
            toolName = "display",
            content = listOf(TextContent("shot")),
        )
        val withImage = textOnly.copy(
            content = listOf(TextContent("shot"), com.pencilcore.vapor.core.ImageContent("AA==", "image/jpeg")),
        )
        assertEquals(
            ContextCompactor.IMAGE_BLOCK_TOKENS,
            ContextCompactor.estimateMessageTokens(withImage) - ContextCompactor.estimateMessageTokens(textOnly),
        )
    }

    @Test
    fun compactorShrinksRecentWindowToTokenBudget() = runTest {
        var summarizedCount = 0
        val compactor = ContextCompactor(
            maxTokens = 300,
            keepRecentMessages = 8,
            summarize = { older, _ ->
                summarizedCount = older.size
                "SUM"
            },
            keepRecentTokenBudget = 150,
        )
        fun big(label: String) = label + "x".repeat(600) // 一条约 156 token
        val messages = listOf(
            SystemMessage(content = "sys"),
            UserMessage.ofText(big("u1")),
            AssistantMessage(content = listOf(TextContent(big("a1")))),
            UserMessage.ofText(big("u2")),
            AssistantMessage(content = listOf(TextContent(big("a2")))),
        )
        val compacted = compactor.compact(messages)
        // 条数上限是 8，但最近窗口预算只有 150：只保留最后 1 条（它本身已超预算），其余 3 条进摘要。
        assertEquals(3, summarizedCount)
        assertEquals(3, compacted.size)
        assertTrue((compacted[1] as UserMessage).text.contains("SUM"))
        assertEquals(messages[4], compacted[2])
    }

    @Test
    fun compactorKeepsCachedSummaryWhenCoveredToolResultGetsPruned() = runTest {
        var calls = 0
        val compactor = ContextCompactor(
            maxTokens = 200,
            keepRecentMessages = 2,
            summarize = { _, _ ->
                calls++
                "S$calls"
            },
            keepRecentToolResults = 1,
            keepRecentTokenBudget = 0,
        )
        val system = SystemMessage(content = "sys")
        val history = mutableListOf<AgentMessage>(
            system,
            UserMessage.ofText("turn1 " + "a".repeat(400)),
            AssistantMessage(content = listOf(TextContent("answer1 " + "b".repeat(400)))),
            ToolResultMessage(
                toolCallId = "t1",
                toolName = "read_file",
                content = listOf(TextContent("tree " + "z".repeat(600))),
            ),
            UserMessage.ofText("recent"),
            AssistantMessage(content = listOf(TextContent("ok"))),
        )
        val key = Any()
        val first = compactor.compact(history, key)
        assertEquals(1, calls)
        assertTrue((first[1] as UserMessage).text.contains("S1"))

        // 追加新工具结果后，被摘要覆盖的旧工具结果会被 pruneOldToolResults 截短：
        // 这不算前缀变化，缓存摘要继续复用，不重新摘要整段历史。
        history += AssistantMessage(content = listOf(TextContent("calling again")))
        history += ToolResultMessage(toolCallId = "t2", toolName = "read_file", content = listOf(TextContent("tiny")))
        val second = compactor.compact(history, key)
        assertEquals(1, calls)
        assertTrue((second[1] as UserMessage).text.contains("S1"))
    }

    @Test
    fun retryingStreamFnRetriesErrorsBeforeAnyVisibleOutput() = runTest {
        var calls = 0
        val delegate = StreamFn { model, _, _ ->
            calls++
            if (calls <= 2) {
                flow {
                    emit(
                        AssistantMessageEvent.Error(
                            com.pencilcore.vapor.core.StopReason.ERROR,
                            AssistantMessage(
                                content = emptyList(),
                                api = model.api,
                                provider = model.provider,
                                model = model.id,
                                stopReason = com.pencilcore.vapor.core.StopReason.ERROR,
                                errorMessage = "HTTP 503 busy",
                            ),
                        ),
                    )
                }
            } else {
                textFlow("ok")
            }
        }
        val retrying = RetryingStreamFn(delegate, RetryPolicy(maxAttempts = 3, retryDelayMs = 10))
        val events = retrying.stream(
            testModel,
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(),
        ).toList()

        assertEquals(3, calls)
        assertTrue(events.first() is AssistantMessageEvent.Start)
        assertEquals("ok", (events.last() as AssistantMessageEvent.Done).message.textContent)
        assertTrue(events.none { it is AssistantMessageEvent.Error })
    }

    @Test
    fun retryingStreamFnGivesUpAfterMaxAttemptsAndRetriesAnyFailure() = runTest {
        var calls = 0
        val always503 = StreamFn { model, _, _ ->
            calls++
            flow {
                emit(
                    AssistantMessageEvent.Error(
                        com.pencilcore.vapor.core.StopReason.ERROR,
                        AssistantMessage(
                            content = emptyList(),
                            api = model.api,
                            provider = model.provider,
                            model = model.id,
                            stopReason = com.pencilcore.vapor.core.StopReason.ERROR,
                            errorMessage = "HTTP 503 busy",
                        ),
                    ),
                )
            }
        }
        val exhausted = RetryingStreamFn(always503, RetryPolicy(maxAttempts = 2, retryDelayMs = 5))
            .stream(testModel, TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions())
            .toList()
        assertEquals(2, calls)
        assertTrue(exhausted.single() is AssistantMessageEvent.Error)

        var authCalls = 0
        val always401 = StreamFn { model, _, _ ->
            authCalls++
            flow {
                emit(
                    AssistantMessageEvent.Error(
                        com.pencilcore.vapor.core.StopReason.ERROR,
                        AssistantMessage(
                            content = emptyList(),
                            api = model.api,
                            provider = model.provider,
                            model = model.id,
                            stopReason = com.pencilcore.vapor.core.StopReason.ERROR,
                            errorMessage = "HTTP 401: bad key",
                        ),
                    ),
                )
            }
        }
        val failed = RetryingStreamFn(always401, RetryPolicy(maxAttempts = 3, retryDelayMs = 5))
            .stream(testModel, TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions())
            .toList()
        // 401（Key 无效）是确定性错误：重试也不会变，只请求一次就把原始错误透传出去。
        assertEquals(1, authCalls)
        assertTrue(failed.single() is AssistantMessageEvent.Error)
    }

    @Test
    fun retryingStreamFnRestartsAfterMidStreamFailureAndRetriesDoneError() = runTest {
        var calls = 0
        val delegate = StreamFn { model, _, _ ->
            calls++
            when (calls) {
                1 -> flow {
                    val base = assistantBase(model)
                    emit(AssistantMessageEvent.Start(base))
                    emit(AssistantMessageEvent.TextStart(0, base.copy(content = listOf(TextContent("")))))
                    val partial = base.copy(
                        content = listOf(TextContent("半截")),
                        stopReason = com.pencilcore.vapor.core.StopReason.ERROR,
                    )
                    emit(AssistantMessageEvent.TextDelta(0, "半截", partial))
                    emit(
                        AssistantMessageEvent.Error(
                            com.pencilcore.vapor.core.StopReason.ERROR,
                            partial.copy(errorMessage = "响应流在完成前中断（未收到结束标记）"),
                        ),
                    )
                }
                // 第二次把失败包在 Done(stopReason=ERROR) 里（如内容拦截）：同样按失败继续重试。
                2 -> flow {
                    val base = assistantBase(model)
                    emit(AssistantMessageEvent.Start(base))
                    emit(
                        AssistantMessageEvent.Done(
                            com.pencilcore.vapor.core.StopReason.ERROR,
                            base.copy(
                                content = listOf(TextContent("被拦截")),
                                stopReason = com.pencilcore.vapor.core.StopReason.ERROR,
                                errorMessage = "content filter",
                            ),
                        ),
                    )
                }
                else -> textFlow("完整回答", model)
            }
        }
        val retrying = RetryingStreamFn(delegate, RetryPolicy(maxAttempts = 4, retryDelayMs = 1))
        val events = retrying.stream(
            testModel,
            TranscriptContext(listOf(UserMessage.ofText("hi"))),
            StreamOptions(),
        ).toList()

        assertEquals(3, calls)
        // 每次重试都从头再来：共发出 3 个 Start，最终 Done 是完整回答，没有把失败事件透传出去。
        assertEquals(3, events.count { it is AssistantMessageEvent.Start })
        assertEquals("完整回答", (events.last() as AssistantMessageEvent.Done).message.textContent)
        assertTrue(events.none { it is AssistantMessageEvent.Error })
    }

    @Test
    fun retryingStreamFnDoesNotRetryAbortedRequests() = runTest {
        var calls = 0
        val aborted = StreamFn { model, _, _ ->
            calls++
            flow {
                emit(
                    AssistantMessageEvent.Error(
                        com.pencilcore.vapor.core.StopReason.ABORTED,
                        assistantBase(model).copy(
                            stopReason = com.pencilcore.vapor.core.StopReason.ABORTED,
                            errorMessage = "Request was aborted",
                        ),
                    ),
                )
            }
        }
        val events = RetryingStreamFn(aborted, RetryPolicy(maxAttempts = 3, retryDelayMs = 1))
            .stream(testModel, TranscriptContext(listOf(UserMessage.ofText("hi"))), StreamOptions())
            .toList()

        assertEquals(1, calls)
        assertTrue(events.single() is AssistantMessageEvent.Error)
    }

    @Test
    fun promptSectionsGatedOnToolsOnlyAppearWhenTheToolIsVisible() = runTest {
        val builder = PromptBuilder()
            .section("always", priority = 0) { "Always here" }
            .section("browser", priority = 10, title = "Browser", requiresTools = listOf("browser_")) { "Browser guide" }
            .section("terminal", priority = 20, title = "Terminal", requiresTools = listOf("terminal")) { "Terminal guide" }

        val none = builder.build(emptySet())
        assertTrue(none.contains("Always here"))
        assertFalse(none.contains("Browser guide"))
        assertFalse(none.contains("Terminal guide"))

        val browser = builder.build(setOf("browser_open", "get_time"))
        assertTrue(browser.contains("Browser guide"))
        assertFalse(browser.contains("Terminal guide"))

        // null 表示不过滤（编排页作者预览用）。
        assertTrue(builder.build(null).contains("Terminal guide"))
    }

    @Test
    fun resolveSystemPromptIsSingleSourceForSectionsAndPreview() = runTest {
        val registry = ToolRegistry()
            .register(makeTool("browser_open"), group = "browser", exposure = ToolExposure.DEFERRED)
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
        ).apply {
            enableSubagent = false
            promptBuilder.section("builtin_browser", priority = 22, title = "Browser", requiresTools = listOf("browser_")) { "Browser guide" }
            promptBuilder.section("terminal_guide", priority = 23, title = "Terminal", requiresTools = listOf("terminal")) { "Terminal guide" }
            promptBuilder.section("blank", priority = 24) { "  " }
        }

        val resolved = orchestrator.resolveSystemPrompt(personaPrompt = "PERSONA TEXT")
        val ids = resolved.sections.map { it.id }
        // 参与拼装的分段就是预览里实际出现的段，顺序与文本一致。
        assertTrue("builtin_browser" in ids)
        assertTrue("persona" in ids)
        assertFalse("terminal_guide" in ids)
        assertFalse("blank" in ids)
        assertEquals(orchestrator.previewSystemPrompt(personaPrompt = "PERSONA TEXT"), resolved.text)
        var cursor = -1
        resolved.sections.forEach { section ->
            val marker = if (section.title.isNullOrBlank()) section.content else "## ${section.title}\n${section.content}"
            val at = resolved.text.indexOf(marker, cursor + 1)
            assertTrue("section ${section.id} should appear in order in preview", at > cursor)
            cursor = at
        }
        // 没参与的分段单独给出原因，不再混在分段列表里让人误以为会下发。
        val skipped = resolved.skipped.associateBy { it.id }
        assertEquals("需要工具：terminal", skipped.getValue("terminal_guide").reason)
        assertEquals("空段", skipped.getValue("blank").reason)
        assertFalse(resolved.skipped.any { it.id == "builtin_browser" })
    }

    @Test
    fun resolveSystemPromptMarksSectionsSkippedWhenTaskToolsAreOff() = runTest {
        val registry = ToolRegistry()
            .register(makeTool("browser_open"), group = "browser")
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
        ).apply {
            enableSubagent = false
            modeToolsEnabled = { chatOnly -> chatOnly }
            promptBuilder.section("web_guide", priority = 45, title = "Web", requiresTools = listOf("browser_")) { "Web guide" }
        }

        val resolved = orchestrator.resolveSystemPrompt()
        val ids = resolved.sections.map { it.id }
        assertTrue("tools_disabled" in ids)
        assertFalse("web_guide" in ids)
        assertFalse("skills" in ids)
        assertTrue(resolved.skipped.first { it.id == "web_guide" }.reason.contains("工具能力关闭"))
        assertEquals(orchestrator.previewSystemPrompt(), resolved.text)
    }

    @Test
    fun gatedPromptSectionJoinsAfterActivationAndRefresh() = runTest {
        val registry = ToolRegistry()
            .register(makeTool("browser_open"), group = "browser", exposure = ToolExposure.DEFERRED)
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "tool_search", """{"query":"browser_open"}""")))
                else -> textFlow("done")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply {
            enableSubagent = false
            promptBuilder.section("builtin_browser", priority = 22, requiresTools = listOf("browser_")) { "Browser guide" }
        }

        val agent = orchestrator.createAgent()
        val promptBefore = agent.state.systemPrompt
        // 分段门槛按「所有已启用工具」判断：不因尚未激活/召回而变化，系统提示全程稳定。
        assertTrue(promptBefore.contains("Browser guide"))
        assertTrue(promptBefore.contains("browser_open"))

        agent.prompt("open a page")
        orchestrator.refreshSystemPrompt(agent)

        val system = agent.state.messages.first() as SystemMessage
        assertTrue(system.content.contains("Browser guide"))
        assertEquals(promptBefore, system.content)
        assertTrue(system.content.contains("## Tools on demand"))
    }

    @Test
    fun idleActivationExpiresAfterTtlTurns() = runTest {
        val registry = ToolRegistry().register(
            makeTool("weather") { _, _, _, _ -> okResult("sunny") },
            group = "web",
            exposure = ToolExposure.DEFERRED,
        )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "tool_search", """{"query":"weather"}""")))
                else -> textFlow("ready")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply {
            enableSubagent = false
            deferredActivationTtlTurns = 2
        }

        val agent = orchestrator.createAgent()
        agent.prompt("enable weather")
        // 新一轮用户消息：闲置 1 轮（未超过阈值），仍保持可用。
        orchestrator.beginUserTurn(agent)
        orchestrator.refreshSystemPrompt(agent)
        assertTrue(agent.state.tools.any { it.name == "weather" })
        // 闲置 2 轮：仍不超过阈值 2。
        orchestrator.beginUserTurn(agent)
        orchestrator.refreshSystemPrompt(agent)
        assertTrue(agent.state.tools.any { it.name == "weather" })

        // 再闲置一轮（第 3 轮）超过阈值，被回收并回到按需索引。
        orchestrator.beginUserTurn(agent)
        orchestrator.refreshSystemPrompt(agent)
        assertFalse(agent.state.tools.any { it.name == "weather" })
        val system = agent.state.messages.first() as SystemMessage
        assertTrue(system.content.contains("weather"))
    }

    @Test
    fun activationScopeTracksUseAndExpiry() {
        val registry = ToolRegistry()
        val scope = registry.newActivationScope()
        registry.register(makeTool("a"), exposure = ToolExposure.DEFERRED)
        registry.register(makeTool("b"), exposure = ToolExposure.DEFERRED)
        registry.activateDeferred(listOf("a", "b"), scope)

        assertTrue(scope.advanceTurn(2).isEmpty()) // turn 1: both fresh
        scope.markUsed(listOf("a")) // a used during turn 1
        assertTrue(scope.advanceTurn(2).isEmpty()) // turn 2: a idle 1, b idle 2
        assertEquals(listOf("b"), scope.advanceTurn(2)) // turn 3: b idle 3 > 2, a idle 2
        assertTrue(scope.isActive("a"))
        assertFalse(scope.isActive("b"))

        // ttl <= 0 表示不回收。
        scope.markActive("b")
        assertTrue(scope.advanceTurn(0).isEmpty())
        assertTrue(scope.isActive("a") && scope.isActive("b"))
    }

    @Test
    fun thinkingLevelChangeDuringRunAppliesToNextRequest() = runTest {
        var level = ThinkingLevel.OFF
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) {
                // 模拟模型还在工具循环中时，用户把思考强度从「关」改成「高」。
                level = ThinkingLevel.HIGH
                toolCallFlow(listOf(ScriptedCall("1", "echo", "{}")))
            } else {
                textFlow("done")
            }
        }
        val registry = ToolRegistry()
        registry.register(makeTool("echo") { _, _, _, _ -> okResult("ok") }, group = "demo", exposure = ToolExposure.DIRECT)
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            thinkingLevelProvider = { level },
            streamFn = stream,
            registry = registry,
        ).apply {
            enableSubagent = false
            enableToolSearch = false
        }

        val agent = orchestrator.createAgent()
        agent.state.thinkingLevel = ThinkingLevel.OFF
        agent.prompt("go")

        assertEquals(2, stream.optionsList.size)
        assertEquals(ThinkingLevel.OFF, stream.optionsList[0].reasoning)
        assertEquals(ThinkingLevel.HIGH, stream.optionsList[1].reasoning)
    }
}