// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core.privacy

/**
 * 对话导出脱敏档位。导出是给用户拿去分享/备份的副本，所以一律用不可逆的 `***`。
 */
enum class ExportRedactionLevel(val label: String, val description: String) {
    /** 只遮凭据：密码、验证码、Token / Cookie / API Key、JSON 凭据字段等。 */
    Secrets("仅凭据", "遮掉密码、验证码、Token、Cookie、API Key 等"),

    /** 凭据 + 个人信息：再遮邮箱、手机号、证件号、银行卡号、地址、车牌、姓名标签与本地路径。 */
    SecretsAndPii("凭据 + 个人信息", "再遮掉邮箱、手机号、证件号、银行卡号、地址、车牌、姓名标签与本地路径"),
}

/**
 * 导出副本用的不可逆脱敏器（纯函数、无状态）。
 * 只处理字符串字段，不直接对整份 JSON 做正则替换，避免破坏 JSON 结构。
 */
object ExportRedactor {
    private const val MASK = "***"

    private val TOKEN_PATTERNS = listOf(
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
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----"""),
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}"""),
        Regex("""\bBearer\s+[A-Za-z0-9._~+/=-]{20,}""", RegexOption.IGNORE_CASE),
    )

    private val COOKIE_HEADER = Regex("""(?im)^([ \t]*(?:cookie|set-cookie)[ \t]*:[ \t]*)([^\r\n]+)""")
    private val AUTH_HEADER = Regex("""(?im)^([ \t]*(?:proxy-)?authorization[ \t]*:[ \t]*)([^\r\n]+)""")

    private val PASSWORD_RULE = Regex(
        """((?:支付密码|登录密码|交易密码|取款密码|密码|口令|安全码|passcode|passphrase|password|passwd|pwd)(?:\s*["'“”]?\s*[:：=,，]?\s*["'“”]?\s*|\s*(?:是|为|就是|is|was)\s*["'“”]?\s*))([A-Za-z0-9!@#$%^&*._\-]{4,64})""",
        RegexOption.IGNORE_CASE,
    )

    private val OTP_RULE = Regex(
        """((?:短信验证码|验证码|校验码|动态码|verification\s*code|one[-\s]?time\s*code|otp)(?:\s*["'“”]?\s*[:：=,，]?\s*["'“”]?\s*|\s*(?:是|为|就是|is|was)\s*["'“”]?\s*))([A-Za-z0-9]{4,8})(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE,
    )

    private val PIN_RULE = Regex(
        """(\b(?:pin|cvv|cvc|security\s*code)\b(?:\s*[:：=]?\s*|\s*(?:是|为|is|was)\s*))(\d{3,8})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val EMAIL = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_CN = Regex("""(?<!\d)1[3-9]\d(?:[ -]?\d{4}){2}(?!\d)""")
    private val PHONE_INTL = Regex("""(?<![\w+])\+\d[\d ()-]{7,}\d""")
    private val PRIVATE_PATH = Regex("""(?<![\w])(?:/data/user/\d+/|/storage/emulated/\d+/|/sdcard/|/storage/self/primary/)[^\s"'<>]+""")
    private val ID_CARD_18 = Regex("""(?<![0-9A-Za-z])[1-9]\d{5}(?:19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9Xx](?![0-9A-Za-z])""")
    private val CARD_CANDIDATE = Regex("""(?<!\d)(?:\d[ -]?){12,18}\d(?!\d)""")
    private val PLATE_CN = Regex("""[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领][A-Z][A-Z0-9]{4,6}""")
    private val ADDRESS_CN = Regex(
        """(?:[\u4e00-\u9fa5]{2,8}(?:省|自治区))?(?:[\u4e00-\u9fa5]{2,8}(?:市|自治州|盟))?(?:[\u4e00-\u9fa5]{2,8}(?:区|县|旗))?[\u4e00-\u9fa5]{0,10}(?:路|街|大道|巷|弄|胡同)[\u4e00-\u9fa5\dA-Za-z-]{0,20}\d+号(?:[\u4e00-\u9fa5\dA-Za-z-]{1,8}(?:栋|幢|单元|层|室|楼)){0,5}""",
    )
    private val NAME_LABEL = Regex("""((?:姓名|名字|联系人|收件人|收货人|客户名)\s*[:：]\s*)([\u4e00-\u9fa5·]{2,8})""")

    /**
     * 按档位脱敏一段文本。对已经导出过（`***`）的文本再次调用是稳定的。
     */
    fun apply(text: String, level: ExportRedactionLevel = ExportRedactionLevel.Secrets): String {
        if (text.isEmpty()) return text
        var out = maskSecrets(text)
        if (level == ExportRedactionLevel.SecretsAndPii) out = maskPii(out)
        return out
    }

    /** 可空字符串的便捷版本（JSON 字段为 null 时保持 null）。 */
    fun applyNullable(text: String?, level: ExportRedactionLevel): String? =
        if (text == null) null else apply(text, level)

    private fun maskSecrets(input: String): String {
        var out = maskStructuredValues(input)
        TOKEN_PATTERNS.forEach { pattern -> out = pattern.replace(out, MASK) }
        out = COOKIE_HEADER.replace(out) { "${it.groupValues[1]}$MASK" }
        out = AUTH_HEADER.replace(out) { "${it.groupValues[1]}$MASK" }
        out = PASSWORD_RULE.replace(out) { "${it.groupValues[1]}$MASK" }
        out = OTP_RULE.replace(out) { "${it.groupValues[1]}$MASK" }
        out = PIN_RULE.replace(out) { "${it.groupValues[1]}$MASK" }
        return out
    }

    private fun maskStructuredValues(input: String): String {
        val hits = SecretFields.matches(input)
            .filterNot { isMasked(input.substring(it.start, it.end)) }
            .sortedByDescending { it.start }
        if (hits.isEmpty()) return input
        val sb = StringBuilder(input)
        hits.forEach { match ->
            val replacement = if (match.quoteValue) "\"$MASK\"" else MASK
            sb.replace(match.start, match.end, replacement)
        }
        return sb.toString()
    }

    private fun maskPii(input: String): String {
        var out = EMAIL.replace(input, MASK)
        out = PHONE_CN.replace(out, MASK)
        out = PHONE_INTL.replace(out, MASK)
        out = PRIVATE_PATH.replace(out, MASK)
        out = maskIdAndCards(out)
        out = PLATE_CN.replace(out, MASK)
        out = NAME_LABEL.replace(out) { "${it.groupValues[1]}$MASK" }
        out = ADDRESS_CN.replace(out, MASK)
        return out
    }

    private fun maskIdAndCards(input: String): String {
        val ranges = ArrayList<IntRange>()
        ID_CARD_18.findAll(input).forEach { match ->
            if (isValidIdCard18(match.value)) ranges += match.range
        }
        CARD_CANDIDATE.findAll(input).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passLuhn(digits)) ranges += match.range
        }
        if (ranges.isEmpty()) return input
        val chosen = ArrayList<IntRange>()
        ranges.sortedWith(compareBy<IntRange> { it.first }.thenByDescending { it.last - it.first }).forEach { range ->
            if (chosen.none { range.first <= it.last && it.first <= range.last }) chosen += range
        }
        val sb = StringBuilder(input)
        chosen.sortedByDescending { it.first }.forEach { range -> sb.replace(range.first, range.last + 1, MASK) }
        return sb.toString()
    }

    private fun isMasked(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty()) return true
        return value.all { it in "*•·-_.xX…" }
    }
}