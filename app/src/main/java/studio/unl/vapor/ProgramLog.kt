// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import studio.unl.vapor.i18n.VaporI18n

/**
 * 程序日志读取：执行 `logcat -d` 拿本应用进程最近的原生日志。
 * Android 只允许应用读取自己的日志（按 UID 过滤），再用 `--pid` 限定到当前进程；
 * 读取完立即退出，不会像常驻 logcat 那样阻塞进程。
 */
internal object ProgramLog {
    /** 最多展示的日志行数。 */
    const val MAX_LINES = 1200

    /** 单次快照最多保留的字符数（保留最新的尾部），避免超大日志拖慢渲染或剪贴板写入失败。 */
    private const val MAX_CHARS = 240_000

    private const val LOGCAT_PATH = "/system/bin/logcat"

    /** 读取最近日志快照；失败时返回可直接展示的错误说明。 */
    suspend fun snapshot(maxLines: Int = MAX_LINES): String = withContext(Dispatchers.IO) {
        runCatching { readLogcat(maxLines) }.getOrElse { error ->
            VaporI18n.localize("读取程序日志失败：${error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName}")
        }
    }

    private fun readLogcat(maxLines: Int): String {
        val command = listOf(
            LOGCAT_PATH,
            "-d",
            "-v", "threadtime",
            "-t", maxLines.coerceIn(1, 5000).toString(),
            "--pid=${android.os.Process.myPid()}",
        )
        val process = ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
        return try {
            // `-d` 输出完当前缓冲后自行退出；用 4 秒截止兜底，避免个别机型 logcat 不退出把 IO 线程卡死。
            val reader = process.inputStream.bufferedReader(Charsets.UTF_8)
            val output = StringBuilder()
            val buffer = CharArray(4096)
            val deadline = System.currentTimeMillis() + 4_000L
            while (System.currentTimeMillis() < deadline) {
                if (reader.ready()) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    if (read > 0) output.append(buffer, 0, read)
                } else if (!process.isAlive) {
                    // 进程已退出：把管道里剩余内容读完。
                    while (true) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        if (read > 0) output.append(buffer, 0, read)
                    }
                    break
                } else {
                    Thread.sleep(10L)
                }
            }
            runCatching { process.waitFor(200, TimeUnit.MILLISECONDS) }
            val cleaned = output.toString().replace("\u0000", "").trim()
            if (cleaned.length > MAX_CHARS) cleaned.takeLast(MAX_CHARS).trimStart() else cleaned
        } finally {
            runCatching { process.destroy() }
        }
    }
}