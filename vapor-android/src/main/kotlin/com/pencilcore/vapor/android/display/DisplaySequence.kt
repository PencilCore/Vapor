// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * display(action="sequence") 的一步动作。
 * 字段与单独调用 display 的对应 action 参数一致，额外支持两个可选校验字段：
 * - [expect]：这一步完成后当前界面树里必须包含的文字；不包含就停在这一步并返回当前树；
 * - [allowNoChange]：坐标动作完成后默认要求界面有变化（否则视为前提已破、中止），设为 true 才允许无变化继续；
 * - [continueOnPageChange]：这一步触发页面切换（换应用/换窗口/新弹窗）后，默认中止剩余步骤并回传当前界面树；
 *   只有显式设为 true（或该步 expect 已命中校验）才允许后续步骤继续打到新页面上。
 */
data class DisplayStep(
    val action: String,
    val x: Float? = null,
    val y: Float? = null,
    val x1: Float? = null,
    val y1: Float? = null,
    val x2: Float? = null,
    val y2: Float? = null,
    val durationMs: Long? = null,
    val intervalMs: Long? = null,
    val text: String? = null,
    val keyCode: Int? = null,
    val count: Int? = null,
    val clearAll: Boolean = false,
    val waitMs: Long? = null,
    val expect: String? = null,
    val allowNoChange: Boolean = false,
    val continueOnPageChange: Boolean = false,
) {
    /** 坐标/按键类动作：走完后默认要求界面有变化（除非 allowNoChange）。 */
    val isCoordinateAction: Boolean
        get() = action == "tap" || action == "double_tap" || action == "long_press" || action == "swipe" || action == "key"

    val isAction: Boolean get() = action != "wait"
}

/** steps 解析结果。 */
sealed class DisplayStepsParse {
    data class Ok(val steps: List<DisplayStep>) : DisplayStepsParse()
    data class Error(val message: String) : DisplayStepsParse()
}

/**
 * 多步连续执行的纯逻辑：解析 + 校验 + 摘要（不依赖 Android，方便单测）。
 *
 * steps 是 JSON 数组（x/y 均为屏幕像素坐标：0..屏宽-1 × 0..屏高-1，照抄最新界面树；附图与屏幕 1:1 同尺寸），例如：
 * [{"action":"tap","x":540,"y":1188,"expect":"搜索"},{"action":"text","text":"天气"},{"action":"key","key_code":66}]
 * 也可把数组包在 {"steps":[...]} 里（模型偶尔会多包一层）。
 */
object DisplaySequence {
    /** 不限制单次 sequence 的步数：长列表可以一次编排很多步连续下滑（原 12 步上限已移除）。 */
    const val MIN_WAIT_MS = 50L
    const val MAX_WAIT_MS = 5_000L
    private const val DEFAULT_WAIT_MS = 300L

    private val SUPPORTED = setOf("tap", "double_tap", "long_press", "swipe", "text", "delete", "key", "wait")

    fun parse(raw: String?, maxSteps: Int = Int.MAX_VALUE): DisplayStepsParse {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) {
            return DisplayStepsParse.Error(
                "缺少 steps 参数：传 JSON 数组（坐标照抄最新界面树里的屏幕像素坐标），例如 " +
                    "[{\"action\":\"tap\",\"x\":540,\"y\":1188},{\"action\":\"text\",\"text\":\"天气\"},{\"action\":\"key\",\"key_code\":66}]",
            )
        }
        val element = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            ?: return DisplayStepsParse.Error("steps 不是合法 JSON（需为动作对象数组）：${text.take(160)}")
        val arr: JsonArray = when (element) {
            is JsonArray -> element
            is JsonObject -> (element["steps"] as? JsonArray)
                ?: return DisplayStepsParse.Error("steps 需为 JSON 数组（或 {\"steps\":[...]} 包装）")
            else -> return DisplayStepsParse.Error("steps 需为 JSON 数组")
        }
        if (arr.isEmpty()) return DisplayStepsParse.Error("steps 为空：至少给 1 步")
        if (arr.size > maxSteps) {
            return DisplayStepsParse.Error("steps 最多 $maxSteps 步（本次 ${arr.size} 步）；更长的流程请拆成多次 sequence 调用")
        }
        val steps = ArrayList<DisplayStep>(arr.size)
        for ((index, el) in arr.withIndex()) {
            val obj = el as? JsonObject
                ?: return DisplayStepsParse.Error("第 ${index + 1} 步不是 JSON 对象")
            val parsed = parseStep(obj)
            val step = when (parsed) {
                is StepParse.Ok -> parsed.step
                is StepParse.Error -> return DisplayStepsParse.Error("第 ${index + 1} 步：${parsed.message}")
            }
            steps.add(step)
        }
        return DisplayStepsParse.Ok(steps)
    }

    private sealed class StepParse {
        data class Ok(val step: DisplayStep) : StepParse()
        data class Error(val message: String) : StepParse()
    }

    private fun parseStep(obj: JsonObject): StepParse {
        val rawAction = obj.str("action")?.trim()?.lowercase().orEmpty()
        val action = when (rawAction) {
            "tap", "click" -> "tap"
            "double_tap", "doubletap", "taptwice", "tap2" -> "double_tap"
            "long_press", "longpress", "press", "hold", "presslong", "长按" -> "long_press"
            "swipe" -> "swipe"
            "text", "input", "type" -> "text"
            "delete", "del", "backspace" -> "delete"
            "key", "keyevent" -> "key"
            "wait", "sleep", "delay" -> "wait"
            else -> return StepParse.Error("不支持的 action=\"$rawAction\"（可用 ${SUPPORTED.sorted().joinToString("/")}）")
        }
        val expect = obj.str("expect")?.trim()?.takeIf { it.isNotEmpty() }
        val allowNoChange = obj.bool("allow_no_change") == true
        val continueOnPageChange = obj.bool("continue_on_page_change") == true
        fun num(vararg keys: String): Float? {
            for (k in keys) obj.num(k)?.let { return it }
            return null
        }
        return when (action) {
            "tap", "double_tap", "long_press" -> {
                val x = num("x") ?: return StepParse.Error("$action 缺少 x")
                val y = num("y") ?: return StepParse.Error("$action 缺少 y")
                StepParse.Ok(
                    DisplayStep(
                        action = action, x = x, y = y, durationMs = obj.num("duration_ms")?.toLong(),
                        intervalMs = if (action == "double_tap") obj.num("interval_ms")?.toLong() else null,
                        expect = expect, allowNoChange = allowNoChange,
                        continueOnPageChange = continueOnPageChange,
                    ),
                )
            }
            "swipe" -> {
                val x1 = num("x1") ?: return StepParse.Error("swipe 缺少 x1")
                val y1 = num("y1") ?: return StepParse.Error("swipe 缺少 y1")
                val x2 = num("x2") ?: return StepParse.Error("swipe 缺少 x2")
                val y2 = num("y2") ?: return StepParse.Error("swipe 缺少 y2")
                StepParse.Ok(
                    DisplayStep(
                        action = action, x1 = x1, y1 = y1, x2 = x2, y2 = y2,
                        durationMs = obj.num("duration_ms")?.toLong(),
                        expect = expect, allowNoChange = allowNoChange,
                        continueOnPageChange = continueOnPageChange,
                    ),
                )
            }
            "text" -> {
                val value = obj.str("text")?.takeIf { it.isNotEmpty() }
                    ?: return StepParse.Error("text 缺少 text")
                StepParse.Ok(
                    DisplayStep(
                        action = action, text = value, expect = expect, allowNoChange = allowNoChange,
                        continueOnPageChange = continueOnPageChange,
                    ),
                )
            }
            "delete" -> StepParse.Ok(
                DisplayStep(
                    action = action, count = obj.num("count")?.toInt(), clearAll = obj.bool("clear_all") == true,
                    expect = expect, allowNoChange = allowNoChange,
                    continueOnPageChange = continueOnPageChange,
                ),
            )
            "key" -> {
                val code = obj.num("key_code")?.toInt() ?: return StepParse.Error("key 缺少 key_code")
                StepParse.Ok(
                    DisplayStep(
                        action = action, keyCode = code, expect = expect, allowNoChange = allowNoChange,
                        continueOnPageChange = continueOnPageChange,
                    ),
                )
            }
            "wait" -> {
                val ms = num("ms", "duration_ms", "wait_ms")?.toLong() ?: DEFAULT_WAIT_MS
                StepParse.Ok(DisplayStep(action = action, waitMs = ms.coerceIn(MIN_WAIT_MS, MAX_WAIT_MS)))
            }
            else -> StepParse.Error("不支持的 action=\"$rawAction\"")
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.num(key: String): Float? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toFloatOrNull()

    private fun JsonObject.bool(key: String): Boolean? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.booleanOrNull ?: when (primitive.contentOrNull?.trim()?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }

    /** 结果里每一步的单行摘要，如 tap(540,1200)、text("天气")。 */
    fun summary(step: DisplayStep): String = when (step.action) {
        "tap" -> "tap(${step.x?.toInt()},${step.y?.toInt()})"
        "double_tap" -> "double_tap(${step.x?.toInt()},${step.y?.toInt()})"
        "long_press" -> "long_press(${step.x?.toInt()},${step.y?.toInt()}${step.durationMs?.let { ",${it}ms" }.orEmpty()})"
        "swipe" -> "swipe(${step.x1?.toInt()},${step.y1?.toInt()}→${step.x2?.toInt()},${step.y2?.toInt()})"
        "text" -> "text(\"${step.text.orEmpty().take(14)}${if (step.text.orEmpty().length > 14) "…" else ""}\")"
        "delete" -> if (step.clearAll) "delete(clear_all)" else "delete(${step.count ?: 1})"
        "key" -> "key(${step.keyCode})"
        "wait" -> "wait(${step.waitMs ?: DEFAULT_WAIT_MS}ms)"
        else -> step.action
    }
}