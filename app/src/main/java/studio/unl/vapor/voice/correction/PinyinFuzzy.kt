// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.correction

import com.github.promeg.pinyinhelper.Pinyin
import info.debatty.java.stringsimilarity.NormalizedLevenshtein

/**
 * 拼音 + 字形混合相似度。
 *
 * 现成库：
 * - TinyPinyin：汉字转拼音（无声调、大写）
 * - java-string-similarity：NormalizedLevenshtein（0~1 的归一化编辑距离相似度）
 *
 * 拼音层在音节级别做带权编辑距离：声母/韵母的常见混淆（zh/z、ch/c、sh/s、n/l、f/h、
 * ang/an、eng/en、ing/in、iang/ian、uang/uan）按「近音」给较低代价，其余按拼写距离衰减。
 */
internal object PinyinFuzzy {

    private val normalizedLevenshtein = NormalizedLevenshtein()

    private val INITIALS = listOf(
        "zh", "ch", "sh",
        "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
        "j", "q", "x", "r", "z", "c", "s", "y", "w",
    )

    private val INITIAL_GROUPS = mapOf(
        "zh" to "z", "z" to "z",
        "ch" to "c", "c" to "c",
        "sh" to "s", "s" to "s",
        "n" to "l", "l" to "l",
        "f" to "h", "h" to "h",
        "r" to "l",
    )

    private val FINAL_GROUPS = mapOf(
        "iang" to "ian", "uang" to "uan",
        "ang" to "an", "eng" to "en", "ing" to "in",
    )

    private const val PUNCTUATION = "，。！？,.!?；;：:、\"'“”‘’（）()【】[]《》<>·~～…—－-"

    /** 去掉空白和标点，统一小写，用于字形相似度。 */
    fun normalizeText(text: String): String = buildString(text.length) {
        for (ch in text) {
            if (ch.isWhitespace() || PUNCTUATION.indexOf(ch) >= 0) continue
            append(ch.lowercaseChar())
        }
    }

    /** 把文本转成音节序列：汉字一字一音节，字母/数字按字符保留。 */
    fun syllables(text: String): List<String> {
        val out = ArrayList<String>(text.length)
        for (ch in text) {
            if (ch.isWhitespace() || PUNCTUATION.indexOf(ch) >= 0) continue
            if (Pinyin.isChinese(ch)) {
                val py = Pinyin.toPinyin(ch).trim().lowercase()
                if (py.isNotEmpty()) out += py
            } else if (ch.isLetterOrDigit()) {
                out += ch.lowercaseChar().toString()
            }
        }
        return out
    }

    /**
     * 综合相似度 = 0.78 × 拼音相似度 + 0.22 × 字形相似度。
     * 同音不同字（星图 / 新图）拼音 1.0、字形 0.5，综合 0.89，可自动纠正；
     * 读音差得多的（星图 / 星辰）会被压到阈值以下。
     */
    fun similarity(slotSyllables: List<String>, slot: String, candidate: String): Double {
        val pinyin = pinyinSimilarity(slotSyllables, syllables(candidate))
        val shape = normalizedLevenshtein.similarity(normalizeText(slot), normalizeText(candidate))
            .coerceIn(0.0, 1.0)
        return (0.78 * pinyin + 0.22 * shape).coerceIn(0.0, 1.0)
    }

    private fun pinyinSimilarity(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val n = a.size
        val m = b.size
        val dp = Array(n + 1) { DoubleArray(m + 1) }
        for (i in 0..n) dp[i][0] = i.toDouble()
        for (j in 0..m) dp[0][j] = j.toDouble()
        for (i in 1..n) {
            for (j in 1..m) {
                val substitute = dp[i - 1][j - 1] + (1.0 - syllableSimilarity(a[i - 1], b[j - 1]))
                val delete = dp[i - 1][j] + 1.0
                val insert = dp[i][j - 1] + 1.0
                dp[i][j] = minOf(substitute, delete, insert)
            }
        }
        return (1.0 - dp[n][m] / maxOf(n, m)).coerceIn(0.0, 1.0)
    }

    private fun syllableSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val (initA, finalA) = splitInitial(a)
        val (initB, finalB) = splitInitial(b)

        val initSim = when {
            initA == initB -> 1.0
            initA.isEmpty() || initB.isEmpty() -> 0.0
            INITIAL_GROUPS[initA] != null && INITIAL_GROUPS[initA] == INITIAL_GROUPS[initB] -> 0.88
            else -> 0.0
        }
        val finalSim = when {
            finalA == finalB -> 1.0
            else -> {
                val groupA = FINAL_GROUPS[finalA] ?: finalA
                val groupB = FINAL_GROUPS[finalB] ?: finalB
                if (groupA == groupB) 0.88
                else 0.45 * normalizedLevenshtein.similarity(finalA, finalB).coerceIn(0.0, 1.0)
            }
        }
        // 韵母对听感的影响通常更大，权重 0.6。
        return (0.4 * initSim + 0.6 * finalSim).coerceIn(0.0, 1.0)
    }

    private fun splitInitial(syllable: String): Pair<String, String> {
        for (initial in INITIALS) {
            if (syllable.length > initial.length && syllable.startsWith(initial)) {
                return initial to syllable.substring(initial.length)
            }
        }
        return "" to syllable
    }
}