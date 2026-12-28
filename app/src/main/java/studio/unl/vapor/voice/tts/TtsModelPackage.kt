// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.tts

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/**
 * Vapor 用户导入 TTS 模型包的统一元数据（模型根目录下的 model.json）。
 *
 * - 本地可播放的模型：Sherpa-ONNX VITS/Piper（.onnx + tokens.txt + 可选 lexicon.txt / 规则 FST）或 Kokoro（voices.bin）。
 * - Style-Bert-VITS2 / Bert-VITS2 权重（.safetensors + config.json + style_vectors.npy）只作为模型包清单保存，
 *   实际推理在 PC / 服务端由 AGPL 服务完成（见 [RemoteTtsConfig]）。
 */
@Serializable
data class TtsModelPackage(
    val id: String,
    val name: String,
    val engine: String = ENGINE_CUSTOM,
    val format: String = FORMAT_UNKNOWN,
    val languages: List<String> = emptyList(),
    val mixedLanguage: Boolean = false,
    val speakers: List<TtsSpeaker> = emptyList(),
    val sampleRate: Int = 0,
    val license: String = "",
    val sourceUrl: String = "",
    val author: String = "",
    val notes: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    /** 以下为模型目录内的相对文件名；留空时由导入器自动探测。 */
    val modelFile: String = "",
    val tokensFile: String = "tokens.txt",
    val lexiconFile: String = "lexicon.txt",
    val dictDir: String = "",
    val ruleFsts: List<String> = emptyList(),
    val speakerCount: Int = 0,
) {
    val supportedLanguages: Set<String> get() = languages.map { it.trim().lowercase() }.toSet()

    fun speakerNames(): List<String> = speakers.map { it.name.ifBlank { "Speaker ${it.id}" } }

    /** 是否能在手机端由 sherpa-onnx 直接推理（需要 ONNX 权重与 tokens.txt）。 */
    fun isLocallyPlayable(): Boolean = engine != ENGINE_STYLE_BERT_VITS2 && engine != ENGINE_BERT_VITS2

    companion object {
        const val ENGINE_STYLE_BERT_VITS2 = "style-bert-vits2"
        const val ENGINE_BERT_VITS2 = "bert-vits2"
        const val ENGINE_PIPER = "piper"
        const val ENGINE_SHERPA_VITS = "sherpa-vits"
        const val ENGINE_SHERPA_KOKORO = "sherpa-kokoro"
        const val ENGINE_CUSTOM = "custom"

        const val FORMAT_SAFETENSORS = "safetensors"
        const val FORMAT_PTH = "pth"
        const val FORMAT_ONNX = "onnx"
        const val FORMAT_MNN = "mnn"
        const val FORMAT_DIR = "directory"
        const val FORMAT_UNKNOWN = "unknown"

        const val MANIFEST_NAME = "model.json"
        const val INDEX_NAME = "index.json"
        const val LICENSE_NAME = "LICENSE.txt"

        const val REMOTE_TTS_ID = "remote-style-bert-vits2"
        const val USER_TTS_PREFIX = "user-tts-"

        val JSON: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun parse(file: File): TtsModelPackage? = runCatching {
            JSON.decodeFromString(serializer(), file.readText(Charsets.UTF_8))
        }.getOrNull()

        /** 把任意名称转成只含小写字母、数字、连字符的安全 id。 */
        fun safeId(raw: String): String {
            val cleaned = raw.trim().lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\-_]+"), "-")
                .trim('-')
                .take(48)
            return cleaned.ifBlank { "model-" + System.currentTimeMillis().toString(36) }
        }

        fun normalizedLanguage(raw: String): String = when (raw.trim().uppercase(Locale.ROOT)) {
            "ZH", "ZH-CN", "CN", "CHINESE", "中文" -> "zh"
            "EN", "EN-US", "ENGLISH", "英文" -> "en"
            "JA", "JP", "JA-JP", "JAPANESE", "日文" -> "ja"
            else -> raw.trim().lowercase(Locale.ROOT)
        }
    }
}

@Serializable
data class TtsSpeaker(
    val id: Int,
    val name: String = "",
    val gender: String = "",
    val style: String = "",
)

/** 导入校验结果。[warnings] 不阻断导入，但会在 UI 中展示给用户。 */
data class TtsImportValidation(
    val valid: Boolean,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/** 本地模型索引中的一条记录。[relativeDir] 是用户模型根目录下的相对目录名。 */
@Serializable
data class ImportedTtsModel(
    val packageInfo: TtsModelPackage,
    val relativeDir: String,
    val importedAtMs: Long,
    val sizeBytes: Long,
) {
    val modelId: String get() = relativeDir
    val title: String get() = packageInfo.name.ifBlank { packageInfo.id }
}

@Serializable
data class TtsModelIndex(
    val version: Int = 1,
    val models: List<ImportedTtsModel> = emptyList(),
)

/** 远端 TTS Provider 配置；放在 VoiceSettings 中持久化。 */
@Serializable
data class RemoteTtsConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val modelName: String = "",
    val modelId: Int = 0,
    val speakerName: String = "",
    val speakerId: Int = 0,
    val style: String = "",
    val styleWeight: Float = 1.0f,
    /** ZH / EN / JP / AUTO：AUTO 按文本自动判断语种。 */
    val language: String = "AUTO",
    val lengthScale: Float = 1.0f,
) {
    fun normalized(): RemoteTtsConfig {
        val url = baseUrl.trim().trimEnd('/')
        return copy(
            baseUrl = url,
            modelName = modelName.trim(),
            speakerName = speakerName.trim(),
            style = style.trim(),
            language = language.trim().uppercase(Locale.ROOT).ifBlank { "AUTO" },
            styleWeight = if (styleWeight.isFinite()) styleWeight.coerceIn(0f, 5f) else 1.0f,
            lengthScale = if (lengthScale.isFinite()) lengthScale.coerceIn(0.5f, 2.5f) else 1.0f,
        )
    }

    fun isConfigured(): Boolean = enabled && (
        baseUrl.startsWith("http://", ignoreCase = true) ||
            baseUrl.startsWith("https://", ignoreCase = true)
        )

    /** 按文本判断 Style-Bert-VITS2 的 language 参数（JP / ZH / EN）。 */
    fun resolveLanguage(text: String): String {
        val lang = language.trim().uppercase(Locale.ROOT)
        if (lang != "AUTO" && lang.isNotBlank()) {
            return when (lang) {
                "JA", "JP" -> "JP"
                "ZH", "CN" -> "ZH"
                "EN" -> "EN"
                else -> lang
            }
        }
        val hasKana = text.any { it in '\u3040'..'\u30FF' }
        if (hasKana) return "JP"
        val hasCjk = text.any { it in '\u4E00'..'\u9FFF' }
        if (hasCjk) return "ZH"
        return "EN"
    }
}