// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 重复工具调用熔断配置：3 次提醒、6 次强制收尾，并结合周期检测与参数规范化减少误报。滑动/滚动类调用（swipe/scroll）不参与熔断。 */
data class RepeatToolBreakerConfig(
    val enabled: Boolean = true,
    val warnAt: Int = 3,
    val forceWrapUpAt: Int = 6,
    val cycleMaxLength: Int = 5,
    val cycleRepeats: Int = 4,
    val ignoreShellCosmeticArgs: Boolean = true,
    /**
     * 「只观察不行动」熔断：模型连续多轮只调用读界面/截图类工具、中间没有任何操作时，
     * 观察结果不会因为再看一遍而变化，继续调用只会原地打转。
     * 达到 [observeWarnAt] 每轮提醒一次，达到 [observeForceAt] 强制收尾。<=0 关闭。
     */
    val observeWarnAt: Int = 2,
    val observeForceAt: Int = 4,
)

/** 一轮工具批次执行后的熔断判定结果。 */
sealed interface RepeatBreakerDecision {
    data object None : RepeatBreakerDecision
    data class Warn(val message: String) : RepeatBreakerDecision
    data class ForceWrapUp(val detail: String, val wrapUpInstruction: String) : RepeatBreakerDecision
}

/**
 * 记录最近工具批次的「签名 + 观察摘要」，判断连续相同、短周期交替（A-B-A-B）与原地空转。
 * 同参数但工具输出每次变化（轮询/重试有进展）只提醒、不强制停止（OpenHands action-observation 思路）。
 */
internal class RepeatToolCallGuard(
    private val config: RepeatToolBreakerConfig?,
) {
    private var lastSignature: String? = null
    private var streak = 0
    private var warnedStreak = false
    private var warnedCycleKey: String? = null
    /** 连续「整批都是观察类工具（读屏/截图/列屏）」的轮数：中间一旦出现任何操作就清零。 */
    private var observationOnlyStreak = 0
    private val history = ArrayDeque<Pair<String, String>>()

    var forcedWrapUp: Boolean = false
        private set

    fun onBatch(signature: String, observationDigest: String): RepeatBreakerDecision {
        val cfg = config ?: return RepeatBreakerDecision.None
        if (!cfg.enabled || cfg.warnAt <= 0 || cfg.forceWrapUpAt <= 0) return RepeatBreakerDecision.None

        // 滑动/滚动类动作不参与重复熔断：长列表需要连续多次相同参数的 swipe 一直往下滑，
        // 不能因为参数相同就提醒换做法或强制收尾（原来连续 3 轮会提醒、6 轮强制收尾）。
        if (isScrollToolSignature(signature)) {
            lastSignature = null
            streak = 0
            warnedStreak = false
            observationOnlyStreak = 0
            return RepeatBreakerDecision.None
        }

        if (signature == lastSignature) {
            streak++
        } else {
            lastSignature = signature
            streak = 1
            warnedStreak = false
        }

        history.addLast(signature to observationDigest)
        val maxHistory = maxOf(cfg.cycleMaxLength * 5, cfg.forceWrapUpAt + 2, cfg.warnAt + 2)
        while (history.size > maxHistory) history.removeFirst()

        // 只观察不行动：连续多轮整批都是读屏/截图类工具，期间没有执行任何操作。
        // 这类调用即使换了工具（ui → screenshot → ui）或结果文本略有不同，本质仍是原地打转。
        if (observationOnlyBatch(signature)) {
            observationOnlyStreak++
            if (cfg.observeForceAt > 0 && observationOnlyStreak >= cfg.observeForceAt) {
                forcedWrapUp = true
                val detail = "Model only observed the screen (read/screenshot) for $observationOnlyStreak consecutive rounds without performing any action; stopped further tool calls"
                return RepeatBreakerDecision.ForceWrapUp(detail, wrapUpInstruction())
            }
            if (cfg.observeWarnAt > 0 && observationOnlyStreak >= cfg.observeWarnAt) {
                return RepeatBreakerDecision.Warn(observationStallMessage(observationOnlyStreak))
            }
        } else {
            observationOnlyStreak = 0
        }

        // 原地空转：连续同签名且观察摘要也完全相同
        var noProgressStreak = 0
        val target = signature to observationDigest
        for (i in history.indices.reversed()) {
            if (history[i] == target) noProgressStreak++ else break
        }
        if (noProgressStreak >= cfg.forceWrapUpAt) {
            forcedWrapUp = true
            val detail = "Model repeated the same tool call for $noProgressStreak consecutive rounds ($signature) with unchanged results; stopped further tool calls"
            return RepeatBreakerDecision.ForceWrapUp(detail, wrapUpInstruction())
        }

        // 短周期交替：最近 k*cycleRepeats 个批次的（签名, 观察）序列按周期 k 重复
        val cycleLength = cfg.cycleMaxLength.coerceAtLeast(1)
        val repeats = cfg.cycleRepeats.coerceAtLeast(2)
        for (k in 2..cycleLength) {
            val need = k * repeats
            if (history.size < need) continue
            val window = history.toList().subList(history.size - need, history.size)
            // 所有批次签名都相同属于“连续重复”，交给 streak 逻辑，不在周期分支重复提醒
            if (window.all { it.first == window[0].first }) continue
            val pairPeriodic = isPairPeriodic(window, k)
            val sigPeriodic = isSignaturePeriodic(window, k)
            if (pairPeriodic) {
                forcedWrapUp = true
                val detail = "Model repeated the same tool-call loop for $repeats consecutive cycles (period $k); stopped further tool calls"
                return RepeatBreakerDecision.ForceWrapUp(detail, wrapUpInstruction())
            }
            if (sigPeriodic) {
                val key = window.joinToString("|") { it.first }
                if (warnedCycleKey != key) {
                    warnedCycleKey = key
                    return RepeatBreakerDecision.Warn(
                        "Tool calls keep recurring in a $k-step cycle ($repeats consecutive cycles) while the results keep changing; " +
                            "if this repetition is pointless, try a different approach instead of calling them the same way again.",
                    )
                }
            }
        }

        if (streak >= cfg.warnAt && !warnedStreak) {
            warnedStreak = true
            return RepeatBreakerDecision.Warn(
                "You have used exactly the same tool and arguments for $streak consecutive rounds ($signature). " +
                    "Check the error or try a different approach; do not retry it unchanged.",
            )
        }
        return RepeatBreakerDecision.None
    }

    private fun isPairPeriodic(window: List<Pair<String, String>>, period: Int): Boolean {
        for (i in period until window.size) {
            if (window[i] != window[i - period]) return false
        }
        return true
    }

    private fun observationStallMessage(rounds: Int): String =
        "You have called only observation tools (UI read/screenshot/list displays) for $rounds consecutive rounds without performing any UI action. " +
            "The screen does not change just because you look again; more reading or screenshots only spins in place. " +
            "Now act directly on the latest UI tree (tap/swipe/key/sequence); " +
            "if the target really is not on this screen, switch route (e.g. key 4 to go back, switch a bottom tab) or tell the user plainly where you are stuck and wrap up. " +
            "Do not call any observation tool in the next round."

    /** 整批工具调用是否全部属于「只看不做」的观察类工具。 */
    private fun observationOnlyBatch(signature: String): Boolean {
        if (signature.isEmpty()) return false
        return signature.split('\u001f').all { isObservationToolSignature(it) }
    }

    private fun isSignaturePeriodic(window: List<Pair<String, String>>, period: Int): Boolean {
        for (i in period until window.size) {
            if (window[i].first != window[i - period].first) return false
        }
        return true
    }

    private fun wrapUpInstruction(): String =
        "System reminder: the same tool calls have repeated for several consecutive rounds, so you are now in the wrap-up phase. " +
            "Do not call any tool in the next round; reply with plain text summarizing the confirmed facts, the problems encountered and what information you still need from the user."
}

internal fun toolBatchSignature(toolCalls: List<ToolCallContent>, config: RepeatToolBreakerConfig?): String {
    val ignoreCosmetic = config?.ignoreShellCosmeticArgs ?: true
    return toolCalls.joinToString("\u001f") { call ->
        val args = canonicalToolArguments(
            arguments = call.arguments,
            ignoreCosmetic = ignoreCosmetic && isShellLikeTool(call.name),
        )
        "${call.name}:$args"
    }
}

internal fun canonicalToolArguments(arguments: JsonObject, ignoreCosmetic: Boolean): String {
    val filtered = if (!ignoreCosmetic) arguments else JsonObject(
        arguments.filterKeys { it != "description" && it != "timeout" },
    )
    return canonicalJson(filtered)
}

private fun canonicalJson(element: JsonElement): String = when (element) {
    is JsonObject -> element.keys.sorted().joinToString(prefix = "{", postfix = "}", separator = ",") { key ->
        "\"${escapeJson(key)}\":${canonicalJson(element.getValue(key))}"
    }
    is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalJson(it) }
    is JsonNull -> "null"
    is JsonPrimitive -> {
        val content = element.contentOrNull ?: "null"
        if (element.isString) "\"${escapeJson(content)}\"" else content
    }
}

private fun escapeJson(value: String): String = buildString {
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
}

/** 虚拟屏 `display` 工具里属于「只看不做」的 action。 */
private val OBSERVATION_ACTIONS = setOf("ui", "screenshot", "list")
/** 其它只看不做的工具名（截图 / 读屏类）。 */
private val OBSERVATION_TOOL_NAMES = setOf(
    "screenshot", "read_screen", "read_ui", "ui_dump", "observe", "observe_screen", "take_screenshot",
)

/**
 * 单个工具调用（形如 `name:{canonical args}`）是否是滑动/滚动类动作。
 * 这类调用允许原样连续重复（长列表要一直往下滑），不参与重复调用熔断。
 */
internal fun isScrollToolPart(part: String): Boolean {
    val name = part.substringBefore(':').trim().lowercase()
    val args = part.substringAfter(':', "")
    val action = Regex("\"action\"\\s*:\\s*\"([^\"]*)\"").find(args)?.groupValues?.get(1)?.lowercase().orEmpty()
    if (name == "display" || name == "foreground") {
        if (action == "swipe" || action.contains("scroll")) return true
        // sequence 里只要有 swipe/scroll 步（JSON 字符串里转义引号不影响子串匹配）：同样按滚动处理
        if (action == "sequence" && (args.contains("swipe") || args.contains("scroll"))) return true
        return false
    }
    // 内置浏览器里 scroll / swipe 是翻页 / 长页面下滑，同样允许原样连续重复。
    if (name == "browser") return action == "scroll" || action == "swipe"
    return name.contains("scroll") || name.contains("swipe")
}

/** 整批工具调用里只要有滑动/滚动动作，就不做重复熔断。 */
internal fun isScrollToolSignature(signature: String): Boolean =
    signature.isNotEmpty() && signature.split('\u001f').any { isScrollToolPart(it) }

/**
 * 单个工具调用（形如 `name:{canonical args}`）是否只是观察界面而不改变任何状态。
 * 用于识别「ui → ui → screenshot → ui」这种换了工具/参数、但一直只看不做的新式原地打转。
 */
internal fun isObservationToolSignature(part: String): Boolean {
    val name = part.substringBefore(':').trim().lowercase()
    val args = part.substringAfter(':', "")
    val action = Regex("\"action\"\\s*:\\s*\"([^\"]*)\"").find(args)?.groupValues?.get(1)?.lowercase().orEmpty()
    return when {
        name == "display" || name == "foreground" -> action.isEmpty() || action in OBSERVATION_ACTIONS
        name == "browser" -> action in BROWSER_OBSERVATION_ACTIONS
        name in OBSERVATION_TOOL_NAMES -> true
        else -> false
    }
}

/** 内置浏览器 `browser` 工具里属于「只看不做」的 action：读正文 / 结构快照 / 截图 / 列标签。 */
private val BROWSER_OBSERVATION_ACTIONS = setOf("read", "snapshot", "screenshot", "tabs")

/**
 * 浏览器快照首行 / 引用校验消息里的「观察 #N」——观察编号每 snapshot 一次就自增，与页面是否真的变化无关。
 * 摘要前抹平成固定占位，否则「页面没变、模型反复 snapshot + 操作」每轮摘要都不同，会被当成有进展而永远不熔断。
 */
private val BROWSER_OBSERVATION_ID = Regex("观察 #\\d+")

internal fun stableToolResultText(toolName: String, text: String): String =
    if (toolName == "browser" || toolName.startsWith("browser_")) {
        BROWSER_OBSERVATION_ID.replace(text, "观察 #")
    } else {
        text
    }

private fun isShellLikeTool(name: String): Boolean {
    val lower = name.lowercase()
    return lower in setOf("bash", "shell", "terminal", "exec", "run_command", "powershell", "cmd") ||
        lower.contains("shell") || lower.contains("bash") || lower.contains("terminal")
}

/** 工具结果（观察）的稳定摘要：同参数调用但输出变化时视为有进展。 */
internal fun toolResultDigest(result: ToolResultMessage): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(result.toolName.toByteArray())
    digest.update(if (result.isError) 1 else 0)
    for (block in result.content) {
        when (block) {
            is TextContent -> digest.update(stableToolResultText(result.toolName, block.text).toByteArray())
            is ImageContent -> {
                digest.update(block.mimeType.toByteArray())
                // 必须摘要图片内容本身：只算长度会让两张同分辨率的不同截图撞出同一摘要，被误判成「原地空转」。
                digest.update(block.data.toByteArray())
            }
            is ThinkingContent -> digest.update(block.thinking.toByteArray())
            is ToolCallContent -> digest.update((block.name + block.arguments.toString()).toByteArray())
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}