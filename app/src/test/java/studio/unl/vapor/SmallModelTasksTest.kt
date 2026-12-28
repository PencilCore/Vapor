// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmallModelTasksTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun sanitizeTitleStripsPrefixQuotesAndNumbering() {
        assertEquals("周末外滩游玩攻略", SmallModelTasks.sanitizeTitle("标题：「周末外滩游玩攻略」"))
        assertEquals("周末外滩游玩攻略", SmallModelTasks.sanitizeTitle("1. 周末外滩游玩攻略。"))
        assertEquals("咖啡消费电子发票", SmallModelTasks.sanitizeTitle("\"咖啡消费电子发票\"\n说明文字"))
    }

    @Test
    fun sanitizeTitleRejectsEmptyOrStructuredOutput() {
        assertNull(SmallModelTasks.sanitizeTitle("   "))
        assertNull(SmallModelTasks.sanitizeTitle("{\"title\":\"x\"}"))
    }

    @Test
    fun sanitizeTitleStripsInlineThinkingAndPreamble() {
        // 有些服务商把思考过程用 <think> 标签塞在正文里，不能把思考内容当成标题。
        assertEquals("外滩路线规划", SmallModelTasks.sanitizeTitle("<think>用户想去外滩玩</think>\n外滩路线规划"))
        assertNull(SmallModelTasks.sanitizeTitle("<think>用户想去外滩玩"))
        assertEquals("外滩路线规划", SmallModelTasks.sanitizeTitle("好的，以下是标题：\n外滩路线规划"))
        assertEquals("外滩路线规划", SmallModelTasks.sanitizeTitle("**外滩路线规划**"))
    }

    @Test
    fun sanitizeTitleLimitsLength() {
        val long = "一".repeat(40)
        assertEquals(20, SmallModelTasks.sanitizeTitle(long)?.length)
    }

    @Test
    fun legacySettingsWithoutTaskSwitchesDefaultThemOn() {
        val legacy = """{"providerId":"p-backup","modelId":"backup-model","autoTitle":true}"""
        val decoded = json.decodeFromString<SmallModelSettings>(legacy)
        assertTrue(decoded.memoryAnalysis)
        assertTrue(decoded.experienceExtract)
        assertTrue(decoded.learnSummary)
        assertTrue(decoded.autoTitle)
    }

    @Test
    fun followUpQuestionsUseActiveChatModelEvenWhenBackupConfigured() {
        // 「推测三个问题」由本次对话请求的模型自己生成：配了替补模型也不用它。
        val settings = settingsWithBackup()
        assertEquals("backup-model", SmallModelTasks.resolveLightModel(settings)?.model?.modelId)
        assertEquals("chat-model", SmallModelTasks.resolveFollowUpModel(settings)?.model?.modelId)
    }

    @Test
    fun legacySettingsWithoutSuggestThreeQuestionsDefaultsOff() {
        val legacy = """{"selectedProviderId":"p-chat"}"""
        val decoded = json.decodeFromString<VaporSettings>(legacy)
        assertFalse(decoded.suggestThreeQuestions)
    }

    @Test
    fun sanitizeFollowUpQuestionsStripsNumberingQuotesAndPreamble() {
        val raw = """
            好的，以下是三个可能的追问：
            1. 外滩附近有哪些好吃的？
            2. 「地铁怎么去？」
            3) Q: 晚上几点人最少？
            4. 第四条应该被丢掉
        """.trimIndent()
        assertEquals(
            listOf("外滩附近有哪些好吃的？", "地铁怎么去？", "晚上几点人最少？"),
            SmallModelTasks.sanitizeFollowUpQuestions(raw),
        )
    }

    @Test
    fun sanitizeFollowUpQuestionsHandlesThinkingBulletsAndDuplicates() {
        val raw = "<think>先想想用户可能问什么</think>\n- 这个方案要多少钱？\n- 这个方案要多少钱？\n• 工期多久？\n（3）能签合同吗？"
        assertEquals(
            listOf("这个方案要多少钱？", "工期多久？", "能签合同吗？"),
            SmallModelTasks.sanitizeFollowUpQuestions(raw),
        )
        // 只有思考块 / 空输出 / 结构化 JSON → 空列表（界面不显示任何建议）。
        assertTrue(SmallModelTasks.sanitizeFollowUpQuestions("   ").isEmpty())
        assertTrue(SmallModelTasks.sanitizeFollowUpQuestions("<think>没有正文").isEmpty())
        assertTrue(SmallModelTasks.sanitizeFollowUpQuestions("{\"questions\":[\"a\"]}").isEmpty())
    }

    @Test
    fun sanitizeFollowUpQuestionsLimitsLengthAndCount() {
        val long = "问".repeat(80) + "？"
        val result = SmallModelTasks.sanitizeFollowUpQuestions(long)
        assertEquals(1, result.size)
        assertTrue(result[0].length <= 60)
        val many = (1..6).joinToString("\n") { "第${it}个问题是什么？" }
        assertEquals(3, SmallModelTasks.sanitizeFollowUpQuestions(many).size)
    }

    @Test
    fun taskSwitchOffFallsBackToActiveChatModel() {
        val settings = settingsWithBackup(memoryAnalysis = false, experienceExtract = false, learnSummary = false)
        // 开关全部关闭：三个任务都改由当前对话模型执行。
        assertEquals("chat-model", modelIdFor(settings, SmallModelTasks.LightTask.MEMORY_ANALYSIS))
        assertEquals("chat-model", modelIdFor(settings, SmallModelTasks.LightTask.EXPERIENCE_EXTRACT))
        assertEquals("chat-model", modelIdFor(settings, SmallModelTasks.LightTask.LEARN_SUMMARY))
        // 自动总结标题不受这三个开关影响，仍优先走替补模型。
        assertEquals("backup-model", SmallModelTasks.resolveLightModel(settings)?.model?.modelId)
    }

    @Test
    fun taskSwitchOnUsesBackupModelPerTask() {
        val settings = settingsWithBackup(memoryAnalysis = true, experienceExtract = false, learnSummary = true)
        assertEquals("backup-model", modelIdFor(settings, SmallModelTasks.LightTask.MEMORY_ANALYSIS))
        assertEquals("chat-model", modelIdFor(settings, SmallModelTasks.LightTask.EXPERIENCE_EXTRACT))
        assertEquals("backup-model", modelIdFor(settings, SmallModelTasks.LightTask.LEARN_SUMMARY))
    }

    @Test
    fun missingOrInvalidBackupModelFallsBackToActiveChatModel() {
        val unset = settingsWithBackup(configured = false)
        assertEquals("chat-model", modelIdFor(unset, SmallModelTasks.LightTask.MEMORY_ANALYSIS))
        val stale = settingsWithBackup(configured = true).copy(
            providers = settingsWithBackup(configured = true).providers.filterNot { it.id == "p-backup" },
        )
        assertEquals("chat-model", modelIdFor(stale, SmallModelTasks.LightTask.MEMORY_ANALYSIS))
    }

    private fun modelIdFor(settings: VaporSettings, task: SmallModelTasks.LightTask): String? =
        SmallModelTasks.resolveLightModel(settings, task)?.model?.modelId

    private fun settingsWithBackup(
        configured: Boolean = true,
        memoryAnalysis: Boolean = true,
        experienceExtract: Boolean = true,
        learnSummary: Boolean = true,
    ): VaporSettings {
        val chat = ProviderProfile(
            id = "p-chat",
            name = "聊天服务商",
            baseUrl = "https://chat.example.com/v1",
            apiKey = "sk-" + "chat",
            models = listOf(ProviderModel(modelId = "chat-model", displayName = "Chat Model")),
        )
        val backup = ProviderProfile(
            id = "p-backup",
            name = "替补服务商",
            baseUrl = "https://backup.example.com/v1",
            apiKey = "sk-" + "backup",
            models = listOf(ProviderModel(modelId = "backup-model", displayName = "Backup Model")),
        )
        return VaporSettings(
            providers = listOf(chat, backup),
            selectedProviderId = "p-chat",
            selectedModelId = "chat-model",
            smallModel = SmallModelSettings(
                providerId = if (configured) "p-backup" else "",
                modelId = if (configured) "backup-model" else "",
                memoryAnalysis = memoryAnalysis,
                experienceExtract = experienceExtract,
                learnSummary = learnSummary,
            ),
        )
    }
}