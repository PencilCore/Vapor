// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.attachments

import android.content.Context
import android.graphics.BitmapFactory
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import studio.unl.vapor.chat.ATTACHMENT_KIND_IMAGE
import studio.unl.vapor.chat.ChatAttachment
import studio.unl.vapor.chat.formatAttachmentSize

/**
 * Local-first attachment registry: files stay in the app private sandbox, only metadata is handed to the model.
 * Originals are copied to files/attachments/<id>/original.<ext>; metadata is persisted in index.json so ids survive restarts.
 */
@Serializable
data class AttachmentRecord(
    val id: String,
    val kind: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val width: Int = 0,
    val height: Int = 0,
    val source: String = "user",
    /** Canonical original file under files/attachments/<id>/original.<ext>. */
    val localPath: String,
    /** Optional scaled/decoded derivative used for vision/OCR; empty when the original is directly usable. */
    val processedPath: String = "",
    val originalPath: String = "",
    val textChars: Int = 0,
    val createdAt: Long = 0L,
    /** 非空表示这是项目文件夹里的文件（projectId 归属该文件，便于按项目隔离与删除）。 */
    val projectId: String = "",
    /** 项目文件在沙盒里的展示路径（files/projects/<projectId>/<relativePath>）；普通附件留空。 */
    val sandboxPathOverride: String = "",
) {
    val isImage: Boolean get() = kind == ATTACHMENT_KIND_IMAGE
    val processedFile: File get() = File(processedPath.ifBlank { localPath })
    val originalFile: File get() = File(originalPath.ifBlank { localPath })
    val sandboxPath: String
        get() {
            if (sandboxPathOverride.isNotBlank()) return sandboxPathOverride
            val file = originalFile
            val ext = file.extension.lowercase().takeIf { it.isNotBlank() } ?: "bin"
            return "files/attachments/$id/original.$ext"
        }
}

/**
 * Registers imported file attachments and builds the compact manifest injected into the prompt.
 * Images are delivered directly with the user message and are not listed here; for files the manifest
 * carries id, name, mime, size, sandbox path and dimensions only — no file body is copied into context.
 */
class AttachmentLibrary(private val context: Context) {
    private val lock = Any()
    private val records = LinkedHashMap<String, AttachmentRecord>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val rootDir: File
        get() = File(context.filesDir, "attachments").apply { mkdirs() }

    private val indexPath: File
        get() = File(rootDir, "index.json")

    init {
        loadPersisted()
    }

    private fun loadPersisted() {
        val loaded = runCatching {
            if (!indexPath.isFile) return@runCatching emptyList()
            json.decodeFromString<List<AttachmentRecord>>(indexPath.readText(Charsets.UTF_8))
        }.getOrNull().orEmpty()
        if (loaded.isNotEmpty()) {
            synchronized(lock) {
                loaded.forEach { rec ->
                    if (rec.originalFile.isFile || rec.processedFile.isFile) records[rec.id] = rec
                }
            }
        }
        if (synchronized(lock) { records.isEmpty() }) {
            // Recover from per-entry metadata.json if the top-level index was lost.
            val dirs = rootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
            for (dir in dirs) {
                val meta = File(dir, "metadata.json")
                if (!meta.isFile) continue
                val rec = runCatching { json.decodeFromString<AttachmentRecord>(meta.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
                if (rec.originalFile.isFile || rec.processedFile.isFile) {
                    synchronized(lock) { records[rec.id] = rec }
                }
            }
            if (synchronized(lock) { records.isNotEmpty() }) persistIndex()
        }
    }

    private fun persistIndex() {
        val snapshot = synchronized(lock) { records.values.toList() }
        runCatching {
            val tmp = File(rootDir, "index.json.tmp")
            tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
            if (!tmp.renameTo(indexPath)) {
                indexPath.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun persistMeta(record: AttachmentRecord) {
        if (record.projectId.isNotBlank()) return // 项目文件以 files/projects/<id>/ 为唯一真相，不在 attachments/ 下留空壳目录。
        runCatching {
            val dir = File(rootDir, record.id).apply { mkdirs() }
            File(dir, "metadata.json").writeText(json.encodeToString(record), Charsets.UTF_8)
        }
    }

    /** Index an imported attachment, copying its original into files/attachments/<id>/original.<ext>. */
    fun register(attachment: ChatAttachment, source: String = "user"): AttachmentRecord? {
        val rawId = attachment.id.ifBlank { sha256Hex(attachment.name.toByteArray()) }
        val safeId = rawId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
        if (safeId.isBlank() || safeId == "." || safeId == "..") return null
        val dir = File(rootDir, safeId).apply { mkdirs() }

        val localFile = File(attachment.localPath)
        val explicitOriginal = attachment.originalPath.takeIf { it.isNotBlank() }?.let(::File)
        val sourceOriginal = explicitOriginal?.takeIf { it.isFile } ?: localFile.takeIf { it.isFile } ?: return null
        val preferredExt = extensionFor(attachment.name, attachment.mimeType)
        val sourceExt = sourceOriginal.extension.lowercase()
        val originalExt = when {
            explicitOriginal?.isFile == true && sourceExt.isNotBlank() -> sourceExt
            attachment.originalPath.isBlank() && sourceExt.isNotBlank() && sourceExt != preferredExt -> sourceExt
            preferredExt.isNotBlank() -> preferredExt
            sourceExt.isNotBlank() -> sourceExt
            else -> "bin"
        }
        val canonicalOriginal = File(dir, "original.$originalExt")
        if (canonicalOriginal.absolutePath != sourceOriginal.absolutePath) {
            runCatching {
                if (!canonicalOriginal.isFile || canonicalOriginal.length() != sourceOriginal.length()) {
                    sourceOriginal.copyTo(canonicalOriginal, overwrite = true)
                }
            }
        }
        if (!canonicalOriginal.isFile) return null

        val processedExt = localFile.extension.lowercase().filter { it.isLetterOrDigit() }
        var processedFile: File? = null
        if (localFile.isFile && localFile.absolutePath != canonicalOriginal.absolutePath) {
            val dest = File(dir, "processed.${processedExt.ifBlank { "bin" }}")
            runCatching {
                if (!dest.isFile || dest.length() != localFile.length()) {
                    localFile.copyTo(dest, overwrite = true)
                }
            }
            if (dest.isFile) processedFile = dest
        }

        val originalBytes = runCatching { canonicalOriginal.readBytes() }.getOrNull() ?: return null
        val sha = sha256Hex(originalBytes)
        var width = attachment.width
        var height = attachment.height
        if ((width <= 0 || height <= 0) && isRasterImage(attachment.name, attachment.mimeType, originalExt)) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsFile = processedFile ?: canonicalOriginal
            BitmapFactory.decodeFile(boundsFile.absolutePath, bounds)
            width = bounds.outWidth.coerceAtLeast(0)
            height = bounds.outHeight.coerceAtLeast(0)
        }
        val record = AttachmentRecord(
            id = safeId,
            kind = attachment.kind,
            name = sanitizeName(attachment.name),
            mimeType = attachment.mimeType.ifBlank { "application/octet-stream" },
            sizeBytes = originalBytes.size.toLong(),
            sha256 = sha,
            width = width,
            height = height,
            source = source,
            localPath = canonicalOriginal.absolutePath,
            processedPath = processedFile?.absolutePath.orEmpty(),
            originalPath = canonicalOriginal.absolutePath,
            textChars = attachment.textChars,
            createdAt = System.currentTimeMillis(),
        )
        synchronized(lock) { records[record.id] = record }
        persistMeta(record)
        persistIndex()
        return record
    }

    fun get(id: String?): AttachmentRecord? {
        if (id.isNullOrBlank()) return null
        synchronized(lock) { records[id] }?.let { return it }
        // Lazy rehydrate if the process forgot this id but metadata exists on disk.
        val meta = File(File(rootDir, id), "metadata.json")
        if (!meta.isFile) return null
        val rec = runCatching { json.decodeFromString<AttachmentRecord>(meta.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        if (rec.originalFile.isFile || rec.processedFile.isFile) {
            synchronized(lock) { records[rec.id] = rec }
            return rec
        }
        return null
    }

    fun listAll(): List<AttachmentRecord> = synchronized(lock) { records.values.toList() }

    // ---- 项目文件（files/projects/<projectId>/ 为唯一真相，不复制到 attachments/） ----

    fun listProject(projectId: String): List<AttachmentRecord> =
        synchronized(lock) { records.values.filter { it.projectId == projectId } }

    /**
     * 把项目文件夹里的一个真实文件登记成附件记录，供现有 file_* 工具读取。
     * id 由 projectId + 相对路径稳定生成；文件未变化（大小相同且记录已存在）时直接复用旧记录。
     */
    fun registerProjectFile(projectId: String, file: File, relativePath: String, mimeType: String): AttachmentRecord? {
        if (projectId.isBlank() || !file.isFile) return null
        val cleanRel = relativePath.replace('\\', '/').trimStart('/')
        if (cleanRel.isEmpty() || cleanRel.split('/').any { it == ".." || it.isBlank() }) return null
        val id = "proj_" + sha256Hex("$projectId/$cleanRel".toByteArray()).take(24)
        val existing = synchronized(lock) { records[id] }
        if (existing != null &&
            existing.projectId == projectId &&
            existing.localPath == file.absolutePath &&
            existing.sizeBytes == file.length()
        ) {
            return existing
        }
        val ext = file.extension.lowercase()
        val image = isRasterImage(file.name, mimeType, ext)
        var width = 0
        var height = 0
        if (image) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            width = bounds.outWidth.coerceAtLeast(0)
            height = bounds.outHeight.coerceAtLeast(0)
        }
        val record = AttachmentRecord(
            id = id,
            kind = if (image) ATTACHMENT_KIND_IMAGE else "file",
            name = sanitizeName(file.name),
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            sizeBytes = file.length(),
            sha256 = runCatching { sha256Hex(file.readBytes()) }.getOrDefault(""),
            width = width,
            height = height,
            source = "project",
            localPath = file.absolutePath,
            processedPath = "",
            originalPath = file.absolutePath,
            textChars = 0,
            createdAt = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
            projectId = projectId,
            sandboxPathOverride = "files/projects/$projectId/$cleanRel",
        )
        synchronized(lock) { records[record.id] = record }
        persistIndex()
        return record
    }

    fun remove(id: String): Boolean {
        val removed = synchronized(lock) { records.remove(id) != null }
        if (removed) persistIndex()
        return removed
    }

    fun removeProject(projectId: String) {
        val removed = synchronized(lock) {
            val ids = records.values.filter { it.projectId == projectId }.map { it.id }
            ids.forEach { records.remove(it) }
            ids.isNotEmpty()
        }
        if (removed) persistIndex()
    }

    fun removeAllProjectFiles() {
        val removed = synchronized(lock) {
            val ids = records.values.filter { it.projectId.isNotBlank() }.map { it.id }
            ids.forEach { records.remove(it) }
            ids.isNotEmpty()
        }
        if (removed) persistIndex()
    }

    /** 清空附件库内存索引并删掉索引文件（文件本体由 AttachmentStore.clearAll 一并清理）。 */
    fun clear() {
        synchronized(lock) { records.clear() }
        runCatching { indexPath.delete() }
    }

    /**
     * [projectScope] 为当前会话所属项目：null 时只返回普通附件；
     * 非 null 时返回普通附件 + 该项目自己的文件，绝不返回其他项目的文件。
     */
    fun search(query: String, mime: String? = null, projectScope: String? = null): List<AttachmentRecord> {
        val needle = query.trim().lowercase()
        val mimeNeedle = mime?.trim()?.lowercase()
        return listAll().filter { record ->
            val scoped = record.projectId.isBlank() || record.projectId == projectScope
            val matchesName = needle.isEmpty() || record.name.lowercase().contains(needle) ||
                record.sandboxPath.lowercase().contains(needle)
            val matchesMime = mimeNeedle == null || record.mimeType.lowercase().contains(mimeNeedle)
            scoped && matchesName && matchesMime
        }
    }

    /**
     * Register the turn's file attachments and render the manifest block injected into the user prompt.
     * Image attachments are sent directly as image content and are skipped here.
     * No body text, no original image data is included; the model calls attachment tools on demand.
     */
    fun manifestBlock(attachments: List<ChatAttachment>): String {
        val registered = attachments.filterNot { it.isImage }.mapNotNull { register(it) }
        if (registered.isEmpty()) return ""
        val lines = registered.map { record ->
            val dims = if (record.isImage && record.width > 0 && record.height > 0) {
                " | dimensions=${record.width}x${record.height}"
            } else {
                ""
            }
            "- id=${record.id} | name=${record.name} | mime=${record.mimeType} | " +
                "size=${formatAttachmentSize(record.sizeBytes)} | path=${record.sandboxPath}$dims | " +
                "sha256=${record.sha256.take(16)}"
        }
        return buildString {
            appendLine("Attached files are kept on this device; only this manifest is visible. Do not assume their content.")
            appendLine("Read them on demand with file_info, file_read, doc_extract, ocr or file_search.")
            lines.forEach { appendLine(it) }
        }.trimEnd()
    }

    /**
     * 项目文件清单（只给元数据，不塞正文）：每轮作为临时上下文注入，文件变化时下一轮自动刷新。
     * 这里只列当前项目的文件，避免跨项目泄漏。
     */
    fun projectManifestBlock(projectId: String): String {
        val records = listProject(projectId).sortedBy { it.sandboxPath }
        if (records.isEmpty()) return "Project folder: files/projects/$projectId/ (empty)"
        return buildString {
            appendLine("Project folder: files/projects/$projectId/")
            appendLine("Project files below are stored locally on this device; only metadata is visible now. Read them on demand with file_info, file_read, doc_extract, ocr or file_search.")
            records.forEach { record ->
                val dims = if (record.isImage && record.width > 0 && record.height > 0) {
                    " | dimensions=${record.width}x${record.height}"
                } else {
                    ""
                }
                appendLine(
                    "- id=${record.id} | name=${record.name} | mime=${record.mimeType} | " +
                        "size=${formatAttachmentSize(record.sizeBytes)} | path=${record.sandboxPath}$dims",
                )
            }
        }.trimEnd()
    }

    companion object {
        private val RASTER_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif")

        /** Strip control / newline characters and truncate the display name used in manifests and tool results. */
        fun sanitizeName(name: String): String {
            val clean = name.replace(Regex("[\\r\\n\\u0000]"), " ").trim()
            return clean.take(128).ifBlank { "attachment" }
        }

        internal fun extensionFor(name: String, mimeType: String): String {
            val fromName = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }
            if (fromName.isNotBlank()) return fromName
            val mime = mimeType.lowercase().substringBefore(';').trim()
            return when {
                mime == "image/jpeg" || mime == "image/jpg" -> "jpg"
                mime.startsWith("image/") -> mime.substringAfter('/').filter { it.isLetterOrDigit() }
                mime == "application/pdf" -> "pdf"
                mime.contains("wordprocessingml.document") -> "docx"
                mime.contains("spreadsheetml.sheet") -> "xlsx"
                mime.startsWith("text/") -> "txt"
                else -> "bin"
            }
        }

        private fun isRasterImage(name: String, mimeType: String, ext: String): Boolean =
            mimeType.lowercase().startsWith("image/") || ext in RASTER_EXTENSIONS || name.substringAfterLast('.', "").lowercase() in RASTER_EXTENSIONS

        internal fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}