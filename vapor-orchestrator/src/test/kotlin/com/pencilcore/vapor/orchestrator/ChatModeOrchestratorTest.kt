// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.SystemMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 聊天模式：工具表为「聊天模式工具」清单里的普通工具 + 独立于开关的联网工具（网络搜索 / 内置浏览器），系统提示换成 Chat mode 段，且可用注入的精简版 browser。 */
class ChatModeOrchestratorTest {
    private fun registry() = ToolRegistry()
        .register(makeTool("browser", description = "full browser tool"))
        .register(makeTool("web_search", description = "web search api"))
        .register(makeTool("run_command", description = "shell"))

    @Test
    fun chatModeExposesOnlyBrowserAndUpdatesPrompt() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply { enableSubagent = false }
        val lean = makeTool("browser", description = "lean browser tool")
        orchestrator.chatModeBrowserTool = lean

        val agent = orchestrator.createAgent(chatOnly = true)
        assertEquals(listOf("browser"), agent.state.tools.map { it.name })
        assertEquals("lean browser tool", agent.state.tools.single().description)
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("Chat mode"))
        assertTrue(prompt.contains("browser"))
        assertFalse(prompt.contains("web_search"))
        assertFalse(prompt.contains("run_command"))

        orchestrator.setChatOnly(agent, false)
        assertTrue(agent.state.tools.map { it.name }.containsAll(listOf("browser", "web_search", "run_command")))
        assertEquals("full browser tool", agent.state.tools.first { it.name == "browser" }.description)
        val standardPrompt = (agent.state.messages.first() as SystemMessage).content
        assertFalse(standardPrompt.contains("This conversation is in chat mode."))
    }

    @Test
    fun chatModeWithoutBrowserFallsBackToNoTools() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = ToolRegistry().register(makeTool("web_search")),
        ).apply { enableSubagent = false }

        val agent = orchestrator.createAgent(chatOnly = true)
        assertTrue(agent.state.tools.isEmpty())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("no tools are available"))
    }

    @Test
    fun chatModeWebSearchOffRemovesBrowserToolAndUsesNoToolPrompt() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply {
            enableSubagent = false
            chatModeWebEnabled = { false }
        }

        val agent = orchestrator.createAgent(chatOnly = true)
        assertTrue(agent.state.tools.isEmpty())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("no tools are available"))
    }

    @Test
    fun chatModePromptIsMinimal() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply { enableSubagent = false }

        val prompt = orchestrator.previewSystemPrompt(chatOnly = true)
        assertTrue(prompt.startsWith(CorePrompts.DEFAULT_CHAT_IDENTITY))
        assertTrue(prompt.contains("## Chat mode"))
        assertFalse(prompt.contains("## Principles"))
        assertFalse(prompt.contains("## Style"))
        assertFalse(prompt.contains("## Boundaries"))
        assertFalse(prompt.contains("## Skills"))
        assertFalse(prompt.contains("## Tools on demand"))
    }

    @Test
    fun chatModeResolutionMatchesPreviewAndMarksSkippedSections() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply { enableSubagent = false }

        val resolved = orchestrator.resolveSystemPrompt(chatOnly = true)
        assertEquals(orchestrator.previewSystemPrompt(chatOnly = true), resolved.text)
        val ids = resolved.sections.map { it.id }
        assertTrue(ids.contains("identity"))
        assertTrue(ids.contains("chat_only"))
        assertFalse(ids.contains("principles"))
        assertTrue(resolved.skipped.any { it.id == "principles" })
        assertTrue(resolved.skipped.none { it.id in ids })
    }

    @Test
    fun chatModePromptIncludesInjectedSectionsAndPersona() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply {
            enableSubagent = false
            chatModePromptSections = {
                listOf(PromptSectionView("extra_note", 22, "Extra note", "EXTRA NOTE"))
            }
        }

        val prompt = orchestrator.previewSystemPrompt(personaPrompt = "PERSONA TEXT", chatOnly = true)
        val idxExtra = prompt.indexOf("## Extra note")
        val idxPersona = prompt.indexOf("## Persona")
        val idxChat = prompt.indexOf("## Chat mode")
        assertTrue(prompt.startsWith(CorePrompts.DEFAULT_CHAT_IDENTITY))
        assertTrue(idxExtra in 0 until idxPersona)
        assertTrue(idxPersona in 0 until idxChat)
        assertTrue(prompt.contains("EXTRA NOTE"))
        assertTrue(prompt.contains("PERSONA TEXT"))
    }

    @Test
    fun chatModeExposesConfiguredChatToolList() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry().register(makeTool("get_time", description = "clock")),
        ).apply {
            enableSubagent = false
            chatModeToolNames = { setOf("browser", "get_time") }
        }

        val agent = orchestrator.createAgent(chatOnly = true)
        assertEquals(setOf("browser", "get_time"), agent.state.tools.map { it.name }.toSet())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("browser"))
        assertTrue(prompt.contains("get_time"))
        assertFalse(prompt.contains("web_search"))
        assertFalse(prompt.contains("run_command"))
    }

    @Test
    fun chatModeToolsSwitchOffRemovesAllTools() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry().register(makeTool("get_time")),
        ).apply {
            enableSubagent = false
            chatModeToolNames = { setOf("browser", "get_time") }
            modeToolsEnabled = { chatOnly -> !chatOnly }
        }

        val agent = orchestrator.createAgent(chatOnly = true)
        assertTrue(agent.state.tools.isEmpty())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("no tools are available"))
    }

    @Test
    fun taskModeToolsSwitchOffRemovesAllToolsAndUsesNoToolsPrompt() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = registry(),
        ).apply {
            enableSubagent = false
            modeToolsEnabled = { chatOnly -> chatOnly }
        }

        val agent = orchestrator.createAgent(chatOnly = false)
        assertTrue(agent.state.tools.isEmpty())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("Tools are turned off"))
        assertTrue(prompt.contains("## Principles"))
        assertFalse(prompt.contains("## Skills"))
        assertFalse(prompt.contains("## Tools on demand"))
    }

    @Test
    fun chatModeToolsSwitchOffKeepsIndependentNetworkTools() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = ToolRegistry()
                .register(makeTool("browser", description = "full browser tool"), group = "browser")
                .register(makeTool("web_search"), group = "web")
                .register(makeTool("run_command"), group = "shell"),
        ).apply {
            enableSubagent = false
            chatModeToolNames = { setOf("browser", "run_command") }
            modeToolsEnabled = { chatOnly -> !chatOnly }
            networkToolGroups = setOf("web", "browser")
        }

        val agent = orchestrator.createAgent(chatOnly = true)
        // 联网工具独立于工具能力开关，也不要求列入聊天模式工具清单。
        assertEquals(setOf("browser", "web_search"), agent.state.tools.map { it.name }.toSet())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("`browser`"))
        assertTrue(prompt.contains("`web_search`"))
        assertFalse(prompt.contains("run_command"))
        assertFalse(prompt.contains("no tools are available"))
    }

    @Test
    fun chatModeToolsSwitchOnKeepsNetworkToolsOutsideChatList() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = ToolRegistry()
                .register(makeTool("browser", description = "full browser tool"), group = "browser")
                .register(makeTool("web_search"), group = "web")
                .register(makeTool("web_fetch"), group = "web")
                .register(makeTool("get_time"), group = "time")
                .register(makeTool("run_command"), group = "shell"),
        ).apply {
            enableSubagent = false
            chatModeToolNames = { setOf("get_time") }
            networkToolGroups = setOf("web", "browser")
        }

        val agent = orchestrator.createAgent(chatOnly = true)
        assertEquals(
            setOf("browser", "web_search", "web_fetch", "get_time"),
            agent.state.tools.map { it.name }.toSet(),
        )
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("`web_search`"))
        assertTrue(prompt.contains("`web_fetch`"))
        assertTrue(prompt.contains("`get_time`"))
        assertFalse(prompt.contains("run_command"))
    }

    @Test
    fun chatModeNetworkToolsFollowTheirOwnSwitch() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = ToolRegistry()
                .register(makeTool("browser", description = "full browser tool"), group = "browser", enabled = false)
                .register(makeTool("web_search"), group = "web", enabled = true)
                .register(makeTool("web_fetch"), group = "web", enabled = false),
        ).apply {
            enableSubagent = false
            modeToolsEnabled = { false }
            networkToolGroups = setOf("web", "browser")
        }

        val agent = orchestrator.createAgent(chatOnly = true)
        assertEquals(listOf("web_search"), agent.state.tools.map { it.name })
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("`web_search`"))
        assertFalse(prompt.contains("browser"))
        assertFalse(prompt.contains("web_fetch"))
    }

    @Test
    fun taskModeToolsSwitchOffKeepsIndependentNetworkToolsAndWebGuide() {
        val orchestrator = VaporOrchestrator(
            modelProvider = { testModel },
            streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
            registry = ToolRegistry()
                .register(makeTool("browser", description = "full browser tool"), group = "browser")
                .register(makeTool("web_search"), group = "web")
                .register(makeTool("run_command"), group = "shell"),
        ).apply {
            enableSubagent = false
            modeToolsEnabled = { chatOnly -> chatOnly }
            networkToolGroups = setOf("web", "browser")
            promptBuilder.section("web_guide", priority = 45, requiresTools = listOf("web_search")) { "Web guide" }
        }

        val agent = orchestrator.createAgent(chatOnly = false)
        assertEquals(setOf("browser", "web_search"), agent.state.tools.map { it.name }.toSet())
        val prompt = (agent.state.messages.first() as SystemMessage).content
        assertTrue(prompt.contains("Tools are turned off for this conversation except network access"))
        assertTrue(prompt.contains("web_search"))
        assertTrue(prompt.contains("Web guide"))
        assertFalse(prompt.contains("run_command"))
        assertTrue(prompt.contains("## Principles"))
        assertFalse(prompt.contains("## Skills"))
    }
}