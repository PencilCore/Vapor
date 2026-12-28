// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core.privacy

/**
 * 结构化凭据字段识别：JSON 键值、表单 / URL 参数、HTTP header（以及 YAML 风格的 `key: value`）。
 *
 * 只认「字段名像凭据」且值有内容的情况：字段名按 camelCase、下划线、连字符拆词后再匹配，
 * 例如 `access_token`、`apiKey`、`X-Api-Key`、`password` 都会命中，而 `author`、`keyword` 不会。
 * 供导出脱敏（[ExportRedactor]）与入库敏感过滤（[SensitiveFilter]）共用。
 */
internal object SecretFields {

    /** 一段需要脱敏的字段值范围：[start, end) 指向值本身，不含引号、`=`、头字段名。 */
    data class Match(val start: Int, val end: Int, val key: String, val prefix: String, val quoteValue: Boolean = false)

    // 只放高置信的凭据词：session / sid / auth / pin / signature 在代码、配置、日志里太常见
    //（json 的 "session": "main"、YAML 的 auth: required、签名函数参数等），无条件命中会大面积误遮。
    // 需要这些词时只在「密码 / 授权头 / URL 参数」这类明确上下文里遮，由 url_secret / password 等规则负责。
    private val SECRET_WORDS = setOf(
        "token", "secret", "password", "passwd", "pwd", "passcode", "passphrase",
        "sessionid", "authorization", "csrf", "xsrf", "csrftoken", "xsrftoken",
        "otp", "totp", "cookie", "credential", "credentials",
        "apikey", "accesskey", "secretkey", "clientsecret", "privatekey",
        "jwt", "bearer", "verifier", "pincode",
    )
    private val SECRET_COMPOUNDS = setOf(
        "apikey", "accesskey", "secretkey", "clientsecret", "privatekey",
        "sessionid", "csrftoken", "xsrftoken", "authkey",
    )
    private val CAMEL_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")
    private val WORD_SEPARATOR = Regex("[^A-Za-z0-9]+")

    /** 已有专门规则的 header，交给原规则处理（Bearer 保留前缀、Cookie 整段遮掉），这里不抢。 */
    private val SKIP_HEADERS = setOf("cookie", "set-cookie", "authorization", "proxy-authorization")

    // "password": "Abc12345"（值至少 4 个字符，允许转义字符）
    private val JSON_STRING = Regex("\"([A-Za-z0-9_.-]{1,80})\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\\\r\\n]){4,512})\"")
    // "password": 12345678（数字值）
    private val JSON_NUMBER = Regex("\"([A-Za-z0-9_.-]{1,80})\"\\s*:\\s*(-?\\d[0-9.eE+-]{3,31})")
    // X-Api-Key: abcdef123456 / password: Abc12345（行首，值限可见 ASCII，避免把「token: 请到设置页获取」这类说明误遮）
    private val HEADER_LINE = Regex("(?m)^[ \\t]*([A-Za-z][A-Za-z0-9-]{1,63})[ \\t]*:[ \\t]*([!-~]{4,1024})[ \\t]*$")
    // token=abcd1234 / session=abcdef123456（URL query、表单、key=value 文本）；值只吃可见 ASCII，
    // 遇到逗号、分号、竖线、中文标点或汉字即止，避免把 `auth=com.tencent.mm, retry=true` 里的包名
    // 或中文句子 `token=abc12345，请帮我查一下` 里的后半句话一起吞进凭据值。
    private val SECRET_VALUE_CHARS = "[!-~&&[^,;|'\"<>]]"
    private val PAIR_EQUALS = Regex("(?<![A-Za-z0-9_.-])([A-Za-z][A-Za-z0-9_.-]{0,47})=(${SECRET_VALUE_CHARS}{4,512})")

    private fun isBooleanOrNullLiteral(raw: String): Boolean =
        raw.lowercase() in setOf("true", "false", "null", "none", "nil", "undefined", "yes", "no")

    fun isSecretName(raw: String): Boolean {
        val words = words(raw)
        if (words.isEmpty()) return false
        if (words.any { it in SECRET_WORDS || it in SECRET_COMPOUNDS }) return true
        if (words.joinToString("") in SECRET_COMPOUNDS) return true
        for (i in 0 until words.size - 1) {
            if (words[i] + words[i + 1] in SECRET_COMPOUNDS) return true
        }
        return false
    }

    fun prefixFor(key: String): String {
        val words = words(key)
        val compact = words.joinToString("")
        return when {
            words.any { it == "password" || it == "passwd" || it == "pwd" || it == "passcode" || it == "passphrase" || it == "pin" || it == "pincode" } ||
                compact.contains("password") || compact.contains("passwd") -> "PWD"
            compact.contains("cookie") -> "COOKIE"
            compact.contains("otp") || compact.contains("totp") -> "OTP"
            compact.contains("jwt") -> "JWT"
            compact.contains("apikey") || compact.contains("accesskey") ||
                compact.contains("secretkey") || compact.contains("privatekey") -> "KEY"
            else -> "TOKEN"
        }
    }

    /** 扫描文本里的结构化凭据值，返回互不重叠的值范围。 */
    fun matches(text: String): List<Match> {
        if (text.isEmpty()) return emptyList()
        val found = ArrayList<Match>()
        for (m in JSON_STRING.findAll(text)) {
            val key = m.groupValues[1]
            if (isSecretName(key)) add(found, text, m.groups[2], key)
        }
        for (m in JSON_NUMBER.findAll(text)) {
            val key = m.groupValues[1]
            if (isSecretName(key)) add(found, text, m.groups[2], key, quoteValue = true)
        }
        for (m in HEADER_LINE.findAll(text)) {
            val key = m.groupValues[1]
            if (key.lowercase() in SKIP_HEADERS || !isSecretName(key)) continue
            add(found, text, m.groups[2], key)
        }
        for (m in PAIR_EQUALS.findAll(text)) {
            val key = m.groupValues[1]
            if (isSecretName(key)) add(found, text, m.groups[2], key)
        }
        return dropOverlaps(found)
    }

    /** 把命中的值替换为固定掩码（导出用，不可逆）。 */
    fun mask(text: String, replacement: String = "***"): String {
        val hits = matches(text)
        if (hits.isEmpty()) return text
        val sb = StringBuilder(text)
        hits.sortedByDescending { it.start }.forEach { sb.replace(it.start, it.end, replacement) }
        return sb.toString()
    }

    private fun add(out: MutableList<Match>, text: String, group: MatchGroup?, key: String, quoteValue: Boolean = false) {
        val range = group?.range ?: return
        if (range.isEmpty()) return
        // `auth=true` / `session=false` 这类开关的值不是凭据。
        if (isBooleanOrNullLiteral(text.substring(range.first, range.last + 1).trim())) return
        out += Match(range.first, range.last + 1, key, prefixFor(key), quoteValue)
    }

    private fun dropOverlaps(input: List<Match>): List<Match> {
        if (input.size <= 1) return input
        val sorted = input.sortedWith(compareBy<Match> { it.start }.thenByDescending { it.end - it.start })
        val kept = ArrayList<Match>(sorted.size)
        for (m in sorted) {
            if (kept.any { m.start < it.end && it.start < m.end }) continue
            kept += m
        }
        return kept
    }

    private fun words(raw: String): List<String> =
        raw.trim().trim('"', '\'').replace(CAMEL_BOUNDARY, "_").split(WORD_SEPARATOR)
            .map { it.lowercase() }
            .filter { it.isNotEmpty() }
}