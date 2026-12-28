// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.android.CommandMatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolApprovalSettingsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacySettingsWithoutToolApprovalDefaultToAsk() {
        val legacy = """{"providers":[],"selectedProviderId":"","selectedModelId":"","thinkingLevel":"OFF"}"""
        val decoded = json.decodeFromString<VaporSettings>(legacy)
        val approval = decoded.toolApproval.normalized()
        assertEquals(ToolApprovalSettings.MODE_ASK, approval.mode)
        assertEquals(listOf("按需确认", "无需确认", "全部放行"), approval.templates.map { it.name })
        assertTrue(approval.activeTemplate().confirmSensitive)
        assertTrue(approval.commandWhitelist.isEmpty())
        assertTrue(approval.activeTemplate().commandBlacklist.isEmpty())
    }

    @Test
    fun invalidModeIsNormalizedToAskAndBuiltinTemplatesAreAlwaysPresent() {
        val settings = ToolApprovalSettings(mode = "WHATEVER", autoApprovedTools = setOf("root_command"))
        val normalized = settings.normalized()
        assertEquals(ToolApprovalSettings.MODE_ASK, normalized.mode)
        // 旧版豁免集合迁移进 ASK 模板，旧字段清空。
        assertTrue(normalized.autoApprovedTools.isEmpty())
        assertEquals(setOf("root_command"), normalized.activeTemplate().autoApprovedTools)

        val vapor = VaporSettings(toolApproval = settings).normalized()
        assertEquals(ToolApprovalSettings.MODE_ASK, vapor.toolApproval.mode)

        // 模板列表里缺失的内置模板会被补回（内置模板不可删除）。
        val onlyCustom = ToolApprovalSettings(
            mode = "CUSTOM_1",
            templates = listOf(ApprovalTemplate(id = "CUSTOM_1", name = "我的模式", confirmSensitive = false)),
        ).normalized()
        assertEquals(listOf("CUSTOM_1", "ASK", "AUTO", "FULL"), onlyCustom.templates.map { it.id })
        assertEquals("我的模式", onlyCustom.activeTemplate().name)

        // 当前模板 id 不存在时回退到 ASK。
        val missing = ToolApprovalSettings(mode = "GONE").normalized()
        assertEquals(ToolApprovalSettings.MODE_ASK, missing.mode)
    }

    @Test
    fun defaultTemplatesAndShouldConfirmApproval() {
        val ask = ToolApprovalSettings()
        assertTrue(shouldConfirmApproval(ask, "root_command", sensitive = true))
        assertFalse(shouldConfirmApproval(ask, "get_battery_status", sensitive = false))

        // 按需确认模板可逐个豁免（包括 shell / root_command —— 模式只是模板，用户可改）。
        val exempt = ask.withActiveTemplate { it.copy(autoApprovedTools = setOf("clipboard_read", "root_command")) }
        assertFalse(shouldConfirmApproval(exempt, "clipboard_read", sensitive = true))
        assertFalse(shouldConfirmApproval(exempt, "root_command", sensitive = true))
        assertTrue(shouldConfirmApproval(exempt, "sms_send", sensitive = true))

        // 无需确认模板：所有工具（含 shell / root_command / 卸载应用等）直接执行，不再有强制弹窗的硬红线。
        val auto = ToolApprovalSettings(mode = ToolApprovalSettings.MODE_AUTO)
        val autoTemplate = auto.activeTemplate()
        assertFalse(autoTemplate.confirmSensitive)
        assertEquals(DEFAULT_NO_CONFIRM_BLACKLIST, autoTemplate.commandBlacklist)
        listOf("shell", "root_command", "terminal", "uninstall_app", "clear_app_data", "disable_component", "clipboard_read").forEach { name ->
            assertFalse("无需确认模板下不应弹窗：$name", shouldConfirmApproval(auto, name, sensitive = true))
        }
        assertFalse(shouldConfirmApproval(auto, "get_battery_status", sensitive = false))

        // 全部放行模板：同样不弹窗、默认不带黑名单（内置硬拦截仍生效）。
        val full = ToolApprovalSettings(mode = ToolApprovalSettings.MODE_FULL)
        assertFalse(full.activeTemplate().confirmSensitive)
        assertTrue(full.activeTemplate().commandBlacklist.isEmpty())
        assertFalse(shouldConfirmApproval(full, "root_command", sensitive = true))
        assertFalse(shouldConfirmApproval(full, "get_battery_status", sensitive = false))

        // 模板切回「需要确认」后，豁免设置重新生效。
        val autoWithExemptIgnored = auto.withActiveTemplate { it.copy(confirmSensitive = true, autoApprovedTools = setOf("shell")) }
        assertFalse(shouldConfirmApproval(autoWithExemptIgnored, "shell", sensitive = true))
        assertTrue(shouldConfirmApproval(autoWithExemptIgnored, "root_command", sensitive = true))
    }

    @Test
    fun templatesAreEditableAndNewTemplatesCloneCurrentOne() {
        // 改名 + 改黑名单 + 改豁免，作用于当前模板。
        val edited = ToolApprovalSettings(mode = ToolApprovalSettings.MODE_AUTO)
            .withActiveTemplate {
                it.copy(
                    name = "我的免确认",
                    commandBlacklist = it.commandBlacklist + "  settings   put  global  * ",
                    autoApprovedTools = setOf("clipboard_read"),
                )
            }
            .normalized()
        val tmpl = edited.activeTemplate()
        assertEquals("我的免确认", tmpl.name)
        assertTrue(tmpl.builtin)
        assertTrue("settings put global *" in tmpl.commandBlacklist)
        // 修改只落在当前模板，别的模板不受影响。
        assertEquals("按需确认", edited.templates.first { it.id == ToolApprovalSettings.MODE_ASK }.name)
        assertTrue(edited.templates.first { it.id == ToolApprovalSettings.MODE_ASK }.commandBlacklist.isEmpty())
        assertEquals("全部放行", edited.templates.first { it.id == ToolApprovalSettings.MODE_FULL }.name)
        assertTrue(edited.templates.first { it.id == ToolApprovalSettings.MODE_FULL }.commandBlacklist.isEmpty())

        // 复制当前模板新建自定义模板并自动切换过去。
        val created = edited.withNewTemplate(edited.activeTemplate(), name = "夜间模式")
        assertNotNull(created)
        val (next, newId) = created!!
        assertEquals(newId, next.mode)
        assertEquals("夜间模式", next.activeTemplate().name)
        assertFalse(next.activeTemplate().builtin)
        assertEquals(tmpl.commandBlacklist, next.activeTemplate().commandBlacklist)
        assertEquals(4, next.templates.size)

        // 模板数量有上限。
        var full = next
        repeat(ApprovalTemplate.MAX_TEMPLATES) { full = full.withNewTemplate(full.activeTemplate(), name = "副本")?.first ?: full }
        assertEquals(ApprovalTemplate.MAX_TEMPLATES, full.templates.size)
        assertNull(full.withNewTemplate(full.activeTemplate(), name = "超出上限"))

        // 删除当前自定义模板后回退到按需确认（内置模板仍补齐）。
        val deleted = full.copy(templates = full.templates.filterNot { it.id == full.mode }).normalized()
        assertEquals(ToolApprovalSettings.MODE_ASK, deleted.mode)
        assertEquals(ApprovalTemplate.MAX_TEMPLATES - 1, deleted.templates.size)

        // 名称与黑名单条目都有清洗和长度上限。
        val messy = ApprovalTemplate(
            id = "X",
            name = "  " + "长".repeat(40) + "  ",
            commandBlacklist = listOf("  pm   uninstall *  ", "", "  ", "pm uninstall *"),
        ).normalized()
        assertEquals(ApprovalTemplate.MAX_NAME_LEN, messy.name.length)
        assertEquals(listOf("pm uninstall *"), messy.commandBlacklist)
        assertEquals(CommandMatcher.MAX_ENTRIES, ApprovalTemplate(id = "Y", name = "y", commandBlacklist = (1..80).map { "cmd $it" }).normalized().commandBlacklist.size)
    }

    @Test
    fun toolApprovalSettingsRoundTripThroughJson() {
        val original = VaporSettings(
            toolApproval = ToolApprovalSettings(
                mode = "CUSTOM_1",
                templates = defaultApprovalTemplates().map {
                    if (it.id == ToolApprovalSettings.MODE_AUTO) it.copy(commandBlacklist = it.commandBlacklist + "reboot *") else it
                } + ApprovalTemplate(
                    id = "CUSTOM_1",
                    name = "我的模式",
                    confirmSensitive = false,
                    commandBlacklist = listOf("pm clear *", "am force-stop *"),
                ),
                commandWhitelist = listOf("reboot", "pm uninstall --user 0 *"),
            ),
        )
        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<VaporSettings>(encoded)
        assertEquals("CUSTOM_1", decoded.toolApproval.mode)
        assertEquals("我的模式", decoded.toolApproval.activeTemplate().name)
        assertEquals(listOf("pm clear *", "am force-stop *"), decoded.toolApproval.activeTemplate().commandBlacklist)
        assertEquals(listOf("reboot", "pm uninstall --user 0 *"), decoded.toolApproval.commandWhitelist)
        assertTrue("reboot *" in decoded.toolApproval.templates.first { it.id == ToolApprovalSettings.MODE_AUTO }.commandBlacklist)
    }

    @Test
    fun commandWhitelistEntriesAreNormalizedAndBounded() {
        val settings = ToolApprovalSettings(
            commandWhitelist = listOf("  rm   -rf /sdcard/DCIM  ", "", "  ", "rm -rf /sdcard/DCIM", "reboot"),
        )
        assertEquals(listOf("rm -rf /sdcard/DCIM", "reboot"), settings.normalized().commandWhitelist)

        val tooMany = ToolApprovalSettings(commandWhitelist = (1..80).map { "cmd $it" })
        assertEquals(com.pencilcore.vapor.android.CommandWhitelist.MAX_ENTRIES, tooMany.normalized().commandWhitelist.size)

        // 旧版设置没有 commandWhitelist 字段时默认空列表。
        val legacy = json.decodeFromString<VaporSettings>("""{"providers":[],"toolApproval":{"mode":"AUTO"}}""")
        assertTrue(legacy.toolApproval.commandWhitelist.isEmpty())
        // 旧版 mode=AUTO 迁移后仍是无需确认模板，并带上默认黑名单。
        assertEquals(ToolApprovalSettings.MODE_AUTO, legacy.toolApproval.normalized().mode)
        assertEquals(DEFAULT_NO_CONFIRM_BLACKLIST, legacy.toolApproval.activeTemplate().commandBlacklist)
    }

    @Test
    fun whitelistedCommandCallMatchesOnlyCommandToolsWithListedCommands() {
        val settings = ToolApprovalSettings(
            mode = ToolApprovalSettings.MODE_AUTO,
            commandWhitelist = listOf("rm -rf /sdcard/DCIM", "pm uninstall --user 0 *"),
        )
        fun args(command: String) = buildJsonObject {
            put("command", command)
        }

        // shell / root_command / terminal 命中白名单：直接放行（绕过黑名单与确认）。
        assertTrue(isWhitelistedCommandCall(settings, "shell", args("rm -rf /sdcard/DCIM")))
        assertTrue(isWhitelistedCommandCall(settings, "root_command", args("  rm   -rf /sdcard/DCIM ")))
        assertTrue(isWhitelistedCommandCall(settings, "terminal", args("pm uninstall --user 0 com.example")))
        // 未命中的命令照常走确认 / 黑名单。
        assertFalse(isWhitelistedCommandCall(settings, "shell", args("rm -rf /sdcard/DCIM/Camera")))
        assertFalse(isWhitelistedCommandCall(settings, "shell", args("reboot")))
        // 非命令工具、缺参数、非字符串参数都不吃白名单。
        assertFalse(isWhitelistedCommandCall(settings, "uninstall_app", buildJsonObject { put("package", "rm -rf /sdcard/DCIM") }))
        assertFalse(isWhitelistedCommandCall(settings, "shell", buildJsonObject {}))
        assertFalse(isWhitelistedCommandCall(settings, "shell", buildJsonObject { put("command", 1) }))
        // 白名单为空时一律不走豁免。
        assertFalse(isWhitelistedCommandCall(ToolApprovalSettings(mode = ToolApprovalSettings.MODE_AUTO), "shell", args("reboot")))
    }
}