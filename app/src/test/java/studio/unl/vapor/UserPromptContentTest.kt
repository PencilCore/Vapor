// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.TextContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用户提示词分块：文字原样作为单个文本块，图片原样附在文本块之后。 */
class UserPromptContentTest {

    @Test
    fun textAndImagesBecomeBlocksInOrder() {
        val image = ImageContent("QUJD", "image/png")
        val blocks = userPromptContent("帮我看看", listOf(image))

        assertEquals(listOf(TextContent("帮我看看"), image), blocks)
    }

    @Test
    fun emptyPromptWithImagesHasOnlyImageBlock() {
        val image = ImageContent("QUJD", "image/png")
        val blocks = userPromptContent("", listOf(image))
        assertEquals(listOf(image), blocks)
    }

    @Test
    fun plainTextWithoutImagesIsSingleTextBlock() {
        val blocks = userPromptContent("你好")
        assertEquals(listOf(TextContent("你好")), blocks)
        assertTrue(blocks.single() is TextContent)
    }

    @Test
    fun blankPromptWithoutImagesHasNoBlocks() {
        val blocks = userPromptContent("")
        assertTrue(blocks.isEmpty())
    }
}