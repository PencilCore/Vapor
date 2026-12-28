// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.SystemClock
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ScheduledFuture
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 一块由 helper 托管的虚拟屏：
 * - 画面 ImageReader 由 helper 自己创建并挂到 VirtualDisplay 上（App 进程不再持有 Surface / 解码池）；
 * - 记录所属 owner（会话身份）、观察凭据（nonce）、帧序号与最近一次缩略哈希；
 * - 取帧、缩放、压缩、黑帧判断、防堆积排空都在 helper 进程里完成。
 *
 * 线程模型：所有会对 ImageReader 取帧/解码的操作都持有 [readerLock]（同一时刻只有一处在碰 ImageReader
 * 与复用的整屏缓冲），worker 线程做截图/哈希，drainer 线程只在长时间没人取帧时排空旧缓冲防 SurfaceFlinger 卡住。
 */
internal class HostDisplay(
    val displayId: Int,
    val owner: String,
    val virtualDisplay: VirtualDisplay,
    initialReader: ImageReader,
    @Volatile var width: Int,
    @Volatile var height: Int,
    @Volatile var dpi: Int,
) {
    private val readerLock = Any()

    @Volatile
    var reader: ImageReader = initialReader
        private set

    var awakeTask: ScheduledFuture<*>? = null

    /** 这块虚拟屏托管的应用包名（launch / move_to_display 成功时写入，move_to_main 交出主屏后清空）。 */
    @Volatile
    var hostedPackage: String = ""

    /** 正在释放或交出主屏时置 true：暂停「把主屏上的本应用任务拉回虚拟屏」，避免与收尾动作抢任务。 */
    @Volatile
    var reclaimPaused: Boolean = false

    /**
     * 绑定到这块虚拟屏所在显示组的屏幕唤醒锁（Android 16+ 隐藏的 newWakeLock(levelFlags, tag, displayId)）。
     * 持有期间只让本屏的电源组保持亮屏并继续渲染，不影响默认主屏的锁屏/息屏；系统不支持时为 null，回退旧唤醒路径。
     */
    @Volatile
    var displayWakeLock: android.os.PowerManager.WakeLock? = null

    /** 最近一次有取帧 / 读屏 / 触控等操作的时间戳（uptimeMillis）：空闲超过阈值后 helper 停止定时保活与整帧排空，让设备正常休眠。 */
    @Volatile
    var lastUsedAtMs: Long = SystemClock.uptimeMillis()

    /** 最近一次保活 poke（PowerManager.userActivity）的时间戳，避免每个请求都重复 poke。 */
    @Volatile
    var lastAwakePokeAtMs: Long = 0L

    /** 记一次「这块屏正在被使用」：唤醒保活窗口与完整排空随之后延。 */
    fun noteUsed(now: Long = SystemClock.uptimeMillis()) {
        lastUsedAtMs = now
    }

    /** 最近一次读屏/截图签发的坐标观察凭据（一次坐标动作消费，带过期时间）。 */
    @Volatile
    var obsNonce: String? = null

    @Volatile
    var obsAtMs: Long = 0L

    /** 已成功取到的帧序号（每次从 ImageReader 拿到新缓冲并更新画面 +1）。 */
    @Volatile
    var frameSeq: Long = 0L

    @Volatile
    var lastDigest: String = ""

    @Volatile
    var lastFrameAtMs: Long = 0L

    /** 最近一次拿帧/排空的时间戳。 */
    @Volatile
    var lastGrabAtMs: Long = 0L

    /** 最近一次 capture 产出的 JPEG（无新帧时带 fresh=false 回退返回）。 */
    @Volatile
    var cached: CachedFrame? = null

    /** 最近一次 acquireLatestImage 抛错的摘要（用于 NO_FRAME 诊断）；成功取到帧或没报错时为空。 */
    @Volatile
    var lastAcquireError: String = ""
        private set

    // ---- 以下缓冲区受 readerLock 保护，只在持锁时使用 ----
    private var pixelBuffer: ByteBuffer? = null
    private var frameBitmap: Bitmap? = null
    /** 复用 JPEG 编码输出缓冲，避免每帧重新扩容拷贝。受 readerLock 保护。 */
    private var jpegOut: ByteArrayOutputStream? = null
    /** 复用缩放后的输出位图（尺寸不变时不再每帧 createBitmap/recycle 几 MB 的缓冲）。受 readerLock 保护。 */
    private var scaledBitmap: Bitmap? = null
    private val scalePaint: Paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        // SRC 覆盖写：复用缓冲上直接盖掉整幅画面，不叠在上一次的内容上。
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
    }

    /** frameBitmap 当前是否保存着一帧完整、非黑的最新画面（取不到新帧时据此重新编码兜底）。受 readerLock 保护。 */
    private var frameBitmapValid: Boolean = false

    data class CachedFrame(
        val jpegBase64: String,
        val bytes: Int,
        val width: Int,
        val height: Int,
        val srcWidth: Int,
        val srcHeight: Int,
        val digest: String,
        val maxLongSide: Int = 0,
        val quality: Int = 0,
    )

    sealed class Grab {
        class Ok(val reply: CaptureReply) : Grab()
        object NoFrame : Grab()
        object BlackFrame : Grab()
        object DecodeFailed : Grab()
    }

    data class CaptureReply(
        val jpegBase64: String,
        val bytes: Int,
        val width: Int,
        val height: Int,
        val srcWidth: Int,
        val srcHeight: Int,
        val fresh: Boolean,
        val unchanged: Boolean,
        val digest: String,
        val seq: Long,
        val ageMs: Long,
    )

    fun mintNonce(nonce: String, nowMs: Long) {
        obsNonce = nonce
        obsAtMs = nowMs
    }

    fun clearNonce() {
        obsNonce = null
        obsAtMs = 0L
    }

    /** 凭据是否仍然有效（存在、未过期、匹配）。 */
    fun matchesNonce(nonce: String, nowMs: Long, ttlMs: Long): Boolean {
        val expect = obsNonce ?: return false
        if (nonce.isEmpty() || nonce != expect) return false
        return nowMs - obsAtMs <= ttlMs
    }

    /** 换一块新的 ImageReader 并把 VirtualDisplay 的 Surface 换过去；旧 reader 随后关闭。 */
    fun switchReader(newWidth: Int, newHeight: Int, newDpi: Int): Boolean = synchronized(readerLock) {
        val next = newReader(newWidth, newHeight)
        try {
            virtualDisplay.resize(newWidth, newHeight, newDpi)
            virtualDisplay.surface = next.surface
        } catch (t: Throwable) {
            runCatching { next.close() }
            return false
        }
        val old: ImageReader = reader
        reader = next
        width = newWidth
        height = newHeight
        dpi = newDpi
        // 换尺寸后旧缓存帧/缓冲区作废，交给 GC。
        cached = null
        pixelBuffer = null
        frameBitmap = null
        scaledBitmap?.let { runCatching { it.recycle() } }
        scaledBitmap = null
        frameBitmapValid = false
        lastAcquireError = ""
        frameSeq = 0L
        lastDigest = ""
        lastFrameAtMs = 0L
        runCatching { old.close() }
        true
    }

    /** 关闭 ImageReader 并释放缓冲区引用（不调用 VirtualDisplay.release）。 */
    fun closeReader() {
        synchronized(readerLock) {
            runCatching { reader.close() }
            pixelBuffer = null
            frameBitmapValid = false
            frameBitmap?.let { runCatching { it.recycle() } }
            frameBitmap = null
            scaledBitmap?.let { runCatching { it.recycle() } }
            scaledBitmap = null
        }
    }

    /**
     * 取一帧画面：
     * - 最多 [waitMs] 等新帧；拿到新帧直接解码（黑帧只重试一次）；
     * - [freshOnly]=true 且没等到新帧时返回 unchanged（预览轮询省 IPC/解码）；
     * - [freshOnly]=false 且没等到新帧时回退最近一次缓存 JPEG（fresh=false，带 ageMs）；
     * - 按长边 [maxLongSide] 缩放（<=0 表示原尺寸），对缩放后的图算 16 列缩略哈希。
     */
    fun capture(maxLongSide: Int, quality: Int, waitMs: Long, freshOnly: Boolean, ifDigest: String): Grab = synchronized(readerLock) {
        // 手里已经有可用画面（缓存或整屏位图）时，等新帧最多 1200ms：拿不到就回退并标 fresh=false，
        // 不必按「从未出帧」的 6 秒预算空等，也避免错过后永远回退失败。
        val hasFallback = cached != null || frameBitmapValid
        val effectiveWait = if (!freshOnly && hasFallback) min(waitMs, 1_200L) else waitMs
        val deadline = SystemClock.uptimeMillis() + effectiveWait.coerceIn(0L, 10_000L)
        var attempts = 0
        while (true) {
            val image = acquireLocked(deadline)
            if (image == null) {
                if (freshOnly) {
                    return Grab.Ok(
                        CaptureReply(
                            jpegBase64 = "", bytes = 0, width = 0, height = 0, srcWidth = width, srcHeight = height,
                            fresh = false, unchanged = true, digest = lastDigest, seq = frameSeq,
                            ageMs = if (lastFrameAtMs > 0) SystemClock.uptimeMillis() - lastFrameAtMs else -1L,
                        ),
                    )
                }
                // 优先用参数一致（尺寸/质量）的缓存；预览轮询写入的小图缓存不拿来糊弄模型截图，
                // 而是从最近解码的整屏位图按请求参数重新压一张（不依赖「恰好还有新帧」）。
                val c = cached?.takeIf { it.maxLongSide == maxLongSide && it.quality == quality }
                    ?: fallbackEncodeLocked(maxLongSide, quality)
                    ?: cached
                    ?: return Grab.NoFrame
                return Grab.Ok(
                    CaptureReply(
                        jpegBase64 = c.jpegBase64, bytes = c.bytes, width = c.width, height = c.height,
                        srcWidth = c.srcWidth, srcHeight = c.srcHeight, fresh = false, unchanged = false,
                        digest = c.digest, seq = frameSeq,
                        ageMs = if (lastFrameAtMs > 0) SystemClock.uptimeMillis() - lastFrameAtMs else -1L,
                    ),
                )
            }
            var black = true
            try {
                val bitmap = decodeLocked(image)
                if (bitmap == null) {
                    attempts++
                    val remaining = deadline - SystemClock.uptimeMillis()
                    if (attempts >= 2 || remaining <= 0) return Grab.DecodeFailed
                    continue
                }
                black = isMostlyBlackFrame(image, bitmap)
                if (!black) {
                    frameBitmapValid = true
                    val encoded = encodeLocked(bitmap, maxLongSide, quality)
                    frameSeq++
                    lastFrameAtMs = SystemClock.uptimeMillis()
                    lastDigest = encoded.digest
                    val seqNow = frameSeq
                    cached = CachedFrame(
                        jpegBase64 = encoded.jpegBase64, bytes = encoded.bytes, width = encoded.width, height = encoded.height,
                        srcWidth = encoded.srcWidth, srcHeight = encoded.srcHeight, digest = encoded.digest,
                        maxLongSide = maxLongSide, quality = quality,
                    )
                    val unchanged = freshOnly && ifDigest.isNotEmpty() && ifDigest == encoded.digest
                    return Grab.Ok(
                        encoded.copy(
                            seq = seqNow,
                            unchanged = unchanged,
                            fresh = true,
                            ageMs = 0L,
                            jpegBase64 = if (unchanged) "" else encoded.jpegBase64,
                            bytes = if (unchanged) 0 else encoded.bytes,
                        ),
                    )
                }
            } finally {
                runCatching { image.close() }
            }
            if (black) {
                attempts++
                val remaining = deadline - SystemClock.uptimeMillis()
                // 黑帧只重试一次（首帧可能是合成前的空缓冲），仍黑就如实报 BLACK_FRAME。
                if (attempts >= 2 || remaining <= 0) return Grab.BlackFrame
                runCatching { Thread.sleep(min(200L, remaining)) }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        Grab.NoFrame
    }

    /** 只算当前最新帧的缩略哈希（不压 JPEG）：动作后本地比对画面是否变化用。没有新帧返回缓存 digest。 */
    fun probeDigest(waitMs: Long): Pair<String, Boolean> = synchronized(readerLock) {
        val deadline = SystemClock.uptimeMillis() + waitMs.coerceIn(0L, 2_000L)
        var attempts = 0
        while (true) {
            val image = acquireLocked(deadline)
                ?: return (lastDigest.ifEmpty { cached?.digest.orEmpty() }) to false
            var retry = false
            try {
                val bitmap = decodeLocked(image)
                if (bitmap == null || isMostlyBlackFrame(image, bitmap)) {
                    retry = true
                } else {
                    frameBitmapValid = true
                    val digest = digestOf(bitmap, maxLongSide = 0)
                    if (digest.isEmpty()) {
                        retry = true
                    } else {
                        val changed = digest != lastDigest
                        frameSeq++
                        lastFrameAtMs = SystemClock.uptimeMillis()
                        lastDigest = digest
                        // 像素确实变了：旧 JPEG 不再代表当前画面，作废；但 frameBitmap 已更新，
                        // 之后 capture 取不到新帧时会从这里按请求参数重新编码，不会再掉到 NO_FRAME。
                        if (changed) cached = null
                        return digest to changed
                    }
                }
            } finally {
                runCatching { image.close() }
            }
            if (retry) {
                attempts++
                if (attempts >= 2 || SystemClock.uptimeMillis() >= deadline) {
                    return (lastDigest.ifEmpty { cached?.digest.orEmpty() }) to false
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        lastDigest to false
    }

    /**
     * 长时间没人取帧时排空 ImageReader 里堆积的旧缓冲（ImageReader maxImages=3 写满后 SurfaceFlinger 会卡在
     * dequeueBuffer，导致之后取到的都是很久以前的旧帧）。排空时顺手算一次摘要：画面确实变了就更新 digest。
     * [decode]=false 时只丢弃旧缓冲、不整帧解码/算摘要（省电：会话长时间空闲时用，避免每 2.5 秒一次整屏拷贝）。
     */
    fun drainIfIdle(now: Long, idleMs: Long = 2_000L, decode: Boolean = true) {
        if (now - lastGrabAtMs <= idleMs) return
        synchronized(readerLock) {
            if (SystemClock.uptimeMillis() - lastGrabAtMs <= idleMs) return
            val image = runCatching { reader.acquireLatestImage() }.getOrNull()
            lastGrabAtMs = SystemClock.uptimeMillis()
            if (image == null) return
            try {
                if (!decode) return
                val bitmap = decodeLocked(image) ?: return
                if (isMostlyBlackFrame(image, bitmap)) return
                frameBitmapValid = true
                val digest = digestOf(bitmap, maxLongSide = 0)
                if (digest.isNotEmpty() && digest != lastDigest) {
                    frameSeq++
                    lastDigest = digest
                    lastFrameAtMs = lastGrabAtMs
                    // 排空只丢弃缓冲，不能丢弃兜底依据：frameBitmap 已保留这帧，capture 可重新编码。
                    cached = null
                }
            } finally {
                runCatching { image.close() }
            }
        }
    }

    private fun acquireLocked(deadline: Long): Image? {
        while (true) {
            val attempt = runCatching { reader.acquireLatestImage() }
            val img = attempt.getOrNull()
            if (img != null) {
                lastAcquireError = ""
                lastGrabAtMs = SystemClock.uptimeMillis()
                return img
            }
            attempt.exceptionOrNull()?.let { t ->
                lastAcquireError = "${t.javaClass.simpleName}: ${t.message.orEmpty()}".take(140)
            }
            val leftMs = deadline - SystemClock.uptimeMillis()
            if (leftMs <= 0L) return null
            runCatching { Thread.sleep(min(20L, leftMs)) }
        }
    }

    /**
     * 没有新帧可取的兜底：用最近一次成功解码的整屏位图（[frameBitmap]，可能是 probeDigest / drainIfIdle 留下的）
     * 按调用方请求的尺寸与质量重新压一张 JPEG 并写回缓存。
     * 这样「排空/探针消费掉最后一帧」不会让后续截图永远落到 cached=null → NO_FRAME。
     */
    private fun fallbackEncodeLocked(maxLongSide: Int, quality: Int): CachedFrame? {
        val bmp = frameBitmap?.takeIf { frameBitmapValid && !it.isRecycled } ?: return null
        val encoded = runCatching { encodeLocked(bmp, maxLongSide, quality) }.getOrNull() ?: return null
        val frame = CachedFrame(
            jpegBase64 = encoded.jpegBase64, bytes = encoded.bytes, width = encoded.width, height = encoded.height,
            srcWidth = encoded.srcWidth, srcHeight = encoded.srcHeight, digest = encoded.digest,
            maxLongSide = maxLongSide, quality = quality,
        )
        cached = frame
        return frame
    }

    /** 把 Image 的 RGBA_8888 行对齐缓冲拷成 ARGB_8888 Bitmap（复用内部整屏位图）。 */
    private fun decodeLocked(image: Image): Bitmap? {
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0 || w != width || h != height) return null
        val plane = image.planes.singleOrNull() ?: return null
        if (plane.pixelStride != 4 || plane.rowStride < w * 4) return null
        val bytes = w * h * 4
        val bmp = frameBitmap?.takeIf { !it.isRecycled && it.width == w && it.height == h }
            ?: runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull()?.also { frameBitmap = it }
            ?: return null
        // 即将改写复用位图：先标为不可用，调用方确认这是非黑帧后再置 true。
        frameBitmapValid = false
        // 快路径：行无 padding 时直接整块拷贝，省掉逐行循环与一个 10MB 的中转 ByteBuffer。
        // 多块虚拟屏同时预览时每帧都要解码整屏（1080x2400），这里的拷贝开销会被放大 N 倍。
        if (plane.rowStride == w * 4) {
            val src = plane.buffer
            if (src != null) {
                runCatching {
                    src.rewind()
                    if (src.remaining() >= bytes) {
                        bmp.copyPixelsFromBuffer(src)
                        return bmp
                    }
                }
            }
        }
        val pixels = pixelBuffer?.takeIf { it.capacity() == bytes } ?: ByteBuffer.allocate(bytes).also { pixelBuffer = it }
        pixels.clear()
        val rowView = plane.buffer.duplicate()
        for (row in 0 until h) {
            val rowStart = row * plane.rowStride
            if (rowStart + w * 4 > rowView.capacity()) return null
            rowView.limit(rowStart + w * 4)
            rowView.position(rowStart)
            pixels.put(rowView)
        }
        val writtenBytes = pixels.position()
        pixels.limit(writtenBytes)
        pixels.position(0)
        bmp.copyPixelsFromBuffer(pixels)
        return bmp
    }

    private fun encodeLocked(source: Bitmap, maxLongSide: Int, quality: Int): CaptureReply {
        val srcW = source.width
        val srcH = source.height
        val scale = if (maxLongSide > 0) min(1f, maxLongSide.toFloat() / max(srcW, srcH).toFloat()) else 1f
        val outW = (srcW * scale).roundToInt().coerceAtLeast(1)
        val outH = (srcH * scale).roundToInt().coerceAtLeast(1)
        val out = if (outW == srcW && outH == srcH) source else reuseScaledLocked(outW, outH)
        if (out !== source) {
            Canvas(out).drawBitmap(source, Rect(0, 0, srcW, srcH), Rect(0, 0, outW, outH), scalePaint)
        }
        val digest = digestOf(out, maxLongSide = 0)
        val baos = jpegOut ?: ByteArrayOutputStream(1 shl 19).also { jpegOut = it }
        baos.reset()
        out.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(40, 95), baos)
        val bytes = baos.toByteArray()
        return CaptureReply(
            jpegBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
            bytes = bytes.size,
            width = outW,
            height = outH,
            srcWidth = srcW,
            srcHeight = srcH,
            fresh = true,
            unchanged = false,
            digest = digest,
            seq = frameSeq + 1,
            ageMs = 0L,
        )
    }

    /** 取一张可复用的缩放输出位图；目标尺寸变了才重新分配（旧图顺手回收）。调用方需持有 readerLock。 */
    private fun reuseScaledLocked(outW: Int, outH: Int): Bitmap {
        val cur = scaledBitmap
        if (cur != null && !cur.isRecycled && cur.width == outW && cur.height == outH) return cur
        if (cur != null && !cur.isRecycled) runCatching { cur.recycle() }
        return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { scaledBitmap = it }
    }

    /**
     * 黑帧判定优先直接采样 Image 的 RGBA 缓冲：旧实现用 Bitmap.getPixel 逐点读，每帧 8192 次 JNI 调用，
     * 预览轮询每帧都要付一遍；直接读 ByteBuffer 是纯内存访问，省下来的时间直接换成帧率。
     */
    private fun isMostlyBlackFrame(image: Image, bitmap: Bitmap): Boolean {
        val plane = image.planes.singleOrNull()
        if (plane != null && plane.pixelStride == 4) {
            val buf = plane.buffer
            if (buf != null) {
                val fast = runCatching { isMostlyBlackBuffer(buf, plane.rowStride, bitmap.width, bitmap.height) }.getOrNull()
                if (fast != null) return fast
            }
        }
        return isMostlyBlack(bitmap)
    }

    /** 按 64×128 网格直接读 RGBA_8888 缓冲判黑帧（与 [isMostlyBlack] 同口径，仅省掉 JNI 逐点读取）；返回 null 表示缓冲不可用，调用方回退位图采样。 */
    private fun isMostlyBlackBuffer(buf: ByteBuffer, rowStride: Int, width: Int, height: Int): Boolean? {
        if (width <= 0 || height <= 0 || rowStride < width * 4) return null
        val stepX = (width / 64).coerceAtLeast(1)
        val stepY = (height / 128).coerceAtLeast(1)
        val columns = (width + stepX - 1) / stepX
        val rows = (height + stepY - 1) / stepY
        val total = columns * rows
        if (total <= 0) return false
        var darkSamples = 0
        val capacity = buf.capacity()
        for (row in 0 until rows) {
            val rowBase = row * stepY * rowStride
            for (column in 0 until columns) {
                val idx = rowBase + column * stepX * 4
                if (idx + 2 >= capacity) return null
                val red = buf.get(idx).toInt() and 0xFF
                val green = buf.get(idx + 1).toInt() and 0xFF
                val blue = buf.get(idx + 2).toInt() and 0xFF
                val brightness = (red * 30 + green * 59 + blue * 11) / 100
                if (brightness < 12) darkSamples += 1
            }
        }
        return darkSamples * 10000 >= 9995 * total
    }

    companion object {
        private const val DIGEST_WIDTH = 16
        private val FNV_OFFSET = 0xcbf29ce484222325uL
        private val FNV_PRIME = 0x100000001b3uL

        fun newReader(width: Int, height: Int): ImageReader =
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)

        /**
         * 黑帧判定（Vapor 独立实现）。
         *
         * 用 64 列 × 128 行的密网格取点，按 BT.601 整数亮度（30/59/11）判断；亮度 < 12 的点占 99.95% 以上才算全黑。
         * 旧版 24×48 网格 + 98% 阈值会把「纯黑/深色底 + 少量文字图标」的终端、游戏、深色加载页误判成黑帧，
         * 进而把界面树本来就读不到节点的应用误报成空壳屏；加密网格并把允许亮点压到 0.05% 后，真实内容会被保留。
         * 黑帧只是「画面不可信」，不代表 FLAG_SECURE，调用方按不确定状态处理而不是交给模型当成功画面。
         */
        fun isMostlyBlack(bitmap: Bitmap): Boolean =
            isMostlyBlack(bitmap.width, bitmap.height) { x, y -> bitmap.getPixel(x, y) }

        internal inline fun isMostlyBlack(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
            if (width <= 0 || height <= 0) return false
            val stepX = (width / 64).coerceAtLeast(1)
            val stepY = (height / 128).coerceAtLeast(1)
            val columns = (width + stepX - 1) / stepX
            val rows = (height + stepY - 1) / stepY
            val total = columns * rows
            if (total <= 0) return false
            var darkSamples = 0
            for (row in 0 until rows) {
                val y = row * stepY
                for (column in 0 until columns) {
                    val color = pixel(column * stepX, y)
                    val red = (color ushr 16) and 0xFF
                    val green = (color ushr 8) and 0xFF
                    val blue = color and 0xFF
                    val brightness = (red * 30 + green * 59 + blue * 11) / 100
                    if (brightness < 12) darkSamples += 1
                }
            }
            // 亮采样点超过 0.05%（例如深色页面里的文字/图标）就不是黑帧。
            return darkSamples * 10000 >= 9995 * total
        }

        /**
         * 16 列缩略图 FNV-1a 64 位哈希的十六进制串（与旧 App 侧 bitmapDigest 同口径）。空串=计算失败。
         * 直接按网格中心点采样源码位图，不再每帧新建一张 16 列缩略位图再 Canvas 缩放（每帧少一次缩放绘制与两次位图分配）。
         */
        fun digestOf(source: Bitmap, maxLongSide: Int): String {
            var scaled: Bitmap? = null
            val src = if (maxLongSide > 0) {
                val scale = min(1f, maxLongSide.toFloat() / max(source.width, source.height).toFloat())
                if (scale < 1f) {
                    val w = (source.width * scale).roundToInt().coerceAtLeast(1)
                    val h = (source.height * scale).roundToInt().coerceAtLeast(1)
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                        Canvas(bmp).drawBitmap(source, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
                        scaled = bmp
                    }
                } else source
            } else source
            var hash = FNV_OFFSET
            try {
                val w = src.width
                val h = src.height
                if (w <= 0 || h <= 0) return ""
                val tw = DIGEST_WIDTH
                val th = ((tw * h) / w).coerceIn(8, 64)
                for (row in 0 until th) {
                    val sy = (((row * 2 + 1) * h) / (th * 2)).coerceIn(0, h - 1)
                    for (col in 0 until tw) {
                        val sx = (((col * 2 + 1) * w) / (tw * 2)).coerceIn(0, w - 1)
                        val p = src.getPixel(sx, sy)
                        hash = (hash xor (p.toLong() and 0xffffffffL).toULong()) * FNV_PRIME
                    }
                }
            } catch (_: Throwable) {
                return ""
            } finally {
                scaled?.let { runCatching { it.recycle() } }
            }
            return java.lang.String.format("%016x", hash.toLong())
        }
    }
}