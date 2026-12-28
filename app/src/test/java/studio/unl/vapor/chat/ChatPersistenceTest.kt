// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep

class ChatPersistenceTest {
    private fun step(
        callId: String,
        name: String,
        result: String? = "ok",
        status: ToolStatus = ToolStatus.Success,
        images: List<String> = emptyList(),
    ) = ToolStep(
        callId = callId,
        toolName = name,
        argumentsSummary = "",
        resultSummary = result,
        status = status,
        startedAt = 10L,
        images = images,
    )

    @Test
    fun roundTripKeepsMessagesToolsAndNotices() {
        val conversation = Conversation(
            id = "conv-1",
            title = "测试会话",
            items = listOf(
                ChatItem(1L, "user", "你好", prompt = "展开后的提示词"),
                ChatItem(
                    id = 2L,
                    role = "assistant",
                    text = "回答",
                    thinking = "推理过程",
                    tools = listOf(
                        step("c1", "get_time", "22:00"),
                        step("c2", "get_device_info", "Pixel, Android 17"),
                        step("c3", "display", "截图已保存", images = listOf("/data/user/0/studio.unl.vapor/files/images/shot.jpg")),
                    ),
                ),
                ChatItem(
                    id = 3L,
                    role = "notice",
                    text = "",
                    notice = ChatNotice(
                        kind = NoticeKind.RuntimeFailed,
                        detail = "HTTP 500",
                        failureCode = "HTTP 500",
                    ),
                ),
            ),
            updatedAt = 123L,
            pinned = true,
            createdAt = 100L,
        )
        val sensitive = setOf("get_device_info")

        val record = conversation.toRecord { it in sensitive }
        val restored = record.toUi()

        assertEquals(conversation.id, restored.id)
        assertEquals(conversation.title, restored.title)
        assertEquals(conversation.pinned, restored.pinned)
        assertEquals(conversation.createdAt, restored.createdAt)
        assertEquals(conversation.updatedAt, restored.updatedAt)
        assertEquals(conversation.items.map { it.id }, restored.items.map { it.id })
        assertEquals("展开后的提示词", restored.items[0].prompt)
        assertEquals("推理过程", restored.items[1].thinking)
        assertEquals("22:00", restored.items[1].tools[0].resultSummary)
        // 敏感工具结果不原文落库，只留占位符
        assertEquals(SENSITIVE_RESULT_PLACEHOLDER, restored.items[1].tools[1].resultSummary)
        assertEquals("Pixel, Android 17", conversation.items[1].tools[1].resultSummary)
        assertEquals(
            listOf("/data/user/0/studio.unl.vapor/files/images/shot.jpg"),
            restored.items[1].tools[2].images,
        )
        assertEquals(NoticeKind.RuntimeFailed, restored.items[2].notice?.kind)
        assertEquals("HTTP 500", restored.items[2].notice?.detail)
    }

    @Test
    fun unknownNoticeKindIsDroppedInsteadOfCrashing() {
        val unknown = com.pencilcore.vapor.data.NoticeRecord(kind = "FromTheFuture")
        assertNull(unknown.toUi())
        val known = com.pencilcore.vapor.data.NoticeRecord(kind = "Stopped")
        assertEquals(NoticeKind.Stopped, known.toUi()?.kind)
    }

    @Test
    fun repairDropsEmptyPendingPlaceholderAndAppendsInterruptedNotice() {
        var id = 100L
        val conversation = Conversation(
            id = "conv-2",
            title = "运行中被杀",
            items = listOf(
                ChatItem(1L, "user", "帮我查一下"),
                ChatItem(2L, "assistant", "", pending = true),
            ),
            updatedAt = 10L,
        )

        val repaired = repairInterruptedConversation(conversation, now = 50L) { id++ }

        assertEquals(2, repaired.items.size)
        assertEquals("user", repaired.items[0].role)
        assertEquals("notice", repaired.items[1].role)
        assertEquals(NoticeKind.Interrupted, repaired.items[1].notice?.kind)
        assertEquals("ABORTED", repaired.items[1].notice?.failureCode)
        assertEquals(100L, repaired.items[1].id)
        assertEquals(50L, repaired.updatedAt)
    }

    @Test
    fun repairFinalizesPartialAssistantAndRunningTools() {
        var id = 200L
        val conversation = Conversation(
            id = "conv-3",
            title = "部分输出",
            items = listOf(
                ChatItem(1L, "user", "问题"),
                ChatItem(
                    id = 2L,
                    role = "assistant",
                    text = "已经输出的半截内容",
                    pending = true,
                    tools = listOf(
                        step("c1", "get_time", "22:00", ToolStatus.Success),
                        step("c2", "get_device_info", null, ToolStatus.Running),
                    ),
                ),
            ),
            updatedAt = 10L,
        )

        val repaired = repairInterruptedConversation(conversation, now = 60L) { id++ }

        val assistant = repaired.items[1]
        assertFalse(assistant.pending)
        assertEquals("已经输出的半截内容", assistant.text)
        assertEquals(ToolStatus.Success, assistant.tools[0].status)
        assertEquals(ToolStatus.Failed, assistant.tools[1].status)
        assertEquals("已中断", assistant.tools[1].resultSummary)
        assertEquals(NoticeKind.Interrupted, repaired.items.last().notice?.kind)
    }

    @Test
    fun roundTripKeepsAttachmentsAndGeneratedImages() {
        val attachments = listOf(
            ChatAttachment(
                id = "a1",
                kind = ATTACHMENT_KIND_IMAGE,
                name = "cat.jpg",
                mimeType = "image/jpeg",
                sizeBytes = 1234L,
                localPath = "/data/user/0/studio.unl.vapor/files/attachments/1.jpg",
                width = 800,
                height = 600,
            ),
            ChatAttachment(
                id = "a2",
                kind = ATTACHMENT_KIND_FILE,
                name = "notes.md",
                mimeType = "text/markdown",
                sizeBytes = 2048L,
                localPath = "/data/user/0/studio.unl.vapor/files/attachments/2.txt",
                textChars = 1500,
            ),
        )
        val images = listOf("/data/user/0/studio.unl.vapor/files/generated/abc.png")
        val conversation = Conversation(
            id = "conv-img",
            title = "带附件",
            items = listOf(
                ChatItem(1L, "user", "", prompt = "", attachments = attachments),
                ChatItem(2L, "assistant", "", images = images),
            ),
            updatedAt = 5L,
        )

        val restored = conversation.toRecord { false }.toUi()

        val user = restored.items[0]
        assertEquals(2, user.attachments.size)
        assertEquals(attachments, user.attachments)
        assertTrue(user.attachments[0].isImage)
        assertTrue(user.attachments[1].isFile)
        assertEquals(images, restored.items[1].images)
    }

    @Test
    fun repairKeepsPendingAssistantThatOnlyHasImages() {
        var id = 10L
        val conversation = Conversation(
            id = "conv-img-2",
            title = "只出了图",
            items = listOf(
                ChatItem(1L, "user", "画一只猫"),
                ChatItem(2L, "assistant", "看图：\n\n![image](https://example.com/cat.png)", pending = true, images = listOf("/tmp/generated/cat.png")),
            ),
            updatedAt = 1L,
        )

        val repaired = repairInterruptedConversation(conversation, now = 9L) { id++ }

        assertEquals(3, repaired.items.size)
        assertEquals(listOf("/tmp/generated/cat.png"), repaired.items[1].images)
        assertFalse(repaired.items[1].pending)
        assertEquals(NoticeKind.Interrupted, repaired.items[2].notice?.kind)
    }

    @Test
    fun repairDoesNotDuplicateExistingInterruptedNotice() {
        var id = 300L
        val conversation = Conversation(
            id = "conv-4",
            title = "已提示过",
            items = listOf(
                ChatItem(1L, "user", "问题"),
                ChatItem(2L, "assistant", "已有部分", pending = true),
                ChatItem(3L, "notice", "", notice = ChatNotice(kind = NoticeKind.Interrupted)),
            ),
            updatedAt = 10L,
        )

        val repaired = repairInterruptedConversation(conversation, now = 70L) { id++ }

        assertEquals(3, repaired.items.size)
        assertEquals(1, repaired.items.count { it.notice?.kind == NoticeKind.Interrupted })
        assertTrue(repaired.items.none { it.pending })
    }

    @Test
    fun detectsStaleRunStateThatNeedsStartupRepair() {
        val clean = Conversation(
            id = "conv-clean",
            title = "正常结束",
            items = listOf(
                ChatItem(1L, "user", "问题"),
                ChatItem(2L, "assistant", "回答", tools = listOf(step("c1", "get_time"))),
                ChatItem(3L, "notice", "", notice = ChatNotice(kind = NoticeKind.Stopped)),
            ),
            updatedAt = 1L,
        )
        assertFalse(clean.hasInterruptedRunState())

        val pending = Conversation(
            id = "conv-pending",
            title = "写完正文但轮次没结束",
            items = listOf(
                ChatItem(1L, "user", "问题"),
                ChatItem(2L, "assistant", "半截正文", pending = true),
            ),
            updatedAt = 1L,
        )
        assertTrue(pending.hasInterruptedRunState())

        val runningTool = Conversation(
            id = "conv-tool",
            title = "工具还在运行",
            items = listOf(
                ChatItem(1L, "user", "问题"),
                ChatItem(
                    2L,
                    "assistant",
                    "调用中",
                    tools = listOf(step("c1", "get_time", null, ToolStatus.Running)),
                ),
            ),
            updatedAt = 1L,
        )
        assertTrue(runningTool.hasInterruptedRunState())
    }

    @Test
    fun repairAttachesNoticeToActiveBranchLeaf() {
        var id = 500L
        // 会话树有两条分支，当前停在 4（被中断的 pending 助手）那条；5、6 是另一条分支后追加的节点。
        val conversation = Conversation(
            id = "conv-branch",
            title = "分支里的中断",
            items = listOf(
                ChatItem(1L, "user", "问题"),
                ChatItem(2L, "assistant", "第一版回答", parentId = 1L),
                ChatItem(3L, "user", "追问", parentId = 2L),
                ChatItem(4L, "assistant", "写到一半", pending = true, parentId = 3L),
                ChatItem(5L, "user", "另一条分支", parentId = 2L),
                ChatItem(6L, "assistant", "另一条分支的回答", parentId = 5L),
            ),
            updatedAt = 10L,
            activeLeafId = 4L,
        )

        val repaired = repairInterruptedConversation(conversation, now = 80L) { id++ }

        val notice = repaired.items.last()
        assertEquals("notice", notice.role)
        assertEquals(NoticeKind.Interrupted, notice.notice?.kind)
        // 通知必须挂在当前分支的叶子上，不能挂到最后追加的 6 上（那样界面会跳到另一条分支）。
        assertEquals(4L, notice.parentId)
        assertEquals(notice.id, repaired.activeLeafId)
        assertEquals(listOf(1L, 2L, 3L, 4L, notice.id), repaired.visibleItems().map { it.id })
        assertTrue(repaired.items.none { it.pending })
    }

    @Test
    fun roundTripKeepsFolderIdAndFolderMapping() {
        val conversation = Conversation(
            id = "conv-folder",
            title = "在文件夹里",
            items = listOf(ChatItem(1L, "user", "你好")),
            updatedAt = 20L,
            folderId = "folder-1",
        )

        val restored = conversation.toRecord { false }.toUi()
        assertEquals("folder-1", restored.folderId)

        val root = conversation.copy(folderId = null).toRecord { false }.toUi()
        assertNull(root.folderId)

        val folder = com.pencilcore.vapor.data.FolderRecord(
            id = "folder-1",
            name = "工作",
            createdAt = 10L,
            updatedAt = 30L,
        ).toUi()
        assertEquals("folder-1", folder.id)
        assertEquals("工作", folder.name)
        assertEquals(10L, folder.createdAt)
        assertEquals(30L, folder.updatedAt)
    }
}