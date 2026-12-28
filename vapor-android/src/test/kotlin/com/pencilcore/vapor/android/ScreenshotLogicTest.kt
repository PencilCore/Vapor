// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.ContextWrapper
import com.pencilcore.vapor.core.toolSignature
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * screenshot 工具（截图并保存，带参数）的纯 JVM 逻辑测试：参数归一化、文件名安全化 / 去重、工具注册与 schema。
 */
class ScreenshotLogicTest {

    @Test
    fun sourceValuesNormalizeAndRejectUnknown() {
        assertEquals("auto", ScreenshotLogic.parseSource(null))
        assertEquals("auto", ScreenshotLogic.parseSource("  "))
        assertEquals("auto", ScreenshotLogic.parseSource("AUTO"))
        assertEquals("foreground", ScreenshotLogic.parseSource("foreground"))
        assertEquals("foreground", ScreenshotLogic.parseSource(" Main "))
        assertEquals("foreground", ScreenshotLogic.parseSource("主屏"))
        assertEquals("display", ScreenshotLogic.parseSource("display"))
        assertEquals("display", ScreenshotLogic.parseSource("virtual"))
        assertEquals("display", ScreenshotLogic.parseSource("虚拟屏"))
        assertNull(ScreenshotLogic.parseSource("camera"))
    }

    @Test
    fun formatAndQualityNormalize() {
        assertEquals("png", ScreenshotLogic.parseFormat(null))
        assertEquals("png", ScreenshotLogic.parseFormat("PNG"))
        assertEquals("jpeg", ScreenshotLogic.parseFormat("jpeg"))
        assertEquals("jpeg", ScreenshotLogic.parseFormat("JPG"))
        assertNull(ScreenshotLogic.parseFormat("gif"))

        assertEquals(85, ScreenshotLogic.parseQuality(null))
        assertEquals(90, ScreenshotLogic.parseQuality(90))
        assertEquals(1, ScreenshotLogic.parseQuality(0))
        assertEquals(100, ScreenshotLogic.parseQuality(999))
    }

    @Test
    fun baseNameIsSanitizedWithoutDirectoryOrExtension() {
        assertNull(ScreenshotLogic.sanitizeBaseName(null))
        assertNull(ScreenshotLogic.sanitizeBaseName("   "))
        assertNull(ScreenshotLogic.sanitizeBaseName("///"))
        assertEquals("homepage", ScreenshotLogic.sanitizeBaseName("homepage"))
        assertEquals("homepage", ScreenshotLogic.sanitizeBaseName("  homepage.png  "))
        assertEquals("截图", ScreenshotLogic.sanitizeBaseName("shots/截图.JPG"))
        assertEquals("my_shot", ScreenshotLogic.sanitizeBaseName("my shot"))
        assertEquals("evil", ScreenshotLogic.sanitizeBaseName("..\\..\\evil.png"))
        assertEquals("c", ScreenshotLogic.sanitizeBaseName("a/b/../c.jpeg"))
        assertEquals("a_b", ScreenshotLogic.sanitizeBaseName("a:b"))
        // 过长截断到上限
        val long = "x".repeat(120)
        assertEquals(ScreenshotLogic.MAX_NAME_CHARS, ScreenshotLogic.sanitizeBaseName(long)!!.length)
    }

    @Test
    fun duplicateFileNamesGetNumericSuffix() {
        assertEquals("shot.png", ScreenshotLogic.uniqueFileName("shot", "png") { false })
        assertEquals("shot_2.png", ScreenshotLogic.uniqueFileName("shot", "png") { it == "shot.png" })
        assertEquals("shot_3.jpg", ScreenshotLogic.uniqueFileName("shot", "jpg") { it == "shot.jpg" || it == "shot_2.jpg" })
    }

    @Test
    fun defaultBaseNameCarriesSourceStampAndDisplayId() {
        val now = 1_700_000_000_000L
        val foreground = ScreenshotLogic.defaultBaseName("foreground", null, now)
        assertTrue(Regex("screenshot_\\d{8}-\\d{6}").matches(foreground))
        val display = ScreenshotLogic.defaultBaseName("display", "vd-3", now)
        assertTrue(display.startsWith("screenshot_vd-3_"))
        val dirtyId = ScreenshotLogic.defaultBaseName("display", "a/b c", now)
        assertTrue(dirtyId.startsWith("screenshot_a_b_c_"))
        assertTrue(ScreenshotLogic.defaultBaseName("display", null, now).startsWith("screenshot_virtual_"))
    }

    @Test
    fun extensionAndMimeFollowFormat() {
        assertEquals("png", ScreenshotLogic.extOf("png"))
        assertEquals("jpg", ScreenshotLogic.extOf("jpeg"))
        assertEquals("image/png", ScreenshotLogic.mimeOf("png"))
        assertEquals("image/jpeg", ScreenshotLogic.mimeOf("jpeg"))
    }

    @Test
    fun screenshotToolIsRegisteredWithItsParameters() {
        val context = ContextWrapper(null)
        val tool = DeviceTools(context, CapabilityGate(context)).all()
            .firstOrNull { it.tool.name == "screenshot" }
            ?.tool
        assertNotNull("screenshot tool should be registered", tool)
        assertNotNull(tool)
        val props = (tool!!.parameters["properties"] as JsonObject).keys
        assertEquals(
            setOf("source", "display_id", "name", "format", "quality", "save"),
            props,
        )
        // 参数全部可选：模型不带参数也能直接调（auto 来源 + 默认文件名 + png）。
        assertNull(tool.parameters["required"])
        assertTrue(toolSignature(tool).startsWith("screenshot("))
        assertEquals("截图并保存", tool.label)
    }
}