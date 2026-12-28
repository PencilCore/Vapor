// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.tts

import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.pencilcore.vapor.core.privacy.EndpointPolicy
import studio.unl.vapor.voice.TtsEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 远端二次元语音合成 Provider：对接 Style-Bert-VITS2 官方 FastAPI 服务（`server_fastapi.py`，AGPL-3.0）。
 *
 * 优先 `POST {baseUrl}/voice`（JSON body：text / model_name / speaker_name / style / language / length …）：
 * 朗读文本不进 URL，不会留在服务端和代理的访问日志里。老版本服务（参数只认 query）对 JSON body 返回 4xx 时
 * 自动退回 `GET {baseUrl}/voice?text=...`，保持兼容。服务端返回 audio/wav（JP/HUGE 模型推理较慢，
 * 读超时放宽到 120 秒），在手机端解码成 float 采样交给现有 AudioTrack 播放。
 */
class RemoteTtsEngine(config: RemoteTtsConfig) : TtsEngine {
    private val config: RemoteTtsConfig = config.normalized()
    private val activeCall = AtomicReference<okhttp3.Call?>(null)

    override fun speakerCount(): Int = 1

    override fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio {
        if (!config.isConfigured()) throw IOException("Style-Bert-VITS2 服务地址未配置或未启用")
        if (!EndpointPolicy.isPlainHttpAllowed(config.baseUrl)) {
            throw IOException(EndpointPolicy.rejectionMessage(EndpointPolicy.hostOf(config.baseUrl) ?: "远程地址"))
        }
        val endpoint = (config.baseUrl + "/voice").toHttpUrlOrNull()
            ?: throw IOException("服务地址格式不正确：${config.baseUrl}")
        val language = config.resolveLanguage(text)
        val length = (config.lengthScale / speed.coerceIn(0.5f, 2.0f)).coerceIn(0.3f, 4.0f)
        val params = buildList {
            add("text" to text)
            if (config.modelName.isNotBlank()) add("model_name" to config.modelName)
            if (config.modelId > 0) add("model_id" to config.modelId.toString())
            if (config.speakerName.isNotBlank()) add("speaker_name" to config.speakerName)
            if (config.speakerId > 0) add("speaker_id" to config.speakerId.toString())
            if (config.style.isNotBlank()) {
                add("style" to config.style)
                add("style_weight" to config.styleWeight.toString())
            }
            add("language" to language)
            add("length" to "%.3f".format(java.util.Locale.US, length))
            add("encoding" to "utf-8")
        }
        val jsonBody = buildJsonObject { params.forEach { (key, value) -> put(key, value) } }.toString()
        // 优先 POST JSON body：朗读文本不进 URL。
        val postCall = client.newCall(
            Request.Builder()
                .url(endpoint)
                .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build(),
        )
        activeCall.set(postCall)
        try {
            postCall.execute().use { response ->
                // 老版本服务（参数只认 query）会拒绝 JSON body：退回 GET，保持可用。
                if (response.code in LEGACY_GET_FALLBACK_CODES) {
                    runCatching { response.body?.close() }
                    return synthesizeLegacyGet(endpoint, params)
                }
                return readAudioResponse(response)
            }
        } finally {
            activeCall.compareAndSet(postCall, null)
        }
    }

    private fun synthesizeLegacyGet(endpoint: HttpUrl, params: List<Pair<String, String>>): GeneratedAudio {
        val url = endpoint.newBuilder().apply { params.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
        val call = client.newCall(Request.Builder().url(url).get().build())
        activeCall.set(call)
        try {
            call.execute().use { response -> return readAudioResponse(response) }
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun readAudioResponse(response: okhttp3.Response): GeneratedAudio {
        val body = response.body
        if (!response.isSuccessful) {
            val detail = runCatching { body?.string().orEmpty().take(200) }.getOrDefault("")
            throw IOException("Style-Bert-VITS2 服务返回 ${response.code}${if (detail.isNotBlank()) "：$detail" else ""}")
        }
        val bytes = body?.bytes() ?: throw IOException("服务没有返回音频数据")
        if (bytes.isEmpty()) throw IOException("服务返回了空音频")
        return WavDecoder.decode(bytes)
    }

    /** 停止朗读时取消正在进行的 HTTP 请求，避免旧句子在后台占着服务端 CPU。 */
    override fun cancel() {
        activeCall.getAndSet(null)?.cancel()
    }

    override fun release() {
        cancel()
    }

    companion object {
        /** 老版本 Style-Bert-VITS2 不认 JSON body 时返回的状态码：退回 GET 查询参数。 */
        private val LEGACY_GET_FALLBACK_CODES = setOf(400, 404, 405, 415, 422)

        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        private val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        data class ProbeResult(
            val ok: Boolean,
            val message: String,
            val models: List<String> = emptyList(),
            val speakers: List<String> = emptyList(),
            val styles: List<String> = emptyList(),
        )

        /**
         * 探测服务：请求 `GET {baseUrl}/models/info`，解析模型、音色与风格列表。
         * 这是阻塞调用，请在 IO 线程执行。
         */
        fun probe(baseUrl: String): ProbeResult {
            val root = baseUrl.trim().trimEnd('/')
            if (!root.startsWith("http://", true) && !root.startsWith("https://", true)) {
                return ProbeResult(false, "服务地址需要以 http:// 或 https:// 开头")
            }
            if (!EndpointPolicy.isPlainHttpAllowed(root)) {
                return ProbeResult(false, EndpointPolicy.rejectionMessage(EndpointPolicy.hostOf(root) ?: "远程地址"))
            }
            val endpoint = (root + "/models/info").toHttpUrlOrNull()
                ?: return ProbeResult(false, "服务地址格式不正确")
            val call = client.newCall(Request.Builder().url(endpoint).get().build())
            return try {
                call.execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return ProbeResult(false, "服务返回 ${response.code}${if (text.isNotBlank()) "：${text.take(160)}" else ""}")
                    }
                    parseModelsInfo(text)
                }
            } catch (e: Exception) {
                ProbeResult(false, "连接失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

        private fun parseModelsInfo(text: String): ProbeResult {
            val root = runCatching { JSON.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: return ProbeResult(true, "服务已连通（/models/info 返回的不是 JSON，可直接试听确认）")
            val models = root.keys.toList()
            val speakers = LinkedHashSet<String>()
            val styles = LinkedHashSet<String>()
            root.values.forEach { entry ->
                val obj = runCatching { entry.jsonObject }.getOrNull() ?: return@forEach
                val id2spk = obj["id2spk"] as? JsonObject
                if (id2spk != null) {
                    id2spk.entries.sortedBy { it.key.toIntOrNull() ?: Int.MAX_VALUE }
                        .forEach { speakers.add(it.value.jsonPrimitive.contentOrNull.orEmpty()) }
                } else {
                    (obj["spk2id"] as? JsonObject)?.keys?.forEach { speakers.add(it) }
                }
                val style2id = obj["style2id"] as? JsonObject
                style2id?.keys?.forEach { styles.add(it) }
            }
            val summary = buildString {
                append("连接成功")
                append(" · ${models.size} 个模型")
                if (models.isNotEmpty()) append("（${models.take(4).joinToString("、")}${if (models.size > 4) "…" else ""}）")
                if (speakers.isNotEmpty()) append(" · ${speakers.size} 个音色")
                if (styles.isNotEmpty()) append(" · ${styles.size} 种风格")
            }
            return ProbeResult(true, summary, models, speakers.toList(), styles.toList())
        }

        fun supportsModelInfo(root: JsonObject): Boolean = root.containsKey("models")
    }
}