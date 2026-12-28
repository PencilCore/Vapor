// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import kotlinx.serialization.Serializable

/** 自动化 · 学习：录制到的一步操作 + 当时的界面树（持久化用）。 */
@Serializable
data class LearnStepRecord(
    /** 1 开始的步骤序号。 */
    val index: Int = 0,
    /** 该步骤发生时的录制时间（已扣除暂停时长，毫秒）。 */
    val atMs: Long = 0L,
    /** click / long_click / input / scroll / window / page */
    val action: String = "",
    /** 点击 / 长按 / 输入 / 滑动 / 切换 / 页面 */
    val actionLabel: String = "",
    val packageName: String = "",
    val appName: String = "",
    val pageTitle: String = "",
    val target: String = "",
    /** 这一步的完整描述，如 点击「搜索」。 */
    val detail: String = "",
    val viewId: String? = null,
    val className: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    /** 当时的界面树（已按预算截断）；[treeReuse] 为 true 表示与上一步相同、这里为空。 */
    val tree: String = "",
    val treeReuse: Boolean = false,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val hasBounds: Boolean get() = right > left && bottom > top
}

/** 总结出来的一步：App + 动作 + 对象 + 一句话描述。 */
@Serializable
data class LearnSummaryStep(
    val app: String = "",
    val action: String = "",
    val target: String = "",
    val text: String = "",
)

/** 模型总结出的清晰步骤清单。 */
@Serializable
data class LearnSummary(
    val title: String = "",
    val goal: String = "",
    val steps: List<LearnSummaryStep> = emptyList(),
    val notes: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val summarizedAt: Long = 0L,
)

/** 一次学习记录：录制到的步骤 + 用户介绍 + 总结结果。 */
@Serializable
data class LearnSession(
    val id: String,
    val createdAt: Long,
    val durationMs: Long,
    val steps: List<LearnStepRecord> = emptyList(),
    /** 用户对这次操作的介绍（想做什么、期望结果、注意事项）。 */
    val intro: String = "",
    /** recorded = 已录制待总结；summarized = 已总结为步骤。 */
    val status: String = "recorded",
    val summary: LearnSummary? = null,
    /** 总结后存入经验库的经验卡 id（供用户在经验库勾选注入）。 */
    val experienceId: String? = null,
) {
    val summarized: Boolean get() = summary != null && summary.steps.isNotEmpty()
}