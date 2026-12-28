// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.privacy

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Rect
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** 一行本地 OCR 识别结果：[text] 是识别文字，[confidence] 是平均字置信度（0..1），[box] 是原图坐标下的行框。 */
data class OcrLine(val text: String, val confidence: Float, val box: Rect)

/**
 * 本地离线 OCR 引擎：PP-OCRv5 mobile（DBNet 检测 + SVTR/CTC 识别），用 ONNX Runtime 在 CPU 上推理。
 * 模型文件由「设置 → 资源管理」按需下载到 filesDir/ocr-models/ocr-ppocr-v5/（det.onnx / rec.onnx / ppocr_keys.txt），
 * 不在 APK 里；没有模型时调用方不应该创建本类。
 *
 * 流程：
 * 1. 检测：整图按最长边限制缩放到 32 的倍数，ImageNet 归一化后跑 det 模型，阈值 0.3 + 连通域 + unclip 得到文字行框；
 * 2. 识别：每行从原图裁切，等比缩放到高 48 的输入，跑 rec 模型并做 CTC 贪心解码（18383 字表 + 空格）；
 * 3. 结果按「从上到下、从左到右」排序返回。
 */
class OcrEngine(
    detModel: File,
    recModel: File,
    keysFile: File,
    private val detMaxSide: Int = DET_MAX_SIDE,
) : AutoCloseable {
    private val lock = Any()
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val keys: List<String> = keysFile.readLines(Charsets.UTF_8)
    private val detSession: OrtSession
    private val recSession: OrtSession
    private val detInputName: String
    private val recInputName: String

    @Volatile
    private var closed = false

    init {
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        detSession = env.createSession(detModel.absolutePath, options)
        detInputName = detSession.inputNames.first()
        recSession = env.createSession(recModel.absolutePath, options)
        recInputName = recSession.inputNames.first()
    }

    /**
     * 识别整张图片里的文字行。失败（含模型异常）会抛异常，由调用方按「回退原图」处理。
     * 同一实例内串行执行（ONNX Runtime 的 Run 并发调用同一 session 会出问题）。
     */
    fun recognize(source: Bitmap): List<OcrLine> = synchronized(lock) {
        check(!closed) { "OcrEngine closed" }
        if (source.width <= 0 || source.height <= 0) return emptyList()

        // 1) 检测
        val det = buildDetInput(source)
        val prob = runDet(det)
        val boxes = detectBoxes(prob, det)
        if (boxes.isEmpty()) return emptyList()

        // 2) 逐行识别
        val lines = ArrayList<OcrLine>(boxes.size)
        for (box in boxes) {
            val crop = runCatching { Bitmap.createBitmap(source, box.left, box.top, box.width(), box.height()) }.getOrNull() ?: continue
            try {
                val (text, confidence) = recognizeBox(crop)
                if (text.isNotBlank()) lines.add(OcrLine(text, confidence, box))
            } finally {
                crop.recycle()
            }
        }
        lines
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { detSession.close() }
        runCatching { recSession.close() }
    }

    // ── 检测 ──────────────────────────────────────────────────────────────

    private class DetInput(
        val data: FloatArray,
        val width: Int,
        val height: Int,
        val scaleX: Float,
        val scaleY: Float,
    )

    private fun buildDetInput(src: Bitmap): DetInput {
        val w = src.width
        val h = src.height
        val ratio = if (max(w, h) > detMaxSide) detMaxSide.toFloat() / max(w, h) else 1f
        val rw = max(32, (w * ratio / 32f).roundToInt() * 32)
        val rh = max(32, (h * ratio / 32f).roundToInt() * 32)
        val scaled = if (rw == w && rh == h) src else Bitmap.createScaledBitmap(src, rw, rh, true)
        try {
            val pixels = IntArray(rw * rh)
            scaled.getPixels(pixels, 0, rw, 0, 0, rw, rh)
            val plane = rw * rh
            val data = FloatArray(3 * plane)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((p shr 16) and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                data[i] = (r - 0.485f) / 0.229f
                data[plane + i] = (g - 0.456f) / 0.224f
                data[2 * plane + i] = (b - 0.406f) / 0.225f
            }
            return DetInput(data, rw, rh, w.toFloat() / rw, h.toFloat() / rh)
        } finally {
            if (scaled !== src) scaled.recycle()
        }
    }

    private fun runDet(det: DetInput): FloatArray {
        val shape = longArrayOf(1, 3, det.height.toLong(), det.width.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(det.data), shape).use { tensor ->
            detSession.run(mapOf(detInputName to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val buffer = out.floatBuffer
                val prob = FloatArray(buffer.remaining())
                buffer.get(prob)
                return prob
            }
        }
    }

    private fun detectBoxes(prob: FloatArray, det: DetInput): List<Rect> {
        val w = det.width
        val h = det.height
        val total = w * h
        val mask = BooleanArray(total)
        for (i in 0 until minOf(total, prob.size)) mask[i] = prob[i] > DET_THRESHOLD
        val visited = BooleanArray(total)
        val stack = IntArray(total)
        val boxes = ArrayList<Rect>()

        var seed = 0
        while (seed < total) {
            if (!mask[seed] || visited[seed]) {
                seed++
                continue
            }
            // 8 邻域连通域（对应 PaddleOCR 的轮廓提取）
            var sp = 0
            stack[sp++] = seed
            visited[seed] = true
            var minX = w
            var maxX = -1
            var minY = h
            var maxY = -1
            while (sp > 0) {
                val p = stack[--sp]
                val x = p % w
                val y = p / w
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                val y0 = max(0, y - 1)
                val y1 = minOf(h - 1, y + 1)
                val x0 = max(0, x - 1)
                val x1 = minOf(w - 1, x + 1)
                for (ny in y0..y1) {
                    val row = ny * w
                    for (nx in x0..x1) {
                        val q = row + nx
                        if (mask[q] && !visited[q]) {
                            visited[q] = true
                            stack[sp++] = q
                        }
                    }
                }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            // 行框内平均概率低于阈值：多半是纹理噪声，丢掉
            var sum = 0f
            for (yy in minY..maxY) {
                val row = yy * w
                for (xx in minX..maxX) sum += prob[row + xx]
            }
            val score = sum / (bw * bh).toFloat()
            if (score < DET_BOX_THRESHOLD) {
                seed++
                continue
            }
            // unclip：按 DB 的公式把收缩的文字区域框还原到完整行框
            val area = bw.toFloat() * bh
            val distance = area * DET_UNCLIP_RATIO / (2f * (bw + bh))
            val origW = (w * det.scaleX).roundToInt()
            val origH = (h * det.scaleY).roundToInt()
            val left = ((minX - distance) * det.scaleX).roundToInt().coerceIn(0, origW)
            val top = ((minY - distance) * det.scaleY).roundToInt().coerceIn(0, origH)
            val right = ((maxX + 1 + distance) * det.scaleX).roundToInt().coerceIn(0, origW)
            val bottom = ((maxY + 1 + distance) * det.scaleY).roundToInt().coerceIn(0, origH)
            if (right - left >= MIN_BOX_SIDE_PX && bottom - top >= MIN_BOX_SIDE_PX) {
                boxes.add(Rect(left, top, right, bottom))
            }
            seed++
        }
        boxes.sortWith(compareBy<Rect> { it.top + it.height() / 2 }.thenBy { it.left })
        return boxes
    }

    // ── 识别 ──────────────────────────────────────────────────────────────

    private fun recognizeBox(crop: Bitmap): Pair<String, Float> {
        val w = crop.width
        val h = crop.height
        if (w <= 0 || h <= 0) return "" to 0f
        var inputWidth = (REC_HEIGHT * w.toFloat() / h).roundToInt()
        inputWidth = inputWidth.coerceIn(8, REC_MAX_WIDTH)
        val scaled = if (w == inputWidth && h == REC_HEIGHT) crop else Bitmap.createScaledBitmap(crop, inputWidth, REC_HEIGHT, true)
        try {
            val pixels = IntArray(inputWidth * REC_HEIGHT)
            scaled.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, REC_HEIGHT)
            val plane = inputWidth * REC_HEIGHT
            val data = FloatArray(3 * plane)
            for (i in pixels.indices) {
                val p = pixels[i]
                data[i] = (((p shr 16) and 0xFF) - 127.5f) / 127.5f
                data[plane + i] = (((p shr 8) and 0xFF) - 127.5f) / 127.5f
                data[2 * plane + i] = ((p and 0xFF) - 127.5f) / 127.5f
            }
            val shape = longArrayOf(1, 3, REC_HEIGHT.toLong(), inputWidth.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { tensor ->
                recSession.run(mapOf(recInputName to tensor)).use { result ->
                    val out = result.get(0) as OnnxTensor
                    val outShape = out.info.shape
                    val timeSteps = outShape[1].toInt()
                    val classes = outShape[2].toInt()
                    val buffer = out.floatBuffer
                    val values = FloatArray(buffer.remaining())
                    buffer.get(values)
                    return ctcDecode(values, timeSteps, classes)
                }
            }
        } finally {
            if (scaled !== crop) scaled.recycle()
        }
    }

    /** CTC 贪心解码：rec 模型输出已做过 softmax 的概率，每帧取最大类，去重并去掉 blank(0)。 */
    private fun ctcDecode(values: FloatArray, timeSteps: Int, classes: Int): Pair<String, Float> {
        val text = StringBuilder()
        var scoreSum = 0f
        var scoreCount = 0
        var previous = -1
        for (t in 0 until timeSteps) {
            val base = t * classes
            if (base + classes > values.size) break
            var bestIndex = 0
            var bestValue = values[base]
            for (c in 1 until classes) {
                val v = values[base + c]
                if (v > bestValue) {
                    bestValue = v
                    bestIndex = c
                }
            }
            if (bestIndex != 0 && bestIndex != previous) {
                // 字表下标：1..keys.size 对应字典每一行；最后一个下标是空格
                if (bestIndex <= keys.size) text.append(keys[bestIndex - 1]) else text.append(' ')
                scoreSum += bestValue
                scoreCount++
            }
            previous = bestIndex
        }
        return text.toString() to if (scoreCount > 0) scoreSum / scoreCount else 0f
    }

    companion object {
        /** 检测最长边上限（1080×2400 截图约缩到 576×1280，和旧版一致）。 */
        const val DET_MAX_SIDE = 1280
        private const val DET_THRESHOLD = 0.3f
        private const val DET_BOX_THRESHOLD = 0.6f
        private const val DET_UNCLIP_RATIO = 1.5f
        private const val MIN_BOX_SIDE_PX = 6
        private const val REC_HEIGHT = 48
        private const val REC_MAX_WIDTH = 960
    }
}