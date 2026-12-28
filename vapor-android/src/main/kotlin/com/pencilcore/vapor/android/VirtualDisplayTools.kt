// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.android.DisplayTreeDump
import com.pencilcore.vapor.android.display.ActionCheckResult
import com.pencilcore.vapor.android.display.AgentDisplay
import com.pencilcore.vapor.android.display.DisplayException
import com.pencilcore.vapor.android.display.DisplayScreenshotStore
import com.pencilcore.vapor.android.display.DisplaySequence
import com.pencilcore.vapor.android.display.DisplayStep
import com.pencilcore.vapor.android.display.DisplayStepsParse
import com.pencilcore.vapor.android.display.DisplayVisionPolicy
import com.pencilcore.vapor.android.display.TextInputFlow
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.android.display.VirtualDisplayOrientation
import com.pencilcore.vapor.android.display.AppGuard
import com.pencilcore.vapor.android.display.formatPostActionTree
import com.pencilcore.vapor.android.display.formatShellScreenFallback
import com.pencilcore.vapor.android.display.formatShellTreeWithFrameNotice
import com.pencilcore.vapor.android.display.formatVisionRequiredNotice
import com.pencilcore.vapor.android.display.treeBodyLines
import com.pencilcore.vapor.android.display.shellTreeRouteHint
import com.pencilcore.vapor.android.display.isEmptyShellTree
import com.pencilcore.vapor.android.display.fnv1a64
import com.pencilcore.vapor.android.display.isSelfVirtualDisplayPackage
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationRunState
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.RunPauseGate
import com.pencilcore.vapor.core.ToolExecutionMode
import com.pencilcore.vapor.core.VisionCapability
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/**
 * 后台虚拟屏工具（group = "display"）：
 * 在用户看不见的受信任副屏上打开并操作真实 App，主屏不受打扰；必要时可把任务移交回主屏。
 *
 * 合并为单个 `display(action=...)` 工具（以前是 11 个独立 display_* 工具）：
 * - 工具表只占 1 个名额，检索不会被同类工具挤满 top-k，schema 与说明更省 token；
 * - 同一轮里模型可连续发多条 display 调用，按顺序执行（[ToolExecutionMode.SEQUENTIAL]），减少往返轮次；
 * - action 兼容旧名：display_open_app / display_tap 等会自动去掉 `display_` 前缀。
 *
 * 读屏由后台 helper 在虚拟屏上用 UiAutomation 读取界面树 `display(action="ui")`（不依赖 Vapor 自己的无障碍服务，也不再提供 OCR）。
 */
internal class VirtualDisplayTools(private val env: ToolEnv) {
    private val manager: VirtualDisplayManager get() = VirtualDisplayManager.get(env.context)

    fun all(): List<DeviceTool> = listOf(displayTool())

    private fun failure(t: Throwable): AgentToolResult<Any?> {
        val code = (t as? DisplayException)?.code ?: t.javaClass.simpleName
        val fallback = if (code in UNAVAILABLE_CODES) {
            "\n后台虚拟屏当前不可用：可直接改用 foreground 工具在主屏前台继续（并在回复里简短说明虚拟屏不可用，已改用真实前台）；用户明确指派前台时直接用 foreground。"
        } else {
            ""
        }
        val restartHint = if (code == "HOST_DEAD" || code == "NO_FRAME" || code == "TREE_UNAVAILABLE") {
            "\n提示：可调用 display(action=\"restart\", display_id=...) 重启虚拟屏并拿到新的 display_id 与首屏界面树；不要凭旧画面盲猜坐标。"
        } else {
            ""
        }
        // 空壳/黑屏兜底：取不到有效画面时别死磕虚拟屏——重启一次仍无效就改走主屏前台。
        val shellFallback = if (code == "NO_FRAME" || code == "BLACK_FRAME") {
            "\n兜底：restart 后仍是 NO_FRAME / BLACK_FRAME（空壳屏）就别再重启或盲点——改用 foreground(action=\"open_app\", package=...) 在主屏前台操作，或如实告知用户。"
        } else {
            ""
        }
        return errorResult("后台虚拟屏操作失败（$code）：${t.message ?: ""}".trim() + restartHint + shellFallback + fallback)
    }

    private companion object {
        /** 需要校验「虚拟屏属于当前会话」的 action（open_app/list/recall 另行处理）。 */
        val OWNER_SCOPED_ACTIONS = setOf("screenshot", "ui", "capture_input", "tap", "double_tap", "long_press", "swipe", "text", "delete", "key", "sequence", "close", "restart", "rotate")
        /** long_press 不传 duration_ms 时的默认按压时长：覆盖系统长按超时（约 400–500ms），稳定触发长按菜单/多选。 */
        const val DEFAULT_LONG_PRESS_MS = 650L
        /** 只读观察类 action：不改变界面 / 设备状态，暂停作废（stale）逻辑对其豁免。 */
        val PAUSE_STALE_EXEMPT_ACTIONS = setOf("ui", "screenshot", "capture_input", "list", "help")
        val UNAVAILABLE_CODES = setOf(
            "HOST_UNAVAILABLE", "HOST_DEAD", "HOST_FAILED", "HOST_TIMEOUT", "HOST_WRITE_FAILED",
            "CREATE_FAILED", "LAUNCH_FAILED", "UNSUPPORTED_SDK", "DISPLAY_UNSUPPORTED", "DISPLAY_FLAGS_MISSING",
        )
    }

    private fun appLabel(pkg: String): String = runCatching {
        val pm = env.context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** 把动作参数里的 package（完整包名或应用名）规范成包名，仅作为「目标应用提示」；解析不了就原样返回按包名精确匹配。 */
    private suspend fun resolvePackageHint(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // 看起来就是包名（含 '.'）时直接用，避免每次虚拟屏动作都扫描安装列表。
        if (text.contains('.')) return text
        return when (val lookup = withContext(Dispatchers.IO) { AppResolver.lookup(env.context, text) }) {
            is AppResolver.Lookup.Found -> lookup.pkg
            else -> text
        }
    }

    private fun actionLabel(action: String): String = when (action) {
        "open_app" -> "打开应用"
        "screenshot" -> "查看画面"
        "ui" -> "屏幕读取"
        "tap" -> "点击屏幕"
        "double_tap" -> "双击屏幕"
        "long_press" -> "长按屏幕"
        "swipe" -> "滑动屏幕"
        "text" -> "输入文字"
        "delete" -> "删除文字"
        "capture_input" -> "抓取输入框"
        "key" -> "系统操作"
        "sequence" -> "连续执行"
        "rotate" -> "切换方向"
        else -> action
    }

    /** 虚拟屏正在被 Agent 操作时激活悬浮球；用户点球后才把虚拟屏放大弹出。 */
    private fun activateVirtual(action: String, id: String? = null) {
        val info = runCatching { manager.info(id) }.getOrNull() ?: return
        VirtualDisplayOverlayBus.activate(info.id, info.packageName, appLabel(info.packageName), actionLabel(action))
    }

    /** 动作结果 + 动作后本地检查结论 + 动作后的最新界面树；视觉模型（识图模型）每次都还会连同界面树一起附带动作后画面。 */
    private fun checkedResult(base: String, check: ActionCheckResult?): AgentToolResult<Any?> {
        if (check == null) return okResult(base)
        val text = buildString {
            append(base).append("\n").append(check.text)
            val tree = check.attachUiTree
            if (!tree.isNullOrBlank()) append("\n").append(tree)
        }
        val image = check.attachJpegBase64
        return if (image.isNullOrBlank()) okResult(text) else okResultWithImage(text, image, "image/jpeg")
    }

    /** 动作后的本地检查放到 IO 线程：Agent 工具链跑在主线程上，这里读屏/取帧摘要都走 helper，不能占着主线程等。[attachImage]=false 时视觉模型也不抓动作后画面（多步合一的中间步骤用，画面反正不回传）。 */
    private suspend fun runAfterCheck(
        id: String?,
        actionKey: String? = null,
        trackStuck: Boolean = true,
        attachImage: Boolean = true,
    ): ActionCheckResult? =
        withContext(Dispatchers.IO) {
            runCatching { manager.afterAction(id = id, actionKey = actionKey, trackStuck = trackStuck, attachImage = attachImage) }.getOrNull()
        }

    /**
     * 同一界面状态下，相同签名的坐标动作（同一坐标的 tap/double_tap/long_press/key）已经执行过且界面没有任何变化时，
     * 直接拦截并返回错误：重复一次结果不会不同，只会把「点一下→没变→再看看→再点」变成死循环。
     * 被拦下的尝试同样计入「连续不过」：第 2 次只做非破坏性的观察重置（重读整屏并重发完整界面树/新凭据），不会自动重启应用。
     * 注意：swipe 不在此列——滑动不设重复拦截/次数上限（长列表要连续往下滑）。
     */
    private suspend fun repeatNoOpBlock(id: String?, actionKey: String, actionLabel: String): AgentToolResult<Any?>? {
        val repeats = runCatching {
            withContext(Dispatchers.IO) { manager.repeatedNoOpActionCount(id, actionKey) }
        }.getOrDefault(0)
        if (repeats <= 0) return null
        val blocked = "⛔ 已拦截重复动作：$actionLabel 在上一次完全相同的界面状态下已经执行过且界面没有任何变化（再重复一次结果也一样；可能是已选中、非交互区域或页面仍在加载）。"
        val recovered = withContext(Dispatchers.IO) { runCatching { manager.noteBlockedNoOpAction(id) }.getOrNull() }
        if (recovered != null) return checkedResult(blocked + "本次未重复执行该动作，已重置观察状态：", recovered)
        return errorResult(
            blocked +
                "不要原样重试：请改点别的控件、换一个滑动起点（从内容区中部开始，不要落在底部导航栏/屏幕边缘）、用 key 4 返回上一页，" +
                "或者如实告诉用户卡在哪里、界面上有什么。",
        )
    }

    /** 滑动无变化且起点/终点贴着屏幕上下边缘时，补充一句原因提示（多半被底部导航栏或系统手势区吃掉了）。 */
    private fun swipeEdgeHint(width: Int, height: Int, y1: Double, y2: Double): String {
        if (height <= 0) return ""
        val nearBottom = y1 >= height * 0.90 || y2 >= height * 0.90
        val nearTop = y1 <= height * 0.08 || y2 <= height * 0.08
        if (!nearBottom && !nearTop) return ""
        val start = (height * 0.72).toInt()
        val end = (height * 0.30).toInt()
        val midX = (width * 0.5).toInt()
        return "提示：这次滑动的起点或终点贴在屏幕边缘（底部导航栏/系统手势区会吃掉滑动）。下次把起点放在内容区中部，例如 x 取屏幕中线 $midX、y1≈$start，终点 y2≈$end（与最近附图同尺寸的像素坐标 ${width}x${height}）。"
    }

    /** 给视觉模型（识图模型）附一张读屏图（与屏幕分辨率 1:1、不缩放；每次都附，不去重限频）：与界面树永远一起下发，失败静默返回 null。 */
    private suspend fun autoVision(sessionId: String?): AgentDisplay.CapturedJpeg? =
        withContext(Dispatchers.IO) { runCatching { manager.autoVisionShot(sessionId) }.getOrNull() }

    /** 读屏只有窗口行时，轻量探测是否其实已有有效画面（与 autoVision 是否附图无关）。 */
    private suspend fun hasValidFrame(sessionId: String): Boolean =
        withContext(Dispatchers.IO) { runCatching { manager.hasValidFrame(sessionId) }.getOrDefault(false) }

    /**
     * 自动附图附带的统一说明：坐标空间就是最近一次附图（截图）的像素尺寸，树坐标直接照抄，按图找目标直接给图上的像素位置；
     * 不再报附图/源屏像素尺寸，也不写「无需再调用 screenshot」这类绝对禁令。
     */
    private fun visionAttachNote(): String = ScreenOperationPrompts.VISION_ATTACH_NOTE

    /** screenshot 结果里随图附带的精简界面树块（[treeText] 已换算到这张截图的像素空间）：文字、标签、坐标与截图同一坐标系。 */
    private fun visionTreeBlock(treeText: String, modelW: Int, modelH: Int): String {
        val compact = DisplayVisionPolicy.compactTreeForVision(treeText)
        val space = "${modelW}x${modelH}"
        return if (compact.isNotEmpty()) {
            "\n[同屏界面树·精简] 与截图同一时刻读取、同一坐标系（截图 ${space} 像素）：控件名与文字以树为准、位置可与截图互相印证；树坐标可直接用于 tap/swipe，按图找目标时直接给它在图上的像素位置即可：\n" +
                "每行=缩进「文字」[标记]<类型>(x,y)提示「输入框提示」；标记是完整中文词：[可点击|可输入] 这类，多个用竖线分隔。\n" +
                compact
        } else {
            "\n[同屏界面树为空] 该页没有可读节点（自绘/游戏/WebView 外壳），文字只能从画面读取；请直接按目标在这张截图里的像素位置给出坐标（与截图同尺寸 ${space}）再传给 tap/swipe。"
        }
    }

    /**
     * 多步合一执行（display action=sequence）：按顺序跑完 steps，中间步骤只做本地 afterAction 检查（刷新坐标凭据 + 检测变化），
     * 不把中间界面树回传给模型；最后只返回一份当前界面树 + 每步一行摘要。
     * 遇到动作失败 / 守卫错误 / 风险控制提示 / expect 不满足 / 坐标动作后界面无变化（未开 allow_no_change）立即中止，
     * 返回已完成步数、中止原因和当前界面树，模型据此接着处理，不要重复已做过的步骤。
     */
    private suspend fun runSequence(
        rawSteps: String?,
        displayId: String?,
        autoRecallNote: String,
    ): AgentToolResult<Any?> {
        val steps = when (val parsed = DisplaySequence.parse(rawSteps)) {
            is DisplayStepsParse.Error -> return errorResult(parsed.message)
            is DisplayStepsParse.Ok -> parsed.steps
        }
        val id = displayId
        val stepLines = ArrayList<String>()
        var lastCheck: ActionCheckResult? = null
        var completed = 0
        var failed = false
        var stopReason = ""
        var lastCompletedWasWait = false
        for ((index, step) in steps.withIndex()) {
            val no = index + 1
            val label = DisplaySequence.summary(step)
            if (step.action == "wait") {
                delay(step.waitMs ?: DisplaySequence.MIN_WAIT_MS)
                completed++
                lastCompletedWasWait = true
                stepLines.add("$no. $label → 已等待")
                continue
            }
            val note = StringBuilder()
            val stepError: String? = try {
                executeStep(id, step) { part ->
                    if (note.isNotEmpty()) note.append("；")
                    note.append(part)
                }
            } catch (t: Throwable) {
                val code = (t as? DisplayException)?.code.orEmpty()
                if (code.isNotEmpty()) "动作失败（$code）：${t.message ?: ""}" else "动作失败：${t.message ?: t.javaClass.simpleName}"
            }
            if (stepError != null) {
                failed = true
                stopReason = stepError
                stepLines.add("$no. $label → 未完成：$stepError")
                break
            }
            lastCompletedWasWait = false
            // 本地动作后检查：拿最新界面树原文 + 新坐标凭据；中间步骤的树不返回给模型。
            // 滑动步骤带上 swipe 前缀的 actionKey：afterAction 据此知道这是滚动，不把「滑到底没变化」计入卡住次数。
            // 只有最后一步动作（后面没有别的动作步骤了）才让视觉模型抓动作后画面：中间步骤的图不会回传，抓了也白抓。
            val isLastAction = steps.subList(index + 1, steps.size).none { it.action != "wait" }
            val check = runAfterCheck(
                id,
                if (step.action == "swipe") "swipe:seq" else null,
                // text/delete 只改输入框内容、界面树通常不变，不算卡住次数（与单步 text/delete 一致）。
                trackStuck = step.action != "text" && step.action != "delete",
                attachImage = isLastAction,
            )
            lastCheck = check
            // 动作后界面连续无变化触发旧版自动重启：旧会话已失效，剩余步骤作废（保留防御分支）。
            if (check?.replacedDisplayId != null) {
                failed = true
                stopReason = "虚拟屏卡住已自动重启（旧 display_id 已失效，新 display_id=${check.replacedDisplayId}）"
                stepLines.add("$no. $label → 界面连续无变化，虚拟屏已自动重启")
                break
            }
            if (check?.riskControl == true) {
                failed = true
                stopReason = "检测到风险控制提示，立即停止该应用的自动操作并交还用户"
                stepLines.add("$no. $label → 检测到风险控制提示，已中止")
                break
            }
            // 页面还在过渡/加载：界面树可能只是半成品，剩余步骤绝不能继续打上去。
            if (check?.settled == false) {
                failed = true
                stopReason = "这一步完成后页面仍在加载/切换（界面尚未稳定），剩余步骤未执行"
                stepLines.add("$no. $label → 页面仍在加载/切换，已中止（剩余步骤未执行）")
                break
            }
            val expect = step.expect
            var expectMatched = false
            if (!expect.isNullOrEmpty()) {
                val rawTree = check?.rawTreeText.orEmpty()
                if (rawTree.isEmpty()) {
                    failed = true
                    stopReason = "无法读取界面树来校验 expect「$expect」"
                    stepLines.add("$no. $label → 无法校验 expect「$expect」")
                    break
                }
                if (!rawTree.contains(expect)) {
                    failed = true
                    stopReason = "完成后界面树里没有出现预期文字「$expect」"
                    stepLines.add("$no. $label → 未匹配 expect「$expect」")
                    break
                }
                expectMatched = true
            }
            // 过页保护：这一步触发了页面级切换（换应用/换窗口/新弹窗）时，默认不把后续步骤打到新页面上；
            // 只有该步 expect 已命中，或显式 continue_on_page_change=true 才放行。
            if (check?.pageSwitched == true && !step.continueOnPageChange && !expectMatched) {
                completed++
                failed = true
                stopReason = "第 $no 步触发了页面/窗口切换（或出现新弹窗），后续步骤未执行，避免在过渡/新页面上误点旧坐标"
                stepLines.add("$no. $label → 界面已变化（页面/窗口切换），后续步骤未执行")
                break
            }
            val changed = check?.changed
            if (step.isCoordinateAction && !step.allowNoChange && changed == false) {
                failed = true
                stopReason = "这一步完成后界面没有检测到变化（可能坐标来自旧界面、点了已选中项/无效位置，或页面还在加载）"
                stepLines.add("$no. $label → 界面无变化，已中止")
                break
            }
            completed++
            val changeNote = when (changed) {
                true -> if (check?.visualOnly == true) "画面已变化（界面树无变化）" else "界面已变化"
                false -> "界面无变化（allow_no_change）"
                null -> "已执行（未做变化检查）"
            }
            val extra = if (note.isNotEmpty()) "，$note" else ""
            val expectNote = if (!expect.isNullOrEmpty()) "，expect「$expect」已匹配" else ""
            stepLines.add("$no. $label → $changeNote$extra$expectNote")
        }

        // 最后执行的是 wait（或整个序列只有 wait）：lastCheck 还是等待前的旧观察（或为空），
        // 补一次等待后的观察（不计入卡住、附当前画面），保证返回的界面树与坐标凭据对应等待后的页面。
        if (lastCheck == null || lastCompletedWasWait) {
            val finalCheck = runAfterCheck(
                id,
                actionKey = if (lastCheck == null) null else "wait:seq",
                trackStuck = false,
                attachImage = true,
            )
            if (finalCheck != null) lastCheck = finalCheck
        }

        val allDone = !failed && completed == steps.size
        val header = buildString {
            if (autoRecallNote.isNotEmpty()) append(autoRecallNote).append("\n")
            append("[连续执行] 共 ").append(steps.size).append(" 步：")
            if (allDone) {
                append("全部完成。中间步骤的界面树未回传（省 token）；下面是最后一步后的当前界面树，坐标凭据已重新签发，直接据此决定下一步，不要为同一批步骤重复调用。")
            } else {
                append("已完成 ").append(completed).append(" 步，在第 ").append(completed + 1).append(" 步中止：").append(stopReason)
                    .append("。不要重复已经做过的步骤；按下面返回的当前界面树重新判断（若后续坐标动作报 STALE_SNAPSHOT 说明凭据已失效，先 display(action=\"ui\") 重新观察），剩余步骤按当前界面重新编排。")
            }
        }
        // 中止在中间步骤时那一步没抓图（attachImage=false）：视觉模型补抓一张当前画面，模型才能看清停在了哪一屏；
        // 中途卡住自动重启的情况 lastCheck 已带新会话 id，补抓走重启后的新会话。
        val abortCheck = lastCheck
        val fallbackShot = if (failed && abortCheck?.attachJpegBase64.isNullOrBlank()) {
            autoVision(abortCheck?.replacedDisplayId ?: displayId)
        } else {
            null
        }
        val text = buildString {
            append(header).append("\n")
            stepLines.forEach { append(it).append("\n") }
            val check = lastCheck
            if (check != null) {
                append(check.text)
                val treeId = check.replacedDisplayId ?: displayId
                // 原始树是源屏坐标：按当前读屏图坐标空间换算后再发给模型（重启后指向新会话）；
                // 中止时补抓了画面（fallbackShot）会更新坐标空间，此时也用原始树按新空间重新换算，保证树与这张图同一坐标系。
                val tree = if ((fallbackShot != null || check.attachUiTree == null) && check.rawTreeText.isNotBlank()) {
                    "[当前界面树] 以下是当前最新界面树（与 display(action=\"ui\") 同格式；坐标凭据已由最后一步的检查签发）：\n" +
                        manager.treeForModel(treeId, check.rawTreeText)
                } else {
                    check.attachUiTree
                }
                if (!tree.isNullOrBlank()) append("\n").append(tree)
            } else {
                append("（尚未获取到动作后的界面树：请用 display(action=\"ui\") 观察当前界面后再决定下一步。）")
            }
            if (fallbackShot != null) {
                append("\n已附带中止时的当前画面。界面树坐标与这张截图同尺寸（像素坐标，原点左上角）。")
            }
        }.trimEnd()
        val image = lastCheck?.attachJpegBase64?.takeIf { it.isNotBlank() } ?: fallbackShot?.jpegBase64
        return if (allDone) {
            if (image.isNullOrBlank()) okResult(text) else okResultWithImage(text, image, "image/jpeg")
        } else {
            // 中止时同样把动作后的画面连同界面树一起交给视觉模型（识图模型永远树 + 图一起下发）。
            if (image.isNullOrBlank()) errorResult(text) else errorResultWithImage(text, image, "image/jpeg")
        }
    }

    /** 执行 sequence 里的单个非 wait 步骤（参数语义与对应单步 action 完全一致）；返回 null=已发出，非 null=失败原因。 */
    private suspend fun executeStep(id: String?, step: DisplayStep, note: (String) -> Unit): String? {
        return when (step.action) {
            "tap" -> {
                val x = step.x ?: return "tap 缺少 x"
                val y = step.y ?: return "tap 缺少 y"
                val duration = (step.durationMs ?: 60L).coerceIn(60L, 5_000L)
                val ok = manager.tap(id, x, y, duration)
                if (!ok) return "点击注入失败"
                runCatching { activateVirtual("tap", id) }
                manager.capturedInput(id)?.let { note("已抓取输入框：${manager.inputSummaryForModel(id, it)}") }
                null
            }
            "double_tap" -> {
                val x = step.x ?: return "double_tap 缺少 x"
                val y = step.y ?: return "double_tap 缺少 y"
                val duration = (step.durationMs ?: 50L).coerceIn(40L, 120L)
                val interval = (step.intervalMs ?: 90L).coerceIn(40L, 140L)
                val ok = manager.tap(id, x, y, duration, taps = 2, intervalMs = interval)
                if (!ok) return "双击注入失败"
                runCatching { activateVirtual("tap", id) }
                null
            }
            "long_press" -> {
                val x = step.x ?: return "long_press 缺少 x"
                val y = step.y ?: return "long_press 缺少 y"
                val duration = (step.durationMs ?: DEFAULT_LONG_PRESS_MS).coerceIn(300L, 5_000L)
                val ok = manager.tap(id, x, y, duration)
                if (!ok) return "长按注入失败"
                runCatching { activateVirtual("long_press", id) }
                manager.capturedInput(id)?.let { note("已抓取输入框：${manager.inputSummaryForModel(id, it)}") }
                null
            }
            "swipe" -> {
                val x1 = step.x1 ?: return "swipe 缺少 x1"
                val y1 = step.y1 ?: return "swipe 缺少 y1"
                val x2 = step.x2 ?: return "swipe 缺少 x2"
                val y2 = step.y2 ?: return "swipe 缺少 y2"
                val duration = (step.durationMs ?: if (manager.speedModeActive()) 120L else 300L).coerceIn(80L, 5_000L)
                val ok = manager.swipe(id, x1, y1, x2, y2, duration)
                if (!ok) return "滑动注入失败"
                runCatching { activateVirtual("swipe", id) }
                null
            }
            "key" -> {
                val code = step.keyCode ?: return "key 缺少 key_code"
                val ok = manager.key(id, code)
                if (!ok) return "按键注入失败"
                runCatching { activateVirtual("key", id) }
                null
            }
            "text" -> {
                val text = step.text.orEmpty()
                if (text.isEmpty()) return "text 参数为空"
                val outcome = manager.inputText(id, text)
                if (!outcome.ok) return TextInputFlow.failureMessage(outcome)
                runCatching { activateVirtual("text", id) }
                outcome.via?.let { note("通道：${it.label}") }
                val verified = TextInputFlow.verificationNote(outcome)
                if (verified.isNotBlank()) note("回读验证：$verified")
                null
            }
            "delete" -> {
                val count = (step.count ?: 1).coerceIn(1, 300)
                val outcome = manager.deleteText(id, count = count, clearAll = step.clearAll)
                if (!outcome.ok) return TextInputFlow.deleteFailureMessage(outcome)
                runCatching { activateVirtual("delete", id) }
                outcome.via?.let { note("通道：${it.label}") }
                note("回读验证：${TextInputFlow.deleteVerificationNote(outcome)}")
                manager.capturedInput(id)?.let { note("当前抓取输入框：${manager.inputSummaryForModel(id, it)}") }
                null
            }
            else -> "不支持的步骤 action=${step.action}"
        }
    }

    private fun swipeDirectionLabel(x1: Double, y1: Double, x2: Double, y2: Double): String {
        val dx = x2 - x1
        val dy = y2 - y1
        return if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) {
            when {
                dy < -1 -> "手指上滑：看下方/更后面内容"
                dy > 1 -> "手指下滑：看上方/更早内容"
                else -> "位移过小"
            }
        } else {
            when {
                dx < -1 -> "手指左滑：看右侧/更后面内容"
                dx > 1 -> "手指右滑：看左侧/更早内容"
                else -> "位移过小"
            }
        }
    }

    private fun displayTool(): DeviceTool = env.tool(
        name = "display",
        label = "后台虚拟屏",
        description = ScreenOperationPrompts.displayDescription(env.context.packageName),
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("Action: open_app|screenshot|ui|capture_input|tap|double_tap|long_press|swipe|text|delete|key|sequence|restart|rotate|list|recall|close|help"))
            put("package", stringParam("open_app: full package name (search and verify with list_apps first, e.g. com.example.video, com.example.video.lite); open_app accepts an app name/pinyin/alias only when it matches uniquely; restart: optional package name to restart that app's virtual display; other actions: optional target app package — when passed without display_id the action is resolved against THIS app's own display only (never silently another app's display)"))
            put("user_id", intParam("open_app: optional, clone/work-profile user ID"))
            put("orientation", stringParam("open_app/rotate: \"landscape\" or \"portrait\". rotate without it toggles the current orientation. open_app with an explicit orientation remembers it as that app's preferred orientation for later opens"))
            put("display_id", stringParam("Optional virtual display ID; defaults to the most recently used display (or the display of `package` when package is passed)"))
            put("x", numberParam("tap/double_tap/long_press: pixel X on the latest attached screenshot scale (copy from the UI tree, or the target's pixel on that screenshot); capture_input: optional pixel X to grab the input there"))
            put("y", numberParam("tap/double_tap/long_press: pixel Y on the latest attached screenshot scale (same rule as x); capture_input: optional pixel Y"))
            put("duration_ms", intParam("long_press hold ms, default 650 (allowed 300–5000); tap/double_tap hold ms (≥300 acts as a long press; normal taps are humanized to 55–125ms); swipe duration ms (default 300)"))
            put("interval_ms", intParam("double_tap: gap between the two taps in ms, default 90 (allowed 40–140; keep the total inside the system 300ms double-tap window)"))
            put("x1", numberParam("swipe: start pixel X on the latest attached screenshot scale"))
            put("y1", numberParam("swipe: start pixel Y on the latest attached screenshot scale (screen top y=0); inside the content area, not on the bottom bar or edge"))
            put("x2", numberParam("swipe: end pixel X on the latest attached screenshot scale"))
            put("y2", numberParam("swipe: end pixel Y on the latest attached screenshot scale; y2<y1 = finger up = content below/later, y2>y1 = finger down = content above/earlier"))
            put("key_code", intParam("key: KeyEvent code, e.g. 4=BACK, 3=HOME, 66=ENTER, 67=DEL"))
            put("text", stringParam("text: text to type into the focused field"))
            put("count", intParam("delete: number of backspace characters, default 1, max 300"))
            put("clear_all", boolParam("delete: true = clear the current input field"))
                        put("steps", stringParam("sequence: JSON array of step objects (string form also accepted), e.g. [{\"action\":\"tap\",\"x\":540,\"y\":1188,\"expect\":\"Search\"},{\"action\":\"text\",\"text\":\"weather\"},{\"action\":\"key\",\"key_code\":66}]. All x/y/x1/y1/x2/y2 are screen pixel coords (attached screenshot is 1:1 with the screen) copied from the CURRENT UI tree. Step fields: action (tap|double_tap|long_press|swipe|text|delete|key|wait) + its fields (x,y,duration_ms,interval_ms,x1,y1,x2,y2,text,count,clear_all,key_code,ms); optional expect, allow_no_change (default false), continue_on_page_change (default false). Each step waits for the UI to settle; stops if still loading, on app/window/dialog switch (unless expect matches or continue_on_page_change=true). No step limit."))
        },
        capability = DeviceCapability.VIRTUAL_DISPLAY,
        group = "display",
        exposure = ToolExposure.DIRECT,
        tier = PermissionTier.ROOT,
        grantable = true,
        executionMode = ToolExecutionMode.SEQUENTIAL,
        // 只读观察类调用（读界面树 / 截图 / 列虚拟屏）不改变任何状态：暂停期间与放行后都允许执行，
        // 这样「重新观察」永远不会被暂停作废逻辑反过来拒掉。
        pauseStaleExempt = { args -> normalizeAction(args.stringArg("action")) in PAUSE_STALE_EXEMPT_ACTIONS },
    ) { params ->
        val action = normalizeAction(params.stringArg("action"))
        if (action.isEmpty()) {
            return@tool errorResult(
                "缺少 action 参数：open_app / screenshot / ui / capture_input / tap / double_tap / long_press / swipe / text / delete / key / sequence / restart / rotate / list / recall / close / help",
            )
        }
        // 不再在每次虚拟屏动作开头 dismiss 前台球：前台/虚拟屏两条总线同时保留，
// app 层按最近动作时间切换显示模式，避免切换瞬间球消失再滑入（“一会显示一会不显示”）。
        if (action == "recall" || action == "close") {
            // 收回 / 关闭：两种模式的悬浮球都收起。
            runCatching { ForegroundOverlayBus.dismiss() }
            runCatching { VirtualDisplayOverlayBus.dismiss() }
        }
        // 会话归属校验：模型来自某个会话时只能操作该会话自己打开的虚拟屏（用户界面上的操作不经过这里）。
        val ownerConvId = kotlin.coroutines.coroutineContext[ConversationScope]?.conversationId
        val rawDisplayId = params.stringArg("display_id")
        val rawPackage = params.stringArg("package")?.trim()?.takeIf { it.isNotEmpty() }
        // 只有「目标可按 package 精确解析」的观察/操作类动作才延后到解析出真正命中的会话后再校验归属；
        // restart/close 等仍按原来的 current/display_id 先校验，避免绕过归属检查。
        val skipOwnerPrecheck = action in setOf(
            "screenshot", "ui", "capture_input", "tap", "double_tap", "long_press", "swipe", "text", "delete", "key", "sequence", "rotate",
        ) && rawDisplayId.isNullOrBlank() && rawPackage != null
        if (action in OWNER_SCOPED_ACTIONS && !skipOwnerPrecheck) {
            try {
                manager.checkOwner(rawDisplayId, ownerConvId)
            } catch (t: Throwable) {
                return@tool failure(t)
            }
        }
        // 模型仍拿着已移交主屏（虚拟屏已释放）的旧 display_id 调操作类动作时，
        // 自动把应用收回新虚拟屏并继续执行，无需模型先显式 recall。
        val autoRecallActions = setOf(
            "screenshot", "ui", "capture_input", "tap", "double_tap", "long_press", "swipe", "text", "delete", "key", "sequence", "rotate",
        )
        var effectiveDisplayId = rawDisplayId
        var autoRecallNote = ""
        if (action in autoRecallActions) {
            try {
                // package 参数在这类动作里只当「目标应用提示」：按它精确解析该应用自己的虚拟屏/移交记录，
                // 不再因为省略 display_id 就抓「最近移交的另一个应用」（例如想操作目标应用却把另一个应用收进虚拟屏）。
                val pkgHint = resolvePackageHint(rawPackage)
                val resolved = manager.resolveSessionForAction(rawDisplayId, ownerConvId, preferPackage = pkgHint)
                if (resolved != null) {
                    if (resolved.session.id != rawDisplayId) effectiveDisplayId = resolved.session.id
                    if (!resolved.recalled && action in OWNER_SCOPED_ACTIONS) {
                        // 按 package 命中的可能是另一块屏：对真正命中的会话做归属校验。
                        manager.checkOwner(resolved.session.id, ownerConvId)
                    }
                    if (resolved.recalled) {
                        val recalled = resolved.session
                        // 刚收回/新建的虚拟屏上还没有有效的界面观察凭据：立即读一次界面树签发新凭据，
                        // 否则紧接着的坐标动作（如 sequence 的 swipe）会直接 STALE_SNAPSHOT。
                        val refreshed = runCatching { manager.dumpUi(recalled.id) }.getOrNull()
                        val credentialReady = refreshed?.nonce?.isNotEmpty() == true
                        if (!recalled.restoredFromMain) {
                            // 主屏原任务已不存在，是重新拉起的：页面状态已重置、旧树/旧坐标已作废，不能继续执行原动作。
                            val dump = refreshed?.dump?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }
                            val tree = dump?.let { manager.treeForModel(recalled.id, it.text) }
                            val message = buildString {
                                append("已收回 ${recalled.packageName} 到虚拟屏 ${recalled.id}，但主屏原任务已不存在，应用是在虚拟屏上重新拉起的（页面状态已重置，旧界面树和旧坐标已作废），本次动作未执行。")
                                if (!tree.isNullOrBlank()) {
                                    append("\n")
                                    append(if (credentialReady) "已签发新的坐标凭据；以下是当前界面树，请据此重新规划动作（后续可省略 display_id）：\n" else "以下是当前界面树（该页暂无可签发坐标凭据的节点，视觉模型可先 screenshot 看画面）：\n")
                                    append(tree)
                                } else {
                                    append("\n请先调用 display(action=\"ui\") 重新观察界面后再操作。")
                                }
                            }
                            return@tool errorResult(message)
                        }
                        autoRecallNote =
                            "已自动收回此前移交主屏的 ${recalled.packageName}（原任务移回虚拟屏、页面状态保留），" +
                                "新 display_id=${recalled.id}，后续调用可省略 display_id。" +
                                if (credentialReady) "已刷新界面观察凭据。" else "（界面观察凭据刷新失败；若动作报 STALE_SNAPSHOT 请先 display(action=\"ui\")）"
                    }
                } else if (pkgHint != null) {
                    // 指定了 package 但既没有该应用的活会话，也没有可收回的主屏记录/任务：绝不退到其它应用的虚拟屏执行。
                    return@tool failure(
                        DisplayException(
                            "NO_DISPLAY",
                            "当前没有 $pkgHint 的后台虚拟屏，也没有可收回的主屏任务；请先调用 display(action=\"open_app\", package=\"$pkgHint\") 重新打开，不要操作其它应用的虚拟屏。",
                        ),
                    )
                }
            } catch (t: DisplayException) {
                return@tool failure(DisplayException(t.code, t.message ?: "自动收回虚拟屏失败"))
            } catch (t: Throwable) {
                return@tool failure(t)
            }
        }
        when (action) {
            "help" -> okResult(ScreenOperationPrompts.DISPLAY_HELP_TEXT)

            "open_app" -> {
                val input = params.stringArg("package")?.trim().orEmpty()
                if (input.isEmpty()) return@tool errorResult("action=open_app 需要 package 参数（应用完整包名，或唯一匹配的应用名）")
                val pkg = when (val lookup = withContext(Dispatchers.IO) { AppResolver.lookup(env.context, input) }) {
                    is AppResolver.Lookup.Found -> lookup.pkg
                    is AppResolver.Lookup.Ambiguous -> return@tool errorResult(AppResolver.ambiguousMessage(input, lookup))
                    AppResolver.Lookup.NotFound -> return@tool errorResult(
                        "没有找到应用：$input。请先调用 list_apps(query=\"$input\") 搜索完整包名，不要直接猜包名；再用返回的完整包名调用 open_app。",
                    )
                }
                if (isSelfVirtualDisplayPackage(pkg, env.context.packageName)) {
                    return@tool errorResult(
                        "虚拟屏不能调用自己：不能把 Vapor（${env.context.packageName}）放进后台虚拟屏，否则会递归运行、虚拟屏被立刻释放并引起 recall 死循环。" +
                            "要调整 Vapor 自身请优先调用对应的 vapor_* 工具（配置服务商/模型用 vapor_manage_provider，切换模型或改设置用 vapor_update_settings，看状态用 vapor_get_state）；" +
                            "要让用户看到 Vapor 本身，可用前台 foreground(action=\"open_app\", package=\"${env.context.packageName}\") 把它拉到主屏前台。",
                    )
                }
                val userId = params.intArg("user_id") ?: -2
                val orientationRaw = params.stringArg("orientation")?.trim().orEmpty()
                val orientation = if (orientationRaw.isEmpty()) null else {
                    VirtualDisplayOrientation.parse(orientationRaw)
                        ?: return@tool errorResult("orientation 只能是 \"landscape\"（横屏）或 \"portrait\"（竖屏），收到：$orientationRaw")
                }
                // 发起会话 id 已在外层 ownerConvId 取得（虚拟屏页据此判断归属、显示「跳转」按钮）。
                try {
                    // 应用已移交主屏（虚拟屏已释放）时，直接把原任务收回新虚拟屏，而不是在主屏重新拉起。
                    val presented = manager.presentedFlow.value.firstOrNull { it.packageName == pkg }
                    val session = if (presented != null) {
                        // 记录属于其它会话时：原会话已空闲就直接抢 owner 收回，仍在运行才拒绝。
                        if (!ownerConvId.isNullOrBlank() && presented.ownerConversationId != null &&
                            presented.ownerConversationId != ownerConvId &&
                            ConversationRunState.isRunning(presented.ownerConversationId)
                        ) {
                            return@tool failure(
                                DisplayException(
                                    "OWNER_MISMATCH",
                                    "已移交主屏的 $pkg 属于仍在运行的会话，当前会话不能收回；等原任务结束后会自动转交，或用 display(action=\"list\") 查看。",
                                ),
                            )
                        }
                        val recalled = manager.recallToDisplay(pkg, ownerConvId, orientation)
                        runCatching { activateVirtual("open_app", recalled.id) }
                        recalled
                    } else {
                        val opened = manager.openApp(pkg, userId, ownerConvId, orientation)
                        runCatching { activateVirtual("open_app", opened.id) }
                        opened
                    }
                    // 打开后直接把首屏界面树带回来（dumpUi 自带加载稳定短轮询）：
                    // 模型不用再单独调一次 display(action="ui")，同时这次读屏也签发了坐标并记成后续动作的对比基线。
                    val firstUi = runCatching { manager.dumpUi(session.id) }.getOrNull()
                    val firstDump = firstUi?.dump?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }
                    // 空壳屏：窗口在但界面树正文没有任何内容节点（应用没在虚拟屏上渲染）→ 不能当可操作的首屏树交出去。
                    val shellFirst = firstDump != null && isEmptyShellTree(firstDump.windowCount, firstDump.text)
                    val guardNote = "\n" + AppGuard.OPEN_NOTE
                    val guardWarn = firstDump?.text?.let { AppGuard.inspect(it) }?.let { "\n⚠️ " + AppGuard.notice(it) } ?: ""
                    // 视觉模型（识图模型）首屏也永远界面树 + 截图一起下发：不管首屏树是否充足、是否空壳，都附一张读屏图（与屏幕同分辨率、不缩放）+ 说明；
                    // 先补图（会记录读屏图坐标空间），再拼界面树块，保证界面树与图同一坐标系。
                    val autoShot = autoVision(session.id)
                    // 树只有窗口行但画面其实正常：不要再劝模型重启/走前台（聊天应用/游戏/自绘页都会命中这里；取帧失败才没有图）。
                    val shellTreeHasFrame = if (shellFirst && autoShot == null) hasValidFrame(session.id) else false
                    val treeBlock = if (firstDump != null && !shellFirst) {
                        runCatching { manager.recordUiObservation(session.id, firstDump) }
                        runCatching { manager.noteTreeShown(session.id, fnv1a64(firstDump.text)) }
                        formatPostActionTree(
                            displayId = session.id,
                            packageName = session.packageName,
                            width = session.display.modelImageWidth,
                            height = session.display.modelImageHeight,
                            windowCount = firstDump.windowCount,
                            treeText = manager.treeForModel(session.id, firstDump.text),
                            title = "[初始界面树] 应用已打开，以下是当前界面树（与 display(action=\"ui\") 同格式，可据此直接操作）：",
                        ).takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    val outText = buildString {
                        val openedOrientation = VirtualDisplayOrientation.of(session.display.width, session.display.height)
                        append("已在后台虚拟屏打开 ${session.packageName}（${appLabel(session.packageName)}），display_id=${session.id}（displayId=${session.display.displayId}，画面 ${session.display.width}x${session.display.height}，${openedOrientation.labelZh}）\n")
                        if (openedOrientation == VirtualDisplayOrientation.LANDSCAPE) {
                            append("当前为横屏；需要竖屏可用 display(action=\"rotate\", orientation=\"portrait\") 原地切回（旧界面树与坐标作废，按返回的新树操作）。\n")
                        }
                        session.reclaimedFromPackage?.let { old ->
                            append("槽位已满，已自动接管一块空闲虚拟屏（原应用 $old 已关闭并腾出槽位）。\n")
                        }
                        if (presented != null) {
                            append(
                                if (session.restoredFromMain) "该应用此前已移交主屏，已自动收回虚拟屏（优先迁移原任务、页面状态保留）。\n"
                                else "该应用此前已移交主屏，但主屏原任务已不存在，已在虚拟屏上重新打开（页面状态未保留）。\n",
                            )
                        }
                        if (shellFirst && firstDump != null) {
                            if (autoShot != null) {
                                append("${ScreenOperationPrompts.EMPTY_TREE_NOTE}")
                            } else if (shellTreeHasFrame) {
                                append(formatShellTreeWithFrameNotice(
                                    session.packageName,
                                    session.id,
                                    routeHint = shellTreeRouteHint(firstDump.text),
                                    visionModel = VisionCapability.currentModelSeesImages,
                                ))
                            } else {
                                append("⚠️ ").append(formatShellScreenFallback(
                                    session.packageName,
                                    session.id,
                                    routeHint = shellTreeRouteHint(firstDump.text),
                                    visionModel = VisionCapability.currentModelSeesImages,
                                ))
                                if (VisionCapability.currentModelSeesImages) {
                                    append("\n（冷启动可稍等 1 秒再 display(action=\"ui\") 看一眼。）")
                                }
                            }
                        } else if (treeBlock != null) {
                            append("已附带首屏界面树，直接据此操作即可，不用再调 display(action=\"ui\")。")
                            append("\n").append(treeBlock)
                        } else if (VisionCapability.currentModelSeesImages) {
                            append("读屏 display(action=\"ui\")；看画面/给用户截图 display(action=\"screenshot\")；操作 tap/swipe/text/delete/key；需要用户亲自操作时提示用户在虚拟屏页手动点「接管」；结束 close。")
                        } else {
                            append("读屏 display(action=\"ui\")（当前模型是文本模型，看不到图片，不要调用 screenshot 来看或确认界面；只有用户明确要求截图时才用 display(action=\"screenshot\")，截图存 image 目录并附在回复里给用户看）；操作 tap/swipe/text/delete/key；需要用户亲自操作时提示用户在虚拟屏页手动点「接管」；结束 close。")
                        }
                        if (autoShot != null) {
                            append("\n").append(visionAttachNote())
                        }
                        if (guardWarn.isNotEmpty()) append(guardWarn)
                        if (guardNote.isNotEmpty()) append(guardNote)
                    }
                    if (autoShot != null) okResultWithImage(outText, autoShot.jpegBase64, "image/jpeg") else okResult(outText)
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "screenshot" -> {
                // 真截图：任何模型都能调。截图按屏幕原始分辨率存进 image 目录（DisplayScreenshotStore），
                // 路径写进结果文本与 details.savedScreenshot，App 据此把它挂到回复气泡里给用户看。
                // 屏幕缩放必须和屏幕一致：给视觉模型的读屏图就是这张原分辨率截图本身（不缩放），
                // 界面树与 tap/swipe 入参的坐标空间也就是屏幕像素（1:1，与屏幕/附图同尺寸）。
                // 非视觉模型看不到图，只拿保存路径 + 同屏精简界面树（同样按屏幕像素）。
                try {
                    val vision = VisionCapability.currentModelSeesImages
                    val shot = manager.screenshot(
                        effectiveDisplayId,
                        maxLongSide = 0,
                        jpegQuality = DisplayScreenshotStore.JPEG_QUALITY,
                    )
                    runCatching { activateVirtual("screenshot", shot.info.id) }
                    val saved = withContext(Dispatchers.IO) {
                        runCatching { DisplayScreenshotStore.save(env.context, shot.info.id, shot.jpegBase64) }.getOrNull()
                    }
                    val freshNote = if (shot.fresh) {
                        ""
                    } else {
                        "；注意：当前没有新帧，这是约 ${shot.ageMs.coerceAtLeast(0)}ms 前的缓存画面（界面可能刚变化，必要时稍后再截一次）"
                    }
                    val savedNote = if (saved != null) {
                        "，截图已保存到 image 目录：${saved.absolutePath}（JPEG ${shot.byteCount}B，${shot.imageWidth}x${shot.imageHeight}），并已附在本次回复里给用户看"
                    } else {
                        "，截图未能写入 image 目录（应用私有存储不可用）"
                    }
                    val recallPrefix = if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else ""
                    val credentialNote = "\n坐标凭据已签发（3 分钟内、一次坐标动作有效）；动作回包里会附带新凭据与新界面树。"
                    val details = if (saved != null) {
                        buildJsonObject { put("savedScreenshot", saved.absolutePath) }
                    } else {
                        null
                    }
                    val shotW = shot.imageWidth
                    val shotH = shot.imageHeight
                    if (!vision) {
                        val noContentNodes = treeBodyLines(shot.treeText).isEmpty()
                        val nonVisionBody = if (noContentNodes) {
                            formatVisionRequiredNotice(shot.info.packageName, shot.info.id)
                        } else {
                            "当前模型不支持图片输入，你看不到这张图（不要凭空描述画面内容；以后不要用 screenshot 来看或确认界面，读屏请用 display(action=\"ui\")）；要给用户看画面就说明截图已附在回复里，要操作则以下方界面树为准。" +
                                credentialNote +
                                visionTreeBlock(manager.treeForModel(shot.info.id, shot.treeText), shotW, shotH)
                        }
                        okResult(
                            recallPrefix +
                                "后台虚拟屏 ${shot.info.id}（${shot.info.packageName}）画面 ${shot.info.width}x${shot.info.height}" +
                                savedNote + freshNote + "。" + nonVisionBody,
                        ).copy(details = details)
                    } else {
                        val coordNote =
                            "；随结果附带截图；下方界面树与坐标与屏幕/截图同分辨率（${shotW}x${shotH} 像素，未缩放，原点左上角）：" +
                                "树坐标可直接照抄，按图找目标时直接给它在图上的像素位置即可，Vapor 会换算到屏幕实际位置"
                        okResultWithImage(
                            text = recallPrefix +
                                "后台虚拟屏 ${shot.info.id}（${shot.info.packageName}）画面 ${shot.info.width}x${shot.info.height}" +
                                savedNote + freshNote + coordNote +
                                credentialNote +
                                visionTreeBlock(manager.treeForModel(shot.info.id, shot.treeText), shotW, shotH),
                            imageBase64 = shot.jpegBase64,
                            mimeType = "image/jpeg",
                        ).copy(details = details)
                    }
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "ui" -> {
                try {
                    // 界面树由 helper 在虚拟屏上用 UiAutomation 读取（不依赖 Vapor 自己的无障碍服务，也无需开启/自动重启无障碍）。
                    val ui = manager.dumpUi(effectiveDisplayId)
                    val info = ui.info
                    val dump = ui.dump
                    val recallPrefix = if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else ""
                    runCatching { activateVirtual("ui", info.id) }
                    when {
                        dump.windowCount == 0 -> {
                            val head = "虚拟屏 ${info.id}（displayId=${info.displayId}，${info.packageName}）"
                            // 界面树为空时视觉模型也附一张读屏图（与屏幕同分辨率、不缩放；识图模型每次都附，不去重限频）。
                            val shot = autoVision(info.id)
                            val rendered = shot != null || hasValidFrame(info.id)
                            if (rendered) {
                                val frameNote = when {
                                    shot != null -> "请按所附画面判断操作。"
                                    VisionCapability.currentModelSeesImages ->
                                        "本次未能抓取到读屏画面：可调用 display(action=\"screenshot\") 重新取画面，或稍后重试 display(action=\"ui\")。"
                                    else ->
                                        "当前模型看不到图片：可切换支持视觉的模型，或用 foreground(action=\"open_app\", package=\"${info.packageName}\") 在主屏前台操作。"
                                }
                                val base = recallPrefix + head +
                                    "的读屏窗口列表为空（helper 可见显示器：${dump.availableDisplayIds.joinToString(",").ifBlank { "无" }}），但画面正常——" +
                                    "有些通道（如免 root 降级虚拟屏）不向读屏暴露窗口列表，这不是没渲染，不要重启或盲猜坐标。" +
                                    frameNote
                                if (shot != null) {
                                    okResultWithImage(base + "\n" + visionAttachNote(), shot.jpegBase64, "image/jpeg")
                                } else {
                                    okResult(base)
                                }
                            } else {
                                val base = recallPrefix + head +
                                    "上还没有读取到应用窗口" +
                                    "（helper 可见显示器：${dump.availableDisplayIds.joinToString(",").ifBlank { "无" }}）：" +
                                    "不要盲猜坐标或重复 tap。可先 display(action=\"restart\", display_id=\"${info.id}\") 重启恢复；" +
                                    "或者稍后重试 display(action=\"ui\")；也可用 display(action=\"screenshot\") 截图（截图存 image 目录给用户看；视觉模型还能看画面，非视觉模型只拿到精简界面树）。"
                                errorResult(base)
                            }
                        }
                        dump.text.isBlank() -> {
                            val base = recallPrefix +
                                "虚拟屏 ${info.id}（${info.packageName}）有 ${dump.windowCount} 个窗口，但界面树里没有任何可读节点" +
                                "（该页面没有把内容暴露给无障碍节点，多见于游戏/部分自绘界面）；" +
                                "不要盲猜坐标。"
                            // 自绘/游戏/WebView 外壳：视觉模型自动附读屏图（与屏幕同分辨率、不缩放，坐标空间 = 屏幕像素），文字靠画面读。
                            val shot = autoVision(info.id)
                            if (shot != null) {
                                okResultWithImage(
                                    base + "\n" + visionAttachNote(),
                                    shot.jpegBase64,
                                    "image/jpeg",
                                )
                            } else if (!VisionCapability.currentModelSeesImages) {
                                okResult(recallPrefix + formatVisionRequiredNotice(info.packageName, info.id))
                            } else {
                                okResult(base + "可用 display(action=\"screenshot\") 截图（截图会保存并附给用户看；视觉模型还能看画面，非视觉模型只能拿到精简界面树），或请用户自行打开虚拟屏页并点「接管」在主屏上操作。")
                            }
                        }
                        // 空壳屏：窗口在但界面树只有窗口行、没有任何内容节点（应用没在虚拟屏上渲染）——能取到画面就按画面走，取不到才给兜底指引。
                        isEmptyShellTree(dump.windowCount, dump.text) -> {
                            // 空壳屏视觉模型也尝试抓取当前画面（多半是黑帧取不到）；万一取到了就把画面给它，文字靠画面读。
                            val shot = autoVision(info.id)
                            if (shot != null) {
                                okResultWithImage(
                                    recallPrefix + "${ScreenOperationPrompts.EMPTY_TREE_NOTE}\n" +
                                        visionAttachNote(),
                                    shot.jpegBase64,
                                    "image/jpeg",
                                )
                            } else if (hasValidFrame(info.id)) {
                                okResult(
                                    recallPrefix + formatShellTreeWithFrameNotice(
                                        info.packageName,
                                        info.id,
                                        routeHint = shellTreeRouteHint(dump.text),
                                        visionModel = VisionCapability.currentModelSeesImages,
                                    ),
                                )
                            } else {
                                okResult(recallPrefix + "⚠️ " + formatShellScreenFallback(info.packageName, info.id, routeHint = shellTreeRouteHint(dump.text), visionModel = VisionCapability.currentModelSeesImages))
                            }
                        }
                        else -> {
                            runCatching { manager.recordUiObservation(info.id, dump) }
                            val digest = fnv1a64(dump.text)
                            // 读屏防打转：当前界面树与模型上次看到的完全一致时，说明再看一遍也没有新信息。
                            // 第 1 次重复：明确点名「重复读屏」并把这棵树再附一次（防止模型上下文里已经丢了树却还在盲调 ui）；
                            // 第 2 次起：直接拦截返回错误，逼它基于现有界面树行动、换路线或收尾，而不是 ui → ui → screenshot 原地循环。
                            val sameAsShown = runCatching { manager.isSameAsLastShownTree(info.id, digest) }.getOrDefault(false)
                            val duplicateReads = if (sameAsShown) {
                                runCatching { manager.noteDuplicateUiRead(info.id) }.getOrDefault(1)
                            } else {
                                0
                            }
                            if (sameAsShown && duplicateReads >= 2) {
                                runCatching { manager.noteTreeShown(info.id, digest) }
                                return@tool errorResult(
                                    "⛔ 已拦截重复读屏（连续第 $duplicateReads 次）：界面与上次完全相同，没有任何变化，再读一次不会产生新信息" +
                                        "（坐标凭据已续期，沿用上方最近一次界面树即可）。不要调用 display(action=\"ui\") 或 screenshot；" +
                                        "现在请直接执行动作推进任务（tap / swipe / key / sequence）。若确实找不到入口：换一条路线" +
                                        "（例如 key 4 返回上一页、切换底部 tab、使用页面内的搜索入口），或者如实告诉用户卡在哪里、界面上已经看到了什么。",
                                )
                            }
                            val duplicateBanner = if (sameAsShown) {
                                "⚠️ 重复读屏（第 1 次）：当前界面与上次完全相同、没有任何变化，不要继续读屏。" +
                                    "下面把同一棵界面树（识图模型连同当前画面）再附一次（坐标凭据已续期）——请立即基于它执行下一步动作，不要再调用 display(action=\"ui\")；" +
                                    "找不到目标就换路线或如实收尾。\n"
                            } else {
                                ""
                            }
                            // 视觉模型（识图模型）永远界面树 + 截图一起下发：普通页面也附读屏图（与屏幕同分辨率、不缩放），不看树是否充足、不去重限频。
                            // 先抓图并记录读屏图坐标空间（这张图的像素尺寸）；文本模型没有图 → 坐标就是源屏原始像素。
                            val shot = autoVision(info.id)
                            val editableNote = manager.editableSummaryForModel(info.id, dump.editableFields)
                            val guardWarn = AppGuard.inspect(dump.text)?.let { "\n⚠️ " + AppGuard.notice(it) } ?: ""
                            val (coordW, coordH) = manager.modelCoordSize(info.id)
                            val coordSpace = if (shot != null) {
                                "屏幕像素坐标（${coordW}x${coordH}，原点左上角，与所附截图 1:1 同尺寸）"
                            } else {
                                "屏幕像素坐标（${coordW}x${coordH}，原点左上角）"
                            }
                            val text = DeviceLogic.truncate(
                                duplicateBanner + recallPrefix +
                                    "${info.id}（${info.packageName}，displayId=${info.displayId}）界面树：\n" +
                                    "每行=缩进「文字」#id[标记]<类型>(x,y)提示「输入框提示」；(x,y) 是 $coordSpace，可直接照抄传给 tap/swipe；" +
                                    "方括号里是控件能力/状态（[可点击]/[可长按]/[可输入]/[可滚动]/[已勾选]/[未勾选]/[已选中]/[已聚焦]/[禁用]），<类型>仅无文字时给出。坐标凭据已签发（3 分钟内、一次坐标动作内有效）。" +
                                    (if (editableNote.isNotEmpty()) "\n$editableNote" else "") +
                                    guardWarn +
                                    "\n${manager.treeForModel(info.id, dump.text)}",
                                12000,
                            )
                            runCatching { manager.noteTreeShown(info.id, digest) }
                            if (shot != null) {
                                okResultWithImage(
                                    text + "\n" + visionAttachNote(),
                                    shot.jpegBase64,
                                    "image/jpeg",
                                )
                            } else {
                                okResult(text)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "tap" -> {
                val x = params.doubleArg("x") ?: return@tool errorResult("action=tap 缺少 x 参数")
                val y = params.doubleArg("y") ?: return@tool errorResult("action=tap 缺少 y 参数")
                // 点击时长下限统一 60ms（避免 24ms 机械点按被风控识别）：加速模式不再伪造更短的点击参数，tap() 里也会兜底到 60ms。
                val duration = (params.longArg("duration_ms") ?: 60L).coerceIn(60L, 5_000L)
                try {
                    val id = effectiveDisplayId
                    val actionKey = "tap:${x.roundToInt()},${y.roundToInt()}"
                    val blocked = repeatNoOpBlock(id, actionKey, "点击 (${x.roundToInt()}, ${y.roundToInt()})")
                    if (blocked != null) return@tool blocked
                    val ok = manager.tap(id, x.toFloat(), y.toFloat(), duration)
                    if (ok) {
                        runCatching { activateVirtual("tap", id) }
                        val cap = manager.capturedInput(id)
                        val base = (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                            "已在后台虚拟屏点击 (${x.roundToInt()}, ${y.roundToInt()})" +
                            if (cap != null) {
                                "\n已自动抓取输入框：${manager.inputSummaryForModel(id, cap)}；可直接 text 输入或 delete 删除文字。"
                            } else {
                                // 点普通控件时不再提示「去调 ui 找输入框」——动作回包已经附带最新界面树，那句话只会诱导模型反复读屏。
                                ""
                            }
                        checkedResult(base, runAfterCheck(id, actionKey))
                    } else errorResult("点击注入失败")
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "double_tap" -> {
                // 同一位置的快速双击：两次点击在 helper 侧同一条指令内连着注入（间隔 interval_ms），
                // 不能拆成两次 tap——每次动作前都有拟人化随机间隔（≥650ms），远超系统 300ms 双击窗口，只会被当成两次单击。
                val x = params.doubleArg("x") ?: return@tool errorResult("action=double_tap 缺少 x 参数")
                val y = params.doubleArg("y") ?: return@tool errorResult("action=double_tap 缺少 y 参数")
                val duration = (params.longArg("duration_ms") ?: 50L).coerceIn(40L, 120L)
                val interval = (params.longArg("interval_ms") ?: 90L).coerceIn(40L, 140L)
                try {
                    val id = effectiveDisplayId
                    val actionKey = "double_tap:${x.roundToInt()},${y.roundToInt()}"
                    val blocked = repeatNoOpBlock(id, actionKey, "双击 (${x.roundToInt()}, ${y.roundToInt()})")
                    if (blocked != null) return@tool blocked
                    val ok = manager.tap(id, x.toFloat(), y.toFloat(), duration, taps = 2, intervalMs = interval)
                    if (ok) {
                        runCatching { activateVirtual("tap", id) }
                        checkedResult(
                            (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                                "已在后台虚拟屏快速双击 (${x.roundToInt()}, ${y.roundToInt()})（两次点击间隔约 ${interval}ms）",
                            runAfterCheck(id, actionKey),
                        )
                    } else errorResult("双击注入失败")
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "long_press" -> {
                val x = params.doubleArg("x") ?: return@tool errorResult("action=long_press 缺少 x 参数")
                val y = params.doubleArg("y") ?: return@tool errorResult("action=long_press 缺少 y 参数")
                // 长按下限 300ms（覆盖系统长按超时，且拟人化只对 <300ms 的普通点击做缩短抖动，长按保持原值）。
                val duration = (params.longArg("duration_ms") ?: DEFAULT_LONG_PRESS_MS).coerceIn(300L, 5_000L)
                try {
                    val id = effectiveDisplayId
                    val actionKey = "long_press:${x.roundToInt()},${y.roundToInt()}"
                    val blocked = repeatNoOpBlock(id, actionKey, "长按 (${x.roundToInt()}, ${y.roundToInt()})")
                    if (blocked != null) return@tool blocked
                    val ok = manager.tap(id, x.toFloat(), y.toFloat(), duration)
                    if (ok) {
                        runCatching { activateVirtual("long_press", id) }
                        val cap = manager.capturedInput(id)
                        val base = (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                            "已在后台虚拟屏长按 (${x.roundToInt()}, ${y.roundToInt()}) 约 ${duration}ms" +
                            if (cap != null) {
                                "\n已自动抓取输入框：${manager.inputSummaryForModel(id, cap)}；可直接 text 输入或 delete 删除文字。"
                            } else {
                                ""
                            }
                        checkedResult(base, runAfterCheck(id, actionKey))
                    } else errorResult("长按注入失败")
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "swipe" -> {
                val x1 = params.doubleArg("x1") ?: return@tool errorResult("action=swipe 缺少 x1 参数")
                val y1 = params.doubleArg("y1") ?: return@tool errorResult("action=swipe 缺少 y1 参数")
                val x2 = params.doubleArg("x2") ?: return@tool errorResult("action=swipe 缺少 x2 参数")
                val y2 = params.doubleArg("y2") ?: return@tool errorResult("action=swipe 缺少 y2 参数")
                val duration = (params.longArg("duration_ms") ?: if (manager.speedModeActive()) 120L else 300L).coerceIn(80L, 5_000L)
                try {
                    val id = effectiveDisplayId
                    // 滑动不设重复拦截/次数上限：长列表本来就要连续用同样的坐标一直往下滑。
                    val actionKey = "swipe:${x1.roundToInt()},${y1.roundToInt()},${x2.roundToInt()},${y2.roundToInt()}"
                    val ok = manager.swipe(id, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration)
                    if (ok) {
                        runCatching { activateVirtual("swipe", id) }
                        val check = runAfterCheck(id, actionKey)
                        // y1/y2 是读屏图像素坐标（与最近一次附图同尺寸），按当前坐标空间高度判断是否贴边。
                        val (coordW, coordH) = manager.modelCoordSize(id)
                        val edgeHint = if (check?.changed == false) swipeEdgeHint(coordW, coordH, y1, y2) else ""
                        checkedResult(
                            (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                                "已在后台虚拟屏滑动 (${x1.roundToInt()},${y1.roundToInt()}) → (${x2.roundToInt()},${y2.roundToInt()})（${swipeDirectionLabel(x1, y1, x2, y2)}）" +
                                (if (edgeHint.isNotEmpty()) "\n$edgeHint" else ""),
                            check,
                        )
                    } else errorResult("滑动注入失败")
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "key" -> {
                val code = params.intArg("key_code") ?: return@tool errorResult("action=key 缺少 key_code 参数")
                try {
                    val id = effectiveDisplayId
                    val actionKey = "key:$code"
                    val blocked = repeatNoOpBlock(id, actionKey, "按键 $code")
                    if (blocked != null) return@tool blocked
                    val ok = manager.key(id, code)
                    if (ok) {
                        runCatching { activateVirtual("key", id) }
                        checkedResult(
                            (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                                "已向后台虚拟屏发送按键 $code",
                            runAfterCheck(id, actionKey),
                        )
                    } else errorResult("按键注入失败")
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "text" -> {
                val text = params.stringArg("text").orEmpty()
                if (text.isEmpty()) return@tool errorResult("action=text 缺少 text 参数")
                try {
                    val id = effectiveDisplayId
                    val outcome = manager.inputText(id, text)
                    if (outcome.ok) {
                        runCatching { activateVirtual("text", id) }
                        val cap = manager.capturedInput(id)
                        val via = outcome.via?.let { "，通道：${it.label}" }.orEmpty()
                        val retried = outcome.attempted.drop(1).takeIf { it.isNotEmpty() }?.let { tried ->
                            "（此前通道未生效：${tried.joinToString(" → ") { it.label }}）"
                        }.orEmpty()
                        val base = (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                            "已向后台虚拟屏输入文本（${text.length} 个字符）" + via + retried +
                            "\n回读验证：${TextInputFlow.verificationNote(outcome)}" +
                            if (cap != null) "\n当前抓取输入框：${manager.inputSummaryForModel(id, cap)}" else ""
                        // 输入文字通常只改输入框内容、不改变整页结构（界面树摘要几乎不变）：回读验证已如实报告是否生效，
                        // 这里不能再把它算进「动作后界面无变化」的卡住计数——否则连打两段文字就触发自动重置，三段就自动重启把应用杀掉。
                        // （动作后检查仍照常执行：刷新坐标凭据、取最新界面/画面，只是 trackStuck=false 不计卡住。）
                        checkedResult(base, runAfterCheck(id, trackStuck = false))
                    } else errorResult(TextInputFlow.failureMessage(outcome))
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "delete" -> {
                val count = (params.intArg("count") ?: 1).coerceIn(1, 300)
                val clearAll = params.boolArg("clear_all") == true
                try {
                    val id = effectiveDisplayId
                    val outcome = manager.deleteText(id, count = count, clearAll = clearAll)
                    if (outcome.ok) {
                        runCatching { activateVirtual("delete", id) }
                        val cap = manager.capturedInput(id)
                        val via = outcome.via?.let { "，通道：${it.label}" }.orEmpty()
                        val retried = outcome.attempted.drop(1).takeIf { it.isNotEmpty() }?.let { tried ->
                            "（此前通道未生效：${tried.joinToString(" → ") { it.label }}）"
                        }.orEmpty()
                        val base = (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                            (if (clearAll) "已清空虚拟屏当前输入框的文字" else "已删除虚拟屏当前输入框末尾 $count 个字符") +
                            via + retried +
                            "\n回读验证：${TextInputFlow.deleteVerificationNote(outcome)}" +
                            if (cap != null) "\n当前抓取输入框：${manager.inputSummaryForModel(id, cap)}" else ""
                        // 同 text：删字符只改输入框内容，界面树通常不变；是否真的删掉了由回读验证说明，不算卡住次数。
                        checkedResult(base, runAfterCheck(id, trackStuck = false))
                    } else {
                        errorResult(TextInputFlow.deleteFailureMessage(outcome))
                    }
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "capture_input" -> {
                try {
                    val id = effectiveDisplayId
                    val tapX = params.doubleArg("x")?.toFloat()
                    val tapY = params.doubleArg("y")?.toFloat()
                    // x/y 是给模型的读屏图像素坐标（与最近一次附图同尺寸）；内部换算回源屏像素再匹配输入框。
                    val cap = manager.captureInputFieldForModel(id, tapX, tapY)
                    if (cap == null) {
                        errorResult(
                            "未抓到输入框：当前页面可能没有可编辑输入框，或输入框未暴露给无障碍节点（自绘/游戏/部分 WebView）。" +
                                "可先 display(action=\"ui\") 找带 [可输入] 标记的节点，tap 它聚焦后再 capture_input 重试（可选 x/y 传与最近附图同尺寸的像素坐标）；" +
                                "仍抓不到时只能请用户在虚拟屏页手动点「接管」自行输入。",
                        )
                    } else {
                        runCatching { activateVirtual("capture_input", id) }
                        val placeholderNote = if (cap.text.isEmpty() && cap.hint.isNotBlank()) {
                            "\n提示「${cap.hint.take(40)}」只是占位提示（placeholder），不是已输入内容；直接 text 输入即可，不要尝试删除它。"
                        } else {
                            ""
                        }
                        okResult(
                            (if (autoRecallNote.isNotEmpty()) autoRecallNote + "\n" else "") +
                                "已抓取输入框：${manager.inputSummaryForModel(id, cap)}\n" +
                                "后续可直接 text 追加输入，或 delete(count/clear_all) 删除内容；输入与删除都会回读输入框文字验证。" +
                                placeholderNote,
                        )
                    }
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "sequence" -> {
                val stepsEl = (params as? JsonObject)?.get("steps")
                val rawSteps = if (stepsEl is JsonArray) stepsEl.toString() else params.stringArg("steps")
                runSequence(rawSteps, effectiveDisplayId, autoRecallNote)
            }

            "list" -> {
                try {
                    val moves = runCatching { manager.detectExternalMoves() }.getOrDefault(emptyList())
                    val items = manager.list()
                    val max = manager.seatMax()
                    val presented = manager.presentedFlow.value
                    val mainUseId = manager.mainUseFlow.value
                    if (items.isEmpty() && presented.isEmpty()) {
                        okResult("当前没有打开的后台虚拟屏（座位 ${items.size}/$max）")
                    } else {
                        val sb = StringBuilder("后台虚拟屏（座位 ${items.size}/$max）：")
                        if (items.isEmpty()) sb.append("\n- 无")
                        items.forEach {
                            val mainUse = if (it.id == mainUseId) "（主屏全屏显示中）" else ""
                            val h = runCatching { manager.health(it.id) }.getOrNull()
                            val status = when {
                                h == null -> ""
                                !h.hostAlive -> " 状态=异常（后台服务已退出，可用 action=restart 重启）"
                                h.restartExhausted -> " 状态=不可用（自动重启无效，改用 foreground(action=\"open_app\", package=\"${it.packageName}\")）"
                                h.shellScreen -> " 状态=异常（空壳屏，无界面内容/画面；可 action=restart 一次，仍无效改用 foreground）"
                                h.frameMissing -> " 状态=异常（长时间没有画面，可用 action=restart 重启）"
                                h.accessibilityBlind -> " 状态=异常（界面树看不到窗口，可用 action=restart 重启）"
                                else -> " 状态=正常"
                            }
                            sb.append("\n- ${it.id} displayId=${it.displayId} ${it.width}x${it.height}（${it.orientation.labelZh}） 应用=${it.packageName} userId=${it.userId}$mainUse$status")
                        }
                        if (presented.isNotEmpty()) {
                            sb.append("\n已移交主屏（可 display(action=\"recall\") 收回虚拟屏）：")
                            presented.forEach { sb.append("\n- ${it.packageName} userId=${it.userId}") }
                        }
                        if (moves.isNotEmpty()) sb.append("\n检测到状态变化：").append(moves.joinToString("；"))
                        okResult(sb.toString())
                    }
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "restart" -> {
                try {
                    val wantedPkg = params.stringArg("package")?.trim()?.takeIf { it.isNotEmpty() }
                    val byPkg = wantedPkg?.let { pkg -> manager.list().firstOrNull { it.packageName == pkg } }
                    val presentedByPkg = wantedPkg != null && manager.presentedFlow.value.any { it.packageName == wantedPkg }
                    if (wantedPkg != null && byPkg == null && !presentedByPkg) {
                        return@tool errorResult("没有找到应用 $wantedPkg 对应的虚拟屏；可先 display(action=\"list\") 查看当前虚拟屏和 display_id，不要猜测。")
                    }
                    val targetId: String? = if (wantedPkg != null) {
                        byPkg?.id
                    } else {
                        params.stringArg("display_id")?.trim()?.takeIf { it.isNotEmpty() } ?: manager.current()?.id
                    }
                    if (wantedPkg == null && targetId == null) {
                        return@tool errorResult("当前没有可重启的虚拟屏；先用 display(action=\"list\") 查看状态，不要猜测。")
                    }
                    val fresh = if (targetId == null && wantedPkg != null) {
                        // 已移交主屏（虚拟屏已释放）：按包名重新收回一块虚拟屏；原会话空闲时直接抢 owner，运行中才拒绝。
                        val recOwner = manager.presentedOwner(wantedPkg)
                        if (!ownerConvId.isNullOrBlank() && recOwner != null && recOwner != ownerConvId &&
                            ConversationRunState.isRunning(recOwner)
                        ) {
                            return@tool failure(
                                DisplayException(
                                    "OWNER_MISMATCH",
                                    "已移交主屏的 $wantedPkg 属于仍在运行的会话，当前会话不能重启/收回；等原任务结束后会自动转交。",
                                ),
                            )
                        }
                        manager.recallToDisplay(wantedPkg, ownerConvId)
                    } else {
                        manager.checkOwner(targetId, ownerConvId)
                        manager.restart(targetId)
                    }
                    runCatching { activateVirtual("restart", fresh.id) }
                    // 模型手动重启：清掉该应用的「自动重启无效」熔断计数，后续再异常时允许重新自动重启。
                    runCatching { manager.noteManualRestart(fresh.packageName) }
                    val firstUi = runCatching { manager.dumpUi(fresh.id) }.getOrNull()
                    val firstDump = firstUi?.dump?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }
                    // 重启后仍是空壳屏：明确告知别继续重启/盲点，直接走 foreground 兜底。
                    val shellFirst = firstDump != null && isEmptyShellTree(firstDump.windowCount, firstDump.text)
                    // 先补图（会记录读屏图坐标空间），再拼界面树块：保证附带的树与图同一坐标系。
                    val autoShot = autoVision(fresh.id)
                    val shellTreeHasFrame = if (shellFirst && autoShot == null) hasValidFrame(fresh.id) else false
                    val treeBlock = if (firstDump != null && !shellFirst) {
                        runCatching { manager.recordUiObservation(fresh.id, firstDump) }
                        runCatching { manager.noteTreeShown(fresh.id, fnv1a64(firstDump.text)) }
                        formatPostActionTree(
                            displayId = fresh.id,
                            packageName = fresh.packageName,
                            width = fresh.display.modelImageWidth,
                            height = fresh.display.modelImageHeight,
                            windowCount = firstDump.windowCount,
                            treeText = manager.treeForModel(fresh.id, firstDump.text),
                            title = "[重启后界面树] 虚拟屏已重启，以下是当前界面树（与 display(action=\"ui\") 同格式，可据此直接操作）：",
                        ).takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    val outText = buildString {
                        append("已重启虚拟屏 ${fresh.packageName}：${fresh.id}（displayId=${fresh.display.displayId}，${fresh.display.width}x${fresh.display.height}）。")
                        if (targetId != null) {
                            append("\n旧 display_id=$targetId 已失效，旧坐标作废；后续用 ${fresh.id}（或省略，默认最近使用的虚拟屏）。")
                        } else {
                            append("\n后续用 ${fresh.id}（或省略，默认最近使用的虚拟屏）。")
                        }
                        if (shellFirst && firstDump != null) {
                            if (autoShot != null) {
                                append("\n${ScreenOperationPrompts.EMPTY_TREE_NOTE}")
                            } else if (shellTreeHasFrame) {
                                append("\n").append(formatShellTreeWithFrameNotice(
                                    fresh.packageName,
                                    fresh.id,
                                    routeHint = shellTreeRouteHint(firstDump.text),
                                    visionModel = VisionCapability.currentModelSeesImages,
                                ))
                            } else {
                                append("\n⚠️ ").append(formatShellScreenFallback(fresh.packageName, fresh.id, afterRestart = true, routeHint = shellTreeRouteHint(firstDump.text), visionModel = VisionCapability.currentModelSeesImages))
                            }
                        } else if (treeBlock != null) {
                            append("\n").append(treeBlock)
                        } else {
                            append("\n可调用 display(action=\"ui\") 或 screenshot 观察最新界面后再操作。")
                        }
                        if (autoShot != null) {
                            append("\n").append(visionAttachNote())
                        }
                    }
                    if (autoShot != null) okResultWithImage(outText, autoShot.jpegBase64, "image/jpeg") else okResult(outText)
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "rotate" -> {
                try {
                    val raw = params.stringArg("orientation")?.trim().orEmpty()
                    val target = if (raw.isEmpty()) null else {
                        VirtualDisplayOrientation.parse(raw)
                            ?: return@tool errorResult("orientation 只能是 \"landscape\"（横屏）或 \"portrait\"（竖屏），收到：$raw")
                    }
                    val session = manager.setOrientation(effectiveDisplayId, target)
                    runCatching { activateVirtual("rotate", session.id) }
                    val dirLabel = VirtualDisplayOrientation.of(session.display.width, session.display.height).labelZh
                    // 换尺寸后应用要重新布局/重建 Activity：稍等片刻再读首屏树，拿到的是新方向下的稳定界面。
                    delay(300L)
                    val firstUi = runCatching { manager.dumpUi(session.id) }.getOrNull()
                    val firstDump = firstUi?.dump?.takeIf { it.windowCount > 0 && it.text.isNotBlank() }
                    val shellFirst = firstDump != null && isEmptyShellTree(firstDump.windowCount, firstDump.text)
                    // 先补图（会记录读屏图坐标空间），再拼界面树块：保证附带的树与图同一坐标系。
                    val autoShot = autoVision(session.id)
                    val shellTreeHasFrame = if (shellFirst && autoShot == null) hasValidFrame(session.id) else false
                    val treeBlock = if (firstDump != null && !shellFirst) {
                        runCatching { manager.recordUiObservation(session.id, firstDump) }
                        runCatching { manager.noteTreeShown(session.id, fnv1a64(firstDump.text)) }
                        formatPostActionTree(
                            displayId = session.id,
                            packageName = session.packageName,
                            width = session.display.modelImageWidth,
                            height = session.display.modelImageHeight,
                            windowCount = firstDump.windowCount,
                            treeText = manager.treeForModel(session.id, firstDump.text),
                            title = "[切换${dirLabel}后界面树] 虚拟屏已切换为${dirLabel}，以下是当前界面树（与 display(action=\"ui\") 同格式，可据此直接操作）：",
                        ).takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    val outText = buildString {
                        if (autoRecallNote.isNotEmpty()) append(autoRecallNote).append("\n")
                        append("已把虚拟屏 ${session.packageName} 切换为${dirLabel}：${session.id}（displayId=${session.display.displayId}，画面 ${session.display.width}x${session.display.height}）。")
                        append("应用未重启，任务与页面状态保留。\n旧界面树、旧坐标和旧截图都作废；后续用 ${session.id}（或省略，默认最近使用的虚拟屏）。")
                        if (shellFirst && firstDump != null) {
                            if (autoShot != null) {
                                append("\n${ScreenOperationPrompts.EMPTY_TREE_NOTE}")
                            } else if (shellTreeHasFrame) {
                                append("\n").append(formatShellTreeWithFrameNotice(
                                    session.packageName,
                                    session.id,
                                    routeHint = shellTreeRouteHint(firstDump.text),
                                    visionModel = VisionCapability.currentModelSeesImages,
                                ))
                            } else {
                                append("\n⚠️ ").append(formatShellScreenFallback(session.packageName, session.id, routeHint = shellTreeRouteHint(firstDump.text), visionModel = VisionCapability.currentModelSeesImages))
                            }
                        } else if (treeBlock != null) {
                            append("\n").append(treeBlock)
                        } else {
                            append("\n可调用 display(action=\"ui\") 或 screenshot 观察最新界面后再操作。")
                        }
                        if (autoShot != null) {
                            append("\n").append(visionAttachNote())
                        }
                    }
                    if (autoShot != null) okResultWithImage(outText, autoShot.jpegBase64, "image/jpeg") else okResult(outText)
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "present" -> errorResult(
                "display 的 present（把虚拟屏拉到前台 / 进入接管界面）已禁用：接管只能由用户在虚拟屏页手动点击「接管」进入，模型不能主动把虚拟屏拉到前台或替用户接管。" +
                    "如果用户要求把应用呈现到真实前台，请改用 foreground(action=\"open_app\", package=应用名或包名)；否则继续用 display 在后台虚拟屏操作。",
            )

            "tomain" -> errorResult(
                "display 没有「把应用拉到真实前台」这个动作；另外 present（接管界面）只能由用户在虚拟屏页手动点「接管」进入，模型不能调用。" +
                    "用户说「调到前台/切到前台/呈现到前台」时请改用 foreground(action=\"open_app\", package=应用名或包名)，把应用真正呈现到主屏前台后再继续操作。",
            )

            "recall" -> {
                runCatching { VirtualDisplayOverlayBus.dismiss() }
                try {
                    val mainUseBefore = manager.mainUseFlow.value
                    val recallPkg = params.stringArg("package")
                    // 已移交主屏的记录归属其它会话时：原会话已空闲就直接抢 owner 收回，仍在运行才拒绝。
                    val recOwner = manager.presentedOwner(recallPkg)
                    if (ownerConvId != null && recOwner != null && recOwner != ownerConvId && mainUseBefore == null &&
                        ConversationRunState.isRunning(recOwner)
                    ) {
                        return@tool errorResult(
                            "已移交主屏的 ${recallPkg?.trim().orEmpty()} 属于仍在运行的会话，当前会话不能收回；" +
                                "等原任务结束后会自动转交，或让原会话收回。",
                        )
                    }
                    val session = manager.recallToDisplay(recallPkg, ownerConvId)
                    val wasMainUse = mainUseBefore != null && mainUseBefore == session.id
                    okResult(
                        if (wasMainUse) {
                            "已结束 ${session.packageName} 的主屏全屏接管，应用仍在原虚拟屏 ${session.id}（displayId=${session.display.displayId}）上运行、未重启；" +
                                "可继续用 display(action=\"ui\"/\"tap\") 等操作，或点虚拟屏槽位查看。"
                        } else {
                            "已把 ${session.packageName} 收回后台虚拟屏 ${session.id}（displayId=${session.display.displayId}）。" +
                                (if (session.restoredFromMain) "原主屏任务已整体迁入，页面状态保留。"
                                else "主屏原任务不存在，应用已重新拉起（页面状态已重置，旧界面树/旧坐标作废）。") +
                                "可继续用 display(action=\"ui\"/\"tap\") 等操作，或点虚拟屏槽位查看。" +
                                session.reclaimedFromPackage?.let { old -> "\n槽位已满，已自动接管一块空闲虚拟屏（原应用 $old 已关闭并腾出槽位）。" }.orEmpty()
                        },
                    )
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            "close" -> {
                runCatching { VirtualDisplayOverlayBus.dismiss() }
                try {
                    okResult(manager.close(params.stringArg("display_id")))
                } catch (t: Throwable) {
                    failure(t)
                }
            }

            else -> errorResult(
                "不支持的 action=\"$action\"：可用 open_app / screenshot / ui / tap / double_tap / long_press / swipe / text / delete / key / sequence / restart / rotate / list / recall / close / help（present 接管只能由用户手动进入）",
            )
        }
    }

    /** 兼容旧工具名与常见写法：display_open_app → open_app，tap_screen → tap。 */
    private fun normalizeAction(raw: String?): String {
        // 模型偶尔会把工具协议残片（如 tap<param_value><arg_key>x</arg_key>…）漏进 action：只取第一个 '<' 之前的动作名。
        val cleaned = raw?.trim()?.substringBefore('<')?.lowercase().orEmpty()
            .removePrefix("display_")
            .replace("_", "")
            .replace("-", "")
        return when (cleaned) {
            "openapp", "open" -> "open_app"
            "screenshot", "screencap", "shot" -> "screenshot"
            "ui", "tree", "uitree" -> "ui"
            "tap", "click" -> "tap"
            "doubletap", "doubleclick", "taptwice", "tap2", "twotaps", "双击" -> "double_tap"
            "longpress", "press", "hold", "presslong", "longclick", "长按" -> "long_press"
            "swipe", "swipescreen" -> "swipe"
            "key", "keyevent" -> "key"
            "text", "input", "type" -> "text"
            "delete", "deltext", "erase", "backspace", "remove", "删除" -> "delete"
            "list", "ls" -> "list"
            "restart", "reopen", "reboot", "重启", "重置" -> "restart"
            "rotate", "rotation", "orientation", "setorientation", "flip", "landscape", "portrait", "横屏", "竖屏", "旋转", "切换横屏", "切换竖屏" -> "rotate"
            "present" -> "present"
            "tomain", "tofront", "foreground" -> "tomain"
            "recall" -> "recall"
            "sequence", "steps", "batch", "macro", "multi", "runsteps", "连续执行", "批量", "多步" -> "sequence"
            "close", "release" -> "close"
            "help", "manual", "doc", "docs", "帮助", "说明" -> "help"
            else -> cleaned
        }
    }
}
