// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.bridge

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.serialization.json.JsonObject

/** 外部 CDP 客户端能看到的一个页面目标（对应 Vapor 内置浏览器的一个标签页）。 */
data class CdpPageInfo(
    val id: String,
    val title: String,
    val url: String,
)

/** CDP 协议层错误：会被服务器包装成 `{id, error:{code,message}}`。 */
class CdpException(val code: Int, message: String) : Exception(message)

/**
 * 宿主接口（Android 侧实现）：列出当前活跃会话的页面，并把页面级 CDP 方法分发到真实的 WebView 上。
 * 参考常见的 page-scoped bridge 设计：每条命令都显式携带页面 id，不能跨页、不能改标签/窗口作用域。
 */
interface CdpHost {
    suspend fun pages(): List<CdpPageInfo>

    suspend fun dispatch(pageId: String, method: String, params: JsonObject): JsonObject
}

/** 宿主向已连接的 CDP 客户端推送事件（Page.frameStartedLoading / Page.loadEventFired 等）。 */
class CdpEventBus {
    private val listeners = CopyOnWriteArrayList<(String?, String, JsonObject) -> Unit>()

    fun subscribe(listener: (String?, String, JsonObject) -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    fun emit(pageId: String?, method: String, params: JsonObject) {
        for (listener in listeners) {
            runCatching { listener(pageId, method, params) }
        }
    }
}