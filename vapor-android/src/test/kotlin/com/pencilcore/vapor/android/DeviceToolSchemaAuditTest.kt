// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.ContextWrapper
import com.pencilcore.vapor.core.ToolArgumentValidator
import com.pencilcore.vapor.core.ToolCallContent
import com.pencilcore.vapor.core.ToolSchemaAudit
import com.pencilcore.vapor.core.toolSignature
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐个设备工具自检：
 * 1. 工具名不重复、描述非空、JSON Schema 合法（type/properties/required/嵌套类型）；
 * 2. 每个工具的参数签名（写进系统提示「Tools on demand」索引的那一行）可生成、必填参数按 schema 顺序排在前面；
 * 3. 按 schema 生成的最小合法参数（含全部可选参数）能通过 ToolArgumentValidator 校验——
 *    也就是只要模型照着签名传参，工具就一定不会被参数校验打回。
 */
class DeviceToolSchemaAuditTest {
    private fun allTools(): List<DeviceTool> {
        // 单元测试里 android.jar 方法返回默认值：构造工具定义只创建 lambda，不实际访问系统服务。
        val context = ContextWrapper(null)
        return DeviceTools(context, CapabilityGate(context)).all()
    }

    @Test
    fun everyDeviceToolHasUniqueNameAndHealthySchema() {
        val tools = allTools()
        assertTrue("expected the full device tool set, got ${tools.size}", tools.size >= 60)
        val problems = mutableListOf<String>()
        val seen = HashMap<String, Int>()
        for (device in tools) {
            val tool = device.tool
            seen[tool.name] = (seen[tool.name] ?: 0) + 1
            problems += ToolSchemaAudit.audit(tool)
            if (!toolSignature(tool).startsWith(tool.name)) problems += "${tool.name}: 签名没有以工具名开头"
        }
        seen.filter { it.value > 1 }.keys.forEach { name -> problems += "工具名重复注册：$name" }
        assertTrue("工具 schema 自检失败：\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun everyDeviceToolAcceptsSchemaGeneratedArguments() {
        val problems = mutableListOf<String>()
        for (device in allTools()) {
            val tool = device.tool
            val requiredOnly = ToolSchemaAudit.sampleArguments(tool, includeOptional = false)
            val full = ToolSchemaAudit.sampleArguments(tool, includeOptional = true)
            for ((label, args) in listOf("required-only" to requiredOnly, "all-parameters" to full)) {
                val result = runCatching {
                    ToolArgumentValidator.validateToolArguments(
                        tool,
                        ToolCallContent(id = "audit-${tool.name}", name = tool.name, arguments = args),
                    )
                }
                result.exceptionOrNull()?.let { error ->
                    problems += "${tool.name} [$label] 被自己的 schema 拒绝：${error.message}"
                }
            }
        }
        assertTrue("以下工具无法通过参数校验：\n" + problems.joinToString("\n\n"), problems.isEmpty())
    }

    @Test
    fun parameterizedToolsExposeTheirRequiredNamesInSignature() {
        val byName = allTools().associateBy { it.tool.name }
        // 用户报的那个例子：compose_sms 的必填字段是 number（模型此前猜成了 address/text）。
        val sms = byName.getValue("compose_sms").tool
        assertEquals("compose_sms(number, body?)", toolSignature(sms))
        val alarm = byName.getValue("set_alarm").tool
        assertEquals("set_alarm(hour: int, minute: int, label?, skip_ui?: bool)", toolSignature(alarm))
        val timer = byName.getValue("set_timer").tool
        assertTrue(toolSignature(timer).startsWith("set_timer(action"))

        // 每个带必填参数的工具，签名里都必须出现全部必填参数名。
        val missing = mutableListOf<String>()
        for ((name, device) in byName) {
            val tool = device.tool
            val required = ((tool.parameters["required"] ?: continue) as kotlinx.serialization.json.JsonArray)
                .mapNotNull { (it as? JsonPrimitive)?.content }
            val signature = toolSignature(tool)
            for (param in required) {
                if (!signature.contains(param)) missing += "$name: 签名 $signature 缺少必填参数 $param"
            }
        }
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
    }

    @Test
    fun everyToolDeclaresObjectParameters() {
        for (device in allTools()) {
            val params: JsonObject = device.tool.parameters
            assertEquals("${device.tool.name}: parameters.type", "object", (params["type"] as? JsonPrimitive)?.content)
        }
    }

    /**
     * 常驻工具的体积守卫：display 每一轮都随请求下发，描述被写回两万字符级别会直接把「你好」的冷启动基线抬高。
     * 阈值按 2026-12-22 把长尾细节拆到 display(action="help") 后的实测值（描述 4063 / schema 7733）留约 5% 余量；
     * 其余重工具（foreground / vapor_update_settings 等）要么已移到按需，要么在 app 模块的测试里各自守卫。
     * 这里顺带打印 foreground 体积，方便人工对比。
     */
    @Test
    fun displayDescriptionAndSchemaStayWithinBaselineBudget() {
        val byName = allTools().associateBy { it.tool.name }
        val display = byName.getValue("display").tool
        val descriptionChars = display.description.length
        val schemaChars = descriptionChars + display.parameters.toString().length
        println("ToolBudget: display description=$descriptionChars schema=$schemaChars")
        assertTrue("display description should stay under 4300 chars, was $descriptionChars", descriptionChars <= 4300)
        assertTrue("display description + parameters should stay under 8100 chars, was $schemaChars", schemaChars <= 8100)
        // 设备工具体积前五（诊断用）：看下一个该拆谁。
        byName.values.map { it.tool }.sortedByDescending { it.description.length }.take(5).forEach { tool ->
            println("ToolBudget: top ${tool.name} description=${tool.description.length} schema=${tool.description.length + tool.parameters.toString().length}")
        }
        byName["foreground"]?.tool?.let { fg ->
            println("ToolBudget: foreground description=${fg.description.length} schema=${fg.description.length + fg.parameters.toString().length} (on-demand)")
        }
    }

    /** 长尾细节拆到 display(action="help")：常驻描述必须指向 help，help 文本必须真的装着被搬走的那些细则。 */
    @Test
    fun displayHelpActionCarriesTheMovedDetails() {
        val display = allTools().associateBy { it.tool.name }.getValue("display").tool
        assertTrue(display.description.contains("Call help for the full manual"))
        assertTrue(display.parameters.toString().contains("|help"))
        assertTrue(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("display — full manual"))
        assertTrue(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("Scrolling:"))
        // 主屏悬浮窗/小窗不并入虚拟屏观察与动作：help 与参数里都不再出现 overlay / [主屏悬浮窗]。
        assertFalse(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("overlay"))
        assertFalse(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("主屏悬浮窗"))
        assertFalse(display.description.contains("overlay"))
        assertFalse(display.parameters.toString().contains("\"overlay\""))
        assertTrue(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("Locked screen:"))
        assertTrue(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("Stuck auto-recovery"))
        assertTrue(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("sequence(steps)"))
        assertTrue(ScreenOperationPrompts.DISPLAY_HELP_TEXT.contains("Slots:"))
    }

    /** 工具描述里也要写明「明确属于某个已安装 App 的任务优先在 App 里做」，避免模型在图省事时直接选浏览器/联网搜索。 */
    @Test
    fun appUiToolDescriptionsPreferTheDedicatedAppOverBrowser() {
        val byName = allTools().associateBy { it.tool.name }
        val display = byName.getValue("display").tool.description
        assertTrue(display.contains("clearly belongs to a specific installed app"))
        assertTrue(display.contains("inside that app here instead of a browser or shell"))
        val browser = byName.getValue("browser").tool.description
        assertTrue(browser.contains("clearly belong to a specific installed app"))
        assertTrue(browser.contains("use that app via display/foreground first"))
        assertTrue(browser.contains("user asks for the web"))
        assertTrue(browser.contains("after the app route failed"))
    }

    /** 虚拟屏输入能力：显式抓取输入框、输入与删除都回读验证并多通道兜底，说明与 schema 里都要能看到的 action。 */
    @Test
    fun displayToolExposesCaptureInputAndVerifiedDeletion() {
        val display = allTools().associateBy { it.tool.name }.getValue("display").tool
        assertTrue(display.description.contains("capture_input(x?,y?)"))
        assertTrue(display.description.contains("returning its bounds, hint and current text"))
        assertTrue(display.description.contains("text appends to the grabbed field"))
        assertTrue(display.description.contains("read the field back"))
        assertTrue(display.description.contains("delete removes count chars or clear_all"))
        assertTrue(display.parameters.toString().contains("capture_input"))
        assertTrue(display.parameters.toString().contains("input field at that point"))
    }
}