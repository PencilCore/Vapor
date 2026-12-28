// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** /models 返回里能力字段解析：OpenCode 式对象能力 + MIME 级 input 模态要能识别出「视觉」。 */
class ModelCatalogParseTest {

    @Test
    fun openCodeStyleCapabilitiesAndImageModalitiesMarkVision() {
        val body = """
            {"object":"list","data":[{
              "id":"deepseek-v4.1-flash",
              "object":"model",
              "name":"DeepSeek V4.1 Flash 1214",
              "modalities":{"input":["text","image/jpeg","image/png"],"output":["text"]},
              "capabilities":{
                "tools":{"supported":true},
                "reasoning":{"supported":true,"effort":["low","high"]},
                "structured_output":{"supported":true}
              },
              "limit":{"context":128000,"output":8192}
            }]}
        """.trimIndent()
        val model = ModelCatalogFetcher.parseModels(body).single()
        assertTrue(model.capabilities.contains(ModelCapabilities.VISION))
        assertTrue(model.capabilities.contains(ModelCapabilities.TOOLS))
        assertTrue(model.capabilities.contains(ModelCapabilities.REASONING))
        assertTrue(model.contextLength > 0)
        assertTrue(model.maxOutputTokens > 0)
    }

    @Test
    fun textOnlyModelGetsNoVision() {
        val body = """
            {"data":[{
              "id":"glm-5.3-preview",
              "modalities":{"input":["text"],"output":["text"]},
              "capabilities":{"tools":{"supported":true}}
            }]}
        """.trimIndent()
        val model = ModelCatalogFetcher.parseModels(body).single()
        assertFalse(model.supportsVision)
        assertTrue(model.capabilities.contains(ModelCapabilities.TOOLS))
    }

    @Test
    fun legacyArrayCapabilitiesAndTruthyVisionStillWork() {
        val body = """
            {"data":[
              {"id":"m1","capabilities":["vision","tools"],"context_length":64000},
              {"id":"m2","vision":true,"supports_vision":"true","input_modalities":["image"]}
            ]}
        """.trimIndent()
        val models = ModelCatalogFetcher.parseModels(body)
        assertTrue(models.first { it.modelId == "m1" }.supportsVision)
        assertTrue(models.first { it.modelId == "m2" }.supportsVision)
    }
}