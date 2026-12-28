// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/** 一张图片的加载状态。 */
internal sealed interface ChatPhotoState {
    data object Loading : ChatPhotoState
    data class Ready(val bitmap: Bitmap) : ChatPhotoState
    data object Failed : ChatPhotoState
}

/**
 * 聊天里的图片加载器：支持本地文件路径、`file://`、`data:` base64 URI 与 http(s) 链接。
 * 解码时按目标尺寸降采样，解码结果放进进程内 LruCache（按字节数上限淘汰），避免长会话爆内存。
 */
internal object ChatImageLoader {
    private const val MAX_CACHE_BYTES = 24 * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 20L * 1024 * 1024

    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    fun cached(ref: String, maxSizePx: Int = 1400): Bitmap? = cache.get("$ref@$maxSizePx")

    suspend fun load(ref: String, maxSizePx: Int = 1400): Result<Bitmap> = withContext(Dispatchers.IO) {
        val trimmed = ref.trim()
        if (trimmed.isEmpty()) return@withContext Result.failure(IllegalArgumentException("empty image ref"))
        val key = "$trimmed@$maxSizePx"
        cache.get(key)?.let { return@withContext Result.success(it) }
        try {
            val bytes = readBytes(trimmed) ?: return@withContext Result.failure(IllegalStateException("无法读取图片"))
            val bitmap = decodeScaled(bytes, maxSizePx)
                ?: return@withContext Result.failure(IllegalStateException("图片解码失败"))
            cache.put(key, bitmap)
            Result.success(bitmap)
        } catch (error: OutOfMemoryError) {
            Result.failure(IllegalStateException("图片太大，内存不足"))
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /** 把各种引用读成原始字节（网络图片带大小上限）。调用方需在 IO 线程。 */
    fun readBytes(ref: String): ByteArray? {
        val trimmed = ref.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("data:", ignoreCase = true) -> decodeDataUrl(trimmed)
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) ->
                download(trimmed)
            else -> {
                val path = if (trimmed.startsWith("file://", ignoreCase = true)) {
                    runCatching { Uri.parse(trimmed).path }.getOrNull()
                } else {
                    trimmed
                } ?: return null
                val file = File(path)
                if (!file.isFile) return null
                runCatching { file.readBytes() }.getOrNull()
            }
        }
    }

    private fun decodeDataUrl(uri: String): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val header = uri.substring(5, comma)
        if (!header.lowercase().contains(";base64")) return null
        val payload = uri.substring(comma + 1).filterNot { it.isWhitespace() }
        if (payload.isEmpty()) return null
        return runCatching { Base64.decode(payload, Base64.DEFAULT) }.getOrNull()
    }

    private fun download(url: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Vapor/1.0 (Android)")
                setRequestProperty("Accept", "image/*,*/*;q=0.8")
            }
            val code = connection.responseCode
            if (code !in 200..299) return null
            val out = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_DOWNLOAD_BYTES) return null
                    out.write(buffer, 0, read)
                }
            }
            out.toByteArray()
        } catch (error: Exception) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun decodeScaled(bytes: ByteArray, maxSizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxSizePx) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }
}

/**
 * 聊天里的图片渲染：
 * - [fitWidth] = true：按图片原始宽高比铺满可用宽度、最高 [maxHeight]，适合 Markdown 图片 / 助手输出图；
 * - [fitWidth] = false：填满调用方给的大小（缩略图），按 [contentScale] 裁切或留白。
 * 加载中显示占位底色，失败显示「图片无法显示」，点击可触发 [onClick]（打开大图预览）。
 */
@Composable
fun VaporPhoto(
    ref: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    fitWidth: Boolean = true,
    maxHeight: Dp = 420.dp,
    contentScale: ContentScale = ContentScale.Crop,
    onClick: (() -> Unit)? = null,
) {
    var state by remember(ref) { mutableStateOf<ChatPhotoState>(ChatPhotoState.Loading) }
    LaunchedEffect(ref) {
        val cached = ChatImageLoader.cached(ref, if (fitWidth) 1400 else 512)
        if (cached != null) {
            state = ChatPhotoState.Ready(cached)
            return@LaunchedEffect
        }
        state = ChatPhotoState.Loading
        state = ChatImageLoader.load(ref, if (fitWidth) 1400 else 512).fold(
            onSuccess = { ChatPhotoState.Ready(it) },
            onFailure = { ChatPhotoState.Failed },
        )
    }

    val shape = VaporCorners.Soft
    val interaction = rememberVaporInteractionSource()
    val clickModifier = if (onClick != null) {
        Modifier.vaporClickable(interaction, onClick = onClick)
    } else {
        Modifier
    }

    when (val current = state) {
        is ChatPhotoState.Ready -> {
            val bitmap = current.bitmap
            val ratio = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
            if (fitWidth) {
                BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
                    val naturalHeight = maxWidth / ratio
                    val displayHeight = naturalHeight.coerceAtMost(maxHeight)
                    val displayWidth = if (naturalHeight > maxHeight) (maxHeight * ratio).coerceAtMost(maxWidth) else maxWidth
                    Box(
                        modifier = Modifier
                            .width(displayWidth)
                            .height(displayHeight)
                            .clip(shape)
                            .then(clickModifier),
                    ) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = contentDescription,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            } else {
                Box(modifier = modifier.clip(shape).then(clickModifier)) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = contentDescription,
                        contentScale = contentScale,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        ChatPhotoState.Loading -> {
            if (fitWidth) {
                Box(
                    modifier = modifier
                        .fillMaxWidth()
                        .height(132.dp)
                        .clip(shape)
                        .background(VaporColors.SurfaceContainerHigh)
                        .border(1.dp, VaporColors.Hairline, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 1.8.dp,
                            color = VaporColors.OnSurfaceVariant,
                        )
                        VaporText(
                            text = "正在载入图片…",
                            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            } else {
                Box(
                    modifier = modifier.clip(shape).background(VaporColors.SurfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 1.8.dp,
                        color = VaporColors.OnSurfaceVariant,
                    )
                }
            }
        }
        ChatPhotoState.Failed -> {
            val failedModifier = if (fitWidth) {
                modifier
                    .fillMaxWidth()
                    .height(96.dp)
                    .clip(shape)
                    .background(VaporColors.SurfaceContainerHigh)
                    .border(1.dp, VaporColors.Hairline, shape)
                    .then(clickModifier)
            } else {
                modifier
                    .clip(shape)
                    .background(VaporColors.SurfaceContainerHigh)
                    .border(1.dp, VaporColors.Hairline, shape)
                    .then(clickModifier)
            }
            Box(modifier = failedModifier, contentAlignment = Alignment.Center) {
                if (fitWidth) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        VaporIcon(
                            imageVector = ChatGlyphs.BrokenImage,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = VaporColors.OnSurfaceVariant,
                        )
                        VaporText(
                            text = "图片无法显示",
                            modifier = Modifier.padding(top = 4.dp),
                            style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                } else {
                    VaporIcon(
                        imageVector = ChatGlyphs.BrokenImage,
                        contentDescription = VaporI18n.localize("图片无法显示"),
                        modifier = Modifier.size(20.dp),
                        tint = VaporColors.OnSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * 全屏图片预览：深色底、点空白或「关闭」退出；右上角「保存」把图片写入系统相册（Pictures/Vapor）。
 */
@Composable
fun ChatImageViewerDialog(ref: String, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var state by remember(ref) { mutableStateOf<ChatPhotoState>(ChatPhotoState.Loading) }
        var saving by remember { mutableStateOf(false) }
        var hint by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(ref) {
            val cached = ChatImageLoader.cached(ref, 2048)
            if (cached != null) {
                state = ChatPhotoState.Ready(cached)
                return@LaunchedEffect
            }
            state = ChatImageLoader.load(ref, 2048).fold(
                onSuccess = { ChatPhotoState.Ready(it) },
                onFailure = { ChatPhotoState.Failed },
            )
        }
        val dismissInteraction = rememberVaporInteractionSource()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(VaporColors.MediaScrim),
            contentAlignment = Alignment.Center,
        ) {
            // 点空白处关闭；图片本身不需要拦截点击，直接冒泡到外层即可。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { onDismiss() } },
                contentAlignment = Alignment.Center,
            ) {
                when (val current = state) {
                    is ChatPhotoState.Ready -> Image(
                        bitmap = current.bitmap.asImageBitmap(),
                        contentDescription = VaporI18n.localize("图片预览"),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 72.dp),
                    )
                    ChatPhotoState.Loading -> CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.4.dp,
                        color = VaporColors.OnMedia,
                    )
                    ChatPhotoState.Failed -> VaporText(
                        text = "图片无法显示",
                        style = VaporType.Body,
                        color = VaporColors.OnMedia,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 10.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hint != null) {
                    VaporText(
                        text = hint.orEmpty(),
                        modifier = Modifier.padding(end = 4.dp),
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = VaporColors.OnMediaMuted,
                        maxLines = 1,
                    )
                }
                // 低版本 Android（API 26–28）：没有 MediaStore 分区存储的免权限写入通道，保存到相册不可用 → 不显示「保存」按钮。
                if (com.pencilcore.vapor.android.LowSdkPolicy.supportsGallerySave) {
                    ViewerPillButton(
                        text = if (saving) "保存中…" else "保存",
                        enabled = !saving && state is ChatPhotoState.Ready,
                        onClick = {
                            if (saving) return@ViewerPillButton
                            saving = true
                            hint = null
                            scope.launch {
                                val ok = ChatImageSaver.saveToGallery(context, ref)
                                saving = false
                                hint = if (ok) "已保存到相册" else "保存失败"
                            }
                        },
                    )
                }
                val closeInteraction = dismissInteraction
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.MediaControlSurface)
                        .vaporClickable(closeInteraction, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    VaporIcon(
                        imageVector = ChatGlyphs.Close,
                        contentDescription = VaporI18n.localize("关闭预览"),
                        modifier = Modifier.size(20.dp),
                        tint = VaporColors.OnMedia,
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewerPillButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .height(38.dp)
            .clip(VaporCorners.Soft)
            .background(if (enabled) VaporColors.MediaControlSurfaceStrong else VaporColors.MediaControlSurface)
            .vaporClickable(interaction, enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = if (enabled) VaporColors.MediaControlContent else VaporColors.MediaControlContentDisabled,
            maxLines = 1,
            textAlign = TextAlign.Center,
        )
    }
}

/** 把图片写入系统相册（Android 10+ 走 MediaStore，不需要存储权限）。 */
internal object ChatImageSaver {
    suspend fun saveToGallery(context: Context, ref: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
            val bytes = ChatImageLoader.readBytes(ref) ?: return@withContext false
            if (bytes.isEmpty()) return@withContext false
            val mime = sniffMime(bytes)
            val ext = when (mime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                else -> "jpg"
            }
            val now = System.currentTimeMillis()
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "vapor_$now.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.DATE_ADDED, now / 1000)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Vapor")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
            val written = runCatching {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                    true
                } ?: false
            }.getOrDefault(false)
            if (!written) {
                runCatching { resolver.delete(uri, null, null) }
                return@withContext false
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            true
        } catch (error: Exception) {
            false
        }
    }

    private fun sniffMime(bytes: ByteArray): String = when {
        bytes.hasSignature(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
        bytes.hasSignature(0xFF, 0xD8, 0xFF) -> "image/jpeg"
        bytes.hasSignature(0x47, 0x49, 0x46, 0x38) -> "image/gif"
        bytes.hasSignature(0x52, 0x49, 0x46, 0x46) &&
            bytes.hasSignature(0x57, 0x45, 0x42, 0x50, at = 8) -> "image/webp"
        else -> "image/jpeg"
    }

    private fun ByteArray.hasSignature(vararg expected: Int, at: Int = 0): Boolean {
        if (at < 0 || size - at < expected.size) return false
        for (i in expected.indices) {
            if ((this[at + i].toInt() and 0xFF) != (expected[i] and 0xFF)) return false
        }
        return true
    }
}