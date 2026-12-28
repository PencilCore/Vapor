// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePolicyTest {
    @Test
    fun agentNavigateAllowsOnlyHttpAndHttps() {
        assertTrue(PagePolicy.checkAgentNavigate("https://example.com/a").allowed)
        assertTrue(PagePolicy.checkAgentNavigate("http://localhost:8080/").allowed)
        assertFalse(PagePolicy.checkAgentNavigate("javascript:alert(1)").allowed)
        assertFalse(PagePolicy.checkAgentNavigate("file:///sdcard/a.html").allowed)
        assertFalse(PagePolicy.checkAgentNavigate("intent://scan/#Intent;scheme=zxing;end").allowed)
        assertFalse(PagePolicy.checkAgentNavigate("content://com.example.provider/x").allowed)
        assertFalse(PagePolicy.checkAgentNavigate("data:text/html,<h1>x</h1>").allowed)
        assertFalse(PagePolicy.checkAgentNavigate("example.com").allowed)
    }

    @Test
    fun pageSchemeWhitelistMatchesOrcaBoundary() {
        assertTrue(PagePolicy.isAllowedPageScheme("http"))
        assertTrue(PagePolicy.isAllowedPageScheme("HTTPS"))
        assertTrue(PagePolicy.isAllowedPageScheme("about"))
        assertTrue(PagePolicy.isAllowedPageScheme("data"))
        assertFalse(PagePolicy.isAllowedPageScheme("javascript"))
        assertFalse(PagePolicy.isAllowedPageScheme("intent"))
        assertFalse(PagePolicy.isAllowedPageScheme("file"))
        assertFalse(PagePolicy.isAllowedPageScheme(null))
    }

    @Test
    fun agentNeverLaunchesExternalAppsOrGlobalCookieOps() {
        assertFalse(PagePolicy.allowAgentExternalScheme("intent"))
        assertFalse(PagePolicy.allowAgentExternalScheme("https"))
        assertFalse(PagePolicy.agentCanClearAllCookies())
        assertFalse(PagePolicy.agentCanOpenFilePicker())
    }

    @Test
    fun cookieScopeIsOriginScoped() {
        assertEquals("https://example.com", PagePolicy.cookieScope("https://example.com/a/b?x=1"))
        assertEquals("https://example.com:8443", PagePolicy.cookieScope("https://example.com:8443/a"))
        assertEquals("http://localhost:8080", PagePolicy.cookieScope("http://localhost:8080/x"))
        assertEquals(null, PagePolicy.cookieScope("javascript:alert(1)"))
        assertEquals(null, PagePolicy.cookieScope("not a url"))
    }

    @Test
    fun schemeParsing() {
        assertEquals("https", PagePolicy.schemeOf("https://a.com"))
        assertEquals("javascript", PagePolicy.schemeOf("JavaScript:alert(1)"))
        assertEquals(null, PagePolicy.schemeOf("example.com/path"))
    }
}