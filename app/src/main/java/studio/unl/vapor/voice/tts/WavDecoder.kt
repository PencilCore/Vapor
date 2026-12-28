// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.tts

import com.k2fsa.sherpa.onnx.GeneratedAudio
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** 把 TTS 服务返回的 WAV 字节解码成 sherpa-onnx 的 [GeneratedAudio]（单声道 float 采样）。 */
object WavDecoder {
    class InvalidWavException(message: String) : IllegalArgumentException(message)

    fun decode(bytes: ByteArray): GeneratedAudio {
        if (bytes.size < 44) throw InvalidWavException("音频数据太短")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (fourCc(bytes, 0) != "RIFF" || fourCc(bytes, 8) != "WAVE") {
            throw InvalidWavException("不是有效的 WAV 音频")
        }
        var offset = 12
        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0
        while (offset + 8 <= bytes.size) {
            val id = fourCc(bytes, offset)
            val size = buffer.getInt(offset + 4)
            val payloadStart = offset + 8
            val payloadEnd = (payloadStart + size).coerceAtMost(bytes.size)
            when (id) {
                "fmt " -> {
                    if (payloadEnd - payloadStart >= 16) {
                        audioFormat = buffer.getShort(payloadStart).toInt() and 0xFFFF
                        channels = buffer.getShort(payloadStart + 2).toInt() and 0xFFFF
                        sampleRate = buffer.getInt(payloadStart + 4)
                        bitsPerSample = buffer.getShort(payloadStart + 14).toInt() and 0xFFFF
                    }
                }
                "data" -> {
                    dataOffset = payloadStart
                    dataSize = payloadEnd - payloadStart
                }
            }
            // RIFF 块按偶数字节对齐。
            offset = payloadStart + size + (size and 1)
        }
        if (dataOffset < 0 || dataSize <= 0) throw InvalidWavException("WAV 缺少 data 块")
        if (channels <= 0 || sampleRate <= 0) throw InvalidWavException("WAV 格式信息不完整")
        val bytesPerSample = (bitsPerSample + 7) / 8
        if (bytesPerSample <= 0) throw InvalidWavException("WAV 位深无效")
        val frameCount = dataSize / (bytesPerSample * channels)
        if (frameCount <= 0) throw InvalidWavException("WAV 没有采样数据")
        val out = FloatArray(frameCount)
        val frameBytes = bytesPerSample * channels
        for (frame in 0 until frameCount) {
            val base = dataOffset + frame * frameBytes
            var mixed = 0f
            for (ch in 0 until channels) {
                mixed += readSample(bytes, base + ch * bytesPerSample, audioFormat, bitsPerSample)
            }
            out[frame] = (mixed / channels).coerceIn(-1f, 1f)
        }
        return GeneratedAudio(out, sampleRate)
    }

    /** 读取 WAV 头里的采样率（失败返回 0），用于预分配播放器前判断。 */
    fun sampleRateOf(bytes: ByteArray): Int = runCatching { decode(bytes).sampleRate }.getOrDefault(0)

    private fun readSample(buf: ByteArray, base: Int, format: Int, bits: Int): Float = when {
        format == 3 && bits == 32 -> {
            val v = (buf[base].toInt() and 0xFF) or
                ((buf[base + 1].toInt() and 0xFF) shl 8) or
                ((buf[base + 2].toInt() and 0xFF) shl 16) or
                ((buf[base + 3].toInt() and 0xFF) shl 24)
            Float.fromBits(v)
        }
        format == 3 && bits == 64 -> Double.fromBits(readLong(buf, base)).toFloat()
        bits == 16 -> {
            val lo = buf[base].toInt() and 0xFF
            val hi = buf[base + 1].toInt()
            val v = (hi shl 8) or lo
            v / 32768f
        }
        bits == 24 -> {
            val v = (buf[base].toInt() and 0xFF) or
                ((buf[base + 1].toInt() and 0xFF) shl 8) or
                (buf[base + 2].toInt() shl 16)
            v / 8388608f
        }
        bits == 32 -> {
            val v = (buf[base].toInt() and 0xFF) or
                ((buf[base + 1].toInt() and 0xFF) shl 8) or
                ((buf[base + 2].toInt() and 0xFF) shl 16) or
                (buf[base + 3].toInt() shl 24)
            v / 2147483648f
        }
        bits == 8 -> ((buf[base].toInt() and 0xFF) - 128) / 128f
        else -> throw InvalidWavException("不支持的 WAV 位深：$bits")
    }

    private fun readLong(buf: ByteArray, base: Int): Long =
        (buf[base].toLong() and 0xFF) or
            ((buf[base + 1].toLong() and 0xFF) shl 8) or
            ((buf[base + 2].toLong() and 0xFF) shl 16) or
            ((buf[base + 3].toLong() and 0xFF) shl 24) or
            ((buf[base + 4].toLong() and 0xFF) shl 32) or
            ((buf[base + 5].toLong() and 0xFF) shl 40) or
            ((buf[base + 6].toLong() and 0xFF) shl 48) or
            ((buf[base + 7].toLong() and 0xFF) shl 56)

    private fun fourCc(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, StandardCharsets.US_ASCII)
}