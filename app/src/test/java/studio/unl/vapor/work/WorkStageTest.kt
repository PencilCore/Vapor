// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkStageTest {
    private fun step(
        toolName: String,
        summary: String = "",
        command: String? = null,
        status: ToolStatus = ToolStatus.Running,
        leadThinking: String = "",
    ): ToolStep = ToolStep(
        callId = "c-$toolName",
        toolName = toolName,
        argumentsSummary = summary,
        command = command,
        status = status,
        leadThinking = leadThinking,
    )

    @Test
    fun detectsEachStageFromExistingSignals() {
        assertEquals(
            WorkStage.Done,
            detectWorkStage(pending = false, thinkingStreaming = false, runningTool = null, answering = false),
        )
        assertEquals(
            WorkStage.Thinking,
            detectWorkStage(pending = true, thinkingStreaming = true, runningTool = null, answering = false),
        )
        assertEquals(
            WorkStage.UsingTool,
            detectWorkStage(pending = true, thinkingStreaming = false, runningTool = step("web_search"), answering = false),
        )
        assertEquals(
            WorkStage.Answering,
            detectWorkStage(pending = true, thinkingStreaming = false, runningTool = null, answering = true),
        )
        assertEquals(
            WorkStage.Waiting,
            detectWorkStage(pending = true, thinkingStreaming = false, runningTool = null, answering = false),
        )
    }

    @Test
    fun runningToolWinsOverAnswering() {
        assertEquals(
            WorkStage.UsingTool,
            detectWorkStage(pending = true, thinkingStreaming = false, runningTool = step("web_search"), answering = true),
        )
    }

    @Test
    fun toolStageShowsToolTitleAndRealArgument() {
        assertEquals("生成中…", workStageLine(WorkStage.Answering, null))
        assertEquals("等待模型回复…", workStageLine(WorkStage.Waiting, null))
        assertEquals("思考中…", workStageLine(WorkStage.Thinking, null))
        assertEquals(null, workStageLine(WorkStage.Done, null))
        assertEquals("调用工具…", workStageLine(WorkStage.UsingTool, null))

        // 带参数的工具：工具中文名 + 这次调用的真实参数摘要。
        assertEquals(
            "调用 联网搜索 · Vapor 阶段检测",
            workStageLine(WorkStage.UsingTool, step("web_search", "Vapor 阶段检测")),
        )
        assertEquals("调用 点击文字 · 确定", workStageLine(WorkStage.UsingTool, step("click_text", "确定")))
        assertEquals("调用 打开应用 · 设置", workStageLine(WorkStage.UsingTool, step("open_app", "设置")))

        // 无参数工具：直接显示工具中文名，不再回退到模糊的分类短语。
        assertEquals("调用 屏幕读取", workStageLine(WorkStage.UsingTool, step("read_screen")))
        assertEquals("调用 电池状态", workStageLine(WorkStage.UsingTool, step("get_battery_status")))

        // argumentsSummary 为空时从格式化参数 JSON 里按 summaryKeys 取。
        assertEquals(
            "调用 本机命令 · adb devices",
            workStageLine(WorkStage.UsingTool, step("run_command", command = """{"command":"adb devices"}""")),
        )

        // 未登记的工具保留原始工具名。
        assertEquals("调用 unknown_tool", workStageLine(WorkStage.UsingTool, step("unknown_tool")))
    }

    @Test
    fun toolStageIgnoresLeadThinkingAndShowsToolSummaryInstead() {
        // 不再从思考里摘「打算：…」式拟人小结，只显示工具名 + 参数摘要（两者不重复）。
        val thought = "好的，我先搜索一下 Vapor 现有的阶段状态实现。"
        assertEquals(
            "调用 联网搜索 · Vapor 阶段检测",
            toolStageLine(step("web_search", "Vapor 阶段检测", leadThinking = thought)),
        )
        // argumentsSummary 是无信息量的占位英文 / 单个枚举词时，不显示参数尾巴。
        assertEquals("调用 联网搜索", toolStageLine(step("web_search", "query", leadThinking = thought)))
    }

    @Test
    fun toolStageTurnsRawEnumsIntoReadableSummary() {
        assertEquals(
            "调用 后台虚拟屏 · 截图",
            toolStageLine(step("display", command = """{"action":"screenshot"}""")),
        )
        assertEquals(
            "调用 后台虚拟屏 · 点击",
            toolStageLine(step("display", command = """{"action":"tap","x":540,"y":1200}""")),
        )
        // 参数里的 XML 残片不能漏到标题里，退回只显示工具名。
        assertEquals(
            "调用 后台虚拟屏",
            toolStageLine(step("display", command = """{"action":"ui<param_value><arg_key>display_id</arg_key>"}""")),
        )
        assertEquals(
            "调用 调节音量 · 媒体音量",
            toolStageLine(step("set_volume", command = """{"stream":"music","volume":60}""")),
        )
        assertEquals(
            "调用 点击网页元素 · 登录",
            toolStageLine(step("browser_click", command = """{"text":"登录"}""")),
        )
        // 纯数字元素编号 / 输入内容（可能是验证码）不上标题。
        assertEquals(
            "调用 点击网页元素",
            toolStageLine(step("browser_click", command = """{"index":0}""")),
        )
        assertEquals(
            "调用 网页输入 · 手机号",
            toolStageLine(step("browser_type", command = """{"text":"151813","into":"手机号"}""")),
        )
        // 内部屏 id、纯数字参数都不显示。
        assertEquals("调用 屏幕读取", toolStageLine(step("read_screen", "vd-45")))
        assertEquals("调用 屏幕读取", toolStageLine(step("read_screen", "100")))
    }

    @Test
    fun everyStageLineFitsOneLine() {
        val tools = listOf(
            step("web_search", "上海 今天 天气 怎么样 需要带伞吗 顺便看看周末的天气"),
            step("web_fetch", "https://example.com/a/very/long/path/that/keeps/going"),
            step("run_command", command = """{"command":"adb shell am force-stop com.example.app"}"""),
            step("vapor_get_state"),
            step("get_battery_status"),
            step("read_screen"),
            step("browser", "登录"),
            step("unknown_tool"),
        )
        val rawLines = tools.map { workStageLine(WorkStage.UsingTool, it)!! } +
            listOf(
                workStageLine(WorkStage.Thinking, null)!!,
                workStageLine(WorkStage.Answering, null)!!,
                workStageLine(WorkStage.Waiting, null)!!,
            )
        for (raw in rawLines) {
            val line = clipStageText(raw)
            assertTrue("$line: ${line.length}", line.length <= WORK_STAGE_TEXT_MAX)
            assertEquals(line, clipStageText(line))
            assertFalse(line, line.contains('\n'))
        }
    }

    @Test
    fun clipStageTextKeepsOneLineAndCapsLength() {
        assertEquals("正在思考…", clipStageText("  正在思考…\n "))
        val clipped = clipStageText("正在调用一个名字非常非常长的工具去做事情")
        assertEquals(WORK_STAGE_TEXT_MAX, clipped.length)
        assertTrue(clipped.endsWith("…"))
    }
}