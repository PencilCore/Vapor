// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * 一块由后台 helper 托管的虚拟屏（App 侧句柄）：
 *
 * - 建屏、ImageReader、取帧、缩放/压缩/黑帧检测都在 helper 进程完成，App 进程不再持有 Surface 与整帧解码池；
 * - [frames] 只是「UI 预览」的派生产物：仅当界面有订阅者（虚拟屏画布/小窗正在显示）时才按需向 helper 轮询缩略帧，
 *   无人观看时零轮询；预览按已解码的缩略哈希去重，画面没变不传输、不解码；
 * - 模型截图走 [captureJpeg]（一次性向 helper 取帧，带 fresh/ageMs 语义，陈旧帧/黑帧不再当成功画面）；
 * - 所有带屏的指令都携带 [owner]（随机生成的归属标识），helper 强校验 owner 防跨会话操作。
 */
class AgentDisplay private constructor(
    private val host: DisplayHostClient,
    val owner: String,
    val displayId: Int,
    @Volatile var width: Int,
    @Volatile var height: Int,
    @Volatile var dpi: Int,
) {
    private val _frames = MutableStateFlow<Bitmap?>(null)
    /** 预览帧流（只在有订阅者时向 helper 拉取；无新画面/画面未变时不更新）。 */
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pollGate = MutableStateFlow(false)

    @Volatile
    private var released = false

    @Volatile
    private var interactive = false

    @Volatile
    private var highPerformance = false

    @Volatile
    private var nativeFullResolution = false

    /** 省电策略生效时压低预览帧率与分辨率（交互档约 10fps，静止档 250ms 一帧）。 */
    @Volatile
    private var lowPower = false

    /** 模型刚操作过：预览轮询临时升到热区频率（33ms），让用户看到的预览跟手。 */
    @Volatile
    private var hotUntilMs = 0L

    /** 最近一次读屏/截图签发给本会话的坐标观察凭据；坐标动作成功后清空。 */
    @Volatile
    var obsNonce: String = ""

    /**
     * 模型坐标空间：最近一次随结果发给模型的那张读屏图的像素尺寸（原点左上角，x 向右、y 向下）。
     * 没附图（文本模型）或刚建屏/改尺寸尚未附图时缺省为源屏像素（1:1）。
     * 界面树/输入框摘要按该空间输出，tap/swipe 入参按同一比例换算回源屏像素。
     */
    @Volatile
    private var modelSpaceWidth: Int = 0

    @Volatile
    private var modelSpaceHeight: Int = 0

    /** 当前给模型看的坐标空间尺寸：读屏图像素；未记录时退回源屏像素。 */
    val modelImageWidth: Int get() = modelSpaceWidth.takeIf { it > 0 } ?: width
    val modelImageHeight: Int get() = modelSpaceHeight.takeIf { it > 0 } ?: height

    /** 记录这次附图（读屏图 / 截图）的像素尺寸为模型坐标空间；非正数（无图）→ 清空回到源屏像素。 */
    fun setModelSpace(imageWidth: Int, imageHeight: Int) {
        if (imageWidth > 0 && imageHeight > 0) {
            modelSpaceWidth = imageWidth
            modelSpaceHeight = imageHeight
        } else {
            clearModelSpace()
        }
    }

    fun clearModelSpace() {
        modelSpaceWidth = 0
        modelSpaceHeight = 0
    }

    /** 坐标空间是否有效（有屏幕尺寸且有合理的模型空间）。 */
    val modelSpaceActive: Boolean
        get() = width > 0 && height > 0 && modelImageWidth > 0 && modelImageHeight > 0

    /** 源屏像素 → 读屏图坐标（模型空间）的缩放比例。 */
    val modelScaleX: Float get() = DisplayVisionPolicy.modelScaleX(modelImageWidth, width)
    val modelScaleY: Float get() = DisplayVisionPolicy.modelScaleY(modelImageHeight, height)

    /** 当前给模型看的坐标范围（读屏图像素尺寸）。 */
    val modelCoordWidth: Int get() = modelImageWidth
    val modelCoordHeight: Int get() = modelImageHeight

    /** 模型传入的读屏图像素坐标 → 源屏像素。 */
    fun modelToSourceX(x: Float): Float = DisplayVisionPolicy.modelToSourceX(x, modelImageWidth, width)
    fun modelToSourceY(y: Float): Float = DisplayVisionPolicy.modelToSourceY(y, modelImageHeight, height)

    /** 把源屏坐标空间的界面树文本换算成读屏图坐标（模型空间）。 */
    fun treeForModel(rawTreeText: String): String =
        DisplayVisionPolicy.treeToModelSpace(rawTreeText, width, height, modelImageWidth, modelImageHeight)

    /** helper 建屏后自检：全屏窗口模式 / 隐藏输入法策略是否已生效。 */
    @Volatile
    var windowingOk: Boolean = true

    @Volatile
    var imeOk: Boolean = true

    /** 建屏策略自检是否全部通过（供调试自检页展示）。 */
    val imePolicyOk: Boolean get() = windowingOk && imeOk

    /** 预览已知的画面哈希（与 helper 对账：相同说明画面未变，helper 不回传 JPEG）。 */
    @Volatile
    private var knownDigest: String = ""

    /** 最近一次真正拿到新帧（预览或截图）的本地时间戳。 */
    @Volatile
    private var lastFrameAtMs: Long = 0L

    /** 最近一次画面重置（建屏或改尺寸）的墙上时间；改尺寸后旧帧作废，健康检测从这一刻重新计算无画面宽限。 */
    @Volatile
    var frameResetAtMs: Long = System.currentTimeMillis()
        private set

    /** 预览缩略图复用池（仅在解码协程线程上访问；保留最近几帧防止正在绘制的帧被立刻覆盖）。 */
    private val previewPool = ArrayDeque<Bitmap>()

    /** 上一帧（刚被替换下来）：解码复用位图时要跳过它，给 Compose 留一拍 vsync 切到新帧，避免把还在绘制的位图写花。 */
    @Volatile
    private var previousFrame: Bitmap? = null

    /** UI 预览订阅计数：>0 才轮询 helper。 */
    private val gateJob: Job = scope.launch {
        _frames.subscriptionCount.collect { count -> pollGate.value = count > 0 }
    }

    /** 待解码的预览 JPEG（CONFLATED：解码跟不上时只保留最新一帧，旧帧直接丢弃，不排队等消费）。 */
    private val decodeQueue = Channel<String>(Channel.CONFLATED)

    init {
        scope.launch { previewLoop() }
        scope.launch { decodeLoop() }
    }

    /**
     * 预览解码与派发：与轮询解耦。
     * 轮询拿到回包后立刻把下一帧请求发出去，不用等 JPEG 解码 + StateFlow 派发完；
     * 之前「请求 → 等回包 → 解码 → 等下一轮」全串在一条协程里，单帧往返 = 网络/IPC + 解码，帧率被压得很低。
     */
    private suspend fun decodeLoop() {
        for (jpegBase64 in decodeQueue) {
            if (released) break
            val bitmap = decodePreview(jpegBase64)
            if (bitmap == null) {
                // 解码失败：清掉已知摘要，下一轮重新取一张，不让画面停在旧帧上。
                knownDigest = ""
                continue
            }
            if (released) continue
            previousFrame = _frames.value
            _frames.value = bitmap
        }
    }

    private suspend fun previewLoop() {
        while (scope.isActive && !released) {
            // 省电：没有任何界面订阅预览时挂起等待（不再每 120ms 空转一次定时器）；界面重新订阅后立刻恢复轮询。
            _frames.subscriptionCount.first { it > 0 }
            var unchangedStreak = 0
            while (scope.isActive && !released && pollGate.value) {
                val startedAt = SystemClock.uptimeMillis()
                val shortSide = previewShortSide()
                val maxLong = maxLongSideForShortSide(shortSide)
                val reply = runCatching {
                    host.capture(
                        displayId = displayId,
                        owner = owner,
                        maxLongSide = maxLong,
                        quality = previewQuality(),
                        waitMs = 0L,
                        freshOnly = true,
                        ifDigest = knownDigest,
                        observe = false,
                    )
                }.getOrNull()
                val fresh = reply != null && reply.ok && reply.fresh && !reply.unchanged && reply.jpegBase64.isNotEmpty() && !released
                var gotFrame = false
                if (fresh) {
                    val r = reply!!
                    // 摘要与帧时间先记账（下一轮请求立刻要用），解码交给 decodeLoop 异步做。
                    knownDigest = r.digest
                    lastFrameAtMs = SystemClock.uptimeMillis()
                    decodeQueue.trySend(r.jpegBase64)
                    gotFrame = true
                }
                // 画面连续没变（静态页面）时自适应降频：交互 33ms → 最低 500ms，静止预览 100ms → 500ms；
                // 一旦有新帧、或有模型动作进入热区窗口，立即恢复原帧率。
                if (gotFrame) {
                    unchangedStreak = 0
                } else if (reply != null && reply.ok && reply.unchanged) {
                    unchangedStreak++
                }
                val base = frameIntervalMs()
                val interval = if (unchangedStreak >= STATIC_UNCHANGED_STREAK && SystemClock.uptimeMillis() >= hotUntilMs) {
                    maxOf(base * 5, STATIC_BACKOFF_INTERVAL_MS)
                } else base
                val elapsed = SystemClock.uptimeMillis() - startedAt
                delay((interval - elapsed).coerceAtLeast(8L))
            }
        }
    }

    /** 预览解码：按目标尺寸整帧缩放交给 helper 完成，App 只用 inBitmap 轮换复用以外的内存。 */
    private fun decodePreview(base64: String): Bitmap? {
        val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull() ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val current = _frames.value
        val previous = previousFrame
        val reusable = previewPool.firstOrNull {
            it !== current && it !== previous && !it.isRecycled && it.width == w && it.height == h && it.config == Bitmap.Config.ARGB_8888
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
            if (reusable != null) inBitmap = reusable
        }
        val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
            ?: runCatching {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            }.getOrNull()
            ?: return null
        if (reusable != null && decoded !== reusable) previewPool.remove(reusable)
        if (decoded !== current) {
            previewPool.remove(decoded)
            previewPool.addLast(decoded)
            while (previewPool.size > PREVIEW_POOL_SIZE) {
                // 不主动 recycle：UI 侧的 Compose 状态 / 冻结帧可能仍引用池里的旧帧，
                // 多屏卡顿、掉帧时回收正在绘制的 Bitmap 会直接让 Compose 绘制抛异常闪退，交给 GC 回收即可。
                previewPool.removeFirst()
            }
        }
        return decoded
    }

    /**
     * 预览缩略短边长：静止 360、交互 640、高性能 720；原生全分辨率（整屏查看）时取屏幕短边。
     * 多块虚拟屏同时交互预览时每块屏在界面里只占一列，按屏数降一档分辨率，省下 helper 的整帧缩放 / JPEG 编码和 App 解码开销。
     */
    private fun previewShortSide(): Int {
        // 省电档统一用最小预览尺寸（360），减少 helper 缩放编码与 App 解码开销。
        if (lowPower) return PREVIEW_SHORT_SIDE
        // 展开到二级界面 / 主屏接管（整屏查看）时用原生分辨率：以前只在开了「高性能模式」时才生效，
        // 默认档位下整屏还在拿 520 的小图拉大，文字边缘会糊。
        if (nativeFullResolution) return min(width, height).coerceIn(320, 1440)
        if (!interactive) return PREVIEW_SHORT_SIDE
        val load = interactiveDisplayCount.get().coerceAtLeast(1)
        val desired = if (highPerformance) HIGH_PERF_PREVIEW_SHORT_SIDE else INTERACTIVE_PREVIEW_SHORT_SIDE
        if (load <= 1) return desired
        val scaled = when (load) {
            2 -> desired * 85 / 100
            3 -> desired * 70 / 100
            else -> desired * 58 / 100
        }
        return scaled.coerceAtLeast(240)
    }

    /** 预览 JPEG 质量：原生分辨率下给高质量，避免文字边缘被低码率压出块状噪点。 */
    private fun previewQuality(): Int = when {
        lowPower -> PREVIEW_JPEG_QUALITY
        nativeFullResolution -> FULL_RES_PREVIEW_JPEG_QUALITY
        highPerformance -> HIGH_PERF_PREVIEW_JPEG_QUALITY
        interactive -> INTERACTIVE_PREVIEW_JPEG_QUALITY
        else -> PREVIEW_JPEG_QUALITY
    }

    private fun maxLongSideForShortSide(shortSide: Int): Int {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val shortEdge = min(w, h)
        val longEdge = max(w, h)
        if (shortSide >= shortEdge) return longEdge
        return ((longEdge.toLong() * shortSide + shortEdge / 2) / shortEdge).toInt().coerceIn(128, 4096)
    }

    private fun frameIntervalMs(): Long {
        // 多块虚拟屏同时交互预览时按屏数均摊总帧预算（合计约 30fps）：helper 是单 worker 串行取帧，
        // 如果每块屏都按 30fps 轮询，多屏会立刻把 helper 队列和 CPU 打满，界面卡顿甚至拖垮系统。
        val load = interactiveDisplayCount.get().coerceAtLeast(1)
        return when {
            interactive && lowPower -> 100L * load
            interactive && highPerformance && nativeFullResolution -> 16L * load
            interactive && highPerformance -> 24L * load
            interactive -> 33L * load
            lowPower -> 250L * load
            SystemClock.uptimeMillis() < hotUntilMs -> 33L * load
            else -> FRAME_INTERVAL_MS
        }
    }

    /** 交互预览参数（虚拟屏页/小窗打开时）：[enabled]=是否正在交互显示。[highPerformance]/[nativeFullResolution] 由用户高性能开关决定。 */
    fun setInteractive(
        enabled: Boolean,
        highPerformance: Boolean = false,
        nativeFullResolution: Boolean = false,
        lowPower: Boolean = false,
    ) {
        if (released) return
        val wasInteractive = interactive
        this.interactive = enabled
        this.highPerformance = highPerformance
        this.nativeFullResolution = nativeFullResolution
        this.lowPower = lowPower
        if (wasInteractive != enabled) {
            if (enabled) interactiveDisplayCount.incrementAndGet()
            else interactiveDisplayCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    /** 模型刚操作过：短时间内保持热区帧率，用户看到的预览及时跟上。 */
    fun markAgentActive() {
        hotUntilMs = SystemClock.uptimeMillis() + HOT_WINDOW_MS
    }

    fun hasFrame(): Boolean = lastFrameAtMs > 0L || _frames.value != null

    data class CapturedJpeg(
        val jpegBase64: String,
        val byteCount: Int,
        val imageWidth: Int,
        val imageHeight: Int,
        val pixelDigest: Long,
        val fresh: Boolean = true,
        val ageMs: Long = 0L,
    )

    /**
     * 取一张给模型看的画面（helper 内取最新帧、缩放、JPEG 压缩）；[maxLongSide] = 0 表示不缩放（原分辨率 = 屏幕分辨率 1:1，读屏图默认）。
     * [waitMs]：等新帧的预算（冷启动等首帧时传大一些）；无新帧时 helper 回退最近缓存并标 fresh=false；
     * 从未出过帧抛 NO_FRAME，只有黑帧抛 BLACK_FRAME（不再把陈旧帧/黑帧当成功画面交给模型）。
     */
    suspend fun captureJpeg(maxLongSide: Int, quality: Int, waitMs: Long = 1_500L): CapturedJpeg {
        val reply = host.capture(
            displayId = displayId,
            owner = owner,
            maxLongSide = maxLongSide.coerceAtLeast(0),
            quality = quality,
            waitMs = waitMs,
            freshOnly = false,
            observe = true,
        )
        if (!reply.ok) {
            val code = reply.code.ifBlank { "CAPTURE_FAILED" }
            throw DisplayException(
                code,
                reply.message.ifBlank {
                    if (code == "CAPTURE_FAILED") "虚拟屏截图失败：后台服务未返回有效帧" else DisplayErrors.message(code)
                },
            )
        }
        if (reply.nonce.isNotEmpty()) obsNonce = reply.nonce
        val now = SystemClock.uptimeMillis()
        if (reply.fresh) {
            lastFrameAtMs = now
        } else if (reply.ageMs >= 0L) {
            // 回退返回的缓存画面也是真实出过帧的证据：按画面实际时间记账，下次截图不必再按「从未出帧」等 6 秒。
            lastFrameAtMs = (now - reply.ageMs).coerceAtLeast(1L)
        }
        val digest = if (reply.digest.isNotEmpty()) parseDigest(reply.digest) else 0L
        return CapturedJpeg(
            jpegBase64 = reply.jpegBase64,
            byteCount = reply.bytes,
            imageWidth = reply.width,
            imageHeight = reply.height,
            pixelDigest = digest,
            fresh = reply.fresh,
            ageMs = reply.ageMs,
        )
    }

    /** 当前画面的缩略哈希（动作后比对画面有没有变化）；helper 会顺手取一帧新画面算摘要，没有新帧返回上次摘要。 */
    suspend fun currentFrameDigest(waitMs: Long = 150L): Long? {
        val info = runCatching { host.frameInfo(displayId, owner, waitMs) }.getOrNull() ?: return null
        if (info.digest.isEmpty()) return null
        // helper 的 fresh 表示「摘要变了」而不是「有没有有效画面」：静止页面再次探测时 fresh=false，但带 digest/ageMs
        // 同样说明这块屏已经画出过有效帧。按真实帧时间记账，避免静止画面被 health 当成从未出帧而误判空壳/无画面。
        val now = SystemClock.uptimeMillis()
        val frameAt = if (info.fresh || info.ageMs < 0L) now else (now - info.ageMs).coerceAtLeast(1L)
        if (frameAt > lastFrameAtMs) lastFrameAtMs = frameAt
        return parseDigest(info.digest)
    }

    private fun parseDigest(hex: String): Long = runCatching { java.lang.Long.parseUnsignedLong(hex, 16) }.getOrDefault(0L)

    /** 改尺寸（跟随主屏旋转/折叠展开）：helper 重建 ImageReader 并换 VirtualDisplay 的 Surface。 */
    suspend fun resize(newWidth: Int, newHeight: Int, newDpi: Int): Boolean {
        if (released) return false
        val ok = host.resizeDisplay(displayId, owner, newWidth, newHeight, newDpi)
        if (ok) {
            width = newWidth
            height = newHeight
            dpi = newDpi
            knownDigest = ""
            lastFrameAtMs = 0L
            frameResetAtMs = System.currentTimeMillis()
            obsNonce = ""
            clearModelSpace()
            previousFrame = null
            _frames.value = null
            // 不手动 recycle：Compose 可能还握着旧帧，交给 GC。
            previewPool.clear()
        }
        return ok
    }

    /**
     * 轻量探测当前是否真的能取到画面（不返回图片给 UI）。
     * 自动重启判断用：避免仅凭「没人截过图」误判为无画面；发现确实有帧时同时刷新 [lastFrameAtMs]。
     */
    suspend fun probeFrame(waitMs: Long = 250L): Boolean = currentFrameDigest(waitMs) != null

    /**
     * 释放虚拟屏（helper 侧会先清空该屏任务再 release，并返回收据）。
     * 返回 true 表示已确认释放（或 helper 已退出 / 早已释放）；false 表示释放未确认完成，调用方应保留会话稍后重试。
     */
    suspend fun release(): Boolean {
        if (released) return true
        val receipt = host.releaseDisplay(displayId, owner)
        if (!receipt.ok) return false
        closeLocal()
        return true
    }

    private fun closeLocal() {
        released = true
        if (interactive) {
            interactive = false
            interactiveDisplayCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
        pollGate.value = false
        scope.cancel()
        previousFrame = null
        _frames.value = null
        // 同上：关闭会话时界面可能还握着最后一帧（冻结帧），不手动 recycle，避免绘制回收位图导致闪退。
        previewPool.clear()
        obsNonce = ""
        clearModelSpace()
    }

    companion object {
        /** 当前处于交互预览（虚拟屏页可见 / 正在接管）的虚拟屏数量：多屏同看时用来均摊预览帧预算。 */
        private val interactiveDisplayCount = AtomicInteger(0)
        const val PREVIEW_SHORT_SIDE = 360
        const val INTERACTIVE_PREVIEW_SHORT_SIDE = 640
        const val HIGH_PERF_PREVIEW_SHORT_SIDE = 720
        const val PREVIEW_JPEG_QUALITY = 55
        const val INTERACTIVE_PREVIEW_JPEG_QUALITY = 72
        const val HIGH_PERF_PREVIEW_JPEG_QUALITY = 78
        const val FULL_RES_PREVIEW_JPEG_QUALITY = 82
        const val FRAME_INTERVAL_MS = 100L
        const val HOT_WINDOW_MS = 4_000L
        /** 连续多少次轮询都回报「画面未变」后开始降频省电。 */
        const val STATIC_UNCHANGED_STREAK = 4
        /** 降频后的轮询间隔下限：静态页面最低 2 次/秒，避免持续空轮询 helper。 */
        const val STATIC_BACKOFF_INTERVAL_MS = 500L
        private const val PREVIEW_POOL_SIZE = 4

        /**
         * 让 helper 创建虚拟屏（ImageReader 由 helper 自建，App 只拿 displayId/owner 句柄）。
         * 失败时按错误码抛出带中文指引的 [DisplayException]。
         */
        suspend fun create(host: DisplayHostClient, width: Int, height: Int, dpi: Int, refreshRateHz: Float = 0f): AgentDisplay {
            val owner = "own-" + UUID.randomUUID().toString()
            val json = host.createDisplay(owner = owner, width = width, height = height, dpi = dpi, refreshRateHz = refreshRateHz)
            val displayId = json.optInt("displayId", -1)
            if (displayId <= 0) throw DisplayException("CREATE_FAILED", "虚拟屏后台服务返回了无效的 displayId")
            val display = AgentDisplay(host, owner, displayId, width, height, dpi)
            display.windowingOk = json.optBoolean("windowingOk", true)
            display.imeOk = json.optBoolean("imeOk", true)
            return display
        }
    }
}