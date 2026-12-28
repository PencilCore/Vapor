// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.pencilcore.vapor.core.privacy.ExportRedactionLevel
import com.pencilcore.vapor.core.privacy.ExportRedactor
import studio.unl.vapor.Conversation

/** 一次导出的结果：用于提示的展示名与位置，以及通过 FileProvider 分享用的 Uri（可能为空）。 */
data class ConversationExportResult(
    val displayName: String,
    val locationLabel: String,
    val shareUri: Uri?,
    val mimeType: String,
)

/**
 * 对话导出落盘：
 * - 主副本写入公共下载目录 `Download/Vapor/`（Android 10+ 走 MediaStore，不需要存储权限）；
 * - 同时在应用缓存 `cacheDir/exports/` 留一份，经 FileProvider 交给系统分享面板发给其它应用。
 */
internal object ConversationExportStore {
    private const val DOWNLOAD_SUBDIR = "Vapor"
    private const val CACHE_SUBDIR = "exports"

    suspend fun export(
        context: Context,
        conversation: Conversation,
        format: ConversationExportFormat,
        exportedAt: Long = System.currentTimeMillis(),
        level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
    ): ConversationExportResult? = withContext(Dispatchers.IO) {
        runCatching {
            val content = renderConversationExport(conversation, format, exportedAt, level)
            // 文件名也可能带敏感信息（例如标题里就有手机号/密码），按同一档位脱敏后再拼。
            val safeTitle = ExportRedactor.apply(conversation.title, level)
            val fileName = conversationExportFileName(safeTitle, exportedAt, format)
            val location = saveToDownloads(context.applicationContext, fileName, format.mimeType, content)
            val cached = writeCacheFile(context.applicationContext, fileName, content)
            val uri = cached?.let { file ->
                runCatching {
                    FileProvider.getUriForFile(context.applicationContext, "${context.packageName}.fileprovider", file)
                }.getOrNull()
            }
            ConversationExportResult(
                displayName = fileName,
                locationLabel = location,
                shareUri = uri,
                mimeType = format.mimeType,
            )
        }.getOrNull()
    }

    /** 导出会话诊断日志（.log）：写入 下载/Vapor/，同时在缓存里留一份供分享。 */
    suspend fun exportSessionLog(
        context: Context,
        conversation: Conversation,
        exportedAt: Long = System.currentTimeMillis(),
        level: ExportRedactionLevel = ExportRedactionLevel.Secrets,
    ): ConversationExportResult? = withContext(Dispatchers.IO) {
        runCatching {
            val content = renderSessionLog(conversation, exportedAt, level)
            val safeTitle = ExportRedactor.apply(conversation.title, level)
            val fileName = sessionLogFileName(safeTitle, exportedAt)
            val mimeType = "text/plain"
            val location = saveToDownloads(context.applicationContext, fileName, mimeType, content)
            val cached = writeCacheFile(context.applicationContext, fileName, content)
            val uri = cached?.let { file ->
                runCatching {
                    FileProvider.getUriForFile(context.applicationContext, "${context.packageName}.fileprovider", file)
                }.getOrNull()
            }
            ConversationExportResult(
                displayName = fileName,
                locationLabel = location,
                shareUri = uri,
                mimeType = mimeType,
            )
        }.getOrNull()
    }

    /** 调起系统分享面板；设备上没有可接收的应用时返回 false。 */
    fun share(context: Context, result: ConversationExportResult, chooserTitle: String): Boolean {
        val uri = result.shareUri ?: return false
        val send = Intent(Intent.ACTION_SEND).apply {
            type = result.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, result.displayName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(chooser) }.isSuccess
    }

    /** 写入公共下载目录；返回给用户看的位置说明。 */
    private fun saveToDownloads(context: Context, fileName: String, mimeType: String, content: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBDIR)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                val written = runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                        true
                    } ?: false
                }.getOrDefault(false)
                if (written) {
                    val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    runCatching { resolver.update(uri, done, null, null) }
                    return "下载/$DOWNLOAD_SUBDIR/$fileName"
                }
                runCatching { resolver.delete(uri, null, null) }
            }
        }
        // Android 9 及以下（或 MediaStore 写入失败）退回应用专属外部目录，无需存储权限。
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_SUBDIR)
        dir.mkdirs()
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        return file.absolutePath
    }

    private fun writeCacheFile(context: Context, fileName: String, content: String): File? = runCatching {
        val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        // 只保留最近若干份导出缓存，避免每次导出都堆积在缓存目录里。
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(8)?.forEach { it.delete() }
        File(dir, fileName).also { it.writeText(content, Charsets.UTF_8) }
    }.getOrNull()
}