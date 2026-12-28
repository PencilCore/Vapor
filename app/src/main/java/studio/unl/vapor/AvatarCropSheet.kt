// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType
import kotlin.math.roundToInt

/** 头像裁剪结果边长（px）：聊天 / 列表里头像最大显示约 44dp，384px 在 3x 屏上也足够清晰。 */
private const val AVATAR_OUTPUT_SIZE = 384

/** 选图解码的最长边上限：过大的原图先降采样再进裁剪，避免爆内存。 */
private const val AVATAR_SOURCE_MAX_DIM = 1024

private const val AVATAR_MIN_ZOOM = 1f
private const val AVATAR_MAX_ZOOM = 5f

/**
 * 选图后解码成可裁剪的位图。
 * API 28+ 用 [ImageDecoder]（会自动按 EXIF 方向转正手机拍的竖图）；低版本回退 [BitmapFactory]。
 */
internal fun decodeAvatarSourceBitmap(context: Context, uri: Uri): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > AVATAR_SOURCE_MAX_DIM) {
                decoder.setTargetSampleSize(((longest + AVATAR_SOURCE_MAX_DIM - 1) / AVATAR_SOURCE_MAX_DIM).coerceAtLeast(1))
            }
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return@runCatching null
        var sample = 1
        while (longest / sample > AVATAR_SOURCE_MAX_DIM) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }
}.getOrNull()

/**
 * 约束拖动平移量，保证放大后的图片始终完全盖住正方形预览框（纯函数，便于单测）。返回 [x, y]。
 * 预览规则：图片按 `max(框宽/图宽, 框高/图高) * scale` 缩放后居中绘制，再平移 (panX, panY) 像素。
 */
internal fun clampAvatarPan(
    imageWidth: Int,
    imageHeight: Int,
    viewportPx: Float,
    scale: Float,
    panX: Float,
    panY: Float,
): FloatArray {
    if (imageWidth <= 0 || imageHeight <= 0 || viewportPx <= 0f) return floatArrayOf(0f, 0f)
    val base = maxOf(viewportPx / imageWidth, viewportPx / imageHeight)
    val total = base * scale.coerceAtLeast(AVATAR_MIN_ZOOM)
    val maxX = ((imageWidth * total - viewportPx) / 2f).coerceAtLeast(0f)
    val maxY = ((imageHeight * total - viewportPx) / 2f).coerceAtLeast(0f)
    return floatArrayOf(panX.coerceIn(-maxX, maxX), panY.coerceIn(-maxY, maxY))
}

/**
 * 算出预览框对应的原图正方形裁剪区域（纯函数，便于单测）：返回 `[left, top, size]`（原图像素）。
 * 与 [clampAvatarPan] 使用同一套「铺满 + 缩放 + 平移」坐标。
 */
internal fun avatarCropRect(
    imageWidth: Int,
    imageHeight: Int,
    viewportPx: Float,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
): IntArray {
    if (imageWidth <= 0 || imageHeight <= 0 || viewportPx <= 0f) return intArrayOf(0, 0, 0)
    val base = maxOf(viewportPx / imageWidth, viewportPx / imageHeight)
    val total = base * scale.coerceAtLeast(AVATAR_MIN_ZOOM)
    val cropSize = minOf(viewportPx / total, minOf(imageWidth.toFloat(), imageHeight.toFloat()))
    val size = cropSize.roundToInt().coerceIn(1, minOf(imageWidth, imageHeight))
    val centerX = imageWidth / 2f - offsetX / total
    val centerY = imageHeight / 2f - offsetY / total
    val left = (centerX - cropSize / 2f).roundToInt().coerceIn(0, (imageWidth - size).coerceAtLeast(0))
    val top = (centerY - cropSize / 2f).roundToInt().coerceIn(0, (imageHeight - size).coerceAtLeast(0))
    return intArrayOf(left, top, size)
}

/** 按 [avatarCropRect] 裁出正方形区域并缩放到 [AVATAR_OUTPUT_SIZE]，编码为 PNG 字节。 */
private fun cropAvatarBytes(
    bitmap: Bitmap,
    viewportPx: Float,
    scale: Float,
    offset: Offset,
): ByteArray? = runCatching {
    val rect = avatarCropRect(bitmap.width, bitmap.height, viewportPx, scale, offset.x, offset.y)
    val size = rect[2]
    if (size <= 0) return@runCatching null
    val cropped = Bitmap.createBitmap(bitmap, rect[0], rect[1], size, size)
    val scaled = if (cropped.width == AVATAR_OUTPUT_SIZE) {
        cropped
    } else {
        Bitmap.createScaledBitmap(cropped, AVATAR_OUTPUT_SIZE, AVATAR_OUTPUT_SIZE, true)
    }
    val out = java.io.ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
    if (scaled !== cropped && scaled !== bitmap) scaled.recycle()
    if (cropped !== bitmap) cropped.recycle()
    out.toByteArray()
}.getOrNull()

/**
 * 头像裁剪弹层：正方形预览框内双指缩放 / 拖动调整，九宫格辅助线，确认后回传裁剪好的 PNG 字节。
 * 取消 / 点遮罩直接关闭，不改动原来的头像。
 */
@Composable
internal fun AvatarCropSheet(
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirm: (ByteArray) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var scale by remember(bitmap) { mutableStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var viewportPx by remember(bitmap) { mutableStateOf(0f) }
    var working by remember(bitmap) { mutableStateOf(false) }

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(title = "裁剪头像")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(VaporCorners.Soft)
                    .background(Color.Black)
                    .onSizeChanged { viewportPx = it.width.toFloat() }
                    .pointerInput(bitmap) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val box = size.width.toFloat()
                            if (box <= 0f) return@detectTransformGestures
                            val nextScale = (scale * zoom).coerceIn(AVATAR_MIN_ZOOM, AVATAR_MAX_ZOOM)
                            val factor = nextScale / scale
                            val pivot = centroid - Offset(box / 2f, box / 2f)
                            val raw = offset + pan - pivot * (factor - 1f)
                            val clamped = clampAvatarPan(
                                imageWidth = bitmap.width,
                                imageHeight = bitmap.height,
                                viewportPx = box,
                                scale = nextScale,
                                panX = raw.x,
                                panY = raw.y,
                            )
                            scale = nextScale
                            offset = Offset(clamped[0], clamped[1])
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val box = size.width
                    if (box <= 0f) return@Canvas
                    val base = maxOf(box / bitmap.width, box / bitmap.height)
                    val total = base * scale
                    val drawWidth = bitmap.width * total
                    val drawHeight = bitmap.height * total
                    val left = (box - drawWidth) / 2f + offset.x
                    val top = (box - drawHeight) / 2f + offset.y
                    drawImage(
                        image = imageBitmap,
                        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                        dstSize = IntSize(
                            drawWidth.roundToInt().coerceAtLeast(1),
                            drawHeight.roundToInt().coerceAtLeast(1),
                        ),
                        filterQuality = FilterQuality.Medium,
                    )
                }
                // 九宫格辅助线。
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = size.width / 3f
                    val lineColor = Color.White.copy(alpha = 0.32f)
                    val stroke = 1.dp.toPx()
                    for (i in 1..2) {
                        val p = step * i
                        drawLine(lineColor, Offset(p, 0f), Offset(p, size.height), strokeWidth = stroke)
                        drawLine(lineColor, Offset(0f, p), Offset(size.width, p), strokeWidth = stroke)
                    }
                }
            }
            VaporText(
                text = "双指缩放，拖动调整位置",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(modifier = Modifier.weight(1f))
            VaporTextButton(
                text = "取消",
                enabled = !working,
                onClick = onDismiss,
            )
            VaporTextButton(
                text = "使用这张",
                enabled = !working && viewportPx > 0f,
                onClick = {
                    if (!working && viewportPx > 0f) {
                        working = true
                        val box = viewportPx
                        val curScale = scale
                        val curOffset = offset
                        scope.launch {
                            val bytes = withContext(Dispatchers.Default) {
                                cropAvatarBytes(bitmap, box, curScale, curOffset)
                            }
                            working = false
                            if (bytes != null) onConfirm(bytes)
                        }
                    }
                },
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}