// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

/**
 * 自动化 · 学习的纯文本逻辑：时长格式化、把一次学习记录压成模型可读的摘要（介绍 + 步骤 + 界面树）。
 * 不依赖 Android / Compose，方便单测覆盖。
 */
internal object LearnText {
    private const val MAX_INTRO_CHARS = 800

    /** 录制时长显示：mm:ss；超过 1 小时为 h:mm:ss。 */
    fun formatDuration(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1000
        val minutes = totalSec / 60
        val seconds = totalSec % 60
        return if (minutes >= 60) {
            String.format("%d:%02d:%02d", minutes / 60, minutes % 60, seconds)
        } else {
            String.format("%02d:%02d", minutes, seconds)
        }
    }

    /** 学习记录的短标题：优先总结标题，其次用户介绍首行，最后用录制时间兜底（由界面传格式化时间）。 */
    fun shortTitle(session: LearnSession, fallback: String = "未命名学习"): String {
        session.summary?.title?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        session.intro.trim().lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }?.let { line ->
            return if (line.length <= 20) line else line.take(20) + "…"
        }
        return fallback
    }

    /**
     * 把「录制步骤 + 界面树 + 用户介绍」压成总结模型的输入文本，总长受 [maxChars] 约束。
     * 先保证每一步的标题行（含捕获到的应用名 / 页面 / 操作描述）全部进入摘要，再按剩余预算均分给界面树；
     * 避免早先「一棵大界面树吃满 8500 字、后面整条步骤被截掉」导致模型看不到后续步骤与正确应用名。
     */
    fun buildDigest(session: LearnSession, maxChars: Int = 12_000): String {
        val head = buildString {
            append("【用户介绍】\n")
            append(session.intro.trim().ifBlank { "（用户没有填写介绍，请根据录制的操作和界面树推断意图）" }.take(MAX_INTRO_CHARS)).append("\n\n")
            append("【录制信息】\n")
            append("时长 ").append(formatDuration(session.durationMs))
                .append("，共 ").append(session.steps.size).append(" 步\n\n")
            append("【录制到的操作（按时间顺序）】\n")
        }
        if (session.steps.isEmpty()) return (head + "（没有录到任何操作）\n").take(maxChars)

        val stepHeads = session.steps.map { step ->
            buildString {
                append('#').append(step.index).append(" [").append(step.actionLabel.ifBlank { step.action }).append("] ")
                append(step.appName.ifBlank { step.packageName })
                if (step.pageTitle.isNotBlank()) append("「").append(step.pageTitle.take(30)).append("」")
                append("：").append(step.detail.take(160))
                if (!step.viewId.isNullOrBlank()) append("（#").append(step.viewId).append("）")
                if (step.hasBounds) {
                    append(" @(").append(step.centerX).append(',').append(step.centerY).append(')')
                }
                append('\n')
            }
        }
        val stepTrees = session.steps.map { step ->
            when {
                step.treeReuse -> "  界面树：与上一步相同\n"
                step.tree.isBlank() -> ""
                else -> "  界面树：\n" + step.tree.lineSequence().joinToString("\n") { "  $it" } + "\n"
            }
        }
        val headsLength = stepHeads.sumOf { it.length }
        val remaining = maxChars - head.length - headsLength
        if (remaining <= 0) return (head + stepHeads.joinToString("")).take(maxChars).trimEnd()

        val treeCount = stepTrees.count { it.isNotEmpty() }
        val perTree = if (treeCount == 0) 0 else (remaining / treeCount).coerceAtMost(MAX_TREE_CHARS).coerceAtLeast(0)
        val sb = StringBuilder(head)
        session.steps.forEachIndexed { i, _ ->
            sb.append(stepHeads[i])
            val tree = stepTrees[i]
            if (tree.isEmpty() || perTree <= 120) return@forEachIndexed
            if (tree.length <= perTree) {
                sb.append(tree)
            } else {
                sb.append(tree.take(perTree - 24)).append("…（界面树已截断）\n")
            }
        }
        return sb.toString().trimEnd().take(maxChars)
    }

    private const val MAX_TREE_CHARS = 2_400
}