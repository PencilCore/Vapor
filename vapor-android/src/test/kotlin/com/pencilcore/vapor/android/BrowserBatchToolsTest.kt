// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.ContextWrapper
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浏览器并发搜索：同一轮里的多条 search / open 声明为独立批（AgentLoop 据此并发执行，各开各的标签并行加载），
 * 其余动作依赖前一步结果，仍按声明顺序串行；完整版与聊天模式 schema 都暴露 tab 参数与 tabs 动作。
 */
class BrowserBatchToolsTest {
    private fun args(action: String): JsonObject = buildJsonObject { put("action", action) }

    private fun tools(): BrowserTools {
        // 单元测试里 android.jar 方法返回默认值：构造工具定义只创建 lambda，不实际访问系统服务。
        val context = ContextWrapper(null)
        return BrowserTools(ToolEnv(context, CapabilityGate(context)))
    }

    @Test
    fun searchAndOpenAreIndependentBatchEligible() {
        val predicate = tools().all().first().tool.independentBatch
        assertNotNull("browser 工具应声明 independentBatch", predicate)
        for (action in listOf("search", "SEARCH", "browser_search", "open", "OPEN", "browser_open")) {
            assertTrue("action=$action 应允许独立并发批", predicate!!(args(action)))
        }
        for (action in listOf("read", "snapshot", "click", "type", "scroll", "back", "screenshot", "tabs")) {
            assertFalse("action=$action 不应并发", predicate!!(args(action)))
        }
        // 显式指定已有标签的搜索 / 打开（tab=...）可能落在同一个标签上，不纳入并发批。
        assertFalse(
            "带 tab 的 search 不应并发",
            predicate!!(buildJsonObject { put("action", "search"); put("tab", 2) }),
        )
        assertFalse(
            "带 tab 的 open 不应并发",
            predicate!!(buildJsonObject { put("action", "open"); put("tab", 2) }),
        )
        assertFalse("缺 action 不应并发", predicate!!(JsonObject(emptyMap())))
    }

    @Test
    fun fullAndChatSchemasExposeTabTargetingAndBatchFlag() {
        val browserTools = tools()
        val full = browserTools.all().first().tool
        val chat = browserTools.chatModeTool().tool
        for (tool in listOf(full, chat)) {
            assertNotNull("${tool.name} 应保留 independentBatch", tool.independentBatch)
            assertTrue("${tool.name} 说明应提到 tabs", tool.description.contains("tabs"))
            assertTrue("${tool.name} 说明应说明并发搜索各开新标签", tool.description.contains("parallel"))
            val props = tool.parameters["properties"] as JsonObject
            assertTrue("${tool.name} schema 应包含 tab 参数", props.containsKey("tab"))
            assertTrue("${tool.name} schema 的 action 应包含 tabs", props.getValue("action").toString().contains("tabs"))
        }
    }
}