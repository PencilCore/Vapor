// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.runBlocking
import com.pencilcore.vapor.android.display.VirtualDisplayManager

/**
 * Debug 专用：不经过模型，直接打开后台虚拟屏，用于真机截图/触控验收。
 * 虚拟屏画面不再弹悬浮层，直接显示在 Vapor 主界面的虚拟屏槽位里（点槽位可全屏接管）。
 * 传 --ez bench true 时只做高帧率压测：保持 interactive 档并持续滑动虚拟屏。
 */
class DisplayOverlayDebugActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bench = intent?.getBooleanExtra("bench", false) == true
        Thread({
            try {
                val manager = VirtualDisplayManager.get(applicationContext)
                val session = runBlocking { manager.openApp("com.android.settings", -2) }
                Log.i(TAG, "opened ${session.id} displayId=${session.display.displayId}")
                if (bench) {
                    manager.setInteractive(session.id, true)
                    val end = System.currentTimeMillis() + 9000L
                    var dir = 0
                    while (System.currentTimeMillis() < end) {
                        if (dir % 2 == 0) {
                            runBlocking { manager.swipeNormalized(session.id, 0.5f, 0.75f, 0.5f, 0.25f, 300) }
                        } else {
                            runBlocking { manager.swipeNormalized(session.id, 0.5f, 0.25f, 0.5f, 0.75f, 300) }
                        }
                        dir++
                    }
                    Log.i(TAG, "bench done swipes=$dir")
                } else {
                    runOnUiThread {
                        Toast.makeText(this, "虚拟屏已打开：${session.id}（回 Vapor 主界面查看槽位）", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "open failed", t)
                runOnUiThread { Toast.makeText(this, "打开失败：${t.message}", Toast.LENGTH_LONG).show() }
            }
        }, "vapor-overlay-debug").start()
    }

    companion object {
        const val TAG = "VaporOverlayDebug"
    }
}