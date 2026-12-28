// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.SystemMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorePromptsTest {

    private fun promptOf(orchestrator: VaporOrchestrator): String {
        val agent = orchestrator.createAgent()
        return (agent.state.messages.first() as SystemMessage).content
    }

    private fun orchestrator(
        corePrompts: CorePrompts = CorePrompts.generic(),
        registry: ToolRegistry = ToolRegistry(),
    ) = VaporOrchestrator(
        modelProvider = { testModel },
        streamFn = RecordingStreamFn { _, _ -> textFlow("ok") },
        registry = registry,
        corePrompts = corePrompts,
    )

    @Test
    fun defaultSectionsAppearInPriorityOrderWithEnglishTitles() {
        val prompt = promptOf(orchestrator())

        val identityIdx = prompt.indexOf(CorePrompts.generic().identity.substringBefore("\n"))
        val principlesIdx = prompt.indexOf("## Principles")
        val styleIdx = prompt.indexOf("## Style")
        val boundariesIdx = prompt.indexOf("## Boundaries")
        assertTrue("identity should be first", identityIdx == 0)
        assertTrue("principles after identity", principlesIdx > identityIdx)
        assertTrue("style after principles", styleIdx > principlesIdx)
        assertTrue("boundaries after style", boundariesIdx > styleIdx)
        // 默认不再用「Principles/Style」以外的旧英文常量。
        assertTrue(prompt.contains(CorePrompts.CORE_PRINCIPLES))
        assertTrue(prompt.contains(CorePrompts.DEFAULT_STYLE))
        assertTrue(prompt.contains(CorePrompts.ACTION_BOUNDARIES))
    }

    @Test
    fun corePrinciplesStayWithinBudget() {
        assertTrue(
            "CORE_PRINCIPLES should stay under 1800 chars, was ${CorePrompts.CORE_PRINCIPLES.length}",
            CorePrompts.CORE_PRINCIPLES.length <= 1800,
        )
    }

    @Test
    fun genericCoreIsProductNeutral() {
        val core = listOf(
            CorePrompts.generic().identity,
            CorePrompts.CORE_PRINCIPLES,
            CorePrompts.DEFAULT_STYLE,
            CorePrompts.ACTION_BOUNDARIES,
        ).joinToString("\n")
        listOf("Vapor", "display", "set_timer", "virtual display", "Android", "手机").forEach { word ->
            assertFalse("core should not mention $word", core.contains(word, ignoreCase = true))
        }
        assertFalse(CorePrompts.generic().identity.contains("Vapor"))
    }

    @Test
    fun customIdentityReplacesGenericIdentity() {
        val custom = CorePrompts(identity = "CUSTOM IDENTITY FOR TEST HOST")
        val prompt = promptOf(orchestrator(corePrompts = custom))
        assertTrue(prompt.startsWith("CUSTOM IDENTITY FOR TEST HOST"))
        assertFalse(prompt.contains(CorePrompts.generic().identity))
    }

    @Test
    fun personaSectionSortsAfterCoreAndBeforeSkills() {
        val orchestrator = orchestrator(
            registry = ToolRegistry().register(makeTool("get_time"), group = "time"),
        ).apply {
            skills.register(Skill("demo", "Demo skill", "BODY"))
        }
        val withPersona = orchestrator.previewSystemPrompt("PERSONA TEXT")
        val idxStyle = withPersona.indexOf("## Style")
        val idxBoundaries = withPersona.indexOf("## Boundaries")
        val idxPersona = withPersona.indexOf("## Persona")
        val idxSkills = withPersona.indexOf("## Skills")
        assertTrue(idxStyle in 0 until idxBoundaries)
        assertTrue("persona after boundaries", idxPersona > idxBoundaries)
        assertTrue("persona before skills", idxSkills > idxPersona)
    }

    @Test
    fun skillsSectionStaysBlankWithoutSkills() {
        val prompt = promptOf(orchestrator())
        assertFalse(prompt.contains("## Skills"))
    }

    @Test
    fun onDemandToolsIndexAppearsInAllToolSearchAndRetrievalCombinations() {
        fun registry() = ToolRegistry().register(
            makeTool("wonder"),
            group = "tools",
            exposure = ToolExposure.DEFERRED,
        )

        val both = orchestrator(registry = registry()).apply {
            enableToolSearch = true
            enableToolRetrieval = true
        }
        val bothPrompt = promptOf(both)
        assertTrue(bothPrompt.contains("## Tools on demand"))
        assertTrue(bothPrompt.contains("auto-retrieved"))
        assertTrue(bothPrompt.contains("tool_search"))

        val searchOnly = orchestrator(registry = registry()).apply {
            enableToolSearch = true
            enableToolRetrieval = false
        }
        val searchOnlyPrompt = promptOf(searchOnly)
        assertTrue(searchOnlyPrompt.contains("## Tools on demand"))
        assertTrue(searchOnlyPrompt.contains("tool_search"))

        // tool_search 关闭 + 检索开启：索引仍在，但引导文案不再提 tool_search。
        val retrievalOnly = orchestrator(registry = registry()).apply {
            enableToolSearch = false
            enableToolRetrieval = true
        }
        val retrievalOnlyPrompt = promptOf(retrievalOnly)
        assertTrue(retrievalOnlyPrompt.contains("## Tools on demand"))
        assertTrue(retrievalOnlyPrompt.contains("- tools: wonder"))
        assertTrue(retrievalOnlyPrompt.contains("auto-retrieved"))
        assertFalse(retrievalOnlyPrompt.contains("tool_search"))

        // tool_search 与检索都关闭：索引仍在（按名字直接调用），同样不提 tool_search。
        val neither = orchestrator(registry = registry()).apply {
            enableToolSearch = false
            enableToolRetrieval = false
        }
        val neitherPrompt = promptOf(neither)
        assertTrue(neitherPrompt.contains("## Tools on demand"))
        assertTrue(neitherPrompt.contains("- tools: wonder"))
        assertFalse(neitherPrompt.contains("tool_search"))
    }

    @Test
    fun onDemandToolsSectionHiddenWhenNoDeferredTools() {
        val prompt = promptOf(orchestrator())
        assertFalse(prompt.contains("## Tools on demand"))
    }
}