// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 一次新建会话使用的聊天配置：新建页上的对话模式 / 人格 / 知识库 / 项目。
 *
 * 「上次新建会话的配置」按这份结构整份持久化到 SharedPreferences：
 * - 新建页默认整份沿用它（不再靠单项「最近选用」拼凑，也不会被已有会话里的改动带偏）；
 * - 主页长按会话条目「复用聊天配置」时，把该会话的这份配置带回新建页。
 */
@Serializable
data class NewChatConfig(
    /** 对话模式：true = 聊天模式（chatOnly），false = 任务模式。 */
    val chatOnly: Boolean = false,
    /** 绑定的人格 id；空串 = 默认人格。 */
    val personaId: String = "",
    /** 选中的知识库 id 列表。 */
    val knowledgeBaseIds: List<String> = emptyList(),
    /** 归属的项目 id；null = 不归属项目。 */
    val projectId: String? = null,
) {
    /** 规范化：去空白、去重，空串人格 / 空项目归为默认值。 */
    fun normalized(): NewChatConfig = copy(
        personaId = personaId.trim(),
        knowledgeBaseIds = knowledgeBaseIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        projectId = projectId?.trim()?.takeIf { it.isNotEmpty() },
    )

    /** 一行 JSON 持久化（存 SharedPreferences）。 */
    fun encode(): String = json.encodeToString(normalized())

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** 解析 [encode] 的持久化串；为空或损坏时返回 null（当作还没有保存过配置）。 */
        fun decode(raw: String?): NewChatConfig? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            return runCatching { json.decodeFromString<NewChatConfig>(text) }.getOrNull()?.normalized()
        }
    }
}