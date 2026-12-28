// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.android.display.ACTION_TREE_DELTA_MAX_CHARS
import com.pencilcore.vapor.android.display.formatPostActionTreeDelta
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTreeDeltaTest {
    private val before = """
        [示例应用]
          「搜索」#1[点]<View>(100,80)
          「发现」#2[点]<View>(100,200)
          「我」#3[点]<View>(100,320)
          「文件传输助手」#4[点](300,500)
          「订阅号消息」#5[点](300,650)
    """.trimIndent()

    private val after = """
        [示例应用]
          「搜索」#1[点]<View>(100,80)
          「发现」#2[点]<View>(100,200)
          「我」#3[点]<View>(100,320)
          「动态」#6[点](300,500)
          「订阅号消息」#5[点](300,650)
    """.trimIndent()

    private fun delta(
        beforeText: String = before,
        afterText: String = after,
        width: Int = 1080,
        height: Int = 2400,
    ): String? = formatPostActionTreeDelta(
        displayId = "d-1",
        packageName = "com.tencent.mm",
        width = width,
        height = height,
        windowCount = 1,
        beforeTreeText = beforeText,
        afterTreeText = afterText,
    )

    @Test
    fun listsOnlyChangedLinesWithParentContext() {
        val out = delta()
        assertNotNull(out)
        out!!
        assertTrue(out.startsWith("[动作后界面树·增量]"))
        assertTrue(out.contains("新增/变化 1 行"))
        assertTrue(out.contains("「动态」#6[点](300,500)"))
        // 父级上下文（根节点）带上，便于模型判断变化挂在哪个容器下
        assertTrue(out.contains("[示例应用]"))
        // 没变化的兄弟节点不必重复出现
        assertTrue(!out.contains("「搜索」"))
        assertTrue(!out.contains("「我」"))
        // 消失的行有提示
        assertTrue(out.contains("另有 1 行消失"))
        assertTrue(out.contains("文件传输助手"))
        // 未列出的行沿用上次坐标，凭据已续期（不再每轮重复整段图例）
        assertTrue(out.contains("凭据已续期"))
        assertTrue(!out.contains("每行=缩进"))
    }

    @Test
    fun fallsBackWhenChangesAreTooLarge() {
        val changed = (0 until 40).joinToString("\n") { "「节点$it」#$it[点](10,$it)" }
        assertNull(delta(beforeText = "", afterText = changed))
        assertNull(delta(beforeText = changed, afterText = ""))
        val beforeMany = (0 until 10).joinToString("\n") { "「旧$it」#$it[点](10,$it)" }
        val afterMany = (0 until 10).joinToString("\n") { "「新$it」#$it[点](10,$it)" }
        assertNull(delta(beforeText = beforeMany, afterText = afterMany))
    }

    @Test
    fun returnsNullWhenNothingChanged() {
        assertNull(delta(beforeText = before, afterText = before))
    }

    @Test
    fun truncatesVeryLargeDelta() {
        val shared = (0 until 100).joinToString("\n") { "  「保持不变的老节点$it」#s$it[点](10,$it)" }
        val beforeText = "[根]\n$shared\n  「旧」#0[点](1,1)"
        val longLabel = "超长文字标签用于把增量树撑过截断上限".repeat(3)
        val changed = (0 until 110).joinToString("\n") { "  「新节点$it$longLabel」#n$it[点](10,$it)" }
        val afterText = "[根]\n$shared\n$changed"
        val out = delta(beforeText = beforeText, afterText = afterText)
        assertNotNull(out)
        assertTrue(out!!.contains("已截断"))
        assertTrue(out.length < ACTION_TREE_DELTA_MAX_CHARS + 120)
    }
}