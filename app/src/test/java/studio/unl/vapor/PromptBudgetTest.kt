// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.CorePrompts
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 新会话静态基线预算守卫（标准模式）：
 * 这些系统提示词分段每一轮都会随请求下发，任何一段明显膨胀都会直接抬高「你好」这类简单请求的冷启动成本。
 * 基线覆盖真实任务模式系统提示的全部固定分段：核心四层（identity / principles / style / boundaries）+
 * app 产品政策（input_handling / voice / device / memory / web）；persona / project 按会话变化、
 * Skills 与 Tools on demand 索引随工具注册表变化，单独由 promptBudgetReport 统计，不在这份静态表里。
 * 阈值按重构后的实测长度留了约 10% 余量；超了就说明有新文案加进来了，先想清楚是否真的需要常驻。
 * token 估算按英文约 3.8 字符/token（仅用于数量级判断）。
 */
class PromptBudgetTest {

    /** 标准模式默认设置（加速模式关、全部工具按默认启用）下的全部静态系统提示词分段。 */
    private fun standardPromptSections(): Map<String, String> {
        val settings = VaporSettings()
        return linkedMapOf(
            "identity" to VaporPrompts.identity("Test Model"),
            "principles" to CorePrompts.CORE_PRINCIPLES,
            "style" to CorePrompts.DEFAULT_STYLE,
            "boundaries" to CorePrompts.ACTION_BOUNDARIES,
            "input_handling" to VaporPrompts.INPUT_HANDLING,
            "time" to VaporPrompts.TIME_RULE,
            "voice" to VaporPrompts.voicePolicy(autoReadEnabled = true),
            "device" to VaporPrompts.devicePolicy(settings, virtualDisplaySupported = true),
            "memory" to VaporPrompts.memoryPolicy(),
            "deliver_files" to VaporPrompts.DELIVER_FILES_POLICY,
            "web" to VaporPrompts.webPolicy(settings),
        )
    }

    @Test
    fun eachStandardSectionStaysWithinBudget() {
        val sections = standardPromptSections()
        val limits = mapOf(
            "identity" to 500,
            "principles" to 2_000,
            "style" to 850,
            "boundaries" to 1_050,
            "input_handling" to 450,
            "voice" to 650,
            "device" to 2_800,
            "memory" to 900,
            "deliver_files" to 450,
            "web" to 700,
        )
        limits.forEach { (name, limit) ->
            val length = sections.getValue(name).length
            assertTrue("$name prompt section should stay under $limit chars, was $length", length <= limit)
        }
    }

    @Test
    fun standardPromptSectionsStayWithinTotalBudget() {
        val sections = standardPromptSections()
        val total = sections.values.sumOf { it.length }
        val report = sections.map { (name, text) -> "$name=${text.length}" }.joinToString(", ")
        println("PromptBudget: total=$total chars (~${total / 3.8} tok) | $report")
        assertTrue(
            "standard prompt sections should stay under 11500 chars ($report), was $total",
            total <= 11_500,
        )
        // 约 2.7k token 左右（11500 / 3.8 ≈ 3026），留一点余量但不超过 3k token。
        assertTrue("estimated prompt tokens should stay under 3000", total / 3.8 < 3_000)
    }

    @Test
    fun promptSectionsAreDeterministicForPrefixCache() {
        val first = standardPromptSections()
        val second = standardPromptSections()
        assertTrue("prompt sections must be byte-identical across builds", first == second)
    }

    @Test
    fun identityCarriesCurrentModelWithoutChangingStaticIdentity() {
        val base = VaporPrompts.IDENTITY
        val withModel = VaporPrompts.identity("Claude Sonnet 4.6")
        assertTrue(withModel.startsWith(base))
        assertTrue(withModel.contains("Current model: Claude Sonnet 4.6."))
        assertTrue(VaporPrompts.identity("") == base)
        // 空模型名 / 多行模型名都清理成一行。
        assertTrue(!VaporPrompts.identity("Bad\nModel").contains("\nModel"))
    }
}