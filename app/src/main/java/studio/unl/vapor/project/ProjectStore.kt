// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.project

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import studio.unl.vapor.attachments.AttachmentLibrary

/** 项目条目（UI 与业务层共用）。 */
data class Project(
    val id: String,
    val name: String,
    val icon: String = "📁",
    val description: String = "",
    /** 项目指令：注入该项目下所有会话的系统提示词。 */
    val instructions: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

/** 项目文件夹里的一个文件（由 AttachmentLibrary 项目记录派生）。 */
data class ProjectFile(
    val id: String,
    val projectId: String,
    val name: String,
    val relativePath: String,
    val sizeBytes: Long,
    val mimeType: String,
    val isImage: Boolean,
    val modifiedAt: Long,
    val localPath: String,
    val sandboxPath: String,
)

data class ProjectImportResult(
    val imported: Int,
    val failed: Int,
    val errors: List<String> = emptyList(),
)

/**
 * 项目独立文件夹管理：
 * - 每个项目对应应用私有目录 `files/projects/<projectId>/`，根目录本身就是工作区；
 * - 用户导入的项目资料、模型 / 终端生成的文件都落在这里；
 * - 文件清单由目录扫描得到，并同步登记到 AttachmentLibrary（projectId 标记归属），现有 file_* 工具可直接读取；
 * - 删除项目时默认只由 ViewModel 删除数据库行，是否删目录由用户确认后调用 [deleteProjectDir]。
 */
class ProjectStore(
    context: Context,
    private val library: AttachmentLibrary,
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    private val projectsRoot: File
        get() = File(appContext.filesDir, "projects").apply { mkdirs() }

    fun rootDir(): File = projectsRoot

    /** 生成稳定的项目 id；同时作为文件夹名，只允许字母数字下划线短横线。 */
    fun newProjectId(now: Long = System.currentTimeMillis()): String =
        "proj_" + now.toString(36) + "_" + UUID.randomUUID().toString().replace("-", "").take(6)

    /** 项目文件夹（必要时创建）。目录名只接受安全字符，避免路径穿越。 */
    fun directory(projectId: String): File {
        val safe = projectId.trim()
        require(safe.isNotEmpty() && safe.length <= 96 && safe.all { it.isLetterOrDigit() || it == '_' || it == '-' }) {
            "非法项目 id：$projectId"
        }
        return File(projectsRoot, safe).apply { mkdirs() }
    }

    /** 扫描项目文件夹并同步索引；返回按相对路径排序的项目文件列表。 */
    fun syncFiles(projectId: String): List<ProjectFile> {
        val dir = directory(projectId)
        synchronized(lock) {
            val discovered = ArrayList<Pair<File, String>>()
            dir.walkTopDown()
                .onEnter { it.name == dir.name || !it.name.startsWith(".") }
                .filter { file ->
                    file.isFile && !file.name.startsWith(".") &&
                        file.relativeTo(dir).invariantSeparatorsPath.count { it == '/' } <= 4
                }
                .take(MAX_FILES)
                .forEach { file ->
                    val rel = file.relativeTo(dir).invariantSeparatorsPath
                    if (rel.isNotBlank()) discovered += file to rel
                }
            val records = LinkedHashMap<String, ProjectFile>()
            for ((file, rel) in discovered) {
                val mime = mimeTypeOf(file)
                val record = library.registerProjectFile(projectId, file, rel, mime) ?: continue
                records[record.id] = ProjectFile(
                    id = record.id,
                    projectId = projectId,
                    name = file.name,
                    relativePath = rel,
                    sizeBytes = record.sizeBytes,
                    mimeType = record.mimeType,
                    isImage = record.isImage,
                    modifiedAt = file.lastModified(),
                    localPath = file.absolutePath,
                    sandboxPath = record.sandboxPath,
                )
            }
            // 清掉磁盘上已不存在的项目记录（终端里 rm 掉的文件下次打开也不应再出现在清单里）。
            val stale = library.listProject(projectId).filter { it.id !in records.keys }
            stale.forEach { library.remove(it.id) }
            return records.values.sortedBy { it.relativePath.lowercase() }
        }
    }

    /** 把系统文件选择器选中的文件复制到项目根目录，重名自动改成 `name (2).ext`。 */
    fun importUris(projectId: String, uris: List<Uri>): ProjectImportResult {
        val dir = directory(projectId)
        var imported = 0
        var failed = 0
        val errors = ArrayList<String>()
        for (uri in uris) {
            val display = queryDisplayName(uri).orEmpty().ifBlank { uri.lastPathSegment ?: "file" }
            val safeName = sanitizeFileName(display)
            val target = uniqueFile(dir, safeName)
            val temp = File(dir, ".import_${UUID.randomUUID().toString().take(8)}.tmp")
            val ok = runCatching {
                val input = appContext.contentResolver.openInputStream(uri) ?: error("无法打开文件")
                input.use { source ->
                    FileOutputStream(temp).use { dest -> source.copyTo(dest, 64 * 1024) }
                }
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                true
            }.getOrElse { e ->
                temp.delete()
                errors += "${display}: ${e.message ?: e.javaClass.simpleName}"
                false
            }
            if (ok) imported++ else failed++
        }
        if (imported > 0) syncFiles(projectId)
        return ProjectImportResult(imported = imported, failed = failed, errors = errors)
    }

    fun deleteFile(projectId: String, fileId: String): Boolean {
        val record = library.get(fileId) ?: return false
        if (record.projectId != projectId) return false
        val dir = directory(projectId).canonicalFile
        val file = File(record.localPath).canonicalFile
        if (file.path != dir.path && !file.path.startsWith(dir.path + File.separator)) return false
        val deleted = runCatching { file.delete() }.getOrDefault(false)
        library.remove(fileId)
        return deleted || !file.exists()
    }

    /** 删除项目文件夹及其中全部文件，并从附件库移除该项目的文件记录；不碰任何会话数据。 */
    fun deleteProjectDir(projectId: String) {
        val dir = directory(projectId)
        val safe = dir.canonicalFile
        val root = projectsRoot.canonicalFile
        if (safe.path == root.path) return // 防御：绝不删 projects 根目录本身
        if (safe.path.startsWith(root.path + File.separator)) {
            runCatching { safe.deleteRecursively() }
        }
        library.removeProject(projectId)
    }

    /** 清空全部项目文件夹与文件记录（清空全部聊天数据时调用）。 */
    fun clearAll() {
        synchronized(lock) {
            runCatching { projectsRoot.deleteRecursively() }
            projectsRoot.mkdirs()
            library.removeAllProjectFiles()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun sanitizeFileName(raw: String): String {
        val clean = raw.replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
            .trim('.')
            .take(120)
            .ifBlank { "file" }
        return clean
    }

    private fun uniqueFile(dir: File, name: String): File {
        val first = File(dir, name)
        if (!first.exists()) return first
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 2
        while (true) {
            val candidate = File(dir, "$base ($index)$ext")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    private fun mimeTypeOf(file: File): String {
        val fromResolver = runCatching {
            appContext.contentResolver.getType(Uri.fromFile(file))
        }.getOrNull()
        if (!fromResolver.isNullOrBlank()) return fromResolver
        return when (file.extension.lowercase()) {
            "txt", "md", "log", "csv", "json", "xml", "yaml", "yml" -> "text/plain"
            "pdf" -> "application/pdf"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "doc", "docx" -> "application/msword"
            "xls", "xlsx" -> "application/vnd.ms-excel"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    private companion object {
        const val MAX_FILES = 1000
    }
}