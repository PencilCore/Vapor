// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPresentationTest {
    @Test
    fun everyDeviceToolHasAChineseTitleAndCategory() {
        val titles = mapOf(
            "get_memory_status" to "内存状态",
            "get_cpu_info" to "CPU 信息",
            "click_text" to "点击文字",
            "network_diagnose" to "网络诊断",
            "list_notifications" to "读取通知",
            "set_brightness" to "调节亮度",
            "open_settings" to "打开设置",
            "get_app_permissions" to "应用权限",
        )
        titles.forEach { (name, title) ->
            assertEquals("工具 $name 的中文名", title, toolTitle(name))
        }
        val spec = specOf("get_location")
        assertEquals("当前位置", spec.title)
        assertEquals("个人数据", spec.groupLabel)
        assertTrue(spec.argStyle == ToolArgStyle.None)

        // 未登记的工具用原名兜底
        assertEquals("unknown_tool_xyz", toolTitle("unknown_tool_xyz"))
        assertEquals("other", specOf("unknown_tool_xyz").group)
        assertEquals("其他", specOf("unknown_tool_xyz").groupLabel)
    }

    @Test
    fun highFrequencyToolsCarryColloquialChineseAliases() {
        assertTrue(specOf("display").keywords.containsAll(listOf("手机操作", "点屏幕", "悬浮窗", "按钮")))
        assertTrue(specOf("browser").keywords.containsAll(listOf("上网", "查资料", "浏览网页")))
        assertTrue(specOf("vapor_read_conversation").keywords.containsAll(listOf("之前聊", "聊天记录")))
        assertTrue(specOf("web_search").keywords.containsAll(listOf("搜一下", "查资料")))
    }

    @Test
    fun categoriesMapNewGroupsToChineseLabels() {
        assertEquals("系统信息", toolCategoryLabel("system"))
        assertEquals("系统操作", toolCategoryLabel("actions"))
        assertEquals("声音与硬件", toolCategoryLabel("media"))
        assertEquals("网络诊断", toolCategoryLabel("network"))
        assertEquals("个人数据", toolCategoryLabel("personal"))
        assertEquals("无障碍", toolCategoryLabel("accessibility"))
        assertEquals("Root", toolCategoryLabel("root"))
        assertEquals("自定义", toolCategoryLabel("自定义"))
    }

    @Test
    fun argumentEntriesParseFromJsonObjectAndPrettyString() {
        val obj = buildJsonObject {
            put("text", "你好")
            put("exact", true)
        }
        assertEquals(listOf("text" to "你好", "exact" to "true"), toolArgumentEntries(obj))

        val decoded = parseArgumentEntries("""{"package":"com.tencent.mm","limit":5}""")
        assertEquals(listOf("package" to "com.tencent.mm", "limit" to "5"), decoded)
        assertTrue(parseArgumentEntries("not json").isEmpty())
        assertTrue(parseArgumentEntries(null).isEmpty())
    }

    @Test
    fun stepSummaryAndHeadlinePreferSummaryKeys() {
        val step = ToolStep(
            callId = "c1",
            toolName = "get_app_info",
            argumentsSummary = "",
            command = """{"package": "com.example.app", "extra": "ignored"}""",
        )
        assertEquals("com.example.app", toolStepSummary(step))
        assertEquals("应用详情 · com.example.app", toolStepHeadline(step))

        // 结构化参数里能取到有效摘要时，以参数的 summaryKeys 为准（旧 argumentsSummary 不覆盖它）。
        val withSummary = step.copy(argumentsSummary = "示例应用")
        assertEquals("com.example.app", toolStepSummary(withSummary))
        assertEquals("应用详情 · com.example.app", toolStepHeadline(withSummary))

        // 旧数据没有结构化参数时，才用 argumentsSummary 兜底。
        val legacy = step.copy(argumentsSummary = "示例应用", command = null)
        assertEquals("示例应用", toolStepSummary(legacy))
        assertEquals("应用详情 · 示例应用", toolStepHeadline(legacy))
    }

    @Test
    fun meaninglessArgumentsAreHiddenFromHeadline() {
        fun step(toolName: String, summary: String = "", command: String? = null) = ToolStep(
            callId = "c1",
            toolName = toolName,
            argumentsSummary = summary,
            command = command,
        )
        // 纯数字 / 单个英文枚举词 / 内部 id / XML 残片都不进标题。
        assertEquals("屏幕读取", toolStepHeadline(step("read_screen", "100")))
        assertEquals("屏幕读取", toolStepHeadline(step("read_screen", "vd-45")))
        assertEquals("屏幕读取", toolStepHeadline(step("read_screen", "screenshot")))
        assertEquals("后台虚拟屏 · 截图", toolStepHeadline(step("display", command = """{"action":"screenshot"}""")))

        // 真实数据里出现过的残片："ui<param_value><arg_key>display_id</param_k…"
        val garbled = step(
            "display",
            command = """{"action":"ui<param_value><arg_key>display_id</arg_key></param_value>"}""",
        )
        assertEquals("后台虚拟屏", toolStepHeadline(garbled))
    }

    @Test
    fun durationFormattingCoversSecondsAndMinutes() {
        assertEquals("0.5 秒", formatToolDuration(500))
        assertEquals("1 秒", formatToolDuration(1000))
        assertEquals("1.5 秒", formatToolDuration(1500))
        assertEquals("1 分 5 秒", formatToolDuration(65_000))
        // 毫秒级耗时对用户没意义：直接不显示。
        assertNull(formatToolDuration(99))
        assertNull(formatToolDuration(0))
        assertNull(formatToolDuration(null))
        assertNull(formatToolDuration(-1))
    }

    @Test
    fun verdictPrefersTrailingLineAndCleansFailureText() {
        val success = ToolStep(
            callId = "c1",
            toolName = "get_battery_status",
            argumentsSummary = "",
            resultSummary = "电量：80%\n状态：放电中",
            status = ToolStatus.Success,
        )
        assertEquals("状态：放电中", toolVerdict(success))

        val failed = ToolStep(
            callId = "c2",
            toolName = "root_command",
            argumentsSummary = "",
            resultSummary = "失败 · 未获得 Root 授权 · code=403",
            status = ToolStatus.Failed,
        )
        assertEquals("未获得 Root 授权", toolVerdict(failed))

        val running = success.copy(status = ToolStatus.Running)
        assertNull(toolVerdict(running))
    }

    @Test
    fun verdictHidesModelFacingHintsAndTranslatesErrorCodes() {
        fun step(result: String, status: ToolStatus = ToolStatus.Success) = ToolStep(
            callId = "c1",
            toolName = "display",
            argumentsSummary = "",
            resultSummary = result,
            status = status,
        )
        // 写给模型的提示不进结论行，退回到前面的真实结果行。
        assertEquals(
            "状态：放电中",
            toolVerdict(step("电量：80%\n状态：放电中\n提示：同一文档内编号保持稳定；导航后旧编号失效，需重新 snapshot。")),
        )
        // 整个结果只有提示 / 内部说明：不显示结论。
        assertNull(toolVerdict(step("完成\n提示：不要再次调用同一动作。")))
        assertNull(toolVerdict(step("完成\n（敏感结果未保存）")))

        // 自动检查、暂停、工具缺失、错误码都压成一句短中文。
        assertEquals("界面已变化", toolVerdict(step("[自动检查] 界面已变化：界面新增「频道编辑」。如目标已达成，直接简短回复收尾。")))
        assertEquals("已暂停，未执行", toolVerdict(step("失败 · Tool call \"display\" was not executed: the run was paused by the user (virtual-screen takeover).", ToolStatus.Failed)))
        assertEquals("工具不可用", toolVerdict(step("失败 · Tool browser_tap not found（当前工具表里没有这个工具）。不要再次调用。", ToolStatus.Failed)))
        assertEquals(
            "前台应用已切换",
            toolVerdict(
                step(
                    "失败 · 后台虚拟屏操作失败（FOREGROUND_CHANGED）：虚拟屏当前前台应用是 com.foo；请先重新调用 display(action=\"ui\")。",
                    ToolStatus.Failed,
                ),
            ),
        )

        // 正常但很长的结论压到一行（≤ 24 字），不把整段英文 / 说明顶在下面。
        val long = toolVerdict(step("状态：已完成全部操作并且所有检查项都符合预期目标且没有遗漏。后面的补充说明不应显示。"))!!
        assertEquals(24, long.length)
        assertTrue(long.endsWith("…"))
    }
}