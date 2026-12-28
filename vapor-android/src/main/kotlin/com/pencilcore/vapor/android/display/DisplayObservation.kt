// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import com.pencilcore.vapor.android.DeviceLogic
import com.pencilcore.vapor.android.DisplayEditableField
import com.pencilcore.vapor.android.DisplayTreeDump

/**
 * 界面观察快照与动作后本地检查（借鉴 DeskDive 的 observation + OS 验证思路）：
 * 每次 ui / screenshot / 动作后记录一份「当时看到的状态」；动作执行完在本地对比前后状态，
 * 直接把「是否变化、变成了什么」告诉模型，省掉模型为了确认效果再单独调一次 ui / screenshot 的整轮往返。
 * 本文件只放纯逻辑，方便单测。
 */
data class DisplaySnapshot(
    /** "ui" | "screenshot"：这份观察是模型通过哪种方式看到的（决定动作后要不要附带新画面）。 */
    val source: String,
    val packageName: String,
    /** 窗口行摘要（窗口 id/type/pkg/title，不含坐标），用来判断窗口/页面是否切换。 */
    val windowSignature: String,
    val windowCount: Int,
    /** 界面树全文哈希；0 表示这次观察没拿到界面树（无障碍不可用）。 */
    val treeDigest: Long,
    val treeText: String,
    /** 输入框（viewId/文字/提示/焦点）摘要，不含坐标。 */
    val editableText: String,
    /** 画面缩略哈希；0 表示没拿到画面。 */
    val pixelDigest: Long,
) {
    /**
     * 相比 [before] 的变化拆分：界面树/窗口/输入框属于结构变化，画面摘要属于视觉变化。
     * 两者必须分开看：自绘控件、Canvas、WebView 选中高亮只改画面不改树；
     * 反过来时钟/动画只改画面也不能被说成“界面树也变了”。
     */
    fun deltaFrom(before: DisplaySnapshot): ChangeDelta {
        val pkgChanged = before.packageName.isNotEmpty() && packageName.isNotEmpty() &&
            before.packageName != packageName
        val windowChanged = before.windowSignature != windowSignature
        val editableChanged = before.editableText != editableText
        val treeChanged = before.treeDigest != treeDigest
        val frameChanged = before.pixelDigest != 0L && pixelDigest != 0L &&
            before.pixelDigest != pixelDigest
        return ChangeDelta(
            packageChanged = pkgChanged,
            windowChanged = windowChanged,
            editableChanged = editableChanged,
            treeChanged = treeChanged,
            frameChanged = frameChanged,
            windowAdded = windowCount > before.windowCount,
        )
    }

    /**
     * 相比 [before] 是否发生了可见变化：结构变化或画面变化任一成立。
     * 画面变化只在两侧都有画面摘要时参与判断；树无变化但画面变了仍算变化（避免把自绘/选中态当成卡住）。
     */
    fun changedFrom(before: DisplaySnapshot): Boolean = deltaFrom(before).anyChanged
}

/** 一次动作前后的变化拆分（结构通道 + 画面通道）。 */
data class ChangeDelta(
    val packageChanged: Boolean,
    val windowChanged: Boolean,
    val editableChanged: Boolean,
    val treeChanged: Boolean,
    val frameChanged: Boolean,
    val windowAdded: Boolean = false,
) {
    /** 界面树 / 窗口 / 输入框 / 前台包名的变化：能直接从树里读出来的结构变化。 */
    val structuralChanged: Boolean
        get() = packageChanged || windowChanged || editableChanged || treeChanged

    /** 页面级切换（换应用、换窗口或新弹窗）：增量树基线必须作废。 */
    val pageSwitched: Boolean
        get() = packageChanged || windowChanged || windowAdded

    val anyChanged: Boolean get() = structuralChanged || frameChanged
}

/** 动作后本地检查结论：changed=null 表示无法判断（没有基线等）。 */
data class ActionCheckResult(
    val changed: Boolean?,
    val text: String,
    val attachJpegBase64: String? = null,
    val attachBytes: Int = 0,
    /** 动作后已变化时附带的「最新界面树」全文（与 display(action="ui") 同格式）；没有则为 null。 */
    val attachUiTree: String? = null,
    /** 动作后界面出现了风险控制提示：调用方（如 sequence）必须立即中止并交还用户。 */
    val riskControl: Boolean = false,
    /** 动作后的界面树原文（未加标题、未截断），供 sequence 做 expect 校验；没读到则为空串。 */
    val rawTreeText: String = "",
    /** 卡住自动重启后替换成功的新 display_id（没发生自动重启则为 null）；sequence 据此立即中止并让模型改用新 id。 */
    val replacedDisplayId: String? = null,
    /** 动作后是否已等到页面稳定（连续两次观察一致且无加载中标记）。false 表示过渡中/仍在加载，当前树可能不完整。 */
    val settled: Boolean = true,
    /** 本次动作是否发生了页面级切换（换应用/换窗口/出现新窗口/弹窗）。 */
    val pageSwitched: Boolean = false,
    /** true = 仅画面变化、界面树无变化（自绘控件/选中态/动画），不能只凭界面树判断。 */
    val visualOnly: Boolean = false,
)

/** 动作后附带界面树的最大字符数：与 display(action="ui") 的输出上限保持一致，避免一屏内容失控。 */
const val ACTION_TREE_MAX_CHARS = 12_000

/**
 * 把动作后的最新界面树拼成给模型看的自包含文本块（标题 + 图例 + 树）。
 * 由 [VirtualDisplayManager.afterAction] 在本地检测到界面变化后填入 [ActionCheckResult.attachUiTree]，
 * 模型据此直接进行下一步，省掉再单独调一次 display(action="ui") 的整轮往返。
 */
fun formatPostActionTree(
    displayId: String,
    packageName: String,
    width: Int,
    height: Int,
    windowCount: Int,
    treeText: String,
    title: String = "[动作后界面树] 界面已变化，以下是动作后的最新界面树（与 display(action=\"ui\") 同格式，可据此直接决定下一步）：",
): String {
    val body = treeText.trim()
    if (body.isEmpty()) return ""
    val head = "$title\n" +
        "$displayId（$packageName）界面树：\n" +
        "每行=缩进「文字」#id[标记]<类型>(x,y)提示「输入框提示」；(x,y) 是 ${width}x${height} 像素坐标（原点左上角，有附图时与所附截图同尺寸，可直接照抄给 tap/swipe）；" +
        "方括号里是控件能力/状态，直接写完整中文：[可点击]、[可长按]、[可输入]、[可滚动]、[已勾选]、[未勾选]、[已选中]、[已聚焦]、[禁用]；多个用竖线分隔，例如 [可点击|可输入]。" +
        "<类型>仅无文字时给出。坐标凭据已签发（3 分钟内、一次坐标动作内有效）。\n"
    val full = head + body
    return if (full.length <= ACTION_TREE_MAX_CHARS) full else DeviceLogic.truncate(full, ACTION_TREE_MAX_CHARS)
}

/** 加速模式·动作后增量界面树的最大字符数：只列变化行，比全量树更短，给下一步留更多上下文预算。 */
const val ACTION_TREE_DELTA_MAX_CHARS = 4_000

/**
 * 加速模式·动作后界面树的增量版本（借鉴 DeskDive 的 frame coalescing / ROI 差分思路）：
 * 对比动作前后的界面树全文，只列出新增或变化的行，并给每段变化补一行父级上下文；
 * 未列出的行与上次界面树完全相同（坐标、编号都可直接沿用）。
 * 变化过大（超过 65% 或 120 行）、没有基线、完全无变化时返回 null，由调用方回退全量 [formatPostActionTree]。
 */
fun formatPostActionTreeDelta(
    displayId: String,
    packageName: String,
    width: Int,
    height: Int,
    windowCount: Int,
    beforeTreeText: String,
    afterTreeText: String,
    title: String = "[动作后界面树·增量] 相对上次只列新增/变化行，其余与上次界面树完全相同（行格式同上）：",
): String? {
    val before = beforeTreeText.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
    val after = afterTreeText.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
    if (before.isEmpty() || after.isEmpty()) return null
    // 顺序对齐的 LCS 差分：重复行（多个同结构容器/列表项）按出现顺序配对，
    // 不再用无序多重集把重复行整批当成新增变化重复输出。
    val n = before.size
    val m = after.size
    val lcs = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            lcs[i][j] = if (before[i] == after[j]) {
                lcs[i + 1][j + 1] + 1
            } else {
                maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
    }
    val matchedBefore = BooleanArray(n)
    val matchedAfter = BooleanArray(m)
    var bi = 0
    var ai = 0
    while (bi < n && ai < m) {
        when {
            before[bi] == after[ai] -> {
                matchedBefore[bi] = true
                matchedAfter[ai] = true
                bi++
                ai++
            }
            lcs[bi + 1][ai] >= lcs[bi][ai + 1] -> bi++
            else -> ai++
        }
    }
    val changed = BooleanArray(m) { !matchedAfter[it] }
    val changedCount = changed.count { it }
    if (changedCount == 0) return null
    if (changedCount > 120 || changedCount.toDouble() / after.size > 0.65) return null
    val removedLines = ArrayList<String>()
    for (i in 0 until n) if (!matchedBefore[i]) removedLines += before[i]

    fun indentOf(line: String): Int = line.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }

    // 变化行 + 最近的父级上下文（一行缩进更浅的未变行），让模型仍能看出变化节点挂在哪个容器下。
    val body = StringBuilder()
    val included = BooleanArray(m)
    for (i in 0 until m) {
        if (!changed[i]) continue
        if (i > 0 && !changed[i - 1] && !included[i - 1]) {
            val depth = indentOf(after[i])
            var p = i - 1
            while (p >= 0) {
                if (indentOf(after[p]) < depth) {
                    if (!included[p]) {
                        included[p] = true
                        body.append(after[p].trimEnd()).append('\n')
                    }
                    break
                }
                p--
            }
        }
        included[i] = true
        body.append(after[i].trimEnd()).append('\n')
    }
    val removedNote = if (removedLines.isEmpty()) {
        ""
    } else {
        val distinctRemoved = removedLines.distinct()
        val dupNote = if (distinctRemoved.size < removedLines.size) "（重复行已合并）" else ""
        "\n（另有 ${removedLines.size} 行消失：" +
            distinctRemoved.take(3).joinToString("；") { it.trim().take(60) } + dupNote + "）"
    }
    val head = "$title\n" +
        "$displayId（$packageName）新增/变化 $changedCount 行；(x,y) 是 ${width}x${height} 像素坐标（与附图同尺寸，原点左上角），未列出的行与上次界面树完全相同，坐标可直接沿用（凭据已续期）。\n"
    val full = head + body.toString().trimEnd() + removedNote
    return if (full.length <= ACTION_TREE_DELTA_MAX_CHARS) full else DeviceLogic.truncate(full, ACTION_TREE_DELTA_MAX_CHARS)
}

/** 连续「动作后界面未变化」达到该次数时，提醒模型可能卡住/加载中/点击无效。 */
const val UNCHANGED_STALL_STREAK = 3

/**
 * 动作后界面未变化的提示：直接告诉模型沿用上次界面树（坐标不变、凭据已续期），
 * 不再建议它再调一次 display(ui) 去确认——那只会把同一棵界面树全文再发一遍。
 */
fun formatUnchangedActionHint(unchangedStreak: Int, imageAttached: Boolean): String {
    val stall = if (unchangedStreak >= UNCHANGED_STALL_STREAK) {
        "界面已连续 $unchangedStreak 次观察到未变化，可能卡住、正在加载、点到了已选中项或非交互区域：换个目标或操作方式（例如换滑动起点、用 key 4 返回），仍无效就停止并如实告知用户。"
    } else {
        ""
    }
    val body = if (imageAttached) {
        "界面未变化，与上次给你的界面树完全一致（坐标可直接沿用，凭据已续期）。可能是已选中、非交互区域或页面仍在加载/动画；已重新附带界面树与当前画面（可能加载中/动画/自绘控件），结合画面判断下一步，画面也没变化就不要重复同一动作。"
    } else {
        "界面未变化，与上次给你的界面树完全一致（坐标可直接沿用，凭据已续期）。可能是已选中、非交互区域或页面仍在加载；不要为确认再调 display(action=\"ui\") 或 screenshot：再看也不会变。如果这个动作本应产生变化，请换目标或换操作方式（滑动的起点要落在内容区，不要放在底部导航栏或屏幕边缘），仍无变化就如实说明。"
    }
    return if (stall.isEmpty()) body else "$stall\n$body"
}

/** display(action="ui") 读到的界面树与模型上次看到的完全相同时的精简回包：不重复下发全文。 */
fun formatUnchangedUiTreeReply(displayId: String, packageName: String, unchangedStreak: Int = 0): String {
    val stall = if (unchangedStreak >= UNCHANGED_STALL_STREAK) {
        "界面已连续 $unchangedStreak 次观察到未变化，可能卡住、正在加载或点击无效，建议换个思路或如实告知用户。\n"
    } else {
        ""
    }
    return "${stall}[界面树未变化] $displayId（$packageName）当前界面树与上次给你的完全相同；" +
        "坐标沿用上次界面树（凭据已续期，3 分钟内有效），直接决定下一步即可，不要重复调 ui。"
}

/** 连续「动作后界面未变化」达到该次数：自动重置虚拟屏观察状态（清旧缓存、重新读屏并重发完整界面树/画面、重签坐标）。 */
const val STUCK_RESET_STREAK = 2

/**
 * 旧版「连续无变化就自动重启虚拟屏」的阈值。保留常量只为兼容旧文案/测试；
 * 普通无变化动作已不再升级到自动重启（重启会杀掉应用并丢失当前页面），只有观察失效（空壳屏/无有效帧）才允许走重启流程。
 */
const val STUCK_RESTART_STREAK = 3

/** 卡住后的自动恢复档位：连续无变化 2 次只重置观察状态；不再因普通无变化自动重启虚拟屏。 */
enum class StuckEscalation { NONE, RESET, RESTART }

/** 连续无变化次数 → 自动恢复档位（纯逻辑，便于单测）：普通无变化最多重置观察，永不自动重启。 */
fun stuckEscalationFor(unchangedStreak: Int): StuckEscalation =
    if (unchangedStreak >= STUCK_RESET_STREAK) StuckEscalation.RESET else StuckEscalation.NONE

/**
 * 卡住自动重置的说明：动作后界面连续 [STUCK_RESET_STREAK] 次没有任何变化时，运行时清空旧界面树缓存 / 读屏去重 / 重复动作记录，
 * 重新读取一屏并把完整界面树（及视觉模型的当前画面）重新发给模型。
 * 普通无变化不会自动重启虚拟屏；只有空壳屏/无有效帧这类“观察失效”才允许走重启流程。
 */
fun formatStuckResetNotice(
    displayId: String,
    packageName: String,
    streak: Int,
    treeAttached: Boolean,
    imageAttached: Boolean,
    autoRestartNext: Boolean = false,
): String = buildString {
    append("⚠️ [卡住自动重置] 连续 $streak 次动作后界面都没有出现任何变化，已重置虚拟屏 $displayId（$packageName）的观察状态：")
    append("清空旧界面树缓存、读屏去重与重复动作记录，并重新签发了坐标凭据（旧界面树与旧坐标作废）。")
    when {
        treeAttached && imageAttached -> append("下面已重新附上刚读取的完整界面树和当前画面，请只依据新内容重新判断下一步，不要沿用旧坐标。")
        treeAttached -> append("下面已重新附上刚读取的完整界面树，请只依据新界面树重新判断下一步，不要沿用旧坐标。")
        imageAttached -> append("下面已重新附上当前画面，请结合画面重新判断下一步（旧坐标不要再用）；也可调用 display(action=\"ui\") 重新读界面树。")
        else -> append("但这次没有读到新的界面树/画面（页面可能真的卡死或仍在加载）：可调用 display(action=\"ui\") 或 screenshot 再看一次。")
    }
    append(
        if (autoRestartNext) "如果下一次动作后界面仍然没有变化，将自动重启虚拟屏。"
        else "该情况不会自动重启虚拟屏（避免杀掉应用、丢失当前页面）；请结合新画面重新核对目标位置，不要重复相同动作。",
    )
}

/** 卡住自动重启成功的说明：旧 display_id / 旧界面树 / 旧坐标全部作废，新会话以返回的新 display_id 与界面树为准。 */
fun formatStuckRestartNotice(
    oldDisplayId: String,
    newDisplayId: String,
    newDisplayIdNum: Int,
    packageName: String,
    streak: Int,
    treeAttached: Boolean,
    imageAttached: Boolean,
): String = buildString {
    append("⚠️ [卡住自动重启] 虚拟屏连续 $streak 次动作后界面都没有出现任何变化，判定为卡住，已自动重启 $packageName：")
    append("旧 display_id=$oldDisplayId 已失效，新 display_id=$newDisplayId（displayId=$newDisplayIdNum）。旧界面树与旧坐标全部作废。")
    when {
        treeAttached && imageAttached -> append("下面已附带重启后的完整界面树和当前画面，请只依据它重新规划下一步，不要沿用旧坐标。")
        treeAttached -> append("下面已附带重启后的完整界面树，请只依据它重新规划下一步，不要沿用旧坐标。")
        imageAttached -> append("下面已附带重启后的当前画面，请结合画面重新判断，不要沿用旧坐标；也可调用 display(action=\"ui\") 读界面树。")
        else -> append("重启后暂时没读到界面树：可调用 display(action=\"ui\") 或 screenshot 观察最新界面（可省略 display_id，默认使用最新虚拟屏），不要猜测点击位置。")
    }
}

/** 卡住自动重启失败的说明：给出可执行指引，让模型不要盲点旧坐标。 */
fun formatStuckRestartFailedNotice(oldDisplayId: String, packageName: String, streak: Int, error: String): String =
    "⚠️ [卡住自动重启失败] 虚拟屏连续 $streak 次动作后界面都没有出现任何变化，判定为卡住，但自动重启 $packageName 失败：$error。" +
        "不要继续盲点或沿用旧坐标；可稍后调用 display(action=\"restart\", display_id=\"$oldDisplayId\") 重试，若仍失败请如实告知用户卡在哪里、界面上看到了什么。"

/**
 * 界面树正文行：去掉空行、窗口行（`窗口 ...`）、占位说明行（`（…）`）和主屏几何行（`screen=...`）。
 * 用来区分「有内容的界面」和「只剩窗口外壳的空壳屏」。
 */
fun treeBodyLines(treeText: String): List<String> {
    if (treeText.isBlank()) return emptyList()
    return treeText.lineSequence().map { it.trim() }.filter { line ->
        line.isNotEmpty() &&
            !line.startsWith("窗口 ") &&
            !line.startsWith("（") &&
            !line.startsWith("screen=")
    }.toList()
}

/**
 * 「空壳屏」判定：有窗口（windowCount > 0），但界面树正文一行内容节点都没有——只剩窗口行 / 占位说明。
 * 典型现场：虚拟屏上应用窗口还在，但应用没把界面渲染到这块屏（读屏只有一行 `窗口 #... pkg=...`，截图全黑 / NO_FRAME）。
 * 只要有一个真实内容节点就不算空壳。
 */
fun isEmptyShellTree(windowCount: Int, treeText: String): Boolean =
    windowCount > 0 && treeBodyLines(treeText).isEmpty()

/**
 * 自动重启看护的空壳判据：空壳 + 探不到有效画面才需要重启（应用真的没在这块屏上渲染）。
 * 空壳但画面有效不算异常：像部分聊天应用这类不向无障碍暴露节点的应用，界面树永远是空壳，但画面完全正常、
 * 视觉模型照图就能操作；重启只会换掉 display_id、作废坐标凭据，把正在进行的任务打断。
 */
fun shellScreenNeedsRestart(treeIsShell: Boolean, hasValidFrame: Boolean): Boolean = treeIsShell && !hasValidFrame

/** 新建虚拟屏后等待应用首屏渲染的最长时间：避免把冷启动/深色启动页瞬间的「有窗口无节点」误判成空壳屏。 */
const val FIRST_RENDER_WAIT_MS = 8_000L

/** 这次读屏是否需要按「首屏还没画出来」继续等：只在会话刚建立的宽限窗口内，且树为空或只有窗口外壳时才等。 */
fun needsFirstRenderWait(windowCount: Int, treeText: String, sessionAgeMs: Long): Boolean =
    sessionAgeMs in 0 until FIRST_RENDER_WAIT_MS &&
        (windowCount <= 0 || isEmptyShellTree(windowCount, treeText))

/**
 * 界面树只有窗口行、但画面其实正常时的说明。
 * 不能复用 [formatShellScreenFallback]（那句说「无有效画面、去重启/前台」），否则不向无障碍暴露节点的应用
 * （如部分聊天应用/游戏/自绘页面）或非视觉模型等场景都会被误报成空壳屏并被劝去重启。
 */
/**
 * 自绘/无节点界面 + 文本模型（看不到图片）的统一提示：
 * 既没有节点也看不到画面，任何坐标都是盲猜；只能让用户切换支持视觉的模型或接管，不要 tap / 重启 / 改用 foreground
 * （这类应用在主屏前台同样不暴露节点，foreground 不是有效兜底）。
 */
fun formatVisionRequiredNotice(packageName: String, displayId: String = "", routeHint: String = ""): String {
    val where = if (displayId.isBlank()) packageName else "虚拟屏 $displayId（$packageName）"
    val clue = if (routeHint.isBlank()) "" else "（线索：$routeHint）"
    return "⚠️ ${where}的界面树没有可读内容节点$clue——这是自绘/不向无障碍暴露节点的界面（如部分聊天应用、游戏、WebView 外壳），或页面尚未渲染出内容；" +
        "当前模型看不到图片也读不到节点，无法可靠操作。不要 tap/swipe 盲猜坐标，不要重启虚拟屏，也不要改用 foreground 去主屏（这类应用在主屏同样没有节点）。" +
        "请切换到支持视觉（能看图）的模型后再操作，或让用户在虚拟屏页手动点「接管」。"
}

fun formatShellTreeWithFrameNotice(
    packageName: String,
    displayId: String,
    routeHint: String = "",
    visionModel: Boolean = true,
): String {
    val clue = if (routeHint.isBlank()) "" else "（线索：$routeHint）"
    return if (visionModel) {
        "虚拟屏 $displayId（$packageName）的界面树没有可读内容节点（只有窗口行），但画面正常$clue——这不是空壳屏，不要重启或改用 foreground。" +
            "本次未能附带画面（取帧失败）：可调用 display(action=\"screenshot\") 重新取画面，或稍后重试 display(action=\"ui\")。"
    } else {
        formatVisionRequiredNotice(packageName, displayId, routeHint)
    }
}

/** 自动重启是否已经「重启无效」到该熔断：同一应用自动重启后仍无有效画面（空壳/黑屏）达到该次数就停止自动重启。 */
const val AUTO_RESTART_INEFFECTIVE_LIMIT = 2

/** 自动重启熔断判定（纯逻辑，便于测试）：生效后不再自动重启，改为提示模型走 foreground 兜底。 */
fun autoRestartBreakerTripped(ineffectiveRestarts: Int): Boolean = ineffectiveRestarts >= AUTO_RESTART_INEFFECTIVE_LIMIT

/**
 * 空壳屏现场线索（短标签）：从界面树文本反推读屏走的是哪条路线，便于排查「为什么只有窗口行」。
 * - `rootInActiveWindow 兜底（窗口列表没列出该屏）`：系统窗口列表不认识这块虚拟屏，树来自 automation.rootInActiveWindow；
 * - `窗口在列表但 root=null`：窗口列表里有本屏窗口，但 window.root 读不到（只有占位行）；
 * - `有 root 但无可见/带字节点`：root 拿到了，但子树里没有「对用户可见且带文字/可交互」的节点。
 */
fun shellTreeRouteHint(treeText: String): String = when {
    treeText.contains("来自 getRootInActiveWindow") -> "rootInActiveWindow 兜底（窗口列表没列出该屏）"
    treeText.contains("（无法读取该窗口的根节点）") -> "窗口在列表但 root=null"
    else -> "有 root 但无可见/带字节点"
}

/**
 * 空壳屏兜底文案（短句）：[afterRestart]=false 先给一次 restart 机会；already restarted 仍空壳就别再重启，直接走 foreground 或告知用户。
 * [routeHint] 非空时附带一小段读屏路线线索（来自 [shellTreeRouteHint]）。
 */
fun formatShellScreenFallback(
    packageName: String,
    displayId: String,
    afterRestart: Boolean = false,
    routeHint: String = "",
    visionModel: Boolean = true,
): String {
    // 文本模型看不到图片：无论是空壳屏（无节点+无画面）还是尚未渲染，都只能建议切视觉模型/用户接管。
    if (!visionModel) return formatVisionRequiredNotice(packageName, displayId, routeHint)
    val clue = if (routeHint.isBlank()) "" else "（线索：$routeHint）"
    return if (afterRestart) {
        "虚拟屏 $displayId（$packageName）重启后仍是空壳屏（有窗口，无界面节点，无有效画面）$clue。别再重启、截图或盲点：改用 foreground(action=\"open_app\", package=\"$packageName\") 在主屏前台操作；主屏也不行就如实告知用户，该应用无法在虚拟屏使用。"
    } else {
        "虚拟屏 $displayId（$packageName）是空壳屏（有窗口，无界面节点，无有效画面）$clue。可先 display(action=\"restart\", display_id=\"$displayId\") 试一次；仍是空壳就别再重启或盲点，改用 foreground(action=\"open_app\", package=\"$packageName\") 在主屏前台操作，或如实告知用户虚拟屏不可用。"
    }
}

/** 自动重启熔断通知：重启多次仍无画面 → 停止自动重启，并告诉模型走 foreground 兜底。 */
fun formatAutoRestartExhaustedNotice(packageName: String, displayId: String, restarts: Int): String =
    "⚠️ [自动重启熔断] 虚拟屏 $displayId（$packageName）自动重启 $restarts 次仍无有效画面（空壳屏/黑屏），已停止重启。别再重启、截图或盲点：改用 foreground(action=\"open_app\", package=\"$packageName\") 在主屏前台操作，或如实告知用户虚拟屏不可用。"

data class ActionCheckOutcome(
    val changed: Boolean?,
    val summary: String,
    /** true = 仅画面变化、界面树无变化（自绘控件/选中态/动画）。 */
    val visualOnly: Boolean = false,
    /** true = 页面级切换（换应用/换窗口/出现新窗口）。 */
    val pageSwitched: Boolean = false,
)

/** FNV-1a 64 位哈希：界面树/画面缩略摘要用，比 String.hashCode 碰撞少。 */
fun fnv1a64(text: String): Long {
    var hash = 0xcbf29ce484222325uL
    for (ch in text) {
        hash = (hash xor ch.code.toULong()) * 0x100000001b3uL
    }
    return hash.toLong()
}

/** 输入框摘要：不含坐标（布局微小位移不算变化）；同一输入框文字/焦点/提示变化才算。 */
fun editableSignature(fields: List<DisplayEditableField>): String =
    fields.joinToString("|") { f ->
        "${f.viewId.orEmpty()}:${f.label.trim()}:${f.hint.trim()}:${if (f.focused) 1 else 0}"
    }

fun snapshotFromDump(
    dump: DisplayTreeDump,
    source: String,
    editableText: String,
    pixelDigest: Long,
): DisplaySnapshot = DisplaySnapshot(
    source = source,
    packageName = dump.activePackage,
    windowSignature = dump.windowSignature,
    windowCount = dump.windowCount,
    treeDigest = if (dump.text.isBlank()) 0L else fnv1a64(dump.text),
    treeText = if (dump.text.length <= MAX_TREE_TEXT_KEEP) dump.text else dump.text.take(MAX_TREE_TEXT_KEEP),
    editableText = editableText,
    pixelDigest = pixelDigest,
)

/** 从界面树文本里抽取每行的可见文字标签（「...」），跳过窗口行与占位行。 */
fun treeLabels(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val out = ArrayList<String>()
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("窗口 ") || line.startsWith("（")) continue
        val start = line.indexOf('「')
        if (start < 0) continue
        val end = line.indexOf('」', start + 1)
        if (end <= start + 1) continue
        val label = line.substring(start + 1, end).trim()
        if (label.isNotEmpty()) out += label
    }
    return out
}

/** 新界面树里新增的可见文字标签（去重），以及与旧树的差异说明素材。 */
fun addedLabels(beforeText: String, afterText: String): Pair<List<String>, Int> {
    val beforeSet = treeLabels(beforeText).toHashSet()
    val added = treeLabels(afterText).filter { it !in beforeSet }.distinct()
    return added to added.size
}

/**
 * 对比动作前后的快照，生成给模型看的一句中文结论。
 * [before] 为 null（模型没先读屏/截图就操作）时无法判断，返回 changed=null。
 */
fun evaluateAction(before: DisplaySnapshot?, after: DisplaySnapshot): ActionCheckOutcome {
    if (before == null) {
        return ActionCheckOutcome(null, "此前没有读屏/截图基线，无法本地对比前后变化；若确实需要可读一次 display(action=\"ui\") 确认")
    }
    val delta = after.deltaFrom(before)
    if (!delta.anyChanged) {
        val how = when {
            before.treeDigest != 0L && after.treeDigest != 0L && before.pixelDigest != 0L && after.pixelDigest != 0L ->
                "界面树与画面都没有变化"
            before.pixelDigest != 0L && after.pixelDigest != 0L -> "画面没有变化"
            before.treeDigest != 0L && after.treeDigest != 0L -> "界面树没有变化"
            else -> "没有可比较的变化"
        }
        return ActionCheckOutcome(false, "未检测到界面变化（$how）")
    }
    val parts = ArrayList<String>()
    if (delta.packageChanged) parts += "前台应用 ${shortPackage(before.packageName)} → ${shortPackage(after.packageName)}"
    if (!delta.packageChanged && delta.windowChanged) parts += "窗口/页面已切换"
    if (delta.windowAdded) parts += "出现新窗口/弹窗"
    if (delta.editableChanged) {
        val b = editablePreview(before)
        val a = editablePreview(after)
        parts += "输入框文字「$b」→「$a」"
    }
    if (delta.treeChanged && before.treeDigest != 0L && after.treeDigest != 0L) {
        val (labels, total) = addedLabels(before.treeText, after.treeText)
        if (labels.isNotEmpty()) {
            val sample = labels.take(3).joinToString("」「")
            parts += "界面新增「$sample」" + if (total > 3) "等 $total 处内容" else ""
        } else {
            parts += "界面内容有变化"
        }
    }
    val visualOnly = delta.frameChanged && !delta.structuralChanged
    if (visualOnly) {
        val summary = "界面有变化：画面有变化（界面树无变化，可能是自绘控件、选中态或页面动画）。请结合附图确认动作是否生效。"
        return ActionCheckOutcome(true, summary, visualOnly = true, pageSwitched = false)
    }
    if (parts.isEmpty()) {
        parts += if (delta.frameChanged) "画面发生变化" else "界面有变化"
    }
    return ActionCheckOutcome(true, "界面已变化：" + parts.joinToString("；"), pageSwitched = delta.pageSwitched)
}

private fun shortPackage(pkg: String): String = pkg.trim().take(48)

private fun editablePreview(snapshot: DisplaySnapshot): String {
    if (snapshot.editableText.isEmpty()) return "无"
    // editableText 形如 "viewId:label:hint:focused|..."，给模型看时只取 label 部分更直观。
    val labels = snapshot.editableText.split('|').mapNotNull { item ->
        val parts = item.split(':')
        if (parts.size >= 2) parts[1].trim().takeIf { it.isNotEmpty() } else null
    }.distinct()
    return (if (labels.isEmpty()) snapshot.editableText else labels.joinToString("/")).take(40)
}

private const val MAX_TREE_TEXT_KEEP = 24_000

/**
 * display(action="ui") 读取前的页面稳定短轮询策略：
 * 进入新页面（尤其 WebView 问题页）第一次读屏有时只拿到窗口外壳或「加载中」骨架，
 * 内容节点还没渲染出来；此时按 150ms 间隔最多重读 5 次，拿到完整界面并连续两次一致后再返回，
 * 避免模型为了等页面加载多调一轮 ui。已经完整的页面（绝大多数场景）直接返回，不加任何等待。
 */
object UiTreeStability {
    const val POLL_INTERVAL_MS = 150L
    const val MAX_POLLS = 8
    private const val MIN_INTERACTIVE_FOR_CONTENT = 1
    private const val SPARSE_LINE_THRESHOLD = 3
    private const val NON_INTERACTIVE_CONTENT_LINES = 8
    private val LOADING_HINTS = listOf(
        "正在加载", "加载中", "載入中", "處理中", "处理中", "提交中", "提交中…", "保存中", "儲存中",
        "刷新中", "请稍候", "請稍候", "页面加载中", "Loading…", "Loading...", "Please wait",
        "Submitting", "Saving", "Refreshing",
    )
    private val LOADING_ID_HINTS = listOf("progressbar", "loading_view", "#loading", "_loading", "spinner")
    private val INTERACTIVE_MARKERS = listOf("可点击", "可长按", "可输入", "可滚动", "已勾选", "未勾选")
    private val LEGACY_INTERACTIVE_MARKERS = listOf("[点]", "[输]", "[滚]", "[勾]", "[未]")

    private fun hasInteractiveMarker(line: String): Boolean =
        INTERACTIVE_MARKERS.any { line.contains(it) } || LEGACY_INTERACTIVE_MARKERS.any { line.contains(it) }

    private fun bodyLines(text: String): List<String> = treeBodyLines(text)

    /** 单行是否像在提示“处理中/加载中”：短标签命中词表，或节点 id/类型是进度条/loading。 */
    fun isTransientLoadingLine(raw: String): Boolean {
        val line = raw.trim()
        if (line.isEmpty()) return false
        val lower = line.lowercase()
        if (LOADING_ID_HINTS.any { lower.contains(it) }) return true
        val label = Regex("「([^」]+)」").find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val text = label.ifEmpty { line }
        return text.length <= 24 && LOADING_HINTS.any { text.contains(it, ignoreCase = true) }
    }

    /** 界面树里是否有加载中/处理中标记（不论树多长，出现就属于过渡态）。 */
    fun hasLoadingIndicator(dump: DisplayTreeDump): Boolean {
        if (dump.windowCount <= 0 || dump.text.isBlank()) return false
        return bodyLines(dump.text).any(::isTransientLoadingLine)
    }

    /** settle 判定用的“安静”标准：没有加载中/进度节点（空树/空壳不算加载中，靠连续一致来判定稳定）。 */
    fun isCalm(dump: DisplayTreeDump?): Boolean = dump == null || !hasLoadingIndicator(dump)

    /** 这次读屏是否像「页面还在加载 / 只读到外壳」，值得再等一小会儿重读。 */
    fun looksUnsettled(dump: DisplayTreeDump): Boolean {
        if (dump.windowCount <= 0 || dump.text.isBlank()) return true
        val body = bodyLines(dump.text)
        if (body.size < SPARSE_LINE_THRESHOLD) return true
        if (hasLoadingIndicator(dump)) return true
        val interactive = body.count { line -> hasInteractiveMarker(line) }
        if (interactive < MIN_INTERACTIVE_FOR_CONTENT && body.size < NON_INTERACTIVE_CONTENT_LINES) return true
        return false
    }

    /** 连续两次读到的界面完全一致，且内容已经不是骨架状态 → 页面稳定，可以停止轮询。 */
    fun isStablePair(previous: DisplayTreeDump, current: DisplayTreeDump): Boolean =
        previous.text == current.text &&
            previous.windowSignature == current.windowSignature &&
            previous.windowCount == current.windowCount &&
            previous.editableFields == current.editableFields &&
            !looksUnsettled(current)
}

/** 当前前台窗口的包名（取界面树里 active=true 的窗口行）。 */
private val DisplayTreeDump.activePackage: String
    get() = text.lineSequence()
        .firstOrNull { it.startsWith("窗口 ") && it.contains("active=true") }
        ?.let { Regex("pkg=(\\S+)").find(it)?.groupValues?.getOrNull(1) }
        ?.takeIf { it.isNotBlank() && it != "?" }
        .orEmpty()

/** 窗口行签名（窗口 id/类型/包名/标题），用于判断页面/窗口是否切换。 */
private val DisplayTreeDump.windowSignature: String
    get() = text.lineSequence().filter { it.startsWith("窗口 ") }.joinToString("\n")