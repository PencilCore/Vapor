// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工具参数签名、schema 自检与「按需工具首调校验失败附参数说明」的回归测试。 */
class ToolSchemaSupportTest {
    private val userPrompt = UserMessage.ofText("hi")

    private fun smsSchema() = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("number", buildJsonObject { put("type", "string"); put("description", "Recipient phone number.") })
                put("body", buildJsonObject { put("type", "string"); put("description", "Optional SMS body.") })
            },
        )
        put("required", buildJsonArray { add(JsonPrimitive("number")) })
    }

    @Test
    fun toolSignatureListsRequiredFirstThenOptionalWithTypes() {
        val schema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("label", buildJsonObject { put("type", "string") })
                    put("hour", buildJsonObject { put("type", "integer") })
                    put("minute", buildJsonObject { put("type", "integer") })
                    put("skip_ui", buildJsonObject { put("type", "boolean") })
                    put("ratio", buildJsonObject { put("type", "number") })
                },
            )
            put(
                "required",
                buildJsonArray {
                    add(JsonPrimitive("minute"))
                    add(JsonPrimitive("hour"))
                },
            )
        }
        // 必填参数统一排在可选参数前面（各组保持 properties 声明顺序），可选参数带 ?；字符串不写类型，其余写短类型名。
        assertEquals(
            "set_alarm(hour: int, minute: int, label?, skip_ui?: bool, ratio?: number)",
            toolSignature("set_alarm", schema),
        )
        assertEquals("compose_sms(number, body?)", toolSignature("compose_sms", smsSchema()))
        assertEquals("get_battery_status", toolSignature("get_battery_status", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) }))
    }

    @Test
    fun schemaAuditReportsBrokenSchemas() {
        val broken = Tool(
            name = "broken",
            description = "",
            parameters = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("a", buildJsonObject { put("type", "strng") })
                        put("list", buildJsonObject { put("type", "array") })
                    },
                )
                put(
                    "required",
                    buildJsonArray {
                        add(JsonPrimitive("b"))
                        add(JsonPrimitive("b"))
                    },
                )
            },
        )
        val issues = ToolSchemaAudit.audit(broken)
        assertTrue(issues.any { it.contains("description 为空") })
        assertTrue(issues.any { it.contains("未知类型 strng") })
        assertTrue(issues.any { it.contains("array 类型缺少 items") })
        assertTrue(issues.any { it.contains("required 重复项") })
        assertTrue(issues.any { it.contains("不在 properties") })

        val healthy = Tool("healthy", "desc", smsSchema())
        assertTrue(ToolSchemaAudit.audit(healthy).isEmpty())

        val missingProperties = Tool("no_props", "desc", buildJsonObject { put("type", "object") })
        assertTrue(ToolSchemaAudit.audit(missingProperties).any { it.contains("properties") })
    }

    @Test
    fun sampleArgumentsPassValidatorForNestedAndEnumSchemas() {
        val schema = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { add(JsonPrimitive("set")); add(JsonPrimitive("cancel")) })
                    })
                    put("minutes", buildJsonObject { put("type", "number"); put("minimum", JsonPrimitive(1)) })
                    put("label", buildJsonObject { put("type", "string"); put("minLength", JsonPrimitive(2)) })
                    put(
                        "questions",
                        buildJsonObject {
                            put("type", "array")
                            put(
                                "items",
                                buildJsonObject {
                                    put("type", "object")
                                    put(
                                        "properties",
                                        buildJsonObject {
                                            put("question", buildJsonObject { put("type", "string") })
                                            put("multi", buildJsonObject { put("type", "boolean") })
                                        },
                                    )
                                    put("required", buildJsonArray { add(JsonPrimitive("question")) })
                                },
                            )
                        },
                    )
                },
            )
            put("required", buildJsonArray { add(JsonPrimitive("action")) })
        }
        val tool = AgentTool(
            name = "demo_tool",
            description = "demo",
            parameters = schema,
            execute = { _, _, _, _ -> okResult("ok") },
        )
        val requiredOnly = ToolSchemaAudit.sampleArguments(tool)
        assertEquals(setOf("action"), requiredOnly.keys)
        val validated = ToolArgumentValidator.validateToolArguments(
            tool,
            ToolCallContent("1", "demo_tool", requiredOnly),
        ) as JsonObject
        assertEquals("set", (validated["action"] as JsonPrimitive).content)

        val full = ToolSchemaAudit.sampleArguments(tool, includeOptional = true)
        assertEquals(setOf("action", "minutes", "label", "questions"), full.keys)
        val validatedFull = ToolArgumentValidator.validateToolArguments(
            tool,
            ToolCallContent("2", "demo_tool", full),
        ) as JsonObject
        val questions = validatedFull["questions"] as JsonArray
        assertEquals(1, questions.size)
        assertEquals("x", ((questions[0] as JsonObject)["question"] as JsonPrimitive).content)
    }

    @Test
    fun validationFailureMessageCarriesExpectedParameterSignature() {
        val tool = AgentTool(
            name = "compose_sms",
            description = "Open the SMS compose screen",
            parameters = smsSchema(),
            execute = { _, _, _, _ -> okResult("ok") },
        )
        val error = runCatching {
            ToolArgumentValidator.validateToolArguments(
                tool,
                ToolCallContent("1", "compose_sms", buildJsonObject { put("address", "10086"); put("text", "hi") }),
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        val message = error!!.message!!
        assertTrue(message.contains("number: missing"))
        assertTrue(message.contains("Expected parameters: compose_sms(number, body?)"))
    }

    @Test
    fun undeclaredToolCalledWithGuessedArgumentsGetsSchemaHintAndSucceedsOnRetry() = runTest {
        var executed = 0
        val hidden = AgentTool(
            name = "compose_sms",
            description = "Open the SMS compose screen with recipient and body pre-filled (does not auto-send).",
            parameters = smsSchema(),
        ) { _, _, _, _ ->
            executed++
            okResult("已打开发送短信界面：10086")
        }
        val stream = RecordingStreamFn { index, _ ->
            when (index) {
                0 -> toolCallFlow(listOf(ScriptedCall("1", "compose_sms", """{"address":"10086","text":"查话费"}""")))
                1 -> toolCallFlow(listOf(ScriptedCall("2", "compose_sms", """{"number":"10086","body":"查话费"}""")))
                else -> textFlow("done")
            }
        }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = emptyList()),
            config = AgentLoopConfig(
                model = testModel,
                resolveTool = { name -> hidden.takeIf { it.name == name } },
            ),
            emit = {},
            streamFn = stream,
        )
        assertEquals(1, executed)
        val results = newMessages.filterIsInstance<ToolResultMessage>()
        assertEquals(2, results.size)
        assertTrue(results[0].isError)
        val hint = (results[0].content.first() as TextContent).text
        assertTrue(hint.contains("number: missing"))
        assertTrue(hint.contains("Expected parameters: compose_sms(number, body?)"))
        assertTrue(hint.contains("loaded on demand"))
        assertTrue(hint.contains("Call compose_sms again using these exact parameter names"))
        assertTrue(hint.contains("- number (string, required): Recipient phone number."))
        assertTrue(hint.contains("- body (string, optional): Optional SMS body."))
        assertTrue(hint.contains("Required: number"))
        assertFalse(results[1].isError)
        assertEquals("已打开发送短信界面：10086", (results[1].content.first() as TextContent).text)
    }

    @Test
    fun declaredToolValidationFailureKeepsPlainMessage() = runTest {
        val declared = AgentTool(
            name = "compose_sms",
            description = "Open the SMS compose screen",
            parameters = smsSchema(),
        ) { _, _, _, _ -> okResult("ok") }
        val stream = RecordingStreamFn { index, _ ->
            if (index == 0) toolCallFlow(listOf(ScriptedCall("1", "compose_sms", """{"address":"10086"}""")))
            else textFlow("done")
        }
        val newMessages = runAgentLoop(
            prompts = listOf(userPrompt),
            context = AgentContext(tools = listOf(declared)),
            config = AgentLoopConfig(model = testModel),
            emit = {},
            streamFn = stream,
        )
        val result = newMessages.filterIsInstance<ToolResultMessage>().first()
        val text = (result.content.first() as TextContent).text
        assertTrue(text.contains("Expected parameters: compose_sms(number, body?)"))
        // 工具本来就在工具表里（schema 已随请求下发），不再追加「按需加载」的整段参数说明。
        assertFalse(text.contains("loaded on demand"))
    }
}