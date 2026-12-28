// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** chat / task 两种模式各自的开关快照（工具能力 / 联网搜索 / 虚拟屏）与聊天模式工具清单。 */
class ModeSwitchMemoryTest {

    @Test
    fun roundTripKeepsAllThreeSwitches() {
        val memory = ModeSwitchMemory(
            toolsEnabled = false,
            webSearchEnabled = true,
            screenTendency = ScreenTendency.VIRTUAL,
        )
        assertEquals("0:1:virtual", memory.encode())
        assertEquals(memory, ModeSwitchMemory.decode(memory.encode()))

        for (tools in listOf(true, false)) {
            for (web in listOf(true, false)) {
                for (screen in ScreenTendency.entries) {
                    val sample = ModeSwitchMemory(tools, web, screen)
                    assertEquals(sample, ModeSwitchMemory.decode(sample.encode()))
                }
            }
        }
    }

    @Test
    fun malformedOrUnknownMemoryIsTreatedAsUnset() {
        assertNull(ModeSwitchMemory.decode(null))
        assertNull(ModeSwitchMemory.decode(""))
        assertNull(ModeSwitchMemory.decode("1:1"))
        assertNull(ModeSwitchMemory.decode("2:1:auto"))
        assertNull(ModeSwitchMemory.decode("1:0:auto:extra"))
        assertNull(ModeSwitchMemory.decode("1:1:garbage"))
    }

    @Test
    fun chatModeToolsDefaultsToAskQuestionAndNormalizes() {
        // 默认启用 ask_question + 知识库读取工具 + 记忆工具（聊天模式也能查知识库、读写记忆）
        assertEquals(
            listOf("ask_question", "kb_list", "kb_search", "kb_read", "memory_read", "memory_write"),
            VaporSettings().chatModeTools,
        )
        assertEquals(DEFAULT_CHAT_MODE_TOOLS, VaporSettings().normalized().chatModeTools)
        val cleaned = VaporSettings(
            chatModeTools = listOf(" get_time ", "", "get_time", "ask_question", "get_time"),
        ).normalized().chatModeTools
        assertEquals(listOf("get_time", "ask_question"), cleaned)
    }

    @Test
    fun v5ToV6MigrationBackfillsDefaultAskQuestionOnlyWhenListEmpty() {
        val legacyEmpty = Json.parseToJsonElement("""{"schemaVersion":5,"chatModeTools":[]}""").jsonObject
        val migratedEmpty = migrateSettingsJson(legacyEmpty, 5).jsonObject
        assertEquals(JsonPrimitive(VAPOR_SETTINGS_SCHEMA_VERSION), migratedEmpty["schemaVersion"])
        assertEquals(
            DEFAULT_CHAT_MODE_TOOLS,
            migratedEmpty.getValue("chatModeTools").jsonArray.map { it.jsonPrimitive.content },
        )

        val legacyPicked = Json.parseToJsonElement("""{"schemaVersion":5,"chatModeTools":["get_time"]}""").jsonObject
        val migratedPicked = migrateSettingsJson(legacyPicked, 5).jsonObject
        assertEquals(
            listOf("get_time") + CHAT_MODE_KNOWLEDGE_TOOLS + CHAT_MODE_MEMORY_TOOLS,
            migratedPicked.getValue("chatModeTools").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun v7ToV8MigrationAppendsKnowledgeReadAndMemoryToolsWithoutDroppingPicks() {
        val legacy = Json.parseToJsonElement("""{"schemaVersion":7,"chatModeTools":["ask_question","get_time"]}""").jsonObject
        val migrated = migrateSettingsJson(legacy, 7).jsonObject
        assertEquals(JsonPrimitive(VAPOR_SETTINGS_SCHEMA_VERSION), migrated["schemaVersion"])
        assertEquals(
            listOf("ask_question", "get_time", "kb_list", "kb_search", "kb_read", "memory_read", "memory_write"),
            migrated.getValue("chatModeTools").jsonArray.map { it.jsonPrimitive.content },
        )
        // 已经勾过的 kb / 记忆工具不重复
        val already = Json.parseToJsonElement(
            """{"schemaVersion":7,"chatModeTools":["kb_search","ask_question","memory_write"]}""",
        ).jsonObject
        val migratedAlready = migrateSettingsJson(already, 7).jsonObject
        assertEquals(
            listOf("kb_search", "ask_question", "memory_write", "kb_list", "kb_read", "memory_read"),
            migratedAlready.getValue("chatModeTools").jsonArray.map { it.jsonPrimitive.content },
        )
    }
}