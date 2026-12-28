// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.SystemMessage
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.ThinkingContent
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolResultMessage
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage

/**
 * 点击「继续」时注入给模型的续写指令。
 * 只进入模型上下文，不显示成用户气泡；要求模型贴着已输出内容的末尾接着写，避免整段重新生成。
 */
internal const val CONTINUE_INSTRUCTION =
    "Continue writing from exactly where your last reply stopped; do not repeat what was already output and do not start over; keep the user's language."

/** 「继续」在转录层面的处理结果。 */
internal enum class ContinuePlan {
    /** 转录停在工具结果上：直接让 Agent 循环接着跑，不需要额外提示。 */
    ResumeFromTool,

    /** 保留已经输出的部分内容，追加续写指令后从断点接着生成。 */
    ContinueFromPartial,

    /** 没有任何可承接的输出（失败前一个 token 都没产生）：退化为整轮重试。 */
    RetryFresh,
}

internal data class ContinuePreparation(
    val plan: ContinuePlan,
    val messages: List<AgentMessage>,
)

/** 续写时把新一段输出拼回已经展示过的正文（模型负责在断点处自然衔接，这里只做原始拼接）。 */
internal fun appendContinuationText(base: String, addition: String): String = when {
    addition.isEmpty() -> base
    base.isEmpty() -> addition
    else -> base + addition
}

/**
 * 同一轮工具循环里模型分多段输出的正文依次拼进同一条助手气泡：
 * 每段是独立的一次模型请求（如调用工具前的说明、工具后的阶段小结），之间用空行隔开，
 * 避免后一段流式输出开始时把前面已经显示过的正文覆盖掉。
 */
internal fun appendSegmentText(base: String, addition: String): String = when {
    addition.isEmpty() -> base
    base.isEmpty() -> addition
    base.endsWith("\n") || addition.startsWith("\n") -> base + addition
    else -> base + "\n\n" + addition
}

/**
 * 续写时把新一段思考拼到已有思考后面。
 *
 * 「继续」之后模型经常会把已经想过的内容从头再想一遍（有的服务商不回传 reasoning，模型看不到自己之前想过什么），
 * 直接 `base + "\n\n" + addition` 会让同一段思考在气泡里出现两遍；而流式期间每来一个字就重算一次，
 * 这里按「同一段思考只保留一份」合并：
 * - 新思考与已有思考相同 / 还只是已有思考的前缀或结尾重述 → 保留已有那份，不再追加；
 * - 新思考从已有思考的开头重述后继续往下写 → 只补新增的后半段；
 * - 已有思考的结尾与新思考的开头重叠（接着上一段结尾继续写）→ 合并重叠，只留一份；
 * - 其余情况才用空行隔开追加。
 */
internal fun appendContinuationThinking(base: String, addition: String): String {
    if (addition.isBlank()) return base
    if (base.isBlank()) return addition
    val existing = base.trimEnd()
    val incoming = addition.trim()
    if (existing.isEmpty()) return addition
    if (incoming == existing) return existing
    // 从已有思考的开头重述后又继续往下写：把重述的部分合并掉，只留新增内容。
    if (incoming.startsWith(existing)) return existing + incoming.substring(existing.length)
    // 还在重述已有思考（是它的前缀，或只是它结尾的一段）：先不重复展示。
    if (incoming.length >= MIN_THINKING_RESTATE_CHARS &&
        (existing.startsWith(incoming) || existing.endsWith(incoming))
    ) {
        return existing
    }
    // 已有思考的结尾与新思考的开头重叠：把重叠部分合并成一份。
    val overlap = thinkingOverlap(existing, incoming)
    if (overlap > 0) return existing + incoming.substring(overlap)
    return existing + "\n\n" + incoming
}

/** 判定「重述」与「结尾重叠」的最短长度：太短（一两个字）容易把正常的新思考误吞成重复。 */
private const val MIN_THINKING_RESTATE_CHARS = 4

/** 重叠合并的最短长度：至少要一小句重合才算「接着上一段结尾继续写」。 */
private const val MIN_THINKING_OVERLAP_CHARS = 8

/** 已有思考的后缀与新思考的前缀最长能对上多少字（只查末尾最多 [MAX_THINKING_OVERLAP_SCAN] 字，避免长文本上每帧全量扫描）。 */
private fun thinkingOverlap(existing: String, incoming: String): Int {
    val max = minOf(existing.length, incoming.length, MAX_THINKING_OVERLAP_SCAN)
    if (max < MIN_THINKING_OVERLAP_CHARS) return 0
    for (k in max downTo MIN_THINKING_OVERLAP_CHARS) {
        if (existing.regionMatches(existing.length - k, incoming, 0, k)) return k
    }
    return 0
}

private const val MAX_THINKING_OVERLAP_SCAN = 4096

/**
 * 为「继续」整理模型转录，保证它是真正的续写而不是重试：
 * - 摘掉转录末尾失败 / 中断 / 未完成的助手消息；
 * - 把已经流出的那部分正文与思考重新作为一条正常助手消息放回上下文，让模型看见自己写到了哪里；
 * - 追加一条 [CONTINUE_INSTRUCTION] 用户消息，让模型从断点继续；
 * - 如果转录本来就停在工具结果上（且没有半截正文），直接恢复工具循环即可；
 * - 如果没有任何已输出内容，返回 [ContinuePlan.RetryFresh] 交给整轮重试。
 *
 * [fallbackText] / [fallbackThinking] 是界面上仍保留的助手气泡内容：进程被终止后恢复时，
 * 转录里失败的那条助手消息已被清理，需要靠它们把界面已展示的部分补回模型上下文。
 */
internal fun prepareContinuation(
    transcript: List<AgentMessage>,
    fallbackText: String = "",
    fallbackThinking: String = "",
    api: String = "unknown",
    provider: String = "unknown",
    model: String = "unknown",
): ContinuePreparation {
    val messages = transcript.toMutableList()
    var failed: AssistantMessage? = null
    while (true) {
        val last = messages.lastOrNull()
        if (last is AssistantMessage && last.isIncomplete()) {
            if (failed == null) failed = last
            messages.removeAt(messages.lastIndex)
        } else {
            break
        }
    }
    if (messages.isEmpty() || messages.last() is SystemMessage) {
        return ContinuePreparation(ContinuePlan.RetryFresh, transcript)
    }
    repairDanglingToolCalls(messages)

    val tail = messages.last()
    val tailIsContinuePrompt = tail is UserMessage && tail.text == CONTINUE_INSTRUCTION
    val tailIsAssistant = tail is AssistantMessage

    var carryText = failed?.textContent.orEmpty()
    var carryThinking = failed?.reasoningContent.orEmpty()

    // 失败消息本身没留下内容（被取消的中止帧、或进程重启后失败消息已被清掉）：
    // 只能从界面上仍保留的半截气泡把已展示的正文 / 思考补回模型上下文。
    if (!tailIsAssistant && carryText.isBlank() && carryThinking.isBlank()) {
        if (tailIsContinuePrompt) {
            // 上次继续已经流出了一部分又失败 / 被杀：只补「上一次继续指令之后新增的那一段」。
            val promptIndex = messages.indexOfLast { it is UserMessage && it.text == CONTINUE_INSTRUCTION }
            val previous = messages.subList(0, promptIndex.coerceAtLeast(0))
                .lastOrNull { it is AssistantMessage } as? AssistantMessage
            val previousText = previous?.textContent.orEmpty()
            val previousThinking = previous?.reasoningContent.orEmpty()
            carryText = when {
                previousText.isNotEmpty() && fallbackText.startsWith(previousText) -> fallbackText.removePrefix(previousText)
                else -> fallbackText
            }
            carryThinking = when {
                previousThinking.isNotEmpty() && fallbackThinking.startsWith(previousThinking) ->
                    fallbackThinking.removePrefix(previousThinking).trimStart()
                else -> fallbackThinking
            }
        } else {
            carryText = fallbackText
            carryThinking = fallbackThinking
        }
    }

    if (carryText.isBlank() && carryThinking.isBlank()) {
        return when {
            tail is ToolResultMessage -> ContinuePreparation(ContinuePlan.ResumeFromTool, messages)
            tailIsContinuePrompt -> ContinuePreparation(ContinuePlan.ContinueFromPartial, messages)
            tailIsAssistant -> {
                messages.add(UserMessage.ofText(CONTINUE_INSTRUCTION))
                ContinuePreparation(ContinuePlan.ContinueFromPartial, messages)
            }
            else -> ContinuePreparation(ContinuePlan.RetryFresh, transcript)
        }
    }

    if (!tailIsAssistant) {
        val content = buildList {
            if (carryThinking.isNotBlank()) add(ThinkingContent(carryThinking))
            if (carryText.isNotBlank()) add(TextContent(carryText))
        }
        messages.add(
            AssistantMessage(
                content = content,
                api = api,
                provider = provider,
                model = model,
                usage = failed?.usage ?: Usage.EMPTY,
                stopReason = StopReason.STOP,
                timestamp = failed?.timestamp ?: System.currentTimeMillis(),
            ),
        )
    }
    val last = messages.lastOrNull()
    if (!(last is UserMessage && last.text == CONTINUE_INSTRUCTION)) {
        messages.add(UserMessage.ofText(CONTINUE_INSTRUCTION))
    }
    return ContinuePreparation(ContinuePlan.ContinueFromPartial, messages)
}

/**
 * 末尾的助手消息声明了工具调用，却缺少对应的 tool 结果（工具执行到一半被杀 / 被停止）。
 * 给没回来的调用补一条占位错误结果：否则续写请求里会带着没有配对 tool 消息的 tool_calls，
 * 服务端直接 400 拒绝，点「继续」就变成一次必定失败的请求。
 */
private fun repairDanglingToolCalls(messages: MutableList<AgentMessage>) {
    val lastAssistantIndex = messages.indexOfLast { it is AssistantMessage }
    if (lastAssistantIndex < 0) return
    val lastAssistant = messages[lastAssistantIndex] as AssistantMessage
    val calls = lastAssistant.content.filterIsInstance<ToolCallContent>()
    if (calls.isEmpty()) return
    val tail = messages.subList(lastAssistantIndex + 1, messages.size)
    // 只处理紧跟在后面的这一批工具结果；后面已经接了新的用户 / 助手消息就不动它。
    if (tail.any { it !is ToolResultMessage }) return
    val answered = tail.filterIsInstance<ToolResultMessage>().map { it.toolCallId }.toSet()
    for (call in calls) {
        if (call.id in answered) continue
        messages.add(
            ToolResultMessage(
                toolCallId = call.id,
                toolName = call.name,
                content = listOf(TextContent("Tool execution was interrupted; no result was returned.")),
                isError = true,
                timestamp = lastAssistant.timestamp,
            ),
        )
    }
}

private fun AssistantMessage.isIncomplete(): Boolean =
    stopReason == StopReason.ERROR ||
        stopReason == StopReason.ABORTED ||
        stopReason == StopReason.PENDING ||
        stopReason == StopReason.OUTPUT_ANOMALY