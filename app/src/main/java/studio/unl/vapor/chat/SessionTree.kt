// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.core.AgentMessage
import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation

/**
 * 会话树：消息以 parentId 串成一棵树，来源是同一会话的整条扁平列表 `Conversation.items`。
 * - 分支点是任意节点：同一个父节点下的多个子节点就是多条分支；
 * - 当前展示 / 给模型看的永远是根到 [Conversation.activeLeafId] 的那一条路径；
 * - 旧版本落库的线性消息没有 parentId，加载时由 [normalizeTreeParents] 按顺序补成一条链。
 */
internal fun normalizeTreeParents(items: List<ChatItem>): List<ChatItem> {
    if (items.isEmpty()) return items
    if (items.none { it.parentId != null }) {
        // 纯旧数据：整条列表按顺序串成链（第一条无父）。
        var prev: Long? = null
        return items.map { item ->
            val fixed = if (prev != null) item.copy(parentId = prev) else item
            prev = item.id
            fixed
        }
    }
    return items
}

/** 当前停留的叶子节点；未设置或指向已不存在的节点时退回最后一个节点。 */
internal fun Conversation.resolvedLeafId(): Long? {
    activeLeafId?.let { leaf -> if (items.any { it.id == leaf }) return leaf }
    return items.lastOrNull()?.id
}

/** 当前分支的可见消息：从根到 activeLeafId 的路径；纯线性旧数据直接原样返回。 */
internal fun Conversation.visibleItems(): List<ChatItem> {
    if (items.isEmpty()) return items
    if (items.none { it.parentId != null }) return items
    val leaf = resolvedLeafId() ?: return emptyList()
    return pathTo(leaf)
}

/**
 * 可见消息在聊天列表（LazyColumn）里的稳定 key：按「会话树上的槽位」取，而不是按节点 id。
 *
 * 同一槽位（同一父节点 + 同一角色）在同一时刻只会显示一条消息；切换候选回复 / 重新生成 / 编辑
 * 只是这个槽位里的节点换成了另一个 id。如果 key 直接用节点 id，切换数据时 LazyColumn 会当成
 * 「删掉旧行 + 插入新行」——旧行进入消失动画、新行同时出现在同一位置，两行叠在一起
 * （切换回复版本时文字和操作条重叠）。用槽位 key 后切换只是原地换内容，不会留下旧行残影。
 *
 * 根节点没有父 id，统一用 "root" 作槽位；如果异常树数据在同一路径里出现重复槽位，
 * 追加节点 id 兜底，保证 key 唯一（LazyColumn 遇到重复 key 会直接抛异常）。
 */
internal fun visibleSlotKeys(items: List<ChatItem>): List<Any> {
    val used = HashSet<String>()
    return items.map { item ->
        val slot = "${item.parentId ?: "root"}:${item.role}"
        if (used.add(slot)) slot else "$slot:${item.id}"
    }
}

/** 根到 [nodeId] 的路径；节点不存在返回空列表，父子链有环时在重复处截断。 */
internal fun Conversation.pathTo(nodeId: Long): List<ChatItem> {
    val byId = items.associateBy { it.id }
    val out = ArrayList<ChatItem>()
    val seen = HashSet<Long>()
    var cursor: ChatItem? = byId[nodeId]
    while (cursor != null && seen.add(cursor.id)) {
        out.add(cursor)
        val parentId = cursor.parentId ?: break
        cursor = byId[parentId]
    }
    out.reverse()
    return out
}

/** 从 [nodeId] 出发沿「最后一个子节点」一路向下找到的叶子（切换分支时恢复到该分支最新的对话）。 */
internal fun deepestLeafId(conv: Conversation, nodeId: Long): Long {
    var cursor = nodeId
    val seen = HashSet<Long>()
    while (seen.add(cursor)) {
        val children = conv.items.filter { it.parentId == cursor }
        val next = children.maxByOrNull { it.id } ?: break
        cursor = next.id
    }
    return cursor
}

/** 把节点作为当前叶子的子节点追加，并把 activeLeafId 移到新节点。 */
internal fun Conversation.appendNode(item: ChatItem): Conversation {
    val parent = resolvedLeafId()
    val node = if (item.parentId == null) item.copy(parentId = parent) else item
    return copy(items = items + node, activeLeafId = node.id)
}

/**
 * 编辑用户消息：在被编辑消息的原父节点下挂一条同级的用户消息节点并切到它，
 * 被编辑消息及其后续回复原样保留为另一条分支（与「重新生成」的分支语义一致）。
 * 目标不是用户消息时原样返回。
 */
internal fun Conversation.editUserBranch(anchorId: Long, edited: ChatItem): Conversation {
    val anchor = items.firstOrNull { it.id == anchorId } ?: return this
    if (anchor.role != "user") return this
    val node = edited.copy(role = "user", parentId = anchor.parentId)
    return copy(items = items + node, activeLeafId = node.id)
}

/**
 * 移除节点：它的子节点回挂到它的父节点上（保持子树不断链）。
 * 如果移除的正好是当前叶子，叶子退回被移除节点的父节点（或剩余列表末尾）。
 */
internal fun Conversation.removeNode(itemId: Long): Conversation {
    val target = items.firstOrNull { it.id == itemId } ?: return this
    val remaining = items
        .filterNot { it.id == itemId }
        .map { child -> if (child.parentId == itemId) child.copy(parentId = target.parentId) else child }
    if (remaining.isEmpty()) return copy(items = emptyList(), activeLeafId = null)
    val newLeaf = when {
        activeLeafId == itemId || activeLeafId == null ->
            target.parentId?.takeIf { id -> remaining.any { it.id == id } } ?: remaining.last().id
        else -> activeLeafId
    }
    return copy(items = remaining, activeLeafId = newLeaf)
}

/** [nodeId] 及其全部后代节点的 id 集合（用于删除整条分支）。 */
internal fun subtreeIds(items: List<ChatItem>, nodeId: Long): Set<Long> {
    val children = items.groupBy { it.parentId }
    val result = LinkedHashSet<Long>()
    val queue = ArrayDeque<Long>()
    queue.add(nodeId)
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        if (!result.add(id)) continue
        children[id]?.forEach { queue.add(it.id) }
    }
    return result
}

/** 删除以 [nodeId] 为根的整棵子树；当前叶子落在被删子树里时退回父节点。 */
internal fun Conversation.removeSubtree(nodeId: Long): Conversation {
    val target = items.firstOrNull { it.id == nodeId } ?: return this
    val doomed = subtreeIds(items, nodeId)
    val remaining = items.filterNot { it.id in doomed }
    if (remaining.isEmpty()) return copy(items = emptyList(), activeLeafId = null)
    val newLeaf = when {
        activeLeafId == null || activeLeafId in doomed -> {
            target.parentId?.takeIf { id -> remaining.any { it.id == id } }
                ?: visibleOn(remaining, activeLeafId ?: target.parentId)?.lastOrNull()?.id
                ?: remaining.last().id
        }
        else -> activeLeafId
    }
    return copy(items = remaining, activeLeafId = newLeaf)
}

private fun visibleOn(items: List<ChatItem>, leaf: Long?): List<ChatItem>? {
    val byId = items.associateBy { it.id }
    var cursor = leaf?.let { byId[it] } ?: return null
    val out = ArrayList<ChatItem>()
    val seen = HashSet<Long>()
    while (seen.add(cursor!!.id)) {
        out.add(cursor!!)
        cursor = cursor!!.parentId?.let { byId[it] } ?: break
    }
    out.reverse()
    return out
}

/** 树上的节点类型：用于图标与配色。 */
internal enum class TreeNodeKind { User, Assistant, Notice, Command }

internal val ChatItem.treeNodeKind: TreeNodeKind
    get() = when (role) {
        "user" -> TreeNodeKind.User
        "assistant" -> TreeNodeKind.Assistant
        "notice" -> TreeNodeKind.Notice
        else -> TreeNodeKind.Command
    }

/** 树节点上的一行预览文本。 */
internal fun ChatItem.treePreview(): String = when {
    role == "notice" -> notice?.let { n ->
        (n.detail?.takeIf { it.isNotBlank() } ?: n.kind.name.lowercase()).lineSequence().firstOrNull().orEmpty().take(60)
    } ?: "系统通知"
    text.isNotBlank() -> text.trim().lineSequence().firstOrNull().orEmpty().take(60)
    images.isNotEmpty() -> "（图片 ×${images.size}）"
    attachments.isNotEmpty() -> attachments.firstOrNull()?.name ?: "（附件）"
    else -> "（空）"
}

/**
 * 从一个分支的可见消息重建模型转录（切分支 / 分叉后使用）。
 * 只保留纯文本上下文：用户消息用真正发出的 prompt，助手消息用正文；
 * 工具调用细节不还原（工具结果不在界面消息里保存完整请求结构）。
 *
 * [includeTrailingUser] 为 true 时保留末尾没有回答的用户消息（开启分支到一条用户消息上时用：
 * 这条消息本身也是新会话的历史，且之后在它上面重新生成 / 编辑 / 删除要靠它定位转录边界）。
 */
internal fun rebuildTranscriptFromItems(
    visible: List<ChatItem>,
    includeTrailingUser: Boolean = false,
): List<AgentMessage> {
    val out = ArrayList<AgentMessage>()
    for (item in visible) {
        when (item.role) {
            "user" -> {
                val body = (item.prompt ?: item.text).trim()
                if (body.isNotEmpty()) out.add(UserMessage.ofText(body))
            }
            "assistant" -> {
                val body = item.text.trim()
                if (item.pending || body.isEmpty()) continue
                out.add(
                    AssistantMessage(
                        content = listOf(TextContent(body)),
                        api = "openai-completions",
                        provider = "openai",
                        model = "branch",
                        usage = Usage.EMPTY,
                        stopReason = StopReason.STOP,
                    ),
                )
            }
        }
    }
    // 去掉尾部孤立的用户消息（该轮没有回答就切走了，重发时模型会以这条为上下文）。
    if (!includeTrailingUser) {
        while (out.isNotEmpty() && out.last() is UserMessage) out.removeAt(out.lastIndex)
    }
    return out
}