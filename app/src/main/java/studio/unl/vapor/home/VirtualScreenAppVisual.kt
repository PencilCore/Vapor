// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.theme.VaporColors
import kotlin.math.roundToInt

/** 虚拟屏用到的应用视觉信息：真实应用名 + 启动器图标（无法解析时退回包名短名与占位图标）。 */
internal data class AppVisual(
    val label: String,
    val icon: ImageBitmap?,
)

private const val APP_ICON_PX = 128
private val appVisualCache = LruCache<String, AppVisual>(48)

/**
 * 记住某个包 / 用户下的应用名与图标（虚拟屏槽位、二级界面顶栏、已移交主屏卡片共用）。
 * 同步先从内存缓存取；首次解析放在 IO 线程，不阻塞虚拟屏预览首帧。
 */
@Composable
internal fun rememberAppVisual(packageName: String, userId: Int = 0): AppVisual {
    val context = LocalContext.current
    val key = "$userId/$packageName"
    val cached = remember(key) { appVisualCache.get(key) }
    var visual by remember(key) { mutableStateOf(cached) }
    LaunchedEffect(key, context) {
        if (visual != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            loadAppVisual(context.applicationContext, packageName, userId)
        }
        appVisualCache.put(key, loaded)
        visual = loaded
    }
    return visual ?: AppVisual(shortPackage(packageName), null)
}

/** 应用图标：加载中或解析失败时显示屏幕占位图标，尺寸由 [size] 控制。 */
@Composable
internal fun AppIcon(
    packageName: String,
    size: Dp,
    modifier: Modifier = Modifier,
    userId: Int = 0,
    fallbackTint: androidx.compose.ui.graphics.Color = VaporColors.TextTertiary,
) {
    val visual = rememberAppVisual(packageName, userId)
    val icon = visual.icon
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = visual.label,
            contentScale = ContentScale.Fit,
            modifier = modifier.size(size),
        )
    } else {
        Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
            VaporIcon(
                imageVector = VaporGhostIcons.Screen,
                contentDescription = visual.label,
                modifier = Modifier.size((size * 0.7f).coerceAtLeast(12.dp)),
                tint = fallbackTint,
            )
        }
    }
}

private fun loadAppVisual(context: Context, packageName: String, userId: Int): AppVisual {
    if (packageName.isBlank()) return AppVisual("未知应用", null)
    var label: String? = null
    var drawable: Drawable? = null

    // 优先走 LauncherApps：能拿到用户实际看到的启动器图标（自适应图标也能正确取图），并支持分身/工作资料用户。
    runCatching {
        val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? android.content.pm.LauncherApps
            ?: return@runCatching
        val currentUserId = Process.myUid() / 100_000
        val user = if (userId <= 0 || userId == currentUserId) {
            Process.myUserHandle()
        } else {
            runCatching { UserHandle.getUserHandleForUid(userId * 100_000) }.getOrNull() ?: Process.myUserHandle()
        }
        val activity = launcherApps.getActivityList(packageName, user).firstOrNull() ?: return@runCatching
        label = runCatching { activity.label?.toString() }.getOrNull()
        drawable = runCatching { activity.getIcon(0) }.getOrNull()
    }

    // 兜底直接读 PackageManager（无启动入口的系统组件、或 LauncherApps 查不到时）。
    if (drawable == null || label.isNullOrBlank()) {
        runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            if (label.isNullOrBlank()) {
                label = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull()
            }
            if (drawable == null) {
                drawable = runCatching { pm.getApplicationIcon(info) }.getOrNull()
            }
        }
    }

    val bitmap = drawable?.let { runCatching { it.toSquareImageBitmap(APP_ICON_PX) }.getOrNull() }
    return AppVisual(
        label = label?.trim()?.takeIf { it.isNotEmpty() } ?: shortPackage(packageName),
        icon = bitmap,
    )
}

/** 把 Drawable 居中绘制到固定正方形 ARGB 位图：保留透明度，自适应图标的前景/背景都按原比例缩放。 */
private fun Drawable.toSquareImageBitmap(px: Int): ImageBitmap? {
    val iw = intrinsicWidth.takeIf { it > 0 } ?: px
    val ih = intrinsicHeight.takeIf { it > 0 } ?: px
    val scale = minOf(px.toFloat() / iw, px.toFloat() / ih)
    val dw = (iw * scale).roundToInt().coerceAtLeast(1)
    val dh = (ih * scale).roundToInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val left = (px - dw) / 2
    val top = (px - dh) / 2
    setBounds(left, top, left + dw, top + dh)
    draw(canvas)
    return bitmap.asImageBitmap()
}