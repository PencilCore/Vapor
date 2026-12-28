// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.os.SystemClock
import android.util.Log

/**
 * 冷启动各阶段耗时打点，排查「打开 App 会话列表加载慢」时用：
 * `adb logcat -s VaporPerf`。只读时钟并打日志，不改变任何行为。
 */
object StartupPerf {
    private const val TAG = "VaporPerf"
    private var mark = 0L

    /** 开始一段计时（同时作为新的基准点）。 */
    fun start(label: String) {
        mark = SystemClock.elapsedRealtime()
        Log.i(TAG, "$label 开始")
    }

    /** 距上一次打点过去了多少毫秒。 */
    fun lap(label: String) {
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "$label +${now - mark}ms")
        mark = now
    }

    /** 只记一条带时间戳的备注，不移动基准点。 */
    fun note(label: String) {
        Log.i(TAG, "$label（距上次打点 +${SystemClock.elapsedRealtime() - mark}ms）")
    }
}