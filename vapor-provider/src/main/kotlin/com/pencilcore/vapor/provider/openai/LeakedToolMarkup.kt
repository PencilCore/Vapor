// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.provider.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 模型偶尔会把工具调用协议标记漏进正文或思考通道（例如被截断的 DSML / XML 调用标签、
 * param_key 片段、写了一半的 JSON 工具调用）。直接展示出来就像回答被截断或乱码。
 *
 * [LeakedToolMarkupFilter] 逐块（delta）喂入文本，返回该展示给用户的部分：
 * - 丢掉泄漏的协议标签以及标签之间的参数正文；
 * - 在正文通道里，把能认出来的工具调用回收为 [RecoveredToolCall]，交给 StreamAccumulator
 *   变成真正的工具调用（思考通道只清理，不回收，避免执行模型只是 jot 下来的草稿）。
 */
internal data class RecoveredToolCall(
    val name: String,
    val arguments: JsonObject = JsonObject(emptyMap()),
)

internal class LeakedToolMarkupFilter(
    private val recoverCalls: Boolean = false,
    private val knownTools: Set<String> = emptySet(),
) {
    private enum class State { TEXT, TAG, BLOCK, BLOCK_TAG, JSON_OPEN, JSON }

    private enum class TagVerdict { PENDING, NOT_TAG, COMPLETE }

    private var state = State.TEXT

    private val tagBuf = StringBuilder()
    private var tagFromJson = false

    private var blockDepth = 0
    private val blockRaw = StringBuilder()
    private val blockTagBuf = StringBuilder()

    private val jsonBuf = StringBuilder()
    private var jsonDepth = 0
    private var jsonInString = false
    private var jsonEscaped = false

    private val recoveredCalls = mutableListOf<RecoveredToolCall>()

    /** 是否确实过滤掉了泄漏的协议标记。 */
    var leakedMarkup: Boolean = false
        private set

    fun takeRecoveredCalls(): List<RecoveredToolCall> {
        if (recoveredCalls.isEmpty()) return emptyList()
        val copy = recoveredCalls.toList()
        recoveredCalls.clear()
        return copy
    }

    fun feed(delta: String): String {
        if (delta.isEmpty()) return ""
        val out = StringBuilder()
        for (ch in delta) consume(ch, out)
        return out.toString()
    }

    fun finish(): String {
        val out = StringBuilder()
        when (state) {
            State.TEXT -> Unit
            State.TAG -> out.append(tagBuf)
            State.BLOCK, State.BLOCK_TAG -> finishBlock()
            State.JSON_OPEN, State.JSON -> out.append(jsonBuf)
        }
        tagBuf.setLength(0)
        blockTagBuf.setLength(0)
        jsonBuf.setLength(0)
        jsonDepth = 0
        jsonInString = false
        jsonEscaped = false
        state = State.TEXT
        return out.toString()
    }

    private fun consume(ch: Char, out: StringBuilder) {
        when (state) {
            State.TEXT -> when (ch) {
                '<' -> startTag(fromJson = false)
                '{' -> {
                    jsonBuf.setLength(0)
                    jsonBuf.append(ch)
                    state = State.JSON_OPEN
                }
                else -> out.append(ch)
            }
            State.TAG -> consumeTag(ch, out)
            State.BLOCK -> consumeBlock(ch)
            State.BLOCK_TAG -> consumeBlockTag(ch)
            State.JSON_OPEN -> consumeJsonOpen(ch, out)
            State.JSON -> consumeJson(ch, out)
        }
    }

    // ------------------------------------------------------------------
    // 标签扫描
    // ------------------------------------------------------------------

    private fun startTag(fromJson: Boolean) {
        tagBuf.setLength(0)
        tagBuf.append('<')
        tagFromJson = fromJson
        state = State.TAG
    }

    private fun consumeTag(ch: Char, out: StringBuilder) {
        tagBuf.append(ch)
        when (evaluateTag(tagBuf.toString())) {
            TagVerdict.PENDING -> Unit
            TagVerdict.NOT_TAG -> abortTag(out)
            TagVerdict.COMPLETE -> completeTag()
        }
    }

    private fun evaluateTag(s: String): TagVerdict {
        if (s.length < 2) return TagVerdict.PENDING
        var i = 1
        if (s[1] == '/') i = 2
        if (i >= s.length) return TagVerdict.PENDING
        val nameStart = i
        while (i < s.length && isTagNameChar(s[i])) i++
        if (i >= s.length) {
            return if (s.length > MAX_TAG_LENGTH) TagVerdict.NOT_TAG else TagVerdict.PENDING
        }
        val name = s.substring(nameStart, i)
        if (!isMarkupTagName(name)) return TagVerdict.NOT_TAG
        val terminator = s[i]
        if (terminator == '>') return TagVerdict.COMPLETE
        if (!terminator.isWhitespace() && terminator != '/') return TagVerdict.NOT_TAG
        if (s.contains('>')) return TagVerdict.COMPLETE
        if (s.length > MAX_TAG_LENGTH) return TagVerdict.NOT_TAG
        return TagVerdict.PENDING
    }

    private fun abortTag(out: StringBuilder) {
        if (tagFromJson) {
            out.append(jsonBuf)
            jsonBuf.setLength(0)
            jsonDepth = 0
            jsonInString = false
            jsonEscaped = false
        }
        out.append(tagBuf)
        tagBuf.setLength(0)
        state = State.TEXT
    }

    private fun completeTag() {
        val raw = tagBuf.toString()
        tagBuf.setLength(0)
        val closing = raw.startsWith("</")
        val selfClosing = raw.endsWith("/>")
        if (tagFromJson) {
            // 停在标签前的 JSON 片段，是模型没写完（或被协议切断）的工具调用文本。
            if (recoverCalls) recoverFromJsonFragment(jsonBuf.toString())
            jsonBuf.setLength(0)
            jsonDepth = 0
            jsonInString = false
            jsonEscaped = false
        }
        leakedMarkup = true
        if (closing || selfClosing) {
            state = State.TEXT
            return
        }
        blockDepth = 1
        blockRaw.setLength(0)
        blockRaw.append(raw)
        state = State.BLOCK
    }

    // ------------------------------------------------------------------
    // 泄漏块扫描（丢弃内容，但记录深度与原文用于回收）
    // ------------------------------------------------------------------

    private fun consumeBlock(ch: Char) {
        if (ch == '<') {
            blockTagBuf.setLength(0)
            blockTagBuf.append(ch)
            state = State.BLOCK_TAG
        } else {
            blockRaw.append(ch)
        }
    }

    private fun consumeBlockTag(ch: Char) {
        blockTagBuf.append(ch)
        val s = blockTagBuf.toString()
        if (s.length == 1) return
        if (s.length == 2) {
            val second = s[1]
            if (second != '/' && !isTagNameChar(second)) {
                blockRaw.append(s)
                blockTagBuf.setLength(0)
                state = State.BLOCK
            }
            return
        }
        if (ch == '>') {
            blockTagBuf.setLength(0)
            blockRaw.append(s)
            state = State.BLOCK
            val closing = s.startsWith("</")
            val selfClosing = s.endsWith("/>")
            if (closing) {
                blockDepth -= 1
                if (blockDepth <= 0) finishBlock()
            } else if (!selfClosing) {
                blockDepth += 1
            }
            return
        }
        if (s.length > MAX_BLOCK_TAG_LENGTH) {
            blockRaw.append(s)
            blockTagBuf.setLength(0)
            state = State.BLOCK
        }
    }

    private fun finishBlock() {
        val raw = blockRaw.toString()
        if (recoverCalls) recoverFromBlock(raw)?.let(::addRecovered)
        blockRaw.setLength(0)
        blockDepth = 0
        blockTagBuf.setLength(0)
        state = State.TEXT
    }

    // ------------------------------------------------------------------
    // JSON 片段（悬空的工具调用文本）
    // ------------------------------------------------------------------

    private fun consumeJsonOpen(ch: Char, out: StringBuilder) {
        if (ch == '"') {
            jsonBuf.append(ch)
            jsonDepth = 1
            jsonInString = true
            jsonEscaped = false
            state = State.JSON
        } else {
            out.append(jsonBuf)
            jsonBuf.setLength(0)
            state = State.TEXT
            consume(ch, out)
        }
    }

    private fun consumeJson(ch: Char, out: StringBuilder) {
        // 正常 JSON 字符串值里的普通标签（如 {"html":"<div>"}）不会命中 MARKUP_TAG_NAMES，
// 所以这里只需要在 '<' 处进入标签探测，不必在字符串内一律跳过（否则截断在字符串里的泄漏协议会漏掉）。
        if (ch == '<') {
            startTag(fromJson = true)
            return
        }
        jsonBuf.append(ch)
        if (jsonEscaped) {
            jsonEscaped = false
            return
        }
        if (ch == '\\') {
            if (jsonInString) jsonEscaped = true
            return
        }
        if (ch == '"') {
            jsonInString = !jsonInString
            return
        }
        if (!jsonInString) {
            when (ch) {
                '{' -> jsonDepth += 1
                '}' -> jsonDepth -= 1
            }
            if (jsonDepth <= 0) {
                out.append(jsonBuf)
                jsonBuf.setLength(0)
                state = State.TEXT
            }
        }
    }

    // ------------------------------------------------------------------
    // 回收工具调用
    // ------------------------------------------------------------------

    private fun addRecovered(call: RecoveredToolCall) {
        val name = call.name.trim()
        if (!NAME_PATTERN.matches(name)) return
        if (knownTools.isNotEmpty() && name !in knownTools) return
        recoveredCalls.add(RecoveredToolCall(name, call.arguments))
    }

    private fun recoverFromJsonFragment(raw: String) {
        val text = raw.trim()
        if (!text.startsWith("{")) return
        val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        if (parsed != null) {
            parseJsonToolCall(parsed)?.let(::addRecovered)
            return
        }
        val match = DANGLING_NAME_PATTERN.find(text) ?: return
        addRecovered(RecoveredToolCall(match.groupValues[1], JsonObject(emptyMap())))
    }

    private fun recoverFromBlock(raw: String): RecoveredToolCall? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        INVOKE_OPEN_PATTERN.find(text)?.let { open ->
            val body = text.substring(open.range.last + 1)
            return RecoveredToolCall(open.groupValues[1], parseInvokeParameters(body))
        }
        val firstBrace = text.indexOf('{')
        val lastBrace = text.lastIndexOf('}')
        if (firstBrace in 0 until lastBrace) {
            val obj = runCatching {
                Json.parseToJsonElement(text.substring(firstBrace, lastBrace + 1)) as? JsonObject
            }.getOrNull()
            if (obj != null) parseJsonToolCall(obj)?.let { return it }
        }
        val paramName = PARAM_KEY_PATTERN.find(text)?.groupValues?.get(1)?.trim()
        if (!paramName.isNullOrEmpty()) {
            val values = PARAM_VALUE_PATTERN.findAll(text).map { it.groupValues[1].trim() }.toList()
            val args = LinkedHashMap<String, JsonElement>()
            var i = 0
            while (i + 1 < values.size) {
                args[values[i]] = jsonValueOrString(values[i + 1])
                i += 2
            }
            return RecoveredToolCall(paramName, JsonObject(args))
        }
        return null
    }

    private fun parseJsonToolCall(obj: JsonObject): RecoveredToolCall? {
        val directName = stringField(obj, "name")
            ?: stringField(obj, "tool")
            ?: stringField(obj, "tool_name")
        if (directName != null) {
            val rawArgs = obj["arguments"] ?: obj["parameters"] ?: obj["args"] ?: obj["input"]
            val args = when (rawArgs) {
                is JsonObject -> rawArgs
                is JsonPrimitive -> parseJsonObjectOrNull(rawArgs.contentOrNull)
                else -> null
            } ?: JsonObject(emptyMap())
            return RecoveredToolCall(directName, args)
        }
        if (obj.size == 1) {
            val (key, value) = obj.entries.first()
            if (value is JsonObject && NAME_PATTERN.matches(key)) {
                return RecoveredToolCall(key, value)
            }
        }
        return null
    }

    private fun parseInvokeParameters(body: String): JsonObject {
        val args = LinkedHashMap<String, JsonElement>()
        for (match in PARAMETER_PATTERN.findAll(body)) {
            val key = match.groupValues[1].trim()
            if (key.isNotEmpty()) args[key] = jsonValueOrString(match.groupValues[2].trim())
        }
        return JsonObject(args)
    }
}

private const val MAX_TAG_LENGTH = 512
private const val MAX_BLOCK_TAG_LENGTH = 256

// 只收真正属于工具调用协议的标签；不再把 result / results / function / parameter 这类
// XML、文档、代码示例里很常见的标签名当成泄漏协议，否则正常回答会被大段吞掉。
private val MARKUP_TAG_NAMES = setOf(
    "tool_call", "tool_calls", "toolcall", "toolcalls",
    "invoke", "parameter",
    "tool_use", "tool_result",
    "function_call", "function_calls",
    "param_key", "param_value",
)

private val NAME_PATTERN = Regex("[A-Za-z_][A-Za-z0-9_\\-.]*")
private val DANGLING_NAME_PATTERN = Regex("^\\{\\s*\"([A-Za-z_][A-Za-z0-9_\\-.]*)\"?")
private val INVOKE_OPEN_PATTERN = Regex(
    "<[^<>]*\\binvoke\\b[^>]*\\bname\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>",
    RegexOption.IGNORE_CASE,
)
private val PARAMETER_PATTERN = Regex(
    "<[^<>]*\\bparameter\\b[^>]*\\bname\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)<\\s*/[^<>]*>",
    RegexOption.IGNORE_CASE,
)
private val PARAM_KEY_PATTERN = Regex("<[^<>]*param_key[^>]*>([\\s\\S]*?)<\\s*/[^<>]*>", RegexOption.IGNORE_CASE)
private val PARAM_VALUE_PATTERN = Regex("<[^<>]*param_value[^>]*>([\\s\\S]*?)<\\s*/[^<>]*>", RegexOption.IGNORE_CASE)

private fun isTagNameChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '_' || ch == ':' || ch == '-' || ch == '.' ||
        ch == '|' || ch == '\uFF5C' || ch == '\u2016'

private fun isMarkupTagName(raw: String): Boolean {
    val lower = raw.lowercase().trim('|', '\uFF5C', '\u2016')
    if (lower.isEmpty()) return false
    if (lower.contains("dsml")) return true
    val base = lower.substringAfterLast(':').substringAfterLast('\uFF5C').substringAfterLast('|')
    return base in MARKUP_TAG_NAMES
}

private fun stringField(obj: JsonObject, key: String): String? =
    (obj[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun parseJsonObjectOrNull(text: String?): JsonObject? {
    if (text.isNullOrBlank()) return null
    return runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
}

private fun jsonValueOrString(text: String): JsonElement =
    runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: JsonPrimitive(text)

private val TRAILING_TOOL_CALL_LABEL = Regex(
    "\\s*(?:tool\\s*call|工具调用)\\s*[:：]\\s*$",
    RegexOption.IGNORE_CASE,
)

/** 去掉文本末尾残留的「Tool Call:」标签（后面本来要跟的工具调用已被解析掉）。 */
internal fun trimTrailingToolCallLabel(text: String): String = TRAILING_TOOL_CALL_LABEL.replace(text) { "" }

/**
 * 非流式清理入口：把已经落库 / 展示出来的旧消息里泄漏的协议标记去掉。
 * 用于历史记录展示（新消息在流式解析阶段就已经清理过）。
 */
fun stripLeakedToolMarkup(text: String): String {
    if (text.isEmpty()) return text
    val filter = LeakedToolMarkupFilter(recoverCalls = false)
    val cleaned = (filter.feed(text) + filter.finish()).trimEnd()
    return if (filter.leakedMarkup) trimTrailingToolCallLabel(cleaned) else cleaned
}