// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Shizuku 状态检测与授权入口的统一封装（虚拟屏免 root 通道与权限中心共用）：
 * - 所有 Shizuku API 调用都包在 runCatching 里：未安装 / 服务未运行 / binder 中途断开时只会得到 [Status.NotRunning]，
 *   绝不向调用方抛异常；
 * - 对外只暴露中文状态与稳定枚举，权限中心与虚拟屏通道选择都按同一套状态判断。
 */
object ShizukuGateway {
    /** Shizuku 管理器 App 的包名（Sui 是 Magisk 模块，没有独立 App）。 */
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    /** 向 Shizuku 申请授权时使用的 requestCode（结果回调里用于匹配）。 */
    const val PERMISSION_REQUEST_CODE = 0x5348

    sealed class Status {
        /** Shizuku 服务未运行；[installed] 区分「装了但没启动」与「压根没装」。 */
        data class NotRunning(val installed: Boolean) : Status()

        /** Shizuku 服务在运行，但 Vapor 还没有被授权。 */
        object NoPermission : Status()

        /** 已授权；[uid] 0 = Shizuku 以 root 启动，2000 = 以 ADB/shell 启动。 */
        data class Ready(val uid: Int) : Status()
    }

    /** 读取当前 Shizuku 状态（不会弹任何窗口，可随时调用）。 */
    fun status(context: Context?): Status {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) return Status.NotRunning(installed = isInstalled(context))
        return try {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return Status.NoPermission
            val uid = Shizuku.getUid()
            if (uid >= 0) Status.Ready(uid) else Status.NoPermission
        } catch (_: Throwable) {
            // binder 在检测中途断开（或旧版本 API 不兼容）：按未运行处理，不向上抛。
            Status.NotRunning(installed = isInstalled(context))
        }
    }

    /** Shizuku 管理器 App 是否已安装（只查包，不触发任何 IPC）。 */
    fun isInstalled(context: Context?): Boolean {
        val ctx = context ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    /** 给权限中心 / 错误提示看的一句话说明（含状态与原因）。 */
    fun describe(status: Status): String = VaporAndroidText.localize(
        when (status) {
            is Status.Ready -> if (status.uid == 0) {
                "Shizuku 已授权（root 启动，uid=0）"
            } else {
                "Shizuku 已授权（ADB 启动，uid=${status.uid}）"
            }
            Status.NoPermission -> "Shizuku 正在运行，但 Vapor 尚未获得授权（请在 Shizuku 弹窗中点「允许」）"
            is Status.NotRunning -> if (status.installed) {
                "Shizuku 已安装但服务未运行（请先打开 Shizuku 并启动服务）"
            } else {
                "未检测到 Shizuku（未安装 Shizuku 或未启用 Sui）"
            }
        },
    )

    /** 弹出 Shizuku 授权弹窗；结果通过 addPermissionResultListener 注册的监听异步回调。 */
    fun requestPermission(): Boolean = runCatching {
        Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        true
    }.getOrDefault(false)

    fun addPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener): Boolean =
        runCatching {
            Shizuku.addRequestPermissionResultListener(listener)
            true
        }.getOrDefault(false)

    fun removePermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
    }

    fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener): Boolean =
        runCatching {
            Shizuku.addBinderReceivedListener(listener)
            true
        }.getOrDefault(false)

    fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) {
        runCatching { Shizuku.removeBinderReceivedListener(listener) }
    }

    fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener): Boolean =
        runCatching {
            Shizuku.addBinderDeadListener(listener)
            true
        }.getOrDefault(false)

    fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener) {
        runCatching { Shizuku.removeBinderDeadListener(listener) }
    }

    // ---------- 状态变化订阅（授权结果 / binder 上线或断开） ----------
    // Shizuku 的类型只留在本对象里；app 层（ViewModel / UI）通过 observe 的纯函数回调订阅，不直接依赖 Shizuku API。

    private val observers = java.util.concurrent.CopyOnWriteArrayList<(Int?) -> Unit>()

    @Volatile
    private var permissionListener: Shizuku.OnRequestPermissionResultListener? = null

    @Volatile
    private var receivedListener: Shizuku.OnBinderReceivedListener? = null

    @Volatile
    private var deadListener: Shizuku.OnBinderDeadListener? = null

    /**
     * 订阅 Shizuku 状态变化（回调在主线程）：
     * 参数为授权结果的 requestCode；为 null 表示 Shizuku binder 上线或断开。
     * 返回的句柄 close() 后注销（若已无其他订阅者，一并移除底层监听）。
     */
    @Synchronized
    fun observe(onChange: (Int?) -> Unit): AutoCloseable {
        observers += onChange
        if (permissionListener == null) {
            val listener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
                observers.forEach { runCatching { it(requestCode) } }
            }
            if (addPermissionResultListener(listener)) permissionListener = listener
        }
        if (receivedListener == null) {
            val listener = Shizuku.OnBinderReceivedListener {
                observers.forEach { runCatching { it(null) } }
            }
            if (addBinderReceivedListener(listener)) receivedListener = listener
        }
        if (deadListener == null) {
            val listener = Shizuku.OnBinderDeadListener {
                observers.forEach { runCatching { it(null) } }
            }
            if (addBinderDeadListener(listener)) deadListener = listener
        }
        return AutoCloseable { removeObserver(onChange) }
    }

    @Synchronized
    private fun removeObserver(onChange: (Int?) -> Unit) {
        observers.remove(onChange)
        if (observers.isEmpty()) {
            permissionListener?.let { removePermissionResultListener(it) }
            receivedListener?.let { removeBinderReceivedListener(it) }
            deadListener?.let { removeBinderDeadListener(it) }
            permissionListener = null
            receivedListener = null
            deadListener = null
        }
    }
}