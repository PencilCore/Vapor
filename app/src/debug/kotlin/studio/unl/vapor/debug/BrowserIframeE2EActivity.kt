// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.runBlocking
import studio.unl.vapor.ChatViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Debug 源集专用端到端自检：直接驱动当前会话的内置浏览器（真实 WebView + 多 Frame 桥），
 * 验证跨域 iframe 内输入框可被 browser_type 定位输入，以及 browser_snapshot 里的 iframe 地址不被截断。
 * 输出写到 logcat（TAG=VaporBrowserE2E）。
 */
class BrowserIframeE2EActivity : Activity() {
    private val lines = StringBuilder()
    private lateinit var textView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        textView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 12f
            setPadding(24, 64, 24, 48)
        }
        scroll.addView(textView)
        setContentView(scroll)
        append("Vapor 内置浏览器 · 跨域 iframe 输入端到端自检")
        val vm = ChatViewModel(application as Application)
        Thread({ runTest(vm) }, "vapor-browser-e2e").start()
    }

    private fun append(line: String) {
        Log.i(TAG, line)
        runOnUiThread {
            lines.append(line).append('\n')
            textView.text = lines.toString()
        }
    }

    private fun appendLong(prefix: String, text: String) {
        var i = 0
        var part = 0
        while (i < text.length) {
            val end = minOf(i + 1700, text.length)
            append("$prefix#$part " + text.substring(i, end))
            i = end
            part++
        }
        if (text.isEmpty()) append("$prefix (empty)")
    }

    private fun <T> onMain(block: () -> T): T {
        val latch = CountDownLatch(1)
        var result: T? = null
        var error: Throwable? = null
        runOnUiThread {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        latch.await(10, TimeUnit.SECONDS)
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun runTest(vm: ChatViewModel) {
        try {
            val deadline = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < deadline && !onMain { vm.restoreDone }) Thread.sleep(200)
            append("restoreDone=${onMain { vm.restoreDone }}")
            onMain { vm.newConversation() }
            Thread.sleep(400)
            val driver = vm.workspaceStore.driverFor(onMain { vm.currentConversationId })
            append("driver available=${driver.available}")

            val opened = runBlocking { driver.open("https://console.teleai.com.cn/") }
            append("OPEN >>> " + opened.replace('\n', ' ').take(500))

            // 页面/iframe 是异步加载的：轮询快照直到跨域登录框里的文本输入框出现（最多 75 秒）。
            var snap = ""
            var loaded = false
            val loadDeadline = System.currentTimeMillis() + 75_000
            var tries = 0
            while (System.currentTimeMillis() < loadDeadline) {
                Thread.sleep(1200)
                tries++
                snap = runBlocking { driver.snapshot(false) }
                val iframePart = snap.substringAfter("iframe 内可交互元素", "")
                if (iframePart.contains("iframe·input") && iframePart.contains("type=text")) {
                    loaded = true
                    break
                }
            }
            append("LOADED=$loaded tries=$tries")
            appendLong("SNAP", snap)
            if (!loaded) {
                append("RESULT FAIL page_not_loaded")
                return
            }

            // ① iframe src 是否完整（含签名参数 &sign=，不再截断到 160 字符）
            val iframeLine = snap.lineSequence().firstOrNull { it.contains("iframe#") && it.contains("open.e.189.cn") } ?: ""
            val fullSrc = iframeLine.contains("paras=") && iframeLine.contains("&sign=") && iframeLine.length > 220
            append("CHECK iframe_src_full=$fullSrc len=${iframeLine.length}")

            // ② 不带 index 的 browser_type：主文档没有输入框，应自动落入跨域 iframe 的输入框
            var type1 = runBlocking { driver.type("13800138000", null, false) }
            append("TYPE1 >>> " + type1.replace('\n', ' ').take(400))
            if (!type1.startsWith("已向 iframe")) {
                // 诊断：iframe 可能正在自身导航，观察快照里 iframe 元素是否回来，并重试一次输入
                val retryDeadline = System.currentTimeMillis() + 40_000
                var recovered = false
                while (System.currentTimeMillis() < retryDeadline) {
                    Thread.sleep(4000)
                    val s = runBlocking { driver.snapshot(false) }
                    val part = s.substringAfter("iframe 内可交互元素", "")
                    val n = Regex("\\[\\d+] iframe·").findAll(part).count()
                    append("RETRY-WAIT iframeElements=$n t=${System.currentTimeMillis()}")
                    if (n > 0) { recovered = true; break }
                }
                if (recovered) {
                    type1 = runBlocking { driver.type("13800138000", null, false) }
                    append("TYPE1-RETRY >>> " + type1.replace('\n', ' ').take(400))
                }
            }
            val snap2 = runBlocking { driver.snapshot(false) }
            appendLong("SNAP2", snap2)
            val typed = snap2.contains("13800138000")
            append("CHECK typed_in_iframe=$typed type1ok=${type1.startsWith("已向 iframe")}")

            // ③ 带 index 的 browser_type：只改跨域 iframe 里选定的那个文本输入框
            val textInputLines = snap2.lineSequence().filter { it.contains("iframe·input") && it.contains("type=text") }.toList()
            val userNameLine = textInputLines.firstOrNull { it.contains("id=userName") }
                ?: textInputLines.firstOrNull { it.contains("id=dynamicUserName") }
                ?: textInputLines.firstOrNull()
                ?: ""
            val m = Regex("^\\[(\\d+)]").find(userNameLine.trim())
            val idx = m?.groupValues?.get(1)?.toIntOrNull()
            var typedByIndex = false
            if (idx != null) {
                val type2 = runBlocking { driver.type("13900139000", null, false, idx) }
                append("TYPE2(index=$idx) >>> " + type2.replace('\n', ' ').take(400))
                val snap3 = runBlocking { driver.snapshot(false) }
                appendLong("SNAP3", snap3)
                typedByIndex = snap3.contains("13900139000") && type2.startsWith("已向 iframe")
                append("CHECK typed_by_index=$typedByIndex")
            } else {
                append("CHECK typed_by_index=SKIP(no text input in SNAP2)")
            }

            append(if (fullSrc && typed && typedByIndex) "RESULT OK" else "RESULT FAIL fullSrc=$fullSrc typed=$typed typedByIndex=$typedByIndex")
        } catch (t: Throwable) {
            append("RESULT FAIL ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    companion object {
        const val TAG = "VaporBrowserE2E"
    }
}