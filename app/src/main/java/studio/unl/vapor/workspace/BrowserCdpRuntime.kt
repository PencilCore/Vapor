// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import android.util.Log
import android.webkit.WebView
import com.pencilcore.vapor.bridge.VaporCdpServer
import java.io.Closeable
import java.util.UUID

/**
 * 外部 CDP 桥的进程级生命周期（挂在 ChatViewModel 上，随 ViewModel 存活）：
 *
 * 1. 在 127.0.0.1 上启动自建 WebSocket + HTTP 发现服务器（优先 9333，被占用时顺延，最多 12 个端口），
 *    需要随机 token 才能连接；token 与端口只打到 logcat（tag: VaporCdp），其它 App 读不到。
 * 2. 打开 WebView 调试开关，额外提供「adb forward + 标准 DevTools 协议直连 WebView」的备用路径
 *    （桌面 Playwright / chrome://inspect 可尝试连接，Android WebView 的 CDP 行为与桌面 Chromium 不完全一致）。
 *
 * 说明：自建服务器实现的是 CDP 常用子集（Page / Runtime.evaluate / Input / Target 域），不是完整 CDP，
 * 不保证 Playwright `connectOverCDP` 的全量 handshake 可用。
 */
internal class BrowserCdpRuntime(private val store: WorkspaceSessionStore) : Closeable {
    private var server: VaporCdpServer? = null

    var port: Int = -1
        private set

    var token: String = ""
        private set

    fun start(): Int? {
        runCatching { WebView.setWebContentsDebuggingEnabled(true) }
        server?.let { return port }
        return runCatching {
            val t = UUID.randomUUID().toString().replace("-", "").take(24)
            val s = VaporCdpServer(BrowserCdpHost(store), token = t, preferredPort = VaporCdpServer.DEFAULT_PORT)
            val p = s.start()
            server = s
            token = t
            port = p
            CdpEventReporter.sink = { conversationKey, tabId, method, params ->
                s.events().emit(BrowserCdpHost.pageIdOf(conversationKey, tabId), method, params)
            }
            Log.i(TAG, "CDP bridge listening: http://127.0.0.1:$p/json/version?token=$t")
            p
        }.getOrElse {
            Log.w(TAG, "CDP bridge failed to start: ${it.message}")
            null
        }
    }

    override fun close() {
        CdpEventReporter.sink = null
        runCatching { server?.close() }
        server = null
    }

    private companion object {
        const val TAG = "VaporCdp"
    }
}