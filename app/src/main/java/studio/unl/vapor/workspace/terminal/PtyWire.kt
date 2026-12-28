// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

/**
 * libvapor_pty.so 的标准输入线协议（Vapor 自有格式，与旧版不兼容）：
 *
 * ```
 * | 1 字节类型 | 4 字节大端载荷长度 | 载荷 |
 * ```
 *
 * - [TYPE_DATA]：载荷为写入 PTY master 的原始终端字节；
 * - [TYPE_RESIZE]：载荷 4 字节，大端 rows、cols 各 2 字节，内核向前台进程组发 SIGWINCH。
 *
 * 未知类型按长度跳过，便于以后扩展控制消息。
 */
internal object PtyWire {
    const val TYPE_DATA: Int = 1
    const val TYPE_RESIZE: Int = 2

    private const val HEADER_SIZE = 5
    private const val LENGTH_OFFSET = 1
    private const val RESIZE_PAYLOAD_SIZE = 4
    private const val MAX_DIMENSION = 1000

    fun data(payload: ByteArray): ByteArray {
        if (payload.isEmpty()) return ByteArray(0)
        val frame = ByteArray(HEADER_SIZE + payload.size)
        frame[0] = TYPE_DATA.toByte()
        putLength(frame, LENGTH_OFFSET, payload.size)
        payload.copyInto(frame, destinationOffset = HEADER_SIZE)
        return frame
    }

    /** 组装尺寸帧；rows / cols 越界（非 1..1000）时返回空数组，不发送。 */
    fun resize(rows: Int, cols: Int): ByteArray {
        if (rows !in 1..MAX_DIMENSION || cols !in 1..MAX_DIMENSION) return ByteArray(0)
        val frame = ByteArray(HEADER_SIZE + RESIZE_PAYLOAD_SIZE)
        frame[0] = TYPE_RESIZE.toByte()
        putLength(frame, LENGTH_OFFSET, RESIZE_PAYLOAD_SIZE)
        putRowCol(frame, HEADER_SIZE, rows, cols)
        return frame
    }

    private fun putLength(target: ByteArray, offset: Int, length: Int) {
        target[offset] = (length ushr 24).toByte()
        target[offset + 1] = (length ushr 16).toByte()
        target[offset + 2] = (length ushr 8).toByte()
        target[offset + 3] = length.toByte()
    }

    private fun putRowCol(target: ByteArray, offset: Int, rows: Int, cols: Int) {
        target[offset] = (rows ushr 8).toByte()
        target[offset + 1] = rows.toByte()
        target[offset + 2] = (cols ushr 8).toByte()
        target[offset + 3] = cols.toByte()
    }
}