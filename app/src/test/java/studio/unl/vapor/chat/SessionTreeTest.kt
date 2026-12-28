// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation

class SessionTreeTest {

    private fun user(id: Long, text: String, parent: Long? = null) =
        ChatItem(id, "user", text, prompt = text, parentId = parent)

    private fun assistant(id: Long, text: String, parent: Long? = null) =
        ChatItem(id, "assistant", text, parentId = parent)

    private fun conv(items: List<ChatItem>, leaf: Long? = items.lastOrNull()?.id) =
        Conversation(id = "c1", title = "t", items = items, updatedAt = 1L, activeLeafId = leaf)

    @Test
    fun legacyLinearItemsAreNormalizedIntoChain() {
        val legacy = listOf(user(1, "q1"), assistant(2, "a1"), user(3, "q2"))
        val fixed = normalizeTreeParents(legacy)
        assertEquals(listOf(null, 1L, 2L), fixed.map { it.parentId })
        // 没有任何 parentId 的旧数据直接按原顺序展示
        assertEquals(listOf(1L, 2L, 3L), conv(legacy, leaf = null).visibleItems().map { it.id })
        // 补链后从任意叶子回溯都是完整线性路径
        assertEquals(listOf(1L, 2L, 3L), conv(fixed, leaf = 3L).visibleItems().map { it.id })
    }

    @Test
    fun visibleItemsFollowsOnlyActiveLeafPath() {
        // 1(q1) → 2(a1) → 3(q2) → 4(a2) 为主分支；1 下另有一条分支 5(q2') → 6(a2')
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2", 2),
            assistant(4, "a2", 3),
            user(5, "q2'", 2),
            assistant(6, "a2'", 5),
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), conv(items, leaf = 4L).visibleItems().map { it.id })
        assertEquals(listOf(1L, 2L, 5L, 6L), conv(items, leaf = 6L).visibleItems().map { it.id })
        // 中途节点作为叶子：只看到它及之前的路径
        assertEquals(listOf(1L, 2L), conv(items, leaf = 2L).visibleItems().map { it.id })
        // 指向不存在的叶子时退回末尾节点
        assertEquals(listOf(1L, 2L, 5L, 6L), conv(items, leaf = 999L).visibleItems().map { it.id })
    }

    @Test
    fun appendNodeSetsParentAndMovesLeaf() {
        var c = conv(listOf(user(1, "q1"), assistant(2, "a1", 1)), leaf = 2L)
        c = c.appendNode(user(3, "q2"))
        assertEquals(2L, c.items.last().parentId)
        assertEquals(3L, c.activeLeafId)
        // 跳回节点 2 后再追加：新消息成为节点 2 的另一个子节点（新分支），旧分支保留
        c = c.copy(activeLeafId = 2L)
        c = c.appendNode(assistant(4, "a1-retry"))
        assertEquals(2L, c.items.first { it.id == 4L }.parentId)
        assertEquals(4L, c.activeLeafId)
        assertEquals(listOf(1L, 2L, 4L), c.visibleItems().map { it.id })
        assertEquals(4, c.items.size)
    }

    @Test
    fun removeNodeReattachesChildrenAndFixesLeaf() {
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2", 2),
            assistant(4, "a2", 3),
        )
        // 删除链条中间的节点 2：子节点 3 回挂到 1
        val removedMiddle = conv(items, leaf = 4L).removeNode(2L)
        assertEquals(listOf(1L, 3L, 4L), removedMiddle.visibleItems().map { it.id })
        assertEquals(1L, removedMiddle.items.first { it.id == 3L }.parentId)
        // 删除当前叶子 4：叶子退回父节点 3
        val removedLeaf = conv(items, leaf = 4L).removeNode(4L)
        assertEquals(3L, removedLeaf.activeLeafId)
        assertEquals(listOf(1L, 2L, 3L), removedLeaf.visibleItems().map { it.id })
        // 删空最后一个节点后叶子为 null
        val single = conv(listOf(user(1, "only")), leaf = 1L).removeNode(1L)
        assertTrue(single.items.isEmpty())
        assertEquals(null, single.activeLeafId)
    }

    @Test
    fun removeSubtreeDropsOnlyThatBranch() {
        // 1 → 2 → 3 分支 A；2 → 5 分支 B
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2", 2),
            assistant(4, "a2", 3),
            user(5, "q2'", 2),
            assistant(6, "a2'", 5),
        )
        val removed = conv(items, leaf = 4L).removeSubtree(3L)
        assertEquals(listOf(1L, 2L, 5L, 6L), removed.items.map { it.id })
        // 叶子 4 在被删子树里 → 退回父节点 3（已删）→ 再退到仍存在的祖先 2
        assertEquals(2L, removed.activeLeafId)
        assertEquals(listOf(1L, 2L), removed.visibleItems().map { it.id })
        // 删除根子树的场景：整棵树清空
        val all = conv(items, leaf = 6L).removeSubtree(1L)
        assertTrue(all.items.isEmpty())
    }

    @Test
    fun editUserBranchAddsSiblingAndKeepsOldBranch() {
        // 1(q1) → 2(a1) → 3(q2) → 4(a2)；编辑 q1 后新节点 5 与 1 同为根，原分支完整保留
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2", 2),
            assistant(4, "a2", 3),
        )
        val edited = user(5, "q1-edited")
        val result = conv(items, leaf = 4L).editUserBranch(1L, edited)
        assertEquals(5L, result.activeLeafId)
        assertEquals(null, result.items.first { it.id == 5L }.parentId)
        assertEquals(listOf(5L), result.visibleItems().map { it.id })
        // 旧分支一个节点都没丢
        assertEquals(items.map { it.id }, result.items.filter { it.id != 5L }.map { it.id })
    }

    @Test
    fun editUserBranchKeepsParentWhenEditingLaterTurn() {
        // 1 → 2 → 3 → 4；编辑第 2 轮的用户消息 3：新节点 5 与 3 同为 2 的子节点
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2", 2),
            assistant(4, "a2", 3),
        )
        val result = conv(items, leaf = 4L).editUserBranch(3L, user(5, "q2-edited"))
        val node = result.items.first { it.id == 5L }
        assertEquals(2L, node.parentId)
        assertEquals("user", node.role)
        assertEquals(listOf(1L, 2L, 5L), result.visibleItems().map { it.id })
        // 原消息 3 及其回复 4 仍在树上，可随时切回
        assertTrue(result.items.any { it.id == 3L } && result.items.any { it.id == 4L })
        assertEquals(listOf(1L, 2L, 3L, 4L), result.copy(activeLeafId = 4L).visibleItems().map { it.id })
    }

    @Test
    fun editUserBranchRejectsNonUserOrMissingAnchor() {
        val items = listOf(user(1, "q1"), assistant(2, "a1", 1))
        val base = conv(items, leaf = 2L)
        // 目标不是用户消息：原样返回
        assertEquals(base, base.editUserBranch(2L, user(5, "x")))
        // 目标不存在：原样返回
        assertEquals(base, base.editUserBranch(99L, user(5, "x")))
    }

    @Test
    fun rebuildTranscriptKeepsOnlyAnsweredTurns() {
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2-tail", 2), // 没来得及回答就切走了
        )
        val transcript = rebuildTranscriptFromItems(conv(items, leaf = 3L).visibleItems())
        assertEquals(2, transcript.size)
        assertEquals("q1", (transcript[0] as com.pencilcore.vapor.core.UserMessage).text)
        assertEquals("a1", (transcript[1] as com.pencilcore.vapor.core.AssistantMessage).textContent)
    }

    @Test
    fun rebuildTranscriptCanKeepTrailingUserForForkedConversation() {
        // 开启分支到一条用户消息上：新会话的转录要保留这条消息本身（它也是历史的一部分）。
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2-branch", 2),
        )
        val forked = rebuildTranscriptFromItems(
            conv(items, leaf = 3L).visibleItems(),
            includeTrailingUser = true,
        )
        assertEquals(3, forked.size)
        assertEquals("q1", (forked[0] as com.pencilcore.vapor.core.UserMessage).text)
        assertEquals("a1", (forked[1] as com.pencilcore.vapor.core.AssistantMessage).textContent)
        assertEquals("q2-branch", (forked[2] as com.pencilcore.vapor.core.UserMessage).text)
        // 默认行为不变：切分支 / 会话树跳转仍去掉末尾没有回答的用户消息。
        assertEquals(2, rebuildTranscriptFromItems(conv(items, leaf = 3L).visibleItems()).size)
    }

    @Test
    fun visibleSlotKeysStayStableWhenSwitchingSiblingReplies() {
        // 1(q1) → 2(a1) / 7(a1')：两条候选回复同属「父节点 1 + assistant」这一个槽位。
        val items = listOf(
            user(1, "q1"),
            assistant(2, "a1", 1),
            user(3, "q2", 2),
            assistant(4, "a2", 3),
            assistant(7, "a1'", 1),
        )
        val branchA = visibleSlotKeys(conv(items, leaf = 4L).visibleItems())
        val branchB = visibleSlotKeys(conv(items, leaf = 7L).visibleItems())
        // 首条用户消息与候选回复槽位的 key 在两条分支上一致：LazyColumn 原地换内容，不删旧行插新行。
        assertEquals(branchA[0], branchB[0])
        assertEquals(branchA[1], branchB[1])
        // 同一路径里 key 互不重复。
        assertEquals(branchA.size, branchA.toSet().size)
        assertEquals(branchB.size, branchB.toSet().size)
        // 不同父节点 / 不同角色落在不同槽位。
        assertEquals(3, branchA.size)
    }

    @Test
    fun visibleSlotKeysFallBackToItemIdOnDuplicateSlot() {
        // 防御异常数据：两条节点共享同一 (parentId, role) 槽位时，兜底追加 id 保证 key 唯一
        // （LazyColumn 遇到重复 key 会直接抛异常）。
        val keys = visibleSlotKeys(listOf(assistant(2, "a1", 1), assistant(3, "a1-dup", 1)))
        assertEquals(2, keys.toSet().size)
        assertTrue(keys[0] != keys[1])
    }
}