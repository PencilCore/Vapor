// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import studio.unl.vapor.voice.tts.TtsModelPackage
import java.util.Locale

/** 离线语音模型的角色：流式识别、整句识别、语音合成、关键词唤醒。 */
enum class VoiceModelKind(val label: String) {
    STREAMING_ASR("流式识别"),
    ASR("语音识别"),
    TTS("语音合成"),
    KWS("语音唤醒"),
}

/**
 * 模型里的一个文件。所有下载线路（魔搭副本、国内镜像、官方原站）都必须是逐字节相同的文件，
 * 下载完成后按 [sizeBytes] 与 [sha256] 校验，不一致就换下一条线路。
 */
data class VoiceModelFile(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
    val urls: List<String>,
)

/**
 * 一个可单独下载的离线模型，全部由 sherpa-onnx 运行时加载：
 * - STREAMING_ASR：Paraformer 中英流式 int8（边说边出字，可配合整句模型校正）
 * - ASR：FireRedASR2-CTC int8（中英双语 + 20 多种方言，Apache-2.0，松手后整句定稿）
 * - TTS：两种可选合成引擎——Kokoro 中英双语大模型（83M 参数，103 种音色 / 55 种中文女声，
 *        中英文与混排原生朗读，推荐）与 VITS 中文 fanchen-C（187 音色），在「离线语音」里切换。
 * 人声检测（Silero VAD）已内置在安装包的 assets/voice/silero_vad.onnx，无需下载。
 */
data class VoiceModelSpec(
    val id: String,
    val kind: VoiceModelKind,
    val title: String,
    val subtitle: String,
    val sizeLabel: String,
    val approxBytes: Long,
    val files: List<VoiceModelFile>,
    /** 安装完成后必须存在且大小正确的文件（相对模型目录）。 */
    val requiredFiles: List<String>,
)

object VoiceModels {
    const val STREAM_ID = "asr-paraformer-stream"
    const val SENSE_ID = "asr-sense-voice"
    const val ASR_ID = "asr-firered-ctc"
    const val TTS_ID = "tts-vits-zh"
    const val KOKORO_TTS_ID = "tts-kokoro-zh-en"
    const val ZONOS3_TTS_ID = Zonos3ModelCatalog.MODEL_ID
    /** ZONOS3-Mini 默认音色：Sakura en anime F 1（官方默认音色表索引 5）。 */
    const val ZONOS3_DEFAULT_SPEAKER = 5
    /** Kokoro 中文女声的 speaker id 区间（zf_001..zf_099，共 55 种），默认 zf_001。 */
    val KOKORO_FEMALE_SIDS = 3..57
    const val KOKORO_DEFAULT_SPEAKER = 3
    const val KOKORO_SPEAKER_COUNT = 103
    /** 内置 Silero VAD 在 assets 里的路径（VAD 不再作为可选下载项）。 */
    const val VAD_ASSET = "voice/silero_vad.onnx"

    private const val HF = "https://huggingface.co"
    private const val HF_MIRROR = "https://hf-mirror.com"
    /** 魔搭上的逐字节副本（含 Paraformer / SenseVoice 大文件），国内直连、支持 Range 续传。 */
    private const val MODELSCOPE_MIRROR = "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/"

    private fun hfUrls(repo: String, revision: String, fileName: String): List<String> = listOf(
        "$HF_MIRROR/$repo/resolve/$revision/$fileName",
        "$HF/$repo/resolve/$revision/$fileName",
    )

    /** 中英流式识别：HuggingFace 上的 sherpa-onnx 官方导出（8e40c43232a1）。 */
    private const val PARA_REPO = "csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en"
    private const val PARA_REV = "8e40c43232a1c5c66c82111efc5820d3accca11b"

    val STREAM = VoiceModelSpec(
        id = STREAM_ID,
        kind = VoiceModelKind.STREAMING_ASR,
        title = "Paraformer 流式识别",
        subtitle = "中英双语 · 边说边出字",
        sizeLabel = "约 237 MB",
        approxBytes = 165_462_184L + 71_664_561L + 75_756L,
        files = listOf(
            VoiceModelFile(
                name = "encoder.int8.onnx",
                sizeBytes = 165_462_184L,
                sha256 = "81a70226a8934e6ed92aa1d4fc486b428b5398e2f2619ed4897b7294cab90e9a",
                urls = listOf(MODELSCOPE_MIRROR + "paraformer-zh-en-int8-8e40c43232a1-encoder.int8.onnx") +
                    hfUrls(PARA_REPO, PARA_REV, "encoder.int8.onnx"),
            ),
            VoiceModelFile(
                name = "decoder.int8.onnx",
                sizeBytes = 71_664_561L,
                sha256 = "f3cca9f77bb9d93c8fcbfb63ae617b6b1ee96818df3aa3b151c40658fe38594f",
                urls = listOf(MODELSCOPE_MIRROR + "paraformer-zh-en-int8-8e40c43232a1-decoder.int8.onnx") +
                    hfUrls(PARA_REPO, PARA_REV, "decoder.int8.onnx"),
            ),
            VoiceModelFile(
                name = "tokens.txt",
                sizeBytes = 75_756L,
                sha256 = "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6",
                urls = hfUrls(PARA_REPO, PARA_REV, "tokens.txt"),
            ),
        ),
        requiredFiles = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt"),
    )

    /**
     * 整句识别（二选一）：SenseVoice-Small int8（2365baeacb50），中英日韩粤，带标点与 ITN，默认选用。
     */
    private const val SENSE_REPO = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
    private const val SENSE_REV = "2365baeacb507f821a0c8120fcee3d484dba7a07"

    val SENSE = VoiceModelSpec(
        id = SENSE_ID,
        kind = VoiceModelKind.ASR,
        title = "SenseVoice 整句识别",
        subtitle = "中英日韩粤 · 带标点",
        sizeLabel = "约 229 MB",
        approxBytes = 239_233_841L + 315_894L,
        files = listOf(
            VoiceModelFile(
                name = "model.int8.onnx",
                sizeBytes = 239_233_841L,
                sha256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
                urls = listOf(MODELSCOPE_MIRROR + "sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx") +
                    hfUrls(SENSE_REPO, SENSE_REV, "model.int8.onnx"),
            ),
            VoiceModelFile(
                name = "tokens.txt",
                sizeBytes = 315_894L,
                sha256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
                urls = hfUrls(SENSE_REPO, SENSE_REV, "tokens.txt"),
            ),
        ),
        requiredFiles = listOf("model.int8.onnx", "tokens.txt"),
    )

    /**
     * 整句识别（二选一）：FireRedASR2-CTC int8（Apache-2.0）。
     * 普通话 + 粤语 + 20 多种方言，体积较大，适合作为可选的第二整句模型。
     */
    private const val FIRERED_REPO = "csukuangfj2/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25"
    private const val FIRERED_REV = "423be1acfdc5d8aaa5a485fb6263fe4ea8570b06"

    val ASR = VoiceModelSpec(
        id = ASR_ID,
        kind = VoiceModelKind.ASR,
        title = "FireRedASR2 整句识别",
        subtitle = "20+ 方言 · 高精度定稿",
        sizeLabel = "约 740 MB",
        approxBytes = 775_861_420L + 79_172L,
        files = listOf(
            VoiceModelFile(
                name = "model.int8.onnx",
                sizeBytes = 775_861_420L,
                sha256 = "ca3dbabd82170110cc0b343c2890866d449984bc9cd92b9a18371ff80a81bb99",
                urls = hfUrls(FIRERED_REPO, FIRERED_REV, "model.int8.onnx"),
            ),
            VoiceModelFile(
                name = "tokens.txt",
                sizeBytes = 79_172L,
                sha256 = "1bc613de2112d257e61a349c3e72d1b1a9cf19c33d3ca954197ad2171e5ea07b",
                urls = hfUrls(FIRERED_REPO, FIRERED_REV, "tokens.txt"),
            ),
        ),
        requiredFiles = listOf("model.int8.onnx", "tokens.txt"),
    )

    /** 离线合成：VITS 中文 fanchen-C；按文件从 HuggingFace 拉取，避免解压整包。 */
    private const val VITS_REPO = "csukuangfj/vits-zh-hf-fanchen-C"
    private const val VITS_REV = "a2beb33fb9dd3f20861a7ee09823b2fe0cee7a6d"

    private fun vitsFile(name: String, size: Long, sha: String): VoiceModelFile = VoiceModelFile(
        name = name,
        sizeBytes = size,
        sha256 = sha,
        urls = listOf("$HF_MIRROR/$VITS_REPO/resolve/$VITS_REV/$name", "$HF/$VITS_REPO/resolve/$VITS_REV/$name"),
    )

    val TTS = VoiceModelSpec(
        id = TTS_ID,
        kind = VoiceModelKind.TTS,
        title = "VITS 中文语音合成",
        subtitle = "中文 · 187 音色",
        sizeLabel = "约 124 MB",
        approxBytes = 121_266_652L + 2_457_843L + 331L + 64_482L + 88_630L,
        files = listOf(
            vitsFile("vits-zh-hf-fanchen-C.onnx", 121_266_652L, "77c4bf60602d7d83f0e320063d15655e3bfc51d25b728d727203cd13e77521ab"),
            vitsFile("lexicon.txt", 2_457_843L, "9af2824e49e731bf615927c768fdc36bbbe894cac57d8e0088d9c94331b07320"),
            vitsFile("tokens.txt", 331L, "34b035b9aeb070df6188b022f29c00e0e142c7ade9f25611ced65db5e9cc8402"),
            vitsFile("number.fst", 64_482L, "743f402181fcfebf76cc2f0546b71fa26476e626fbe4e460fb7b4c3a7a8bd5bd"),
            vitsFile("phone.fst", 88_630L, "1ac2b6fa56b1442320c4de7db08353bab8963a2b57f365eebcdd3a2d3562f8d7"),
        ),
        requiredFiles = listOf(
            "vits-zh-hf-fanchen-C.onnx",
            "lexicon.txt",
            "tokens.txt",
            "number.fst",
            "phone.fst",
        ),
    )

    /**
     * Kokoro v1.1-zh 中英双语大模型（sherpa-onnx 官方导出，hexgrad/Kokoro-82M-v1.1-zh）：
     * 83M 参数，103 种音色（其中 55 种中文女声 zf_001..zf_099），原生支持中文、英文与中英混排。
     * sherpa-onnx v2.0 起不再需要 espeak-ng-data：英文走 lexicon-us-en.txt，中文走 lexicon-zh.txt + Jieba dict/，
     * 规则 FST 负责日期、数字与中文电话号码。
     */
    private const val KOKORO_REPO = "csukuangfj/kokoro-multi-lang-v1_1"
    private const val KOKORO_REV = "ab6064781289267ddf04cba00aeb701911449da0"

    private fun kokoroFile(name: String, size: Long, sha: String): VoiceModelFile = VoiceModelFile(
        name = name,
        sizeBytes = size,
        sha256 = sha,
        urls = hfUrls(KOKORO_REPO, KOKORO_REV, name),
    )

    val KOKORO = VoiceModelSpec(
        id = KOKORO_TTS_ID,
        kind = VoiceModelKind.TTS,
        title = "Kokoro 中英双语语音合成",
        subtitle = "中英双语 · 103 音色",
        sizeLabel = "约 402 MB",
        approxBytes = 402_213_748L,
        files = listOf(
            kokoroFile("model.onnx", 325_561_476L, "99db0bc8fd0c5033d249fe922db16768b71b4a6b26cfd93d206fbf66c76efb5f"),
            kokoroFile("voices.bin", 53_790_720L, "e64a5a581d8c2a350d848f51c3121657cd83aa07ed6109172177345874a7244c"),
            kokoroFile("lexicon-us-en.txt", 5_956_885L, "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14"),
            kokoroFile("lexicon-zh.txt", 2_120_131L, "fea060803db3e59193987f1a3436f56917bda09f3b3595b6588e46ae60cebf93"),
            kokoroFile("tokens.txt", 1_111L, "931ab2df2400cd65d580a22402024c2347ced8ae9ea300e545144b1aacc48e14"),
            kokoroFile("date-zh.fst", 59_154L, "eb8aa079ae3cb81d8f4404992f39d61a0cb990947512b5b8d1e54d1f6980e718"),
            kokoroFile("number-zh.fst", 64_482L, "743f402181fcfebf76cc2f0546b71fa26476e626fbe4e460fb7b4c3a7a8bd5bd"),
            kokoroFile("phone-zh.fst", 88_630L, "1ac2b6fa56b1442320c4de7db08353bab8963a2b57f365eebcdd3a2d3562f8d7"),
            kokoroFile("dict/hmm_model.utf8", 519_739L, "f17790586ac86dd048c8adffed052c4bd2b28ed0682972c1275e59040c0589a7"),
            kokoroFile("dict/idf.utf8", 5_998_717L, "dbd1e03d72b2263cc8d84a4304ed77677eed9e7deaf43a1a5133bbba9733b535"),
            kokoroFile("dict/jieba.dict.utf8", 5_071_204L, "3043b77068e09c9904f27cad82f12b6ebe9dbdb5aeff3b25e45ab7f9c1122b55"),
            kokoroFile("dict/pos_dict/char_state_tab.utf8", 327_139L, "28b7be1dd7369766a51445af4d42e9a2ba4bf374c13be5bc1ca7721e27271dbb"),
            kokoroFile("dict/pos_dict/prob_emit.utf8", 1_687_686L, "c33c4cb7edf3b3a5947df7209b6e9f267eae1f21335d9e2bd2521ea07105457a"),
            kokoroFile("dict/pos_dict/prob_start.utf8", 4_347L, "13623ea0e9300bdb597cb2da28770b7b385d6c0098d66e516083fb01b6bd5d96"),
            kokoroFile("dict/pos_dict/prob_trans.utf8", 124_159L, "f22363e2307408293d180c6f9f6b5cb75879d52f722f7764fa2d3d0ae2400236"),
            kokoroFile("dict/stop_words.utf8", 8_974L, "b788b8a939d2e2fe079abd579ea98f12f9fb84370bfd0dddd81bb9381f7ab42c"),
            kokoroFile("dict/user.dict.utf8", 829_194L, "5faabcd0c52adf512de77fd7eee3d556da8c98b50f493b47c66a981b3a24959c"),
        ),
        requiredFiles = listOf(
            "model.onnx",
            "voices.bin",
            "lexicon-us-en.txt",
            "lexicon-zh.txt",
            "tokens.txt",
            "date-zh.fst",
            "number-zh.fst",
            "phone-zh.fst",
            "dict/hmm_model.utf8",
            "dict/idf.utf8",
            "dict/jieba.dict.utf8",
            "dict/pos_dict/char_state_tab.utf8",
            "dict/pos_dict/prob_emit.utf8",
            "dict/pos_dict/prob_start.utf8",
            "dict/pos_dict/prob_trans.utf8",
            "dict/stop_words.utf8",
            "dict/user.dict.utf8",
        ),
    )

    /**
     * 语音唤醒：sherpa-onnx 官方 zipformer 中英双语 KWS（3M 参数，chunk-16 int8）。
     * 官方只发 tar.bz2 整包，这里逐个文件从魔搭（pkufool/icefall-kws-zipformer-zh-en-3M-2025-12-20）
     * 拉取，四份文件与 GitHub release 整包里的对应文件 SHA-256 逐字节一致。
     * 唤醒词（keywords.txt）由应用按固定规则生成，不随模型下载。
     */
    const val KWS_ID = "kws-zipformer-zh-en"
    private const val KWS_MODELSCOPE =
        "https://www.modelscope.cn/models/pkufool/icefall-kws-zipformer-zh-en-3M-2025-12-20/resolve/master/"
    private const val KWS_ENCODER = "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx"
    private const val KWS_DECODER = "decoder-epoch-13-avg-2-chunk-16-left-64.onnx"
    private const val KWS_JOINER = "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx"

    val WAKE = VoiceModelSpec(
        id = KWS_ID,
        kind = VoiceModelKind.KWS,
        title = "语音唤醒词检测",
        subtitle = "中英双语 · 3M · 常驻监听",
        sizeLabel = "约 5.4 MB",
        approxBytes = 4_599_656L + 759_829L + 86_629L + 1_928L,
        files = listOf(
            VoiceModelFile(
                name = KWS_ENCODER,
                sizeBytes = 4_599_656L,
                sha256 = "408bbd740838c42d5bf6d1c5b80b3c88b616c7860b92d980328b5b068c76ae48",
                urls = listOf(KWS_MODELSCOPE + "onnx/$KWS_ENCODER"),
            ),
            VoiceModelFile(
                name = KWS_DECODER,
                sizeBytes = 759_829L,
                sha256 = "63a22dd60f40fff082ac3e09afa507f6787da36df76ded2fbe145fa233e22c21",
                urls = listOf(KWS_MODELSCOPE + "onnx/$KWS_DECODER"),
            ),
            VoiceModelFile(
                name = KWS_JOINER,
                sizeBytes = 86_629L,
                sha256 = "190d4067b4cc20b72a42a1916e69d92052000fb7051a427ebb1bc72a69207dc1",
                urls = listOf(KWS_MODELSCOPE + "onnx/$KWS_JOINER"),
            ),
            VoiceModelFile(
                name = "tokens.txt",
                sizeBytes = 1_928L,
                sha256 = "2d3f32311f9b692b964da3c90e830258d3e78e013cb0c992dbfb15cd5a1a71b0",
                urls = listOf(KWS_MODELSCOPE + "data/lang_phone/tokens.txt"),
            ),
        ),
        requiredFiles = listOf(KWS_ENCODER, KWS_DECODER, KWS_JOINER, "tokens.txt"),
    )

    /**
     * ZONOS3-Mini（Zyphra，Apache-2.0 权重 + MIT WebGPU 运行时）：
     * 800M 参数稀疏 MoE（约 100M 活跃），43 种语言（含中文、英文、日文），27 个默认音色，其中包含
     * 「Sakura 动漫女声」和「Meilin 中文女声」。在当前手机上由隐藏 WebView 的 WebGPU 运行时本地推理；
     * 只下载运行必需的核心子集（backbone / zac / companions / laci / voices，约 899 MB），
     * 不含可选的语音编辑、参考音编码器和完整解码器。
     */
    val ZONOS3 = VoiceModelSpec(
        id = ZONOS3_TTS_ID,
        kind = VoiceModelKind.TTS,
        title = "ZONOS3-Mini 二次元语音合成",
        subtitle = "中/英/日 · 27 音色",
        sizeLabel = "约 899 MB",
        approxBytes = Zonos3ModelCatalog.FILES.sumOf { it.sizeBytes },
        files = Zonos3ModelCatalog.FILES,
        requiredFiles = Zonos3ModelCatalog.REQUIRED,
    )

    /** ZONOS3-Mini 内置默认音色（索引与 voices.json 一致）。 */
    val ZONOS3_VOICES: List<Zonos3ModelCatalog.Voice> = Zonos3ModelCatalog.VOICES

    /** 全部整句识别模型（设置里二选一）：默认 SenseVoice，可切换 FireRedASR2。 */
    val ASR_MODELS: List<VoiceModelSpec> = listOf(SENSE, ASR)

    /** 按设置里的模型 id 取整句模型；未知或留空时回退到默认的 SenseVoice。 */
    fun asrById(id: String?): VoiceModelSpec = ASR_MODELS.firstOrNull { it.id == id } ?: SENSE

    /** 全部可选合成引擎（设置里可切换）：默认 Kokoro 中英双语大模型，VITS 中文多音色，ZONOS3-Mini 二次元女声。 */
    val TTS_MODELS: List<VoiceModelSpec> = listOf(KOKORO, TTS, ZONOS3)

    val ALL: List<VoiceModelSpec> = listOf(STREAM, SENSE, ASR, TTS, KOKORO, ZONOS3, WAKE)

    fun byId(id: String): VoiceModelSpec? = ALL.firstOrNull { it.id == id }

    /** 内置引擎 id（Kokoro / VITS / ZONOS3-Mini）；用户导入与远端引擎走各自的前缀 / 固定 id。 */
    fun isBuiltinTtsId(id: String?): Boolean = TTS_MODELS.any { it.id == id }

    fun isUserTtsId(id: String?): Boolean = id != null && id.startsWith(TtsModelPackage.USER_TTS_PREFIX)

    fun isRemoteTtsId(id: String?): Boolean = id == TtsModelPackage.REMOTE_TTS_ID

    /** 按设置里的引擎 id 取内置合成模型；未知、留空或已下线的抹茶 / Melo id 一律退回默认的 Kokoro。 */
    fun ttsById(id: String?): VoiceModelSpec = TTS_MODELS.firstOrNull { it.id == id } ?: KOKORO

    fun byKind(kind: VoiceModelKind): VoiceModelSpec = when (kind) {
        VoiceModelKind.STREAMING_ASR -> STREAM
        VoiceModelKind.ASR -> SENSE
        VoiceModelKind.TTS -> KOKORO
        VoiceModelKind.KWS -> WAKE
    }
}

/** 把字节数格式化为 “228.4 MB” 这样的一行短文本。 */
fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
    else -> "$bytes B"
}