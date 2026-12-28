// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** 流式计算文件 SHA-256，输出 64 位小写十六进制；大模型文件下载完成后用它验收。 */
internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

private fun ByteArray.toHex(): String = joinToString("") { String.format(Locale.US, "%02x", it) }