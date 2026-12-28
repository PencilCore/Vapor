// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.view.WindowManager
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.android.display.AppGuard
import com.pencilcore.vapor.android.display.DisplayVisionPolicy
import com.pencilcore.vapor.android.display.VirtualDisplaySettings
import com.pencilcore.vapor.android.display.fnv1a64
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.core.VisionCapability
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * 真实主屏给模型的坐标空间：与虚拟屏一致，坐标就是主屏读屏图的像素坐标（原点左上角）；读屏图与屏幕原分辨率 1:1（不缩放），
 * 所以就是屏幕像素。界面树/输入框摘要换算到这张图的像素空间再展示（1:1 时原样），tap/double_tap/long_press/swipe 入参按同一比例换算回源屏像素；
 * 没有附图（文本模型）或截图失败时用主屏原始像素（1:1）。
 */
private object ForegroundModelSpace {
    @Volatile
    private var imageW: Int = 0

    @Volatile
    private var imageH: Int = 0

    /** 记录这次附图（主屏读屏图）的像素尺寸为模型坐标空间；非正数（无图）→ 清空回到源屏像素。 */
    fun set(imageW: Int, imageH: Int) {
        if (imageW > 0 && imageH > 0) {
            this.imageW = imageW
            this.imageH = imageH
        } else {
            clear()
        }
    }

    fun clear() {
        imageW = 0
        imageH = 0
    }

    /** 当前给模型看的坐标范围（读屏图像素尺寸；没附图时=源屏像素）。 */
    fun coordWidth(srcW: Int, srcH: Int): Int = imageW.takeIf { it > 0 } ?: srcW
    fun coordHeight(srcW: Int, srcH: Int): Int = imageH.takeIf { it > 0 } ?: srcH

    /** 把源屏坐标空间的界面树文本换算成给模型看的读屏图坐标（模型空间）。 */
    fun treeForModel(rawTreeText: String, srcW: Int, srcH: Int): String =
        DisplayVisionPolicy.treeToModelSpace(rawTreeText, srcW, srcH, coordWidth(srcW, srcH), coordHeight(srcW, srcH))

    /** 给模型看的可编辑输入框摘要（坐标换算到读屏图坐标）。 */
    fun editableSummary(fields: List<DisplayEditableField>, actionName: String, srcW: Int, srcH: Int): String {
        if (fields.isEmpty() || srcW <= 0 || srcH <= 0) return VaporAccessibilityService.formatEditableSummary(fields, actionName)
        val mw = coordWidth(srcW, srcH)
        val mh = coordHeight(srcW, srcH)
        val scaled = fields.map {
            it.copy(
                boundsLeft = DisplayVisionPolicy.sourceToModelX(it.boundsLeft, srcW, mw),
                boundsTop = DisplayVisionPolicy.sourceToModelY(it.boundsTop, srcH, mh),
                boundsRight = DisplayVisionPolicy.sourceToModelX(it.boundsRight, srcW, mw),
                boundsBottom = DisplayVisionPolicy.sourceToModelY(it.boundsBottom, srcH, mh),
            )
        }
        return VaporAccessibilityService.formatEditableSummary(scaled, actionName)
    }

    /** 模型传入的读屏图像素坐标 → 源屏像素。 */
    fun toSourceX(x: Float, srcW: Int, srcH: Int): Float =
        DisplayVisionPolicy.modelToSourceX(x, coordWidth(srcW, srcH), srcW)

    fun toSourceY(y: Float, srcW: Int, srcH: Int): Float =
        DisplayVisionPolicy.modelToSourceY(y, coordHeight(srcW, srcH), srcH)
}

/** 主屏动作后自检附带的界面树块最大字符数（与虚拟屏动作后界面树的 ACTION_TREE_MAX_CHARS 一致）。 */
private const val FOREGROUND_POST_ACTION_TREE_MAX_CHARS = 12_000

/**
 * 最近一次主屏观察凭据（foreground 的 ui / screenshot 时记录）。
 * 主屏随时会变（通知、弹窗、锁屏、用户自己切 app）：动作前用它校验「屏幕还是不是模型刚才看到的那一屏」，
 * 与虚拟屏 display 的坐标凭据（包名 + 一次性 nonce）对齐——前台变了 / 锁屏状态变了 / 尺寸变了 / 超过 3 分钟
 * 就拒绝执行并要求先 foreground(action="ui") 重新观察，避免拿旧坐标点到新页面上。
 */
private object ForegroundObservation {
    data class Snap(
        val packageName: String,
        val locked: Boolean,
        val srcW: Int,
        val srcH: Int,
        val modelW: Int,
        val modelH: Int,
        val treeDigest: Long,
        val atElapsedMs: Long,
    )

    /** 凭据有效期：与虚拟屏坐标凭据一致（3 分钟）。 */
    const val TTL_MS = 180_000L

    @Volatile
    private var last: Snap? = null

    fun remember(packageName: String, locked: Boolean, srcW: Int, srcH: Int, treeText: String) {
        last = Snap(
            packageName,
            locked,
            srcW,
            srcH,
            ForegroundModelSpace.coordWidth(srcW, srcH),
            ForegroundModelSpace.coordHeight(srcW, srcH),
            fnv1a64(treeText),
            SystemClock.elapsedRealtime(),
        )
    }

    fun last(): Snap? = last

    fun clear() {
        last = null
    }
}

/**
 * 真实主屏前台工具（group = "foreground"）：
 * - 用于「用户明确指派用前台/主屏」「屏幕倾向为前台」或「display 虚拟屏确实不可用」时的操作；
 * - 虚拟屏 / 自动倾向下仍优先 display 后台虚拟屏（系统提示词 + 工具说明约束）；
 * - 提供完整前台能力：open_app（真实拉到主屏前台）、status、ui、screenshot、tap、click_text、
 *   long_press、swipe（含 edge 屏幕边缘起手，用于侧边栏/抽屉）、text、clear/delete、key/back/home/recents 等。
 */
internal class ForegroundTools(private val env: ToolEnv) {
    fun all(): List<DeviceTool> = listOf(foregroundTool())

    private fun a11yReady(): Boolean =
        VaporAccessibilityService.isEnabled(env.context) && VaporAccessibilityService.isConnected()

    private fun a11yNotReadyMessage(): String =
        "无障碍服务未开启或未连接（已尝试自动重启仍未恢复）。请告诉用户在 系统设置 → 无障碍 → Vapor 屏幕读取 中手动关开一次；" +
            "不要自己进入系统设置去无障碍页点开关（会把 Vapor 自己的屏幕读取关掉）。" +
            "只想后台操作时优先用 display 后台虚拟屏；虚拟屏不可用时才回退 foreground。"

    /**
     * 无障碍掉线自愈：系统在 Vapor 被强停 / 崩溃 / 部分 ROM 切应用后会把它从无障碍列表里摘掉，
     * 这里用 Root 自动把系统设置写回并等待重新连接；没有 Root 或恢复失败才让调用方返回提示。
     */
    private suspend fun ensureA11y(): Boolean {
        if (a11yReady()) return true
        val healed = runCatching { AccessibilityDiagnostics.autoHeal(env.context) }.getOrDefault(false)
        return healed && a11yReady()
    }

    /** 主屏前台是 Vapor 自己时禁止用前台工具操作自身，避免误点聊天界面/设置页。 */
    private suspend fun selfGuard(): String? {
        val fg = VaporAccessibilityService.foregroundPackage()
        if (fg == env.context.packageName) {
            return "主屏前台是 Vapor 自己（当前聊天界面），不能用 foreground 的点击/滑动/输入/读屏操作自身。" +
                "调整 Vapor 自身请优先用 vapor_* 工具（vapor_update_settings 改设置、vapor_get_state 看状态等）；" +
                "要操作其他应用请先 foreground(action=\"open_app\", package=目标应用)，或改用 display 后台虚拟屏；" +
                "要让用户看到 Vapor 本身可用 foreground(action=\"open_app\", package=\"${env.context.packageName}\")（已在前台时不会重复启动）。"
        }
        return null
    }

    /** Vapor 自身作为前台目标时的说明：foreground 只负责把 Vapor 调到前台，操作自身仍走 vapor_* 工具。 */
    private fun selfOpenHint(): String =
        "调整 Vapor 请优先用 vapor_* 工具（vapor_update_settings 改设置、vapor_get_state 看状态等）；" +
            "foreground 只把 Vapor 调到前台给用户看，不要用 foreground 操作 Vapor 自身界面。"

    private data class GuardResult(val halt: String?, val caution: String)

    /** 主屏前台应用刚出现风险控制提示后的短暂停手窗口（约 30 秒），仅在检测到风险提示后写入。 */
    @Volatile
    private var guardHaltUntilMs: Long = 0L
    @Volatile
    private var guardHaltPackage: String? = null

    private suspend fun guardForeground(): String? {
        val fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull() ?: return null
        return fg.takeIf { it != env.context.packageName }
    }

    /**
     * 全应用自动操作保护 · 动作前检查（对所有主屏前台应用生效）：
     * - 冷却期内 / 当前页面就是风险控制提示：返回停止文案交还用户，不重试、不绕过；
     * - 正常情况：加入拟人化随机间隔（多数 0.65–1.6 秒，少量 3–5 秒阅读停顿）后放行，并附带当前敏感页/敏感目标提醒（只提示不拦截）。
     */
    private suspend fun guardPrecheck(action: String, clickTarget: String? = null): GuardResult {
        val fg = guardForeground() ?: return GuardResult(null, "")
        val now = SystemClock.uptimeMillis()
        val left = if (guardHaltPackage == fg) guardHaltUntilMs - now else 0L
        if (left > 0) {
            val sec = ((left + 999) / 1000).coerceAtLeast(1)
            return GuardResult(
                "当前应用刚出现风险控制提示，已暂停自动操作约 ${sec} 秒（$action）：请交还用户手动查看并按应用提示处理，不要重试、不要尝试绕过。",
                "",
            )
        }
        val dump = runCatching { VaporAccessibilityService.dumpForegroundTree() }.getOrNull()
        val screenText = dump?.text.orEmpty()
        // 系统设置里 Vapor 自己的无障碍（屏幕读取）开关页 / 停用确认框：任何点击都不许做（开了再点就是关）。
        if (ForegroundLogic.isOwnAccessibilitySettings(fg, screenText)) {
            return GuardResult(ForegroundLogic.ACCESSIBILITY_SETTINGS_HALT, "")
        }
        val risk = AppGuard.inspectRiskControl(screenText)
        if (risk != null) {
            guardHaltPackage = fg
            guardHaltUntilMs = now + AppGuard.RISK_HALT_MS
            return GuardResult(AppGuard.notice(risk), "")
        }
        // 应用端硬拦截：批量删除 / 清空照片、视频、文件等不可逆页面，任何确认模式下都拒绝自动操作。
        AppGuard.inspectDestructive(screenText)?.let { return GuardResult(AppGuard.notice(it), "") }
        val caution = buildString {
            if (!clickTarget.isNullOrBlank()) {
                val hit = AppGuard.sensitiveTarget(clickTarget)
                if (hit != null) {
                    append("\n⚠️ 自动操作保护提醒：目标文字「${clickTarget.take(24)}」疑似敏感操作「$hit」，请优先交给用户确认或手动完成；仅当用户明确要求时继续，不要尝试绕过风控。")
                }
            }
            AppGuard.inspect(screenText)?.let { append("\n⚠️ ").append(AppGuard.notice(it)) }
        }
        // 加速模式同样缩短主屏动作的拟人化间隔（120–360ms），常规模式仍是 0.65–5.5s 的随机停顿。
        delay(
            if (runCatching { VirtualDisplaySettings.speedMode() || VirtualDisplaySettings.voiceControlFastPacing() }.getOrDefault(false)) {
                AppGuard.nextFastPacingDelayMs()
            } else {
                AppGuard.nextPacingDelayMs()
            },
        )
        return GuardResult(null, caution.toString())
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = env.context.getSystemService(WindowManager::class.java)
        val bounds = if (Build.VERSION.SDK_INT >= 30) wm?.currentWindowMetrics?.bounds else null
        val width = bounds?.width() ?: env.context.resources.displayMetrics.widthPixels
        val height = bounds?.height() ?: env.context.resources.displayMetrics.heightPixels
        return width.coerceAtLeast(1) to height.coerceAtLeast(1)
    }

    /** 屏幕是否亮着（interactive）。 */
    private fun screenInteractive(): Boolean =
        runCatching { env.context.getSystemService(PowerManager::class.java)?.isInteractive }.getOrNull() ?: true

    /** 是否处于锁屏（未解锁）。 */
    private fun keyguardLocked(): Boolean =
        runCatching { env.context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked }.getOrNull() ?: false

    /**
     * 动作前的观察凭据校验：主屏是否还是模型上次 foreground(action="ui"/"screenshot") 看到的那一屏。
     * - 没有观察记录：放行（首次直接操作不做限制）；
     * - 锁屏状态 / 前台包名 / 屏幕尺寸与观察时不一致，或超过 [ForegroundObservation.TTL_MS]：返回 STALE_SNAPSHOT 错误文案，要求先重新读屏。
     */
    private suspend fun observationStaleMessage(action: String): String? {
        val snap = ForegroundObservation.last() ?: return null
        val locked = keyguardLocked()
        if (locked != snap.locked) {
            return "STALE_SNAPSHOT：主屏锁屏状态已变化（${if (locked) "现在处于锁屏界面" else "现在已解锁"}），上次观察到的界面与坐标已失效。" +
                "请先 foreground(action=\"ui\") 重新读屏后再 $action。"
        }
        if (!locked) {
            val fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()
            if (!fg.isNullOrBlank() && snap.packageName.isNotBlank() && fg != snap.packageName) {
                return "STALE_SNAPSHOT：主屏前台已从 ${snap.packageName} 变成 $fg，上次看到的界面树与坐标已失效。" +
                    "请先 foreground(action=\"ui\") 重新读屏后再 $action（不要拿旧坐标点新页面）。"
            }
        }
        val (w, h) = screenSize()
        if (snap.srcW != w || snap.srcH != h) {
            return "STALE_SNAPSHOT：主屏尺寸已变化（${snap.srcW}x${snap.srcH} → ${w}x${h}，可能旋转了屏幕），上次的界面与坐标已失效。" +
                "请先 foreground(action=\"ui\") 重新读屏后再 $action。"
        }
        val modelW = ForegroundModelSpace.coordWidth(w, h)
        val modelH = ForegroundModelSpace.coordHeight(w, h)
        if (modelW != snap.modelW || modelH != snap.modelH) {
            return "STALE_SNAPSHOT：主屏坐标空间已变化（${snap.modelW}x${snap.modelH} → ${modelW}x${modelH}，附图/模型能力变了），上次界面树里的坐标已失效。" +
                "请先 foreground(action=\"ui\") 重新读屏后再 $action。"
        }
        val ageMs = SystemClock.elapsedRealtime() - snap.atElapsedMs
        if (ageMs > ForegroundObservation.TTL_MS) {
            return "STALE_SNAPSHOT：上次 foreground 读屏已过去 ${ageMs / 1000} 秒（超过 ${ForegroundObservation.TTL_MS / 1000} 秒），主屏可能已变化。" +
                "请先 foreground(action=\"ui\") 重新观察后再 $action。"
        }
        return null
    }

    /** 主屏界面树的模型态文本块：标题 + 坐标空间说明 + 可编辑输入框摘要 + 界面树（与 foreground(action="ui") 同格式，坐标可直接照抄）。 */
    private fun foregroundTreeBlock(fg: String, dump: DisplayTreeDump, w: Int, h: Int, title: String): String {
        val summary = ForegroundModelSpace.editableSummary(dump.editableFields, "foreground", w, h)
        val coordW = ForegroundModelSpace.coordWidth(w, h)
        val coordH = ForegroundModelSpace.coordHeight(w, h)
        return buildString {
            append(title).append("\n")
            append("主屏前台 ${fg.ifBlank { "未知" }} 界面树：(x,y) 是 ${coordW}x${coordH} 像素坐标（原点左上角，有附图时与所附截图同尺寸），可直接照抄给 tap/swipe。")
            if (summary.isNotBlank()) append("\n").append(summary)
            append("\n").append(ForegroundModelSpace.treeForModel(dump.text, w, h))
        }
    }

    /**
     * 主屏动作后自检（对齐虚拟屏 afterAction 的轻量版）：重新读一次主屏界面树，与动作前的观察凭据对比并告诉模型
     * 「界面已变化 / 没检测到变化」；有变化时把最新界面树（视觉模型再附一张读屏图）直接附在结果里，
     * 模型不用再单独调一次 foreground(action="ui") 确认。同时把这次读到的界面记为新的观察凭据（坐标与有效期续给下一步）。
     */
    private suspend fun foregroundPostCheck(before: ForegroundObservation.Snap?, base: String): AgentToolResult<Any?> {
        if (!a11yReady()) return okResult(base)
        if (keyguardLocked()) {
            ForegroundObservation.clear()
            return okResult(base)
        }
        val dump = runCatching { VaporAccessibilityService.dumpForegroundTree() }.getOrNull()
        if (dump == null || dump.windowCount <= 0 || dump.text.isBlank()) {
            ForegroundObservation.clear()
            return okResult(
                base + "\n[自动检查] 动作后没能读到主屏界面树，无法确认界面是否变化；" +
                    "下一步请先 foreground(action=\"ui\") 重新观察，不要沿用旧坐标盲点。",
            )
        }
        val (w, h) = screenSize()
        val fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull().orEmpty().ifBlank { dump.activePackage }
        val digest = fnv1a64(dump.text)
        val changed: Boolean? = when {
            before == null -> null
            before.packageName != fg || before.srcW != w || before.srcH != h -> true
            else -> before.treeDigest != digest
        }
        // 先抓图并记录读屏图坐标空间，再拼界面树块，保证附带的树与图处于同一坐标系；
        // 文本模型没有图 → 坐标回到源屏原始像素 1:1；抓图失败则沿用上一次附图的坐标空间（最近一次附图没变）。
        val vision = VisionCapability.currentModelSeesImages && !runCatching { VirtualDisplaySettings.voiceControlFastPacing() }.getOrDefault(false)
        val shot = if (vision) captureForegroundShot(false) else null
        when {
            shot is ForegroundShotResult.Ok -> ForegroundModelSpace.set(shot.width, shot.height)
            !vision -> ForegroundModelSpace.clear()
        }
        // 这次读到的就是模型接下来要依据的当前界面：记成新的观察凭据（旧界面与旧坐标作废，3 分钟有效期重新计时）。
        ForegroundObservation.remember(fg, locked = false, srcW = w, srcH = h, treeText = dump.text)
        // 读屏图尺寸变了 = 模型坐标空间换了（例如屏幕旋转/分辨率变化）：旧树里的坐标已对不上当前附图，必须重发全量树。
        val coordW = ForegroundModelSpace.coordWidth(w, h)
        val coordH = ForegroundModelSpace.coordHeight(w, h)
        val spaceChanged = before != null && (before.modelW != coordW || before.modelH != coordH)
        val changedNow: Boolean? = if (changed == null) null else changed || spaceChanged
        val text = buildString {
            append(base).append("\n[自动检查] ").append(
                when (changedNow) {
                    true -> if (changed == false) {
                        "界面内容没有变化，但附图尺寸变了（读屏图坐标空间已更新），下面按新尺寸重新给出当前界面树。"
                    } else {
                        "界面已变化。"
                    }
                    false -> "界面没有变化（界面树与动作前一致：可能动作未生效，或该页面是自绘/无节点页面）。"
                    null -> "已重新读屏得到当前界面。"
                },
            )
            if (changedNow == false) {
                append("上一条给出的界面树与坐标仍然有效；不要原样重复这次动作——先确认坐标确实照抄自最新界面树，")
                append("再换一个控件或换条路线（例如 key 4 返回上一页），或者如实告诉用户卡在哪里。")
            } else {
                append("下面附上动作后的最新主屏界面树，直接据此决定下一步即可，不用再单独调 foreground(action=\"ui\") 确认。")
            }
        }
        val treeBlock = if (changedNow != false) {
            DeviceLogic.truncate(foregroundTreeBlock(fg, dump, w, h, "[动作后界面树]"), FOREGROUND_POST_ACTION_TREE_MAX_CHARS)
        } else {
            null
        }
        val out = buildString {
            append(text)
            if (!treeBlock.isNullOrBlank()) append("\n").append(treeBlock)
            if (shot is ForegroundShotResult.Ok) append("\n").append(foregroundAttachNote())
        }
        return if (shot is ForegroundShotResult.Ok) okResultWithImage(out, shot.base64, shot.mimeType) else okResult(out)
    }

    /**
     * 读屏：锁屏时读锁屏界面（时间/日期/通知），已解锁时读当前前台应用窗口。
     * 系统小帮手浮层显示中：浮层是 Vapor 自己的顶层 Activity，无障碍窗口列表里只剩它自己、拿不到底下应用窗口；
     * 底层屏幕在浮层期间不会变化，所以直接返回唤起小帮手那一刻抓到的原屏幕界面树快照
     * （由 SystemHelperActivity 在浮层窗口挂出来之前抓取，见 OverlayOcclusion.underlyingTree）。
     * 不再临时隐藏浮层再读：藏/显一次会让小帮手页面在屏幕上闪一下。
     */
    private suspend fun dumpScreenTree(locked: Boolean): DisplayTreeDump? {
        if (locked) return VaporAccessibilityService.dumpLockscreenTree()
        OverlayOcclusion.underlyingTreeSnapshot()?.let { return it }
        return VaporAccessibilityService.dumpForegroundTree()
    }

    /** 采样整张截图（16×24 网格）判断是不是全黑帧：息屏/受保护界面截出来是黑的，不能让模型对黑图读字。 */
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

    /** 主屏读屏图抓取结果：成功带编码后的 base64 与尺寸，失败带可读原因。 */
    private sealed interface ForegroundShotResult {
        data class Ok(val base64: String, val mimeType: String, val width: Int, val height: Int) : ForegroundShotResult
        data class Failed(val message: String) : ForegroundShotResult
    }

    /**
     * 给视觉模型（识图模型）抓一张主屏读屏图：屏幕缩放必须和屏幕一致——不缩放、不重压，直接把无障碍服务存好的
     * 原分辨率 PNG 原图字节发给模型（主屏多大，读屏图就多大）。
     * 模型坐标空间就取这张图的像素尺寸（= 屏幕像素，原点左上角）：界面树按它换算（1:1 原样），tap/swipe 入参再换算回源屏像素。
     * foreground(action="ui") 与 foreground(action="screenshot") 共用；失败不抛异常，返回 [ForegroundShotResult.Failed]（带可读原因）。
     */
    private suspend fun captureForegroundShot(locked: Boolean): ForegroundShotResult {
        val shot = VaporAccessibilityService.screenshot()
            ?: return ForegroundShotResult.Failed(a11yNotReadyMessage())
        if (!shot.startsWith("截图已保存：")) return ForegroundShotResult.Failed(shot)
        val path = shot.removePrefix("截图已保存：").substringBefore('\n').trim()
        val decoded = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }
            ?: return ForegroundShotResult.Failed("主屏截图已保存但读取失败：$path")
        val shotW = decoded.width
        val shotH = decoded.height
        // 全黑帧（息屏 / 受保护界面截出来就是黑的）：别把黑图当画面交给模型去「读文字」。
        val blackFrame = withContext(Dispatchers.IO) {
            isBlackFrame(decoded).also {
                if (it) {
                    decoded.recycle()
                    runCatching { File(path).delete() }
                }
            }
        }
        if (blackFrame) {
            return ForegroundShotResult.Failed(
                "截到的画面是全黑的（屏幕可能刚熄灭，或当前界面不允许截屏），读不到任何文字；请先点亮屏幕" +
                    (if (locked) "并解锁" else "") + "后再试，或改用 foreground(action=\"ui\") 读界面树。",
            )
        }
        // 不缩放：原图直发（PNG 字节原样给模型，尺寸 = 屏幕分辨率 1:1）。
        val encoded = withContext(Dispatchers.IO) {
            val raw = runCatching { File(path).readBytes() }.getOrNull()
            runCatching { decoded.recycle() }
            runCatching { File(path).delete() }
            raw?.takeIf { it.isNotEmpty() }
        } ?: return ForegroundShotResult.Failed("主屏截图已保存但读取失败：$path")
        return ForegroundShotResult.Ok(
            base64 = Base64.encodeToString(encoded, Base64.NO_WRAP),
            mimeType = "image/png",
            width = shotW,
            height = shotH,
        )
    }

    /** 视觉模型读屏附图的统一说明：与虚拟屏共用同一段文案（不提截图/源屏像素尺寸）。 */
    private fun foregroundAttachNote(): String = ScreenOperationPrompts.VISION_ATTACH_NOTE

    private suspend fun waitForeground(packageName: String, timeoutMs: Long): String? {
        if (!a11yReady()) return null
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val fg = VaporAccessibilityService.foregroundPackage()
            if (fg == packageName) return fg
            delay(120)
        }
        return VaporAccessibilityService.foregroundPackage()
    }

    private fun appLabel(pkg: String): String = runCatching {
        val pm = env.context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun actionLabel(action: String): String = when (action) {
        "open_app" -> "打开应用"
        "ui" -> "屏幕读取"
        "screenshot" -> "查看画面"
        "tap" -> "点击屏幕"
        "double_tap" -> "双击屏幕"
        "click_text" -> "点击文字"
        "long_press" -> "长按屏幕"
        "swipe" -> "滑动屏幕"
        "text" -> "输入文字"
        "clear" -> "清空输入"
        "key", "back", "home", "recents", "notifications", "quick_settings" -> "系统操作"
        else -> action
    }

    private suspend fun markForeground(action: String, pkg: String? = null, label: String? = null) {
        val own = env.context.packageName
        val explicit = pkg?.takeIf { it.isNotBlank() }
        val fg = runCatching { VaporAccessibilityService.foregroundPackage() }.getOrNull()?.takeIf { it.isNotBlank() }
        if (explicit == own) return
        if (explicit == null && fg == own) return
        // 即使暂时读不到前台包名也要激活悬浮球（带上次的应用名兜底），
        // 避免应用切换瞬间 / 无障碍窗口还没刷新时“操作了但 Vapor logo 不显示”。
        val target = explicit ?: fg
        val resolvedLabel = label?.takeIf { it.isNotBlank() }
            ?: target?.let(::appLabel)
            ?: ForegroundOverlayBus.state.value.appLabel
        // 前台悬浮球激活（不 dismiss 虚拟屏球：两条总线按最近动作时间切换显示模式，避免切换瞬间球消失再滑入）。
        ForegroundOverlayBus.activate(target, resolvedLabel, actionLabel(action))
    }

    /** root 兜底：把已安装应用的启动入口提到主屏（display 0）最前，不清理/不重建原任务。 */
    private suspend fun rootAmStartMain(component: String): Pair<Boolean, String> {
        val result = runCatching {
            RootAccess.run("/system/bin/am start --user current --display 0 -n $component")
        }.getOrNull()
        val ok = result != null && !result.timedOut && result.exitCode == 0 &&
            !result.output.contains("Error:") && !result.output.contains("Exception")
        val detail = result?.output?.trim()?.take(180) ?: result?.error ?: "Root 不可用"
        return ok to detail
    }

    private fun afterOpenHint(): String {
        // 文本模型看不到截图：别再把「看画面用 screenshot」塞给它，读屏只指向 ui。
        val look = if (VisionCapability.currentModelSeesImages) "看画面用 foreground(action=\"screenshot\")；" else ""
        return "如果用户只是让打开应用，直接一句短话回复即可，不用再读屏；还要继续操作时再用 foreground(action=\"ui\") 读屏找坐标；$look" +
            "侧边栏/抽屉用 foreground(action=\"swipe\", edge=\"left\"|\"right\", x2=屏宽*0.75, y2=屏高一半) 从屏幕边缘滑出。"
    }

    private suspend fun runGlobal(name: String): AgentToolResult<Any?> {
        val constant = when (name) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> null
        } ?: return errorResult("不支持的全局动作：$name")
        val result = VaporAccessibilityService.globalAction(constant) ?: return errorResult(a11yNotReadyMessage())
        InputTarget.noteMain()
        delay(if (name == "home" || name == "recents") 220 else 120)
        if (!result.startsWith("已执行")) return errorResult(result)
        val base = "$result（真实主屏前台）"
        if (name != "back") {
            // home / recents / 通知栏 / 控制中心把前台切到桌面或系统界面：上次观察到的界面与坐标全部作废，下一步先重新读屏。
            ForegroundObservation.clear()
            return okResult(base)
        }
        // 返回键同样做主屏动作后自检：告诉模型界面变没变，变了就把新界面树（+视觉模型读屏图）直接附上。
        return foregroundPostCheck(ForegroundObservation.last(), base)
    }

    private suspend fun doOpenApp(params: kotlinx.serialization.json.JsonElement): AgentToolResult<Any?> {
        // 切应用：上次观察的界面与坐标作废（动作后也不能沿用旧界面树），下一步先 foreground(action="ui") 重新读屏。
        ForegroundObservation.clear()
        val input = listOfNotNull(
            params.stringArg("package"),
            params.stringArg("target"),
            params.stringArg("app"),
        ).map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?: return errorResult("action=open_app 需要 package 参数（应用完整包名，或唯一匹配的应用名）")
        val (pkg, label) = when (val lookup = withContext(Dispatchers.IO) { AppResolver.lookup(env.context, input) }) {
            is AppResolver.Lookup.Found -> lookup.pkg to lookup.label
            is AppResolver.Lookup.Ambiguous -> return errorResult(AppResolver.ambiguousMessage(input, lookup))
            AppResolver.Lookup.NotFound -> return errorResult(
                "没有找到应用：$input。请先调用 list_apps(query=\"$input\") 搜索完整包名，不要直接猜包名；再用返回的完整包名调用 foreground(action=\"open_app\")。",
            )
        }
        val own = env.context.packageName
        val isSelf = pkg == own
        if (isSelf) {
            val fg = VaporAccessibilityService.foregroundPackage()
            if (fg == own) return okResult("Vapor 已经在主屏前台。${selfOpenHint()}")
        }
        val guardNote = "\n" + AppGuard.OPEN_NOTE
        // 用户明确要求把应用呈现/拉到真实前台：一发起切换就点亮悬浮球与屏幕边缘流光，
        // 不等无障碍确认（应用切换中 / 系统短暂读不到前台包名时也不会“有时候不显示”）。
        markForeground("open_app", pkg, label)
        val manager = VirtualDisplayManager.get(env.context)
        val staleSession = manager.sessionIdForPackage(pkg)
        val moved = runCatching { manager.moveSessionToMainForeground(pkg) }.getOrNull()
        if (moved != null) {
            var fg = waitForeground(pkg, 1500)
            if (a11yReady() && fg != pkg) {
                // 部分 ROM 的 moveRootTaskToDisplay 只把任务搬到主屏、不置顶：再用 root am start 把应用提到主屏最前。
                val launch = env.context.packageManager.getLaunchIntentForPackage(pkg)
                val component = launch?.component?.flattenToString()
                if (component != null) {
                    val (rootOk, _) = rootAmStartMain(component)
                    if (rootOk) {
                        fg = waitForeground(pkg, 1600)
                    } else if (launch != null) {
                        runCatching {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                            env.context.startActivity(launch)
                        }
                        fg = waitForeground(pkg, 1200)
                    }
                }
            }
            markForeground("open_app", pkg, label)
            val fgNote = when {
                fg == pkg -> "当前主屏前台：$pkg"
                fg == own -> "任务已搬到主屏，但主屏前台现在是 Vapor 自己（$fg），不是 $pkg：应用被 Vapor 的界面挡住了/没被置顶。" +
                    "可再调用 foreground(action=\"open_app\", package=\"$pkg\") 重试一次；仍不行就改用 display 后台虚拟屏，或如实告知用户需要手动切到 $pkg" +
                    "（别直接 foreground(action=\"ui\")：读到的会是 Vapor 自己的界面）。"
                fg != null -> "任务已搬到主屏，但当前前台包名是 $fg（可能仍在切换，可用 foreground(action=\"status\") 确认）。"
                else -> "当前无障碍未连接，无法确认前台包名；可用 foreground(action=\"status\") 查看。"
            }
            val openHint = if (isSelf) selfOpenHint() else afterOpenHint() + guardNote
            return okResult("$moved（$label）。$fgNote\n$openHint")
        }
        val launch = env.context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return errorResult("应用 $label（$pkg）没有可启动的桌面入口，无法拉到主屏前台。")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        var startNote = ""
        val started = runCatching {
            env.context.startActivity(launch)
            true
        }.getOrDefault(false)
        val component = launch.component?.flattenToString()
        if (!started && component == null) {
            return errorResult("无法把 $label（$pkg）拉到主屏前台：系统拒绝启动且没有可用的启动组件。")
        }
        val ready = a11yReady()
        var fg = if (ready) waitForeground(pkg, 1600) else null
        var rootAttempted = false
        var rootOk = false
        var rootDetail = ""
        // 后台启动 Activity 在部分系统上会被静默拦截（startActivity 不抛异常但界面没切过来）：
        // 此时再用 root am start 强制把应用呈现到主屏前台。
        if (!started || (ready && fg != pkg)) {
            if (component != null) {
                rootAttempted = true
                val (ok, detail) = rootAmStartMain(component)
                rootOk = ok
                rootDetail = detail
                if (ok) {
                    startNote = "（通过 root am start 拉起）"
                    fg = if (ready) waitForeground(pkg, 1600) else null
                }
            }
        }
        if (!started && !rootOk) {
            val detail = rootDetail.trim().take(180).ifBlank { "后台启动 Activity 被系统限制，且 Root 不可用" }
            return errorResult("无法把 $label（$pkg）拉到主屏前台：$detail")
        }
        if (!started && !rootAttempted) {
            return errorResult("无法把 $label（$pkg）拉到主屏前台：系统拒绝启动且没有可用的启动组件。")
        }
        // 主屏已经真正打开该应用后，关闭它在后台虚拟屏的旧会话，避免同包重复运行/占用槽位。
        if (staleSession != null && (fg == pkg || !ready)) {
            runCatching { manager.close(staleSession) }
        }
        markForeground("open_app", pkg, label)
        if (ready && fg != null && fg != pkg) {
            val why = if (fg == own) {
                "当前主屏前台是 Vapor 自己（应用没被置顶，可能被系统后台启动限制拦截）"
            } else {
                "当前前台包名是 $fg（可能被系统后台启动限制拦截）"
            }
            return okResult(
                "已发起在主屏前台启动 $label（$pkg）$startNote，但$why。" +
                    "可用 foreground(action=\"status\") 确认，或先用 foreground(action=\"open_app\") 重试；仍不行改用 display 后台虚拟屏或如实告知用户。",
            )
        }
        val openHint = if (isSelf) selfOpenHint() else afterOpenHint() + guardNote
        return okResult(
            "已把 $label（$pkg）拉到真实主屏前台$startNote。\n" +
                "当前主屏前台：${fg ?: pkg}。$openHint",
        )
    }

    private fun foregroundTool(): DeviceTool = env.tool(
        name = "foreground",
        label = "真实主屏前台",
        description = ScreenOperationPrompts.foregroundDescription(),
        parameters = toolSchema(required = listOf("action")) {
            put(
                "action",
                stringParam("Action: open_app|status|ui|screenshot(vision models only; text-only models must use ui)|tap|double_tap|click_text|long_press|swipe|text|clear|key|back|home|recents|notifications|quick_settings"),
            )
            put("package", stringParam("open_app: full package name (search and verify with list_apps first); an app name/pinyin/alias works only when it matches uniquely; target/app are aliases"))
            put("target", stringParam("open_app: alias for package"))
            put("app", stringParam("open_app: alias for package"))
            put("x", numberParam("tap/double_tap/long_press: pixel X in the same scale as the attached screenshot (copy from the latest foreground tree, or give the target's pixel position on that screenshot — Vapor maps it back to the screen; text-only models use raw screen pixels)"))
            put("y", numberParam("tap/double_tap/long_press: pixel Y in the same scale as the attached screenshot (same rule as x)"))
            put("interval_ms", intParam("double_tap: gap between the two taps in ms, default 90 (allowed 40–140; keep the total inside the system 300ms double-tap window)"))
            put("x1", numberParam("swipe: finger start pixel X, same scale as the attached screenshot (ignored with edge=left/right; optional along-edge position for top/bottom)"))
            put("y1", numberParam("swipe: finger start pixel Y, same scale as the attached screenshot (screen top y=0; ignored for edge=top/bottom, optional along-edge position for left/right)"))
            put("x2", numberParam("swipe: finger end pixel X, same scale as the attached screenshot (required in edge mode)"))
            put("y2", numberParam("swipe: finger end pixel Y, same scale as the attached screenshot (y2<y1 = finger swipes up = see content below/later, y2>y1 = finger swipes down = see content above/earlier; required in edge mode)"))
            put("edge", stringParam("swipe: start from a screen edge: left|right|top|bottom, for sidebars/drawers"))
            put("duration_ms", intParam("tap hold duration; long_press default 650; swipe default 300"))
            put("text", stringParam("click_text: text to click; text: text to type"))
            put("exact", boolParam("click_text: match text exactly (default false = substring match)"))
            put("index", intParam("click_text: which match to click when several match, default 0"))
            put("key_code", intParam("key: system key code 4=BACK, 3=HOME, 187/188=RECENTS, 1=NOTIFICATIONS"))
        },
        capability = DeviceCapability.ACCESSIBILITY_ACTIONS,
        group = "foreground",
        exposure = ToolExposure.DIRECT,
        sensitive = false,
        tier = PermissionTier.ACCESSIBILITY,
        grantable = true,
        executionMode = ToolExecutionMode.SEQUENTIAL,
    ) { params ->
        val rawAction = params.stringArg("action")
        val action = ForegroundLogic.normalizeAction(rawAction)
        if (action.isEmpty()) {
            return@tool errorResult(
                "缺少 action 参数：可用 open_app / status / ui / screenshot / tap / click_text / long_press / swipe / text / clear / key / back / home / recents",
            )
        }
        // 不再在这里 dismiss 虚拟屏球：下一步 markForeground 会用更新的时间戳激活前台球，模式平滑切换不闪断。
        // home / recents / 通知栏 / 控制中心这类全局动作会把前台切到桌面或系统界面，
        // 不是“操作某个 App”：执行前不要先激活前台悬浮球。
        val keyGlobal = if (action == "key") ForegroundLogic.globalActionForKeyCode(params.intArg("key_code")) else null
        val leavesApp = action == "home" || action == "recents" || action == "notifications" ||
            action == "quick_settings" || (keyGlobal != null && keyGlobal != "back")
        // 文本模型调 screenshot：直接拒绝，不等待用户、不尝试重启无障碍、也不激活悬浮球。
        val blockedVisionScreenshot = action == "screenshot" && !VisionCapability.currentModelSeesImages
        // 用户手指还在屏幕上操作时先等着（最多等 8 秒兜底），不要和用户抢着点击 / 滑动 / 读屏。
        if (action != "status" && !blockedVisionScreenshot) runCatching { UserInteractionMonitor.awaitIdle() }
        // 无障碍掉线自愈（Root 写回系统设置并等重连）：放在所有前台动作之前，
        // 这样 open_app / ui / tap 等不会因为服务被系统摘掉就直接报「未连接」把任务推回给用户。
        if (action != "status" && !blockedVisionScreenshot && !a11yReady()) {
            runCatching { ensureA11y() }
        }
        if (action != "status" && action != "open_app" && !leavesApp && !blockedVisionScreenshot && a11yReady()) {
            // 只要实际开始操作主屏前台 App（且不是 Vapor 自己），就激活悬浮球。
            runCatching { markForeground(action) }
        }
        when (action) {
            "open_app" -> doOpenApp(params)

            "status" -> {
                val (w, h) = screenSize()
                val fg = VaporAccessibilityService.foregroundPackage()
                val sessions = VirtualDisplayManager.get(env.context).list()
                val a11y = if (a11yReady()) "已连接" else "未开启/未连接（前台动作会自动用 Root 重启服务；仍失败请让用户在 系统设置 → 无障碍 → Vapor 屏幕读取 手动关开，不要自己去点开关）"
                val sessionText = if (sessions.isEmpty()) "无" else sessions.joinToString("、") { "${it.packageName}(${it.id})" }
                val locked = keyguardLocked()
                val screenState = ForegroundLogic.screenStateLabel(screenInteractive(), locked)
                val selfNote = if (fg == env.context.packageName) {
                    "\n注意：主屏前台是 Vapor 自己，不能直接用 foreground 操作自身；调整 Vapor 请优先用 vapor_* 工具，操作其他应用请先 foreground(action=\"open_app\", package=目标应用)。"
                } else {
                    "\n操作前先 foreground(action=\"ui\") 读屏找坐标；侧边栏/抽屉用 swipe 的 edge 参数。"
                }
                val lockNote = if (locked && screenInteractive()) {
                    "\n当前处于锁屏界面（未解锁）：foreground(action=\"ui\") 会读锁屏上显示的文字（时间、日期、通知等）；要操作应用请先解锁手机。"
                } else {
                    ""
                }
                okResult(
                    "真实主屏 ${w}x${h}\n屏幕状态：$screenState\n无障碍服务：$a11y\n主屏前台包名：${fg ?: "未知"}\n后台虚拟屏：$sessionText$selfNote$lockNote",
                )
            }

            "ui" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                if (!screenInteractive()) {
                    return@tool errorResult(
                        "真实主屏已熄屏：屏幕熄灭时读不到任何文字，请先点亮屏幕（锁屏状态可以亮屏后直接读锁屏上的文字）。",
                    )
                }
                val locked = keyguardLocked()
                // 小帮手浮层盖在上面时读的是唤起那一刻抓到的原屏幕界面树快照（不再临时藏浮层，避免小帮手页面闪烁）；
                // 锁屏时屏幕上是系统锁屏界面（时间/日期/通知），读锁屏窗口而不是任何应用窗口。
                val helperSnapshot = if (locked) null else OverlayOcclusion.underlyingTreeSnapshot()
                val dump = helperSnapshot ?: dumpScreenTree(locked) ?: return@tool errorResult(a11yNotReadyMessage())
                val fg = VaporAccessibilityService.foregroundPackage()
                val (w, h) = screenSize()
                if (dump.windowCount == 0 || dump.text.isBlank()) {
                    // 没读到界面树 = 没有可用的观察凭据：清掉旧的，避免拿更早的界面当「当前屏」。
                    ForegroundObservation.clear()
                    val canShoot = VisionCapability.currentModelSeesImages
                    val message = when {
                        locked -> {
                            "当前处于锁屏界面（未解锁），但在无障碍界面树里没有读到锁屏上的文字（系统可能限制了无障碍读取锁屏）；" +
                                (if (canShoot) "可改用 foreground(action=\"screenshot\") 看锁屏画面，或解锁后再读。" else "请解锁后再读。")
                        }
                        helperSnapshot != null -> {
                            "小帮手浮层显示中：浮层背后原屏幕（${fg ?: "未知"}）在唤起小帮手那一刻没有抓到可读的界面树" +
                                "（当时页面可能没有可读节点，或无障碍服务刚重连还没就绪）；" +
                                (if (canShoot) "可改用 foreground(action=\"screenshot\") 看画面（画面含底部小帮手浮层），或" else "") +
                                "改用 display 后台虚拟屏。"
                        }
                        else -> {
                            "主屏前台（${fg ?: "未知"}）没有读到应用窗口：确认屏幕已解锁且无障碍服务已连接；" +
                                (if (canShoot) "可改用 foreground(action=\"screenshot\") 看画面，或" else "") +
                                "改用 display 后台虚拟屏。"
                        }
                    }
                    if (canShoot) {
                        // 识图（视觉）模型永远「界面树 + 截图」一起下发：界面树读不到时也把主屏读屏图附上（读不到树不等于看不到画面）。
                        when (val shot = captureForegroundShot(locked)) {
                            is ForegroundShotResult.Ok -> {
                                ForegroundModelSpace.set(shot.width, shot.height)
                                return@tool okResultWithImage(
                                    message + "\n" + foregroundAttachNote(),
                                    shot.base64,
                                    shot.mimeType,
                                )
                            }
                            is ForegroundShotResult.Failed -> Unit
                        }
                    } else {
                        ForegroundModelSpace.clear()
                    }
                    return@tool errorResult(message)
                }
                // 兜底校验：读到的界面树活动窗口跟前台记录对不上（典型：主屏其实还是 Vapor 自己在前台，却读到了它的界面）
                // → 不把错位的树当目标应用交给模型，直接报错并给出可执行兜底。
                val mismatchNote = if (!locked && helperSnapshot == null) {
                    ForegroundLogic.foregroundTreeMismatchNote(fg, dump.activePackage, env.context.packageName)
                } else {
                    null
                }
                if (mismatchNote != null && dump.activePackage == env.context.packageName) {
                    return@tool errorResult(mismatchNote)
                }
                // 视觉模型（识图模型）永远「界面树 + 截图」一起下发：foreground(action="ui") 也附带一张主屏读屏图（与屏幕分辨率 1:1、不缩放）。
                // 先抓图并记录读屏图坐标空间，再拼界面树块，保证树与图处于同一坐标系；
                // 文本模型没有图 → 坐标回到源屏原始像素 1:1；抓图失败则沿用上一次附图的坐标空间（最近一次附图没变）。
                val vision = VisionCapability.currentModelSeesImages
                val shot = if (vision) captureForegroundShot(locked) else null
                when {
                    shot is ForegroundShotResult.Ok -> ForegroundModelSpace.set(shot.width, shot.height)
                    !vision -> ForegroundModelSpace.clear()
                }
                // 这次读屏是后续主屏动作的观察凭据：前台包名 + 锁屏状态 + 屏幕尺寸 + 坐标空间 + 界面树摘要 + 时间戳（3 分钟有效）。
                // 动作前会校验当前主屏是否仍是这一屏，避免模型拿过期界面/旧坐标去点新页面。
                ForegroundObservation.remember(fg.orEmpty(), locked, w, h, dump.text)
                val summary = ForegroundModelSpace.editableSummary(dump.editableFields, "foreground", w, h)
                val guardWarn = AppGuard.inspect(dump.text)?.let { "\n⚠️ " + AppGuard.notice(it) } ?: ""
                val coordW = ForegroundModelSpace.coordWidth(w, h)
                val coordH = ForegroundModelSpace.coordHeight(w, h)
                val coordText = "(x,y) 是主屏 ${coordW}x${coordH} 像素坐标（原点左上角，与屏幕/所附截图 1:1 同尺寸），可直接照抄给 tap/swipe"
                val out = StringBuilder()
                if (locked) {
                    out.append("当前处于锁屏界面（未解锁）：以下是锁屏上显示的文字（时间、日期、通知等），不是某个应用的界面；解锁后才能操作应用。\n")
                    out.append("锁屏界面树（$coordText）：")
                } else {
                    out.append("主屏前台 ${fg ?: "未知"} 界面树（$coordText）：")
                    if (mismatchNote != null) out.append("\n").append(mismatchNote)
                }
                if (summary.isNotBlank()) out.append("\n").append(summary)
                out.append("\n").append(ForegroundModelSpace.treeForModel(dump.text, w, h))
                if (helperSnapshot != null) {
                    out.append("\n（说明：小帮手浮层显示中，以上是唤起小帮手那一刻抓到的原屏幕界面树快照；浮层盖住期间底层屏幕不会变化，读屏不再临时隐藏浮层。）")
                }
                if (guardWarn.isNotEmpty()) out.append(guardWarn)
                when (shot) {
                    is ForegroundShotResult.Ok -> okResultWithImage(
                        out.toString() + "\n" + foregroundAttachNote(),
                        shot.base64,
                        shot.mimeType,
                    )
                    is ForegroundShotResult.Failed ->
                        okResult(out.toString() + "\n（本次未能附带主屏画面：${shot.message}）")
                    null -> okResult(out.toString())
                }
            }

            "screenshot" -> {
                // 文本模型看不到图片：不抓图、不返回图片，直接拦截并指引用 ui 屏幕读取，避免它把 screenshot 当读屏。
                if (!VisionCapability.currentModelSeesImages) {
                    return@tool errorResult(
                        "当前模型不支持图片输入（文本模型），看不到截图。要看当前主屏画面请改用 foreground(action=\"ui\") 读取屏幕文字与控件坐标（屏幕读取），不要用 screenshot 确认界面。" +
                            "如果是要截图给用户看或保存，请调用 screenshot(source=\"foreground\", ...) 工具（任何模型都能调，带 name/format/quality/save 等参数）。",
                    )
                }
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                if (!screenInteractive()) {
                    return@tool errorResult(
                        "真实主屏已熄屏：此时截图会是全黑，读不到任何文字；请先点亮屏幕后再试（锁屏状态亮屏后可以直接看锁屏上的文字）。",
                    )
                }
                val locked = keyguardLocked()
                val shot = when (val r = captureForegroundShot(locked)) {
                    is ForegroundShotResult.Ok -> r
                    is ForegroundShotResult.Failed -> return@tool errorResult(r.message)
                }
                val (w, h) = screenSize()
                val shotWidth = shot.width
                val shotHeight = shot.height
                ForegroundModelSpace.set(shotWidth, shotHeight)
                val fg = VaporAccessibilityService.foregroundPackage()
                // 同一时刻读取同屏界面树并精简（已按这张截图的像素尺寸换算），随截图一起下发；锁屏时读锁屏界面上显示的文字。
                // 小帮手浮层显示中时 dumpScreenTree 返回的是唤起那一刻的原屏幕快照。
                val helperSnapshot = if (locked) null else OverlayOcclusion.underlyingTreeSnapshot()
                val dump = dumpScreenTree(locked)
                // 截图同时读到的界面树同样记为观察凭据（动作前校验用：前台 / 锁屏 / 尺寸 / 3 分钟有效期）。
                if (dump != null && dump.windowCount > 0 && dump.text.isNotBlank()) {
                    ForegroundObservation.remember(fg.orEmpty(), locked, w, h, dump.text)
                } else {
                    ForegroundObservation.clear()
                }
                val compactTree = DisplayVisionPolicy.compactTreeForVision(ForegroundModelSpace.treeForModel(dump?.text.orEmpty(), w, h))
                val sameSpaceNote =
                    "(x,y) 是 ${shotWidth}x${shotHeight} 像素坐标（原点左上角，与这张截图同尺寸）：树坐标可直接照抄；按图找目标时直接给它在图上的像素位置即可，Vapor 会换算到屏幕实际位置"
                val treeBlock = if (compactTree.isNotEmpty()) {
                    (if (helperSnapshot != null) {
                        "\n[原屏幕界面树·精简] 来自唤起小帮手那一刻抓到的原屏幕快照（浮层背后，与画面里露出的底层屏幕一致）；控件名、文字与坐标以此为准（截图 ${shotWidth}x${shotHeight} 像素）：\n"
                    } else {
                        "\n[同屏界面树·精简] 与截图同一时刻读取、同一坐标系（截图 ${shotWidth}x${shotHeight} 像素）：控件名与文字以树为准、位置可与截图互相印证：\n"
                    }) +
                        "每行=缩进「文字」[标记]<类型>(x,y)提示「输入框提示」；坐标与这张截图同尺寸（${shotWidth}x${shotHeight} 像素），可直接用于 tap/swipe；标记是完整中文词（[可点击]/[可输入]/[可滚动] 等，多个用竖线分隔）。\n" +
                        compactTree
                } else {
                    "\n[同屏界面树为空] 该页没有可读节点（自绘/游戏/WebView 外壳），文字只能从画面读取；请直接按目标在这张截图里的像素位置给出坐标（与截图同尺寸 ${shotWidth}x${shotHeight}）再传给 tap/swipe。"
                }
                val lockNote = if (locked) {
                    "当前处于锁屏界面（未解锁）：画面与下方文字是锁屏上的内容（时间、日期、通知等），不是某个应用的界面；操作应用前需先解锁。\n"
                } else {
                    ""
                }
                val fgText = if (locked) "锁屏界面" else fg ?: "未知"
                // 兜底校验：同屏界面树的活动窗口与前台记录对不上（典型：主屏其实还是 Vapor 自己）→ 明确提醒别认错界面。
                val mismatchNote = if (!locked && helperSnapshot == null && dump != null) {
                    ForegroundLogic.foregroundTreeMismatchNote(fg, dump.activePackage, env.context.packageName)
                        ?.let { "\n$it" }.orEmpty()
                } else {
                    ""
                }
                // 截屏不再临时隐藏小帮手浮层（会闪一下）：画面就是当前屏幕实际所见（含底部小帮手面板），
                // 浮层背后的原屏幕内容以下方界面树快照为准。
                val helperNote = if (helperSnapshot != null) {
                    "\n（说明：当前屏幕上有 Vapor 的「系统小帮手」浮层，截图就是实际画面，含底部小帮手面板——截屏不再为避开浮层而临时隐藏它，避免页面闪烁；" +
                        "同屏界面树是唤起小帮手那一刻抓到的原屏幕快照。）"
                } else {
                    ""
                }
                okResultWithImage(
                    lockNote + "真实主屏前台画面（当前前台：$fgText），随结果附带截图；$sameSpaceNote" +
                        treeBlock + mismatchNote + helperNote,
                    shot.base64,
                    shot.mimeType,
                )
            }

            "tap" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                val rawX = params.doubleArg("x")?.toFloat()
                val rawY = params.doubleArg("y")?.toFloat()
                if (rawX == null || rawY == null) return@tool errorResult("action=tap 需要 x 和 y 坐标（与最近一次附图同尺寸的像素坐标：照抄最近一次 foreground(action=\"ui\"/\"screenshot\") 给出的坐标，或按目标在截图里的像素位置给出）")
                observationStaleMessage("tap")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("tap")
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val obsBefore = ForegroundObservation.last()
                // 模型传的是读屏图像素坐标（与最近一次附图同尺寸）：先换算回源屏像素再注入。
                val (sw, sh) = screenSize()
                val x = ForegroundModelSpace.toSourceX(rawX, sw, sh)
                val y = ForegroundModelSpace.toSourceY(rawY, sw, sh)
                val result = VaporAccessibilityService.tap(x, y)
                if (result == null) return@tool errorResult(a11yNotReadyMessage())
                if (!result.startsWith("已点击")) return@tool errorResult(result)
                InputTarget.noteMain()
                delay(180)
                foregroundPostCheck(obsBefore, "已点击坐标（像素 ${rawX.roundToInt()}, ${rawY.roundToInt()}；真实主屏前台）$guardNote")
            }

            "double_tap" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                val rawX = params.doubleArg("x")?.toFloat()
                val rawY = params.doubleArg("y")?.toFloat()
                if (rawX == null || rawY == null) return@tool errorResult("action=double_tap 需要 x 和 y 坐标（与最近一次附图同尺寸的像素坐标）")
                observationStaleMessage("double_tap")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("double_tap")
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val obsBefore = ForegroundObservation.last()
                val (sw, sh) = screenSize()
                val x = ForegroundModelSpace.toSourceX(rawX, sw, sh)
                val y = ForegroundModelSpace.toSourceY(rawY, sw, sh)
                val interval = (params.longArg("interval_ms") ?: 90L).coerceIn(40L, 140L)
                val result = VaporAccessibilityService.doubleTap(x, y, interval)
                if (result == null) return@tool errorResult(a11yNotReadyMessage())
                if (!result.startsWith("已在")) return@tool errorResult(result)
                InputTarget.noteMain()
                delay(120)
                foregroundPostCheck(
                    obsBefore,
                    "已在坐标（像素 ${rawX.roundToInt()}, ${rawY.roundToInt()}）快速双击（两次点击间隔约 ${interval}ms，真实主屏前台）$guardNote",
                )
            }

            "click_text" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                val text = params.stringArg("text")?.trim().orEmpty()
                if (text.isEmpty()) {
                    // action="click" 也可能被模型用来点坐标：有 x/y 时兼容为 tap。
                    val rawX = params.doubleArg("x")?.toFloat()
                    val rawY = params.doubleArg("y")?.toFloat()
                    if (rawX != null && rawY != null) {
                        observationStaleMessage("tap")?.let { return@tool errorResult(it) }
                        val guard = guardPrecheck("tap")
                        guard.halt?.let { return@tool errorResult(it) }
                        val guardNote = guard.caution
                        val obsBefore = ForegroundObservation.last()
                        val (sw, sh) = screenSize()
                        val x = ForegroundModelSpace.toSourceX(rawX, sw, sh)
                        val y = ForegroundModelSpace.toSourceY(rawY, sw, sh)
                        val result = VaporAccessibilityService.tap(x, y)
                            ?: return@tool errorResult(a11yNotReadyMessage())
                        if (!result.startsWith("已点击")) return@tool errorResult(result)
                        InputTarget.noteMain()
                        delay(180)
                        return@tool foregroundPostCheck(obsBefore, "已点击坐标（像素 ${rawX.roundToInt()}, ${rawY.roundToInt()}；真实主屏前台）$guardNote")
                    }
                    return@tool errorResult("action=click_text 需要 text 参数；点坐标请用 action=tap(x,y)")
                }
                observationStaleMessage("click_text")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("click_text", text)
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val exact = params.boolArg("exact") ?: false
                val index = (params.intArg("index") ?: 0).coerceIn(0, 20)
                val obsBefore = ForegroundObservation.last()
                val result = VaporAccessibilityService.clickText(text, exact, index)
                    ?: return@tool errorResult(a11yNotReadyMessage())
                InputTarget.noteMain()
                delay(180)
                if (result.contains("已点击") || result.contains("成功")) {
                    foregroundPostCheck(obsBefore, "$result（真实主屏前台）$guardNote")
                } else {
                    errorResult(result + guardNote)
                }
            }

            "long_press" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                val rawX = params.doubleArg("x")?.toFloat()
                val rawY = params.doubleArg("y")?.toFloat()
                if (rawX == null || rawY == null) return@tool errorResult("action=long_press 需要 x 和 y 坐标（与最近一次附图同尺寸的像素坐标）")
                observationStaleMessage("long_press")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("long_press")
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val obsBefore = ForegroundObservation.last()
                val (sw, sh) = screenSize()
                val x = ForegroundModelSpace.toSourceX(rawX, sw, sh)
                val y = ForegroundModelSpace.toSourceY(rawY, sw, sh)
                val ms = (params.intArg("duration_ms") ?: 650).toLong().coerceIn(300L, 5_000L)
                val result = VaporAccessibilityService.longPress(x, y, ms)
                    ?: return@tool errorResult(a11yNotReadyMessage())
                if (!result.startsWith("已在")) return@tool errorResult(result)
                InputTarget.noteMain()
                delay(ms + 80)
                foregroundPostCheck(obsBefore, "已在（像素 ${rawX.roundToInt()}, ${rawY.roundToInt()}）长按 ${ms}ms（真实主屏前台）$guardNote")
            }

            "swipe" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                observationStaleMessage("swipe")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("swipe")
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val obsBefore = ForegroundObservation.last()
                val rawEdge = params.stringArg("edge")?.trim().orEmpty()
                val edge = if (rawEdge.isEmpty()) null else {
                    ForegroundLogic.normalizeEdge(rawEdge)
                        ?: return@tool errorResult("未知的 edge=\"$rawEdge\"：可用 left / right / top / bottom（侧边栏/抽屉通常用 left 或 right）")
                }
                val x1: Float
                val y1: Float
                val x2: Float
                val y2: Float
                val (sw, sh) = screenSize()
                // 模型传入的是读屏图像素坐标（与最近一次附图同尺寸）：四个坐标（以及 edge 模式的可选沿边位置）都先换算回源屏像素。
                fun sx(v: Float): Float = ForegroundModelSpace.toSourceX(v, sw, sh)
                fun sy(v: Float): Float = ForegroundModelSpace.toSourceY(v, sw, sh)
                if (edge != null) {
                    val start = ForegroundLogic.edgeStart(
                        edge,
                        params.doubleArg("x1")?.let { sx(it.toFloat()).toDouble() },
                        params.doubleArg("y1")?.let { sy(it.toFloat()).toDouble() },
                        sw,
                        sh,
                    )
                    x1 = start.first
                    y1 = start.second
                    x2 = params.doubleArg("x2")?.let { sx(it.toFloat()) }
                        ?: return@tool errorResult("edge 模式需要终点 x2（与最近一次附图同尺寸的像素坐标；照抄最近一次界面树，或按目标在截图里的像素位置给出）")
                    y2 = params.doubleArg("y2")?.let { sy(it.toFloat()) }
                        ?: return@tool errorResult("edge 模式需要终点 y2（与最近一次附图同尺寸的像素坐标；照抄最近一次界面树，或按目标在截图里的像素位置给出）")
                } else {
                    x1 = params.doubleArg("x1")?.let { sx(it.toFloat()) }
                        ?: return@tool errorResult("action=swipe 需要起点 x1（与最近一次附图同尺寸的像素坐标；或提供 edge 从屏幕边缘起手）")
                    y1 = params.doubleArg("y1")?.let { sy(it.toFloat()) }
                        ?: return@tool errorResult("action=swipe 需要起点 y1（与最近一次附图同尺寸的像素坐标；或提供 edge 从屏幕边缘起手）")
                    x2 = params.doubleArg("x2")?.let { sx(it.toFloat()) }
                        ?: return@tool errorResult("action=swipe 需要终点 x2（与最近一次附图同尺寸的像素坐标）")
                    y2 = params.doubleArg("y2")?.let { sy(it.toFloat()) }
                        ?: return@tool errorResult("action=swipe 需要终点 y2（与最近一次附图同尺寸的像素坐标）")
                }
                val duration = ((params.intArg("duration_ms") ?: 300).toLong()).coerceIn(220L, 10_000L)
                val result = VaporAccessibilityService.swipe(x1, y1, x2, y2, duration)
                    ?: return@tool errorResult(a11yNotReadyMessage())
                if (!result.startsWith("已从")) return@tool errorResult(result)
                InputTarget.noteMain()
                // 滑动时长带 ±12% 拟人化抖动，且注入前要等悬浮窗触摸穿透生效（约 40ms）：多留一点余量再读界面。
                delay(duration + duration / 8 + 140)
                val coordText = if (edge != null) {
                    "从屏幕 $edge 边缘起手"
                } else {
                    val n1x = params.doubleArg("x1")?.roundToInt()
                    val n1y = params.doubleArg("y1")?.roundToInt()
                    val n2x = params.doubleArg("x2")?.roundToInt()
                    val n2y = params.doubleArg("y2")?.roundToInt()
                    "像素 ($n1x,$n1y)→($n2x,$n2y)"
                }
                foregroundPostCheck(obsBefore, "已滑动（$coordText，真实主屏前台）$guardNote")
            }

            "text" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                val text = params.stringArg("text")
                    ?: return@tool errorResult("action=text 需要 text 参数；清空输入框用 clear/delete")
                observationStaleMessage("text")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("text")
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val obsBefore = ForegroundObservation.last()
                val result = VaporAccessibilityService.setText(text)
                    ?: return@tool errorResult(a11yNotReadyMessage())
                InputTarget.noteMain()
                delay(100)
                if (result.contains("已") || result.contains("输入")) {
                    foregroundPostCheck(obsBefore, "$result（真实主屏前台）$guardNote")
                } else {
                    errorResult(result)
                }
            }

            "clear" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                observationStaleMessage("clear")?.let { return@tool errorResult(it) }
                val guard = guardPrecheck("clear")
                guard.halt?.let { return@tool errorResult(it) }
                val guardNote = guard.caution
                val obsBefore = ForegroundObservation.last()
                val ok = VaporAccessibilityService.clearTextOnDisplay(android.view.Display.DEFAULT_DISPLAY)
                InputTarget.noteMain()
                delay(80)
                if (ok) {
                    foregroundPostCheck(obsBefore, "已清空当前主屏输入框（真实主屏前台）$guardNote")
                } else {
                    errorResult("没有找到可清空的主屏输入框：先 tap 输入框聚焦再重试")
                }
            }

            "key" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                val mapped = ForegroundLogic.globalActionForKeyCode(params.intArg("key_code"))
                    ?: return@tool errorResult(
                        "foreground 的 key 只支持系统全局键：4=BACK、3=HOME、187/188=RECENTS、1=NOTIFICATIONS；" +
                            "文字输入用 text，提交请 tap 发送/搜索按钮。",
                    )
                if (mapped == "back") {
                    selfGuard()?.let { return@tool errorResult(it) }
                    observationStaleMessage("back")?.let { return@tool errorResult(it) }
                    guardPrecheck("back").let { g -> g.halt?.let { return@tool errorResult(it) } }
                }
                runGlobal(mapped)
            }

            "back" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                selfGuard()?.let { return@tool errorResult(it) }
                observationStaleMessage("back")?.let { return@tool errorResult(it) }
                guardPrecheck("back").halt?.let { return@tool errorResult(it) }
                runGlobal("back")
            }

            "home", "recents", "notifications", "quick_settings" -> {
                if (!a11yReady()) return@tool errorResult(a11yNotReadyMessage())
                runGlobal(action)
            }

            else -> errorResult(
                "不支持的 action=\"$action\"：可用 open_app / status / ui / screenshot / tap / click_text / long_press / swipe / text / clear / key / back / home / recents",
            )
        }
    }
}
