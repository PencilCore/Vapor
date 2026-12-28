// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

/** 运行中排队等待自动发送的一条用户消息。 */
data class QueuedMessage(
    val id: Long,
    /** 用户消息气泡显示的原始文本（模板命令保留原样）。 */
    val text: String,
    /** 真正发给模型的提示词（模板展开 + 文本附件正文拼接后）。 */
    val prompt: String,
    /** 随消息一起发送的图片 / 文件附件。 */
    val attachments: List<ChatAttachment> = emptyList(),
    /** 立即插话：当前轮次中止后优先发出这条消息。 */
    val immediateInterrupt: Boolean = false,
)

/** 把排队消息撤回输入框的一次性请求；[seq] 单调递增，输入框据此同步一次文案。 */
data class QueueRecall(
    val seq: Long,
    val text: String,
)

/**
 * 会话内「排队发送 / 立即插话」的纯状态转换器。
 *
 * - 排队发送追加到队尾，当前轮次自然结束后按 FIFO 顺序自动发出；
 * - 立即插话放到队首并打断当前轮次，当前轮次收尾后优先发出这条；
 * - 用户主动点停止时保留队列不自动发出，避免想停下时后续排队指令继续跑起来。
 */
internal object ChatQueueReducer {

    /** 新消息入队；[QueuedMessage.immediateInterrupt] 为真时置于队首并清除其余条目的插话标记。 */
    fun enqueue(current: List<QueuedMessage>, item: QueuedMessage): List<QueuedMessage> =
        if (item.immediateInterrupt) {
            listOf(item) + current.map { it.copy(immediateInterrupt = false) }
        } else {
            current + item
        }

    /** 把队列里的指定消息提升为立即插话（队首 + 插话标记），其余条目恢复正常排队。 */
    fun promoteToInterrupt(current: List<QueuedMessage>, id: Long): List<QueuedMessage> {
        val target = current.firstOrNull { it.id == id } ?: return current
        val rest = current.filterNot { it.id == id }.map { it.copy(immediateInterrupt = false) }
        return listOf(target.copy(immediateInterrupt = true)) + rest
    }

    /**
     * 一轮运行收尾后决定是否自动发出下一条：
     * - 队首是插话消息：无论本轮是否由用户停止，都立即发出；
     * - 用户主动点停止（[stoppedByUser]）：保留剩余队列，不自动发出；
     * - 其余正常结束：弹出队首消息自动发出。
     */
    fun pollNextAfterRun(
        current: List<QueuedMessage>,
        stoppedByUser: Boolean,
    ): Pair<List<QueuedMessage>, QueuedMessage?> {
        val first = current.firstOrNull() ?: return current to null
        if (!first.immediateInterrupt && stoppedByUser) {
            return current.map { it.copy(immediateInterrupt = false) } to null
        }
        val remaining = current.drop(1).map { it.copy(immediateInterrupt = false) }
        return remaining to first.copy(immediateInterrupt = false)
    }

    /** 撤回排队消息时的输入框文案合并：已有草稿保留，排队内容换行追加在后面。 */
    fun mergeRecallText(currentInput: String, recalled: String): String = when {
        currentInput.isBlank() -> recalled
        recalled.isBlank() -> currentInput
        else -> currentInput.trimEnd() + "\n" + recalled
    }

    /** 队列条目的一行预览文案：优先正文，没有正文时退回附件计数占位。 */
    fun previewText(item: QueuedMessage): String {
        val singleLine = item.text.replace(WHITESPACE_REGEX, " ").trim()
        if (singleLine.isNotEmpty()) return singleLine
        val images = item.attachments.count { it.isImage }
        val files = item.attachments.count { it.isFile }
        return when {
            images > 0 && files > 0 -> "[$images 张图片 · $files 个文件]"
            images > 0 -> "[$images 张图片]"
            files > 0 -> "[$files 个文件]"
            else -> ""
        }
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}