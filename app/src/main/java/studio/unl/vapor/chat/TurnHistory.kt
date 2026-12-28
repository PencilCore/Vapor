// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.data.TranscriptCodec
import studio.unl.vapor.ChatItem

/**
 * 历史轮次定位工具：从消息项找到所属轮次的用户消息起点，并在模型转录里定位同一轮的边界。
 * 重试 / 重新生成与删除历史轮次都用它来保证界面消息和模型上下文一起回退。
 */
internal object TurnHistory {

    /** 某个消息项所属轮次的用户消息下标（从该项向前找最近的一条 user 消息）；找不到返回 -1。 */
    fun anchorIndex(items: List<ChatItem>, itemId: Long): Int {
        val target = items.indexOfFirst { it.id == itemId }
        if (target < 0) return -1
        for (i in target downTo 0) {
            if (items[i].role == "user") return i
        }
        return -1
    }

    /** 该消息项所属轮次之后还有多少轮用户消息（用于确认框提示将删除多少轮）。 */
    fun laterTurnCount(items: List<ChatItem>, itemId: Long): Int {
        val anchor = anchorIndex(items, itemId)
        if (anchor < 0) return 0
        return items.drop(anchor + 1).count { it.role == "user" }
    }

    /**
     * 在模型转录里定位 [anchorOrdinal] 这一轮用户消息（[prompts] 是界面全部用户消息的提示词，按顺序）。
     *
     * 从后往前匹配：先把排在锚点之后的各轮用户消息从转录尾部一一跳过（不依赖被压缩掉的历史），
     * 再向前找锚点自己的提示词，返回它的下标（即本轮开始前的边界，截断时保留 `[0, index)`）。
     * 跳过继续生成的续写指令（文本不等于任何界面提示词）；找不到（例如该轮已被压缩成摘要）返回 -1。
     */
    fun transcriptUserIndex(
        transcript: List<AgentMessage>,
        prompts: List<String>,
        anchorOrdinal: Int,
    ): Int {
        if (anchorOrdinal !in prompts.indices) return -1
        var limit = transcript.size
        for (i in prompts.lastIndex downTo anchorOrdinal + 1) {
            val found = lastUserMessageIndex(transcript, prompts[i], limit)
            if (found >= 0) limit = found
        }
        return lastUserMessageIndex(transcript, prompts[anchorOrdinal], limit)
    }

    /**
     * 从后往前找文本等于 [text] 的用户消息。[text] 是落库的提示词原文；从转录存档恢复时图片块会被替换成
     * [TranscriptCodec.OMITTED_IMAGE_TEXT] 文本，所以带图片的那一轮末尾允许多出若干个这样的占位文本。
     */
    private fun lastUserMessageIndex(
        transcript: List<AgentMessage>,
        text: String,
        limit: Int,
    ): Int {
        for (i in limit - 1 downTo 0) {
            val message = transcript[i]
            if (message is UserMessage && matchesPrompt(message.text, text)) return i
        }
        return -1
    }

    private fun matchesPrompt(messageText: String, prompt: String): Boolean {
        if (messageText == prompt) return true
        if (!messageText.startsWith(prompt)) return false
        val tail = messageText.substring(prompt.length)
        if (tail.isEmpty()) return false
        val token = TranscriptCodec.OMITTED_IMAGE_TEXT
        if (tail.length % token.length != 0) return false
        return tail == token.repeat(tail.length / token.length)
    }
}