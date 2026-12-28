// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.resources

import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.toResourceSpec

/**
 * 所有本地模型资源的统一目录：设置 → 资源管理 与 [ResourceManager] 都以此为准。
 * - [OCR]：PP-OCRv5 轻量版（检测 + 识别 + 字典），给「设置 → 隐私 → 图片 / 截图 OCR 脱敏」用，也供后续读屏等文字识别功能复用；
 * - 语音类资源直接由 [VoiceModels] 映射过来（下载/删除走 VoiceController，以便同步释放已加载的引擎）。
 */
object ResourceCatalog {
    const val OCR_ID = "ocr-ppocr-v5"
    private const val OCR_MODELSCOPE =
        "https://www.modelscope.cn/models/Cyletix/cyime-model/resolve/master/"

    /** PP-OCRv5 mobile（det 4.6 MB + rec 15.9 MB + 字典 72 KB）：中英混排，本地 ONNX Runtime 推理。 */
    val OCR = ResourceSpec(
        id = OCR_ID,
        group = ResourceGroup.OCR,
        kindLabel = "文字识别",
        title = "OCR 文字识别（图片脱敏）",
        subtitle = "PP-OCRv5 轻量版 · 中英混排 · 本地离线",
        sizeLabel = "约 21.5 MB",
        approxBytes = 4_819_576L + 16_631_306L + 74_012L,
        files = listOf(
            ResourceFile(
                name = "det.onnx",
                sizeBytes = 4_819_576L,
                sha256 = "4d97c44a20d30a81aad087d6a396b08f786c4635742afc391f6621f5c6ae78ae",
                urls = listOf(OCR_MODELSCOPE + "ocr-ppocr-v5-det-mobile.onnx"),
            ),
            ResourceFile(
                name = "rec.onnx",
                sizeBytes = 16_631_306L,
                sha256 = "5825fc7ebf84ae7a412be049820b4d86d77620f204a041697b0494669b1742c5",
                urls = listOf(OCR_MODELSCOPE + "ocr-ppocr-v5-rec-mobile.onnx"),
            ),
            ResourceFile(
                name = "ppocr_keys.txt",
                sizeBytes = 74_012L,
                sha256 = "d1979e9f794c464c0d2e0b70a7fe14dd978e9dc644c0e71f14158cdf8342af1b",
                urls = listOf(OCR_MODELSCOPE + "ocr-ppocr-v5-characters.txt"),
            ),
        ),
        requiredFiles = listOf("det.onnx", "rec.onnx", "ppocr_keys.txt"),
        dirName = "ocr-models",
        usage = "图片 / 截图 OCR 脱敏（设置 → 隐私）",
    )

    val ALL: List<ResourceSpec> = listOf(OCR) + VoiceModels.ALL.map { it.toResourceSpec() }

    fun byId(id: String): ResourceSpec? = ALL.firstOrNull { it.id == id }
}