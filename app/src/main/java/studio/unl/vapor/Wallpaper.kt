// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import com.pencilcore.vapor.android.LowSdkPolicy
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion

private const val WallpaperFolder = "appearance"
private const val WallpaperSideLimit = 1600
private const val JpegQuality = 92

/** 壁纸文件存储：选图后统一降采样并转 JPEG 落盘，换图时只清理本目录下的旧文件。 */
object AppearanceWallpaperStore {
    fun directory(context: Context): File = File(context.filesDir, WallpaperFolder).apply { mkdirs() }

    suspend fun saveFromUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        // Android 8.x（API 26–27）没有 ImageDecoder：走 BitmapFactory 采样解码，避免选壁纸时崩溃或保存失败。
        val bitmap = (if (LowSdkPolicy.supportsImageDecoder) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            WallpaperDecoder.decode(source, WallpaperSideLimit)
        } else {
            WallpaperDecoder.decodeLegacy(context.contentResolver, uri, WallpaperSideLimit)
        }) ?: return@withContext null
        val folder = directory(context)
        val finalFile = File(folder, "wallpaper-${UUID.randomUUID()}.jpg")
        val staged = File(folder, "${finalFile.name}.part")
        val saved = runCatching {
            staged.outputStream().use { sink ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, JpegQuality, sink)
            }
        }.getOrDefault(false)
        bitmap.recycle()
        if (!saved || !staged.renameTo(finalFile)) {
            staged.delete()
            return@withContext null
        }
        finalFile.absolutePath
    }

    suspend fun delete(context: Context, path: String?) = withContext(Dispatchers.IO) {
        if (path.isNullOrBlank()) return@withContext
        val root = directory(context).canonicalFile
        val target = runCatching { File(path).canonicalFile }.getOrNull() ?: return@withContext
        if (target.parentFile == root && target.isFile) target.delete()
    }

    fun decodeFile(path: String, maxSide: Int): Bitmap? {
        if (LowSdkPolicy.supportsImageDecoder) {
            val source = runCatching { ImageDecoder.createSource(File(path)) }.getOrNull()
            source?.let { return WallpaperDecoder.decode(it, maxSide) }
        }
        // Android 8.x（API 26–27）或 ImageDecoder 读取失败：用 BitmapFactory 采样解码兜底。
        return WallpaperDecoder.decodeLegacy(path, maxSide)
    }

    internal fun decode(maxSide: Int, source: () -> ImageDecoder.Source): Bitmap? =
        WallpaperDecoder.decode(source(), maxSide)
}

/** 壁纸解码器：按长边预算先做采样再兜底缩放，始终以软件位图保存在内存中。 */
internal object WallpaperDecoder {
    fun decode(source: ImageDecoder.Source, maxSide: Int): Bitmap? = runCatching {
        val cap = maxSide.coerceAtLeast(64)
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sampleStep(info.size.width, info.size.height, cap))
        }
        shrinkToCap(decoded, cap)
    }.getOrNull()

    /**
     * Android 8.x（API 26–27）没有 ImageDecoder 时的回退解码：
     * 先 inJustDecodeBounds 读尺寸 → 算 2 的幂采样率 → BitmapFactory 解码 → 仍超预算再缩放。
     */
    fun decodeLegacy(resolver: android.content.ContentResolver, uri: Uri, maxSide: Int): Bitmap? {
        val cap = maxSide.coerceAtLeast(64)
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleStep(bounds.outWidth.coerceAtLeast(1), bounds.outHeight.coerceAtLeast(1), cap)
            }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            shrinkToCap(decoded, cap)
        }.getOrNull()
    }

    /** 文件路径版本的低版本回退解码（同 [decodeLegacy]）。 */
    fun decodeLegacy(path: String, maxSide: Int): Bitmap? {
        val cap = maxSide.coerceAtLeast(64)
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleStep(bounds.outWidth, bounds.outHeight, cap)
            }
            val decoded = BitmapFactory.decodeFile(path, opts) ?: return null
            shrinkToCap(decoded, cap)
        }.getOrNull()
    }

    private fun sampleStep(width: Int, height: Int, cap: Int): Int {
        var step = 1
        while (maxOf(width, height) / (step shl 1) >= cap) step = step shl 1
        return step
    }

    private fun shrinkToCap(source: Bitmap, cap: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= cap) return source
        val ratio = cap.toFloat() / longest
        val resized = Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
        if (resized !== source) source.recycle()
        return resized
    }
}

private data class BitmapKey(
    val path: String,
    val stamp: Long,
    val side: Int,
    val blurPx: Int,
)

/** 壁纸位图内存池：键里带修改时间与预渲染模糊半径，换图、改模糊或分辨率都会自然失效。 */
private object WallpaperBitmapPool {
    private const val BudgetBytes = 24 * 1024 * 1024
    private val shelf = object : LruCache<BitmapKey, ImageBitmap>(BudgetBytes) {
        override fun sizeOf(key: BitmapKey, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun cached(path: String, maxPx: Int, blurPx: Int): ImageBitmap? = shelf.get(slotKey(path, maxPx, blurPx))

    suspend fun fetch(path: String, maxPx: Int, blurPx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = slotKey(path, maxPx, blurPx)
        shelf.get(key)?.let { return@withContext it }
        val decoded = AppearanceWallpaperStore.decodeFile(path, maxPx) ?: return@withContext null
        val rendered = if (blurPx <= 0) decoded else prerenderBlurred(decoded, blurPx.toFloat())
        rendered.asImageBitmap().also { shelf.put(key, it) }
    }

    private fun slotKey(path: String, maxPx: Int, blurPx: Int): BitmapKey = BitmapKey(
        path = path,
        stamp = File(path).lastModified(),
        side = maxPx,
        blurPx = blurPx,
    )
}

/** 预渲染壁纸模糊时使用的最大边长：模糊图不依赖全分辨率，降采样后软化更省内存与 GPU。 */
private const val MAX_BLURRED_WALLPAPER_SIDE = 720
/** 低版本 Android（API < 31）没有硬件模糊，预渲染本身要更省 CPU / 内存：模糊图长边再降一档。 */
private const val MAX_BLURRED_WALLPAPER_SIDE_LEGACY = 480

/**
 * 把模糊直接烘焙进位图：只做一次（缓存），之后渲染只是一张普通图片，不再每帧挂 RenderEffect，
 * 也不受全局「禁用模糊」开关影响。
 */
private fun prerenderBlurred(source: Bitmap, blurPx: Float): Bitmap {
    val srcMax = maxOf(source.width, source.height).coerceAtLeast(1)
    val blurSide = if (LowSdkPolicy.supportsRealtimeBlur) MAX_BLURRED_WALLPAPER_SIDE else MAX_BLURRED_WALLPAPER_SIDE_LEGACY
    val scale = minOf(1f, blurSide.toFloat() / srcMax)
    val down = if (scale < 1f) {
        Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
            true,
        ).also { if (it !== source) source.recycle() }
    } else {
        source
    }
    val w = down.width
    val h = down.height
    val pixels = IntArray(w * h)
    down.getPixels(pixels, 0, w, 0, 0, w, h)
    // 模糊半径随降采样同步缩小，保证视觉模糊程度与 dp 设置一致。
    val radius = (blurPx * (maxOf(w, h).toFloat() / srcMax)).coerceAtLeast(0f)
    var out = pixels
    if (radius > 0.5f) {
        val boxRadius = (radius / 2f).toInt().coerceAtLeast(1)
        repeat(3) { out = boxBlur(out, w, h, boxRadius) }
    }
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(out, 0, w, 0, 0, w, h)
    if (down !== bitmap) down.recycle()
    return bitmap
}

/** 可分离盒式模糊（三次叠加近似高斯），滑动窗口 O(w·h)，预渲染一次即可。 */
private fun boxBlur(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
    val r = radius.coerceAtLeast(1)
    val horizontal = IntArray(w * h)
    val pr = IntArray(w + 1)
    val pg = IntArray(w + 1)
    val pb = IntArray(w + 1)
    for (y in 0 until h) {
        val base = y * w
        for (x in 0 until w) {
            val c = src[base + x]
            pr[x + 1] = pr[x] + ((c ushr 16) and 0xFF)
            pg[x + 1] = pg[x] + ((c ushr 8) and 0xFF)
            pb[x + 1] = pb[x] + (c and 0xFF)
        }
        for (x in 0 until w) {
            val l = (x - r).coerceAtLeast(0)
            val rr = (x + r).coerceAtMost(w - 1)
            val count = rr - l + 1
            val red = (pr[rr + 1] - pr[l]) / count
            val green = (pg[rr + 1] - pg[l]) / count
            val blue = (pb[rr + 1] - pb[l]) / count
            horizontal[base + x] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }
    val out = IntArray(w * h)
    val vr = IntArray(h + 1)
    val vg = IntArray(h + 1)
    val vb = IntArray(h + 1)
    for (x in 0 until w) {
        for (y in 0 until h) {
            val c = horizontal[y * w + x]
            vr[y + 1] = vr[y] + ((c ushr 16) and 0xFF)
            vg[y + 1] = vg[y] + ((c ushr 8) and 0xFF)
            vb[y + 1] = vb[y] + (c and 0xFF)
        }
        for (y in 0 until h) {
            val t = (y - r).coerceAtLeast(0)
            val b = (y + r).coerceAtMost(h - 1)
            val count = b - t + 1
            val red = (vr[b + 1] - vr[t]) / count
            val green = (vg[b + 1] - vg[t]) / count
            val blue = (vb[b + 1] - vb[t]) / count
            out[y * w + x] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }
    return out
}

@Composable
private fun rememberWallpaperBitmap(path: String?, maxPx: Int, blurPx: Int): ImageBitmap? {
    // produceState 的 state 不带 key：换图或改模糊后它仍保留旧位图；这里按 path/maxPx/blurPx 重建 state 保证立即加载。
    val state = remember(path, maxPx, blurPx) {
        mutableStateOf(path?.let { WallpaperBitmapPool.cached(it, maxPx, blurPx) })
    }
    LaunchedEffect(path, maxPx, blurPx) {
        if (state.value == null && path != null) {
            state.value = WallpaperBitmapPool.fetch(path, maxPx, blurPx)
        }
    }
    return state.value
}

/**
 * 列表卡片「局部毛玻璃」用的预渲染模糊壁纸：基于根壁纸同一张图再加重 [blurDp] 的模糊，
 * 与根壁纸共用同一个位图内存池（路径 / 分辨率 / 模糊半径为键），主界面所有会话卡片共用这一张。
 * 动态渐变壁纸没有静态位图，返回 null（卡片退回半透明深底）。
 */
@Composable
internal fun rememberFrostedWallpaperBitmap(path: String?, blurDp: Float): ImageBitmap? {
    if (path.isNullOrBlank()) return null
    val density = LocalDensity.current
    val blurPx = remember(path, blurDp, density) {
        with(density) { blurDp.coerceAtLeast(0f).dp.roundToPx() }
    }
    val screen = LocalConfiguration.current
    val budget = remember(screen.screenWidthDp, screen.screenHeightDp, density) {
        with(density) {
            maxOf(screen.screenWidthDp, screen.screenHeightDp).dp.roundToPx()
        }.coerceIn(480, 2000)
    }
    return rememberWallpaperBitmap(path, budget, blurPx)
}

/**
 * 把壁纸按根壁纸层完全相同的几何（居中 Crop + 1.06 倍放大）画进调用者当前区域：
 * 调用者只画出自己那块，配合 Modifier.clip 就得到卡片圆角内真实的局部壁纸。
 * [rootSize] / [rootOrigin] 是根壁纸层的尺寸与根坐标原点，[positionInRoot] 是调用者左上角在根坐标中的位置。
 */
internal fun DrawScope.drawWallpaperBackdrop(
    image: ImageBitmap,
    rootSize: IntSize,
    rootOrigin: Offset,
    positionInRoot: Offset,
) {
    if (rootSize.width <= 0 || rootSize.height <= 0 || image.width <= 0 || image.height <= 0) return
    val rootW = rootSize.width.toFloat()
    val rootH = rootSize.height.toFloat()
    val baseScale = maxOf(rootW / image.width, rootH / image.height) * 1.06f
    val dstW = (image.width * baseScale).toInt().coerceAtLeast(1)
    val dstH = (image.height * baseScale).toInt().coerceAtLeast(1)
    val left = ((rootW - dstW) / 2f + rootOrigin.x - positionInRoot.x).roundToInt()
    val top = ((rootH - dstH) / 2f + rootOrigin.y - positionInRoot.y).roundToInt()
    drawImage(
        image = image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset(left, top),
        dstSize = IntSize(dstW, dstH),
    )
}

/** 背景图片层：铺满可用区域；模糊在加载时一次性预渲染进位图，不跟随全局模糊开关，也不每帧模糊。 */
@Composable
fun WallpaperImage(
    path: String,
    blurDp: Float,
    maxPx: Int,
    modifier: Modifier = Modifier,
    /** 根壁纸层传 true：把实际露出的中心区域采样成低分辨率背景帧发布给 [LiveBackdrop]，供注释文字实时适配。 */
    publishBackdrop: Boolean = false,
) {
    val density = LocalDensity.current
    val blurPx = remember(blurDp, density) {
        with(density) { blurDp.coerceAtLeast(0f).dp.roundToPx() }
    }
    val bitmap = rememberWallpaperBitmap(path, maxPx, blurPx) ?: return
    if (publishBackdrop) {
        val hostView = LocalView.current
        val configuration = LocalConfiguration.current
        LaunchedEffect(bitmap, hostView, configuration.screenWidthDp, configuration.screenHeightDp) {
            // 首次组合时根视图可能还没量过尺寸，等一帧拿到真实宽高比（决定 Crop 的可见区域）。
            if (hostView.width <= 0 || hostView.height <= 0) withFrameNanos { }
            val aspect = if (hostView.height > 0) hostView.width.toFloat() / hostView.height else Float.NaN
            val grid = withContext(Dispatchers.IO) {
                val source = runCatching { bitmap.asAndroidBitmap() }.getOrNull() ?: return@withContext null
                sampleWallpaperBackdrop(source, aspect)
            } ?: return@LaunchedEffect
            LiveBackdrop.publish(grid, BackdropGridSize)
        }
    }
    Image(
        bitmap = bitmap,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .graphicsLayer {
                scaleX = 1.06f
                scaleY = 1.06f
            },
    )
}

/**
 * 根壁纸层最近一帧位图（动态渐变壁纸每帧更新）：供需要自带整屏背景的独立浮层复用。
 * 浮层直接画这一帧，与根壁纸完全同步；如果各自再起一份 [TwallpaperBackground]，
 * 动画会从第 0 帧重新流动（打开浮层时背景突然跳一下），还要多跑一套渐变渲染。
 */
internal object LiveWallpaperFrame {
    private val state = mutableStateOf<ImageBitmap?>(null)
    val current: ImageBitmap? get() = state.value

    fun publish(frame: ImageBitmap) {
        if (state.value !== frame) state.value = frame
    }
}

/**
 * 根壁纸当前是否按「主界面 / 新对话介绍页」的最小模糊档绘制。
 * 独立浮层重绘同款壁纸时读它，保证模糊档和根壁纸一致，打开浮层不会突然变糊或变清楚。
 */
val LocalWallpaperHomeBlur = staticCompositionLocalOf { false }

/** 整屏底图（壁纸或纯色底）：供需要自带背景的独立浮层/面板复用，复用根壁纸层的数据源而不是另起一份。 */
@Composable
fun VaporPageBackdrop(appearance: AppearanceSettings, modifier: Modifier = Modifier) {
    val background = appearance.background(VaporColors.isLight)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VaporColors.SurfaceOpaque)
            .clipToBounds(),
    ) {
        val gradientColors = background.gradientPalette
        if (gradientColors != null) {
            val frame = LiveWallpaperFrame.current
            if (frame != null) {
                // 动态渐变：直接画根壁纸层此刻的帧，逐帧同步且只保留一份渐变渲染。
                Image(
                    bitmap = frame,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Low,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // 根壁纸层还不存在（如从悬浮球冷启动独立接管页）：就地自绘一份动态渐变兜底，不回写根帧。
                TwallpaperBackground(
                    colors = gradientColors,
                    tails = background.gradientTails(),
                    animate = !(appearance.disableBlurInPowerSave && VaporEffects.powerSave),
                    modifier = Modifier.fillMaxSize(),
                    publishFrame = false,
                )
            }
        } else if (background.hasWallpaper) {
            // 图片壁纸：与根壁纸共用同一张已缓存（含模糊）的位图与同一套居中裁切几何，模糊档跟随根壁纸当前页面。
            VaporWallpaper(
                appearance = appearance,
                onMainScreen = LocalWallpaperHomeBlur.current,
                publishBackdrop = false,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * 应用背景：只有配置了壁纸才绘制；页面半透明容器会直接透出这一层。动态渐变优先于静态图片。
 * [publishBackdrop] 只在根壁纸层传 true：独立浮层复用背景时不要重复采样发布，避免无谓的取帧计算。
 */
@Composable
fun VaporWallpaper(
    appearance: AppearanceSettings,
    /** 当前是否停在主界面（会话列表）：最小–最大模糊模式下主界面取最小模糊，其余页面（聊天页等）取最大模糊。 */
    onMainScreen: Boolean = false,
    publishBackdrop: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(VaporColors.SurfaceOpaque)
            .clipToBounds(),
    ) {
        val background = appearance.background(VaporColors.isLight)
        val gradientColors = background.gradientPalette
        if (gradientColors != null) {
            // 处于省电档（省电策略或系统省电模式）时暂停动画，只保留当前静态帧，省电又不丢背景氛围。
            val powerSave = VaporEffects.powerSave
            TwallpaperBackground(
                colors = gradientColors,
                tails = background.gradientTails(),
                animate = !(appearance.disableBlurInPowerSave && powerSave),
                modifier = Modifier.fillMaxSize(),
            )
            return@Box
        }
        val path = background.wallpaperPath ?: return@Box
        val density = LocalDensity.current
        val screen = LocalConfiguration.current
        val budget = remember(screen.screenWidthDp, screen.screenHeightDp, density) {
            with(density) {
                maxOf(screen.screenWidthDp, screen.screenHeightDp).dp.roundToPx()
            }.coerceIn(480, 2000)
        }
        if (background.isRangeWallpaperBlur) {
            val homeBlurDp = background.wallpaperBlurDp(onMainScreen = true)
            val chatBlurDp = background.wallpaperBlurDp(onMainScreen = false)
            if (homeBlurDp == chatBlurDp) {
                WallpaperImage(
                    path = path,
                    blurDp = homeBlurDp,
                    maxPx = budget,
                    modifier = Modifier.fillMaxSize(),
                    publishBackdrop = publishBackdrop,
                )
            } else {
                // 最小–最大模式：同时持有最小 / 最大两张预渲染位图，主界面 ↔ 聊天页切换时交叉淡化，
                // 避免模糊半径瞬间跳变；壁纸仍只有根容器这一份，不随页面切换重绘。
                val chatBlend by animateFloatAsState(
                    targetValue = if (onMainScreen) 0f else 1f,
                    animationSpec = tween(durationMillis = 320, easing = VaporMotion.Standard),
                    label = "wallpaperBlurBlend",
                )
                WallpaperImage(
                    path = path,
                    blurDp = chatBlurDp,
                    maxPx = budget,
                    modifier = Modifier.fillMaxSize(),
                    publishBackdrop = publishBackdrop,
                )
                WallpaperImage(
                    path = path,
                    blurDp = homeBlurDp,
                    maxPx = budget,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - chatBlend },
                    publishBackdrop = publishBackdrop,
                )
            }
        } else {
            WallpaperImage(
                path = path,
                blurDp = background.wallpaperBlurDp(),
                maxPx = budget,
                modifier = Modifier.fillMaxSize(),
                publishBackdrop = publishBackdrop,
            )
        }
    }
}