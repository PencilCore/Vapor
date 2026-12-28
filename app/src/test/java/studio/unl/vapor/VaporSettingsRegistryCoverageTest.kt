// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置覆盖率守门：`docs/settings-fields.md` 里的每个设置字段都必须能用 `vapor_update_settings` 修改
 * （映射到注册表 schema 中的一个键）；确属只读 / 非设置项 / 由专用工具管理的，必须在下面显式登记并写明理由
 * （同步见 `docs/settings-fields.md`「模型可改设置（vapor_update_settings）」一节）。
 *
 * 新增设置项忘了同步注册表 / 文档时本测试会失败；改了字段名或删了设置项时也会提示清理。
 */
class VaporSettingsRegistryCoverageTest {

    @Test
    fun everyDocumentedSettingFieldIsExposedOrExplicitlyExcluded() {
        val schemaKeys = vaporSettingSchemaEntries().map { it.key }.toSet()
        val missing = ArrayList<String>()
        var exposed = 0
        var excluded = 0

        documentedFields().forEach { (owner, field) ->
            val key = keyFor(owner, field)
            if (key == null) {
                excluded++
            } else {
                if (key in schemaKeys) exposed++ else missing += "$owner.$field → $key"
            }
        }

        assertTrue("从 docs/settings-fields.md 解析到的字段太少，检查文档表格格式", exposed + excluded > 200)
        assertTrue(
            "以下设置字段还没有暴露给 vapor_update_settings（加进 VaporSettingsRegistry.kt 或 " +
                "VaporSettingsRegistryExtra.kt；确属只读 / 非设置项的登记到 EXCLUDED_FIELDS 并写明理由）：\n" +
                missing.joinToString("\n"),
            missing.isEmpty(),
        )
    }

    @Test
    fun schemaKeysAreUnique() {
        val keys = vaporSettingSchemaEntries().map { it.key }
        val duplicates = keys.groupBy { it }.filter { it.value.size > 1 }.keys
        assertTrue("vapor_update_settings 的 schema 键重复：$duplicates", duplicates.isEmpty())
    }

    @Test
    fun everySpecHasSchemaEntryAndDescription() {
        val entries = vaporSettingSchemaEntries().associateBy { it.key }
        (VAPOR_SETTING_SPECS + VAPOR_EXTRA_SETTING_SPECS).forEach { spec ->
            val entry = entries[spec.key] ?: error("缺少 schema 条目：${spec.key}")
            assertTrue("schema 描述为空：${spec.key}", entry.description.isNotBlank())
            assertEquals("枚举参数与 schema 不一致：${spec.key}", spec.enumValues, entry.enumValues)
        }
        assertEquals(
            "schema 条目数应与注册表规格数一致",
            entries.size,
            (VAPOR_SETTING_SPECS + VAPOR_EXTRA_SETTING_SPECS).distinctBy { it.key }.size +
                APPEARANCE_SETTING_ENTRIES.size + HAPTIC_SETTING_ENTRIES.size + DYNAMIC_TOOL_SWITCH_ENTRIES.size,
        )
    }

    /** 从 docs/settings-fields.md 的表格行 ``| `Class.field` | ... |`` 解析出所有设置字段（只读设置类章节）。 */
    private fun documentedFields(): List<Pair<String, String>> {
        val doc = listOf(File("docs/settings-fields.md"), File("../docs/settings-fields.md")).firstOrNull { it.exists() }
        assertNotNull("找不到 docs/settings-fields.md（工作目录：${File("").absolutePath}）", doc)
        val row = Regex("^\\|\\s*`([A-Za-z0-9]+)\\.([A-Za-z0-9]+)`\\s*\\|")
        val owners = KNOWN_OWNERS + SKIPPED_OWNERS
        var current: String? = null
        val result = ArrayList<Pair<String, String>>()
        doc!!.readLines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("## ")) {
                current = trimmed.removePrefix("## ").trim().substringBefore(" ")
            } else if (current != null && current in owners) {
                val match = row.find(trimmed) ?: return@forEach
                if (match.groupValues[1] == current) result += match.groupValues[1] to match.groupValues[2]
            }
        }
        return result.distinct()
    }

    /**
     * 字段 → vapor_update_settings 键；返回 null 表示该字段在 [EXCLUDED_FIELDS] / [SKIPPED_OWNERS] 里登记为
     * 只读 / 非设置项 / 由专用工具管理。未登记的类直接抛错，强制新增设置类时同步这里。
     */
    private fun keyFor(owner: String, field: String): String? {
        if (owner in SKIPPED_OWNERS) return null
        if (owner !in KNOWN_OWNERS) error("未登记映射的设置类：$owner（请在 VaporSettingsRegistryCoverageTest 的 keyFor / EXCLUDED_FIELDS 中登记）")
        if ("$owner.$field" in EXCLUDED_FIELDS) return null
        return when (owner) {
            "VaporSettings" -> field
            "ToolApprovalSettings" -> when (field) {
                "mode" -> "toolApproval.mode"
                "commandWhitelist" -> "toolApproval.commandWhitelist"
                else -> null
            }
            "ApprovalTemplate" -> when (field) {
                "name" -> "toolApproval.templateName"
                "confirmSensitive" -> "toolApproval.confirmSensitive"
                "commandBlacklist" -> "toolApproval.commandBlacklist"
                else -> null
            }
            "PrivacySettings" -> "privacy.$field"
            "KnowledgeSettings" -> "knowledge.$field"
            "MemorySettings" -> "memory.$field"
            "ToolRetrievalSettings" -> "toolRetrieval.$field"
            "AutomationSettings" -> "automation.$field"
            "CompactionSettings" -> "compaction.$field"
            "SmallModelSettings" -> "smallModel.$field"
            "PowerSaveSettings" -> "powerSave.$field"
            "NotificationSettings" -> "notification.$field"
            "McpSettings" -> "mcp.$field"
            "McpSecuritySettings" -> "mcp.security.$field"
            "WebSearchConfig" -> when (field) {
                "enabled" -> "features.webSearch"
                "prefer" -> "features.webSearchPrefer"
                else -> "webSearch.$field"
            }
            "VoiceSettings" -> "voice.$field"
            "Zonos3Tuning" -> "voice.zonos3.$field"
            "OnlineTtsConfig" -> "voice.onlineTts.$field"
            "OnlineAsrConfig" -> "voice.onlineAsr.$field"
            "RemoteTtsConfig" -> "voice.remoteTts.$field"
            "BrowserSettings" -> when (field) {
                "userAgentMode" -> "browser.userAgent"
                else -> "browser.$field"
            }
            "TerminalSettings" -> "terminal.$field"
            "AppearanceSettings" -> when (field) {
                "themeMode" -> "appearance.theme"
                else -> "appearance.$field"
            }
            "HapticFeedbackSettings" -> "haptic.$field"
            "LogoToySettings" -> "logoToy.$field"
            "WakeSettings" -> "wake.$field"
            "SystemHelperSettings" -> "systemHelper.$field"
            else -> error("未登记映射的设置类：$owner")
        }
    }

    private companion object {
        /** 整体跳过：由专用工具管理 / 不是设置项。 */
        val SKIPPED_OWNERS = setOf(
            // 模型服务商与模型清单：vapor_manage_provider / vapor_set_model_price 管理。
            "ProviderProfile",
            "ProviderModel",
            // 最近使用记录：切换模型时自动维护。
            "RecentModelRef",
            // 外部 MCP Server 的字段整体通过 mcp.servers 的对象数组读写。
            "McpServerConfig",
        )

        /** 已知的设置类（漏登记会报错）。 */
        val KNOWN_OWNERS = setOf(
            "VaporSettings", "ToolApprovalSettings", "ApprovalTemplate", "PrivacySettings",
            "KnowledgeSettings", "MemorySettings", "ToolRetrievalSettings", "AutomationSettings",
            "CompactionSettings", "SmallModelSettings", "PowerSaveSettings", "NotificationSettings",
            "McpSettings", "McpSecuritySettings", "WebSearchConfig", "VoiceSettings", "Zonos3Tuning",
            "OnlineTtsConfig", "OnlineAsrConfig", "RemoteTtsConfig", "BrowserSettings", "TerminalSettings",
            "AppearanceSettings", "HapticFeedbackSettings", "LogoToySettings",
            "WakeSettings", "SystemHelperSettings",
        )

        /** 显式排除的字段（只读 / 非设置项 / 由专用工具或复合键管理），与 docs 的排除表保持一致。 */
        val EXCLUDED_FIELDS = setOf(
            // 顶层：子结构由各自前缀 / 专用工具覆盖；内部版本号；动态工具开关。
            "VaporSettings.providers",
            "VaporSettings.selectedProviderId",
            "VaporSettings.selectedModelId",
            "VaporSettings.recentModels",
            "VaporSettings.schemaVersion",
            "VaporSettings.toolEnabledOverrides",
            "VaporSettings.mcp",
            "VaporSettings.webSearch",
            "VaporSettings.toolApproval",
            "VaporSettings.smallModel",
            "VaporSettings.privacy",
            "VaporSettings.voice",
            "VaporSettings.knowledge",
            "VaporSettings.memory",
            "VaporSettings.toolRetrieval",
            "VaporSettings.automation",
            "VaporSettings.compaction",
            "VaporSettings.powerSave",
            "VaporSettings.notification",
            "VaporSettings.browser",
            "VaporSettings.terminal",
            // 工具审批：模板列表通过 newTemplate / deleteTemplate / mode / 当前模板字段键管理；旧版迁移字段。
            "ToolApprovalSettings.templates",
            "ToolApprovalSettings.autoApprovedTools",
            "ApprovalTemplate.id",
            "ApprovalTemplate.autoApprovedTools",
            "ApprovalTemplate.builtin",
            // 小模型：provider + model 合并为 smallModel.model。
            "SmallModelSettings.providerId",
            "SmallModelSettings.modelId",
            // 经验库注入选择：只允许用户在经验库列表 / 详情或对话页「经验库」面板手动勾选（injectIds），模型不可写、不暴露给 vapor_update_settings。
            "AutomationSettings.injectIds",
            // MCP：security 子结构由 mcp.security.* 覆盖。
            "McpSettings.security",
            // 语音：子结构由 voice.xxx.* 覆盖。
            "VoiceSettings.remoteTts",
            "VoiceSettings.zonos3",
            "VoiceSettings.onlineTts",
            "VoiceSettings.onlineAsr",
            // 外观：调色板 / 独立背景迁移版本号；深色与浅色本地图片壁纸只能由图片选择器设置
            // （深色清空用 appearance.clearWallpaper，浅色清空用 appearance.lightClearWallpaper）。
            "AppearanceSettings.paletteVersion",
            "AppearanceSettings.backgroundSplitVersion",
            "AppearanceSettings.wallpaperPath",
            "AppearanceSettings.lightWallpaperPath",
        )
    }
}