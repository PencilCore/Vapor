// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UrlGuardTest {

    private val resolver = fakeResolver(
        "example.com" to "93.184.216.34",
        "evil.example" to "10.0.0.5",
        "mixed.example" to "93.184.216.34",
    )

    private fun assertRejected(url: String, expectedFragment: String, customResolver: HostResolver = resolver) {
        try {
            UrlGuard.validate(url, customResolver)
            fail("expected rejection for $url")
        } catch (e: WebToolException) {
            assertTrue("message was: ${e.message}", e.message!!.contains(expectedFragment))
        }
    }

    @Test
    fun rejectsNonHttpSchemesAndEmbeddedCredentials() {
        assertRejected("file:///etc/passwd", "仅支持 http/https")
        assertRejected("ftp://example.com/file", "仅支持 http/https")
        assertRejected("https://user:pass@example.com/", "用户名或密码")
    }

    @Test
    fun rejectsLocalhostAndPrivateAddresses() {
        assertRejected("http://localhost:80/", "本机或内网")
        assertRejected("http://127.0.0.1/", "本机或内网")
        assertRejected("http://10.1.2.3/", "本机或内网")
        assertRejected("http://172.16.0.1/", "本机或内网")
        assertRejected("http://192.168.1.1/", "本机或内网")
        assertRejected("http://169.254.1.1/", "本机或内网")
        assertRejected("http://[::1]/", "本机或内网")
        assertRejected("http://[::ffff:127.0.0.1]/", "本机或内网")
        assertRejected("http://printer.local/", "本机或内网")
    }

    @Test
    fun rejectsNonStandardPortsAndDnsResolvingToPrivateAddress() {
        assertRejected("https://example.com:8443/", "80 / 443")
        assertRejected("https://evil.example/", "本机或内网")
        assertRejected("https://unknown.example/", "域名解析失败")
    }

    @Test
    fun acceptsPublicHttpsUrlAndStripsIpv6BracketsForResolver() {
        val uri = UrlGuard.validate("https://example.com/path?x=1", resolver)
        assertEquals("example.com", uri.host)

        var seenHost: String? = null
        val capturing = HostResolver { host ->
            seenHost = host
            listOf(java.net.InetAddress.getByName("93.184.216.34"))
        }
        UrlGuard.validate("http://[2606:2800:220:1:248:1893:25c8:1946]/", capturing)
        assertEquals("2606:2800:220:1:248:1893:25c8:1946", seenHost)
    }

    @Test
    fun allowsDomainResolvedToProxyFakeIpRange() {
        val fakeIpResolver = fakeResolver(
            "nimbra.me" to "198.18.0.148",
            "other.example" to "198.19.1.2",
            "evil.example" to "10.0.0.5",
        )
        assertEquals("nimbra.me", UrlGuard.validate("https://nimbra.me/", fakeIpResolver).host)
        assertEquals("other.example", UrlGuard.validate("https://other.example/a?b=1", fakeIpResolver).host)
        // 真内网地址即使混在假地址段里也不放行
        assertRejected("https://evil.example/", "本机或内网", fakeIpResolver)
        // 直接填写假地址段的 IP 字面量仍拒绝
        assertRejected("https://198.18.0.148/", "本机或内网")
        assertRejected("http://198.19.0.1/", "本机或内网")
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("198.18.0.148")))
    }

    @Test
    fun forbiddenAddressClassificationCoversSpecialRanges() {
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("0.0.0.0")))
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("198.18.0.1")))
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("100.64.0.1")))
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("224.0.0.1")))
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("fc00::1")))
        assertTrue(UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("fe80::1")))
        assertTrue(!UrlGuard.isForbiddenAddress(java.net.InetAddress.getByName("93.184.216.34")))
    }
}