// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.mcp

import java.security.MessageDigest

/**
 * MCP 远程工具 → Vapor 本地工具名映射。
 *
 * 约定：`mcp__<server>__<tool>`，只保留 `[A-Za-z0-9_-]`，总长 ≤ 64（对齐 OpenAI 兼容 function name 限制）。
 * 同名冲突先加短哈希、再加序号，保证同一批工具每次同步得到稳定名字。
 */
object McpNames {
    const val PREFIX = "mcp__"
    const val MAX_LEN = 64
    private const val SERVER_MAX = 24

    // 同一轮同步（同一个 used 集合）里重复查询同一远程工具时返回已分配的名字，保证幂等。
    private val assigned = java.util.Collections.synchronizedMap(
        java.util.IdentityHashMap<MutableSet<String>, MutableMap<String, String>>()
    )

    /** 只留 ASCII 字母数字、下划线和连字符，其余替换为下划线。 */
    fun sanitize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.trim()) {
            val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '_' || ch == '-'
            sb.append(if (ok) ch else '_')
        }
        return sb.toString().trim('_').ifBlank { "x" }
    }

    fun serverSlug(server: String): String =
        sanitize(server).lowercase().replace('_', '-').take(SERVER_MAX).trim('-').ifBlank { "server" }

    /**
     * 生成稳定且不冲突的本地工具名。
     * @param used 同一轮同步里已经占用的名字集合，会被更新。
     */
    fun toolName(server: String, tool: String, used: MutableSet<String>): String {
        val key = server + "\u0000" + tool
        synchronized(assigned) {
            val map = assigned.getOrPut(used) { HashMap() }
            map[key]?.let { return it }
            val raw = PREFIX + serverSlug(server) + "__" + sanitize(tool)
            var candidate = raw.take(MAX_LEN)
            if (candidate in used) {
                val hash = sha1Hex(key).take(6)
                val room = (MAX_LEN - 1 - hash.length).coerceAtLeast(8)
                candidate = raw.take(room).trimEnd('_') + "_" + hash
            }
            var n = 2
            while (!used.add(candidate)) {
                val suffix = "_$n"
                candidate = raw.take(MAX_LEN - suffix.length) + suffix
                n++
            }
            map[key] = candidate
            return candidate
        }
    }

    private fun sha1Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}