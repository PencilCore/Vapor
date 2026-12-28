// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.util.Base64
import com.pencilcore.vapor.android.LowSdkPolicy
import com.pencilcore.vapor.android.ScreenSample
import com.pencilcore.vapor.android.VaporAccessibilityService
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 加速模式 · 执行期屏幕变化采样器（借鉴同类后台看屏 / 最新帧思路，独立实现）：
 *
 * - 只在「加速模式开着 + 有任务模式会话在跑 + 屏幕亮着」时由 ChatViewModel 驱动 `sampleOnce`（见 startSpeedScreenWatch）；
 * - 变化检测：虚拟屏走 helper 的只读画面摘要探测（`VirtualDisplayManager.peekFrameDigest`：不做界面树 dump、
 *   不签发坐标凭据、不改模型坐标空间）；没有虚拟屏时走无障碍轻量主屏抽帧（原分辨率 JPEG，不补浮层、不写盘），
 *   解成缩略图后按 16×24 网格采样灰度算签名，全黑帧丢弃；
 * - 存储：内存环形缓存最近 [MAX_FRAMES] 帧（时间戳 + 来源 + 包名 + 尺寸 + 签名；主屏帧另带原分辨率 JPEG），
 *   初始基线不算变化，之后每次「签名和上一帧不同」记为一次变化并写入 [latestChange]；
 * - 消费：ChatViewModel 的 contextAugmenter 在最新变化比上次告知更新、且晚于模型最近一次成功读屏时，
 *   给下一步模型请求追加一条「屏幕已变化，距上次读屏 X 秒」的动态附注，提醒模型别拿旧图 / 旧坐标操作
 *   （抽帧只在本地 diff，不发给模型）。
 *
 * 熄屏直接返回（零抓屏开销）；关掉加速模式 / 没有任务在跑 / 轮次结束时由调用方 [reset] 清空。
 */
object ScreenWatchSampler {
    /** 环形缓存保留的最近帧数。 */
    const val MAX_FRAMES = 3
    /** 主屏轻量抽帧的 JPEG 质量（只做变化检测与原分辨率留存，不是给模型看的读屏图）。 */
    const val FOREGROUND_JPEG_QUALITY = 60
    private const val THUMB_COLS = 16
    private const val THUMB_ROWS = 24
    /** 网格平均亮度低于它视为全黑帧（息屏 / 受保护界面），不算有效画面。 */
    private const val BLACK_MEAN_LUM = 6

    /** 采样到的一帧（时间戳 + 来源 + 尺寸 + 内容签名；主屏帧带原分辨率 JPEG，虚拟屏帧靠 helper 自带帧缓存）。 */
    data class WatchedFrame(
        val timestampMs: Long,
        val source: String,
        val packageName: String?,
        val width: Int,
        val height: Int,
        val signature: String,
        val jpegBase64: String?,
    )

    /** 一次「屏幕相对上一帧变了」的记录（初始基线不算变化）。 */
    data class FrameChange(
        val timestampMs: Long,
        val source: String,
        val packageName: String?,
        val width: Int,
        val height: Int,
        val changeCount: Int,
    )

    private val lock = Any()
    private val frames = ArrayDeque<WatchedFrame>()
    private var lastSignature: String? = null
    private var changeCount = 0
    @Volatile
    private var latestChange: FrameChange? = null
    @Volatile
    private var lastSampleAtMs = 0L
    @Volatile
    private var lastReadAtMs = 0L

    /** 最近一次「相对上一帧变了」的画面变化；关掉加速模式 / 没有任务在跑 / 轮次结束时清空。 */
    fun latestChange(): FrameChange? = latestChange

    /** 最近一次成功采样到的帧（不论有没有变化）。 */
    fun latestFrame(): WatchedFrame? = synchronized(lock) { frames.lastOrNull() }

    /** 环形缓存里的最近几帧（旧 → 新）。 */
    fun frames(): List<WatchedFrame> = synchronized(lock) { frames.toList() }

    /** 最近一次成功采样的时间（0 = 还没采过）。 */
    fun lastSampleAt(): Long = lastSampleAtMs

    /** 模型最近一次读屏（display / foreground / screenshot 工具返回）的时间，用于附注里的「距上次读屏 Xs」。 */
    fun noteScreenRead() {
        lastReadAtMs = System.currentTimeMillis()
    }

    fun lastScreenReadAt(): Long = lastReadAtMs

    /** 清空环形缓存与变化基线（关掉加速模式 / 没有任务在跑 / 轮次结束时调用）；模型读屏时间保留。 */
    fun reset() {
        synchronized(lock) {
            frames.clear()
            lastSignature = null
            changeCount = 0
            latestChange = null
            lastSampleAtMs = 0L
        }
    }

    /**
     * 采一帧并做变化检测（挂起，内部切 IO）。返回本次是否成功采到画面（不论有没有变化）。
     */
    suspend fun sampleOnce(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!screenInteractive(context)) return@withContext false
        val manager = VirtualDisplayManager.get(context)
        val display = if (LowSdkPolicy.supportsVirtualDisplay) {
            runCatching { manager.current() }.getOrNull()
        } else {
            null
        }
        if (display != null) {
            // 有虚拟屏在用就只盯虚拟屏：helper 摘要暂时读不到时宁可这一拍跳过，也不退化去抓主屏
            // （任务正在虚拟屏里操作，主屏画面变化与它无关，会制造误报附注）。
            val digest = runCatching { manager.peekFrameDigest(display.id) }.getOrNull()
            if (digest == null || digest == 0L) return@withContext false
            recordSnapshot(
                signature = "display:${display.id}:${digest.toString(16)}",
                source = "virtual display ${display.id}",
                packageName = display.packageName,
                width = display.width,
                height = display.height,
                jpegBase64 = null,
            )
            return@withContext true
        }
        val shot: ScreenSample = runCatching {
            VaporAccessibilityService.sampleScreenJpeg(FOREGROUND_JPEG_QUALITY)
        }.getOrNull() ?: return@withContext false
        val signature = thumbnailSignature(shot.jpegBytes) ?: return@withContext false
        val pkg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()
        recordSnapshot(
            signature = "foreground:$signature",
            source = "real main screen",
            packageName = pkg,
            width = shot.width,
            height = shot.height,
            jpegBase64 = Base64.encodeToString(shot.jpegBytes, Base64.NO_WRAP),
        )
        true
    }

    private fun recordSnapshot(
        signature: String,
        source: String,
        packageName: String?,
        width: Int,
        height: Int,
        jpegBase64: String?,
    ) {
        val now = System.currentTimeMillis()
        val pkg = packageName?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            lastSampleAtMs = now
            if (signature == lastSignature) return
            val hadBaseline = lastSignature != null || frames.isNotEmpty()
            lastSignature = signature
            frames.addLast(
                WatchedFrame(
                    timestampMs = now,
                    source = source,
                    packageName = pkg,
                    width = width,
                    height = height,
                    signature = signature,
                    jpegBase64 = jpegBase64,
                ),
            )
            while (frames.size > MAX_FRAMES) frames.removeFirst()
            if (hadBaseline) {
                changeCount += 1
                latestChange = FrameChange(now, source, pkg, width, height, changeCount)
            }
        }
    }

    private fun screenInteractive(context: Context): Boolean =
        runCatching { context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull() ?: true

    /** 把 JPEG 解成缩略图（最大边缩到 64–128px），按 16×24 网格采样灰度生成签名；全黑帧返回 null。 */
    private fun thumbnailSignature(jpeg: ByteArray): String? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) {
            null
        } else {
            var sample = 1
            while (w / (sample * 2) >= 64 && h / (sample * 2) >= 64) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
            if (bmp == null) {
                null
            } else {
                try {
                    var hash = 1_125_899_906_842_597L
                    var sum = 0L
                    for (r in 0 until THUMB_ROWS) {
                        val y = ((r + 0.5f) * bmp.height / THUMB_ROWS).toInt().coerceIn(0, bmp.height - 1)
                        for (c in 0 until THUMB_COLS) {
                            val x = ((c + 0.5f) * bmp.width / THUMB_COLS).toInt().coerceIn(0, bmp.width - 1)
                            val px = bmp.getPixel(x, y)
                            val lum = (((px shr 16) and 0xFF) * 299 + ((px shr 8) and 0xFF) * 587 + (px and 0xFF) * 114) / 1000
                            sum += lum
                            hash = hash * 31 + lum
                        }
                    }
                    val mean = sum / (THUMB_COLS * THUMB_ROWS)
                    if (mean <= BLACK_MEAN_LUM) null else "w=${bmp.width}x${bmp.height}:h=$hash:l=$mean"
                } finally {
                    bmp.recycle()
                }
            }
        }
    } catch (t: Throwable) {
        null
    }
}