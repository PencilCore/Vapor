// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.toolCategoryLabel

/** 持续目标工具组在「常驻白名单 / 工具展示 / 分组名」里的接线检查（不依赖 Android 运行时）。 */
class GoalPresentationTest {
    private val goalTools = listOf("create_goal", "get_goal", "update_goal")

    @Test
    fun goalToolsAreAlwaysDirect() {
        goalTools.forEach { name ->
            assertTrue("$name 应默认常驻（DIRECT）", name in ALWAYS_DIRECT_TOOLS)
        }
    }

    @Test
    fun goalToolsHavePresentationSpecsInGoalGroup() {
        assertEquals("目标", toolCategoryLabel("goal"))
        goalTools.forEach { name ->
            val spec = specOf(name)
            assertEquals("goal", spec.group)
            assertTrue("$name 缺少中文标题", spec.title.isNotBlank() && spec.title != name)
            assertTrue("$name 缺少检索关键词", spec.keywords.isNotEmpty())
        }
        assertEquals("创建持续目标", specOf("create_goal").title)
        assertEquals("查看持续目标", specOf("get_goal").title)
        assertEquals("更新持续目标", specOf("update_goal").title)
    }
}