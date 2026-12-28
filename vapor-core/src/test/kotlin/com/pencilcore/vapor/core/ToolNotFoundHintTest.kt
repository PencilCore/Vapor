// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolNotFoundHintTest {

    private fun tool(name: String) = AgentTool(
        name = name,
        description = "",
        parameters = JsonObject(emptyMap()),
    ) { _, _, _, _ -> AgentToolResult<Any?>(content = emptyList(), details = null) }

    @Test
    fun suggestsRelatedToolsAndActivationPath() {
        val tools = listOf(tool("display_open_app"), tool("display_screenshot"), tool("browser_read"), tool("get_time"))
        val message = toolNotFoundMessage("display_list", tools)
        assertTrue(message.startsWith("Tool display_list not found"))
        assertTrue(message.contains("display_open_app"))
        assertTrue(message.contains("display_screenshot"))
        assertTrue(message.contains("tool_search"))
        assertTrue(message.contains("Do not call `display_list` again"))
        assertFalse(message.contains("browser_read"))
    }

    @Test
    fun withoutRelatedToolsStillTellsModelToStopRetrying() {
        val message = toolNotFoundMessage("ask_question", listOf(tool("get_time"), tool("browser_read")))
        assertTrue(message.contains("ask_question"))
        assertTrue(message.contains("Do not call `ask_question` again"))
        assertTrue(message.contains("tool_search"))
    }
}