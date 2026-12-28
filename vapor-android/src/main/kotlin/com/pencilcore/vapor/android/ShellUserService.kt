// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService 入口：由 Shizuku 以 shell uid(2000) 或 root uid(0) 在独立进程里实例化。
 * 只做一件事：收到一条 shell 命令后在 UserService 进程里执行 `/system/bin/sh -c <command>`，
 * 把 stdout+stderr 与退出码以 JSON 字符串返回。事务格式与 AIDL 生成代码一致，手写 Parcel 编解码。
 * Shizuku v13 会优先调用带 Context 的构造函数；旧版本退回无参构造。
 */
class ShellUserService @JvmOverloads constructor(
    private val hostContext: android.content.Context? = null,
) : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            TX_EXEC -> {
                data.enforceInterface(DESCRIPTOR)
                val command = data.readString().orEmpty()
                val timeoutMs = data.readLong()
                val payload = runShell(command, timeoutMs)
                if (reply != null) {
                    reply.writeNoException()
                    reply.writeString(payload)
                }
                return true
            }
            TX_DESTROY -> return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun runShell(command: String, timeoutMs: Long): String {
        val json = JSONObject()
        try {
            val process = ProcessBuilder("/system/bin/sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            synchronized(out) { out.append(buf, 0, n) }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                name = "vapor-shell-svc-reader"
                start()
            }
            val finished = process.waitFor(timeoutMs.coerceIn(500L, 120_000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                reader.join(300)
                json.put("ok", true)
                json.put("timedOut", true)
                json.put("exit", -1)
            } else {
                reader.join(500)
                json.put("ok", true)
                json.put("timedOut", false)
                json.put("exit", process.exitValue())
            }
            json.put("out", synchronized(out) { out.toString() })
        } catch (t: Throwable) {
            json.put("ok", false)
            json.put("error", t.message ?: t.javaClass.simpleName)
        }
        return json.toString()
    }

    companion object {
        const val DESCRIPTOR = "com.pencilcore.vapor.android.IShellUserService"
        const val TX_EXEC = IBinder.FIRST_CALL_TRANSACTION

        /** Shizuku 约定：销毁 UserService 的事务码（AIDL 里写 16777114，运行时即 16777115）。 */
        const val TX_DESTROY = 16777115
    }
}