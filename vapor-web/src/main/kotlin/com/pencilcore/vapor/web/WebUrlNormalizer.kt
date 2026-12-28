// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

/**
 * URL 输入兜底规范化：兼容不带协议的裸域名（如 `example.com/path`），
 * 以及旧版本地去敏数据残留的占位符协议（如 `⟦UID_4⟧://example.com` → `https://example.com`）。
 */
object WebUrlNormalizer {
    private val PLACEHOLDER_SCHEME = Regex("^⟦[^⟧]{1,64}⟧://")
    private val IPV4 = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    fun normalize(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val stripped = if (PLACEHOLDER_SCHEME.containsMatchIn(trimmed)) {
            trimmed.replaceFirst(PLACEHOLDER_SCHEME, "https://")
        } else {
            trimmed
        }
        val lower = stripped.lowercase()
        return when {
            lower.startsWith("http://") || lower.startsWith("https://") -> stripped
            stripped.startsWith("//") -> "https:$stripped"
            !stripped.any { it.isWhitespace() } && looksLikeHost(stripped) -> "https://$stripped"
            else -> stripped
        }
    }

    private fun looksLikeHost(text: String): Boolean {
        val end = text.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (end < 0) text else text.substring(0, end)
        if (authority.isEmpty()) return false
        val host = authority.substringAfterLast('@').substringBefore(':')
        if (host.isEmpty()) return false
        return host.equals("localhost", ignoreCase = true) || host.contains('.') || IPV4.matches(host)
    }
}