// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.McpSecuritySettings

class McpPermissionGateTest {
    private fun args(vararg pairs: Pair<String, String>): JsonObject =
        JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) })

    @Test fun offDeniesEverything() {
        val d = McpPermissionGate.decide(McpSecuritySettings.LEVEL_OFF, emptySet(), "display", args("action" to "ui"))
        assertTrue(d is McpPermissionGate.Decision.Deny)
        assertFalse(McpPermissionGate.visible(McpSecuritySettings.LEVEL_OFF, emptySet(), "display"))
    }

    @Test fun permanentDenyNeverExposed() {
        for (level in listOf("read_only", "standard", "full")) {
            for (name in listOf("run_command", "root_shell", "system_settings_write", "clipboard_read", "vapor_get_state", "foreground_screenshot", "ask_question", "mcp__x__y")) {
                assertFalse("$level $name", McpPermissionGate.visible(level, emptySet(), name))
                assertTrue(McpPermissionGate.decide(level, emptySet(), name, JsonObject(emptyMap())) is McpPermissionGate.Decision.Deny)
            }
        }
    }

    @Test fun readOnlyOnlyObservation() {
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "display", args("action" to "ui")) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "display", args("action" to "screenshot")) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "display", args("action" to "tap")) is McpPermissionGate.Decision.Deny)
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "memory_read", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "memory_write", JsonObject(emptyMap())) is McpPermissionGate.Decision.Deny)
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "web_search", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("read_only", emptySet(), "vapor_task", JsonObject(emptyMap())) is McpPermissionGate.Decision.Deny)
    }

    @Test fun standardSafeSetAndNoTask() {
        assertTrue(McpPermissionGate.decide("standard", emptySet(), "display", args("action" to "tap")) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("standard", emptySet(), "memory_write", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("standard", emptySet(), "memory_read", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("standard", emptySet(), "web_fetch", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("standard", emptySet(), "vapor_task", JsonObject(emptyMap())) is McpPermissionGate.Decision.Deny)
        assertTrue(McpPermissionGate.decide("standard", emptySet(), "kb_manage", JsonObject(emptyMap())) is McpPermissionGate.Decision.Deny)
    }

    @Test fun fullAddsTaskAndOtherTools() {
        assertTrue(McpPermissionGate.decide("full", emptySet(), "vapor_task", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("full", emptySet(), "kb_manage", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("full", emptySet(), "vapor_task_status", JsonObject(emptyMap())) is McpPermissionGate.Decision.Allow)
        assertTrue(McpPermissionGate.decide("full", emptySet(), "run_command", JsonObject(emptyMap())) is McpPermissionGate.Decision.Deny)
    }

    @Test fun excludedToolsOnlySubtract() {
        val d = McpPermissionGate.decide("full", setOf("web_search", "vapor_task"), "vapor_task", JsonObject(emptyMap()))
        assertTrue(d is McpPermissionGate.Decision.Deny)
        assertFalse(McpPermissionGate.visible("standard", setOf("display"), "display"))
    }

    @Test fun sensitivePageDetection() {
        assertNotNull(McpPermissionGate.sensitivePageReason("确认支付 ¥88.00 输入支付密码"))
        assertNotNull(McpPermissionGate.sensitivePageReason("请输入短信验证码"))
        assertNotNull(McpPermissionGate.sensitivePageReason("确认转账 200 元"))
        assertNull(McpPermissionGate.sensitivePageReason("设置 网络与互联网 已连接"))
        assertTrue(McpPermissionGate.isMutatingDisplayCall("display", args("action" to "tap")))
        assertFalse(McpPermissionGate.isMutatingDisplayCall("display", args("action" to "ui")))
    }

    @Test fun allowedToolNamesAddsTaskToolsOnlyAtFull() {
        val reg = listOf("display", "memory_read", "memory_write", "run_command", "vapor_get_state")
        val std = McpPermissionGate.allowedToolNames("standard", emptySet(), reg)
        assertEquals(listOf("display", "memory_read", "memory_write"), std)
        val full = McpPermissionGate.allowedToolNames("full", emptySet(), reg)
        assertTrue(full.containsAll(listOf("display", "memory_read", "memory_write", "vapor_task", "vapor_task_status", "vapor_task_cancel")))
        assertFalse(full.contains("run_command"))
    }
}