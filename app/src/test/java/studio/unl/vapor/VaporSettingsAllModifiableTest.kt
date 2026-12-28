// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型可改边界：Vapor 的全部设置项（包括工具审批 / 隐私 / MCP 安全）都要收录在
 * 设置注册表（vapor_search_settings 的检索目录 = vapor_update_settings 可写集合）里，
 * 不存在“只允许用户手动修改”的设置键。
 */
class VaporSettingsAllModifiableTest {

    @Test
    fun sensitiveDomainsAreModelEditable() {
        val keys = vaporSettingSchemaEntries().map { it.key }.toSet()
        val expected = listOf(
            "toolApproval.mode",
            "toolApproval.exemptTools",
            "toolApproval.requireTools",
            "toolApproval.confirmSensitive",
            "toolApproval.commandBlacklist",
            "toolApproval.commandWhitelist",
            "toolApproval.clearExemptions",
            "toolApproval.newTemplate",
            "toolApproval.deleteTemplate",
            "privacy.allowInsecureHttp",
            "mcp.security.accessLevel",
            "mcp.security.excludedTools",
            "userPersona.name",
            "userPersona.description",
        )
        expected.forEach { key ->
            assertTrue("$key 应可由模型通过 vapor_update_settings 修改", key in keys)
        }
    }
}