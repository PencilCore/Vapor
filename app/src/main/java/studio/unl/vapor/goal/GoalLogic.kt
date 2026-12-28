// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.goal

/** 目标工具 / 命令操作后的结果：Ok 带更新后的 goal 与给模型或用户的文字；Error 只有原因。 */
internal sealed interface GoalActionResult {
    data class Ok(val goal: Goal?, val text: String) : GoalActionResult
    data class Error(val text: String) : GoalActionResult
}

/**
 * 持续目标的纯逻辑（不碰 Android API，便于单测）：
 * 创建 / 更新 / 暂停 / 恢复 / 自动续跑判定，以及给模型的提示词文本（[GoalPrompts]）。
 */
internal object GoalLogic {

    /** update_goal 的 progress 取值（不是 [GoalStatus]，只表示记一条检查点，不改状态）。 */
    const val UPDATE_PROGRESS = "progress"

    private fun normalizeUpdateStatus(raw: String): String? = when (raw.trim().lowercase()) {
        "complete", "completed", "done", "finished" -> GoalStatus.COMPLETE
        "blocked", "block", "stuck" -> GoalStatus.BLOCKED
        UPDATE_PROGRESS, "note", "checkpoint" -> UPDATE_PROGRESS
        else -> null
    }

    fun create(
        existing: Goal?,
        rawObjective: String,
        rawConstraints: String,
        rawMaxTurns: Int?,
        now: Long,
    ): GoalActionResult {
        val objective = rawObjective.trim()
        if (objective.isEmpty()) {
            return GoalActionResult.Error("create_goal requires a non-empty objective.")
        }
        if (existing != null && existing.status == GoalStatus.ACTIVE) {
            return GoalActionResult.Error(
                "A goal is already active in this conversation: \"${existing.objective.take(120)}\". " +
                    "Keep working on it instead of creating a new one; finish it with update_goal(status=\"complete\"|\"blocked\") first, " +
                    "or the user can clear it with /goal clear.",
            )
        }
        val constraints = rawConstraints.trim()
        val maxTurns = (rawMaxTurns ?: Goal.DEFAULT_MAX_TURNS).coerceIn(1, Goal.MAX_TURNS_CAP)
        val goal = Goal(
            id = "goal-$now",
            objective = objective.take(600),
            constraints = constraints.take(600),
            status = GoalStatus.ACTIVE,
            createdAt = now,
            updatedAt = now,
            maxTurns = maxTurns,
        )
        val text = buildString {
            appendLine("Goal created (id=${goal.id}, auto-continuations allowed=${goal.maxTurns}).")
            appendLine("Objective: ${goal.objective}")
            appendLine("Constraints: ${goal.constraints.ifBlank { "(none)" }}")
            append(
                "This goal is durable: it is re-injected into context on every request (so it survives context compaction and app restarts), " +
                    "and whenever you stop before finishing it the system automatically continues you with a hidden reminder. " +
                    "Record milestones with update_goal(status=\"progress\", summary=\"...\"); call update_goal(status=\"complete\", summary=\"<concrete evidence>\") " +
                    "only after the objective is verified done; call update_goal(status=\"blocked\", summary=\"<reason>\") only when you genuinely cannot proceed. " +
                    "Take the next concrete step now.",
            )
        }
        return GoalActionResult.Ok(goal, text)
    }

    fun update(existing: Goal?, rawStatus: String, rawSummary: String, now: Long): GoalActionResult {
        if (existing == null) {
            return GoalActionResult.Error("No goal exists in this conversation. Call create_goal first.")
        }
        val status = normalizeUpdateStatus(rawStatus)
            ?: return GoalActionResult.Error(
                "Unknown status \"$rawStatus\". Use \"progress\" (record a checkpoint), \"complete\" (verified done) or \"blocked\" (cannot proceed).",
            )
        val summary = rawSummary.trim()
        if (existing.status == GoalStatus.COMPLETE || existing.status == GoalStatus.BLOCKED) {
            return GoalActionResult.Error(
                "The goal is already ${existing.status}; nothing to update. " +
                    "Only create a new goal if the user starts a new long-running task.",
            )
        }
        return when (status) {
            GoalStatus.COMPLETE -> {
                if (summary.isEmpty()) {
                    return GoalActionResult.Error(
                        "update_goal(status=\"complete\") requires summary with concrete evidence that the objective was actually verified " +
                            "(for example: file path, command output, test result, or the user-visible outcome). Call update_goal again with the evidence.",
                    )
                }
                val updated = existing.copy(status = GoalStatus.COMPLETE, outcome = summary.take(600), updatedAt = now)
                GoalActionResult.Ok(
                    updated,
                    "Goal marked complete.\nOutcome: ${updated.outcome}\n" +
                        "No further auto-continuation will happen. Give the user a concise final report of what was achieved and the evidence.",
                )
            }
            GoalStatus.BLOCKED -> {
                if (summary.isEmpty()) {
                    return GoalActionResult.Error(
                        "update_goal(status=\"blocked\") requires summary explaining exactly what is blocking progress and what the user needs to do.",
                    )
                }
                val updated = existing.copy(status = GoalStatus.BLOCKED, outcome = summary.take(600), updatedAt = now)
                GoalActionResult.Ok(
                    updated,
                    "Goal marked blocked.\nReason: ${updated.outcome}\n" +
                        "Auto-continuation stops. Explain the blocker to the user and what they need to do next.",
                )
            }
            else -> {
                if (existing.status != GoalStatus.ACTIVE) {
                    return GoalActionResult.Error("The goal is ${existing.status}; progress can only be recorded while it is active.")
                }
                if (summary.isEmpty()) {
                    return GoalActionResult.Error("update_goal(status=\"progress\") requires summary with a one-line checkpoint of what was done.")
                }
                val updated = existing.copy(progress = summary.take(600), updatedAt = now)
                GoalActionResult.Ok(
                    updated,
                    "Progress recorded: ${updated.progress}\nAuto-continuations used: ${updated.continuationTurns}/${updated.maxTurns}.",
                )
            }
        }
    }

    /**
     * 自动续跑判定：返回 (要写回的 goal, 给模型的隐藏提醒)。
     * - 不是 active → (原 goal, null)；
     * - 预算已用尽 → 自动暂停（pauseReason = budget），不续跑；
     * - 否则消耗一次预算并生成提醒。
     */
    fun nextContinuation(existing: Goal?, now: Long): Pair<Goal?, String?> {
        if (existing == null || existing.status != GoalStatus.ACTIVE) return existing to null
        if (existing.continuationTurns >= existing.maxTurns) {
            return existing.copy(
                status = GoalStatus.PAUSED,
                pauseReason = GoalPauseReason.BUDGET,
                updatedAt = now,
            ) to null
        }
        val next = existing.copy(continuationTurns = existing.continuationTurns + 1, updatedAt = now)
        return next to GoalPrompts.continuationReminder(next)
    }

    /** 暂停一个 active 目标；其它状态原样返回。 */
    fun pause(existing: Goal?, reason: String, now: Long): Goal? {
        if (existing == null || existing.status != GoalStatus.ACTIVE) return existing
        return existing.copy(status = GoalStatus.PAUSED, pauseReason = reason, updatedAt = now)
    }

    /** 恢复暂停的目标：状态回到 active 并重置自动续跑预算；非 paused 原样返回。 */
    fun resume(existing: Goal?, now: Long): Goal? {
        if (existing == null || existing.status != GoalStatus.PAUSED) return existing
        return existing.copy(status = GoalStatus.ACTIVE, pauseReason = "", continuationTurns = 0, updatedAt = now)
    }

    /** /goal 命令输出用的中文一句话状态。 */
    fun describe(goal: Goal?): String = when {
        goal == null -> "当前没有持续目标"
        goal.status == GoalStatus.ACTIVE ->
            "持续目标进行中：${goal.objective}（自动续跑 ${goal.continuationTurns}/${goal.maxTurns}）"
        goal.status == GoalStatus.PAUSED ->
            "持续目标已暂停：${goal.objective}（可用 /goal resume 继续）"
        goal.status == GoalStatus.BLOCKED ->
            "持续目标已受阻：${goal.objective} — ${goal.outcome}"
        goal.status == GoalStatus.COMPLETE ->
            "持续目标已完成：${goal.objective} — ${goal.outcome}"
        else -> "持续目标：${goal.objective}"
    }
}

/** 持续目标给模型看的提示词文本（英文，与其它系统提示保持一致；不进界面词典）。 */
internal object GoalPrompts {

    private fun pauseReasonText(reason: String): String = when (reason) {
        GoalPauseReason.USER_STOP -> "the user stopped the run"
        GoalPauseReason.USER_COMMAND -> "paused by the user (/goal pause)"
        GoalPauseReason.BUDGET -> "the auto-continuation budget was used up"
        else -> "paused"
    }

    /** 每轮动态附注里的目标块：active 时给完整约束与收尾要求；其余状态只给简短状态，避免误导模型继续。 */
    fun contextBlock(goal: Goal): String = when (goal.status) {
        GoalStatus.ACTIVE -> buildString {
            appendLine("[Goal · active]")
            appendLine("Objective: ${goal.objective}")
            if (goal.constraints.isNotBlank()) appendLine("Constraints: ${goal.constraints}")
            appendLine("Progress: ${goal.progress.ifBlank { "(no checkpoint recorded yet)" }}")
            appendLine("Auto-continuations used: ${goal.continuationTurns}/${goal.maxTurns}")
            append(
                "Keep working toward this objective — it survives context compaction and restarts, and when you stop before it is done " +
                    "the system continues you automatically. Record milestones with update_goal(status=\"progress\", summary=\"...\"); " +
                    "call update_goal(status=\"complete\", summary=\"<concrete evidence>\") only after verifying the result; " +
                    "call update_goal(status=\"blocked\", summary=\"<reason>\") only when you truly cannot proceed without the user.",
            )
        }
        GoalStatus.PAUSED -> buildString {
            appendLine("[Goal · paused]")
            appendLine("Objective: ${goal.objective}")
            if (goal.constraints.isNotBlank()) appendLine("Constraints: ${goal.constraints}")
            appendLine("Progress: ${goal.progress.ifBlank { "(none)" }}")
            append(
                "This goal is paused (${pauseReasonText(goal.pauseReason)}). Do not auto-continue or work on it unless the user explicitly " +
                    "asks you to continue in this message, or resumes it (/goal resume).",
            )
        }
        GoalStatus.BLOCKED -> buildString {
            appendLine("[Goal · blocked]")
            appendLine("Objective: ${goal.objective}")
            append("Blocked reason: ${goal.outcome.ifBlank { "(not given)" }}\nThis goal is blocked and no longer auto-continues; wait for the user's guidance.")
        }
        GoalStatus.COMPLETE -> buildString {
            appendLine("[Goal · complete]")
            appendLine("Objective: ${goal.objective}")
            append("Outcome: ${goal.outcome.ifBlank { "(not given)" }}\nThis goal is complete and no longer auto-continues; do not resume it unless the user asks for more work.")
        }
        else -> ""
    }

    /** 自动续跑的隐藏提醒（goal.continuationTurns 已计入本次）。 */
    fun continuationReminder(goal: Goal): String {
        val turn = goal.continuationTurns
        val remaining = (goal.maxTurns - turn).coerceAtLeast(0)
        return buildString {
            appendLine("[Goal · auto-continuation $turn/${goal.maxTurns}]")
            appendLine(
                "You stopped before the active goal was finished, so the system is continuing you automatically. " +
                    "Pick the goal up right where you left off — do not restart from scratch, do not repeat the plan, " +
                    "and do not ask the user unless you are truly blocked.",
            )
            appendLine("Objective: ${goal.objective}")
            if (goal.constraints.isNotBlank()) appendLine("Constraints: ${goal.constraints}")
            appendLine("Last checkpoint: ${goal.progress.ifBlank { "(none)" }}")
            append(
                "Auto-continuations remaining after this one: $remaining. When the objective is achieved and verified, " +
                    "call update_goal(status=\"complete\", summary=\"<concrete evidence>\"); if you genuinely cannot proceed, " +
                    "call update_goal(status=\"blocked\", summary=\"<reason>\"). Otherwise take the next concrete step now.",
            )
        }
    }
}