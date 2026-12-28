// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.ui.graphics.vector.ImageVector

/** 单次工具调用的生命周期状态。 */
enum class ToolStatus { Running, Success, Failed }

/**
 * 界面展示一个工具调用节点所需的快照。
 * [leadThinking] 记录产生这个调用的那一轮思考过程，用于恢复时间线里位于调用前的独立思考块。
 */
data class ToolStep(
    val callId: String,
    val toolName: String,
    val argumentsSummary: String,
    val command: String? = null,
    val resultSummary: String? = null,
    val status: ToolStatus = ToolStatus.Running,
    val durationMs: Long? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val leadThinking: String = "",
    /** 该次工具调用产生的截图 / 图片（本地文件绝对路径）：直接渲染在对应工具节点之后，进入消息流。 */
    val images: List<String> = emptyList(),
)

internal fun toolDisplayName(name: String): String = toolTitle(name)

internal fun toolVisual(toolId: String): ImageVector = toolGlyph(toolId)

/** 时间线节点配色阶段。 */
internal enum class StepPhase { Busy, Complete, Error }

internal val ToolStatus.displayPhase: StepPhase
    get() = when (this) {
        ToolStatus.Running -> StepPhase.Busy
        ToolStatus.Failed -> StepPhase.Error
        ToolStatus.Success -> StepPhase.Complete
    }

/** 工作过程里的一行节点：独立思考块，或一次工具调用。 */
internal sealed interface WorkEntry {
    val stableKey: String

    data class Thought(
        override val stableKey: String,
        val content: String,
        val live: Boolean,
        val seconds: Int?,
    ) : WorkEntry

    data class Call(val step: ToolStep) : WorkEntry {
        override val stableKey: String get() = "call-${step.callId}"
    }
}

/**
 * 把一个回答的工作过程整理成时间线节点：思考与工具调用各自独立成行，
 * 按发生顺序交错排列——每次调用前的思考放在对应调用之前，末尾再放尚未归属的当前思考。
 * 同一步里的并行调用共享同一段前导思考，只展示一次。
 */
internal fun assembleEntries(
    thought: String,
    thoughtStreaming: Boolean,
    thoughtSeconds: Int?,
    calls: List<ToolStep>,
    thoughtKey: String,
): List<WorkEntry> {
    val result = ArrayList<WorkEntry>(calls.size * 2 + 1)
    var lastThought = ""
    calls.forEach { step ->
        val lead = step.leadThinking.trim()
        if (lead.isNotEmpty() && lead != lastThought) {
            result += WorkEntry.Thought("thought-${step.callId}", lead, live = false, seconds = null)
            lastThought = lead
        }
        result += WorkEntry.Call(step)
    }
    val tail = thought.trim()
    val duplicateTail = !thoughtStreaming && tail.isNotEmpty() && tail == lastThought
    if ((thought.isNotBlank() || thoughtStreaming) && !duplicateTail) {
        result += WorkEntry.Thought(thoughtKey, thought, thoughtStreaming, thoughtSeconds)
    }
    return result
}

/** 统计独立思考块数量：与 [assembleEntries] 保持一致的去重口径。 */
internal fun countThoughtBlocks(thinking: String, calls: List<ToolStep>): Int {
    var count = 0
    var lastThought = ""
    calls.forEach { step ->
        val lead = step.leadThinking.trim()
        if (lead.isNotEmpty() && lead != lastThought) {
            count++
            lastThought = lead
        }
    }
    val tail = thinking.trim()
    if (tail.isNotEmpty() && tail != lastThought) count++
    return count
}

internal data class WorkTally(
    val thoughtBlocks: Int,
    val toolCalls: Int,
    val toolFailures: Int,
)

/**
 * 完成后摘要里的统计片段：只留「工具 N 次」和真实出现过的失败数。
 * 思考段数不再放进摘要（原文「思考 N 次」把思考块数说成调用次数，且与思考块标题重复）；
 * 耗时由调用方放在最前面。
 */
internal fun WorkTally.describe(): String {
    val chunks = ArrayList<String>(2)
    if (toolCalls > 0) chunks += "工具 $toolCalls 次"
    if (toolFailures > 0) chunks += "$toolFailures 个失败"
    return chunks.joinToString(" · ")
}

/**
 * 工作过程顶部摘要显示的耗时（毫秒）：优先用本轮真实墙钟耗时 [recordedElapsedMs]（含思考 / 等待 / 工具）；
 * 只有旧消息没有记录过真实耗时时，才退回工具耗时之和。
 */
internal fun workHeaderElapsedMs(recordedElapsedMs: Long?, tools: List<ToolStep>): Long? =
    recordedElapsedMs?.takeIf { it >= 0L }
        ?: tools.mapNotNull { it.durationMs }.takeIf { it.isNotEmpty() }?.sum()