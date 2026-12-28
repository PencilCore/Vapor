// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.TextContent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamAccumulatorImageTest {

    private val model = Model(
        id = "test-model",
        name = "Test Model",
        api = "openai-completions",
        provider = "openai",
        baseUrl = "http://127.0.0.1:1",
    )

    private fun chunk(delta: JsonObject): JsonObject = buildJsonObject {
        put("id", "resp_1")
        put(
            "choices",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("index", 0)
                        put("delta", delta)
                    },
                )
            },
        )
    }

    private fun dataUrlImage(data: String, mime: String = "image/png"): JsonObject = buildJsonObject {
        put("type", "image_url")
        put(
            "image_url",
            buildJsonObject { put("url", "data:$mime;base64,$data") },
        )
    }

    @Test
    fun deltaImagesBecomeImageBlocksAndAreDeduplicated() {
        val accumulator = StreamAccumulator(model, startedAt = 0L)
        val events = mutableListOf<AssistantMessageEvent>()

        events += accumulator.applyChunk(chunk(buildJsonObject { put("content", "这是图片：\n\n") }))
        events += accumulator.applyChunk(
            chunk(buildJsonObject { put("images", buildJsonArray { add(dataUrlImage("QUJD")) }) }),
        )
        // The same image repeated in a later chunk must not create a second block.
        events += accumulator.applyChunk(
            chunk(buildJsonObject { put("images", buildJsonArray { add(dataUrlImage("QUJD")) }) }),
        )

        val imageDeltas = events.filterIsInstance<AssistantMessageEvent.ImageDelta>()
        assertEquals(1, imageDeltas.size)
        assertEquals("QUJD", imageDeltas.single().data)
        assertEquals("image/png", imageDeltas.single().mimeType)

        val message = accumulator.finalMessage()
        assertEquals(2, message.content.size)
        assertEquals("这是图片：\n\n", (message.content[0] as TextContent).text)
        val image = message.content[1] as ImageContent
        assertEquals("QUJD", image.data)
        assertEquals("image/png", image.mimeType)
        assertEquals("这是图片：\n\n", message.textContent)
    }

    @Test
    fun arrayContentPartsSupportTextAndRemoteImages() {
        val accumulator = StreamAccumulator(model, startedAt = 0L)
        val events = mutableListOf<AssistantMessageEvent>()

        events += accumulator.applyChunk(
            chunk(
                buildJsonObject {
                    put(
                        "content",
                        buildJsonArray {
                            add(buildJsonObject { put("type", "text"); put("text", "看这里") })
                            add(
                                buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject { put("url", "https://example.com/cat.png") })
                                },
                            )
                            add(dataUrlImage("AA==", mime = "image/jpeg"))
                        },
                    )
                },
            ),
        )

        val message = accumulator.finalMessage()
        assertEquals(2, message.content.size)
        assertEquals("看这里\n\n![image](https://example.com/cat.png)\n\n", (message.content[0] as TextContent).text)
        val local = message.content[1] as ImageContent
        assertEquals("AA==", local.data)
        assertEquals("image/jpeg", local.mimeType)
        assertTrue(events.any { it is AssistantMessageEvent.ImageDelta && it.mimeType == "image/jpeg" })
    }

    @Test
    fun bareDataUrlStringInImagesArrayIsAccepted() {
        val accumulator = StreamAccumulator(model, startedAt = 0L)
        val delta = JsonObject(
            mapOf(
                "images" to buildJsonArray { add(JsonPrimitive("data:image/webp;base64,R0lG")) },
            ),
        )
        val events = accumulator.applyChunk(chunk(delta))
        assertTrue(events.any { it is AssistantMessageEvent.ImageDelta })
        val image = accumulator.finalMessage().content.single() as ImageContent
        assertEquals("image/webp", image.mimeType)
        assertEquals("R0lG", image.data)
    }

    @Test
    fun plainTextStreamIsUnchanged() {
        val accumulator = StreamAccumulator(model, startedAt = 0L)
        accumulator.applyChunk(chunk(buildJsonObject { put("content", "你好") }))
        val message = accumulator.finalMessage()
        assertEquals(1, message.content.size)
        assertEquals("你好", (message.content.single() as TextContent).text)
        // No stray image blocks / markdown when the model only returns text.
        assertEquals("你好", message.textContent)
    }
}