// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalLinkTest {

    @Test
    fun keepsSupportedSchemesAsIs() {
        assertEquals("https://example.com/a?b=1#c", normalizeExternalUrl("https://example.com/a?b=1#c"))
        assertEquals("http://example.com", normalizeExternalUrl("http://example.com"))
        assertEquals("mailto:someone@example.com", normalizeExternalUrl("mailto:someone@example.com"))
        assertEquals("tel:10086", normalizeExternalUrl("tel:10086"))
        assertEquals("https://example.com/trim", normalizeExternalUrl("  https://example.com/trim  "))
    }

    @Test
    fun addsHttpsForSchemeLessLinks() {
        assertEquals("https://www.example.com/x", normalizeExternalUrl("www.example.com/x"))
        assertEquals("https://example.com", normalizeExternalUrl("example.com"))
    }

    @Test
    fun rejectsUnsupportedOrEmptyLinks() {
        assertNull(normalizeExternalUrl(""))
        assertNull(normalizeExternalUrl("   "))
        assertNull(normalizeExternalUrl("javascript:alert(1)"))
        assertNull(normalizeExternalUrl("file:///etc/passwd"))
        assertNull(normalizeExternalUrl("intent://scan/#Intent;end"))
        assertNull(normalizeExternalUrl("data:text/html,hi"))
    }
}