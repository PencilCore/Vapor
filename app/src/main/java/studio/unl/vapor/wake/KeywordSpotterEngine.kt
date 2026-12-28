// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.wake

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/**
 * 离线关键词检测（sherpa-onnx KeywordSpotter）：
 * 16kHz 单声道 float 采样流式喂入，命中唤醒词时返回该词标签，并立刻复位继续监听。
 * 常驻只加载这一份 3M 参数 int8 小模型（单线程），不加载识别 / 合成引擎。
 */
class KeywordSpotterEngine(
    modelDir: File,
    keywordsFile: File,
    threshold: Float = DEFAULT_THRESHOLD,
) {
    private val spotter: KeywordSpotter = KeywordSpotter(
        assetManager = null,
        config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(modelDir, ENCODER).absolutePath,
                    decoder = File(modelDir, DECODER).absolutePath,
                    joiner = File(modelDir, JOINER).absolutePath,
                ),
                tokens = File(modelDir, "tokens.txt").absolutePath,
                numThreads = 1,
                debug = false,
                provider = "cpu",
            ),
            maxActivePaths = 4,
            keywordsFile = keywordsFile.absolutePath,
            keywordsScore = 1.0f,
            keywordsThreshold = threshold,
            numTrailingBlanks = 1,
        ),
    )
    private val stream: OnlineStream = spotter.createStream("")

    /** 喂一段 16k 采样；检测到唤醒词时返回其标签，否则返回 null。 */
    fun accept(samples: FloatArray, sampleRate: Int = SAMPLE_RATE): String? {
        stream.acceptWaveform(samples, sampleRate)
        while (spotter.isReady(stream)) spotter.decode(stream)
        val keyword = spotter.getResult(stream).keyword
        if (keyword.isNotBlank()) {
            // 命中即复位：同一句话里的下一个唤醒词、或稍后再说一遍都能各计一次
            spotter.reset(stream)
            return keyword
        }
        return null
    }

    fun release() {
        runCatching { stream.release() }
        runCatching { spotter.release() }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val ENCODER = "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
        const val DECODER = "decoder-epoch-13-avg-2-chunk-16-left-64.onnx"
        const val JOINER = "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
        /** 官方默认阈值 0.25：实测合成语音下唤醒词全部命中、日常句子不误触。 */
        const val DEFAULT_THRESHOLD = 0.25f
    }
}