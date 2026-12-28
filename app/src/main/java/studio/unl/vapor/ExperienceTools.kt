// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.automation.ExperienceBank
import studio.unl.vapor.automation.ExperienceHit
import studio.unl.vapor.automation.ExperienceText

internal const val EXPERIENCE_TOOL_GROUP = "experience"

internal data class ExperienceToolEntry(
    val tool: AgentTool,
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
)

private fun okResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun errorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

private fun strProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun boolProp(description: String): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

private fun intProp(description: String): JsonObject = buildJsonObject {
    put("type", "integer")
    put("description", description)
}

private fun stringArrayProp(description: String): JsonObject = buildJsonObject {
    put("type", "array")
    put("description", description)
    put("items", buildJsonObject { put("type", "string") })
}

private fun schema(required: List<String> = emptyList(), block: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject(block))
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
    }

private fun JsonElement?.argStrList(name: String): List<String> {
    val element = (this as? JsonObject)?.get(name) ?: return emptyList()
    return when (element) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
        is JsonPrimitive -> element.contentOrNull.orEmpty()
            .split('\n', '；', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        else -> emptyList()
    }
}

/**
 * 自动化 · 经验库工具组（group = "experience"）：
 * - experience_search：遇到似曾相识的任务时主动检索可复用的经验卡；
 * - experience_save：用户明确要求「记住这个做法」时手动保存经验卡；
 * - experience_feedback：照做后反馈是否奏效，驱动置信度升降与「待复核」状态。
 */
internal class ExperienceTools {

    fun all(): List<ExperienceToolEntry> = listOf(searchTool(), saveTool(), feedbackTool())

    private fun searchTool(): ExperienceToolEntry = ExperienceToolEntry(
        tool = AgentTool(
            name = "experience_search",
            description = "Search Vapor's Automation experience library for reusable operation cards (how a kind of task was done before: trigger, preconditions, steps, pitfalls, verification). " +
                "Use it first for familiar tasks (e.g. you exported conversations, installed APKs or changed a setting before) or when you want to reuse an earlier approach; " +
                "returns card ids, titles, steps and more. Cards are HYPOTHESES from a past run, not scripts: verify the trigger/preconditions against the current task and the CURRENT screen first, " +
                "and take every tap/swipe coordinate from the current UI tree (cards carry no reliable coordinates). If the screen differs from the card (element missing/renamed, unexpected dialog, different page), " +
                "abandon the card at once, solve from the current screen, and call experience_feedback(id, success=false, note=\"what differed\"). Never retry a card that already failed in this task. " +
                "When its steps are confirmed on screen and mechanical, you may run several of them in ONE display(action=\"sequence\", steps=[...]) call with expect checkpoints. " +
                "After the task, report whether the card actually helped with experience_feedback. Cards are references only: when a card conflicts with the user's current request or the actual UI/result, follow reality and do not apply it mechanically.",
            label = "搜索经验库",
            parameters = schema(required = listOf("query")) {
                put("query", strProp("Task description or keywords, e.g. \"export conversation as Markdown\", \"install APK on a device\""))
                put("limit", intProp("Max cards to return (default 5, max 10)"))
            },
        ) { _, params, _, _ ->
            val query = params.argStr("query").orEmpty()
            val limit = (params.argInt("limit") ?: 5).coerceIn(1, 10)
            val hits = ExperienceBank.search(query, limit)
            if (hits.isEmpty()) {
                return@AgentTool okResult(
                    if (query.isBlank()) "The experience library is empty. When a task using tools succeeds it is distilled into a card automatically; you can also save one with experience_save."
                    else "No experience cards match \"$query\". Continue with your usual approach; if this approach will be reusable, save it with experience_save.",
                )
            }
            okResult(formatHits(hits))
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun saveTool(): ExperienceToolEntry = ExperienceToolEntry(
        tool = AgentTool(
            name = "experience_save",
            description = "Save a reusable operation experience card to Vapor's Automation experience library. Call it when the user explicitly says \"remember this approach / always do it this way / follow this next time\", " +
                "or when you have just summarized an approach that can be reused later. Keep the content general (no one-off details); a similar existing card is merged and updated automatically. " +
                "Cards are hints for a future run, not scripts: steps must describe WHAT to look for and do (visible labels / control names / tool names), never screen coordinates or pixel positions — " +
                "coordinates are stripped and go stale as UIs change; verification must be an observable on-screen state (a text/title appears, a toggle state, a list change).",
            label = "保存经验卡",
            parameters = schema(required = listOf("title", "trigger", "steps")) {
                put("title", strProp("Experience name, at most 18 characters, e.g. \"Export conversation as Markdown\""))
                put("trigger", strProp("Trigger: in what situation or user intent should this card be used"))
                put("steps", stringArrayProp("Step list, 3–7 items, one sentence each: what to look for and do, with tool names or visible labels/control names in parentheses. NEVER include screen coordinates or pixel positions (they are stripped; UIs change and stale coordinates mislead)"))
                put("keywords", stringArrayProp("Optional: search keywords the USER would say when asking for this task (intent words, synonyms, objects — e.g. trending, prices, export), plus tool names if useful. Do NOT list only tool names: experience_search matches against the user's message."))
                put("apps", stringArrayProp("Optional: app names or package names this card is about, e.g. ExampleApp / com.example.app. Used to boost this card in search when that app is currently in the virtual display or foreground. Leave empty for general cards."))
                put("preconditions", strProp("Optional: preconditions"))
                put("pitfalls", stringArrayProp("Optional: real pitfalls / notes"))
                put("verification", strProp("Optional: how to confirm it worked — an observable on-screen state (text appears, toggle state, list change)"))
            },
        ) { _, params, _, _ ->
            val title = params.argStr("title").orEmpty().take(30)
            val trigger = params.argStr("trigger").orEmpty().take(240)
            val steps = params.argStrList("steps")
            if (title.isBlank()) return@AgentTool errorResult("Missing title parameter")
            if (trigger.isBlank()) return@AgentTool errorResult("Missing trigger parameter")
            if (steps.isEmpty()) return@AgentTool errorResult("Missing steps parameter (at least one step)")
            val saved = ExperienceBank.saveManual(
                title = title,
                trigger = trigger,
                steps = steps,
                pitfalls = params.argStrList("pitfalls"),
                verification = params.argStr("verification"),
                keywords = params.argStrList("keywords"),
                appHints = params.argStrList("apps"),
                preconditions = params.argStr("preconditions"),
            ) ?: return@AgentTool errorResult(
                "Not saved: the card contains sensitive credential content (password / verification code / ID number / bank card / API key). Remove the sensitive part and try again.",
            )
            val (record, merged) = saved
            okResult(
                if (merged) "Updated merged experience card \"${record.title}\" (id=${record.id}, ${record.steps.size} steps)."
                else "Saved experience card \"${record.title}\" (id=${record.id}, ${record.steps.size} steps). The user can tick it in the experience library to inject it into future task turns.",
            )
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun feedbackTool(): ExperienceToolEntry = ExperienceToolEntry(
        tool = AgentTool(
            name = "experience_feedback",
            description = "Report whether an experience card just worked: success=true raises its confidence, worked count and resets the failure streak; " +
                "false lowers confidence, adds to the failure streak and turns it into needs-review when too low or after 2 consecutive failures (the user decides whether to keep injecting it). " +
                "Call it after following a card only when the card's Verification actually passed on screen (whether the card was injected from the user's selection or found via experience_search). " +
                "If you abandoned the card because the screen/task no longer matched, or a step failed even after adapting, you MUST call success=false with a short note on what differed (e.g. \"UI changed: no Send button\"). " +
                "Never report success just because the task was finished by another route.",
            label = "反馈经验效果",
            parameters = schema(required = listOf("id", "success")) {
                put("id", strProp("Experience card id (e.g. exp-...)"))
                put("success", boolProp("Whether following the card actually worked (verification passed and it helped)"))
                put("note", strProp("One sentence on what worked or what did not match (required in spirit when success=false, e.g. UI changed / element missing), for later revision"))
            },
        ) { _, params, _, _ ->
            val id = params.argStr("id") ?: return@AgentTool errorResult("Missing id parameter")
            val success = params.argBool("success") ?: return@AgentTool errorResult("Missing success parameter (true / false)")
            val updated = ExperienceBank.feedback(id, success, params.argStr("note"))
                ?: return@AgentTool errorResult("Experience card not found: $id (it may have been deleted; confirm with experience_search first)")
            val statusLabel = when (updated.status) {
                "active" -> "active"
                "needs_review" -> "needs review"
                "archived" -> "archived"
                else -> updated.status
            }
            okResult(
                "Feedback recorded: ${updated.title} (id=${updated.id}) → confidence ${(updated.confidence * 100).toInt()}%, " +
                    "worked ${updated.hitCount} times, status: $statusLabel.",
            )
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun formatHits(hits: List<ExperienceHit>): String = buildString {
        append("Found ${hits.size} experience cards (sorted by relevance):\n")
        hits.forEachIndexed { index, hit ->
            val r = hit.record
            val status = when (r.status) {
                "active" -> "active"
                "needs_review" -> "needs review"
                "archived" -> "archived"
                else -> r.status
            }
            val outdatedAdvice = ExperienceText.hasProtocolConflictAdvice(r)
            append("\n[${index + 1}] ${r.title} (id=${r.id}, relevance ${(hit.score * 100).toInt()}%, confidence ${(r.confidence * 100).toInt()}%, worked ${r.hitCount} times, failed ${r.failCount} in a row, $status${if (outdatedAdvice) ", OUTDATED: contained old re-observe/screenshot-confirm advice which was removed" else ""})\n")
            hit.detail?.let { append("  match: ${it.explain()}\n") }
            if (outdatedAdvice) {
                append("⚠ This card was written under an older observe-loop workflow. Its remaining route may be a detour: solve the user's ACTUAL goal from the current screen, prefer the app's direct entry for the goal, do NOT restart the app, and do not treat a side-route verification as success.\n")
            }
            append("Trigger: ${r.trigger}\n")
            r.preconditions?.takeIf { it.isNotBlank() }?.let { append("Preconditions: $it\n") }
            val safeSteps = ExperienceText.withoutDisplayLoopAdvice(r.steps)
            if (safeSteps.isNotEmpty()) {
                append("Steps:\n")
                safeSteps.forEachIndexed { stepIndex, step -> append("  ${stepIndex + 1}. $step\n") }
            }
            val safePitfalls = ExperienceText.withoutDisplayLoopAdvice(r.pitfalls)
            if (safePitfalls.isNotEmpty()) {
                append("Pitfalls:\n")
                safePitfalls.forEach { append("  - $it\n") }
            }
            r.verification?.takeIf { it.isNotBlank() }?.let { append("Verification: $it\n") }
            r.sourceTitle?.takeIf { it.isNotBlank() }?.let { append("Source conversation: $it\n") }
        }
        append("\nCards are hypotheses from a past run, not scripts: verify trigger/preconditions on the current screen first; take every coordinate from the current UI tree; if the screen differs, abandon the card and call experience_feedback(id, success=false, note=...); only report success=true after the card's verification passes. For confirmed mechanical steps you may use ONE display(action=\"sequence\", steps=[...]) call with expect checkpoints. ")
        append("Observe ONCE when the screen is unknown — action results already attach the latest UI tree; never re-read ui/screenshot between actions to confirm, and never close/reopen an already-open app to replay a card from step 1. If the app's own visible entry matches the user's goal, prefer it over a detour from the card; if the card's Verification only proves a side route instead of the user's actual goal, do not treat it as success.")
    }
}