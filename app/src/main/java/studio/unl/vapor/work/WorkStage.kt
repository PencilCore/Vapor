// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

/**
 * 思考过程条顶部显示的一行阶段状态：只看本地已有的流式信号（思考流、工具步骤、正文流）推导，
 * 不追加提示词、不额外调用模型，因此没有额外的模型开销。
 */
internal enum class WorkStage {
    /** 已发出请求，还没有思考 / 工具 / 正文产出。 */
    Waiting,

    /** 模型正在流式思考，当前没有在跑的工具。 */
    Thinking,

    /** 有工具调用正在执行。 */
    UsingTool,

    /** 上一步工具已返回结果，等待模型继续下一轮。 */
    AwaitingToolResult,

    /** 工具已结束，正文正在流式输出。 */
    Answering,

    /** 一轮已经结束。 */
    Done,
}

/** 运行中阶段文案的硬上限（包含结尾的省略号）：360dp 宽屏、13.5sp 字号约可放下 20 字，留余量取 18。 */
internal const val WORK_STAGE_TEXT_MAX = 18

/** 顶部摘要显示模型阶段正文时的最大行数，最多一行，超出按省略号截断。 */
internal const val WORK_STAGE_PHASE_LINES = 1

private val StageWhitespace = Regex("\\s+")

/** 判定当前所处阶段；只看已有信号，不解析文案、不请求模型。 */
internal fun detectWorkStage(
    pending: Boolean,
    thinkingStreaming: Boolean,
    runningTool: ToolStep?,
    answering: Boolean,
    tools: List<ToolStep> = emptyList(),
): WorkStage = when {
    !pending -> WorkStage.Done
    runningTool != null -> WorkStage.UsingTool
    answering -> WorkStage.Answering
    thinkingStreaming -> WorkStage.Thinking
    tools.any { it.status != ToolStatus.Running } -> WorkStage.AwaitingToolResult
    else -> WorkStage.Waiting
}

/**
 * 阶段状态的一行文案；[WorkStage.Done] 由调用方展示统计摘要，返回 null。
 * 文案保持克制：思考阶段不把模型内部独白搬进摘要行，工具阶段只显示「工具中文名 · 关键参数」，
 * 不再从思考里摘「打算：…」式拟人小结（与下一行工具标题重复）。全部取自本地已有数据，不调用模型。
 */
internal fun workStageLine(
    stage: WorkStage,
    runningTool: ToolStep?,
): String? = when (stage) {
    WorkStage.Waiting -> "等待模型回复…"
    WorkStage.Thinking -> "思考中…"
    WorkStage.UsingTool -> runningTool?.let(::toolStageLine) ?: "调用工具…"
    WorkStage.AwaitingToolResult -> "等待工具结果…"
    WorkStage.Answering -> "生成中…"
    WorkStage.Done -> null
}

/** 工具阶段：只显示「工具中文名 · 关键参数」，保证永远有一行可显示。 */
internal fun toolStageLine(step: ToolStep): String {
    val title = toolTitle(step.toolName)
    val detail = toolStepSummary(step).takeIf { it.isNotBlank() && it != title }
    return if (detail == null) "调用 $title" else "调用 $title · $detail"
}

/** 把阶段文案压成单行并限制长度：超过 [max] 个字符时截断并以省略号收尾。 */
internal fun clipStageText(raw: String, max: Int = WORK_STAGE_TEXT_MAX): String {
    val oneLine = raw.replace(StageWhitespace, " ").trim()
    if (max <= 1) return oneLine.take(max)
    if (oneLine.length <= max) return oneLine
    return oneLine.take(max - 1).trimEnd() + "…"
}