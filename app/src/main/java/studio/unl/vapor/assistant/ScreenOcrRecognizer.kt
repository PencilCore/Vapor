// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pencilcore.vapor.android.VaporAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unl.vapor.privacy.OcrEngine
import studio.unl.vapor.privacy.OcrLine
import studio.unl.vapor.resources.ResourceCatalog
import studio.unl.vapor.resources.ResourceManager
import java.io.File

/**
 * 屏幕摘取 / OCR 识别器：先在浮层隐藏状态下截取主屏整屏，再走本地离线 OCR 引擎识别文字行。
 * 引擎在进程内复用；模型文件未下载时返回空结果，由界面给出提示。
 */
object ScreenOcrRecognizer {
    data class Result(
        val bitmap: Bitmap,
        val lines: List<OcrLine>,
    )

    @Volatile
    private var engine: OcrEngine? = null

    @Volatile
    private var engineFailed = false

    /** 本地 OCR 模型是否已下载就绪。 */
    fun modelReady(context: Context): Boolean =
        ResourceManager.get(context).isReady(ResourceCatalog.OCR)

    private fun ensureEngine(context: Context): OcrEngine? {
        engine?.let { return it }
        if (engineFailed) return null
        return runCatching {
            val dir = ResourceManager.get(context).dirOf(ResourceCatalog.OCR)
            OcrEngine(
                detModel = File(dir, "det.onnx"),
                recModel = File(dir, "rec.onnx"),
                keysFile = File(dir, "ppocr_keys.txt"),
            ).also { engine = it }
        }.getOrNull().also { if (it == null) engineFailed = true }
    }

    /** 截取主屏整屏并识别文字行；截屏不可用返回 null，模型异常返回空行列表。 */
    suspend fun capture(context: Context): Result? = withContext(Dispatchers.IO) {
        val bitmap = VaporAccessibilityService.captureScreenBitmapHidden() ?: return@withContext null
        val engine = ensureEngine(context)
        val lines = runCatching { engine?.recognize(bitmap).orEmpty() }.getOrDefault(emptyList())
        Result(bitmap, lines)
    }

    /**
     * 对一张本地图片文件做离线 OCR，返回按行拼接的文字（无文字 / 模型未下载 / 识别失败返回 null）。
     * 给闪记 AI 分析用：没有读屏文字（例如手动上传的截图）时，先把截图里的文字识别出来再交给模型总结。
     */
    suspend fun recognizeFile(context: Context, path: String): String? = withContext(Dispatchers.IO) {
        if (!modelReady(context)) return@withContext null
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return@withContext null
        val engine = ensureEngine(context) ?: return@withContext null
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return@withContext null
        try {
            val lines = runCatching { engine.recognize(bitmap) }.getOrDefault(emptyList())
            lines.map { it.text }.filter { it.isNotBlank() }.joinToString("\n").trim().takeIf { it.isNotEmpty() }
        } finally {
            bitmap.recycle()
        }
    }
}
