// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

/** 可增长的 float 采样缓冲：录音时记录当前这句话的原始音频，供整句模型二次校正。 */
internal class SampleBuffer(initialCapacity: Int = 16_000 * 8) {
    private var data = FloatArray(initialCapacity)
    private var length = 0

    val size: Int get() = length

    fun add(samples: FloatArray, count: Int = samples.size) {
        if (count <= 0) return
        if (length + count > data.size) {
            data = data.copyOf(maxOf(data.size * 2, length + count))
        }
        System.arraycopy(samples, 0, data, length, count)
        length += count
    }

    fun clear() {
        length = 0
    }

    fun toFloatArray(): FloatArray = data.copyOf(length)

    /** 复制 [fromIndex, toIndex) 区间的采样（调用方保证下标有意义，越界会被夹到有效范围）。 */
    fun copyRange(fromIndex: Int, toIndex: Int): FloatArray {
        val from = fromIndex.coerceIn(0, length)
        val to = toIndex.coerceIn(from, length)
        return data.copyOfRange(from, to)
    }
}