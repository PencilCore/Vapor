// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.android.PermissionTier
import com.pencilcore.vapor.orchestrator.ToolExposure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchestrationToolsTest {
    private fun tool(
        name: String,
        group: String,
        description: String = "",
        deferred: Boolean = false,
        sensitive: Boolean = false,
        enabled: Boolean = true,
        tier: PermissionTier = PermissionTier.NORMAL,
    ) = OrchestrationToolInfo(
        name = name,
        group = group,
        description = description,
        deferred = deferred,
        sensitive = sensitive,
        enabled = enabled,
        tier = tier,
    )

    private val sample = listOf(
        tool("get_time", "time", "Return the current local time"),
        tool("get_battery_status", "device", "Read battery level"),
        tool("clipboard_read", "device", "Read clipboard text", sensitive = true),
        tool("open_url", "apps", "Open a web page", sensitive = true, enabled = false),
        tool("run_command", "shell", "Run a whitelisted shell command", deferred = true, sensitive = true),
        tool("read_screen", "accessibility", "Read the visible screen", sensitive = true, tier = PermissionTier.ACCESSIBILITY),
        tool("web_search", "web", "Search the web", enabled = false),
        tool("load_skill", "skills", "Load a skill body"),
    )

    @Test
    fun emptyQueryAndAllFilterKeepsRegistrationOrder() {
        val result = filterOrchestrationTools(sample, query = "", filter = ToolFilter.All)
        assertEquals(sample.map { it.name }, result.map { it.name })
    }

    @Test
    fun filterByEnabledState() {
        val enabled = filterOrchestrationTools(sample, "", ToolFilter.Enabled).map { it.name }
        val disabled = filterOrchestrationTools(sample, "", ToolFilter.Disabled).map { it.name }
        assertEquals(listOf("get_time", "get_battery_status", "clipboard_read", "run_command", "read_screen", "load_skill"), enabled)
        assertEquals(listOf("open_url", "web_search"), disabled)
    }

    @Test
    fun filterByExposureAndSensitivity() {
        assertEquals(
            listOf("run_command"),
            filterOrchestrationTools(sample, "", ToolFilter.Deferred).map { it.name },
        )
        val sensitive = filterOrchestrationTools(sample, "", ToolFilter.Sensitive).map { it.name }
        assertTrue("clipboard_read" in sensitive)
        assertTrue("open_url" in sensitive)
        assertTrue("run_command" in sensitive)
        assertTrue("read_screen" in sensitive)
        assertTrue("get_time" !in sensitive)
    }

    @Test
    fun queryMatchesNameDescriptionAndGroupLabel() {
        // 工具名（英文，大小写不敏感）
        assertEquals(
            listOf("get_battery_status"),
            filterOrchestrationTools(sample, "BATTERY", ToolFilter.All).map { it.name },
        )
        // 说明文字
        assertEquals(
            listOf("clipboard_read"),
            filterOrchestrationTools(sample, "clipboard", ToolFilter.All).map { it.name },
        )
        // 分组中文名
        assertEquals(
            listOf("read_screen"),
            filterOrchestrationTools(sample, "无障碍", ToolFilter.All).map { it.name },
        )
        // 多个关键词需同时命中（空格分隔，各自可命中名称 / 说明 / 分组）
        assertEquals(
            listOf("run_command"),
            filterOrchestrationTools(sample, "shell command", ToolFilter.All).map { it.name },
        )
        assertEquals(
            emptyList<String>(),
            filterOrchestrationTools(sample, "shell 不存在", ToolFilter.All).map { it.name },
        )
    }

    @Test
    fun queryAndFilterCombine() {
        // web 相关工具全部处于停用状态，因此「已启用」筛选下搜 web 没有结果
        assertEquals(
            emptyList<String>(),
            filterOrchestrationTools(sample, "web", ToolFilter.Enabled).map { it.name },
        )
        assertEquals(
            listOf("load_skill"),
            filterOrchestrationTools(sample, "load", ToolFilter.Enabled).map { it.name },
        )
    }

    @Test
    fun groupsAreOrderedDeviceFirstAndDemoLast() {
        val groups = groupOrchestrationTools(sample).map { it.first }
        assertEquals(
            listOf("device", "apps", "shell", "accessibility", "web", "time", "skills"),
            groups,
        )
        val labels = groups.map { toolGroupLabel(it) }
        assertEquals(listOf("设备", "应用", "终端", "无障碍", "联网", "时间", "技能"), labels)
    }

    @Test
    fun unknownGroupFallsBackToRawNameAndSortsLast() {
        assertEquals("custom", toolGroupLabel("custom"))
        val groups = groupOrchestrationTools(sample + tool("ping", "custom")).map { it.first }
        assertEquals("custom", groups.last())
        assertTrue(toolGroupRank("custom") > toolGroupRank("skills"))
    }

    @Test
    fun onlyCoreToolsStayDirectUnderTheCentralPolicy() {
        assertTrue(ALWAYS_DIRECT_TOOLS.isNotEmpty())
        assertTrue(ALWAYS_DIRECT_TOOLS.all { exposureOf(it) == ToolExposure.DIRECT })
        // P0 核心：对话 / 记忆 / 知识库基础能力常驻，避免热路径多一轮 tool_search
        assertEquals(ToolExposure.DIRECT, exposureOf("get_time"))
        assertEquals(ToolExposure.DIRECT, exposureOf("memory_read"))
        assertEquals(ToolExposure.DIRECT, exposureOf("memory_write"))
        assertEquals(ToolExposure.DIRECT, exposureOf("kb_record"))
        // P1 高频
        assertEquals(ToolExposure.DIRECT, exposureOf("display"))
        assertEquals(ToolExposure.DIRECT, exposureOf("kb_read"))
        assertEquals(ToolExposure.DIRECT, exposureOf("kb_search"))
        assertEquals(ToolExposure.DIRECT, exposureOf("search_contacts"))
        // 联网搜索与内置浏览器默认不下发（按需）：需要时由模型按名直调 / tool_search 调出，
        // 或在「编排 → 工具 → 联网与浏览器」里把分级切到「常驻」才每轮直接下发
        assertEquals(ToolExposure.DEFERRED, exposureOf("web_search"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("web_fetch"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("browser"))
        // 低频 + 大 schema 的工具移到按需：仍完整注册，靠索引按名直调 / 检索 / tool_search 激活
        assertTrue(ON_DEMAND_MOVED_TOOLS.isNotEmpty())
        assertTrue(ON_DEMAND_MOVED_TOOLS.none { it in ALWAYS_DIRECT_TOOLS })
        ON_DEMAND_MOVED_TOOLS.forEach { name ->
            assertEquals("$name should be on-demand by default", ToolExposure.DEFERRED, exposureOf(name))
        }
        assertEquals(ToolExposure.DEFERRED, exposureOf("foreground"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("vapor_read_conversation"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("experience_save"))
        // 第二轮按需瘦身：schema 偏大、只在特定任务用，按名直调 / 检索召回
        assertEquals(ToolExposure.DEFERRED, exposureOf("terminal"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("screenshot"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("deliver_files"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("experience_search"))
        // P2/P3 仍按需加载
        assertEquals(ToolExposure.DEFERRED, exposureOf("toggle_torch"))
        assertEquals(ToolExposure.DEFERRED, exposureOf("roll_dice"))
    }

    @Test
    fun demotedToolsCanStillBeMadeDirectByUserOverride() {
        ON_DEMAND_MOVED_TOOLS.forEach { name ->
            assertEquals(ToolExposure.DIRECT, exposureOf(name, directOverrides = setOf(name)))
        }
    }

    @Test
    fun userExposureOverridesWinOverDefaultPolicy() {
        assertEquals(
            ToolExposure.DEFERRED,
            exposureOf("get_time", deferredOverrides = setOf("get_time")),
        )
        assertEquals(
            ToolExposure.DIRECT,
            exposureOf("toggle_torch", directOverrides = setOf("toggle_torch")),
        )
        assertEquals(
            ToolExposure.DIRECT,
            exposureOf("roll_dice", directOverrides = setOf("roll_dice")),
        )
        assertEquals(
            ToolExposure.DEFERRED,
            exposureOf("display", deferredOverrides = setOf("display")),
        )
    }

    @Test
    fun promptSectionTitlePrefersLocalizedLabel() {
        val identity = OrchestrationPromptSection("identity", 0, null, "x")
        val principles = OrchestrationPromptSection("principles", 10, "Principles", "x")
        val custom = OrchestrationPromptSection("custom", 99, "Custom Title", "x")
        val untitled = OrchestrationPromptSection("misc", 50, null, "x")
        assertEquals("身份设定", promptSectionTitle(identity))
        assertEquals("行为原则", promptSectionTitle(principles))
        assertEquals("Custom Title", promptSectionTitle(custom))
        assertEquals("misc", promptSectionTitle(untitled))
    }
}