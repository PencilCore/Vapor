// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.ui.theme.VaporMotion

/** 新建页 Logo 跟随左侧「虚拟屏」入口显隐的位移 / 云朵附加旋转纯逻辑测试。 */
class IntroLogoMotionTest {
    @Test
    fun logoStaysCenteredWhenLinkVisible() {
        assertEquals(
            0f,
            introLogoShiftPx(containerWidthPx = 1000f, horizontalPaddingPx = 100f, hiddenProgress = 0f),
            0.001f,
        )
    }

    @Test
    fun logoMovesToLeftThirdOfChatBoxWidthWhenLinkHidden() {
        // 容器 1000、左右各留 100 → 聊天框宽 800：LOGO 中心从 500（聊天框 1/2）移到聊天框左 1/3 = 100 + 800/3。
        val shift = introLogoShiftPx(containerWidthPx = 1000f, horizontalPaddingPx = 100f, hiddenProgress = 1f)
        assertEquals(-800f / 6f, shift, 0.001f)
        assertEquals(100f + 800f / 3f, 500f + shift, 0.001f)
    }

    @Test
    fun shiftIsLinearInProgressAndClamped() {
        val half = introLogoShiftPx(containerWidthPx = 1000f, horizontalPaddingPx = 100f, hiddenProgress = 0.5f)
        assertEquals(-800f / 12f, half, 0.001f)
        assertEquals(-800f / 6f, introLogoShiftPx(1000f, 100f, 2f), 0.001f)
        assertEquals(0f, introLogoShiftPx(1000f, 100f, -1f), 0.001f)
    }

    @Test
    fun shiftHandlesDegenerateWidths() {
        assertEquals(0f, introLogoShiftPx(0f, 100f, 1f), 0.001f)
        assertEquals(0f, introLogoShiftPx(100f, 100f, 1f), 0.001f)
    }

    @Test
    fun cloudSpinsCounterClockwiseAsLinkDisappearsAndBackClockwise() {
        assertEquals(3000, IntroLogoShiftDurationMillis)
        assertEquals(0f, introLogoExtraSpinDeg(0f), 0.001f)
        assertEquals(-180f, introLogoExtraSpinDeg(0.5f), 0.001f)
        assertEquals(-360f, introLogoExtraSpinDeg(1f), 0.001f)
        // 进度 1 → 0：角度 −360 → 0，视觉上即顺时针转回一圈。
        assertEquals(360f, introLogoExtraSpinDeg(0f) - introLogoExtraSpinDeg(1f), 0.001f)
        assertEquals(0f, introLogoExtraSpinDeg(2f) + 360f, 0.001f)
        assertEquals(0f, introLogoExtraSpinDeg(-2f), 0.001f)
    }

    @Test
    fun ambientCloudSpinStaysClockwiseCenteredAndTurnsCounterClockwiseWhenAtLeft() {
        // Logo 居中（入口可见）：顺时针 +1；停在左侧（入口隐藏）：逆时针 −1；过渡线性翻转。
        assertEquals(1f, introPeekSpinDir(0f), 0.001f)
        assertEquals(0f, introPeekSpinDir(0.5f), 0.001f)
        assertEquals(-1f, introPeekSpinDir(1f), 0.001f)
        assertEquals(1f, introPeekSpinDir(-1f), 0.001f)
        assertEquals(-1f, introPeekSpinDir(2f), 0.001f)
    }

    @Test
    fun introStageStaysMountedUntilExitFinishesAndChatMountsOnlyAfter() {
        // 空会话：只挂首屏。
        assertTrue(introStageShouldMount(introVisible = true, introExiting = false, firstSendFromIntro = false))
        assertFalse(chatContentShouldMount(introVisible = true, introExiting = false, firstSendFromIntro = false))
        // 首条消息已发出、过渡协程还没接管的那一两帧，以及整个退场动画期间：
        // 首屏保持挂载（不被重建），正文 / 底部输入区不提前挂载抢帧。
        assertTrue(introStageShouldMount(introVisible = false, introExiting = false, firstSendFromIntro = true))
        assertFalse(chatContentShouldMount(introVisible = false, introExiting = false, firstSendFromIntro = true))
        assertTrue(introStageShouldMount(introVisible = false, introExiting = true, firstSendFromIntro = false))
        assertFalse(chatContentShouldMount(introVisible = false, introExiting = true, firstSendFromIntro = false))
        // 退场结束：首屏撤下，正文与底部输入区入场。
        assertFalse(introStageShouldMount(introVisible = false, introExiting = false, firstSendFromIntro = false))
        assertTrue(chatContentShouldMount(introVisible = false, introExiting = false, firstSendFromIntro = false))
    }

    @Test
    fun introToChatTransitionIsSlowerThanDefaultTokens() {
        // 旧版直接用通用动效 token（240ms / 300ms）太急：锁定放慢后的两段时长。
        assertTrue(IntroExitDurationMillis > VaporMotion.DurationSymbol)
        assertTrue(ChatEnterDurationMillis > VaporMotion.DurationEnter)
        assertEquals(520, IntroExitDurationMillis)
        assertEquals(640, ChatEnterDurationMillis)
    }
}