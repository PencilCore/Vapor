// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import studio.unl.vapor.ChatViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Debug 源集专用端到端自检：用应用真实的 ChatViewModel 发一条指令，
 * 让模型自行决定调用 display 工具，并把工具调用与最终回复写到 logcat（TAG=VaporChatE2E）。
 */
class ChatDisplayE2ETestActivity : Activity() {
    private val lines = StringBuilder()
    private lateinit var textView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        textView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 13f
            setPadding(24, 64, 24, 48)
        }
        scroll.addView(textView)
        setContentView(scroll)
        append("Vapor 聊天 · 虚拟屏工具端到端自检")
        val vm = ChatViewModel(application as Application)
        Thread({ runTest(vm) }, "vapor-chat-e2e").start()
    }

    private fun append(line: String) {
        Log.i(TAG, line)
        runOnUiThread {
            lines.append(line).append('\n')
            textView.text = lines.toString()
        }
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
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline && !onMain { vm.restoreDone }) Thread.sleep(200)
            append("restoreDone=${onMain { vm.restoreDone }}")
            onMain { vm.newConversation() }
            Thread.sleep(400)
            val prompt = "请立刻调用虚拟屏工具完成任务，不要只说明：先调用 display 工具（action=open_app）打开 com.android.settings，" +
                "再调用 display（action=screenshot）看画面，最后调用 display（action=present）把它移交到主屏。必须实际调用 display 工具。"
            append("send prompt")
            onMain { vm.send(prompt) }

            val end = System.currentTimeMillis() + 150_000
            var sawRunning = false
            while (System.currentTimeMillis() < end) {
                val running = onMain { vm.isRunning }
                if (running) sawRunning = true
                if (sawRunning && !running) break
                Thread.sleep(500)
            }
            append("run finished sawRunning=$sawRunning stillRunning=${onMain { vm.isRunning }}")
            Thread.sleep(1500)

            val conv = onMain {
                vm.conversations.firstOrNull { it.id == vm.currentConversationId }
                    ?: vm.conversations.maxByOrNull { it.updatedAt }
            }
            if (conv == null) {
                append("RESULT FAIL no conversation")
                return
            }
            append("conv=${conv.id} title=${conv.title} items=${conv.items.size}")
            var displayToolCalls = 0
            for (item in conv.items) {
                append("item role=${item.role} pending=${item.pending} text=${item.text.take(300).replace('\n', ' ')}")
                for (t in item.tools) {
                    append("  tool=${t.toolName} status=${t.status} cmd=${t.command?.replace('\n', ' ')?.take(200)} result=${t.resultSummary?.replace('\n', ' ')?.take(300)}")
                    if (t.toolName == "display") displayToolCalls++
                }
            }
            append("displayToolCalls=$displayToolCalls")
            append(if (displayToolCalls > 0) "RESULT OK" else "RESULT FAIL no display tool was called")
        } catch (t: Throwable) {
            append("RESULT FAIL ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    companion object {
        const val TAG = "VaporChatE2E"
    }
}