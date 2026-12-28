// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import com.pencilcore.vapor.core.AssistantMessageEvent
import com.pencilcore.vapor.core.Model
import com.pencilcore.vapor.core.StopReason
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeakedToolMarkupTest {

    private val model = Model(
        id = "custom-reasoning-preview",
        name = "Xing",
        api = "openai-completions",
        provider = "openai",
        baseUrl = "http://localhost",
    )

    /** 用拼接生成标签，避免测试常量本身被当成协议文本处理。 */
    private fun tag(name: String, closing: Boolean = false, attrs: String = ""): String =
        "<" + (if (closing) "/" else "") + name + attrs + ">"

    private fun chunk(reasoning: String? = null, content: String? = null, finish: String? = null) = buildJsonObject {
        put("choices", buildJsonArray {
            add(buildJsonObject {
                put("index", 0)
                put("delta", buildJsonObject {
                    if (reasoning != null) put("reasoning_content", reasoning)
                    if (content != null) put("content", content)
                })
                put("finish_reason", finish)
            })
        })
    }

    /** 真机日志里思考通道漏出来的那段（param_key / param_value 混搭的残缺工具调用）。 */
    private fun leakedParamKeyThinking(): String =
        tag("parameter", true) + "\n" +
            tag("invoke", true) + "\n" +
            tag("param_value", true) +
            tag("param_key") + "browser_click" + tag("param_key", true) +
            tag("param_value") + "index" + tag("param_key", true) +
            tag("param_value") + "10" + tag("param_value", true) +
            tag("tool_call", true) + "\n"

    @Test
    fun stripsParamKeyLeakFromThinkingAcrossChunks() {
        val acc = StreamAccumulator(model, 0L, setOf("browser_click", "browser_screenshot"))
        val raw = leakedParamKeyThinking()
        // 逐段喂（模拟流式切块），每一步都可能把标签切成两半。
        for (piece in listOf(raw.substring(0, 20), raw.substring(20, 61), raw.substring(61))) {
            acc.applyChunk(chunk(reasoning = piece))
        }
        acc.applyChunk(chunk(finish = "stop"))
        acc.finalizeOpenBlocks()
        val msg = acc.finalMessage()
        assertTrue("思考里的泄漏标记应被清空：${msg.reasoningContent}", msg.reasoningContent.isBlank())
        assertTrue("思考通道里的残片不能回收成工具调用", msg.toolCalls.isEmpty())
    }

    @Test
    fun stripsLeakedMarkupFromContentAndRecoversDanglingJsonCall() {
        val acc = StreamAccumulator(model, 0L, setOf("browser_click", "browser_screenshot"))
        val pieces = listOf(
            "\n\nLet me take a screenshot to see the current state of the page after scrolling to top.\nTool Call:\n{\"brow",
            "ser_screenshot" + tag("tool_call", true),
        )
        for (piece in pieces) acc.applyChunk(chunk(content = piece))
        acc.applyChunk(chunk(finish = "stop"))
        val events = acc.finalizeOpenBlocks()
        val msg = acc.finalMessage()
        assertEquals(
            "Let me take a screenshot to see the current state of the page after scrolling to top.",
            msg.textContent.trim(),
        )
        val call = msg.toolCalls.single()
        assertEquals("browser_screenshot", call.name)
        assertEquals("{}", call.arguments.toString())
        assertNull(call.argumentsError)
        assertEquals(StopReason.TOOL_USE, msg.stopReason)
        assertTrue(events.any { it is AssistantMessageEvent.ToolCallEnd })
    }

    @Test
    fun recoversInvokeBlockWithParameters() {
        val acc = StreamAccumulator(model, 0L, setOf("browser_scroll"))
        val payload = tag("invoke", attrs = " name=\"browser_scroll\"") +
            tag("parameter", attrs = " name=\"direction\"") + "top" + tag("parameter", true) +
            tag("invoke", true)
        acc.applyChunk(chunk(content = "先滚回顶部。" + payload))
        acc.applyChunk(chunk(finish = "stop"))
        acc.finalizeOpenBlocks()
        val msg = acc.finalMessage()
        assertEquals("先滚回顶部。", msg.textContent)
        val call = msg.toolCalls.single()
        assertEquals("browser_scroll", call.name)
        assertEquals("top", call.arguments["direction"]?.jsonPrimitive?.content)
        assertEquals(StopReason.TOOL_USE, msg.stopReason)
    }

    @Test
    fun stripsFullWidthDsmlBlockFromThinking() {
        val bars = "\uFF5C"
        fun dsml(name: String, closing: Boolean = false, attrs: String = ""): String =
            "<" + (if (closing) "/" else "") + bars + "DSML" + bars + name + attrs + ">"
        val raw = "in\n" + dsml("tool_calls") + "\n" + dsml("invoke", attrs = " name=\"browser_scroll\"") + "\n" +
            dsml("parameter", attrs = " name=\"direction\" string=\"true\"") + "top" + dsml("parameter", true) + "\n" +
            dsml("invoke", true) + "\n" + dsml("tool_calls", true)
        val acc = StreamAccumulator(model, 0L, setOf("browser_scroll"))
        acc.applyChunk(chunk(reasoning = raw))
        acc.applyChunk(chunk(finish = "stop"))
        acc.finalizeOpenBlocks()
        val msg = acc.finalMessage()
        assertEquals("in", msg.reasoningContent.trim())
        assertTrue(msg.toolCalls.isEmpty())
    }

    @Test
    fun leavesOrdinaryTextAlone() {
        val samples = listOf(
            "if (a < b) return {x: 1}",
            "HTML 里的 <div> 不是工具标签",
            "代码：{\"a\": 1} 与 {\"b\": [1,2]}",
            "a <- b; x < y; 2 > 1",
        )
        for (sample in samples) {
            val filter = LeakedToolMarkupFilter(recoverCalls = true, knownTools = setOf("browser_click"))
            val out = StringBuilder()
            for (ch in sample) out.append(filter.feed(ch.toString()))
            out.append(filter.finish())
            assertEquals(sample, out.toString())
        }
    }

    @Test
    fun stripHelperCleansRecordedJunkText() {
        val rawText = "\n\nLet me take a screenshot to see the current state of the page after scrolling to top.\nTool Call:\n{\"browser_screenshot" +
            tag("tool_call", true)
        assertEquals(
            "Let me take a screenshot to see the current state of the page after scrolling to top.",
            stripLeakedToolMarkup(rawText).trim(),
        )
        assertTrue(stripLeakedToolMarkup(leakedParamKeyThinking()).isBlank())
    }
}