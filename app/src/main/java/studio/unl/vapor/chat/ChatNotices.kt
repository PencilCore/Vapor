// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.runtime.Immutable

/** 聊天流里系统通知的类别。 */
enum class NoticeKind {
    /** 模型请求失败后的自动重试：进行中、成功或放弃。 */
    ModelRetry,

    /** 本轮运行因为错误提前结束。 */
    RuntimeFailed,

    /** 本轮运行被意外中断（不是用户主动停止）。 */
    Interrupted,

    /** 回答写到了模型输出上限，被正常截断（finish_reason=length）。 */
    Truncated,

    /** 模型正常结束（finish_reason=stop），但回复停在冒号 / 省略号等半句话上，也没再调用工具。 */
    Incomplete,

    /** 用户主动停止生成。 */
    Stopped,

    /** 运行正常结束，但没有返回任何文字。 */
    EmptyResult,

    /** 模型输出异常：重复截断、工具调用熔断、内容拦截等。 */
    OutputAnomaly,
}

/** 展示在消息流里的系统通知；与普通对话消息分开建模，不进入模型上下文。 */
@Immutable
data class ChatNotice(
    val kind: NoticeKind,
    /** 原始错误信息或补充说明。 */
    val detail: String? = null,
    /** 提炼后的短错误码，失败详情里展示。 */
    val failureCode: String? = null,
    /** 重试类通知：当前第几次尝试 / 最大尝试次数。 */
    val attempt: Int = 0,
    val maxAttempts: Int = 0,
    /** 重试仍在进行中（标题带扫光）。 */
    val retrying: Boolean = false,
    /** 重试后拿到正常响应。 */
    val retryRecovered: Boolean = false,
) {
    /** 失败 / 中断可以像工具详情那样在行内展开完整错误信息。 */
    val hasDetail: Boolean
        get() = kind == NoticeKind.RuntimeFailed ||
            kind == NoticeKind.Interrupted ||
            kind == NoticeKind.OutputAnomaly

    private val anomalyAllowsContinue: Boolean
        get() = kind == NoticeKind.OutputAnomaly &&
            failureCode != "CONTENT_FILTER" &&
            failureCode != "OUTPUT_EMPTY"

    /** 可以“继续”从断点接着跑：失败、意外中断、主动停止、长度截断都保留了可续写的半截输出。 */
    val canContinue: Boolean
        get() = kind == NoticeKind.RuntimeFailed ||
            kind == NoticeKind.Interrupted ||
            kind == NoticeKind.Stopped ||
            kind == NoticeKind.Truncated ||
            kind == NoticeKind.Incomplete ||
            anomalyAllowsContinue

    /** 可以“重试”从头重跑本轮。 */
    val canRetry: Boolean
        get() = kind == NoticeKind.RuntimeFailed ||
            kind == NoticeKind.Interrupted ||
            kind == NoticeKind.Stopped ||
            kind == NoticeKind.EmptyResult ||
            kind == NoticeKind.Truncated ||
            kind == NoticeKind.Incomplete ||
            kind == NoticeKind.OutputAnomaly

    val title: String
        get() = when (kind) {
            NoticeKind.ModelRetry -> when {
                retrying -> "模型请求失败，正在重试（第 $attempt/$maxAttempts 次）"
                retryRecovered -> "模型请求已重试成功（第 $attempt/$maxAttempts 次）"
                else -> "已重试 $attempt 次仍然失败"
            }
            NoticeKind.RuntimeFailed -> "本轮运行失败"
            NoticeKind.Interrupted -> "任务已中断"
            NoticeKind.Truncated -> "回答达到长度上限，已截断"
            NoticeKind.Incomplete -> "回复似乎没写完，已停在半句"
            NoticeKind.Stopped -> "已停止生成"
            NoticeKind.EmptyResult -> "运行已结束，但没有返回文字"
            NoticeKind.OutputAnomaly -> when (failureCode) {
                "OUTPUT_REPEATED_TEXT" -> "检测到模型输出重复，已截断"
                "OUTPUT_REPEATED_THINKING" -> "思考过程出现循环，已截断"
                "OUTPUT_REPEATED_TOOL_CALLS" -> "模型在原地重复调用工具，已停止"
                "CONTENT_FILTER" -> "回复被模型服务商拦截"
                "OUTPUT_EMPTY" -> "模型没有返回内容"
                "OUTPUT_GARBLED" -> "模型输出出现异常字符，已截断"
                else -> "模型输出异常，已截断"
            }
        }

    /** 行内补充说明：失败时是压成一行后的错误原文。 */
    val caption: String?
        get() = when (kind) {
            NoticeKind.RuntimeFailed, NoticeKind.Interrupted -> detail?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let(ChatFailures::oneline)
            NoticeKind.EmptyResult -> "可以重试一次，或换一种说法再问"
            NoticeKind.Truncated, NoticeKind.Incomplete -> "可以点继续接着写，或重试重新生成"
            NoticeKind.OutputAnomaly -> when (failureCode) {
                "CONTENT_FILTER" -> "可以重试重新生成"
                "OUTPUT_REPEATED_TOOL_CALLS" -> "可以重试，或换一种方式描述任务"
                "OUTPUT_EMPTY" -> "可以重试一次，或换一种说法再问"
                else -> "可以点继续接着写，或重试重新生成"
            }
            NoticeKind.Stopped, NoticeKind.ModelRetry -> null
        }

    /** 长按复制、展开详情里的复制按钮使用的完整文本。 */
    fun toCopyText(): String = buildString {
        append(title)
        failureCode?.takeIf { it.isNotBlank() }?.let {
            append("\n错误码：")
            append(it)
        }
        detail?.trim()?.takeIf { it.isNotEmpty() }?.let {
            append('\n')
            append(it)
        }
    }
}

/** 从错误原文里提炼错误码与单行摘要。 */
internal object ChatFailures {
    private val HTTP_STATUS = Regex("""\bHTTP\s+(\d{3})\b""", RegexOption.IGNORE_CASE)
    private val QUALIFIED_CLASS = Regex("""^([A-Za-z_][\w$]*(?:\.[A-Za-z_][\w$]*)+)(?::|$)""")

    fun codeOf(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return "UNKNOWN"
        HTTP_STATUS.find(text)?.let { return "HTTP ${it.groupValues[1]}" }
        if (text.contains("content filter", ignoreCase = true)) return "CONTENT_FILTER"
        if (text.contains("aborted", ignoreCase = true)) return "ABORTED"
        QUALIFIED_CLASS.find(text)?.let { match ->
            return match.groupValues[1].substringAfterLast('.')
        }
        return "REQUEST_FAILED"
    }

    /** 把多行错误压成单行，方便在通知行里用 1~2 行展示。 */
    fun oneline(raw: String): String =
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
}