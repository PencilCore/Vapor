// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.pencilcore.vapor.data.VaporDatabase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 备份清单（zip 内 manifest.json）。 */
data class BackupManifest(
    val formatVersion: Int,
    val createdAt: Long,
    val appVersion: String,
    val dbVersion: Int,
)

sealed interface BackupStageResult {
    data class Ready(val manifest: BackupManifest, val fileCount: Int, val bytes: Long) : BackupStageResult
    data class Failed(val message: String) : BackupStageResult
}

data class BackupExportResult(
    val fileName: String,
    val locationLabel: String,
    val bytes: Long,
    /** 因权限不足或读取失败被跳过的条目（zip 内路径），导出仍算成功。 */
    val skipped: List<String> = emptyList(),
)

/**
 * 全量备份与恢复（本机用户数据，不含 API Key 等隐私保险箱）。
 *
 * 备份 zip 结构：
 * ```
 * manifest.json                          { format: "vapor-backup", formatVersion: 2, createdAt, appVersion, dbVersion }
 * databases/vapor.db (+ -wal / -shm)     导出前先 PRAGMA wal_checkpoint(TRUNCATE)，保证主库文件是完整快照
 * shared_prefs/[*].xml                     除 vapor_privacy_vault.xml 外的全部偏好（设置 / 人格 / 会话状态等）
 * files/{attachments,generated,images,memories,knowledge,skills,personas,learn,projects}/...  （projects/ 自 formatVersion 2 起备份）
 * ```
 *
 * 恢复分两步，避免在进程运行中直接覆盖正在使用的数据库与偏好：
 * 1. [stageRestore]：校验收到的 zip（格式 / 清单版本 / 数据库版本 / 路径穿越）并解压到 `filesDir/restore_staging/payload`；
 *    此时还没动任何现有数据，用户取消可直接 [discardStagedRestore]。
 * 2. 用户确认后 [commitStagedRestore] 写 READY 标记，再 [restartApp] 杀进程重启；
 *    新进程在 [VaporApplication.onCreate] 最前面、任何 SharedPreferences / Room 访问之前调用 [applyPendingRestoreIfAny] 落盘替换。
 */
object VaporBackup {
    const val FORMAT = "vapor-backup"
    const val FORMAT_VERSION = 2

    /** 备份 / 恢复的用户内容目录（相对 filesDir）。linux / tts / terminal / models / wake 等可再生成或设备相关的不备份。 */
    val CONTENT_DIRS: List<String> = listOf("attachments", "generated", "images", "delivered", "memories", "knowledge", "skills", "personas", "learn", "projects")

    private const val EXCLUDED_PREF = "vapor_privacy_vault.xml"
    private const val STAGING_DIR = "restore_staging"
    private const val PAYLOAD_DIR = "payload"
    private const val READY_MARKER = "READY"
    private const val LAST_APPLIED_FILE = "last_restore_applied"
    private const val DOWNLOAD_SUBDIR = "Vapor"
    private const val REQUEST_CODE_RESTART = 0x5641
    private const val MAX_STAGE_BYTES = 2L * 1024 * 1024 * 1024
    private const val MAX_STAGE_ENTRIES = 50_000

    private class RestoreException(message: String) : Exception(message)

    // ---------------------------------------------------------------- 导出

    /** 导出全量备份到公共下载目录 `Download/Vapor/vapor-backup-*.zip`（Android 9 及以下退回应用专属外部目录）。 */
    suspend fun exportBackup(context: Context): Result<BackupExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            // 先把 WAL 合并回主库，保证 zip 里的 vapor.db 本身是一致快照（即使 checkpoint 失败也还会把 -wal 一起打进去）。
            runCatching {
                val db = VaporDatabase.create(app)
                db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            }
            val now = System.currentTimeMillis()
            val fileName = "vapor-backup-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now)) + ".zip"
            val workDir = File(app.cacheDir, "backups").apply { mkdirs() }
            val zipFile = File(workDir, fileName)
            val skipped = ArrayList<String>()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                val manifest = buildManifest(app, now)
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                val dataDir = app.filesDir.parentFile ?: File(app.applicationInfo.dataDir)
                val dbDir = File(dataDir, "databases")
                for (name in listOf(VaporDatabase.NAME, VaporDatabase.NAME + "-wal", VaporDatabase.NAME + "-shm")) {
                    val file = File(dbDir, name)
                    if (file.isFile) addFileToZip(zos, file, "databases/$name")
                }

                val prefsDir = File(dataDir, "shared_prefs")
                prefsDir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".xml") && it.name != EXCLUDED_PREF }
                    ?.sortedBy { it.name }
                    ?.forEach { file -> addFileToZip(zos, file, "shared_prefs/${file.name}") }

                for (dir in CONTENT_DIRS) {
                    val root = File(app.filesDir, dir)
                    if (!root.isDirectory) continue
                    val files = runCatching {
                        root.walkTopDown()
                            .filter { it.isFile }
                            .sortedBy { it.relativeTo(root).path }
                            .toList()
                    }.getOrDefault(emptyList())
                    for (file in files) {
                        val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
                        val entryName = "files/$dir/$relative"
                        // 单个文件打不开（例如属主/权限不对导致 EACCES）只跳过它，不能让整份备份失败。
                        val input = runCatching { file.inputStream() }.getOrNull()
                        if (input == null) {
                            skipped += entryName
                            continue
                        }
                        input.use { stream ->
                            zos.putNextEntry(ZipEntry(entryName))
                            stream.copyTo(zos, 64 * 1024)
                            zos.closeEntry()
                        }
                    }
                }
            }
            val bytes = zipFile.length()
            val location = saveZipToDownloads(app, fileName, zipFile)
            cleanupOldBackups(workDir)
            BackupExportResult(fileName = fileName, locationLabel = location, bytes = bytes, skipped = skipped)
        }
    }

    private fun buildManifest(app: Context, now: Long): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("formatVersion", FORMAT_VERSION)
        put("createdAt", now)
        put("appVersion", runCatching { BuildConfig.VERSION_NAME }.getOrDefault(""))
        put("dbVersion", VaporDatabase.DB_VERSION)
    }

    private fun addFileToZip(zos: ZipOutputStream, file: File, entryName: String) {
        zos.putNextEntry(ZipEntry(entryName))
        file.inputStream().use { it.copyTo(zos, 64 * 1024) }
        zos.closeEntry()
    }

    private fun saveZipToDownloads(app: Context, fileName: String, source: File): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = app.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBDIR)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }.getOrNull()
            if (uri != null) {
                val written = runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { it.copyTo(out, 64 * 1024) }
                        true
                    } ?: false
                }.getOrDefault(false)
                if (written) {
                    runCatching {
                        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                    }
                    return "下载/$DOWNLOAD_SUBDIR/$fileName"
                }
                runCatching { resolver.delete(uri, null, null) }
            }
        }
        // Android 9 及以下（或 MediaStore 写入失败）：退回应用专属外部目录，无需存储权限。
        val base = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(app.filesDir, "exports")
        val dir = File(base, DOWNLOAD_SUBDIR).apply { mkdirs() }
        val target = File(dir, fileName)
        source.inputStream().use { input -> target.outputStream().use { input.copyTo(it, 64 * 1024) } }
        return target.absolutePath
    }

    /** 只保留最近 4 份缓存备份 zip，避免 cacheDir 越积越大（公共下载目录里用户自己的副本不动）。 */
    private fun cleanupOldBackups(workDir: File) {
        runCatching {
            workDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(4)
                ?.forEach { it.delete() }
        }
    }

    // ---------------------------------------------------------------- 恢复：第一步（暂存 + 校验）

    /**
     * 校验收到的备份 zip 并解压到暂存目录。此步不改动任何现有数据。
     * 需要用户确认后再调用 [commitStagedRestore] + [restartApp]；取消则 [discardStagedRestore]。
     */
    suspend fun stageRestore(context: Context, uri: Uri): BackupStageResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val staging = stagingDir(app)
        val tempZip = File(app.cacheDir, "restore_in_${System.currentTimeMillis()}.zip")
        try {
            deleteRecursively(staging)
            val payload = File(staging, PAYLOAD_DIR).apply { mkdirs() }
            app.contentResolver.openInputStream(uri)?.use { input ->
                tempZip.outputStream().use { input.copyTo(it, 64 * 1024) }
            } ?: throw RestoreException("无法读取所选文件")

            var totalBytes = 0L
            var entryCount = 0
            var fileCount = 0
            ZipInputStream(BufferedInputStream(tempZip.inputStream())).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) continue
                    entryCount++
                    if (entryCount > MAX_STAGE_ENTRIES) throw RestoreException("备份文件条目过多，无法识别")
                    val name = entry.name.replace('\\', '/')
                    if (!isSafeEntryName(name)) throw RestoreException("备份文件包含不安全的路径：$name")
                    if (!isExtractableEntry(name)) continue
                    val target = File(payload, name)
                    val payloadPath = payload.canonicalPath + File.separator
                    if (!target.canonicalPath.startsWith(payloadPath)) {
                        throw RestoreException("备份文件包含不安全的路径：$name")
                    }
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = zis.read(buffer)
                            if (read < 0) break
                            totalBytes += read
                            if (totalBytes > MAX_STAGE_BYTES) throw RestoreException("备份文件过大（超过 2 GB），已中止恢复")
                            out.write(buffer, 0, read)
                        }
                    }
                    fileCount++
                }
            }

            val manifestFile = File(payload, "manifest.json")
            if (!manifestFile.isFile) throw RestoreException("不是 Vapor 备份：缺少 manifest.json")
            val manifest = parseManifest(manifestFile.readText(Charsets.UTF_8))
                ?: throw RestoreException("备份清单损坏，无法识别")
            if (manifest.formatVersion > FORMAT_VERSION) {
                throw RestoreException("备份格式版本过新（v${manifest.formatVersion}），请先升级 Vapor 再恢复")
            }
            if (manifest.dbVersion > VaporDatabase.DB_VERSION) {
                throw RestoreException(
                    "备份来自更新的版本（数据库 v${manifest.dbVersion}，当前 v${VaporDatabase.DB_VERSION}），请先升级 Vapor 再恢复",
                )
            }
            if (!File(payload, "databases/${VaporDatabase.NAME}").isFile) {
                throw RestoreException("备份里缺少数据库文件")
            }
            BackupStageResult.Ready(manifest = manifest, fileCount = fileCount, bytes = totalBytes)
        } catch (cancel: CancellationException) {
            deleteRecursively(staging)
            throw cancel
        } catch (error: RestoreException) {
            deleteRecursively(staging)
            BackupStageResult.Failed(error.message ?: "备份文件无效")
        } catch (error: Exception) {
            deleteRecursively(staging)
            BackupStageResult.Failed("读取备份失败：${error.message ?: "未知错误"}")
        } finally {
            runCatching { tempZip.delete() }
        }
    }

    /** 用户确认恢复：给暂存目录打上 READY 标记，下一次进程启动时由 [applyPendingRestoreIfAny] 落盘应用。 */
    fun commitStagedRestore(context: Context): Boolean {
        val staging = stagingDir(context.applicationContext)
        val payload = File(staging, PAYLOAD_DIR)
        if (!File(payload, "manifest.json").isFile || !File(payload, "databases/${VaporDatabase.NAME}").isFile) return false
        return runCatching {
            File(staging, READY_MARKER).writeText(System.currentTimeMillis().toString())
            true
        }.getOrDefault(false)
    }

    /** 放弃暂存（用户取消或想重新选文件）。 */
    fun discardStagedRestore(context: Context) {
        deleteRecursively(stagingDir(context.applicationContext))
    }

    private fun isSafeEntryName(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("/") || name.contains('\\') || name.contains('\u0000')) return false
        if (Regex("^[A-Za-z]:").containsMatchIn(name)) return false
        val parts = name.split('/')
        return parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    /** 只解出备份约定里的内容；未知顶层文件（如系统生成的 __MACOSX）忽略。 */
    private fun isExtractableEntry(name: String): Boolean {
        if (name == "manifest.json") return true
        if (name.startsWith("databases/")) {
            val rest = name.removePrefix("databases/")
            return !rest.contains('/') && (rest == VaporDatabase.NAME || rest.startsWith(VaporDatabase.NAME + "-"))
        }
        if (name.startsWith("shared_prefs/")) {
            val rest = name.removePrefix("shared_prefs/")
            return !rest.contains('/') && rest.endsWith(".xml") && rest != EXCLUDED_PREF
        }
        if (name.startsWith("files/")) {
            val rest = name.removePrefix("files/")
            val dir = rest.substringBefore('/', "")
            return dir.isNotEmpty() && dir in CONTENT_DIRS
        }
        return false
    }

    private fun parseManifest(raw: String): BackupManifest? = runCatching {
        val obj = JSONObject(raw)
        if (obj.optString("format") != FORMAT) return null
        BackupManifest(
            formatVersion = obj.optInt("formatVersion", -1),
            createdAt = obj.optLong("createdAt", 0L),
            appVersion = obj.optString("appVersion", ""),
            dbVersion = obj.optInt("dbVersion", -1),
        ).takeIf { it.formatVersion >= 1 && it.dbVersion >= 1 }
    }.getOrNull()

    // ---------------------------------------------------------------- 恢复：第二步（启动时落盘）

    /**
     * 在进程启动最早期（任何 SharedPreferences / Room 访问之前）应用已确认的恢复：
     * 覆盖数据库（含 -wal/-shm，先清掉旧的避免旧 WAL 回放到新库）、备份里带的所有偏好、以及备份里存在的用户内容目录。
     * 隐私保险箱 `vapor_privacy_vault.xml` 与未包含的目录保持本机现状。
     * @return true 表示这次启动实际应用了一份备份
     */
    fun applyPendingRestoreIfAny(context: Context): Boolean {
        val app = context.applicationContext
        val staging = stagingDir(app)
        if (!staging.isDirectory) return false
        if (!File(staging, READY_MARKER).isFile) {
            // 上次没来得及确认就退出 / 被杀：只清暂存，不动现有数据
            deleteRecursively(staging)
            return false
        }
        val payload = File(staging, PAYLOAD_DIR)
        return try {
            val manifest = File(payload, "manifest.json").takeIf { it.isFile }
                ?.readText(Charsets.UTF_8)?.let(::parseManifest)
                ?: throw RestoreException("备份清单损坏")
            if (manifest.formatVersion > FORMAT_VERSION) throw RestoreException("备份格式版本过新")
            if (manifest.dbVersion > VaporDatabase.DB_VERSION) throw RestoreException("备份版本过新")

            val dataDir = app.filesDir.parentFile ?: File(app.applicationInfo.dataDir)
            val dbDir = File(dataDir, "databases").apply { mkdirs() }
            val dbPrefix = VaporDatabase.NAME
            // 先删旧库（含 -wal/-shm/-journal），避免旧 WAL 被回放到新库上
            dbDir.listFiles()
                ?.filter { it.isFile && (it.name == dbPrefix || it.name.startsWith("$dbPrefix-")) }
                ?.forEach { it.delete() }
            File(payload, "databases").listFiles()
                ?.filter { it.isFile && (it.name == dbPrefix || it.name.startsWith("$dbPrefix-")) }
                ?.forEach { src -> copyFile(src, File(dbDir, src.name)) }

            // 设置等偏好：只覆盖备份里带的文件；隐私保险箱永远保留本机现有文件
            val stagedPrefs = File(payload, "shared_prefs")
            if (stagedPrefs.isDirectory) {
                val prefsDir = File(dataDir, "shared_prefs").apply { mkdirs() }
                stagedPrefs.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".xml") && it.name != EXCLUDED_PREF }
                    ?.forEach { src -> copyFile(src, File(prefsDir, src.name)) }
            }

            // 用户内容目录：备份里存在的整目录替换，备份里没有的保持现状
            val stagedFiles = File(payload, "files")
            for (dir in CONTENT_DIRS) {
                val srcDir = File(stagedFiles, dir)
                if (!srcDir.isDirectory) continue
                val target = File(app.filesDir, dir)
                deleteRecursively(target)
                copyDir(srcDir, target)
            }

            deleteRecursively(staging)
            runCatching { File(app.filesDir, LAST_APPLIED_FILE).writeText(System.currentTimeMillis().toString()) }
            true
        } catch (error: Exception) {
            // 避免卡在启动失败循环：清掉 READY 标记（暂存目录留给排查 / 下次启动清理）
            runCatching { File(staging, READY_MARKER).delete() }
            false
        }
    }

    /** 最近一次从备份恢复成功的时间（毫秒）；没有恢复过返回 null。 */
    fun lastRestoreAppliedAt(context: Context): Long? =
        File(context.applicationContext.filesDir, LAST_APPLIED_FILE)
            .takeIf { it.isFile }
            ?.readText()
            ?.trim()
            ?.toLongOrNull()

    /** 杀掉当前进程并约 0.9 秒后重新拉起主界面（用 AlarmManager，进程被杀后闹钟仍会触发）。 */
    fun restartApp(context: Context) {
        val app = context.applicationContext
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: Intent(app, MainActivity::class.java)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val pending = PendingIntent.getActivity(
            app,
            REQUEST_CODE_RESTART,
            launch,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarm = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        alarm?.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 900L, pending)
        android.os.Process.killProcess(android.os.Process.myPid())
        kotlin.system.exitProcess(0)
    }

    // ---------------------------------------------------------------- 文件工具

    private fun stagingDir(app: Context): File = File(app.filesDir, STAGING_DIR)

    private fun deleteRecursively(file: File) {
        runCatching { if (file.exists()) file.deleteRecursively() }
    }

    private fun copyFile(source: File, target: File) {
        target.parentFile?.mkdirs()
        source.inputStream().use { input -> target.outputStream().use { input.copyTo(it, 64 * 1024) } }
    }

    private fun copyDir(source: File, target: File) {
        if (source.isDirectory) {
            target.mkdirs()
            source.listFiles()?.forEach { child -> copyDir(child, File(target, child.name)) }
        } else if (source.isFile) {
            copyFile(source, target)
        }
    }
}