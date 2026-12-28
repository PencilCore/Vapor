// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * 本机用户数据解码失败时的全局提示通道。
 *
 * 持久化层发现某份存档按当前结构读不出来时，会把原始字符串另存到 `<key>.corrupt.<时间戳>` 留档，
 * 并通过这里弹一次 Toast，避免用户只看到配置 / 人格「凭空消失」。
 * 由 [VaporApplication.onCreate] 安装；未安装（如单测）时只暂存，等安装后再弹。
 */
object DataRecoveryNotice {
    @Volatile
    private var appContext: Context? = null
    private val pending = AtomicReference<String?>(null)
    private val shown = ConcurrentHashMap.newKeySet<String>()

    fun install(context: Context) {
        appContext = context.applicationContext
        pending.getAndSet(null)?.let(::show)
    }

    /** 登记一条恢复提示；同一句提示每个进程只弹一次。 */
    fun report(message: String) {
        if (appContext == null) {
            pending.compareAndSet(null, message)
            return
        }
        show(message)
    }

    private fun show(message: String) {
        val ctx = appContext ?: return
        if (!shown.add(message)) return
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(ctx, message, Toast.LENGTH_LONG).show() }
        }
    }
}

/**
 * 把读不出来的存档原文另存为 `<key>.corrupt.<时间戳>`（同一条原文只留一份）。
 * 调用方据此决定是否只提示一次；原键保持不动，直到用户 / 业务真正写新值时才被覆盖。
 * @return true 表示这次新写入了一份留档。
 */
internal fun SharedPreferences.archiveCorruptValue(key: String, raw: String): Boolean {
    val prefix = "$key.corrupt."
    if (all.any { (k, v) -> k.startsWith(prefix) && v == raw }) return false
    val backupKey = prefix + System.currentTimeMillis()
    edit().putString(backupKey, raw).apply()
    return true
}