// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pencilcore.vapor.android.VaporAccessibilityService
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Debug 源集专用：adb 广播触发一次主屏「被清空节点 + 触摸探索临时增强」对照抓取，
 * 结果写到应用外部文件目录的 tree_probe.txt（adb 可直接 pull）并打 logcat（TAG=VaporTreeProbe）。
 *
 * 用法：
 *   adb shell am broadcast -n studio.unl.vapor/.debug.TreeProbeReceiver -a studio.unl.vapor.TREE_PROBE
 *   adb shell run-as studio.unl.vapor cat files/tree_probe.txt   （或 ls files/ 找实际文件名）
 */
class TreeProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        Thread({
            val text = runCatching {
                runBlocking { VaporAccessibilityService.debugProbeWithheldBoost() }
            }.getOrElse { "probe failed: ${it.javaClass.simpleName}: ${it.message}" }
            val safe = text ?: "probe null（无障碍服务未连接）"
            runCatching {
                val dir = app.getExternalFilesDir(null) ?: app.filesDir
                File(dir, "tree_probe.txt").writeText(safe)
                Log.i(TAG, "probe written, ${safe.length} chars")
            }
            pending.finish()
        }, "vapor-tree-probe").start()
    }

    companion object {
        const val TAG = "VaporTreeProbe"
    }
}