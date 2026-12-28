// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

/** 一条策略判定的结果。 */
data class PolicyVerdict(val allowed: Boolean, val reason: String = "")

/**
 * 页面级安全边界（参考常见的页面级策略边界）：
 * - 智能体显式导航只允许 http / https；
 * - 智能体触发的跳转不能唤起外部 App（intent://、market:// 等）；
 * - 不能清空全量 cookie，只能操作当前页面 origin 作用域的 cookie；
 * - 智能体不能直接拉起系统文件选择器（上传只能走明确的脚本/坐标路径）。
 */
object PagePolicy {
    val PAGE_SCHEMES = setOf("http", "https", "about", "data")
    val AGENT_NAV_SCHEMES = setOf("http", "https")

    /** 明确要拒绝的危险 scheme（出现在用户输入或页面跳转里时）。 */
    val DENIED_SCHEMES = setOf(
        "javascript", "file", "content", "intent", "blob", "vbscript",
        "chrome", "chrome-untrusted", "market", "tel", "mailto", "sms", "ftp",
    )

    private val SCHEME_RE = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$", RegexOption.DOT_MATCHES_ALL)

    fun schemeOf(url: String): String? = SCHEME_RE.find(url.trim())?.groupValues?.get(1)?.lowercase()

    /** 页面内可以加载的 scheme（用户浏览或智能体操作共用）。 */
    fun isAllowedPageScheme(scheme: String?): Boolean = scheme?.lowercase() in PAGE_SCHEMES

    /** 智能体显式导航（CDP Page.navigate / 归一化后的 URL）只允许 http/https，且地址必须带 // 主机部分。 */
    fun checkAgentNavigate(url: String): PolicyVerdict {
        val u = url.trim()
        if (u.isEmpty()) return PolicyVerdict(false, "网址为空")
        val m = SCHEME_RE.find(u) ?: return PolicyVerdict(false, "缺少协议头的地址不能由智能体直接打开：$u")
        val scheme = m.groupValues[1].lowercase()
        val rest = m.groupValues[2]
        if (scheme.contains('.') || !rest.startsWith("//")) {
            return PolicyVerdict(false, "地址协议不合法：$u")
        }
        if (scheme !in AGENT_NAV_SCHEMES) {
            return PolicyVerdict(false, "智能体只能打开 http/https 页面，已拒绝 $scheme: 链接")
        }
        return PolicyVerdict(true)
    }

    /**
     * 智能体操作（click / type / tap 等）触发的跳转是否允许唤起外部 App。
     * 与用户手动点击不同：智能体一律不能拉起外部 App，只记录被拦截的 scheme 并返回给调用方。
     */
    fun allowAgentExternalScheme(scheme: String?): Boolean = false

    /** 智能体是否能执行「清空全部 cookie」这类全局操作。 */
    fun agentCanClearAllCookies(): Boolean = false

    /** 只有当前页面的 origin（scheme://host[:port]）可以作为智能体 cookie 操作的作用域。 */
    fun cookieScope(url: String): String? {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (scheme !in AGENT_NAV_SCHEMES) return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://$host$port"
    }

    /** 智能体不能自己拉起系统文件选择器（WebView 默认不实现 onShowFileChooser，天然满足）。 */
    fun agentCanOpenFilePicker(): Boolean = false
}