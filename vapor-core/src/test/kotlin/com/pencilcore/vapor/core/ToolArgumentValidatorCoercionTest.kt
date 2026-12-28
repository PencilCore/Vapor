// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/** 校验器对「JSON 字符串」参数的容错：模型直接传数组 / 对象时按紧凑 JSON 文本接收。 */
class ToolArgumentValidatorCoercionTest {

    private val displayTool = Tool(
        name = "display",
        description = "display",
        parameters = buildJsonObject {
            put("type", "object")
            put(
                "properties",
                buildJsonObject {
                    put("action", buildJsonObject { put("type", "string") })
                    put("steps", buildJsonObject { put("type", "string") })
                },
            )
            put("required", JsonArray(listOf(JsonPrimitive("action"))))
        },
    )

    @Test
    fun stringParameterAcceptsJsonArray() {
        // conv-249：模型把 display(action="sequence") 的 steps 写成真正的数组，以往会被校验拦下整轮空转。
        val call = ToolCallContent(
            id = "c1",
            name = "display",
            arguments = buildJsonObject {
                put("action", "sequence")
                put("steps", JsonArray(listOf(buildJsonObject { put("action", "wait"); put("ms", 2000) })))
            },
        )
        val coerced = ToolArgumentValidator.validateToolArguments(displayTool, call).jsonObject
        assertEquals("sequence", coerced.getValue("action").jsonPrimitive.content)
        assertEquals("[{\"action\":\"wait\",\"ms\":2000}]", coerced.getValue("steps").jsonPrimitive.content)
    }

    @Test
    fun stringParameterAcceptsJsonObject() {
        val call = ToolCallContent(
            id = "c2",
            name = "display",
            arguments = buildJsonObject {
                put("action", "sequence")
                put("steps", buildJsonObject { put("action", "wait") })
            },
        )
        val coerced = ToolArgumentValidator.validateToolArguments(displayTool, call).jsonObject
        assertEquals("{\"action\":\"wait\"}", coerced.getValue("steps").jsonPrimitive.content)
    }
}