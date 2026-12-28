// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.os.Build
import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Built-in demo tools used to verify the tool-call loop on device. */
object DemoTools {
    private val noParameters = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {})
    }

    /** Direct, non-sensitive tool. */
    val getTime: AgentTool = AgentTool(
        name = "get_time",
        description = "Get the current local date and time on the user's device.",
        label = "Get time",
        parameters = noParameters,
    ) { _, _, _, _ ->
        val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        AgentToolResult<Any?>(content = listOf(TextContent("Current local time: $now")), details = null)
    }

    /** Sensitive tool: requires user approval through the orchestrator's ApprovalGate. */
    val deviceInfo: AgentTool = AgentTool(
        name = "get_device_info",
        description = "Read the device manufacturer, model and Android version. Requires user approval.",
        label = "Device info",
        parameters = noParameters,
    ) { _, _, _, _ ->
        val info = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
        AgentToolResult<Any?>(content = listOf(TextContent(info)), details = null)
    }

    /** Deferred tool: hidden until the model finds it through `tool_search`. */
    val rollDice: AgentTool = AgentTool(
        name = "roll_dice",
        description = "Roll a six-sided die and return the result.",
        label = "Roll dice",
        parameters = noParameters,
    ) { _, _, _, _ ->
        AgentToolResult<Any?>(content = listOf(TextContent("Rolled: ${Random.nextInt(1, 7)}")), details = null)
    }
}