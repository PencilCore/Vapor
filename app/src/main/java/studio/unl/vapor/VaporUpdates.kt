// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** GitHub 上随 Release 上传的单个安装包资产。 */
internal data class VaporReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

/** 一次 GitHub Release 检查得到的版本信息。 */
internal data class VaporRelease(
    val tag: String,
    val version: String,
    val title: String,
    val notes: String,
    val pageUrl: String,
    val assets: List<VaporReleaseAsset>,
)

/** 检查更新的结果。 */
internal sealed interface VaporUpdateResult {
    data class UpToDate(val currentVersion: String, val release: VaporRelease) : VaporUpdateResult
    data class Available(
        val currentVersion: String,
        val release: VaporRelease,
        val asset: VaporReleaseAsset?,
    ) : VaporUpdateResult
    data class NoRelease(val message: String) : VaporUpdateResult
    data class Failure(val message: String) : VaporUpdateResult
}

/**
 * Vapor 的更新检查与安装包下载。
 *
 * 版本信息来自 `https://api.github.com/repos/PencilCore/vapor-agent/releases/latest`；
 * 下载走 Release 资产的 `browser_download_url`，按设备 ABI 优先选 arm64-v8a / x86_64 拆分包，
 * 没有再退回 universal 包。纯解析与选择逻辑独立成函数，方便单元测试。
 */
internal object VaporUpdates {
    const val GITHUB_OWNER = "PencilCore"
    const val GITHUB_REPO = "vapor-agent"
    const val GITHUB_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO"
    const val RELEASES_URL = "$GITHUB_URL/releases"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** 去掉前缀 v / V 与首尾空白，得到纯版本号（例如 `v0.2.0` → `0.2.0`）。 */
    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    private fun versionParts(version: String): List<Int> =
        normalizeVersion(version)
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .mapNotNull { it.toIntOrNull() }

    /** 比较两个点分版本号；只比较数字段，缺少的段按 0 处理。解析失败时回退为字符串是否不同。 */
    fun isNewerVersion(latest: String, current: String): Boolean {
        val a = versionParts(latest)
        val b = versionParts(current)
        if (a.isEmpty() || b.isEmpty()) return normalizeVersion(latest) != normalizeVersion(current)
        val count = maxOf(a.size, b.size)
        for (i in 0 until count) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** 从 Release 资产里挑当前设备最合适的 APK：按 ABI 顺序匹配，其次 universal，最后任意 APK。 */
    fun selectAsset(assets: List<VaporReleaseAsset>, supportedAbis: List<String>): VaporReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null
        val keys = supportedAbis.mapNotNull { abi ->
            when {
                abi.startsWith("arm64", ignoreCase = true) -> "arm64"
                abi.startsWith("x86_64", ignoreCase = true) -> "x86_64"
                abi.startsWith("armeabi", ignoreCase = true) -> "armeabi"
                abi.startsWith("x86", ignoreCase = true) -> "x86"
                else -> null
            }
        }
        for (key in keys) {
            apks.firstOrNull { it.name.contains(key, ignoreCase = true) }?.let { return it }
        }
        apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }?.let { return it }
        return apks.firstOrNull()
    }

    /** 解析 GitHub `releases/latest` 的 JSON；字段缺失时返回 null 由调用方决定提示。 */
    fun parseReleaseJson(raw: String): VaporRelease? {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val tag = root.string("tag_name").orEmpty().trim()
        val version = normalizeVersion(tag)
        if (version.isEmpty()) return null
        val assets = (root["assets"] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj.string("name").orEmpty()
            val url = obj.string("browser_download_url").orEmpty()
            if (name.isBlank() || url.isBlank()) return@mapNotNull null
            VaporReleaseAsset(
                name = name,
                downloadUrl = url,
                sizeBytes = obj.long("size") ?: 0L,
            )
        }
        return VaporRelease(
            tag = tag.ifBlank { version },
            version = version,
            title = root.string("name").orEmpty().ifBlank { "Vapor $version" },
            notes = root.string("body").orEmpty(),
            pageUrl = root.string("html_url").orEmpty().ifBlank { RELEASES_URL },
            assets = assets,
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

    /** 在 IO 线程检查 GitHub 最新 Release，并与当前安装版本比较。 */
    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    ): VaporUpdateResult = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Vapor-Android/$currentVersion")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> {
                        val body = response.body.string()
                        val release = parseReleaseJson(body)
                            ?: return@withContext VaporUpdateResult.Failure("返回的版本信息格式不正确")
                        if (isNewerVersion(release.version, currentVersion)) {
                            VaporUpdateResult.Available(
                                currentVersion = currentVersion,
                                release = release,
                                asset = selectAsset(release.assets, supportedAbis),
                            )
                        } else {
                            VaporUpdateResult.UpToDate(currentVersion = currentVersion, release = release)
                        }
                    }
                    404 -> VaporUpdateResult.NoRelease("仓库里暂时没有 Release，稍后再来看看。")
                    403, 429 -> VaporUpdateResult.Failure("GitHub 暂时限制了请求，请稍后再试")
                    else -> VaporUpdateResult.Failure("GitHub 返回了 HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            VaporUpdateResult.Failure("无法连接 GitHub，请检查网络后重试")
        } catch (e: Exception) {
            VaporUpdateResult.Failure(e.message?.takeIf { it.isNotBlank() } ?: "检查更新失败")
        }
    }

    // 单测在 JVM 上跑，Build.SUPPORTED_ABIS 是 Android 字段，因此只在真机调用入口用默认参数访问。
    private val deviceAbis: List<String>
        get() = runCatching { Build.SUPPORTED_ABIS.toList() }.getOrDefault(emptyList())

    /** 手机端调用：自动带上当前设备的 ABI 列表。 */
    suspend fun checkOnDevice(currentVersion: String = BuildConfig.VERSION_NAME): VaporUpdateResult =
        checkForUpdate(currentVersion, deviceAbis)

    /** 更新包下载目录（应用 cache 下，通过 FileProvider 授权给系统安装器读取）。 */
    fun updateDir(context: Context): File = File(context.cacheDir, "updates").apply { mkdirs() }

    fun updateFile(context: Context, release: VaporRelease, asset: VaporReleaseAsset): File {
        val safeName = asset.name.substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "Vapor-${release.version}.apk" }
        return File(updateDir(context), safeName)
    }

    /** 下载安装包到应用 cache/updates，返回可交给系统安装器的文件；下载中断时清理半成品。 */
    suspend fun downloadApk(
        context: Context,
        release: VaporRelease,
        asset: VaporReleaseAsset,
        onProgress: (progress: Float?, downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        val destination = updateFile(context, release, asset)
        val part = File(destination.parentFile, destination.name + ".part")
        val request = Request.Builder()
            .url(asset.downloadUrl)
            .header("User-Agent", "Vapor-Android/${BuildConfig.VERSION_NAME}")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("下载失败（HTTP ${response.code}）")
                val total = response.body.contentLength().takeIf { it > 0L } ?: asset.sizeBytes
                var downloaded = 0L
                var lastReported = -1L
                response.body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastReported >= 128 * 1024 || (total > 0L && downloaded >= total)) {
                                lastReported = downloaded
                                val progress = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                                onProgress(progress, downloaded, total)
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (downloaded <= 0L) throw IOException("下载失败：安装包为空")
                destination.delete()
                if (!part.renameTo(destination)) {
                    part.copyTo(destination, overwrite = true)
                    part.delete()
                }
                onProgress(1f, downloaded, if (total > 0L) total else downloaded)
                destination
            }
        } catch (e: Throwable) {
            runCatching { part.delete() }
            throw e
        }
    }
}

/** 把下载好的更新包交给系统安装器；Android 8+ 需先允许 Vapor 安装未知应用。 */
internal object VaporUpdateInstaller {
    fun canInstallPackages(context: Context): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)

    /** 打开系统「允许安装未知应用」页。 */
    fun openUnknownSourcesSettings(context: Context): Boolean = runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** 用 FileProvider 授权文件读取并拉起系统包安装器。 */
    fun installApk(context: Context, apk: File): Boolean = runCatching {
        if (!apk.isFile || apk.length() <= 0L) return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** 在外部浏览器打开链接（GitHub 仓库或 Release 页面）。 */
    fun openExternalUrl(context: Context, url: String): Boolean = runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}