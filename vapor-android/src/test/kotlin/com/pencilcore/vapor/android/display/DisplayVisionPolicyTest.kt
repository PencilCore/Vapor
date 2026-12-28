// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 视觉省 token 策略：精简界面树 / 判断何时值得附带一张低清截图。 */
class DisplayVisionPolicyTest {

    private val normalTree = """
        窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,1080,2400)
        「内容应用」#tab[选](100,50)
        「首页」#title(200,100)
        「推荐」#tab_recommend[点](300,50)
        「关注」#tab_follow[点](420,50)
        「点赞 1.2万」#like[点](900,2000)
        「评论 320」#comment[点](900,2100)
        「我」#me[点](1000,2280)
    """.trimIndent()

    private val gameLikeTree = """
        窗口 #1 type=APPLICATION pkg=com.game title=「Game」 active=true bounds=(0,0,1080,2400)
        [点]<SurfaceView>(540,1200)
        「开始」#start[点](540,1800)
    """.trimIndent()

    @Test
    fun compactKeepsLabelsAndInteractiveNodes() {
        val tree = """
            窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,1080,2400)
            「设置」#btn_set[点](100,200)
            「·」#deco(5,5)
            [点]<ImageView>(900,100)
            「确定」#btn_ok[点]<Button>(500,200)提示「确认」
            （没有可读节点）
        """.trimIndent()
        val out = DisplayVisionPolicy.compactTreeForVision(tree)
        val lines = out.lines()
        assertEquals(3, lines.size)
        assertTrue(lines[0] == "「设置」[点](100,200)")
        assertTrue(lines[1] == "[点]<ImageView>(900,100)")
        assertTrue(lines[2] == "「确定」[点]<Button>(500,200)提示「确认」")
        assertFalse(out.contains("窗口 "))
        assertFalse(out.contains("「·」"))
        assertFalse(out.contains("没有可读节点"))
        // 精简树去掉 #id，省 token
        assertFalse(out.contains("#btn_set"))
        assertFalse(out.contains("#btn_ok"))
    }

    @Test
    fun compactTruncatesLongLabelAndHint() {
        val longLabel = "一".repeat(80)
        val longHint = "二".repeat(40)
        val tree = "「$longLabel」#very_long_id_abcdef[点](10,20)\n「搜索框」#et[输]提示「$longHint」(30,40)"
        val out = DisplayVisionPolicy.compactTreeForVision(tree)
        assertFalse(out.contains("#very_long_id_abcdef"))
        assertFalse(out.contains("#et"))
        val first = out.lines()[0]
        assertTrue(first.contains("…」"))
        assertTrue(first.length < longLabel.length)
        val second = out.lines()[1]
        assertTrue(second.contains("…」"))
        assertTrue(second.length < longHint.length)
        // 坐标保留，便于直接 tap
        assertTrue(first.contains("(10,20)"))
        assertTrue(second.contains("(30,40)"))
    }

    @Test
    fun compactCapsLineCountAndChars() {
        val sb = StringBuilder()
        for (i in 0 until 200) sb.append("「按钮$i」#b$i[点]($i,100)\n")
        val out = DisplayVisionPolicy.compactTreeForVision(sb.toString())
        val bodyLines = out.lines().filter { !it.startsWith("…（已精简") }
        assertTrue(bodyLines.size <= DisplayVisionPolicy.VISION_TREE_MAX_LINES)
        assertTrue(out.contains("已精简"))
        assertTrue(out.contains("共 200 行"))
        val tiny = DisplayVisionPolicy.compactTreeForVision(sb.toString(), maxChars = 120)
        assertTrue(tiny.length < 220)
    }

    @Test
    fun compactReturnsEmptyForNoiseOnlyTree() {
        assertEquals("", DisplayVisionPolicy.compactTreeForVision(""))
        assertEquals("", DisplayVisionPolicy.compactTreeForVision("窗口 #1 pkg=com.demo\n（没有可读节点）"))
        assertEquals("", DisplayVisionPolicy.compactTreeForVision("「·」#a(1,2)\n「—」#b(3,4)"))
    }

    @Test
    fun visionImagesMatchScreenResolution() {
        // 屏幕缩放必须和屏幕一致：读屏图不缩放（长边上限 0 = 原图），1080×2376 的屏幕读屏图就是 1080×2376。
        assertEquals(0, DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE)
        assertEquals(1080 to 2376, DisplayVisionPolicy.visionImageSize(1080, 2376, DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE))
        assertEquals(2376 to 1080, DisplayVisionPolicy.visionImageSize(2376, 1080, DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE))
        // 纯换算函数保留按上限等比缩小的能力（maxSide<=0 = 原尺寸）。
        assertEquals(582 to 1280, DisplayVisionPolicy.visionImageSize(1080, 2376, 1280))
        assertEquals(1080 to 2376, DisplayVisionPolicy.visionImageSize(1080, 2376, 0))
        assertTrue(DisplayVisionPolicy.VISION_IMAGE_QUALITY >= 90)
    }

    @Test
    fun normalTreeDoesNotNeedVision() {
        assertFalse(DisplayVisionPolicy.treeNeedsVision(1, normalTree))
    }

    @Test
    fun emptyOrSparseTreeNeedsVision() {
        assertTrue(DisplayVisionPolicy.treeNeedsVision(1, ""))
        assertTrue(DisplayVisionPolicy.treeNeedsVision(0, normalTree))
        assertTrue(DisplayVisionPolicy.treeNeedsVision(1, "窗口 #1 pkg=com.game active=true"))
        // 只有图标按钮、没有文字
        assertTrue(DisplayVisionPolicy.treeNeedsVision(1, "[点]<ImageView>(540,1200)\n[点]<ImageView>(100,100)"))
        // 游戏/自绘：几乎只有图形 + 一个按钮
        assertTrue(DisplayVisionPolicy.treeNeedsVision(1, gameLikeTree))
        // 启动页：只有应用名
        assertTrue(DisplayVisionPolicy.treeNeedsVision(1, "窗口 #1 pkg=com.demo active=true\n「Demo」#splash(540,1200)"))
    }
}