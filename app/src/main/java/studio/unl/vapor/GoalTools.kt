// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import studio.unl.vapor.goal.Goal
import studio.unl.vapor.goal.GoalActionResult
import studio.unl.vapor.goal.GoalLogic
import studio.unl.vapor.goal.GoalStore

internal const val GOAL_TOOL_GROUP = "goal"
internal const val CREATE_GOAL_TOOL_NAME = "create_goal"
internal const val GET_GOAL_TOOL_NAME = "get_goal"
internal const val UPDATE_GOAL_TOOL_NAME = "update_goal"

internal data class GoalToolEntry(
    val tool: AgentTool,
    val exposure: ToolExposure = ToolExposure.DIRECT,
    val sensitive: Boolean = false,
)

private fun goalOkResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun goalErrorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

/**
 * 持久目标工具组（group = "goal"）：create_goal / get_goal / update_goal。
 *
 * 参考 pi-goal 的 durable goal 思路独立实现：目标存 [GoalStore]（按会话），每轮由动态附注拼进上下文，
 * 模型停下时由 Agent 循环的 goalContinuation 口子自动续跑（见 ChatViewModel.goalContinuationReminder）。
 * 工具本身只做「读写目标状态」，不直接触发续跑；续跑判定完全取决于存储里的 status 与预算。
 */
internal class GoalTools(
    private val store: GoalStore,
) {
    fun all(): List<GoalToolEntry> = listOf(createTool(), getGoalTool(), updateTool())

    private suspend fun currentConversationId(): String =
        coroutineContext[ConversationScope]?.conversationId.orEmpty()

    private fun createTool(): GoalToolEntry = GoalToolEntry(
        tool = AgentTool(
            name = CREATE_GOAL_TOOL_NAME,
            description = "Create a durable goal for this conversation when the user's request is a long, multi-step job that must keep running to real completion " +
                "across turns and context compaction — e.g. processing many items one by one, a long multi-page workflow, or an explicit 'keep working until it is done'. " +
                "The goal is re-injected into context on every request (it survives context compaction and restarts) and, whenever you stop before it is complete, " +
                "the system automatically continues you with a hidden reminder until you call update_goal(status=\"complete\"|\"blocked\") or the user pauses it. " +
                "One goal per conversation: do not create one for simple single-turn questions, and finish the active goal before creating another. " +
                "Put the user's objective verbatim where possible, and put prohibitions or limits (for example 'do not submit', 'leave uncertain items blank') into constraints.",
            label = "创建持续目标",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("objective", buildJsonObject {
                        put("type", "string")
                        put("description", "The concrete end state the user wants, stated as an objective (what must be true when the goal is done).")
                    })
                    put("constraints", buildJsonObject {
                        put("type", "string")
                        put("description", "Optional hard limits and prohibitions from the user, e.g. 'do not submit', 'only touch files under …'. Keep them verbatim.")
                    })
                    put("max_turns", buildJsonObject {
                        put("type", "integer")
                        put("description", "Optional auto-continuation budget (1–${Goal.MAX_TURNS_CAP}, default ${Goal.DEFAULT_MAX_TURNS}). Each automatic continuation costs one turn.")
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("objective")) })
            },
        ) { _, params, signal, _ ->
            signal?.throwIfAborted()
            val conversationId = currentConversationId()
            if (conversationId.isBlank()) {
                goalErrorResult("No active conversation scope; cannot create a goal here.")
            } else {
                val objective = params.argStr("objective") ?: params.argStr("goal") ?: ""
                val constraints = params.argStr("constraints").orEmpty()
                val maxTurns = params.argInt("max_turns") ?: params.argInt("maxTurns")
                when (val result = GoalLogic.create(store.load(conversationId), objective, constraints, maxTurns, store.now())) {
                    is GoalActionResult.Error -> goalErrorResult(result.text)
                    is GoalActionResult.Ok -> {
                        result.goal?.let { store.save(conversationId, it) }
                        goalOkResult(result.text)
                    }
                }
            }
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun getGoalTool(): GoalToolEntry = GoalToolEntry(
        tool = AgentTool(
            name = GET_GOAL_TOOL_NAME,
            description = "Read the current durable goal of this conversation: status, objective, constraints, last progress, outcome, and remaining auto-continuations. " +
                "An active goal is also attached to every request as a [Goal · …] block; call this only when you need to confirm its exact state or limits.",
            label = "查看持续目标",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            },
        ) { _, _, signal, _ ->
            signal?.throwIfAborted()
            val conversationId = currentConversationId()
            if (conversationId.isBlank()) {
                goalErrorResult("No active conversation scope; cannot read a goal here.")
            } else {
                val goal = store.load(conversationId)
                if (goal == null) {
                    goalOkResult(
                        "No goal exists in this conversation. Call create_goal when the user's request is a long multi-step job " +
                            "that should keep going until it is actually done.",
                    )
                } else {
                    goalOkResult(formatGoal(goal))
                }
            }
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    private fun updateTool(): GoalToolEntry = GoalToolEntry(
        tool = AgentTool(
            name = UPDATE_GOAL_TOOL_NAME,
            description = "Update the current durable goal. " +
                "status=\"progress\" records a one-line checkpoint in summary after each meaningful milestone (do this often on long jobs). " +
                "status=\"complete\" marks the goal done and REQUIRES summary with concrete verification evidence (path, command output, test result, or the outcome you saw). " +
                "status=\"blocked\" marks it blocked and REQUIRES summary explaining why you cannot proceed without the user. " +
                "Never mark complete unless the objective is actually verified; never mark blocked just because the work is long.",
            label = "更新持续目标",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("status", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray {
                            add(JsonPrimitive(GoalLogic.UPDATE_PROGRESS))
                            add(JsonPrimitive("complete"))
                            add(JsonPrimitive("blocked"))
                        })
                        put("description", "progress = record a checkpoint; complete = verified done; blocked = cannot proceed without the user.")
                    })
                    put("summary", buildJsonObject {
                        put("type", "string")
                        put("description", "The checkpoint text (progress), the concrete verification evidence (complete), or the blocker and what the user needs to do (blocked).")
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("status")) })
            },
        ) { _, params, signal, _ ->
            signal?.throwIfAborted()
            val conversationId = currentConversationId()
            if (conversationId.isBlank()) {
                goalErrorResult("No active conversation scope; cannot update a goal here.")
            } else {
                val status = params.argStr("status") ?: params.argStr("action") ?: ""
                val summary = params.argStr("summary")
                    ?: params.argStr("evidence")
                    ?: params.argStr("reason")
                    ?: params.argStr("note")
                    ?: ""
                when (val result = GoalLogic.update(store.load(conversationId), status, summary, store.now())) {
                    is GoalActionResult.Error -> goalErrorResult(result.text)
                    is GoalActionResult.Ok -> {
                        result.goal?.let { store.save(conversationId, it) }
                        goalOkResult(result.text)
                    }
                }
            }
        },
        exposure = ToolExposure.DIRECT,
        sensitive = false,
    )

    /** get_goal 的文本输出：一行状态 + 各字段，方便模型确认边界。 */
    private fun formatGoal(goal: Goal): String = buildString {
        appendLine("Goal ${goal.id}: status=${goal.status}")
        appendLine("Objective: ${goal.objective}")
        if (goal.constraints.isNotBlank()) appendLine("Constraints: ${goal.constraints}")
        if (goal.progress.isNotBlank()) appendLine("Progress: ${goal.progress}")
        if (goal.outcome.isNotBlank()) appendLine("Outcome: ${goal.outcome}")
        append("Auto-continuations: ${goal.continuationTurns}/${goal.maxTurns} (left ${goal.turnsLeft})")
    }
}