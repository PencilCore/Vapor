// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.correction

import com.github.promeg.pinyinhelper.Pinyin
import kotlin.math.pow

/**
 * 启动器应用名（source = "app"）的权重：与用户自定义热词同处最高档（1.30），
 * 高于界面标签 / 草稿专名（1.05）和普通词条（1.0）——说「打开星图」时优先认成应用名，
 * 同音竞争时领先优势足够（margin ≥ 0.04）可以直接自动纠正。
 */
internal const val APP_LEXICON_WEIGHT = 1.30

/**
 * 语音识别（ASR）后的中文槽位纠错器。
 *
 * 设计原则：
 * 1. 只纠「槽位」——打开 App、发给联系人、搜索词这类实体位置，不整句改写；
 * 2. 先精确匹配，再做拼音 + 字形模糊匹配；
 * 3. 用自定义热词 + 当前界面清洗后的短标签 + 输入框草稿专名 + 最近已确认话语做动态词表和先验加权（前文索引）；
 * 4. 相似度或领先优势不够时只给候选（suggestions），不自动改字，交给用户确认。
 *
 * 用法：
 * ```
 * val corrector = AsrCorrector(apps.map { LexiconEntry(it) } + contacts.map { LexiconEntry(it, source = "contact") })
 * val result = corrector.correct(
 *     rawText = asrText,
 *     context = CorrectionContext(
 *         screenTexts = screenLabels,
 *         recentConfirmedTexts = confirmed.reversed(),
 *         userHotwords = hotwords,
 *         draftText = draft,
 *     ),
 * )
 * val textForInput = result.correctedText
 * val askUser = result.confirmationPrompt() // 非 null 时让模型/UI 先确认
 * ```
 *
 * 线程安全：无可变共享状态，可在任意线程调用。
 */
class AsrCorrector(
    private val lexicon: List<LexiconEntry> = emptyList(),
    private val config: CorrectionConfig = CorrectionConfig(),
) {

    fun correct(
        rawText: String,
        context: CorrectionContext = CorrectionContext(),
    ): CorrectionResult {
        if (rawText.isBlank()) return CorrectionResult(rawText, rawText, emptyList(), emptyList())
        val entries = buildEntries(context)
        if (entries.isEmpty()) return CorrectionResult(rawText, rawText, emptyList(), emptyList())

        val appliedWithSpans = ArrayList<AppliedSpan>()
        val suggestions = ArrayList<CorrectionSuggestion>()
        val usedRanges = ArrayList<IntRange>()

        for (slot in collectSlotMatches(rawText)) {
            val span = slot.coreStart until slot.coreEnd
            if (usedRanges.any { it.first <= span.last && span.first <= it.last }) continue

            when (val decision = decide(slot.rule, slot.core, entries)) {
                is Decision.Auto -> {
                    usedRanges += span
                    appliedWithSpans += AppliedSpan(slot, decision.candidate)
                }
                is Decision.Suggest -> {
                    usedRanges += span
                    suggestions += CorrectionSuggestion(slot.rule, slot.core, decision.candidates)
                }
                Decision.None -> Unit
            }
        }

        val builder = StringBuilder(rawText)
        appliedWithSpans.sortedByDescending { it.slot.coreStart }.forEach { item ->
            builder.replace(item.slot.coreStart, item.slot.coreEnd, item.candidate.text)
        }
        val applied = appliedWithSpans.sortedBy { it.slot.coreStart }.map { item ->
            AppliedCorrection(
                rule = item.slot.rule,
                original = item.slot.core,
                replacement = item.candidate.text,
                similarity = item.candidate.similarity,
                score = item.candidate.score,
                source = item.candidate.source,
            )
        }
        return CorrectionResult(
            rawText = rawText,
            correctedText = builder.toString(),
            applied = applied,
            suggestions = suggestions,
        )
    }

    // ---------------------------------------------------------------- 动态词表 / 前文索引

    private data class Entry(
        val text: String,
        val baseWeight: Double,
        val source: String,
        var weight: Double = baseWeight,
    )

    private fun buildEntries(context: CorrectionContext): List<Entry> {
        val merged = LinkedHashMap<String, Entry>()

        fun put(raw: String, weight: Double, source: String, maxLength: Int, forbidSentencePunct: Boolean) {
            val text = raw.trim()
            if (text.length !in 2..maxLength) return
            if (text.any { it.isWhitespace() }) return
            if (forbidSentencePunct && text.any { it in SENTENCE_PUNCTUATION }) return
            if (weight <= 0.0) return
            val existing = merged[text]
            if (existing == null || weight > existing.baseWeight) {
                merged[text] = Entry(text, weight, source)
            }
        }

        lexicon.forEach { put(it.text, it.weight, it.source, maxLength = 24, forbidSentencePunct = false) }
        // 用户自定义热词：权重明显高于静态词表，同音歧义时也能压过 App 名 / 界面标签自动纠错
        context.userHotwords.forEach { put(it, 1.30, "hotword", maxLength = 24, forbidSentencePunct = true) }
        // 当前界面（会话开始时的快照）的短标签：先清洗再按中英文配额截断，避免整屏文字把候选池冲垮
        val screenTerms = VoiceHotwordFilter.screenTerms(context.screenTexts)
        screenTerms.forEach { put(it, 1.05, "screen", maxLength = 16, forbidSentencePunct = true) }
        // 输入框草稿里出现的专名：用户正在打的词很可能马上就会念到
        VoiceHotwordFilter.draftTerms(context.draftText)
            .forEach { put(it, 1.05, "draft", maxLength = 24, forbidSentencePunct = true) }

        val screenTexts = context.screenTexts.map { it.trim() }.filter { it.isNotEmpty() }
        val draftText = context.draftText
        val recent = context.recentConfirmedTexts.take(MAX_RECENT_TURNS)

        for (entry in merged.values) {
            var bonus = 0.0
            if (screenTexts.any { it.contains(entry.text) }) bonus += SCREEN_MENTION_BONUS
            if (draftText.isNotEmpty() && draftText.contains(entry.text, ignoreCase = true)) {
                bonus += SCREEN_MENTION_BONUS
            }
            recent.forEachIndexed { index, previous ->
                if (previous.contains(entry.text)) {
                    bonus += RECENT_MENTION_BONUS * RECENT_DECAY.pow(index)
                }
            }
            entry.weight = entry.baseWeight + bonus
        }
        return merged.values.toList()
    }

    // ---------------------------------------------------------------- 槽位抽取

    private data class PendingSlot(
        val rule: String,
        val coreStart: Int,
        val coreEnd: Int,
        val core: String,
    )

    private data class AppliedSpan(val slot: PendingSlot, val candidate: ScoredCandidate)

    private fun collectSlotMatches(rawText: String): List<PendingSlot> {
        val result = ArrayList<PendingSlot>()
        for (clause in splitClauses(rawText)) {
            val clauseText = rawText.substring(clause.first, clause.last + 1)
            for (rule in SLOT_RULES) {
                for (match in rule.regex.findAll(clauseText)) {
                    val group = match.groups[1] ?: continue
                    val startLocal = group.range.first
                    val endLocal = group.range.last + 1
                    if (startLocal < 0 || endLocal <= startLocal) continue

                    val rawSlot = clauseText.substring(startLocal, endLocal)
                    var coreLength = rawSlot.length
                    val particle = TRAILING_PARTICLE.find(rawSlot)
                    if (particle != null && particle.range.first >= 2) coreLength = particle.range.first
                    if (coreLength < 2) continue

                    val core = rawSlot.substring(0, coreLength)
                    // 纯数字、纯英文交给原样透传，不做自动纠错
                    if (core.none { Pinyin.isChinese(it) }) continue

                    val coreStart = clause.first + startLocal
                    result += PendingSlot(rule.name, coreStart, coreStart + coreLength, core)
                }
            }
        }
        return result.sortedWith(compareBy({ it.coreStart }, { -(it.coreEnd - it.coreStart) }))
    }

    /** 按标点和「然后 / 接着 / 并且 / 顺便 / 另外」切分，分隔符本身原样保留。 */
    private fun splitClauses(text: String): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        var start = 0
        var i = 0
        while (i < text.length) {
            if (text[i] in CLAUSE_DELIMITERS) {
                if (i > start) ranges += start until i
                i++
                start = i
                continue
            }
            val conjunction = CONJUNCTIONS.firstOrNull { text.startsWith(it, i) }
            if (conjunction != null) {
                if (i > start) ranges += start until i
                i += conjunction.length
                start = i
                continue
            }
            i++
        }
        if (start < text.length) ranges += start until text.length
        return ranges.filter { text.substring(it.first, it.last + 1).isNotBlank() }
    }

    // ---------------------------------------------------------------- 打分与决策

    private sealed interface Decision {
        data class Auto(val rule: String, val candidate: ScoredCandidate) : Decision
        data class Suggest(val candidates: List<ScoredCandidate>) : Decision
        object None : Decision
    }

    private fun decide(rule: String, core: String, entries: List<Entry>): Decision {
        // 已经是词表里的标准词，不动
        if (entries.any { it.text == core }) return Decision.None
        val slotSyllables = PinyinFuzzy.syllables(core)
        if (slotSyllables.isEmpty()) return Decision.None

        data class Hit(val entry: Entry, val similarity: Double)

        val hits = ArrayList<Hit>()
        for (entry in entries) {
            if (entry.text.length < 2) continue
            val ratio = minOf(core.length, entry.text.length).toDouble() /
                maxOf(core.length, entry.text.length)
            if (ratio < MIN_LENGTH_RATIO) continue
            val similarity = PinyinFuzzy.similarity(slotSyllables, core, entry.text)
            if (similarity < config.minCandidateSimilarity) continue
            hits += Hit(entry, similarity)
        }
        if (hits.isEmpty()) return Decision.None

        val maxWeight = hits.maxOf { it.entry.weight }
        val scored = hits.map { hit ->
            val prior = (hit.entry.weight / maxWeight).coerceIn(0.0, 1.0)
            ScoredCandidate(
                text = hit.entry.text,
                similarity = hit.similarity,
                score = SIMILARITY_WEIGHT * hit.similarity + PRIOR_WEIGHT * prior,
                source = hit.entry.source,
            )
        }.sortedWith(
            compareByDescending<ScoredCandidate> { it.score }
                .thenByDescending { it.similarity }
                .thenByDescending { it.text.length },
        )

        val top = scored.first()
        val margin = if (scored.size > 1) top.score - scored[1].score else 1.0
        val autoApply = config.enableAutoApply &&
            top.similarity >= config.minAutoApplySimilarity &&
            top.score >= config.minAutoApplyScore &&
            margin >= config.minMargin
        return if (autoApply) {
            Decision.Auto(rule, top)
        } else {
            Decision.Suggest(scored.take(3))
        }
    }

    private data class SlotRule(val name: String, val regex: Regex)

    private companion object {
        const val MAX_RECENT_TURNS = 5
        const val SCREEN_MENTION_BONUS = 0.30
        const val RECENT_MENTION_BONUS = 0.35
        const val RECENT_DECAY = 0.8
        const val MIN_LENGTH_RATIO = 0.5

        const val SIMILARITY_WEIGHT = 0.82
        const val PRIOR_WEIGHT = 0.18

        const val SENTENCE_PUNCTUATION = "，。！？,.!?；;：:\n\r"
        const val CLAUSE_DELIMITERS = "，。！？,.!?；;：:\n\r"
        val CONJUNCTIONS = listOf("然后", "接着", "并且", "顺便", "另外")

        val TRAILING_PARTICLE = Regex("(?:吧|啊|呀|呢|吗|哦|嘛|啦|一下)+${'$'}")

        val SLOT_RULES = listOf(
            SlotRule(
                "OPEN_APP",
                Regex("""(?:打开|开启|启动|点开|进入|切换到|切到|转到|回到)\s*([^\s]{1,24})"""),
            ),
            SlotRule(
                "SEND_TO",
                Regex("""(?:发给|发送给|打给|拨给|发消息给|发信息给|打电话给)\s*([^\s]{1,16})"""),
            ),
            SlotRule(
                "SEND_TO",
                Regex("""给\s*([^\s]{1,16}?)(?=(?:发|打)(?:个)?(?:消息|信息|电话|语音))"""),
            ),
            SlotRule(
                "SEARCH",
                Regex("""(?:搜索一下|搜索|搜一下|搜一搜|查询|查一下|查一查)\s*([^\s]{1,24})"""),
            ),
            SlotRule(
                "PLAY",
                Regex("""(?:播放|放一首|放首|来一首|来首|听一下|听听)\s*([^\s]{1,24})"""),
            ),
            SlotRule(
                "NAVIGATE",
                Regex("""(?:导航到|导航去)\s*([^\s]{1,24})"""),
            ),
        )
    }
}