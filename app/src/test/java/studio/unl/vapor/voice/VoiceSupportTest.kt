// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.VoiceSettings

class VoiceSupportTest {
    @Test
    fun sha256MatchesKnownVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc".toByteArray()),
        )
        val temp = File.createTempFile("vapor-hash-", ".bin")
        try {
            temp.writeBytes("abc".toByteArray())
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sha256Hex(temp))
        } finally {
            temp.delete()
        }
    }

    @Test
    fun appendRecognizedTextHandlesSpacing() {
        assertEquals("你好", appendRecognizedText("", " 你好 "))
        assertEquals("hello world", appendRecognizedText("hello", "world"))
        assertEquals("你好世界", appendRecognizedText("你好", "世界"))
        assertEquals("hello world", appendRecognizedText("hello ", "world"))
        assertEquals("hello", appendRecognizedText("hello", "   "))
    }

    @Test
    fun sampleBufferGrowsAndTrims() {
        val buffer = SampleBuffer(initialCapacity = 4)
        buffer.add(floatArrayOf(1f, 2f, 3f))
        buffer.add(floatArrayOf(4f, 5f, 6f, 7f))
        assertEquals(7, buffer.size)
        assertTrue(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f).contentEquals(buffer.toFloatArray()))
        buffer.add(floatArrayOf(9f, 9f, 9f, 9f), 2)
        assertEquals(9, buffer.size)
        assertEquals(9f, buffer.toFloatArray()[8])
        buffer.clear()
        assertEquals(0, buffer.size)
        assertEquals(0, buffer.toFloatArray().size)
    }

    @Test
    fun agcRaisesQuietSpeechAndClipsPeaks() {
        val agc = MicAgc()
        // 轻声说话（RMS 约 0.02）应被抬高，且不超出 [-1, 1]。
        val quiet = FloatArray(512) { if (it % 2 == 0) 0.02f else -0.02f }
        repeat(20) { agc.process(quiet) }
        val rms = kotlin.math.sqrt(quiet.sumOf { (it * it).toDouble() }.toFloat() / quiet.size)
        assertTrue("quiet speech should be boosted, rms=$rms", rms > 0.04f)
        assertTrue(quiet.all { it >= -1f && it <= 1f })

        val loud = FloatArray(512) { if (it % 2 == 0) 0.9f else -0.9f }
        repeat(20) { agc.process(loud) }
        assertTrue(loud.all { it >= -1f && it <= 1f })
    }

    @Test
    fun agcLeavesSilenceAlone() {
        val agc = MicAgc()
        val silence = FloatArray(512) { 0.0001f }
        repeat(10) { agc.process(silence) }
        assertTrue(silence.all { kotlin.math.abs(it) < 0.01f })
    }

    @Test
    fun trimSilenceKeepsSpeechOnly() {
        val rate = 16000
        val speech = FloatArray(rate) { (0.2 * kotlin.math.sin(it * 0.05)).toFloat() }
        val silence = FloatArray(rate / 2)
        val samples = silence + speech + silence
        val trimmed = trimSilence(samples, rate)
        assertTrue("should drop edges: ${trimmed.size}", trimmed.size < samples.size)
        assertTrue("should keep speech: ${trimmed.size}", trimmed.size >= speech.size)
        assertTrue(trimSilence(FloatArray(rate), rate).size == rate)
    }

    @Test
    fun trimSilenceDropsAgcRaisedNoiseFloor() {
        val rate = 16000
        // AGC 会把底噪一起抬高：底噪帧 RMS≈0.01 时，固定 0.004 门限会认为整段都是人声。
        val noise = FloatArray(rate * 2) { (0.01 * kotlin.math.sin(it * 1.7)).toFloat() }
        val speech = FloatArray(rate / 2) { (0.08 * kotlin.math.sin(it * 0.05)).toFloat() }
        val samples = noise + speech + noise
        val trimmed = trimSilence(samples, rate)
        assertTrue("noise floor should be trimmed: ${trimmed.size}", trimmed.size < samples.size)
        assertTrue("speech should be kept: ${trimmed.size}", trimmed.size >= speech.size)
    }

    @Test
    fun collapseRepeatsDropsRepeatedFragments() {
        assertEquals("今天天气不错。", collapseRepeats("今天天气不错。今天天气不错。今天天气不错。"))
        assertEquals("好的", collapseRepeats("好的好的好的"))
        // 最后一句没有结尾标点也要能识别为同一句复读
        assertEquals("打开星图，", collapseRepeats("打开星图，打开星图，打开星图"))
        assertEquals("今天天气不错。", collapseRepeats("今天天气不错。今天天气不错。今天天气不错"))
        // 正常叠词不该被改写
        assertEquals("看看试试", collapseRepeats("看看试试"))
        assertEquals("嗯嗯", collapseRepeats("嗯嗯"))
        // 整句原样重复两次（FireRedASR2 偶发）只保留一次
        assertEquals("是不是已经收藏了", collapseRepeats("是不是已经收藏了我是不是已经收藏了"))
        assertEquals("打开星图", collapseRepeats("打开星图，打开星图，"))
        assertEquals("好的好的", collapseRepeats("好的好的"))
    }

    @Test
    fun modelCatalogIsCompleteAndWellFormed() {
        assertEquals(7, VoiceModels.ALL.size)
        assertEquals(
            listOf(
                VoiceModels.STREAM_ID,
                VoiceModels.SENSE_ID,
                VoiceModels.ASR_ID,
                VoiceModels.TTS_ID,
                VoiceModels.KOKORO_TTS_ID,
                VoiceModels.ZONOS3_TTS_ID,
                VoiceModels.KWS_ID,
            ),
            VoiceModels.ALL.map { it.id },
        )
        assertEquals(
            listOf(VoiceModels.SENSE_ID, VoiceModels.ASR_ID),
            VoiceModels.ASR_MODELS.map { it.id },
        )
        assertEquals(VoiceModels.SENSE_ID, VoiceModels.asrById(null).id)
        assertEquals(VoiceModels.SENSE_ID, VoiceModels.asrById("unknown").id)
        assertEquals(VoiceModels.ASR_ID, VoiceModels.asrById(VoiceModels.ASR_ID).id)
        assertEquals(
            listOf(VoiceModels.KOKORO_TTS_ID, VoiceModels.TTS_ID, VoiceModels.ZONOS3_TTS_ID),
            VoiceModels.TTS_MODELS.map { it.id },
        )
        assertEquals(VoiceModels.KOKORO_TTS_ID, VoiceModels.ttsById(null).id)
        assertEquals(VoiceModels.KOKORO_TTS_ID, VoiceModels.ttsById("unknown").id)
        // 已下线的抹茶 / Melo id 自动回退到 Kokoro
        assertEquals(VoiceModels.KOKORO_TTS_ID, VoiceModels.ttsById("tts-matcha-baker").id)
        assertEquals(VoiceModels.KOKORO_TTS_ID, VoiceModels.ttsById("tts-melo-zh-en").id)
        assertEquals(VoiceModels.TTS_ID, VoiceModels.ttsById(VoiceModels.TTS_ID).id)
        val kokoro = VoiceModels.KOKORO
        assertTrue("Kokoro 需要自带中英双语词典目录", kokoro.requiredFiles.any { it.startsWith("dict/") })
        assertTrue("Kokoro 模型应为 model.onnx", kokoro.files.any { it.name == "model.onnx" })
        assertTrue("Kokoro 需要英文 lexicon", kokoro.files.any { it.name == "lexicon-us-en.txt" })
        assertTrue("Kokoro 需要音色表 voices.bin", kokoro.files.any { it.name == "voices.bin" })
        val hex = Regex("^[0-9a-f]{64}$")
        VoiceModels.ALL.forEach { spec ->
            assertTrue("${spec.id} files empty", spec.files.isNotEmpty())
            assertTrue("${spec.id} required empty", spec.requiredFiles.isNotEmpty())
            assertTrue("${spec.id} approxBytes", spec.approxBytes > 0L)
            spec.requiredFiles.forEach { name ->
                assertTrue("${spec.id} missing required file $name", spec.files.any { it.name == name })
            }
            spec.files.forEach { file ->
                assertTrue("${spec.id}/${file.name} sha256 bad", hex.matches(file.sha256))
                assertTrue("${spec.id}/${file.name} size", file.sizeBytes > 0L)
                assertTrue("${spec.id}/${file.name} urls", file.urls.isNotEmpty())
                file.urls.forEach { url -> assertTrue("bad url $url", url.startsWith("https://")) }
            }
            assertEquals(spec.files.sumOf { it.sizeBytes }, spec.approxBytes)
        }
    }

    @Test
    fun ttsLatinReadsEnglishWithChinesePhonetics() {
        assertEquals("你好 维珀，打开 诶批艾 和 歪凡。", TtsLatin.readable("你好 Vapor，打开 API 和 Wi-Fi。"))
        assertEquals("用 安卓 的 科特林 写 杰森，欧克！", TtsLatin.readable("用 Android 的 Kotlin 写 JSON，ok！"))
        assertEquals("维珀", TtsLatin.readable("vapor"))
        // 中文、数字与标点原样保留
        assertEquals("你好，世界123！", TtsLatin.readable("你好，世界123！"))
        // 不带点的缩写按字母读，带点的先去点再按字母读
        assertEquals("艾克斯歪贼", TtsLatin.readable("xyz"))
        assertEquals("优艾斯诶", TtsLatin.readable("U.S.A."))
        // 连字符 / 撇号拆开后逐段处理
        assertEquals("康剖兹", TtsLatin.readable("Compose"))
        assertTrue(TtsLatin.readable("State-of-the-art don't panic").none { it in 'a'..'z' || it in 'A'..'Z' })
        // 超长词截断，避免一次合成过长
        val long = TtsLatin.readable("a".repeat(40))
        assertEquals("诶".repeat(20), long)
    }

    @Test
    fun voiceSettingsNormalizesTtsEngineAndSpeed() {
        val defaults = VoiceSettings().normalized()
        assertEquals(VoiceModels.KOKORO_TTS_ID, defaults.ttsModelId)
        assertEquals(VoiceModels.KOKORO_DEFAULT_SPEAKER, defaults.ttsSpeakerId)
        assertEquals(1.0f, defaults.ttsSpeed, 0.0001f)
        assertEquals(
            VoiceModels.TTS_ID,
            VoiceSettings(ttsModelId = VoiceModels.TTS_ID).normalized().ttsModelId,
        )
        // 旧版保存的抹茶 / Melo id 与未知 id 都回退到默认 Kokoro
        assertEquals(
            VoiceModels.KOKORO_TTS_ID,
            VoiceSettings(ttsModelId = "tts-matcha-baker").normalized().ttsModelId,
        )
        assertEquals(
            VoiceModels.KOKORO_TTS_ID,
            VoiceSettings(ttsModelId = "tts-melo-zh-en").normalized().ttsModelId,
        )
        val fallback = VoiceSettings(ttsModelId = "tts-removed", ttsSpeakerId = -3, ttsSpeed = 9f).normalized()
        assertEquals(VoiceModels.KOKORO_TTS_ID, fallback.ttsModelId)
        assertEquals(VoiceModels.KOKORO_FEMALE_SIDS.first, fallback.ttsSpeakerId)
        assertEquals(VoiceSettings.MAX_SPEED, fallback.ttsSpeed, 0.0001f)
        // Kokoro 音色只允许 3..57，超出会夹到边界
        assertEquals(
            VoiceModels.KOKORO_FEMALE_SIDS.last,
            VoiceSettings(ttsSpeakerId = 999).normalized().ttsSpeakerId,
        )
        assertEquals(
            186,
            VoiceSettings(ttsModelId = VoiceModels.TTS_ID, ttsSpeakerId = 999).normalized().ttsSpeakerId,
        )
    }
}