// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayFlagsTest {
    /** 模拟 AOSP DisplayManager.VIRTUAL_DISPLAY_FLAG_* 的真实位值（只用于单测注入，不再写进生产逻辑）。 */
    private val virtualBits = mapOf(
        "PUBLIC" to (1 shl 0),
        "OWN_CONTENT_ONLY" to (1 shl 3),
        "SUPPORTS_TOUCH" to (1 shl 6),
        "DESTROY_CONTENT_ON_REMOVAL" to (1 shl 8),
        "TRUSTED" to (1 shl 10),
        "OWN_DISPLAY_GROUP" to (1 shl 11),
        "ALWAYS_UNLOCKED" to (1 shl 12),
        "TOUCH_FEEDBACK_DISABLED" to (1 shl 13),
        "OWN_FOCUS" to (1 shl 14),
        "STEAL_TOP_FOCUS_DISABLED" to (1 shl 16),
    )
    private val resolver: (String) -> Int? = { virtualBits[it] }

    @Test
    fun `android 14 trusted builds task display flags with own display group and always unlocked`() {
        val res = DisplayFlags.resolve(34, trusted = true, resolve = resolver)
        assertTrue(res.unresolved.isEmpty())
        val flags = res.flags
        assertTrue(flags and virtualBits.getValue("PUBLIC") != 0)
        assertTrue(flags and virtualBits.getValue("OWN_CONTENT_ONLY") != 0)
        assertTrue(flags and virtualBits.getValue("SUPPORTS_TOUCH") != 0)
        assertTrue(flags and virtualBits.getValue("TRUSTED") != 0)
        assertTrue(flags and virtualBits.getValue("OWN_FOCUS") != 0)
        assertTrue(flags and virtualBits.getValue("STEAL_TOP_FOCUS_DISABLED") != 0)
        // 锁屏后仍可读取虚拟屏：独立显示组 + 系统不在这块屏上显示锁屏（ALWAYS_UNLOCKED 必须搭配独立显示组才生效）
        assertTrue(flags and virtualBits.getValue("OWN_DISPLAY_GROUP") != 0)
        assertTrue(flags and virtualBits.getValue("ALWAYS_UNLOCKED") != 0)
        // 任务屏不请求：DESTROY_CONTENT_ON_REMOVAL（清理由 helper 先排空任务保证）、TOUCH_FEEDBACK_DISABLED
        assertEquals(0, flags and virtualBits.getValue("DESTROY_CONTENT_ON_REMOVAL"))
        assertEquals(0, flags and virtualBits.getValue("TOUCH_FEEDBACK_DISABLED"))
    }

    @Test
    fun `android 13 does not include android 14 focus flags`() {
        val flags = DisplayFlags.resolve(33, trusted = true, resolve = resolver).flags
        assertTrue(flags and virtualBits.getValue("TRUSTED") != 0)
        assertEquals(0, flags and virtualBits.getValue("OWN_FOCUS"))
        assertEquals(0, flags and virtualBits.getValue("STEAL_TOP_FOCUS_DISABLED"))
        assertEquals(0, flags and virtualBits.getValue("OWN_DISPLAY_GROUP"))
        assertEquals(0, flags and virtualBits.getValue("ALWAYS_UNLOCKED"))
    }

    @Test
    fun `untrusted build never includes trusted flags`() {
        val flags = DisplayFlags.resolve(35, trusted = false, resolve = resolver).flags
        assertEquals(0, flags and virtualBits.getValue("TRUSTED"))
        assertEquals(0, flags and virtualBits.getValue("OWN_FOCUS"))
        assertEquals(0, flags and virtualBits.getValue("STEAL_TOP_FOCUS_DISABLED"))
        assertEquals(0, flags and virtualBits.getValue("OWN_DISPLAY_GROUP"))
        assertEquals(0, flags and virtualBits.getValue("ALWAYS_UNLOCKED"))
        assertTrue(flags and virtualBits.getValue("SUPPORTS_TOUCH") != 0)
    }

    @Test
    fun `unresolvable required flag is reported instead of silently using a hardcoded value`() {
        val partial: (String) -> Int? = { if (it == "OWN_FOCUS") null else virtualBits[it] }
        val res = DisplayFlags.resolve(34, trusted = true, resolve = partial)
        assertEquals(listOf("OWN_FOCUS"), res.unresolved)
    }

    @Test
    fun `minimal build drops public flag while keeping own content only and touch`() {
        val flags = DisplayFlags.resolve(35, trusted = false, public = false, resolve = resolver).flags
        assertEquals(0, flags and virtualBits.getValue("PUBLIC"))
        assertTrue(flags and virtualBits.getValue("OWN_CONTENT_ONLY") != 0)
        assertTrue(flags and virtualBits.getValue("SUPPORTS_TOUCH") != 0)
        assertEquals(0, flags and virtualBits.getValue("TRUSTED"))
    }

    @Test
    fun `create attempts escalate from trusted to untrusted then minimal`() {
        val attempts = DisplayFlags.createAttempts()
        assertEquals(listOf("trusted", "untrusted", "minimal"), attempts.map { it.label })
        assertTrue(attempts[0].trusted && attempts[0].public)
        assertFalse(attempts[1].trusted)
        assertTrue(attempts[1].public)
        assertFalse(attempts[2].trusted)
        assertFalse(attempts[2].public)
    }

    @Test
    fun `display getFlags self check reports missing required bits`() {
        val displayBits = mapOf(
            "TRUSTED" to (1 shl 7),
            "OWN_FOCUS" to (1 shl 11),
            "STEAL_TOP_FOCUS_DISABLED" to (1 shl 12),
        )
        val resolveDisplay: (String) -> Int? = { displayBits[it] }
        val all = displayBits.values.fold(0) { acc, v -> acc or v }
        assertTrue(DisplayFlags.missingDisplayFlags(all, 34, true, resolveDisplay).isEmpty())
        val noTrusted = all and displayBits.getValue("TRUSTED").inv()
        assertEquals(listOf("TRUSTED"), DisplayFlags.missingDisplayFlags(noTrusted, 34, true, resolveDisplay))
        assertTrue(DisplayFlags.missingDisplayFlags(0, 34, true, resolveDisplay).contains("OWN_FOCUS"))
        // 解析不到的系统位直接跳过，不误报
        assertTrue(DisplayFlags.missingDisplayFlags(0, 34, true) { null }.isEmpty())
        assertFalse(DisplayFlags.missingDisplayFlags(0, 34, true, resolveDisplay).isEmpty())
    }
}