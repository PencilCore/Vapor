// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 双指缩放只给用户查看：智能体驱动前按相对缩放倍率算出的复位倍率，必须把各种缩放状态精确送回默认比例。 */
class BrowserZoomResetTest {
    @Test
    fun zoomedPageIsScaledBackToDefault() {
        // 倍率 = innerWidth / visualViewport.width：双指放大到 2.5 倍 → zoomBy(0.4) 回到默认比例。
        assertEquals(0.4f, browserZoomResetFactor(2.5f)!!, 1e-6f)
        // 缩小到 0.5 倍 → zoomBy(2.0) 回到默认比例。
        assertEquals(2f, browserZoomResetFactor(0.5f)!!, 1e-6f)
        // 电脑版页面初始即适配宽度（倍率仍按 1 记）：放大 1.5 倍 → 乘 1/1.5 回到适配宽度。
        assertEquals(1f / 1.5f, browserZoomResetFactor(1.5f)!!, 1e-6f)
    }

    @Test
    fun pageAlreadyAtDefaultScaleNeedsNoReset() {
        // 未缩放：倍率 null（不调用 zoomBy，不打断模型动作）。
        assertNull(browserZoomResetFactor(1f))
        // 2% 容差内的浮点抖动不算缩放。
        assertNull(browserZoomResetFactor(1.01f))
        assertNull(browserZoomResetFactor(0.985f))
        // 倍率无效（脚本读不到返回值 / 0 / 负数 / NaN）：一律不复位。
        assertNull(browserZoomResetFactor(0f))
        assertNull(browserZoomResetFactor(-1.5f))
        assertNull(browserZoomResetFactor(Float.NaN))
        assertNull(browserZoomResetFactor(Float.POSITIVE_INFINITY))
    }

    @Test
    fun extremeZoomFactorsStayWithinZoomByLimits() {
        // WebView.zoomBy 只接受 0.01–100（越界会抛 IllegalStateException）：极端倍率也要钳制在合法范围内。
        assertEquals(0.01f, browserZoomResetFactor(100000f)!!, 0f)
        assertEquals(100f, browserZoomResetFactor(0.001f)!!, 0f)
    }
}