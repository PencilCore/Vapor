// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedContentTest {

    @Test
    fun normalizeSharedTextTrimsAndDropsBlank() {
        assertNull(normalizeSharedText(null))
        assertNull(normalizeSharedText(""))
        assertNull(normalizeSharedText("  \n\t "))
        assertEquals("https://example.com/a", normalizeSharedText("  https://example.com/a \n"))
        // 只修首尾空白，中间换行与缩进保持原样
        assertEquals("标题\n  正文", normalizeSharedText(" 标题\n  正文 "))
    }

    @Test
    fun payloadWithoutContentIsEmpty() {
        assertTrue(SharedPayload().isEmpty)
        assertFalse(SharedPayload(text = "https://example.com").isEmpty)
        assertEquals("https://example.com", SharedPayload(text = "https://example.com").text)
    }
}
