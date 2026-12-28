// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.content.Context
import android.util.Base64
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 虚拟屏「真截图」落盘：[com.pencilcore.vapor.android.VirtualDisplayTools] 的 display(action="screenshot")
 * 每次抓到的整屏画面按**原始分辨率**存成 JPEG，放到应用私有的 image 目录（`filesDir/images/`）。
 *
 * 和「视觉读屏」的关系（两者不是一回事）：
 * - 视觉读屏图：随工具结果发给视觉模型的截图，与屏幕原分辨率 1:1（[DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE] = 0，绝不缩放；
 *   屏幕缩放必须和屏幕一致）——界面树和 tap/swipe 入参的坐标空间就是屏幕像素；
 * - 这里的截图文件：给用户看的截图产物本身，按原始分辨率、JPEG 质量 85 存盘、带可读文件名，路径写进工具结果（文本 + details.savedScreenshot），
 *   App 侧（ChatViewModel）把它挂到回复气泡的 images 里展示，非视觉模型也能触发。
 *
 * 目录名 [DIR_NAME] 必须与 App 侧 `AttachmentStore` 的 imagesDir 保持一致（孤儿清理按同一目录扫）。
 */
object DisplayScreenshotStore {
    /** image 目录名（`filesDir/images`）。 */
    const val DIR_NAME = "images"

    /** 落盘给用户看的截图 JPEG 质量：85，文字边缘清晰、体积也还能接受（给模型的读屏图另按原分辨率、质量 95 截取）。 */
    const val JPEG_QUALITY = 85

    fun dir(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    /**
     * 把一张虚拟屏截图（base64 JPEG）写进 image 目录，文件名形如 `virtual_<displayId>_<yyyyMMdd-HHmmss>.jpg`。
     * 写盘失败（存储不可用等）返回 null，不影响工具结果本身。调用方需在 IO 线程执行。
     */
    fun save(context: Context, displayId: String, base64Jpeg: String, now: Long = System.currentTimeMillis()): File? {
        return try {
            val normalized = base64Jpeg.filterNot { it.isWhitespace() }
            if (normalized.isEmpty()) return null
            val bytes = Base64.decode(normalized, Base64.DEFAULT)
            if (bytes.isEmpty()) return null
            val dir = dir(context)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
            val safeId = displayId.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "display" }
            var file = File(dir, "virtual_${safeId}_$stamp.jpg")
            var seq = 1
            while (file.exists()) {
                file = File(dir, "virtual_${safeId}_${stamp}_${seq++}.jpg")
            }
            val tmp = File(dir, ".${file.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            file
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 把已编码好的截图字节写进 image 目录，文件名由调用方给定（[screenshot] 工具按参数 name / format 算好并去重），
     * 返回写好的文件；写盘失败（存储不可用等）返回 null。调用方需在 IO 线程执行。
     */
    fun saveNamed(context: Context, fileName: String, bytes: ByteArray): File? {
        return try {
            if (bytes.isEmpty() || fileName.isBlank()) return null
            val dir = dir(context)
            val file = File(dir, fileName)
            val tmp = File(dir, ".${file.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            file
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        }
    }
}