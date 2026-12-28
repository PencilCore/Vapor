// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文本模型看不到图片：提示词必须明确禁止用 screenshot 看/验证屏幕，并指向 ui / read_screen 读屏。 */
class VisionPolicyPromptTest {

    @Test
    fun visionModelGetsNoExtraSection() {
        assertEquals("", VaporPrompts.visionPolicy(seesImages = true))
    }

    @Test
    fun textOnlyModelIsToldNotToScreenshotAndToReadScreen() {
        val policy = VaporPrompts.visionPolicy(seesImages = false)
        assertTrue(policy.contains("text-only"))
        assertTrue(policy.contains("cannot see images"))
        assertTrue(policy.contains("Never call any screenshot"))
        assertTrue(policy.contains("foreground(action=\"ui\")"))
        assertTrue(policy.contains("display(action=\"ui\")"))
        assertTrue(policy.contains("read_screen"))
        assertFalse(policy.contains("you can see images"))
    }
}