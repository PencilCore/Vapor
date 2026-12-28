// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core.privacy

/**
 * 远程端点传输安全策略：对话内容、知识库文本与 API Key 只允许发往 HTTPS 端点。
 *
 * 本机（localhost / 127.0.0.1 / ::1 / 模拟器 10.0.2.2）与局域网私有地址
 * （10/8、172.16/12、192.168/16、169.254/16、fc00::/7、fe80::/10）允许明文 HTTP——
 * 自建的 Ollama / Style-Bert-VITS2 / 镜像服务都在这里，不算对外泄露。
 * 公网地址确实要用 http 时，只能由用户在 设置 → 隐私 里手动打开 allowInsecureHttp 开关。
 */
object EndpointPolicy {

    /** 用户是否显式允许明文 HTTP 连接公网模型端点（设置 → 隐私 → 网络；默认关）。由宿主在加载 / 修改设置时同步。 */
    @Volatile
    var allowInsecureHttp: Boolean = false

    /** 主机名是否为本机或局域网私有地址（只看字面量，不做 DNS 解析）。 */
    fun isLocalOrPrivateHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase().trim('[', ']')
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost") || host == "10.0.2.2") return true
        val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        if (ipv4.matches(host)) {
            val p = host.split('.').map { it.toIntOrNull() ?: return false }
            if (p.any { it !in 0..255 }) return false
            return p[0] == 127 || p[0] == 10 ||
                (p[0] == 192 && p[1] == 168) ||
                (p[0] == 172 && p[1] in 16..31) ||
                (p[0] == 169 && p[1] == 254)
        }
        if (host.contains(':')) {
            if (host == "::1" || host == "0:0:0:0:0:0:0:1") return true
            if (host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) return true
        }
        return false
    }

    /** 从 URL 字符串里取主机名（解析失败返回 null）。 */
    fun hostOf(url: String): String? = runCatching { java.net.URI(url.trim()).host }.getOrNull()

    /**
     * 该 URL 是否允许发起请求：HTTPS 一律允许；HTTP 仅允许本机/局域网，或用户显式打开了 allowInsecureHttp；
     * 解析不出协议的一律按不安全处理（返回 false）。
     */
    fun isPlainHttpAllowed(
        url: String,
        allowInsecureHttp: Boolean = EndpointPolicy.allowInsecureHttp,
    ): Boolean {
        val lower = url.trim().lowercase()
        val isHttp = lower.startsWith("http://")
        val isHttps = lower.startsWith("https://")
        if (isHttps) return true
        if (!isHttp) return false
        if (allowInsecureHttp) return true
        val host = hostOf(url) ?: return false
        return isLocalOrPrivateHost(host)
    }

    /** 拒绝明文连接时给用户/模型看到的说明。 */
    fun rejectionMessage(host: String): String =
        "已拒绝明文 HTTP 连接 $host：为保护对话内容与 API Key，远程服务必须使用 HTTPS（本机/局域网地址不受限）。" +
            "确需明文连接公网地址，可在 设置 → 隐私 → 网络 打开「允许明文 HTTP 连接远程模型」（不推荐）。"
}