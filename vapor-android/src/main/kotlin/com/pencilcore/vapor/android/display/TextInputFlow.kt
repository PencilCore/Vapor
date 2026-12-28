// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

/**
 * 虚拟屏文本注入的「回读验证 + 多通道兜底」纯逻辑（不依赖 Android，方便单测）。
 *
 * 背景：注入指令返回成功只代表事件发出去了，不代表真的写进了输入框。
 * 自定义控件 / Compose 输入框常把注入的按键、粘贴键静默丢弃（无障碍节点仍显示「可编辑、已聚焦」），
 * 所以 text 注入后必须回读无障碍界面树里输入框的文字核对；
 * 没写进去时按顺序换通道兜底：无障碍 ACTION_SET_TEXT → 剪贴板借用+粘贴键 → 界面自带的「粘贴」按钮。
 * 剪贴板是全系统共用的一份，能不碰就不碰：ACTION_SET_TEXT 不经过剪贴板，所以排在剪贴板之前；
 * 必须走剪贴板时由 host 侧快照用户原剪贴板、用完调 restore_clipboard 归还。
 */
enum class TextInputChannel(val label: String) {
    /** 按键事件：KeyCharacterMap 把文字转成逐字按键直接注入（host 默认链路）。 */
    KEY_EVENTS("按键事件"),

    /** 剪贴板 + 粘贴键（KEYCODE_PASTE）；借用前 host 侧快照用户原剪贴板，用完归还。 */
    CLIPBOARD("剪贴板粘贴键"),

    /** 点界面自带的「粘贴」按钮（先借用剪贴板写好文字再点它，用完归还）。 */
    PASTE_BUTTON("界面「粘贴」按钮"),

    /** 无障碍 ACTION_SET_TEXT 直接把文字写进焦点输入框。 */
    SET_TEXT("无障碍写入"),
}

/** 文本注入后回读界面树的验证结论。 */
enum class TextVerification {
    /** 输入框文字已包含注入的文本。 */
    CONTAINS,

    /** 输入框文字发生了变化，但不含原文（可能是密码掩码或被截断）。 */
    CHANGED,

    /** 输入框文字与注入前完全一样：注入被静默丢弃。 */
    UNCHANGED,

    /** 无法回读（无障碍未连接，或界面树里没抓到可编辑输入框）。 */
    UNKNOWN,
    ;

    /** 是否已写入（可以停止继续兜底）。 */
    val landed: Boolean get() = this == CONTAINS || this == CHANGED
}

/** 一次文本注入的结果。 */
data class TextInputOutcome(
    /** 是否成功写入：回读确认写入，或无法回读时注入动作本身成功。 */
    val ok: Boolean,
    val verification: TextVerification,
    /** 最终生效（或最后一次执行成功）的通道。 */
    val via: TextInputChannel? = null,
    /** 已尝试过的通道（按尝试顺序）。 */
    val attempted: List<TextInputChannel> = emptyList(),
)

/** 删除文字的通道（按键退格 → 无障碍写回裁剪后的文字）。 */
enum class TextDeleteChannel(val label: String) {
    /** 按键事件：MOVE_END 后逐字注入 KEYCODE_DEL（host 默认链路）。 */
    KEY_EVENTS("按键退格"),

    /** 无障碍 ACTION_SET_TEXT 把删好字符的文字整段写回输入框（清空时直接写空串）。 */
    SET_TEXT("无障碍写入"),
}

/** 删除后回读界面树的验证结论。 */
enum class TextDeleteVerification {
    /** 回读确认已按预期删除（清空，或精确少了 count 个字符）。 */
    DELETED,

    /** 输入框文字相比删除前变了，但没精确匹配预期（部分删除 / 掩码 / 截断），按已生效处理。 */
    CHANGED,

    /** 输入框文字与删除前完全一样：退格/写入被静默丢弃。 */
    UNCHANGED,

    /** 无法回读（无障碍未连接，或界面树里没抓到可编辑输入框）。 */
    UNKNOWN,
    ;

    val landed: Boolean get() = this == DELETED || this == CHANGED
}

/** 一次删除文字的结果。 */
data class TextDeleteOutcome(
    /** 是否成功删掉：回读确认已删，或无法回读时注入动作本身成功。 */
    val ok: Boolean,
    val verification: TextDeleteVerification,
    /** 最终生效（或最后一次执行成功）的通道。 */
    val via: TextDeleteChannel? = null,
    /** 已尝试过的通道（按尝试顺序）。 */
    val attempted: List<TextDeleteChannel> = emptyList(),
)

/** 一次实时键入的增量编辑：先从末尾删除 [deleteCount] 个字符，再键入 [insertText]。 */
data class TextEdit(
    val deleteCount: Int,
    val insertText: String,
) {
    val isEmpty: Boolean get() = deleteCount == 0 && insertText.isEmpty()
}

object TextInputFlow {
    /** 主通道之后的兜底顺序：无障碍写入 → 剪贴板借用（粘贴键） → 界面「粘贴」按钮。 */
    val FALLBACK_CHANNELS: List<TextInputChannel> = listOf(
        TextInputChannel.SET_TEXT,
        TextInputChannel.CLIPBOARD,
        TextInputChannel.PASTE_BUTTON,
    )

    /**
     * 输入框节点把占位提示（placeholder / hint）塞进了 text 或 contentDescription 时，识别出来：
     * 部分控件 / WebView / 自绘输入框在空字段上会把提示语当作节点文字上报。
     * 空输入框应该报告为空内容（提示仍保留在 hint 里），否则模型会把占位语当成已输入内容，
     * 删除时还可能把占位语裁剪后写回成真正的正文。
     */
    fun isPlaceholderOnly(text: String?, hint: String?): Boolean {
        val t = text?.trim().orEmpty()
        val h = hint?.trim().orEmpty()
        return t.isNotEmpty() && t == h
    }

    /** 抓取 / 回读用的真实内容：与 hint 完全相同的文字只是占位提示，按空内容处理。 */
    fun effectiveText(text: String?, hint: String?): String {
        val raw = text.orEmpty()
        return if (isPlaceholderOnly(raw, hint)) "" else raw
    }

    /**
     * 实时键入的增量同步：把本次已经键入到虚拟屏输入框里的 [applied] 变成最新目标 [desired]。
     * 只改公共前缀之后的部分：多出来的部分先退格删除，再把新增部分键入——
     * 连续输入、退格、粘贴替换、输入法候选上屏都归约成「删 N 个 + 键入一段」。
     * 按 code point 计数，代理对（emoji）算一个字符，与 [expectedAfterDelete] 一致。
     */
    fun diffEdit(applied: String, desired: String): TextEdit {
        var aIdx = 0
        var dIdx = 0
        while (aIdx < applied.length && dIdx < desired.length) {
            val aCp = applied.codePointAt(aIdx)
            val dCp = desired.codePointAt(dIdx)
            if (aCp != dCp) break
            aIdx += Character.charCount(aCp)
            dIdx += Character.charCount(dCp)
        }
        return TextEdit(
            deleteCount = applied.codePointCount(aIdx, applied.length),
            insertText = desired.substring(dIdx),
        )
    }

    /**
     * 按删除规则算出输入框应该剩下的文字：all=true 清空；否则按 code point 扣掉末尾 count 个字符。
     */
    fun expectedAfterDelete(current: String, count: Int, all: Boolean): String {
        if (all) return ""
        var end = current.length
        repeat(count.coerceIn(1, 300)) {
            if (end > 0) end = current.offsetByCodePoints(end, -1)
        }
        return current.substring(0, end)
    }

    /** 删除回读验证：文字与删除前相同 = UNCHANGED；精确变成预期结果 = DELETED；其它变化 = CHANGED；拿不到任一侧 = UNKNOWN。 */
    fun verifyDelete(before: String?, after: String?, count: Int, all: Boolean): TextDeleteVerification {
        if (before == null || after == null) return TextDeleteVerification.UNKNOWN
        if (after == before) return TextDeleteVerification.UNCHANGED
        if (after == expectedAfterDelete(before, count, all)) return TextDeleteVerification.DELETED
        return TextDeleteVerification.CHANGED
    }

    /** 给模型看的删除回读结论（一行）。 */
    fun deleteVerificationNote(result: TextDeleteOutcome): String = when (result.verification) {
        TextDeleteVerification.DELETED -> "已回读确认输入框文字按预期删除"
        TextDeleteVerification.CHANGED -> "输入框文字在删除后发生了变化（未精确匹配预期，可能是部分删除或掩码/截断），按已生效处理"
        TextDeleteVerification.UNCHANGED -> "删除后回读，输入框文字没有变化（删除被静默丢弃）"
        TextDeleteVerification.UNKNOWN -> "无障碍未连接或没抓到输入框，未做回读验证"
    }

    /** 删除失败时给模型的完整说明（含已尝试通道与下一步建议）。 */
    fun deleteFailureMessage(result: TextDeleteOutcome): String = buildString {
        append("删除文字失败：").append(deleteVerificationNote(result)).append("。")
        append("已尝试通道：")
        append(if (result.attempted.isEmpty()) "无" else result.attempted.joinToString(" → ") { it.label })
        append("。常见原因：输入框未聚焦，或自定义控件丢弃了退格/写入事件；")
        append("请先 capture_input 或 tap 输入框确认已抓取并聚焦再试；仍删不掉时请让用户在虚拟屏页手动点「接管」后自行处理。")
    }

    /**
     * 回读验证：输入框文字 [after] 相比注入前 [before] 是否已包含 [text]。
     * 任一侧拿不到（null）视为无法验证；文字变了但没逐字匹配（掩码/截断）记为 CHANGED。
     */
    fun verify(before: String?, after: String?, text: String): TextVerification {
        if (before == null || after == null) return TextVerification.UNKNOWN
        if (text.isNotEmpty() && after.contains(text)) return TextVerification.CONTAINS
        if (after != before) return TextVerification.CHANGED
        return TextVerification.UNCHANGED
    }

    /** 界面树里某个节点的文字 / 描述是不是「粘贴」按钮。 */
    fun isPasteButtonLabel(label: String?): Boolean {
        val t = label?.trim().orEmpty()
        if (t.isEmpty()) return false
        return t.equals("粘贴", ignoreCase = true) || t.equals("Paste", ignoreCase = true)
    }

    /** 给模型看的回读结论（一行）。 */
    fun verificationNote(result: TextInputOutcome): String = when (result.verification) {
        TextVerification.CONTAINS -> "已回读确认输入框出现了输入文字"
        TextVerification.CHANGED -> "输入框内容在注入后发生了变化（未逐字匹配，可能是密码掩码或被截断），按已写入处理"
        TextVerification.UNCHANGED -> "注入后回读，输入框内容没有变化（注入被静默丢弃）"
        TextVerification.UNKNOWN -> "无障碍未连接或没抓到输入框，未做回读验证"
    }

    /** 注入失败时给模型的完整说明（含已尝试通道与下一步建议）。 */
    fun failureMessage(result: TextInputOutcome): String = buildString {
        append("文本注入失败：").append(verificationNote(result)).append("。")
        append("已尝试通道：")
        append(if (result.attempted.isEmpty()) "无" else result.attempted.joinToString(" → ") { it.label })
        append("。常见原因：该输入框是自定义控件，会把注入的按键/粘贴事件静默丢弃；")
        append("请先 tap 输入框中心确认已聚焦再试；仍写不进去时请让用户在虚拟屏页手动点「接管」后自行输入。")
    }
}

/**
 * 虚拟屏接管界面「输入法桥接」的一条远端编辑指令（纯数据，方便单测）。
 * 系统输入法真正提交的文字 / 退格 / 回车都翻译成这里的指令，由接管界面串行注入虚拟屏输入框：
 * - [Insert]：候选上屏 / 字符提交后的文字，追加到虚拟屏输入框当前光标处；
 * - [Delete]：光标前 [before] 个、光标后 [after] 个字符的删除（退格 / 向后删 / 输入法选区替换）；
 * - [Key]：非删除类按键（回车等），[keyCode] 为 Android KeyEvent 的键码。
 */
sealed interface VirtualImeCommand {
    data class Insert(val text: String) : VirtualImeCommand
    data class Delete(val before: Int = 0, val after: Int = 0) : VirtualImeCommand
    data class Key(val keyCode: Int) : VirtualImeCommand
}

/**
 * 合并一批排队中的输入法指令，减少对虚拟屏的注入往返：
 * - 相邻的 [VirtualImeCommand.Insert] 拼成一段文字（同一光标位置的连续提交等价于一次输入整段）；
 * - 相邻的 [VirtualImeCommand.Delete] 把 before / after 分别累加（连续退格等价于一次多删几个字符）；
 * - [VirtualImeCommand.Key] 不合并，保持与前后指令的先后顺序；空 Insert、无删减的 Delete 直接丢弃。
 */
fun coalesceImeCommands(commands: List<VirtualImeCommand>): List<VirtualImeCommand> {
    val merged = ArrayList<VirtualImeCommand>(commands.size)
    for (cmd in commands) {
        when (cmd) {
            is VirtualImeCommand.Insert -> {
                if (cmd.text.isEmpty()) continue
                val last = merged.lastOrNull()
                if (last is VirtualImeCommand.Insert) {
                    merged[merged.lastIndex] = VirtualImeCommand.Insert(last.text + cmd.text)
                } else {
                    merged.add(cmd)
                }
            }
            is VirtualImeCommand.Delete -> {
                val before = cmd.before.coerceAtLeast(0)
                val after = cmd.after.coerceAtLeast(0)
                if (before == 0 && after == 0) continue
                val last = merged.lastOrNull()
                if (last is VirtualImeCommand.Delete) {
                    merged[merged.lastIndex] = VirtualImeCommand.Delete(last.before + before, last.after + after)
                } else {
                    merged.add(VirtualImeCommand.Delete(before, after))
                }
            }
            is VirtualImeCommand.Key -> merged.add(cmd)
        }
    }
    return merged
}