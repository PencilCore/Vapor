// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.tts

import com.k2fsa.sherpa.onnx.GeneratedAudio
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import studio.unl.vapor.OnlineTtsConfig
import studio.unl.vapor.voice.TtsEngine
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 在线语音合成（OpenAI 兼容 `POST {baseUrl}/audio/speech`）。
 *
 * 请求体：`{"model","input","voice","response_format":"pcm","speed"}`；
 * 按 `response_format=pcm` 拿回 24kHz / 16-bit 小端 / 单声道裸 PCM，直接转成 float 采样交给现有 AudioTrack 播放。
 * 若服务端忽略 pcm 返回了 WAV（RIFF 头）也能解码；出错时抛出带 HTTP 状态与响应片段的 [IOException]。
 */
class OnlineTtsEngine(config: OnlineTtsConfig) : TtsEngine {
    private val config: OnlineTtsConfig = config.normalized()
    private val activeCall = AtomicReference<okhttp3.Call?>(null)

    override fun speakerCount(): Int = 1

    override fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio {
        if (!config.isConfigured()) throw IOException("在线语音服务地址或模型名未配置")
        val url = endpoint(config.baseUrl, SPEECH_PATH)
            ?: throw IOException("服务地址格式不正确：${config.baseUrl}")
        val payload = buildJsonObject {
            put("model", config.model)
            put("input", text)
            put("voice", config.voice.ifBlank { DEFAULT_VOICE })
            put("response_format", "pcm")
            put("speed", speed.coerceIn(0.5f, 2.0f))
        }.toString()
        val builder = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        if (config.apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${config.apiKey}")
        val call = client.newCall(builder.build())
        activeCall.set(call)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val detail = runCatching { response.body?.string().orEmpty().take(200) }.getOrDefault("")
                    throw IOException("在线语音返回 ${response.code}${if (detail.isNotBlank()) "：$detail" else ""}")
                }
                val bytes = response.body?.bytes() ?: throw IOException("在线语音没有返回音频数据")
                if (bytes.isEmpty()) throw IOException("在线语音返回了空音频")
                return decodeAudio(bytes)
            }
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    /** 停止朗读时取消正在等待的 HTTP 合成请求。 */
    override fun cancel() {
        activeCall.getAndSet(null)?.cancel()
    }

    override fun release() {
        cancel()
    }

    companion object {
        const val SPEECH_PATH = "/audio/speech"
        const val PCM_SAMPLE_RATE = 24000
        private const val DEFAULT_VOICE = "alloy"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /** 拼出接口地址：baseUrl 通常写到 `/v1`；已经写到接口路径时不重复拼接。 */
        fun endpoint(baseUrl: String, path: String): String? {
            val root = baseUrl.trim().trimEnd('/')
            if (!root.startsWith("http://", true) && !root.startsWith("https://", true)) return null
            return if (root.endsWith(path, ignoreCase = true)) root else root + path
        }

        /** 用一句短文本试合成，验证地址 / Key / 模型名是否可用（阻塞调用，请在 IO 线程执行）。 */
        fun probe(config: OnlineTtsConfig): Result<String> = runCatching {
            val audio = OnlineTtsEngine(config).synthesize("你好，我是 Vapor。", 0, 1.0f)
            val seconds = if (audio.sampleRate > 0) audio.samples.size.toFloat() / audio.sampleRate else 0f
            "连接成功 · 合成 ${"%.1f".format(java.util.Locale.US, seconds)} 秒音频"
        }

        private fun decodeAudio(bytes: ByteArray): GeneratedAudio {
            if (isRiffWave(bytes)) {
                return runCatching { WavDecoder.decode(bytes) }.getOrElse { GeneratedAudio(pcm16ToFloat(bytes), PCM_SAMPLE_RATE) }
            }
            return GeneratedAudio(pcm16ToFloat(bytes), PCM_SAMPLE_RATE)
        }

        private fun isRiffWave(bytes: ByteArray): Boolean =
            bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
                bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()

        /** 16-bit 小端 PCM → [-1, 1] float 采样。 */
        private fun pcm16ToFloat(bytes: ByteArray): FloatArray {
            val count = bytes.size / 2
            val out = FloatArray(count)
            for (i in 0 until count) {
                val lo = bytes[i * 2].toInt() and 0xFF
                val hi = bytes[i * 2 + 1].toInt()
                val sample = ((hi shl 8) or lo).toShort().toInt()
                out[i] = sample / 32768f
            }
            return out
        }
    }
}