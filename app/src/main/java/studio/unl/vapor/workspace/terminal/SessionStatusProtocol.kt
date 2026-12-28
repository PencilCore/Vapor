// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * 持久 shell 会话（[TerminalExecEngine]）的完成标记协议，Vapor 自有格式：
 *
 * - 每条命令以单行 `eval <命令>; printf ...` 写入 stdin，shell 执行完后在输出里追加
 *   `<TAB 分隔>` 的状态行：`<marker>\t<退出码>\t<当前 PWD>`；
 * - marker 带随机 UUID，普通命令输出不会撞上；
 * - 状态行不单独占一条 stdin 写入，交互式命令读 stdin 时不会把它吃掉。
 */
internal object SessionStatusProtocol {
    private const val MARKER_PREFIX = "VPRS_DONE_"
    private const val FIELD_SEPARATOR = '\t'

    fun newMarker(): String = MARKER_PREFIX + UUID.randomUUID().toString().replace("-", "")

    /** 打印当前状态（`$?` 与 `$PWD`）的 printf 片段，测试与命令行为同一格式。 */
    fun statusCommand(marker: String): String =
        "printf '\\n%s\\t%s\\t%s\\n' ${shellQuote(marker)} \"\$?\" \"\$PWD\""

    fun commandLine(marker: String, command: String): String =
        "eval ${shellQuote(command)}; " + statusCommand(marker)

    fun isStatusLine(line: String, marker: String): Boolean =
        line.startsWith(marker) && line.length > marker.length && line[marker.length] == FIELD_SEPARATOR

    /** 解析状态行；不是该 marker 的状态行返回 null，字段缺失时退出码记 -1、cwd 记 null。 */
    fun parseStatusLine(line: String, marker: String): Status? {
        if (!isStatusLine(line, marker)) return null
        val rest = line.substring(marker.length + 1)
        val cut = rest.indexOf(FIELD_SEPARATOR)
        val exitText = if (cut < 0) rest else rest.substring(0, cut)
        val cwdText = if (cut < 0) "" else rest.substring(cut + 1)
        return Status(
            exitCode = exitText.trim().toIntOrNull() ?: -1,
            cwd = cwdText.ifBlank { null },
        )
    }

    data class Status(val exitCode: Int, val cwd: String?)
}

/** POSIX shell 单引号转义：把任意文本安全嵌入 sh -c / 会话命令行。 */
internal fun shellQuote(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('\'')
    for (ch in value) {
        if (ch == '\'') out.append("'\\''") else out.append(ch)
    }
    out.append('\'')
    return out.toString()
}

/** 有界输出收集器：读取线程持续排空管道，超过上限后丢弃后续内容并标记截断。 */
internal class ByteArrayOutputCollector {
    private val lock = Any()
    private val data = ByteArrayOutputStream()
    private var consumed = 0L
    private var overflowed = false

    fun readFrom(input: InputStream, maxBytes: Int = Int.MAX_VALUE) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        try {
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return
                synchronized(lock) {
                    consumed += n
                    val room = maxBytes - data.size()
                    if (room > 0) {
                        val keep = minOf(room, n)
                        data.write(buffer, 0, keep)
                        if (keep < n) overflowed = true
                    } else if (n > 0) {
                        overflowed = true
                    }
                }
            }
        } catch (_: java.io.IOException) {
            // 管道关闭 / 进程退出：保留已读到的内容即可。
        }
    }

    fun bytes(): ByteArray = synchronized(lock) { data.toByteArray() }

    fun text(): String = bytes().decodeToString()

    fun totalBytesRead(): Long = synchronized(lock) { consumed }

    fun isTruncated(): Boolean = synchronized(lock) { overflowed }

    fun clear() {
        synchronized(lock) {
            data.reset()
            consumed = 0L
            overflowed = false
        }
    }
}