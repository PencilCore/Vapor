// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import kotlin.math.sqrt

/**
 * 录音前处理：去直流 + 自动增益（AGC）。
 *
 * 手机近讲 / 远讲音量差异很大，轻声说话送进识别模型时接近噪声底，容易被吞字。
 * 这里逐窗把 RMS 拉到目标值附近，增益变化做平滑，并且近似静音时保持当前增益，
 * 避免把底噪一起放大导致 VAD 误触发。
 */
internal class MicAgc(
    private val targetRms: Float = 0.09f,
    private val minGain: Float = 0.7f,
    private val maxGain: Float = 3.2f,
) {
    private var gain = 1f
    private var dc = 0f

    /** 原地处理一段 [-1, 1] 的 float 采样（可只处理前 [count] 个）。 */
    fun process(samples: FloatArray, count: Int = samples.size) {
        if (count <= 0) return
        var mean = 0f
        for (i in 0 until count) mean += samples[i]
        mean /= count
        // 直流偏置缓慢跟随：吸收手机麦克风的固定偏移，又不会吃掉低频语音。
        dc += (mean - dc) * 0.05f
        var energy = 0f
        for (i in 0 until count) {
            val v = samples[i] - dc
            samples[i] = v
            energy += v * v
        }
        val rms = sqrt(energy / count)
        val desired = if (rms < QUIET_RMS) gain else (targetRms / rms).coerceIn(minGain, maxGain)
        gain += (desired - gain) * 0.2f
        if (gain < 0.995f || gain > 1.005f) {
            for (i in 0 until count) {
                val v = samples[i] * gain
                samples[i] = if (v > 1f) 1f else if (v < -1f) -1f else v
            }
        }
    }

    private companion object {
        /** 低于这个 RMS 视为近似静音，不再继续加增益。 */
        const val QUIET_RMS = 0.003f
    }
}

/**
 * 裁掉首尾的近似静音：按 20ms 帧算 RMS，定位第一帧和最后一帧有声内容，两端各留 0.25 秒余量。
 * 中间的停顿保持不动，避免影响语义；没有任何语音时原样返回。
 */
internal fun trimSilence(samples: FloatArray, sampleRate: Int): FloatArray {
    if (samples.size < sampleRate / 10) return samples
    val frame = maxOf(1, sampleRate / 50)
    val frameCount = (samples.size + frame - 1) / frame
    val frameRms = FloatArray(frameCount)
    for (f in 0 until frameCount) {
        val start = f * frame
        val end = minOf(start + frame, samples.size)
        var sum = 0f
        for (j in start until end) sum += samples[j] * samples[j]
        frameRms[f] = sqrt(sum / (end - start))
    }
    // 自适应底噪门限：AGC 会把底噪一起抬高，固定 0.004 在长静音里裁不掉任何一帧（22s 静音整段送进整句模型）。
    // 取帧 RMS 的 20% 分位当底噪；没有语音时所有帧都低于门限，按原样返回。
    val sorted = frameRms.copyOf()
    sorted.sort()
    val noiseFloor = sorted[(frameCount * 0.2f).toInt().coerceIn(0, frameCount - 1)]
    val threshold = maxOf(SPEECH_RMS, noiseFloor * 2.2f)
    var first = -1
    var last = -1
    for (f in 0 until frameCount) {
        if (frameRms[f] >= threshold) {
            val start = f * frame
            if (first < 0) first = start
            last = minOf(start + frame, samples.size)
        }
    }
    if (first < 0) return samples
    val pad = sampleRate / 4
    val from = (first - pad).coerceAtLeast(0)
    val to = (last + pad).coerceAtMost(samples.size)
    return if (from == 0 && to == samples.size) samples else samples.copyOfRange(from, to)
}

/**
 * 清理离线整句模型输出里的多余空格：FireRedASR2 的 BPE 词表会在中文与英文之间、英文子词之间插空格，
 * 出现「你好 WORLD」「ALWAYS ISE」这类观感问题；这里只收掉中文旁边与标点旁的空格，英文单词间保留。
 */
internal fun cleanOfflineResult(text: String, modelId: String): String {
    // FireRedASR2-CTC 在静音/噪音上会吐出 <sil>、<blank>、<unk> 这类特殊 token，必须当成空结果，
    // 否则整句定稿会拿着「<sil>」去调用模型。
    var out = text.replace(Regex("<[^<>]{1,16}>"), " ").trim()
    if (out.isEmpty()) return ""
    if (out.lowercase().replace(" ", "") in SPECIAL_TOKEN_WORDS) return ""
    if (modelId != VoiceModels.ASR_ID) return out
    // 中文字符之间的空格直接去掉
    out = out.replace(Regex("(?<=[\\u4e00-\\u9fff])\\s+(?=[\\u4e00-\\u9fff])"), "")
    // 标点前的空格去掉；标点后的空格也去掉（中文标点场景）
    out = out.replace(Regex("\\s+([，。！？；：、）】》])"), "$1")
    out = out.replace(Regex("([，。！？；：、（【《])\\s+"), "$1")
    // 英文子词之间被拆开发出的零星空格：仅当两侧都是大写字母且片段很短时合并（如 ALWAYS ISE）
    out = out.replace(Regex("(?<=[A-Z])\\s+(?=[A-Z]{1,4}\\b)"), "")
    // 多空格压成一个
    out = out.replace(Regex("[ \\t]{2,}"), " ")
    return out.trim()
}

private val SPECIAL_TOKEN_WORDS = setOf("sil", "blank", "unk", "pad", "s", "/s", "nospeech", "nospeechprobability")

private const val SPEECH_RMS = 0.004f

/**
 * 抑制识别模型偶发的复读：连续重复三次以上的短片段只保留一次，
 * 连续重复的整句也只保留一次。正常的叠词（如「看看」「试试」）不受影响。
 */
internal fun collapseRepeats(text: String): String {
    if (text.length < 6) return text
    val source = collapseImmediateDouble(text)
    val sentences = ArrayList<String>()
    val buffer = StringBuilder()
    for (ch in source) {
        buffer.append(ch)
        if (ch in SENTENCE_END) {
            sentences.add(buffer.toString())
            buffer.setLength(0)
        }
    }
    if (buffer.isNotBlank()) sentences.add(buffer.toString())
    val deduped = ArrayList<String>(sentences.size)
    for (sentence in sentences) {
        if (deduped.isNotEmpty() && sentenceKey(deduped.last()) == sentenceKey(sentence)) continue
        deduped.add(sentence)
    }
    val joined = deduped.joinToString("")
    return collapseRepeatedChunk(joined)
}

/**
 * 整句原样重复两次（「是不是已经收藏了」×2）只保留一次。
 * 只处理长度 ≥8 且首尾两半完全相同的串，避免误伤正常叠词（好的好的 / 看看）。
 */
private fun collapseImmediateDouble(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length < 8) return text
    val half = trimmed.length / 2
    val left = trimmed.substring(0, half)
    // 偶数长度是「AB」两遍；奇数长度是「A我A」——口语里第二遍常带个「我」，如「是不是已经收藏了 我 是不是已经收藏了」。
    val right = when {
        trimmed.length % 2 == 0 -> trimmed.substring(half)
        trimmed.length >= 9 -> trimmed.substring(half + 1)
        else -> return text
    }
    if (left.trim().length < 4 || left != right) return text
    return left.trimEnd { it in SENTENCE_END || it.isWhitespace() }
}

/** 比较整句复读时忽略末尾标点和空白：「打开星图，」和末尾的「打开星图」视为同一句。 */
private fun sentenceKey(sentence: String): String =
    sentence.trim().trimEnd { it in SENTENCE_END || it.isWhitespace() }

private val SENTENCE_END = setOf('。', '！', '？', '；', '，', '!', '?', ';', ',', '…', '\n')

/** 找连续重复 ≥3 次的最短片段（长度 2..12），压成一次。 */
private fun collapseRepeatedChunk(text: String): String {
    if (text.length < 6) return text
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        var matched = 0
        var repeatCount = 1
        for (len in 2..12) {
            if (i + len * 3 > text.length) break
            val unit = text.substring(i, i + len)
            if (unit.isBlank()) continue
            var count = 1
            var cursor = i + len
            while (cursor + len <= text.length && text.regionMatches(cursor, unit, 0, len)) {
                count++
                cursor += len
            }
            if (count >= 3 && count > repeatCount) {
                repeatCount = count
                matched = len
            }
        }
        if (matched > 0) {
            out.append(text, i, i + matched)
            i += matched * repeatCount
        } else {
            out.append(text[i])
            i++
        }
    }
    return out.toString()
}