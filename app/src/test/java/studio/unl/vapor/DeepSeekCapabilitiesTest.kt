// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DeepSeek 新式 /models 元数据（effort.supported_levels）要能识别为推理模型；v2→v3 要修好已存下的误判数据。 */
class DeepSeekCapabilitiesTest {

    private fun capabilitiesOf(model: JsonObject): List<String> =
        (model["capabilities"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    @Test
    fun deepSeekModelsMetadataMarksReasoningAndVision() {
        val body = """
            {"object":"list","data":[{
              "id":"deepseek-flash",
              "object":"model",
              "owned_by":"deepseek",
              "name":"DeepSeek-V4.1-Flash",
              "context_window":1048576,
              "max_output_tokens":393216,
              "input_modalities":["text","image"],
              "output_modalities":["text"],
              "effort":{"supported_levels":["low","high","max"],"default_level":"high"},
              "api_capabilities":{"anthropic_messages":{"system_prompt_update":"in-history","tool_update":"addition-only"}}
            }]}
        """.trimIndent()
        val model = ModelCatalogFetcher.parseModels(body).single()
        assertTrue(model.supportsReasoning)
        assertTrue(model.supportsVision)
        assertEquals(1_048_576, model.contextLength)
        assertEquals(393_216, model.maxOutputTokens)
    }

    @Test
    fun v2ToV3RepairsAlreadyStoredDeepSeekFlashCapabilities() {
        val raw = """
            {"schemaVersion":2,"providers":[{
              "id":"p1","name":"DeepSeek","baseUrl":"https://api.deepseek.com/v1","brand":"DEEPSEEK",
              "models":[
                {"modelId":"deepseek-flash","capabilities":["vision"]},
                {"modelId":"deepseek/deepseek-flash","capabilities":["vision","tools"]},
                {"modelId":"deepseek-v4-pro","capabilities":["vision"]},
                {"modelId":"my-model","capabilities":["vision"]},
                {"modelId":"deepseek-flash","capabilities":[]}
              ]
            }],"selectedProviderId":"p1","selectedModelId":"deepseek-flash","thinkingLevel":"HIGH"}
        """.trimIndent()
        val migrated = migrateSettingsJson(Json.parseToJsonElement(raw).jsonObject, 2).jsonObject
        assertEquals(VAPOR_SETTINGS_SCHEMA_VERSION, migrated["schemaVersion"]?.jsonPrimitive?.intOrNull)

        val models = migrated["providers"]!!.jsonArray[0].jsonObject["models"]!!.jsonArray.map { it.jsonObject }
        assertTrue("reasoning" in capabilitiesOf(models[0]))
        assertTrue("vision" in capabilitiesOf(models[0]))
        assertTrue("reasoning" in capabilitiesOf(models[1]))
        // v4-pro 的 input_modalities 只有 text，旧解析不会产生非空 capabilities，不在本次修复范围。
        assertFalse("reasoning" in capabilitiesOf(models[2]))
        assertFalse("reasoning" in capabilitiesOf(models[3]))
        // 空 capabilities 走「老数据默认支持推理」分支，本来就没被误判，保持原样。
        assertTrue(capabilitiesOf(models[4]).isEmpty())
    }
}