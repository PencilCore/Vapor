// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.PowerManager
import android.util.Base64
import android.view.WindowManager
import com.pencilcore.vapor.android.display.DisplayException
import com.pencilcore.vapor.android.display.DisplayScreenshotStore
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.core.VisionCapability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * screenshot 工具的纯 JVM 逻辑：参数归一化、文件名安全化与去重（可在单元测试里直接跑）。
 */
internal object ScreenshotLogic {
    const val DEFAULT_JPEG_QUALITY = 85
    const val MIN_QUALITY = 1
    const val MAX_QUALITY = 100
    const val MAX_NAME_CHARS = 48

    /** 来源：auto（默认：有虚拟屏会话时虚拟屏，否则真实主屏）/ foreground（真实主屏）/ display（后台虚拟屏）。 */
    fun parseSource(raw: String?): String? = when (raw?.trim()?.lowercase().orEmpty()) {
        "", "auto" -> "auto"
        "foreground", "main", "screen", "前台", "主屏" -> "foreground"
        "display", "virtual", "虚拟屏" -> "display"
        else -> null
    }

    /** 图片格式：png（默认，无损）/ jpeg（体积更小，配合 quality）。 */
    fun parseFormat(raw: String?): String? = when (raw?.trim()?.lowercase().orEmpty()) {
        "", "png" -> "png"
        "jpg", "jpeg" -> "jpeg"
        else -> null
    }

    fun parseQuality(raw: Int?): Int = (raw ?: DEFAULT_JPEG_QUALITY).coerceIn(MIN_QUALITY, MAX_QUALITY)

    /**
     * 文件名（不含扩展名）：取路径最后一段、去掉图片扩展名，只保留字母/数字/汉字/下划线/连字符，最长 [MAX_NAME_CHARS]。
     * 空 / 全是非法字符时返回 null（用默认名）。
     */
    fun sanitizeBaseName(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val leaf = trimmed.substringAfterLast('/').substringAfterLast('\\')
        val lower = leaf.lowercase(Locale.US)
        val stem = listOf(".png", ".jpg", ".jpeg", ".webp")
            .firstOrNull { lower.endsWith(it) }
            ?.let { leaf.dropLast(it.length) } ?: leaf
        val safe = stem.replace(Regex("[^\\p{L}\\p{N}_-]"), "_").trim('_', '-')
        return safe.take(MAX_NAME_CHARS).trim('_', '-').ifBlank { null }
    }

    /** 同名文件已存在时依次追加 _2、_3… 序号。 */
    fun uniqueFileName(base: String, ext: String, exists: (String) -> Boolean): String {
        var candidate = "$base.$ext"
        var seq = 2
        while (exists(candidate)) {
            candidate = "${base}_${seq}.$ext"
            seq++
        }
        return candidate
    }

    /** 默认文件名（不含扩展名）：主屏 screenshot_<stamp>；虚拟屏 screenshot_<displayId>_<stamp>。 */
    fun defaultBaseName(source: String, displayId: String?, now: Long): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        if (source != "display") return "screenshot_$stamp"
        val id = displayId?.replace(Regex("[^A-Za-z0-9_-]"), "_")?.take(24)?.takeIf { it.isNotBlank() }
        return if (id != null) "screenshot_${id}_$stamp" else "screenshot_virtual_$stamp"
    }

    fun extOf(format: String): String = if (format == "png") "png" else "jpg"

    fun mimeOf(format: String): String = if (format == "png") "image/png" else "image/jpeg"
}

/**
 * 模型可调用的「截图并保存」工具（name = screenshot，带参数）：
 * - 来源：真实主屏（source=foreground，无障碍截屏，Android 11+）或后台虚拟屏（source=display，Android 14+）；
 * - 参数：source / display_id / name / format / quality / save（给视觉模型的读屏图就是这张原分辨率截图本身，不缩放：屏幕缩放必须和屏幕一致）；
 * - 落盘：按原分辨率保存到应用 image 目录（filesDir/images/，与 display 截图同一目录），
 *   路径写进结果 details.savedScreenshot，App 据此把截图挂到本次回复里给用户看；任何模型都能调用
 *   （文本模型看不到图，但截图是给用户看的）。
 */
internal class ScreenshotTools(private val env: ToolEnv) {
    private val manager: VirtualDisplayManager get() = VirtualDisplayManager.get(env.context)

    fun all(): List<DeviceTool> = listOf(screenshotTool())

    /** 一次截图落盘 + 视觉图编码的结果（error 非空表示这次没截成，直接原样返回给模型）。 */
    private data class SavedPayload(
        val file: File? = null,
        val visionBase64: String? = null,
        val visionMime: String? = null,
        val visionWidth: Int = 0,
        val visionHeight: Int = 0,
        val bytes: Int = 0,
        val error: String? = null,
    )

    private fun screenshotTool(): DeviceTool = env.tool(
        name = "screenshot",
        label = "截图并保存",
        description = "Take a screenshot and save it as an image file for the user (any model, including text-only ones). " +
            "source=auto (default) captures the virtual display when one exists, otherwise the real main screen; source=foreground | display chooses explicitly. " +
            "The picture is saved at original resolution to the image directory (filesDir/images/) and attached to this reply so the user sees it. " +
            "Parameters: name (file name without directory; default screenshot_<yyyyMMdd-HHmmss>), format (png default | jpeg), quality (JPEG 1–100, default 85), " +
            "save (default true: save and attach; false = don't save or attach), " +
            "display_id (virtual display to capture; default the most recently used). " +
            "On the main screen the capture needs the accessibility service (Android 11+); screen-off / protected pages come back black and are never saved. " +
            "It is NOT a way to read the screen: text-only models get no picture (use foreground(action=\"ui\") or display(action=\"ui\") to read the screen); vision models also get the picture. " +
            "Call it when the user asks to take, save or see a screenshot.",
        parameters = toolSchema() {
            put("source", stringParam("Which screen to capture: auto (default: the virtual display if one exists, else the real main screen) | foreground (real main screen) | display (a background virtual display)"))
            put("display_id", stringParam("source=display: virtual display ID to capture (omit = the most recently used virtual display)"))
            put("name", stringParam("Optional file name without directory, e.g. \"homepage\" → homepage.png (extension added from format; invalid characters become _; duplicate names get _2, _3…)"))
            put("format", stringParam("Image format: png (default, lossless) | jpeg (smaller; see quality)"))
            put("quality", intParam("JPEG quality 1–100, default 85 (ignored for png)"))
            put("save", boolParam("Default true: save the screenshot file and attach it to this reply for the user to see. false: do not save and do not attach (vision models only, to just look at the screen)"))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "screenshot",
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
        executionMode = ToolExecutionMode.SEQUENTIAL,
        // 只读观察类工具：暂停期间 / 放行后也允许执行，不按暂停前旧计划作废。
        pauseStaleExempt = { true },
    ) { params -> execute(params) }

    private suspend fun execute(params: JsonElement): AgentToolResult<Any?> {
        val rawSource = params.stringArg("source")
        val source = ScreenshotLogic.parseSource(rawSource)
            ?: return errorResult("source 只能是 auto / foreground / display，收到：$rawSource")
        val rawFormat = params.stringArg("format")
        val format = ScreenshotLogic.parseFormat(rawFormat)
            ?: return errorResult("format 只能是 png 或 jpeg，收到：$rawFormat")
        val quality = ScreenshotLogic.parseQuality(params.intArg("quality"))
        val save = params.boolArg("save") ?: true
        val vision = VisionCapability.currentModelSeesImages
        if (!save && !vision) {
            return errorResult(
                "save=false 只对视觉模型有意义：当前模型不支持图片输入（文本模型），看不到任何截图。" +
                    "给用户看请用 save=true 截图保存；读屏请用 foreground(action=\"ui\") / display(action=\"ui\")。",
            )
        }
        val nameBase = ScreenshotLogic.sanitizeBaseName(params.stringArg("name"))
        val displayId = params.stringArg("display_id")?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedSource = when {
            source != "auto" -> source
            displayId != null -> "display"
            else -> autoSource()
        }
        return when (resolvedSource) {
            "display" -> captureDisplay(displayId, nameBase, format, quality, save, vision)
            else -> captureForeground(nameBase, format, quality, save, vision)
        }
    }

    /** auto：有虚拟屏会话（含最近使用的那块）时截虚拟屏，否则截真实主屏。 */
    private fun autoSource(): String {
        if (!LowSdkPolicy.supportsVirtualDisplay) return "foreground"
        val hasDisplay = runCatching { manager.current() != null }.getOrDefault(false)
        return if (hasDisplay) "display" else "foreground"
    }

    // ---- 真实主屏（无障碍截屏） ----

    private suspend fun captureForeground(
        nameBase: String?,
        format: String,
        quality: Int,
        save: Boolean,
        vision: Boolean,
    ): AgentToolResult<Any?> {
        if (!ensureA11y()) return errorResult(a11yNotReadyMessage())
        if (!screenInteractive()) {
            return errorResult("真实主屏已熄屏：此时截图会是全黑，读不到任何内容；请先点亮屏幕后再试。")
        }
        val locked = keyguardLocked()
        val shot = VaporAccessibilityService.screenshot() ?: return errorResult(a11yNotReadyMessage())
        if (!shot.startsWith("截图已保存：")) return errorResult(shot)
        val path = shot.removePrefix("截图已保存：").substringBefore('\n').trim()
        val (w, h) = screenSize()
        val fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()
        val now = System.currentTimeMillis()
        val payload = withContext(Dispatchers.IO) {
            var decoded: Bitmap? = null
            try {
                val bmp = BitmapFactory.decodeFile(path)
                    ?: return@withContext SavedPayload(error = "主屏截图已保存但读取失败：$path")
                decoded = bmp
                if (isBlackFrame(bmp)) {
                    return@withContext SavedPayload(
                        error = "截到的画面是全黑的（屏幕可能刚熄灭，或当前界面不允许截屏），没有保存任何文件；请先点亮屏幕" +
                            (if (locked) "并解锁" else "") + "后再试，或改用 foreground(action=\"ui\") 读界面树。",
                    )
                }
                // 原分辨率、所选格式/质量的字节（保存文件与「不缩图的视觉图」共用）。
                val fileBytes: ByteArray? = if (format == "png") {
                    runCatching { File(path).readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: encodeBitmap(bmp, "png", 100)
                } else {
                    encodeBitmap(bmp, "jpeg", quality)
                }
                val saved: File? = if (save && fileBytes != null) {
                    val base = nameBase ?: ScreenshotLogic.defaultBaseName("foreground", null, now)
                    val fileName = ScreenshotLogic.uniqueFileName(base, ScreenshotLogic.extOf(format)) { name ->
                        File(DisplayScreenshotStore.dir(env.context), name).exists()
                    }
                    DisplayScreenshotStore.saveNamed(env.context, fileName, fileBytes)
                } else null
                var visionBase64: String? = null
                var visionMime: String? = null
                var visionW = 0
                var visionH = 0
                if (vision && fileBytes != null) {
                    // 屏幕缩放必须和屏幕一致：给视觉模型的读屏图就是原分辨率截图本身（不缩放）。
                    visionBase64 = Base64.encodeToString(fileBytes, Base64.NO_WRAP)
                    visionMime = ScreenshotLogic.mimeOf(format)
                    visionW = bmp.width
                    visionH = bmp.height
                }
                SavedPayload(saved, visionBase64, visionMime, visionW, visionH, fileBytes?.size ?: 0)
            } catch (e: OutOfMemoryError) {
                SavedPayload(error = "主屏截图处理失败：内存不足")
            } catch (e: Exception) {
                SavedPayload(error = "主屏截图处理失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                runCatching { decoded?.recycle() }
                runCatching { File(path).delete() }
            }
        }
        payload.error?.let { return errorResult(it) }
        val lockNote = if (locked) "当前处于锁屏界面（未解锁）：画面是锁屏上的内容（时间、日期、通知等），不是某个应用的界面。\n" else ""
        val fgText = if (locked) "锁屏界面" else fg ?: "未知"
        val head = lockNote + "已截取真实主屏画面 ${w}x${h}（当前前台：$fgText）。"
        val savedNote = when {
            payload.file != null -> "截图已保存到 image 目录：${payload.file.absolutePath}（${formatLabel(format)} ${payload.bytes}B），并已附在本次回复里给用户看。"
            save -> "截图未能写入 image 目录（应用私有存储不可用）。"
            else -> "save=false：未保存文件（仅把画面随本次结果发给视觉模型）。"
        }
        val visionNote = when {
            !vision -> "当前模型不支持图片输入，你看不到这张截图（不要凭空描述画面；读屏请用 foreground(action=\"ui\") 或 display(action=\"ui\")）。"
            payload.visionBase64 != null -> "随结果附带截图。"
            else -> ""
        }
        return buildResult(head + savedNote + visionNote, payload)
    }

    // ---- 后台虚拟屏 ----

    private suspend fun captureDisplay(
        displayIdArg: String?,
        nameBase: String?,
        format: String,
        quality: Int,
        save: Boolean,
        vision: Boolean,
    ): AgentToolResult<Any?> {
        if (!LowSdkPolicy.supportsVirtualDisplay) {
            return errorResult("当前系统不支持后台虚拟屏（需要 Android 14 / API 34 及以上），请改用 source=\"foreground\" 截取真实主屏。")
        }
        if (!env.gate.isAvailable(DeviceCapability.VIRTUAL_DISPLAY)) {
            return errorResult(env.gate.status(DeviceCapability.VIRTUAL_DISPLAY).detail)
        }
        val ownerConvId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
        try {
            manager.checkOwner(displayIdArg, ownerConvId)
        } catch (t: Throwable) {
            return errorResult("后台虚拟屏截图失败：${t.message ?: t.javaClass.simpleName}")
        }
        var effectiveId = displayIdArg
        try {
            val resolved = manager.resolveSessionForAction(effectiveId, ownerConvId)
            if (resolved != null && resolved.session.id != effectiveId) effectiveId = resolved.session.id
        } catch (t: DisplayException) {
            return errorResult("后台虚拟屏截图失败（${t.code}）：${t.message ?: ""}")
        }
        val shot = try {
            withContext(Dispatchers.IO) {
                manager.screenshot(effectiveId, maxLongSide = 0, jpegQuality = DisplayScreenshotStore.JPEG_QUALITY)
            }
        } catch (t: Throwable) {
            val code = (t as? DisplayException)?.code
            val hint = when (code) {
                "NO_DISPLAY" -> "当前没有可截图的虚拟屏：可改用 source=\"foreground\" 截取真实主屏，或先用 display(action=\"open_app\") 打开应用。"
                "NO_FRAME", "BLACK_FRAME" -> "虚拟屏当前没有有效画面（可能仍在启动或全黑），可稍后重试；仍不行改截真实主屏（source=\"foreground\"）。"
                else -> ""
            }
            return errorResult("后台虚拟屏截图失败${if (code != null) "（$code）" else ""}：${t.message ?: ""}$hint")
        }
        val now = System.currentTimeMillis()
        val payload = withContext(Dispatchers.IO) {
            var bitmap: Bitmap? = null
            try {
                val raw = Base64.decode(shot.jpegBase64, Base64.DEFAULT)
                if (raw.isEmpty()) return@withContext SavedPayload(error = "后台虚拟屏截图数据为空，没有保存任何文件。")
                val sameJpeg = format == "jpeg" && quality == DisplayScreenshotStore.JPEG_QUALITY
                var fileBytes: ByteArray = raw
                if (!sameJpeg) {
                    bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    val encoded = bitmap?.let { encodeBitmap(it, format, quality) }
                    if (encoded != null) fileBytes = encoded
                }
                val saved: File? = if (save) {
                    val base = nameBase ?: ScreenshotLogic.defaultBaseName("display", shot.info.id, now)
                    val fileName = ScreenshotLogic.uniqueFileName(base, ScreenshotLogic.extOf(format)) { name ->
                        File(DisplayScreenshotStore.dir(env.context), name).exists()
                    }
                    DisplayScreenshotStore.saveNamed(env.context, fileName, fileBytes)
                } else null
                var visionBase64: String? = null
                var visionMime: String? = null
                var visionW = 0
                var visionH = 0
                if (vision) {
                    // 屏幕缩放必须和屏幕一致：给视觉模型的读屏图就是原分辨率截图本身（不缩放）。
                    visionBase64 = Base64.encodeToString(fileBytes, Base64.NO_WRAP)
                    visionMime = ScreenshotLogic.mimeOf(format)
                    visionW = shot.imageWidth
                    visionH = shot.imageHeight
                }
                SavedPayload(saved, visionBase64, visionMime, visionW, visionH, fileBytes.size)
            } catch (e: OutOfMemoryError) {
                SavedPayload(error = "后台虚拟屏截图处理失败：内存不足")
            } catch (e: Exception) {
                SavedPayload(error = "后台虚拟屏截图处理失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                runCatching { bitmap?.recycle() }
            }
        }
        payload.error?.let { return errorResult(it) }
        val freshNote = if (shot.fresh) "" else "；注意：当前没有新帧，这是约 ${shot.ageMs.coerceAtLeast(0)}ms 前的缓存画面（界面可能刚变化，必要时稍后再截一次）"
        val head = "后台虚拟屏 ${shot.info.id}（${shot.info.packageName}）画面 ${shot.info.width}x${shot.info.height}$freshNote。"
        val savedNote = when {
            payload.file != null -> "截图已保存到 image 目录：${payload.file.absolutePath}（${formatLabel(format)} ${payload.bytes}B），并已附在本次回复里给用户看。"
            save -> "截图未能写入 image 目录（应用私有存储不可用）。"
            else -> "save=false：未保存文件（仅把画面随本次结果发给视觉模型）。"
        }
        val visionNote = when {
            !vision -> "当前模型不支持图片输入，你看不到这张截图（不要凭空描述画面；读屏请用 display(action=\"ui\")）。"
            payload.visionBase64 != null -> "随结果附带截图。"
            else -> ""
        }
        return buildResult(head + savedNote + visionNote, payload)
    }

    private fun buildResult(text: String, payload: SavedPayload): AgentToolResult<Any?> {
        val details = payload.file?.let { file -> buildJsonObject { put("savedScreenshot", file.absolutePath) } }
        return if (payload.visionBase64 != null) {
            okResultWithImage(text, payload.visionBase64, payload.visionMime ?: "image/jpeg").copy(details = details)
        } else {
            okResult(text).copy(details = details)
        }
    }

    private fun formatLabel(format: String): String = if (format == "png") "PNG" else "JPEG"

    // ---- 编码 / 缩放 ----

    /** 位图按 [format] 编码：png（无损，质量参数忽略）或 jpeg（[quality] 1–100）。 */
    private fun encodeBitmap(bitmap: Bitmap, format: String, quality: Int): ByteArray? = try {
        val out = ByteArrayOutputStream()
        val compressFormat = if (format == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val ok = bitmap.compress(compressFormat, if (format == "png") 100 else quality, out)
        if (ok && out.size() > 0) out.toByteArray() else null
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: Exception) {
        null
    }

    // ---- 真实主屏的环境检查（与 ForegroundTools 的截图分支同口径） ----

    private fun a11yReady(): Boolean =
        VaporAccessibilityService.isEnabled(env.context) && VaporAccessibilityService.isConnected()

    private fun a11yNotReadyMessage(): String =
        "无障碍服务未开启或未连接（已尝试自动重启仍未恢复）。请告诉用户在 系统设置 → 无障碍 → Vapor 屏幕读取 中手动关开一次；" +
            "不要自己进入系统设置去无障碍页点开关（会把 Vapor 自己的屏幕读取关掉）。" +
            "只想后台操作时优先用 display 后台虚拟屏；虚拟屏不可用时才回退 foreground。"

    private suspend fun ensureA11y(): Boolean {
        if (a11yReady()) return true
        val healed = runCatching { AccessibilityDiagnostics.autoHeal(env.context) }.getOrDefault(false)
        return healed && a11yReady()
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = env.context.getSystemService(WindowManager::class.java)
        val bounds = if (android.os.Build.VERSION.SDK_INT >= 30) wm?.currentWindowMetrics?.bounds else null
        val width = bounds?.width() ?: env.context.resources.displayMetrics.widthPixels
        val height = bounds?.height() ?: env.context.resources.displayMetrics.heightPixels
        return width.coerceAtLeast(1) to height.coerceAtLeast(1)
    }

    private fun screenInteractive(): Boolean =
        runCatching { env.context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull() ?: true

    private fun keyguardLocked(): Boolean =
        runCatching { env.context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked }.getOrNull() ?: false

    /** 采样整张截图（16×24 网格）判断是不是全黑帧：息屏 / 受保护界面截出来是黑的。 */
    private fun isBlackFrame(bmp: Bitmap): Boolean {
        val cols = 16
        val rows = 24
        val samples = IntArray(cols * rows)
        var n = 0
        for (r in 0 until rows) {
            val y = ((r + 0.5f) * bmp.height / rows).toInt().coerceIn(0, bmp.height - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * bmp.width / cols).toInt().coerceIn(0, bmp.width - 1)
                samples[n++] = runCatching { bmp.getPixel(x, y) }.getOrDefault(0)
            }
        }
        return ForegroundLogic.isNearlyBlack(samples)
    }
}