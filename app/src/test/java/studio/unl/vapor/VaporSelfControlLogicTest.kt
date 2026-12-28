// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import studio.unl.vapor.work.specOf
import studio.unl.vapor.work.toolCategoryLabel

class VaporSelfControlLogicTest {
    @Test
    fun pageLabelsAreHumanReadable() {
        assertEquals("虚拟屏页", selfPageLabel("virtual"))
        assertEquals("主界面", selfPageLabel("home"))
        assertEquals("对话页", selfPageLabel("chat"))
        assertEquals("工作台页", selfPageLabel("workspace"))
        assertEquals("用量统计", selfPageLabel("usage"))
        assertEquals("设置页", selfPageLabel("settings"))
    }

    @Test
    fun settingsSectionsMapToDepths() {
        assertEquals(0, settingsDepthForSection(null))
        assertEquals(0, settingsDepthForSection("root"))
        assertEquals(1, settingsDepthForSection("providers"))
        assertEquals(3, settingsDepthForSection("外观"))
        assertEquals(4, settingsDepthForSection("haptic"))
        // 聊天行距并入「显示与文字」（25），旧分区名仍落到 25。
        assertEquals(25, settingsDepthForSection("line_height"))
        assertEquals(25, settingsDepthForSection("聊天行距"))
        assertEquals(25, settingsDepthForSection("显示与文字"))
        assertEquals(6, settingsDepthForSection("web_search"))
        // 联网搜索与浏览器合并为「网络能力」入口：旧「浏览器」分区名与「网络能力」别名都落到同一页。
        assertEquals(22, settingsDepthForSection("browser"))
        assertEquals(22, settingsDepthForSection("网络能力"))
        assertEquals(22, settingsDepthForSection("network_capability"))
        assertEquals(18, settingsDepthForSection("省电策略"))
        assertEquals(18, settingsDepthForSection("加速模式"))
        assertEquals(18, settingsDepthForSection("性能与省电"))
        // 原「编排」页已拆分进设置 → 能力：旧分区名回到设置首页，各子页按新分区名直达。
        assertEquals(0, settingsDepthForSection("编排"))
        assertEquals(0, settingsDepthForSection("orchestration"))
        assertEquals(27, settingsDepthForSection("提示词"))
        assertEquals(27, settingsDepthForSection("prompt"))
        assertEquals(29, settingsDepthForSection("工具"))
        assertEquals(29, settingsDepthForSection("tools"))
        assertEquals(30, settingsDepthForSection("技能"))
        assertEquals(30, settingsDepthForSection("skills"))
        assertEquals(31, settingsDepthForSection("上下文压缩"))
        assertEquals(31, settingsDepthForSection("context"))
        assertEquals(32, settingsDepthForSection("子 Agent"))
        assertEquals(32, settingsDepthForSection("subagent"))
        assertEquals(33, settingsDepthForSection("设备能力"))
        assertEquals(33, settingsDepthForSection("capabilities"))
        assertEquals(34, settingsDepthForSection("程序日志"))
        assertEquals(34, settingsDepthForSection("program_log"))
        // 模型重试已收进二级页（设置 → 模型 → 模型重试）。
        assertEquals(35, settingsDepthForSection("model_retry"))
        assertEquals(35, settingsDepthForSection("retry"))
        assertEquals(35, settingsDepthForSection("模型重试"))
        assertEquals(35, settingsDepthForSection("重试策略"))
        // 资源管理 / 备份与恢复 / 清空数据聚合页。
        assertEquals(28, settingsDepthForSection("存储管理"))
        assertEquals(28, settingsDepthForSection("storage"))
        assertEquals(11, settingsDepthForSection("资源管理"))
        assertEquals(24, settingsDepthForSection("备份与恢复"))
        assertEquals(14, settingsDepthForSection("tool_approval"))
        assertEquals(14, settingsDepthForSection("privacy"))
        assertEquals(14, settingsDepthForSection("隐私"))
        assertEquals(14, settingsDepthForSection("脱敏"))
        assertEquals(17, settingsDepthForSection("permissions"))
        assertEquals(17, settingsDepthForSection("permission"))
        assertEquals(17, settingsDepthForSection("权限"))
        assertEquals(17, settingsDepthForSection("权限与能力"))
        assertEquals(20, settingsDepthForSection("mcp"))
        assertEquals(20, settingsDepthForSection("MCP"))
        assertEquals(26, settingsDepthForSection("clear_data"))
        assertEquals(26, settingsDepthForSection("清空数据"))
        assertNull(settingsDepthForSection("not-a-section"))
    }

    @Test
    fun thinkingAccentAndHapticParsersAcceptEnglishAndChinese() {
        assertEquals(ThinkingLevel.OFF, parseSelfThinking("关闭"))
        assertEquals(ThinkingLevel.HIGH, parseSelfThinking("high"))
        assertEquals(ThinkingLevel.MAX, parseSelfThinking("MAX"))
        assertEquals(ThinkingLevel.XHIGH, parseSelfThinking("极高"))
        assertNull(parseSelfThinking("bogus"))

        assertEquals(AccentColor.BLUE, parseSelfAccent("蓝色"))
        assertEquals(AccentColor.PURPLE, parseSelfAccent("purple"))
        assertNull(parseSelfAccent("rainbow"))

        assertEquals(HapticBeat.CHAR, parseSelfHapticBeat("跟字"))
        assertEquals(HapticBeat.PUNCTUATION, parseSelfHapticBeat("punct"))
        assertNull(parseSelfHapticBeat("fast"))

        assertEquals(HapticStrength.STRONG, parseSelfHapticStrength("重"))
        assertEquals(HapticStrength.MEDIUM, parseSelfHapticStrength("medium"))
        assertNull(parseSelfHapticStrength("max"))

        assertEquals(HapticMotor.ECCENTRIC, parseSelfHapticMotor("转子"))
        assertEquals(HapticMotor.LINEAR, parseSelfHapticMotor("LRA"))
        assertNull(parseSelfHapticMotor("belt"))
    }

    @Test
    fun percentNormalizerAcceptsFractionOrPercent() {
        assertEquals(0f, normalizeSelfPercent(0.0), 0.0001f)
        assertEquals(0.35f, normalizeSelfPercent(0.35), 0.0001f)
        assertEquals(0.35f, normalizeSelfPercent(35.0), 0.0001f)
        assertEquals(1f, normalizeSelfPercent(100.0), 0.0001f)
        assertEquals(1f, normalizeSelfPercent(180.0), 0.0001f)
        assertEquals(0f, normalizeSelfPercent(Double.NaN), 0.0001f)
    }

    @Test
    fun approvalModeAliasesNormalize() {
        assertEquals(ToolApprovalSettings.MODE_ASK, parseSelfApprovalMode("按需确认"))
        assertEquals(ToolApprovalSettings.MODE_ASK, parseSelfApprovalMode("ask"))
        assertEquals(ToolApprovalSettings.MODE_AUTO, parseSelfApprovalMode("不需要确认"))
        assertEquals(ToolApprovalSettings.MODE_AUTO, parseSelfApprovalMode("AUTO"))
        assertEquals(ToolApprovalSettings.MODE_FULL, parseSelfApprovalMode("全部放行"))
        assertEquals(ToolApprovalSettings.MODE_FULL, parseSelfApprovalMode("full"))
        assertNull(parseSelfApprovalMode("sometimes"))
    }

    @Test
    fun vaporToolsHaveChinesePresentationAndCategory() {
        assertEquals("Vapor 自身", toolCategoryLabel("vapor"))
        assertEquals("Vapor 状态", specOf("vapor_get_state").title)
        assertEquals("vapor", specOf("vapor_update_settings").group)
        assertEquals("修改 Vapor 设置", specOf("vapor_update_settings").title)
        assertEquals("vapor", specOf("vapor_manage_conversation").group)
        assertEquals("vapor", specOf("vapor_read_conversation").group)
        assertEquals("读取会话消息", specOf("vapor_read_conversation").title)
        assertEquals("搜索历史会话", specOf("vapor_search_conversations").title)
    }
}