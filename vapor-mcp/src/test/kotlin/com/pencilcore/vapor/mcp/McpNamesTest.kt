// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpNamesTest {
    @Test
    fun sanitizeKeepsAsciiWordChars() {
        assertEquals("my-server_1", McpNames.sanitize(" my-server_1 "))
        assertEquals("a_b_c", McpNames.sanitize("a b/c"))
        assertEquals("x", McpNames.sanitize("___"))
        assertEquals("x", McpNames.sanitize("中文"))
    }

    @Test
    fun toolNameHasPrefixAndIsStable() {
        val used = mutableSetOf<String>()
        val a = McpNames.toolName("My Server", "read_file", used)
        val b = McpNames.toolName("My Server", "read_file", used)
        assertEquals("mcp__my-server__read_file", a)
        assertEquals(a, b)
        assertEquals(1, used.size)
    }

    @Test
    fun collisionGetsStableHashSuffix() {
        val used = mutableSetOf<String>()
        val first = McpNames.toolName("srv", "a b", used)
        val second = McpNames.toolName("srv", "a/b", used)
        assertEquals("mcp__srv__a_b", first)
        assertTrue(second.startsWith("mcp__srv__a_b_"))
        assertTrue(second != first)
        assertTrue(second.length <= McpNames.MAX_LEN)
        // 同一批重新生成 → 同样的名字
        val used2 = mutableSetOf<String>()
        assertEquals(first, McpNames.toolName("srv", "a b", used2))
        assertEquals(second, McpNames.toolName("srv", "a/b", used2))
    }

    @Test
    fun longNamesAreCapped() {
        val used = mutableSetOf<String>()
        val long = "x".repeat(100)
        val name = McpNames.toolName("s".repeat(50), long, used)
        assertTrue(name.length <= McpNames.MAX_LEN)
        assertTrue(name.startsWith("mcp__"))
        assertFalse(name.contains(" "))
    }
}