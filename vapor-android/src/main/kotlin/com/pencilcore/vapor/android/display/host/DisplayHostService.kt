// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display.host

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel

/**
 * Shizuku UserService 入口：由 Shizuku 以 shell uid(2000) 或 root uid(0) 在独立进程里实例化（免 root / 免常驻 ADB）。
 * 与 stdio 模式（[DisplayHostMain.main]）共用同一套 [DisplayHostMain] 运行时，只是传输层换成 Binder 事务：
 * - [TX_REQUEST]：同步处理一条 JSON 行请求，返回与 stdio 模式完全一致的文本行（`VAPOR_VD_RESULT:{...}`）；
 * - [TX_TOUCH]：单向实时触控流（入 FIFO 队列，不回包）；
 * - [TX_SHUTDOWN]：释放全部虚拟屏并退出进程；
 * - [TX_DESTROY]：Shizuku 销毁 UserService 时调用（清理后退出进程）。
 *
 * 事务格式与 AIDL 生成代码一致（writeInterfaceToken + 参数），但不依赖 AIDL 工具链，手写 Parcel 编解码。
 * Shizuku v13 会优先调用带 Context 的构造函数；旧版本退回无参构造（此时由 ActivityThread 兜底取系统 Context）。
 */
class DisplayHostService @JvmOverloads constructor(
    private val hostContext: Context? = null,
) : Binder() {

    init {
        DisplayHostMain.attachServiceContext(hostContext)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            TX_REQUEST -> {
                data.enforceInterface(DESCRIPTOR)
                val line = data.readString().orEmpty()
                if (reply != null) {
                    val out = DisplayHostMain.submitServiceLine(line)
                    reply.writeNoException()
                    reply.writeString(out)
                }
                return true
            }
            TX_TOUCH -> {
                data.enforceInterface(DESCRIPTOR)
                DisplayHostMain.submitServiceLine(data.readString().orEmpty())
                return true
            }
            TX_SHUTDOWN -> {
                data.enforceInterface(DESCRIPTOR)
                DisplayHostMain.requestServiceShutdown()
                if (reply != null) reply.writeNoException()
                return true
            }
            TX_DESTROY -> {
                data.enforceInterface(DESCRIPTOR)
                DisplayHostMain.destroyService()
                return true
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    companion object {
        /** 与 stdio 协议里的 JSON 行内容无关，只是 Binder 事务的接口标识。 */
        const val DESCRIPTOR = "com.pencilcore.vapor.android.display.host.IDisplayHostService"

        const val TX_REQUEST = IBinder.FIRST_CALL_TRANSACTION
        const val TX_TOUCH = IBinder.FIRST_CALL_TRANSACTION + 1
        const val TX_SHUTDOWN = IBinder.FIRST_CALL_TRANSACTION + 2

        /** Shizuku 约定：销毁 UserService 的事务码（AIDL 里写 16777114，运行时即 16777115）。 */
        const val TX_DESTROY = 16777115
    }
}