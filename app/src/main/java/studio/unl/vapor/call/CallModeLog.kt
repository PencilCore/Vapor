// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.call

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 实时语音操控模式的时间线日志（内存环形缓冲 + 导出文件）：
 * 每条都带「进入模式后的相对毫秒」，用来一眼看出每一步多慢多快：
 * 收音启动 → VAD 首次检测到说话 → 中间字幕 → 静音收尾 → 转写定稿 → 提交 → 模型首字思考 →
 * 下发前台屏幕工具（耗时）→ 最终文本 → TTS 开始/结束 → 重新开始监听 的每一段时间。
 */
internal object CallModeLog {
    private const val MAX_LINES = 4000
    private const val TAG = "VaporCall"

    private val lines = ArrayDeque<String>()
    private val clockFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    private var startedAt = 0L
    private var modeStartedWall = 0L
    private var header = ""
    @Volatile
    var lastExportLabel: String = ""
        private set

    fun reset(headerLine: String) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            lines.clear()
            startedAt = now
            modeStartedWall = now
            header = headerLine
        }
        log("MODE", "进入实时语音操控模式｜$headerLine")
    }

    fun log(tag: String, message: String) {
        val now = System.currentTimeMillis()
        val start = if (startedAt == 0L) now else startedAt
        val rel = (now - start).coerceAtLeast(0L)
        val wall = clockFormat.get()?.format(Date(now)) ?: ""
        val line = "%s  +%6dms  [%s] %s".format(Locale.US, wall, rel, tag, message.replace('\n', ' '))
        synchronized(this) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        runCatching { android.util.Log.i(TAG, line) }
    }

    fun elapsedMs(): Long = if (startedAt == 0L) 0L else (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)

    fun dump(): String {
        val body = synchronized(this) { lines.joinToString("\n") }
        val generated = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            appendLine("Vapor 实时语音操控模式 · 时间线日志")
            appendLine("导出时间：$generated")
            appendLine("模型/配置：$header")
            appendLine("说明：每行 +Nms = 进入该模式后的相对时间；ASR=语音识别，VAD=人声检测，TREE=界面树，TOOL=前台屏幕工具，TTS=播报")
            appendLine("—".repeat(48))
            appendLine(body)
        }
    }

    /**
     * 导出日志：写一份到公共「下载/Vapor/」目录（Android 10+ 走 MediaStore，不需要存储权限），
     * 并在 cache/exports 留一份供系统分享面板发给其它应用。返回（给人看的位置说明, 可分享的缓存文件）。
     */
    fun export(context: Context): Pair<String, File>? {
        val app = context.applicationContext
        val content = dump()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val fileName = "Vapor-voice-control-$stamp.log"
        val mime = "text/plain"
        return runCatching {
            val location = saveToDownloads(app, fileName, mime, content)
            val cacheDir = File(app.cacheDir, "exports").apply { mkdirs() }
            cacheDir.listFiles()?.filter { it.name.startsWith("Vapor-voice-control-") }
                ?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }
            val cached = File(cacheDir, fileName).also { it.writeText(content, Charsets.UTF_8) }
            lastExportLabel = location
            location to cached
        }.getOrNull()
    }

    /** 调起系统分享面板；没有可分享的应用时返回 false。 */
    fun share(context: Context, file: File, chooserTitle: String = "分享语音操控日志"): Boolean {
        val app = context.applicationContext
        val uri = runCatching {
            FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
        }.getOrNull() ?: return false
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { app.startActivity(chooser) }.isSuccess
    }

    private fun saveToDownloads(context: Context, fileName: String, mimeType: String, content: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Vapor")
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
                    return "下载/Vapor/$fileName"
                }
                runCatching { resolver.delete(uri, null, null) }
            }
        }
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Vapor").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content, Charsets.UTF_8)
        return file.absolutePath
    }
}