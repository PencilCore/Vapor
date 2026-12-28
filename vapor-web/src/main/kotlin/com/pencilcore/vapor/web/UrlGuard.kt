// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/** 把主机名解析为地址；单测可注入固定结果，避免依赖真实 DNS。 */
fun interface HostResolver {
    @Throws(UnknownHostException::class)
    fun resolve(host: String): List<InetAddress>
}

object SystemHostResolver : HostResolver {
    override fun resolve(host: String): List<InetAddress> = InetAddress.getAllByName(host).toList()
}

/**
 * `web_fetch` 的地址安全校验：
 * 仅允许 http/https、标准端口，拒绝 localhost / 内网 / 链路本地 / 组播地址，
 * 并在每次重定向前重新校验。
 */
object UrlGuard {
    private val blockedSuffixes = listOf(".local", ".localhost", ".internal", ".home.arpa")

    fun validate(rawUrl: String, resolver: HostResolver = SystemHostResolver): URI {
        val trimmed = WebUrlNormalizer.normalize(rawUrl)
        if (trimmed.isEmpty()) throw WebToolException("网址不能为空。")
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw WebToolException("无效的网址：$trimmed")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw WebToolException("仅支持 http/https 链接，已拒绝：${uri.scheme ?: "(无协议)"}")
        }
        if (uri.userInfo != null) {
            throw WebToolException("不支持包含用户名或密码的链接。")
        }
        val rawHost = uri.host?.lowercase()?.trimEnd('.')
        if (rawHost.isNullOrBlank()) throw WebToolException("网址缺少主机名：$trimmed")
        // IPv6 字面量在 URI.host 里带方括号，解析前去掉。
        val host = rawHost.removePrefix("[").removeSuffix("]")
        if (host == "localhost" || blockedSuffixes.any { host.endsWith(it) }) {
            throw WebToolException("出于安全考虑，不访问本机或内网地址：$host")
        }
        val port = uri.port
        if (port != -1 && port != 80 && port != 443) {
            throw WebToolException("仅允许访问 80 / 443 端口，已拒绝端口 $port。")
        }
        val addresses = try {
            resolver.resolve(host)
        } catch (_: UnknownHostException) {
            throw WebToolException("域名解析失败：$host")
        }
        if (addresses.isEmpty()) throw WebToolException("域名解析失败：$host")
        if (addresses.any { isForbiddenAddress(it) } && !isProxyFakeIpResolution(host, addresses)) {
            throw WebToolException("出于安全考虑，不访问本机或内网地址：$host")
        }
        return uri
    }

    /**
     * 代理类 VPN（Clash / Mihomo / FlClash 等 TUN + fake-ip 模式）会把域名解析成
     * 198.18.0.0/15 的假地址，真实 IP 由代理端解析，本机流量走隧道而非该网段。
     * 仅当请求的是域名（非 IP 字面量）且解析结果全部落在该假地址段时放行；
     * 直接填写 198.18.x.x / 198.19.x.x 的链接仍会被拒绝。
     */
    private fun isProxyFakeIpResolution(host: String, addresses: List<InetAddress>): Boolean {
        if (isIpLiteral(host)) return false
        return addresses.all { isProxyFakeIp(it) }
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || IPV4_LITERAL.matches(host)

    private fun isProxyFakeIp(address: InetAddress): Boolean {
        val bytes = address.address
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 198 && (b1 == 18 || b1 == 19)
    }

    private val IPV4_LITERAL = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    fun isForbiddenAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) return isForbiddenV4(bytes)
        if (bytes.size == 16) {
            // IPv4-mapped IPv6: ::ffff:a.b.c.d
            val mappedPrefix = bytes.take(10).all { it == 0.toByte() } &&
                bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
            if (mappedPrefix) return isForbiddenV4(bytes.copyOfRange(12, 16))
            // fc00::/7 unique local
            if ((bytes[0].toInt() and 0xFE) == 0xFC) return true
            // fe80::/10 link local
            if (bytes[0] == 0xFE.toByte() && (bytes[1].toInt() and 0xC0) == 0x80) return true
        }
        return false
    }

    private fun isForbiddenV4(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 0 ||
            b0 == 10 ||
            b0 == 127 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 100 && b1 in 64..127) ||
            (b0 == 198 && (b1 == 18 || b1 == 19)) ||
            b0 >= 224
    }
}