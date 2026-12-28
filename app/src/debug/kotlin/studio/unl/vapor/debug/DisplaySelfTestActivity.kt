// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import com.pencilcore.vapor.android.RootAccess
import com.pencilcore.vapor.android.RootState
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream

/**
 * Debug 源集专用虚拟屏自检页：直接走 Agent 工具背后的同一套 VirtualDisplayManager 产品入口：
 * 打开应用 → 截图 → 点击 → 移交主屏 → 释放。结果同时写 logcat（TAG=VaporSelfTest）与屏幕。
 */
class DisplaySelfTestActivity : Activity() {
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
        append("Vapor 后台虚拟屏 · 工具链路自检")
        Thread({ runTest() }, "vapor-display-selftest").start()
    }

    private fun append(line: String) {
        Log.i(TAG, line)
        runOnUiThread {
            lines.append(line).append('\n')
            textView.text = lines.toString()
        }
    }

    private fun runTest() = runBlocking {
        try {
            val state = RootAccess.check()
            append("root=$state")
            if (state != RootState.GRANTED) {
                append("RESULT FAIL root=$state")
                return@runBlocking
            }
            val manager = VirtualDisplayManager.get(this@DisplaySelfTestActivity)
            val displayTools = com.pencilcore.vapor.android.DeviceTools(this@DisplaySelfTestActivity).all()
                .map { it.tool.name }.filter { it == "display" }
            append("tools=${displayTools.size}: ${displayTools.joinToString(",")}")
            append("seat=${manager.list().size}/${manager.seatMax()}")

            val session = manager.openApp("com.android.settings")
            append("openApp=OK id=${session.id} displayId=${session.display.displayId} ${session.display.width}x${session.display.height} imePolicyOk=${session.display.imePolicyOk}")

            delay(2_000)
            val shot = manager.screenshot(session.id, maxLongSide = 0)
            append("screenshot=OK ${shot.info.width}x${shot.info.height} jpeg=${shot.byteCount}B")
            val out = File(getExternalFilesDir(null), "display_tool_shot.jpg")
            FileOutputStream(out).use { it.write(Base64.decode(shot.jpegBase64, Base64.DEFAULT)) }
            append("saved=${out.absolutePath}")

            val tap = manager.tap(session.id, session.display.width * 0.5f, session.display.height * 0.5f)
            append("tap=$tap")
            delay(500)

            val presented = manager.presentToUser(session.id)
            append("present=$presented")
            delay(300)
            append("listAfterPresent=${manager.list().size}")
            append("RESULT OK")
        } catch (t: Throwable) {
            append("RESULT FAIL ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    companion object {
        const val TAG = "VaporSelfTest"
    }
}