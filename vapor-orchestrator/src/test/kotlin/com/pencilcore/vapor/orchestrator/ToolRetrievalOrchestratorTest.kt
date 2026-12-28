// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.getCurrentTools
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRetrievalOrchestratorTest {

    private class FakeEmbedder : ToolEmbedder {
        var calls = 0
        override suspend fun embed(texts: List<String>): List<FloatArray> = texts.map { text ->
            val lower = text.lowercase()
            floatArrayOf(
                if (lower.contains("闹钟") || lower.contains("alarm")) 1f else 0f,
                if (lower.contains("剪贴板") || lower.contains("clipboard") || lower.contains("复制")) 1f else 0f,
                if (lower.contains("天气") || lower.contains("weather")) 1f else 0f,
                0f,
                if (lower.contains("浏览器") || lower.contains("browser") || lower.contains("网页")) 1f else 0f,
            )
        }.also { calls += 1 }
    }

    private fun registry(): ToolRegistry = ToolRegistry()
        .register(makeTool("get_time", "Return current time"), group = "time", keywords = listOf("现在几点", "时间", "日期"))
        .register(makeTool("ask_question", "Ask the user a clarifying question"), group = "interaction")
        .register(
            makeTool("alarm_set", "Set an alarm clock"),
            group = "device",
            exposure = ToolExposure.DEFERRED,
            keywords = listOf("闹钟", "定时", "提醒"),
        )
        .register(
            makeTool("clipboard_read", "Read text from clipboard"),
            group = "device",
            exposure = ToolExposure.DEFERRED,
            keywords = listOf("剪贴板", "复制"),
        )
        .register(
            makeTool("weather_now", "Check current weather"),
            group = "web",
            exposure = ToolExposure.DEFERRED,
            keywords = listOf("天气", "气温"),
        )
        .register(
            makeTool("browser_open", "Open URL in built-in browser"),
            group = "browser",
            exposure = ToolExposure.DEFERRED,
            keywords = listOf("浏览器", "打开网页"),
        )

    private fun toolNames(orchestrator: VaporOrchestrator, agent: com.pencilcore.vapor.core.Agent): List<String> =
        orchestrator.visibleToolNames(agent).toList()

    @Test
    fun retrievalModeStartsWithPinnedEntriesAndShowsOnlyTopKAfterTurn() = runTest {
        val fake = FakeEmbedder()
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
            toolRetrievalTopK = 2
            toolRetrievalMinScore = 0.28f
            toolEmbedderResolver = { ResolvedToolEmbedder("fake", fake) }
            promptBuilder.section("builtin_browser", priority = 22, requiresTools = listOf("browser_")) { "Browser guide" }
        }

        val agent = orchestrator.createAgent()
        val initialSystem = agent.state.messages.first() as SystemMessage
        val initialNames = initialSystem.toolsAdded.orEmpty().map { it.name }
        assertTrue(initialNames.contains("ask_question"))
        assertTrue(initialNames.contains("tool_search"))
        assertTrue(initialNames.contains("get_time"))
        assertFalse(initialNames.contains("alarm_set"))
        // 系统提示按「所有已启用工具」拼装，不随本轮召回变化：分段一直存在，前缀缓存才稳定。
        // 当前设置 toolRetrieval.enabled=true 也不再把 system prompt 每轮重写。
        assertTrue(initialSystem.content.contains("Browser guide"))
        assertTrue(initialSystem.content.contains("auto-retrieved"))
        val stablePrompt = initialSystem.content
        // 检索模式仍保留按分组的工具名索引：模型知道池里有哪些工具，可按名字直接调用（首次调用自动激活）。
        // makeTool 的参数全是可选的，索引只列必填参数，所以这里只剩名称 + …。
        assertTrue(initialSystem.content.contains("- browser: browser_open(…)"))
        assertTrue(initialSystem.content.contains("- device: alarm_set(…), clipboard_read(…)"))

        val first = orchestrator.retrieveToolsForTurn(agent, "帮我定个明天早上七点的闹钟")
        assertNotNull(first)
        assertEquals(ToolRetrievalMode.HYBRID, first!!.mode)
        assertEquals("alarm_set", first.hits.first().name)
        val visibleAfterFirst = toolNames(orchestrator, agent)
        assertTrue(visibleAfterFirst.contains("alarm_set"))
        assertTrue(visibleAfterFirst.contains("ask_question"))
        assertTrue(visibleAfterFirst.contains("get_time"))
        assertFalse(visibleAfterFirst.contains("weather_now"))
        assertFalse(visibleAfterFirst.contains("clipboard_read"))
        assertTrue(agent.state.tools.any { it.name == "alarm_set" })

        // 第二轮换主题：自动召回改为「合并式追加」（工具表只增不减，避免跨轮前缀缓存整段失效），
        // 新主题的 clipboard_read 进入，上一轮的 alarm_set 仍保留（不超过 topK + 2 上限，闲置由 TTL 回收）。
        val second = orchestrator.retrieveToolsForTurn(agent, "把剪贴板里的内容复制出来")
        assertEquals("clipboard_read", second!!.hits.first().name)
        val visibleAfterSecond = toolNames(orchestrator, agent)
        assertTrue(visibleAfterSecond.contains("clipboard_read"))
        assertTrue(visibleAfterSecond.contains("alarm_set"))
        assertFalse(visibleAfterSecond.contains("weather_now"))

        // 常驻（DIRECT）工具不再是检索候选：top-k 名额只给真正按需加载的工具。
        assertTrue(first.hits.none { it.name == "get_time" || it.name == "ask_question" })
        assertEquals(4, first.candidateTools) // 4 个 DEFERRED 工具参与竞争，2 个常驻入口被排除

        // 无命中的短追问沿用上一轮自动召回集合。
        val third = orchestrator.retrieveToolsForTurn(agent, "继续")
        assertTrue(third!!.hits.isEmpty())
        assertTrue(third.carriedOver.contains("clipboard_read"))
        assertTrue(toolNames(orchestrator, agent).contains("clipboard_read"))

        // 检索完成后刷新系统提示：提示词内容与初始完全一致（检索不重写 system prompt，只改 tools 增量）。
        orchestrator.refreshSystemPrompt(agent)
        val afterClipboard = agent.state.messages.first() as SystemMessage
        assertEquals(stablePrompt, afterClipboard.content)
        assertTrue(afterClipboard.content.contains("Browser guide"))

        // 召回浏览器工具后再刷新、再换回别的主题：系统提示始终稳定，只有可见工具表在变。
        val browserTurn = orchestrator.retrieveToolsForTurn(agent, "用浏览器打开网页")
        assertTrue(browserTurn!!.hits.any { it.name == "browser_open" })
        orchestrator.refreshSystemPrompt(agent, syncTools = false)
        val withBrowser = agent.state.messages.first() as SystemMessage
        assertEquals(stablePrompt, withBrowser.content)

        orchestrator.retrieveToolsForTurn(agent, "帮我定个明天早上七点的闹钟")
        orchestrator.refreshSystemPrompt(agent, syncTools = false)
        val backToAlarm = agent.state.messages.first() as SystemMessage
        assertEquals(stablePrompt, backToAlarm.content)
    }

    @Test
    fun retrievedToolsReachTheModelRequestThroughToolDelta() = runTest {
        val stream = RecordingStreamFn { _, _ -> textFlow("好") }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry(),
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
            toolEmbedderResolver = { ResolvedToolEmbedder("fake", FakeEmbedder()) }
        }
        val agent = orchestrator.createAgent()
        orchestrator.retrieveToolsForTurn(agent, "定一个闹钟")
        agent.prompt("定一个闹钟")

        val request = stream.contexts.first()
        val declared = getCurrentTools(request.messages).map { it.name }
        assertTrue(declared.contains("alarm_set"))
        assertTrue(declared.contains("ask_question"))
        assertTrue(declared.contains("tool_search"))
        assertTrue(declared.contains("get_time"))
        assertFalse(declared.contains("clipboard_read"))
        // 增量以 SystemMessage.toolsAdded 声明，而不是重写整段系统提示词。
        assertTrue(
            request.messages.filterIsInstance<SystemMessage>().any { sys ->
                sys.toolsAdded?.any { it.name == "alarm_set" } == true
            },
        )
    }

    @Test
    fun manualToolSearchInRetrievalModeCanLoadDirectToolsAndSurvivesNextRecall() = runTest {
        val fake = FakeEmbedder()
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "tool_search", """{"query":"weather"}""")))
                1 -> textFlow("已加载天气工具")
                2 -> toolCallFlow(listOf(ScriptedCall("2", "tool_search", """{"query":"剪贴板"}""")))
                else -> textFlow("已加载剪贴板工具")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry(),
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
            toolEmbedderResolver = { ResolvedToolEmbedder("fake", fake) }
        }
        val agent = orchestrator.createAgent()
        agent.prompt("加载天气工具")
        // tool_search 的语义检索路径已生效：weather_now 被手动激活；get_time 作为常驻入口始终可见。
        assertTrue(orchestrator.visibleToolNames(agent).contains("weather_now"))
        assertTrue(orchestrator.visibleToolNames(agent).contains("get_time"))

        // 检索模式下 tool_search 继续手动激活剪贴板工具。
        agent.prompt("加载剪贴板工具")
        assertTrue(orchestrator.visibleToolNames(agent).contains("clipboard_read"))

        // 下一轮自动召回闹钟时，手动激活的 weather_now / clipboard_read 保留，且自动集合不会越滚越大。
        orchestrator.retrieveToolsForTurn(agent, "定个闹钟")
        val visible = orchestrator.visibleToolNames(agent)
        assertTrue(visible.contains("weather_now"))
        assertTrue(visible.contains("clipboard_read"))
        assertTrue(visible.contains("alarm_set"))
        assertFalse(visible.contains("browser_open"))
    }

    @Test
    fun disablingRetrievalClearsAutoToolsAndRestoresStaticDirectPolicy() = runTest {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
            toolEmbedderResolver = { ResolvedToolEmbedder("fake", FakeEmbedder()) }
        }
        val agent = orchestrator.createAgent()
        orchestrator.retrieveToolsForTurn(agent, "定个闹钟")
        assertTrue(orchestrator.visibleToolNames(agent).contains("alarm_set"))

        orchestrator.enableToolRetrieval = false
        orchestrator.clearAutoRetrievedTools()
        val visible = orchestrator.visibleToolNames(agent)
        assertTrue(visible.contains("get_time"))
        assertTrue(visible.contains("ask_question"))
        assertFalse(visible.contains("alarm_set"))

        orchestrator.refreshSystemPrompt(agent)
        val system = agent.state.messages.first() as SystemMessage
        // 静态模式下恢复按分组列出未加载工具名，模型可以按名字 tool_search。
        assertTrue(system.content.contains("- device: alarm_set(…), clipboard_read(…)"))
    }

    @Test
    fun callingAnUnretrievedToolDirectlyActivatesItAndAvoidsNotFound() = runTest {
        var alarmCalls = 0
        val registry = ToolRegistry()
            .register(makeTool("get_time", "Return current time"), group = "time")
            .register(
                makeTool("alarm_set", "Set an alarm clock") { _, _, _, _ ->
                    alarmCalls++
                    okResult("alarm set")
                },
                group = "device",
                exposure = ToolExposure.DEFERRED,
                keywords = listOf("闹钟"),
            )
            .register(
                makeTool("clipboard_read", "Read text from clipboard"),
                group = "device",
                exposure = ToolExposure.DEFERRED,
                keywords = listOf("剪贴板"),
            )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "alarm_set", "{}")))
                else -> textFlow("已定好闹钟")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
            toolEmbedderResolver = { ResolvedToolEmbedder("fake", FakeEmbedder()) }
        }
        val agent = orchestrator.createAgent()
        // 本轮提问只召回剪贴板工具，alarm_set 不在当前工具表里。
        orchestrator.retrieveToolsForTurn(agent, "把剪贴板里的内容复制出来")
        assertFalse(orchestrator.visibleToolNames(agent).contains("alarm_set"))

        // 模型直接点名 alarm_set：当场激活并执行，不出现 not found 工具结果。
        agent.prompt("把剪贴板里的内容复制出来")
        assertEquals(1, alarmCalls)
        val results = agent.state.messages.filterIsInstance<ToolResultMessage>()
        assertEquals(1, results.size)
        assertFalse(results.first().isError)
        assertTrue(orchestrator.visibleToolNames(agent).contains("alarm_set"))
        // 下一步请求已经带上 alarm_set 的 schema。
        assertTrue(getCurrentTools(stream.contexts[1].messages).any { it.name == "alarm_set" })
        assertEquals("已定好闹钟", (agent.state.messages.last() as AssistantMessage).textContent)
    }

    @Test
    fun directCallToDisabledToolStillReportsNotFound() = runTest {
        val registry = ToolRegistry()
            .register(makeTool("get_time", "Return current time"), group = "time")
            .register(
                makeTool("alarm_set", "Set an alarm clock"),
                group = "device",
                exposure = ToolExposure.DEFERRED,
                enabled = false,
            )
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "alarm_set", "{}")))
                else -> textFlow("没有这个工具")
            }
        }
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = stream,
            registry = registry,
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
        }
        val agent = orchestrator.createAgent()
        agent.prompt("定个闹钟")
        val results = agent.state.messages.filterIsInstance<ToolResultMessage>()
        assertTrue(results.any { it.isError })
        assertFalse(orchestrator.visibleToolNames(agent).contains("alarm_set"))
    }

    @Test
    fun retrievalModeAlwaysKeepsDirectToolsVisible() = runTest {
        val registry = registry().register(
            makeTool("display", "Operate background virtual display"),
            group = "device",
            exposure = ToolExposure.DIRECT,
            keywords = listOf("后台屏", "虚拟屏"),
        )
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry,
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
            toolEmbedderResolver = { ResolvedToolEmbedder("fake", FakeEmbedder()) }
        }
        val agent = orchestrator.createAgent()
        assertTrue(orchestrator.visibleToolNames(agent).contains("display"))
        // 本轮只召回剪贴板工具，但 DIRECT 常驻核心工具不能被召回结果挤掉。
        orchestrator.retrieveToolsForTurn(agent, "把剪贴板里的内容复制出来")
        val visible = orchestrator.visibleToolNames(agent)
        assertTrue(visible.contains("display"))
        assertTrue(visible.contains("clipboard_read"))
        assertTrue(visible.contains("get_time"))
    }

    @Test
    fun disablingRetrievalWithNoEmbedderUsesKeywordFallback() = runTest {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply {
            enableSubagent = false
            enableToolRetrieval = true
        }
        val agent = orchestrator.createAgent()
        val result = orchestrator.retrieveToolsForTurn(agent, "帮我设置一个明早的闹钟")
        assertNotNull(result)
        assertEquals(ToolRetrievalMode.KEYWORD, result!!.mode)
        assertEquals("alarm_set", result.hits.first().name)
        assertTrue(orchestrator.visibleToolNames(agent).contains("alarm_set"))
    }
}