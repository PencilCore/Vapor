// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 角色卡导出：V2 JSON + 带 chara 块的 PNG 写到 Download/Vapor，并把 PNG 经 FileProvider 交给系统分享。 */
internal object CharacterCardFiles {
    private const val DOWNLOAD_SUBDIR = "Vapor"
    private const val CACHE_SUBDIR = "exports"

    suspend fun export(context: Context, persona: Persona): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val json = CharacterCard.buildV2Json(persona)
            val baseName = persona.name.trim().ifBlank { "character" }
                .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").take(40)
            val stamp = System.currentTimeMillis()
            val pngName = "$baseName-$stamp.png"
            val jsonName = "$baseName-$stamp.json"
            val pngBytes = CharacterCard.embedInPng(avatarPngBytes(persona), json)
            saveBytes(app, pngName, "image/png", pngBytes)
            saveBytes(app, jsonName, "application/json", json.toByteArray(Charsets.UTF_8))
            // 缓存一份给分享面板。
            val cached = runCatching {
                val dir = File(app.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
                dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach { it.delete() }
                File(dir, pngName).also { it.writeBytes(pngBytes) }
            }.getOrNull()
            val uri: Uri? = cached?.let { file ->
                runCatching { FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file) }.getOrNull()
            }
            if (uri != null) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, pngName)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(send, "分享角色卡").apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(chooser) }
            }
            true
        }.getOrDefault(false)
    }

    /** 取头像 PNG 字节；没有头像时生成一张纯色小图作为卡片底图。 */
    private fun avatarPngBytes(persona: Persona): ByteArray {
        val path = persona.avatarImage
        if (path.isNotBlank()) {
            val file = File(path)
            if (file.exists()) {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                if (bytes != null && bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return bytes
            }
        }
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(64, 72, 82))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun saveBytes(context: Context, fileName: String, mimeType: String, bytes: ByteArray) {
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
                val ok = runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        true
                    } ?: false
                }.getOrDefault(false)
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                runCatching { resolver.update(uri, done, null, null) }
                if (ok) return
            }
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), DOWNLOAD_SUBDIR).apply { mkdirs() }
        runCatching { File(dir, fileName).writeBytes(bytes) }
    }
}