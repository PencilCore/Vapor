// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatQueueTest {

    private fun item(id: Long, text: String = "msg$id", interrupt: Boolean = false) = QueuedMessage(
        id = id,
        text = text,
        prompt = text,
        immediateInterrupt = interrupt,
    )

    private fun attachment(id: String, kind: String) = ChatAttachment(id = id, kind = kind, name = "$id.bin")

    @Test
    fun enqueueAppendsToTail() {
        val queue = listOf(item(1), item(2))
        val next = ChatQueueReducer.enqueue(queue, item(3))
        assertEquals(listOf(1L, 2L, 3L), next.map { it.id })
        assertTrue(next.none { it.immediateInterrupt })
    }

    @Test
    fun enqueueInterruptGoesToHeadAndClearsOtherFlags() {
        val queue = listOf(item(1, interrupt = true), item(2))
        val next = ChatQueueReducer.enqueue(queue, item(3, interrupt = true))
        assertEquals(listOf(3L, 1L, 2L), next.map { it.id })
        assertEquals(listOf(true, false, false), next.map { it.immediateInterrupt })
    }

    @Test
    fun promoteMovesTargetToHeadAndClearsOtherFlags() {
        val queue = listOf(item(1, interrupt = true), item(2), item(3))
        val next = ChatQueueReducer.promoteToInterrupt(queue, 3)
        assertEquals(listOf(3L, 1L, 2L), next.map { it.id })
        assertEquals(listOf(true, false, false), next.map { it.immediateInterrupt })
        // 未知 id 不改动队列
        assertEquals(next, ChatQueueReducer.promoteToInterrupt(next, 99))
    }

    @Test
    fun pollAfterNormalRunPopsHead() {
        val queue = listOf(item(1), item(2, interrupt = true), item(3))
        val (remaining, next) = ChatQueueReducer.pollNextAfterRun(queue, stoppedByUser = false)
        assertEquals(1L, next?.id)
        assertEquals(false, next?.immediateInterrupt)
        assertEquals(listOf(2L, 3L), remaining.map { it.id })
        assertTrue(remaining.none { it.immediateInterrupt })
    }

    @Test
    fun pollAfterUserStopKeepsQueueAndClearsInterruptFlags() {
        val queue = listOf(item(1), item(2, interrupt = true))
        val (remaining, next) = ChatQueueReducer.pollNextAfterRun(queue, stoppedByUser = true)
        assertNull(next)
        assertEquals(listOf(1L, 2L), remaining.map { it.id })
        assertTrue(remaining.none { it.immediateInterrupt })
    }

    @Test
    fun pollAfterUserStopStillSendsInterruptHead() {
        val queue = listOf(item(1, interrupt = true), item(2))
        val (remaining, next) = ChatQueueReducer.pollNextAfterRun(queue, stoppedByUser = true)
        assertEquals(1L, next?.id)
        assertEquals(false, next?.immediateInterrupt)
        assertEquals(listOf(2L), remaining.map { it.id })
    }

    @Test
    fun pollEmptyQueueReturnsNull() {
        val (remaining, next) = ChatQueueReducer.pollNextAfterRun(emptyList(), stoppedByUser = false)
        assertTrue(remaining.isEmpty())
        assertNull(next)
    }

    @Test
    fun mergeRecallTextAppendsWithNewline() {
        assertEquals("queued", ChatQueueReducer.mergeRecallText("", "queued"))
        assertEquals("queued", ChatQueueReducer.mergeRecallText("  ", "queued"))
        assertEquals("draft", ChatQueueReducer.mergeRecallText("draft", ""))
        assertEquals("draft\nqueued", ChatQueueReducer.mergeRecallText("draft  \n", "queued"))
        assertEquals("draft\nqueued", ChatQueueReducer.mergeRecallText("draft", "queued"))
    }

    @Test
    fun previewTextCollapsesWhitespaceAndFallsBackToAttachments() {
        val multiline = item(1, "  hello\n\n world  ")
        assertEquals("hello world", ChatQueueReducer.previewText(multiline))

        val imagesOnly = QueuedMessage(
            id = 2,
            text = "",
            prompt = "",
            attachments = listOf(attachment("a", ATTACHMENT_KIND_IMAGE), attachment("b", ATTACHMENT_KIND_IMAGE)),
        )
        assertEquals("[2 张图片]", ChatQueueReducer.previewText(imagesOnly))

        val filesOnly = QueuedMessage(
            id = 3,
            text = "   ",
            prompt = "",
            attachments = listOf(attachment("c", ATTACHMENT_KIND_FILE)),
        )
        assertEquals("[1 个文件]", ChatQueueReducer.previewText(filesOnly))

        val mixed = QueuedMessage(
            id = 4,
            text = "",
            prompt = "",
            attachments = listOf(
                attachment("a", ATTACHMENT_KIND_IMAGE),
                attachment("c", ATTACHMENT_KIND_FILE),
                attachment("d", ATTACHMENT_KIND_FILE),
            ),
        )
        assertEquals("[1 张图片 · 2 个文件]", ChatQueueReducer.previewText(mixed))
    }
}