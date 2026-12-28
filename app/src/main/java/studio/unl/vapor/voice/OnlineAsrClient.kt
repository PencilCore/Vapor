// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import studio.unl.vapor.OnlineAsrConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 在线收音（OpenAI 兼容 `POST {baseUrl}/audio/transcriptions`）。
 *
 * 录音期间只采集 16kHz / 单声道 PCM，结束后把整段采样封成 WAV（16-bit 小端）以 multipart 上传，
 * 解析响应里的 `{"text":"..."}`。所有方法都是阻塞调用，请在 IO 线程执行。
 */
object OnlineAsrClient {
    const val TRANSCRIPTIONS_PATH = "/audio/transcriptions"
    /** 录音采样率：与离线引擎一致，16kHz 单声道。 */
    const val SAMPLE_RATE = 16000

    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    private val WAV_MEDIA_TYPE = "audio/wav".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** 拼出接口地址：baseUrl 通常写到 `/v1`；已经写到接口路径时不重复拼接。 */
    fun endpoint(baseUrl: String): String? {
        val root = baseUrl.trim().trimEnd('/')
        if (!root.startsWith("http://", true) && !root.startsWith("https://", true)) return null
        return if (root.endsWith(TRANSCRIPTIONS_PATH, ignoreCase = true)) root else root + TRANSCRIPTIONS_PATH
    }

    /** 把 [-1, 1] float 采样封成 WAV（PCM 16-bit 小端单声道）。 */
    fun encodeWav(samples: FloatArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val pcmBytes = samples.size * 2
        val out = ByteArrayOutputStream(44 + pcmBytes)
        fun ascii(s: String) { out.write(s.toByteArray(Charsets.US_ASCII)) }
        fun intLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }
        fun shortLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        ascii("RIFF")
        intLe(36 + pcmBytes)
        ascii("WAVE")
        ascii("fmt ")
        intLe(16)
        shortLe(1) // PCM
        shortLe(1) // 单声道
        intLe(sampleRate)
        intLe(sampleRate * 2) // 字节率
        shortLe(2) // 块对齐
        shortLe(16) // 位深
        ascii("data")
        intLe(pcmBytes)
        for (s in samples) {
            val v = (s.coerceIn(-1f, 1f) * 32767f).toInt()
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        return out.toByteArray()
    }

    /** 上传整段录音做转写；返回识别文本（可能为空字符串）。失败抛 [IOException]。 */
    fun transcribe(samples: FloatArray, sampleRate: Int, config: OnlineAsrConfig): String {
        val normalized = config.normalized()
        if (!normalized.isConfigured()) throw IOException("在线收音服务地址或模型名未配置")
        val url = endpoint(normalized.baseUrl)
            ?: throw IOException("服务地址格式不正确：${normalized.baseUrl}")
        val wav = encodeWav(samples, sampleRate)
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", normalized.model)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody(WAV_MEDIA_TYPE))
            .addFormDataPart("response_format", "json")
            .apply {
                if (normalized.language.isNotBlank()) addFormDataPart("language", normalized.language)
            }
            .build()
        val builder = Request.Builder().url(url).post(multipart)
        if (normalized.apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${normalized.apiKey}")
        client.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("在线收音返回 ${response.code}${if (raw.isNotBlank()) "：${raw.take(200)}" else ""}")
            }
            val parsed = runCatching {
                JSON.parseToJsonElement(raw).jsonObject["text"]?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            return (parsed ?: raw).trim()
        }
    }

    /** 用 0.4 秒静音试连一次，验证地址 / Key / 模型名与接口路径是否可用（阻塞调用，请在 IO 线程执行）。 */
    fun probe(config: OnlineAsrConfig): Result<String> = runCatching {
        transcribe(FloatArray(SAMPLE_RATE * 2 / 5), SAMPLE_RATE, config)
        "连接成功 · 服务可用"
    }
}