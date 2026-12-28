// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface AttachmentImportResult {
    data class Success(val attachments: List<ChatAttachment>) : AttachmentImportResult
    data class Failure(val message: String) : AttachmentImportResult
}

/**
 * 附件落盘与读取：
 * - attachments/：用户附加的图片（压缩重编码后的 JPEG）与文件抽取出的纯文本（.txt）；
 * - generated/：模型输出的图片（按内容哈希去重保存）；
 * - images/：虚拟屏「真截图」（display action=screenshot 存的原始分辨率 JPEG，见 vapor-android 的 DisplayScreenshotStore，
 *   同样挂在本条回复的 images 里展示；目录名必须和那边的 DIR_NAME 一致）；
 * - delivered/：模型通过 deliver_files 交付给用户的文件 / 图片副本（每个一份 <id>/<name> 子目录）。
 * 全部放在应用私有目录，不需要存储权限。
 */
object AttachmentStore {
    private const val IMAGE_MAX_EDGE = 1568
    private const val IMAGE_JPEG_QUALITY = 86
    private const val PDF_MAX_PAGES = 5
    private const val PDF_PAGE_WIDTH = 1240
    private const val PDF_JPEG_QUALITY = 82
    private const val PDF_MAX_BYTES = 30L * 1024 * 1024

    private fun attachmentsDir(context: Context): File =
        File(context.filesDir, "attachments").apply { mkdirs() }

    private fun itemDir(context: Context, id: String): File =
        File(attachmentsDir(context), id).apply { mkdirs() }

    private fun safeExtension(name: String, mime: String): String {
        val fromName = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }
        if (fromName.length in 1..10) return fromName
        val lower = mime.lowercase().substringBefore(';').trim()
        return when {
            lower.endsWith("jpeg") || lower.endsWith("jpg") -> "jpg"
            lower.endsWith("png") -> "png"
            lower.endsWith("webp") -> "webp"
            lower.endsWith("gif") -> "gif"
            lower.endsWith("heic") || lower.endsWith("heif") -> "heic"
            lower.endsWith("pdf") -> "pdf"
            lower.contains("wordprocessingml") -> "docx"
            lower.contains("spreadsheetml") -> "xlsx"
            lower.startsWith("text/") -> "txt"
            else -> "bin"
        }
    }

    /** Copy raw imported bytes into files/attachments/<id>/original.<ext>; never the processed derivative. */
    private fun saveOriginal(context: Context, id: String, name: String, mime: String, bytes: ByteArray): File {
        val ext = safeExtension(name, mime)
        val file = File(itemDir(context, id), "original.$ext")
        file.writeBytes(bytes)
        return file
    }

    private fun saveProcessed(context: Context, id: String, extension: String, bytes: ByteArray): File {
        val file = File(itemDir(context, id), "processed.$extension")
        file.writeBytes(bytes)
        return file
    }

    private fun generatedDir(context: Context): File =
        File(context.filesDir, "generated").apply { mkdirs() }

    /** 虚拟屏截图目录：与 vapor-android 的 DisplayScreenshotStore.DIR_NAME（"images"）保持一致。 */
    private fun imagesDir(context: Context): File =
        File(context.filesDir, "images")

    /** 模型交付给用户的文件副本目录（files/delivered/<id>/<name>；FileProvider 也覆盖这里）。 */
    fun deliveredDir(context: Context): File =
        File(context.filesDir, "delivered")

    /** 把一个系统 Uri（相册选图 / 文档选择器）导入为附件。耗时操作，调用方需在 IO 线程。 */
    suspend fun import(context: Context, uri: Uri): AttachmentImportResult = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val name = queryDisplayName(resolver, uri) ?: "未命名文件"
            val mime = resolver.getType(uri) ?: guessMime(name)
            val size = querySize(resolver, uri) ?: -1L
            when {
                AttachmentTextRules.isImage(name, mime) -> importImage(context, resolver, uri, name)
                AttachmentTextRules.isPdf(name, mime) -> importPdf(context, resolver, uri, name, size)
                AttachmentTextRules.isLegacyWord(name, mime) ->
                    AttachmentImportResult.Failure("暂不支持旧版 .doc 文件，请另存为 .docx 或 PDF 后再试")
                AttachmentTextRules.isDocx(name, mime) -> importDocx(context, resolver, uri, name, size)
                AttachmentTextRules.isXlsx(name, mime) -> importXlsx(context, resolver, uri, name, size)
                AttachmentTextRules.isTextLike(name, mime) -> importTextFile(context, resolver, uri, name, mime, size)
                else -> AttachmentImportResult.Failure(
                    "暂不支持「$name」这类文件，可附加图片、文本 / 代码文件、.docx、.xlsx 和 PDF",
                )
            }
        } catch (error: OutOfMemoryError) {
            AttachmentImportResult.Failure("文件太大，内存不足，换个小一点的文件试试")
        } catch (error: Exception) {
            AttachmentImportResult.Failure("读取文件失败：${error.message ?: "未知错误"}")
        }
    }

    // ---------------------------------------------------------------- 图片

    private fun importImage(
        context: Context,
        resolver: ContentResolver,
        uri: Uri,
        name: String,
    ): AttachmentImportResult {
        val bytes = resolver.openInputStream(uri)?.use { readCapped(it, MAX_IMAGE_BYTES) }
            ?: return AttachmentImportResult.Failure("无法打开这张图片")
        return importImageBytes(context, bytes, name)
    }

    /**
     * 把一个本地图片文件（例如闪记截图，路径在应用私有 memories/ 目录）导入成图片附件：
     * 与相册选图走同一套压缩重编码与 original / processed 落盘逻辑。耗时操作，调用方需在 IO 线程；
     * 文件不存在、不是有效图片或落盘失败时返回 null。
     */
    fun importLocalImage(context: Context, path: String, name: String): ChatAttachment? {
        val bytes = runCatching { File(path).takeIf { it.isFile }?.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
        val baseName = name.trim()
            .let { raw -> if (raw.contains('.')) raw.substringBeforeLast('.') else raw }
            .take(40)
            .ifEmpty { "闪记截图" }
        val result = runCatching { importImageBytes(context, bytes, "$baseName.jpg") }.getOrNull()
        return (result as? AttachmentImportResult.Success)?.attachments?.firstOrNull()
    }

    private fun importImageBytes(context: Context, bytes: ByteArray, name: String): AttachmentImportResult {
        val bounds = orientedBounds(bytes)
        val bitmap = decodeScaledBitmap(bytes, IMAGE_MAX_EDGE)
            ?: return AttachmentImportResult.Failure("无法解码这张图片，可能格式不受支持或文件已损坏")
        val out = ByteArrayOutputStream()
        val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, IMAGE_JPEG_QUALITY, out)
        val width = bounds?.first ?: bitmap.width
        val height = bounds?.second ?: bitmap.height
        bitmap.recycle()
        if (!ok || out.size() == 0) return AttachmentImportResult.Failure("图片压缩失败，请换一张试试")
        val id = UUID.randomUUID().toString()
        val original = saveOriginal(context, id, name, "image/jpeg", bytes)
        val processed = saveProcessed(context, id, "jpg", out.toByteArray())
        return AttachmentImportResult.Success(
            listOf(
                ChatAttachment(
                    id = id,
                    kind = ATTACHMENT_KIND_IMAGE,
                    name = name,
                    mimeType = "image/jpeg",
                    sizeBytes = bytes.size.toLong(),
                    localPath = processed.absolutePath,
                    originalPath = original.absolutePath,
                    width = width,
                    height = height,
                ),
            ),
        )
    }

    private fun orientedBounds(bytes: ByteArray): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val swapped = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
            orientation == ExifInterface.ORIENTATION_TRANSVERSE
        return if (swapped) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
    }

    private fun decodeScaledBitmap(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxEdge) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val oriented = applyExifOrientation(bytes, decoded)
        val currentLongest = max(oriented.width, oriented.height)
        if (currentLongest <= maxEdge) return oriented
        val scale = maxEdge.toFloat() / currentLongest
        val scaled = Bitmap.createScaledBitmap(
            oriented,
            (oriented.width * scale).roundToInt().coerceAtLeast(1),
            (oriented.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== oriented) oriented.recycle()
        return scaled
    }

    /** 按照 EXIF 方向把照片转正（相册里的相机照片常常只带方向标记）。 */
    private fun applyExifOrientation(bytes: ByteArray, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (error: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (error: Exception) {
            bitmap
        }
    }

    // ---------------------------------------------------------------- 文本 / docx

    private fun importTextFile(
        context: Context,
        resolver: ContentResolver,
        uri: Uri,
        name: String,
        mime: String,
        declaredSize: Long,
    ): AttachmentImportResult {
        if (declaredSize > MAX_ATTACHMENT_FILE_BYTES) {
            return AttachmentImportResult.Failure("「$name」超过 20 MB，太大了；可以截取需要的部分再附加")
        }
        val bytes = resolver.openInputStream(uri)?.use { readCapped(it, MAX_ATTACHMENT_FILE_BYTES) }
            ?: return AttachmentImportResult.Failure("无法打开「$name」")
        val text = AttachmentTextRules.decodeText(bytes)
            ?: return AttachmentImportResult.Failure("「$name」不是可识别的文本，暂不支持该类型")
        if (text.isBlank()) return AttachmentImportResult.Failure("「$name」是空文件")
        val stored = AttachmentTextRules.clampText(text)
        val id = UUID.randomUUID().toString()
        val original = saveOriginal(context, id, name, mime, bytes)
        val file = saveProcessed(context, id, "txt", stored.toByteArray(Charsets.UTF_8))
        return AttachmentImportResult.Success(
            listOf(
                ChatAttachment(
                    id = id,
                    kind = ATTACHMENT_KIND_FILE,
                    name = name,
                    mimeType = mime.ifBlank { "text/plain" },
                    sizeBytes = bytes.size.toLong(),
                    localPath = file.absolutePath,
                    originalPath = original.absolutePath,
                    textChars = stored.length,
                ),
            ),
        )
    }

    private fun importDocx(
        context: Context,
        resolver: ContentResolver,
        uri: Uri,
        name: String,
        declaredSize: Long,
    ): AttachmentImportResult {
        if (declaredSize > MAX_ATTACHMENT_FILE_BYTES) {
            return AttachmentImportResult.Failure("「$name」超过 20 MB，太大了；可以拆分成小文档再附加")
        }
        val bytes = resolver.openInputStream(uri)?.use { readCapped(it, MAX_ATTACHMENT_FILE_BYTES) }
            ?: return AttachmentImportResult.Failure("无法打开「$name」")
        val text = AttachmentTextRules.extractDocxText(bytes)
            ?: return AttachmentImportResult.Failure("无法解析「$name」，可能不是有效的 .docx 文档")
        if (text.isBlank()) return AttachmentImportResult.Failure("「$name」里没有可提取的文字")
        val stored = AttachmentTextRules.clampText(text)
        val id = UUID.randomUUID().toString()
        val mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        val original = saveOriginal(context, id, name, mime, bytes)
        val file = saveProcessed(context, id, "txt", stored.toByteArray(Charsets.UTF_8))
        return AttachmentImportResult.Success(
            listOf(
                ChatAttachment(
                    id = id,
                    kind = ATTACHMENT_KIND_FILE,
                    name = name,
                    mimeType = mime,
                    sizeBytes = bytes.size.toLong(),
                    localPath = file.absolutePath,
                    originalPath = original.absolutePath,
                    textChars = stored.length,
                ),
            ),
        )
    }

    private fun importXlsx(
        context: Context,
        resolver: ContentResolver,
        uri: Uri,
        name: String,
        declaredSize: Long,
    ): AttachmentImportResult {
        if (declaredSize > MAX_ATTACHMENT_FILE_BYTES) {
            return AttachmentImportResult.Failure("「$name」超过 20 MB，太大了；可以拆分成小表格再附加")
        }
        val bytes = resolver.openInputStream(uri)?.use { readCapped(it, MAX_ATTACHMENT_FILE_BYTES) }
            ?: return AttachmentImportResult.Failure("无法打开「$name」")
        val text = AttachmentTextRules.extractXlsxText(bytes)
            ?: return AttachmentImportResult.Failure("无法解析「$name」，可能不是有效的 .xlsx 表格")
        if (text.isBlank()) return AttachmentImportResult.Failure("「$name」里没有可提取的表格内容")
        val stored = AttachmentTextRules.clampText(text)
        val id = UUID.randomUUID().toString()
        val mime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        val original = saveOriginal(context, id, name, mime, bytes)
        val file = saveProcessed(context, id, "txt", stored.toByteArray(Charsets.UTF_8))
        return AttachmentImportResult.Success(
            listOf(
                ChatAttachment(
                    id = id,
                    kind = ATTACHMENT_KIND_FILE,
                    name = name,
                    mimeType = mime,
                    sizeBytes = bytes.size.toLong(),
                    localPath = file.absolutePath,
                    originalPath = original.absolutePath,
                    textChars = stored.length,
                ),
            ),
        )
    }

    // ---------------------------------------------------------------- PDF

    /** Keep the original PDF locally; models read text via doc_extract and scanned pages via ocr on demand. */
    private fun importPdf(
        context: Context,
        resolver: ContentResolver,
        uri: Uri,
        name: String,
        declaredSize: Long,
    ): AttachmentImportResult {
        if (declaredSize > PDF_MAX_BYTES) {
            return AttachmentImportResult.Failure("「$name」超过 30 MB，太大了；可以只截取需要的几页再附加")
        }
        return try {
            val input = resolver.openInputStream(uri) ?: return AttachmentImportResult.Failure("无法打开「$name」")
            val bytes = input.use { readCapped(it, PDF_MAX_BYTES) }
                ?: return AttachmentImportResult.Failure("「$name」超过 30 MB，太大了")
            val id = UUID.randomUUID().toString()
            val original = saveOriginal(context, id, name, "application/pdf", bytes)
            val extracted = AttachmentTextRules.extractPdfText(bytes)
            AttachmentImportResult.Success(
                listOf(
                    ChatAttachment(
                        id = id,
                        kind = ATTACHMENT_KIND_FILE,
                        name = name,
                        mimeType = "application/pdf",
                        sizeBytes = bytes.size.toLong(),
                        localPath = original.absolutePath,
                        originalPath = original.absolutePath,
                        textChars = extracted?.length ?: 0,
                    ),
                ),
            )
        } catch (error: OutOfMemoryError) {
            AttachmentImportResult.Failure("「$name」页数太多或太复杂，内存不足")
        } catch (error: Exception) {
            AttachmentImportResult.Failure("无法解析「$name」，可能不是有效的 PDF 文件")
        }
    }

    // ---------------------------------------------------------------- 模型输出图片

    /** 最近一次写入的图片：key（mime:长度:哈希）→ 本地路径。流式更新时同一张图会随快照重复出现，避免反复解码。 */
    private val generatedMemo = LinkedHashMap<String, String>()

    /**
     * 把模型返回的 base64 图片存到私有目录 generated/，按内容哈希去重；返回本地文件绝对路径。
     * 调用方需在 IO 线程执行。
     */
    fun saveGeneratedImage(context: Context, base64Data: String, mimeType: String): String? {
        return try {
            val key = "$mimeType:${base64Data.length}:${base64Data.hashCode()}"
            synchronized(generatedMemo) {
                generatedMemo[key]?.let { cached -> if (File(cached).isFile) return cached }
            }
            val normalized = base64Data.filterNot { it.isWhitespace() }
            if (normalized.isEmpty()) return null
            val bytes = Base64.decode(normalized, Base64.DEFAULT)
            if (bytes.isEmpty()) return null
            val ext = when (mimeType.lowercase().substringBefore(';').trim()) {
                "image/jpeg", "image/jpg" -> "jpg"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                "image/bmp" -> "bmp"
                else -> "png"
            }
            val hash = MessageDigest.getInstance("SHA-1").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            val file = File(generatedDir(context), "$hash.$ext")
            if (!file.exists() || file.length() == 0L) {
                val tmp = File(generatedDir(context), "$hash.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    file.writeBytes(bytes)
                    tmp.delete()
                }
            }
            val path = file.absolutePath
            synchronized(generatedMemo) {
                if (generatedMemo.size >= 16) generatedMemo.clear()
                generatedMemo[key] = path
            }
            path
        } catch (error: OutOfMemoryError) {
            null
        } catch (error: Exception) {
            null
        }
    }

    /** 读取本地图片并转成给视觉模型用的 base64 + mime。调用方需在 IO 线程执行。 */
    fun readImageBase64(path: String): Pair<String, String>? {
        return try {
            val file = File(path)
            if (!file.isFile) return null
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return null
            val mime = when (file.extension.lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "bmp" -> "image/bmp"
                else -> "image/jpeg"
            }
            Base64.encodeToString(bytes, Base64.NO_WRAP) to mime
        } catch (error: Exception) {
            null
        }
    }

    fun readAttachmentText(path: String): String? = runCatching {
        File(path).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    }.getOrNull()

    fun deleteFiles(paths: Iterable<String>) {
        for (path in paths) {
            if (path.isBlank()) continue
            runCatching {
                val file = File(path)
                file.delete()
                // Attachment folders live under files/attachments/<id>/; drop the folder once its files are gone.
                val parent = file.parentFile
                if (parent != null && parent.name.length >= 16 && parent.parentFile?.name == "attachments") {
                    val rest = parent.listFiles()?.filterNot { it.name == "metadata.json" }.orEmpty()
                    if (rest.isEmpty()) {
                        parent.listFiles()?.forEach { it.delete() }
                        parent.delete()
                    }
                }
            }
        }
    }

    /** 孤儿文件清理的最小保留时长：刚导入、还没来得及写进消息的文件不碰。 */
    const val DEFAULT_ORPHAN_MIN_AGE_MS = 24L * 60 * 60 * 1000

    /**
     * 清理孤儿文件：attachments/、generated/ 与 images/（虚拟屏截图）里
     * - 不在 [referencedPaths]（所有会话消息的附件 / 生成图 / 截图路径）里；
     * - 也没有作为子串出现在 [rawPayloads]（读不出来的消息原始 JSON，保守起见整段文本包含路径即视为仍被引用）里；
     * - 且最后修改时间早于 `now - minAgeMs`（默认 24 小时）的文件。
     *
     * fork 会话会共享同一份附件 / 生成图 / 截图路径，删除会话时没法按引用计数安全删文件；
     * 启动后在后台按「全库存量引用」扫一遍最安全。调用方需在 IO 线程执行。
     *
     * @return 删除的文件数
     */
    suspend fun pruneOrphans(
        context: Context,
        referencedPaths: Set<String>,
        rawPayloads: List<String> = emptyList(),
        minAgeMs: Long = DEFAULT_ORPHAN_MIN_AGE_MS,
        now: Long = System.currentTimeMillis(),
    ): Int = withContext(Dispatchers.IO) {
        try {
            val cutoff = now - minAgeMs.coerceAtLeast(0L)
            val protectedPaths = referencedPaths.filter { it.isNotBlank() }.mapTo(HashSet()) { File(it).absolutePath }
            val payloads = rawPayloads.filter { it.isNotBlank() }
            var removed = 0
            // 只扫这几个目录的直接子文件 / 子目录（images/ 等可能还不存在，listFiles 返回 null 直接跳过）
            for (dir in listOf(attachmentsDir(context), generatedDir(context), imagesDir(context), deliveredDir(context))) {
                val files = dir.listFiles() ?: continue
                for (file in files) {
                    if (file.name.startsWith(".") || file.name == "index.json" || file.name == "index.json.tmp") continue
                    if (file.isDirectory) {
                        if (dir != attachmentsDir(context) && dir != deliveredDir(context)) continue
                        val children = file.listFiles() ?: continue
                        val modified = children.maxOfOrNull { it.lastModified() } ?: file.lastModified()
                        if (modified <= 0L || modified > cutoff) continue
                        val stillReferenced = children.any { child ->
                            child.absolutePath in protectedPaths || payloads.any { it.contains(child.absolutePath) }
                        }
                        if (stillReferenced) continue
                        val count = children.count { it.isFile }
                        if (file.deleteRecursively()) removed += count
                        continue
                    }
                    if (!file.isFile) continue
                    // 文件系统时间精度 / 时钟回拨：时间读不出来时宁可不删
                    val modified = file.lastModified()
                    if (modified <= 0L || modified > cutoff) continue
                    val path = file.absolutePath
                    if (path in protectedPaths) continue
                    if (payloads.any { it.contains(path) }) continue
                    if (file.delete()) removed++
                }
            }
            if (removed > 0) synchronized(generatedMemo) { generatedMemo.clear() }
            removed
        } catch (error: Exception) {
            0
        }
    }

    // ---------------------------------------------------------------- 工具函数

    /** 清空全部聊天附件、生成图、虚拟屏截图与模型交付文件（连同 attachments/index.json），返回删除的文件数。 */
    suspend fun clearAll(context: Context): Int = withContext(Dispatchers.IO) {
        var removed = 0
        for (dir in listOf(attachmentsDir(context), generatedDir(context), imagesDir(context), deliveredDir(context))) {
            val children = dir.listFiles() ?: continue
            for (child in children) {
                val count = if (child.isDirectory) child.walkBottomUp().count { it.isFile } else 1
                if (runCatching { child.deleteRecursively() }.getOrDefault(false)) removed += count
            }
        }
        synchronized(generatedMemo) { generatedMemo.clear() }
        removed
    }

    private fun readCapped(input: InputStream, limit: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            } ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        } catch (error: Exception) {
            uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        }
    }

    private fun querySize(resolver: ContentResolver, uri: Uri): Long? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0).takeIf { it >= 0 } else null
            }
        } catch (error: Exception) {
            null
        }
    }

    private fun guessMime(name: String): String = when (AttachmentTextRules.extensionOf(name)) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "heic", "heif" -> "image/heic"
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "doc" -> "application/msword"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "md", "markdown", "txt", "log", "csv", "tsv" -> "text/plain"
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs", "cjs", "ts", "tsx", "jsx" -> "text/javascript"
        "yaml", "yml" -> "application/yaml"
        else -> "application/octet-stream"
    }

    private const val MAX_IMAGE_BYTES = 40L * 1024 * 1024
}