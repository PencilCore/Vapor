// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Test

/** 坐标模型测试：图片缩放尺寸取整 + 读屏图坐标系（模型坐标 = 屏幕像素，与附图 1:1）的换算与界面树缩放。 */
class DisplayVisionCoordinateTest {

    @Test
    fun visionImageSizeMatchesHelperRounding() {
        assertEquals(252 to 560, DisplayVisionPolicy.visionImageSize(1080, 2400, 560))
        assertEquals(560 to 252, DisplayVisionPolicy.visionImageSize(2400, 1080, 560))
        // 0 / 负数 = 不缩放（原图）；本来就不超过上限也不缩放
        assertEquals(1080 to 2400, DisplayVisionPolicy.visionImageSize(1080, 2400, 0))
        assertEquals(1080 to 2400, DisplayVisionPolicy.visionImageSize(1080, 2400, -1))
        assertEquals(336 to 560, DisplayVisionPolicy.visionImageSize(480, 800, 560))
        assertEquals(280 to 560, DisplayVisionPolicy.visionImageSize(480, 960, 560))
    }

    @Test
    fun scaleTreeConvertsCentersBoundsWindowAndGeometry() {
        val tree = listOf(
            "窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,1080,2400)",
            "screen=1080x2400 status_bar=96 nav_bar=120 cutout=80",
            "「设置」#btn_set[点](100,201)",
            "「确定」#btn_ok[点]<Button>提示「确认(3)」(500,200)",
            "「话费(100)」#item[点](300,400)[200,300,400,500]",
            "「[列表]」#list[点](20,40)[10,30,30,50]",
            "窗口 #9 type=APPLICATION pkg=com.float bounds=(100,200,500,600)",
            "[点]<ImageView>(540,1200)",
        ).joinToString("\n")

        val out = DisplayVisionPolicy.scaleTreeToModelSpace(tree, 0.5f, 0.5f, 540, 1200)
        val lines = out.lines()
        assertEquals(
            "窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,540,1200)",
            lines[0],
        )
        assertEquals("screen=540x1200 status_bar=48 nav_bar=60 cutout=40", lines[1])
        // 201*0.5 = 100.5 → 四舍五入 101
        assertEquals("「设置」#btn_set[点](50,101)", lines[2])
        // 标签与提示里的数字/括号保持原样，只换算行尾中心
        assertEquals("「确定」#btn_ok[点]<Button>提示「确认(3)」(250,100)", lines[3])
        // 行尾中心与可交互节点 bounds [l,t,r,b] 同时换算
        assertEquals("「话费(100)」#item[点](150,200)[100,150,200,250]", lines[4])
        // 标签本身带方括号不被误当成 bounds
        assertEquals("「[列表]」#list[点](10,20)[5,15,15,25]", lines[5])
        assertEquals("窗口 #9 type=APPLICATION pkg=com.float bounds=(50,100,250,300)", lines[6])
        assertEquals("[点]<ImageView>(270,600)", lines[7])
    }

    @Test
    fun scaleTreeClampsToImageAndIdentityReturnsSameText() {
        // 1:1 原样返回；超出图范围的坐标夹在图宽高 - 1
        val tree = "「边缘」#edge[点](1080,2400)"
        assertEquals(tree, DisplayVisionPolicy.scaleTreeToModelSpace(tree, 1f, 1f, 1080, 2400))
        assertEquals("「边缘」#edge[点](539,1199)", DisplayVisionPolicy.scaleTreeToModelSpace(tree, 0.5f, 0.5f, 540, 1200))
    }

    @Test
    fun modelSpaceRoundTripMatchesScreenshotPixels() {
        // 屏幕缩放必须和屏幕一致：读屏图默认与屏幕 1:1（VISION_IMAGE_MAX_SIDE = 0），1080x2376 的屏幕附图就是 1080x2376。
        assertEquals(1080 to 2376, DisplayVisionPolicy.visionImageSize(1080, 2376, DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE))
        // 纯换算函数（万一附图被缩小成 582x1280）：屏幕中心与树里坐标按同一比例换算回源屏像素
        assertEquals(582 to 1280, DisplayVisionPolicy.visionImageSize(1080, 2376, 1280))
        assertEquals(291, DisplayVisionPolicy.sourceToModelX(540, 1080, 582))
        assertEquals(640, DisplayVisionPolicy.sourceToModelY(1188, 2376, 1280))
        assertEquals(540f, DisplayVisionPolicy.modelToSourceX(291f, 582, 1080), 0.01f)
        assertEquals(1188f, DisplayVisionPolicy.modelToSourceY(640f, 1280, 2376), 0.01f)

        // 超出读屏图范围的模型坐标夹在图内（不外溢），负值夹到 0
        assertEquals(0f, DisplayVisionPolicy.modelToSourceX(-5f, 582, 1080), 0.01f)
        assertEquals(0f, DisplayVisionPolicy.modelToSourceY(-5f, 1280, 2376), 0.01f)
        assertEquals(1078.14f, DisplayVisionPolicy.modelToSourceX(9999f, 582, 1080), 0.05f)
        assertEquals(2374.14f, DisplayVisionPolicy.modelToSourceY(9999f, 1280, 2376), 0.05f)

        // 默认 1:1（空间 = 屏幕像素 1080x2376）：原样往返，右下角夹到最后一像素
        assertEquals(540, DisplayVisionPolicy.sourceToModelX(540, 1080, 1080))
        assertEquals(1188, DisplayVisionPolicy.sourceToModelY(1188, 2376, 2376))
        assertEquals(540f, DisplayVisionPolicy.modelToSourceX(540f, 1080, 1080), 0.01f)
        assertEquals(1188f, DisplayVisionPolicy.modelToSourceY(1188f, 2376, 2376), 0.01f)
        assertEquals(1079f, DisplayVisionPolicy.modelToSourceX(2376f, 1080, 1080), 0.01f)
        assertEquals(2375f, DisplayVisionPolicy.modelToSourceY(9999f, 2376, 2376), 0.01f)

        // 横屏 2376x1080：默认同样 1:1；按比例缩小时 2376x1080 → 1280x582 按各自宽高比例走
        assertEquals(2376 to 1080, DisplayVisionPolicy.visionImageSize(2376, 1080, DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE))
        assertEquals(1280 to 582, DisplayVisionPolicy.visionImageSize(2376, 1080, 1280))
        assertEquals(640, DisplayVisionPolicy.sourceToModelX(1188, 2376, 1280))
        assertEquals(291, DisplayVisionPolicy.sourceToModelY(540, 1080, 582))
        assertEquals(1188f, DisplayVisionPolicy.modelToSourceX(640f, 1280, 2376), 0.01f)
        assertEquals(540f, DisplayVisionPolicy.modelToSourceY(291f, 582, 1080), 0.01f)
    }

    @Test
    fun treeToModelSpaceMatchesScreenshotSize() {
        val tree = listOf(
            "窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,1080,2376)",
            "screen=1080x2376 status_bar=96 nav_bar=120 cutout=80",
            "「设置」#btn_set[点](540,1188)",
            "「话费(100)」#item[点](100,201)[0,0,1080,2376]",
        ).joinToString("\n")

        // 默认读屏图与屏幕 1:1（1080x2376）：界面树本来就是屏幕像素，原样返回
        assertEquals(tree, DisplayVisionPolicy.treeToModelSpace(tree, 1080, 2376, 1080, 2376))

        // 纯换算函数：若附图被缩小成 582x1280，界面树里的坐标同样能换算成这张截图的像素坐标
        val out = DisplayVisionPolicy.treeToModelSpace(tree, 1080, 2376, 582, 1280)
        val lines = out.lines()
        assertEquals(
            "窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,581,1279)",
            lines[0],
        )
        // 几何行也按同一比例：screen=582x1280，status_bar 96→52，nav_bar 120→65，cutout 80→43
        assertEquals("screen=582x1280 status_bar=52 nav_bar=65 cutout=43", lines[1])
        // 正则只换算行尾中心与 bounds，标签内的数字/括号原样保留
        assertEquals("「设置」#btn_set[点](291,640)", lines[2])
        assertEquals("「话费(100)」#item[点](54,108)[0,0,581,1279]", lines[3])

        // 空树/无效源屏尺寸安全返回
        assertEquals("", DisplayVisionPolicy.treeToModelSpace("", 1080, 2376, 582, 1280))
        assertEquals(tree, DisplayVisionPolicy.treeToModelSpace(tree, 0, 2376, 582, 1280))
    }
}