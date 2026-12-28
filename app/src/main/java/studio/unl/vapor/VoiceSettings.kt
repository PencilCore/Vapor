// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.Serializable
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.tts.RemoteTtsConfig
import kotlin.math.round

/**
 * ZONOS3-Mini 的合成调校参数，默认值与官方 generation registry 保持一致。
 * 全部字段直接透传到 Web 运行时的 /v2/generate；旧版设置缺少该对象时按默认值处理。
 */
@Serializable
data class Zonos3Tuning(
    /** 采样温度：0 为贪心解码；默认 0.75，越高越有表现力也越容易飘。 */
    val temperature: Float = 0.75f,
    /** 核采样 top-p：默认 0.69，1 表示不截断。 */
    val topP: Float = 0.69f,
    /** 候选词数 top-k：默认 80，0 表示关闭。 */
    val topK: Int = 80,
    /** 重复惩罚：默认 2.4，1 表示关闭。 */
    val repetitionPenalty: Float = 2.4f,
    /** 随机种子：-1 表示每次随机（不可复现）；0..Int.MAX_VALUE 固定采样结果。 */
    val seed: Int = -1,
    /** 音色贴合度（Speaker CFG）：默认 1.0；大于 1 更贴参考音色，但会启用双路推理、合成变慢。 */
    val speakerCfgScale: Float = 1.0f,
) {
    val isDefault: Boolean
        get() = this == Zonos3Tuning()

    fun normalized(): Zonos3Tuning {
        val temp = clampedRound(temperature, MIN_TEMPERATURE, MAX_TEMPERATURE, DEFAULT_TEMPERATURE)
        val p = clampedRound(topP, MIN_TOP_P, MAX_TOP_P, DEFAULT_TOP_P)
        val k = topK.coerceIn(MIN_TOP_K, MAX_TOP_K)
        val rep = clampedRound(repetitionPenalty, MIN_REPETITION_PENALTY, MAX_REPETITION_PENALTY, DEFAULT_REPETITION_PENALTY)
        val s = if (seed < 0) RANDOM_SEED else seed
        val cfg = clampedRound(speakerCfgScale, MIN_SPEAKER_CFG, MAX_SPEAKER_CFG, DEFAULT_SPEAKER_CFG)
        return if (temp == temperature && p == topP && k == topK && rep == repetitionPenalty && s == seed && cfg == speakerCfgScale) {
            this
        } else {
            copy(temperature = temp, topP = p, topK = k, repetitionPenalty = rep, seed = s, speakerCfgScale = cfg)
        }
    }

    private fun clampedRound(value: Float, min: Float, max: Float, fallback: Float): Float {
        val v = if (value.isFinite()) value.coerceIn(min, max) else fallback
        return round(v * 100f) / 100f
    }

    companion object {
        const val DEFAULT_TEMPERATURE = 0.75f
        const val DEFAULT_TOP_P = 0.69f
        const val DEFAULT_TOP_K = 80
        const val DEFAULT_REPETITION_PENALTY = 2.4f
        const val RANDOM_SEED = -1
        const val DEFAULT_SPEAKER_CFG = 1.0f

        const val MIN_TEMPERATURE = 0f
        const val MAX_TEMPERATURE = 1.5f
        const val MIN_TOP_P = 0f
        const val MAX_TOP_P = 1f
        const val MIN_TOP_K = 0
        const val MAX_TOP_K = 300
        const val MIN_REPETITION_PENALTY = 1f
        const val MAX_REPETITION_PENALTY = 4f
        const val MIN_SPEAKER_CFG = 1f
        const val MAX_SPEAKER_CFG = 2f
    }
}

/**
 * 在线语音（OpenAI 兼容 `/audio/speech`）：服务地址（通常写到 `/v1`）、API Key、模型名与音色名。
 * 只填地址与模型名即可用；Key 与音色名可留空，交给服务端默认值。
 */
@Serializable
data class OnlineTtsConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val voice: String = "",
) {
    fun normalized(): OnlineTtsConfig = copy(
        baseUrl = baseUrl.trim().trimEnd('/'),
        apiKey = apiKey.trim(),
        model = model.trim(),
        voice = voice.trim(),
    )

    fun isConfigured(): Boolean = baseUrl.isNotBlank() && model.isNotBlank()
}

/**
 * 在线收音（OpenAI 兼容 `/audio/transcriptions`）：录音结束后整段上传转写。
 * 只填地址与模型名即可用；语言可留空（交给服务端自动识别）。
 */
@Serializable
data class OnlineAsrConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = "",
    val language: String = "",
) {
    fun normalized(): OnlineAsrConfig = copy(
        baseUrl = baseUrl.trim().trimEnd('/'),
        apiKey = apiKey.trim(),
        model = model.trim(),
        language = language.trim(),
    )

    fun isConfigured(): Boolean = baseUrl.isNotBlank() && model.isNotBlank()
}

/**
 * 语音设置：统一管理「在线 / 离线」两套语音合成（朗读回复）与「在线 / 离线」两套语音输入（收音）。
 * - 离线合成：内置 Kokoro / VITS / ZONOS3-Mini、用户导入模型、Style-Bert-VITS2 远端服务（ttsModelId）；
 * - 在线合成：OpenAI 兼容 /audio/speech（onlineTts）；
 * - 离线收音：本地 Paraformer 流式 + SenseVoice / FireRedASR2 整句模型（asrMode = offline，asrModelId 选整句模型）；
 * - 在线收音：OpenAI 兼容 /audio/transcriptions（onlineAsr）。
 * 旧版设置缺少新字段时使用默认值（默认离线模式；默认 Kokoro 中文女声 zf_001；旧版抹茶 / Melo id 自动回退到 Kokoro）。
 */
@Serializable
data class VoiceSettings(
    val autoReadReplies: Boolean = false,
    /** 朗读时聊天页跟随朗读位置：当前句高亮，列表自动滚到正在读的那一句。 */
    val followReading: Boolean = false,
    val ttsModelId: String = VoiceModels.KOKORO_TTS_ID,
    val ttsSpeakerId: Int = VoiceModels.KOKORO_DEFAULT_SPEAKER,
    val ttsSpeed: Float = 1.0f,
    /** Style-Bert-VITS2 远端服务配置（二次元女声主路线）。 */
    val remoteTts: RemoteTtsConfig = RemoteTtsConfig(),
    /** 自定义热词：语音纠错词表用，每行一个（最多 [MAX_HOTWORDS] 条，按行去重）。 */
    val hotwords: List<String> = emptyList(),
    /** ZONOS3-Mini 合成调校（采样 / 随机种子 / 音色贴合度）。 */
    val zonos3: Zonos3Tuning = Zonos3Tuning(),
    /** 语音合成模式：offline = 离线语音（本地模型 / 导入模型 / 远端）；online = 在线语音接口。 */
    val ttsMode: String = TTS_MODE_OFFLINE,
    /** 语音输入模式：offline = 离线收音（本地识别模型）；online = 在线收音接口。 */
    val asrMode: String = ASR_MODE_OFFLINE,
    /** 离线整句定稿模型：默认 SenseVoice，可选 FireRedASR2（[VoiceModels.ASR_MODELS]）。 */
    val asrModelId: String = VoiceModels.SENSE_ID,
    /** 在线语音（合成）配置。 */
    val onlineTts: OnlineTtsConfig = OnlineTtsConfig(),
    /** 在线收音（识别）配置。 */
    val onlineAsr: OnlineAsrConfig = OnlineAsrConfig(),
) {
    val isOnlineTts: Boolean get() = ttsMode == TTS_MODE_ONLINE
    val isOnlineAsr: Boolean get() = asrMode == ASR_MODE_ONLINE

    fun normalized(): VoiceSettings {
        val speed = if (ttsSpeed.isFinite()) ttsSpeed.coerceIn(MIN_SPEED, MAX_SPEED) else 1.0f
        val rounded = round(speed * 100f) / 100f
        val modelId = when {
            VoiceModels.isBuiltinTtsId(ttsModelId) -> ttsModelId
            VoiceModels.isUserTtsId(ttsModelId) -> ttsModelId
            else -> VoiceModels.KOKORO_TTS_ID
        }
        // Kokoro 只开放 55 种中文女声（sid 3..57），VITS 为 0..186，导入模型上限放宽到 0..255，ZONOS3-Mini 为 0..26。
        val speaker = when {
            modelId == VoiceModels.KOKORO_TTS_ID ->
                ttsSpeakerId.coerceIn(VoiceModels.KOKORO_FEMALE_SIDS.first, VoiceModels.KOKORO_FEMALE_SIDS.last)
            modelId == VoiceModels.ZONOS3_TTS_ID ->
                ttsSpeakerId.coerceIn(0, VoiceModels.ZONOS3_VOICES.lastIndex.coerceAtLeast(0))
            VoiceModels.isUserTtsId(modelId) -> ttsSpeakerId.coerceIn(0, 255)
            else -> ttsSpeakerId.coerceIn(0, 186)
        }
        val remote = remoteTts.normalized()
        val cleanedHotwords = hotwords.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_HOTWORDS)
        val tuning = zonos3.normalized()
        val ttsModeNorm = if (ttsMode == TTS_MODE_ONLINE) TTS_MODE_ONLINE else TTS_MODE_OFFLINE
        val asrModeNorm = if (asrMode == ASR_MODE_ONLINE) ASR_MODE_ONLINE else ASR_MODE_OFFLINE
        val asrModelNorm = VoiceModels.asrById(asrModelId).id
        val onlineTtsNorm = onlineTts.normalized()
        val onlineAsrNorm = onlineAsr.normalized()
        return if (
            rounded == ttsSpeed && speaker == ttsSpeakerId && modelId == ttsModelId &&
            remote == remoteTts && cleanedHotwords == hotwords && tuning == zonos3 &&
            ttsModeNorm == ttsMode && asrModeNorm == asrMode && asrModelNorm == asrModelId &&
            onlineTtsNorm == onlineTts && onlineAsrNorm == onlineAsr
        ) {
            this
        } else {
            copy(
                ttsModelId = modelId,
                ttsSpeakerId = speaker,
                ttsSpeed = rounded,
                remoteTts = remote,
                hotwords = cleanedHotwords,
                zonos3 = tuning,
                ttsMode = ttsModeNorm,
                asrMode = asrModeNorm,
                asrModelId = asrModelNorm,
                onlineTts = onlineTtsNorm,
                onlineAsr = onlineAsrNorm,
            )
        }
    }

    companion object {
        const val TTS_MODE_OFFLINE = "offline"
        const val TTS_MODE_ONLINE = "online"
        const val ASR_MODE_OFFLINE = "offline"
        const val ASR_MODE_ONLINE = "online"
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f
        const val MAX_HOTWORDS = 200

        /** 设置页多行文本框 → 热词列表：按换行拆分、trim、去空、去重、截断到上限。 */
        fun parseHotwords(text: String): List<String> =
            text.split('\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_HOTWORDS)

        fun formatHotwords(hotwords: List<String>): String = hotwords.joinToString("\n")
    }
}