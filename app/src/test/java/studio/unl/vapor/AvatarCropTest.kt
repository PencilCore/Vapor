// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 头像裁剪几何：默认「铺满正方形预览框 + 居中」，缩放围绕中心，平移受限于不露黑边。 */
class AvatarCropTest {

    @Test
    fun squareImageCoversWholeViewportAtBaseScale() {
        val rect = avatarCropRect(imageWidth = 1000, imageHeight = 1000, viewportPx = 300f, scale = 1f, offsetX = 0f, offsetY = 0f)
        assertEquals(0, rect[0])
        assertEquals(0, rect[1])
        assertEquals(1000, rect[2])
    }

    @Test
    fun landscapeImageCropsCenteredSquare() {
        val rect = avatarCropRect(imageWidth = 2000, imageHeight = 1000, viewportPx = 300f, scale = 1f, offsetX = 0f, offsetY = 0f)
        assertEquals(500, rect[0])
        assertEquals(0, rect[1])
        assertEquals(1000, rect[2])
    }

    @Test
    fun zoomHalvesCropSizeAroundSameCenter() {
        val rect = avatarCropRect(imageWidth = 2000, imageHeight = 1000, viewportPx = 300f, scale = 2f, offsetX = 0f, offsetY = 0f)
        assertEquals(750, rect[0])
        assertEquals(250, rect[1])
        assertEquals(500, rect[2])
    }

    @Test
    fun panMovesCropWindowWithinImage() {
        // 放大 2 倍后向右拖动（图片右移 → 取景窗左移）。
        val moved = avatarCropRect(2000, 1000, 300f, 2f, offsetX = 150f, offsetY = 0f)
        assertEquals(500, moved[0])
        assertEquals(250, moved[1])
        assertEquals(500, moved[2])
        // 拖到极限时被夹住，裁剪框贴边不越界。
        val clamped = clampAvatarPan(2000, 1000, 300f, 2f, 99999f, -99999f)
        assertEquals(450f, clamped[0], 0.001f)
        assertEquals(-150f, clamped[1], 0.001f)
        val edge = avatarCropRect(2000, 1000, 300f, 2f, offsetX = clamped[0], offsetY = clamped[1])
        assertEquals(0, edge[0])
        assertEquals(500, edge[1])
        assertEquals(500, edge[2])
    }

    @Test
    fun clampKeepsImageCoveringViewport() {
        // 未放大时没有可拖动余量。
        val base = clampAvatarPan(1000, 1000, 300f, 1f, 40f, -40f)
        assertEquals(0f, base[0], 0.001f)
        assertEquals(0f, base[1], 0.001f)
        // 竖图：横向没有余量，纵向可拖动。
        val portrait = clampAvatarPan(1000, 2000, 300f, 1f, 1000f, 1000f)
        assertEquals(0f, portrait[0], 0.001f)
        assertTrue(portrait[1] > 0f)
    }

    @Test
    fun degenerateInputsReturnEmptyRect() {
        val rect = avatarCropRect(0, 1000, 300f, 1f, 0f, 0f)
        assertEquals(0, rect[2])
        val pan = clampAvatarPan(1000, 1000, 0f, 1f, 12f, 12f)
        assertEquals(0f, pan[0], 0.001f)
        assertEquals(0f, pan[1], 0.001f)
    }
}