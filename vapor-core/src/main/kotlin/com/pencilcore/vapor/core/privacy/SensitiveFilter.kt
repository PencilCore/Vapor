// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core.privacy

import java.text.Normalizer

/** 命中类型：给日志/提示用，不包含敏感原文。 */
data class SensitiveHit(val code: String, val label: String)

/**
 * 自动沉淀入库前的最后一道闸门：记忆、经验卡、技能草稿里一旦出现密码、验证码、证件号、
 * 银行卡号或 API Key，就不写入本地库，避免模型把聊天里的凭据顺手记下来。
 *
 * 只拦截「看起来是凭据/证件」的内容：普通手机号、地址、生日、家人称呼等照常放行；
 * 用户明确要求保存（手动新增、确认保存）时不经过这里。
 */
object SensitiveFilter {

    private val API_KEY_PATTERNS = listOf(
        Regex("""\bsk-[A-Za-z0-9_-]{20,}"""),
        Regex("""\bsk_(?:live|test)_[A-Za-z0-9]{16,}"""),
        Regex("""\b(?:AKIA|ASIA)[0-9A-Z]{16}\b"""),
        Regex("""\bAIza[0-9A-Za-z_-]{30,}"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{30,}"""),
        Regex("""\bgithub_pat_[A-Za-z0-9_]{30,}"""),
        Regex("""\bxox[baprs]-[A-Za-z0-9-]{10,}"""),
        Regex("""\bLTAI[0-9A-Za-z]{12,}"""),
        Regex("""\bglpat-[A-Za-z0-9_-]{20,}"""),
        Regex("""\bnpm_[A-Za-z0-9]{30,}"""),
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}"""),
        Regex("""\bBearer\s+[A-Za-z0-9._~+/=-]{20,}""", RegexOption.IGNORE_CASE),
    )

    private val PASSWORD_KEYWORD = Regex(
        """(?:支付密码|登录密码|交易密码|取款密码|密码|口令|安全码|passcode|passphrase|password|passwd|pwd)(?:\s*["'“”]?\s*[:：=,，]?\s*["'“”]?\s*|\s*(?:是|为|就是|is|was)\s*["'“”]?\s*)([A-Za-z0-9!@#$%^&*._\-]{4,64})""",
        RegexOption.IGNORE_CASE,
    )

    private val OTP_KEYWORD = Regex(
        """(?:短信验证码|验证码|校验码|动态码|verification\s*code|one[-\s]?time\s*code|otp)(?:\s*["'“”]?\s*[:：=,，]?\s*["'“”]?\s*|\s*(?:是|为|就是|is|was)\s*["'“”]?\s*)([A-Za-z0-9]{4,8})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    private val PIN_KEYWORD = Regex(
        """\b(?:pin|cvv|cvc|security\s*code)\b(?:\s*[:：=]?\s*|\s*(?:是|为|is|was)\s*)(\d{3,8})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val ID_CARD_18 = Regex(
        """(?<![0-9A-Za-z])[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9Xx](?![0-9A-Za-z])""",
    )

    private val CARD_CANDIDATE = Regex("""(?<!\d)(?:\d[ -]?){12,18}\d(?!\d)""")

    /** 返回命中的敏感类型；没有命中返回 null。 */
    fun hit(text: String?): SensitiveHit? {
        if (text.isNullOrBlank()) return null
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return hitApiKey(normalized)
            ?: hitStructured(normalized)
            ?: hitPasswordOrCode(normalized)
            ?: hitIdNumber(normalized)
            ?: hitCardNumber(normalized)
    }

    /** 依次检查多段文本（标题/摘要/步骤等）。 */
    fun hitAny(parts: Iterable<String?>): SensitiveHit? {
        for (part in parts) hit(part)?.let { return it }
        return null
    }

    fun hitAny(vararg parts: String?): SensitiveHit? = hitAny(parts.asIterable())

    /** 给界面/日志用的简短说明；没有命中返回 null。 */
    fun describe(parts: Iterable<String?>): String? =
        hitAny(parts)?.let { "内容里有${it.label}等敏感信息，已拦截未保存" }

    fun describe(vararg parts: String?): String? = describe(parts.asIterable())

    private fun hitApiKey(text: String): SensitiveHit? =
        if (API_KEY_PATTERNS.any { it.containsMatchIn(text) }) SensitiveHit("api_key", "API Key 或密钥")
        else null

    private fun hitStructured(text: String): SensitiveHit? {
        for (match in SecretFields.matches(text)) {
            val value = text.substring(match.start, match.end)
            if (isMaskedValue(value)) continue
            return when (match.prefix) {
                "PWD" -> SensitiveHit("password", "密码")
                "OTP" -> SensitiveHit("verification_code", "验证码")
                "KEY" -> SensitiveHit("api_key", "API Key 或密钥")
                "COOKIE" -> SensitiveHit("secret", "Cookie 或会话凭据")
                else -> SensitiveHit("secret", "Token 或密钥")
            }
        }
        return null
    }

    private fun hitPasswordOrCode(text: String): SensitiveHit? {
        for (match in PASSWORD_KEYWORD.findAll(text)) {
            if (!isMaskedValue(match.groupValues[1])) return SensitiveHit("password", "密码")
        }
        for (match in OTP_KEYWORD.findAll(text)) {
            if (!isMaskedValue(match.groupValues[1])) return SensitiveHit("verification_code", "验证码")
        }
        for (match in PIN_KEYWORD.findAll(text)) {
            if (!isMaskedValue(match.groupValues[1])) return SensitiveHit("password", "密码或安全码")
        }
        return null
    }

    private fun hitIdNumber(text: String): SensitiveHit? {
        for (match in ID_CARD_18.findAll(text)) {
            if (isValidIdCard18(match.value)) return SensitiveHit("id_number", "证件号")
        }
        return null
    }

    private fun hitCardNumber(text: String): SensitiveHit? {
        for (match in CARD_CANDIDATE.findAll(text)) {
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passLuhn(digits)) {
                return SensitiveHit("card_number", "银行卡号")
            }
        }
        return null
    }

    private fun isMaskedValue(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty()) return true
        if (value.contains('⟦')) return true
        return value.all { it in "*•·-_.xX…" }
    }
}
/** Luhn 校验（银行卡号 / 信用卡号）。 */
internal fun passLuhn(digits: String): Boolean {
    if (digits.isEmpty() || digits.any { !it.isDigit() }) return false
    var sum = 0
    var double = false
    for (i in digits.indices.reversed()) {
        var n = digits[i] - '0'
        if (double) {
            n *= 2
            if (n > 9) n -= 9
        }
        sum += n
        double = !double
    }
    return sum % 10 == 0
}

/** 18 位居民身份证号校验（格式 + GB 11643 校验位）。 */
internal fun isValidIdCard18(raw: String): Boolean {
    val id = raw.trim().uppercase()
    if (id.length != 18 || !Regex("""^[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dX]$""").matches(id)) return false
    val weights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    val map = "10X98765432"
    var sum = 0
    for (i in 0 until 17) sum += (id[i] - '0') * weights[i]
    return map[sum % 11] == id[17]
}
