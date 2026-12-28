// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import com.pencilcore.vapor.data.ExperienceRecord
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/** 一次任务回合的摘要输入：用户请求 + 最终回答 + 工具调用行（自动化 · 经验提炼用）。 */
data class ExperienceTurnInput(
    val userText: String,
    val assistantText: String,
    val toolLines: List<String> = emptyList(),
)

/** 召回打分结果：经验卡 + 相似度分数 + 可选的分数明细（调试 / experience_search 用）。 */
internal data class ExperienceHit(
    val record: ExperienceRecord,
    val score: Float,
    val detail: ExperienceScoreDetail? = null,
)

/** 一次打分的完整明细：各字段覆盖度、加分项、状态触发、各惩罚系数与最终分。 */
internal data class ExperienceScoreDetail(
    val titleCov: Float = 0f,
    val keywordCov: Float = 0f,
    val triggerCov: Float = 0f,
    val bodyCov: Float = 0f,
    val titleBonus: Float = 0f,
    val keywordBonus: Float = 0f,
    val actionConflict: Boolean = false,
    /** 命中的当前界面/应用提示（如「示例应用」/「com.example.app」）；未命中为 null。 */
    val stateHit: String? = null,
    /** 状态触发带来的加分（绝对值）。 */
    val stateBoost: Float = 0f,
    val prePenalty: Float = 0f,
    val statusFactor: Float = 1f,
    val failFactor: Float = 1f,
    val protocolFactor: Float = 1f,
    val staleFactor: Float = 1f,
    val finalScore: Float = 0f,
) {
    /** 人类可读的一行分数解释，例如「title 82%, keyword 90%, state[示例应用] +0.06, needs_review ×0.60 → 0.67」。 */
    fun explain(): String = buildString {
        append("title ").append(pct(titleCov))
        append(", keyword ").append(pct(keywordCov))
        append(", trigger ").append(pct(triggerCov))
        append(", body ").append(pct(bodyCov))
        if (titleBonus > 0f) append(", titleExact +").append(dec(titleBonus))
        if (keywordBonus > 0f) append(", keywordHit +").append(dec(keywordBonus))
        if (actionConflict) append(", actionMismatch ×0.35")
        if (stateHit != null) append(", state[").append(stateHit).append("] +").append(dec(stateBoost))
        if (statusFactor < 1f) append(", needs_review ×").append(dec(statusFactor))
        if (failFactor < 1f) append(", failCount ×").append(dec(failFactor))
        if (protocolFactor < 1f) append(", outdatedAdvice ×").append(dec(protocolFactor))
        if (staleFactor < 1f) append(", stale ×").append(dec(staleFactor))
        append(" → ").append(dec(finalScore))
    }

    private fun pct(v: Float): String = "${(v.coerceIn(0f, 1f) * 100).toInt()}%"
    private fun dec(v: Float): String = String.format(Locale.US, "%.2f", v)
}

/** 召回候选：卡片 + 分数 + 明细（供 [ExperienceText.selectRecalls] 统一决定哪些过线）。 */
internal data class ExperienceScored(
    val record: ExperienceRecord,
    val score: Float,
    val detail: ExperienceScoreDetail? = null,
)

/**
 * 自动化 · 经验库的纯文本逻辑：召回打分、去重相似度、提炼输入摘要。
 * 不依赖 Android / Room，方便单测覆盖。
 *
 * 召回打分（v2）的核心是「按内容覆盖度匹配」而不是「整句分词比重合」：
 * - 查询和卡片文本先做同义词归一（热搜/榜单/排行 → 热榜、定价/费用 → 价格、启动/进入 → 打开 …）与口语填充词剔除；
 * - 中文用最长公共子串覆盖查询内容（避免「我打 / 开知 / 乎热」这类跨词二元组噪声稀释分数），最长 8 字；
 * - 标题权重最高，关键词与触发次之，正文步骤只作弱辅助；
 * - 泛词（打开、查看、搜索、设置、列表…）只按 0.6 折算；某片段在库里出现的卡片越多，权重越低（轻量 IDF）；
 * - 查询里有明确动作（安装 / 导出 / 删除 …）而卡片核心完全没有该动作时大幅降权，避免「提到虚拟屏就召回虚拟屏搜索卡」；
 * - 最终分数落在 0~1。默认参考阈值 0.50（仅打分 / experience_search 排序参考；是否注入由用户在经验库手动勾选决定）。
 */
internal object ExperienceText {
    /** 经验卡的最低置信度参考线：低于它的卡在检索里降权并转待复核；手动注入由用户自行决定，不受此限。 */
    const val MIN_RECALL_CONFIDENCE = 0.5f
    /** 经验卡超过这个时间没更新视为可能过期：打分时醒目标注并降权。 */
    const val STALE_AFTER_MS = 30L * 24 * 60 * 60 * 1000L
    /** 同一张卡连续失败达到这个次数就转待复核。 */
    const val MAX_RECALL_FAIL_STREAK = 2
    private const val STALE_SCORE_FACTOR = 0.85f
    private const val MAX_MATCH_LEN = 8

    /** 步骤里的坐标片段：括号坐标 (123,456) / （123，456）与 x=123 y=456 形式。坐标随界面变化而失效，不能写进经验卡。 */
    private val COORD_PARENS = Regex("[（(]\\s*\\d{1,4}\\s*[,，]\\s*\\d{1,4}\\s*[)）]")
    private val COORD_XY = Regex("(?i)\\bx\\s*=\\s*\\d{1,4}\\s*[,，]?\\s*y\\s*=\\s*\\d{1,4}")
    private val BARE_ACTION_ONLY = setOf("tap", "click", "点击", "点按", "swipe", "滑动", "滑屏", "坐标")

    private val asciiWord = Regex("[a-z0-9_]{2,}")
    private val cjkRun = Regex("[\\u4e00-\\u9fff]+")
    private val stopTokens = setOf(
        "怎么", "如何", "什么", "可以", "帮我", "一下", "这个", "那个", "我的", "你帮", "请帮",
        "我想", "然后", "一个", "我们", "你们", "的是", "了吗", "还是", "就是", "不是", "有没",
        "没有", "现在", "刚才", "之前", "以后", "需要", "应该", "怎样", "哪些", "哪个", "为什么",
    )
    private val weakChars = "的了吗呢我你他她它这那是在有和就都也把吧啊呀哦嗯么个请帮想要能会吗哈"

    // ---- 同义词归一 / 填充词 / 泛词 ----

    private val synonymRules: List<Pair<Regex, String>> = buildList {
        fun group(words: List<String>, canonical: String) {
            words.sortedByDescending { it.length }.forEach { word ->
                val ascii = word.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }
                val pattern = if (ascii) "(?<![a-z0-9_])${Regex.escape(word)}(?![a-z0-9_])" else Regex.escape(word)
                add(Regex(pattern, RegexOption.IGNORE_CASE) to " $canonical ")
            }
        }
        group(listOf("热榜", "热搜", "榜单", "排行榜", "排行", "排名", "热门"), "热榜")
        group(listOf("定价", "价格", "价钱", "费用", "收费", "资费", "花费"), "价格")
        group(listOf("搜一下", "搜一搜", "搜搜", "搜下", "查找", "检索"), "搜索")
        group(listOf("启动", "点开", "开启", "进入"), "打开")
        group(listOf("命令行", "shell", "bash", "termux", "terminal"), "终端")
        group(listOf("虚拟屏幕", "虚拟显示"), "虚拟屏")
        group(listOf("配置", "setting", "config"), "设置")
    }
    /** 「搜一下」「搜B站」里的单字「搜」也归一为「搜索」（已经是「搜索」的不动）。 */
    private val singleSearch = Regex("搜(?!索)")

    private val fillerRegex = Regex(
        listOf(
            "帮我", "请帮", "你帮", "帮忙", "麻烦", "我想", "我要", "给我", "看一下", "看下", "看看", "一下",
            "这个", "那个", "什么", "怎么", "如何", "能不能", "可不可以", "可以", "然后", "现在", "刚才", "一个",
            "我们", "你们",
        ).sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) },
    )

    /** 泛词：单独命中它们不足以说明卡片与任务相关，按 0.6 折算。 */
    private val genericWords: Set<String> = setOf(
        "打开", "查看", "看看", "搜索", "设置", "修改", "点击", "输入", "返回", "进入", "退出", "关闭", "保存", "删除",
        "确认", "取消", "选择", "使用", "调用", "获取", "读取", "显示", "出现", "提示", "需要", "用户", "要求", "进行",
        "完成", "操作", "任务", "步骤", "界面", "页面", "内容", "信息", "工具", "功能", "应用", "手机", "设备", "当前",
        "目标", "结果", "时候", "问题", "方法", "方式", "情况", "列表", "条目", "数据", "文字", "文本", "文件", "系统",
        "状态", "过程",
    )
    private val genericSorted = genericWords.sortedByDescending { it.length }

    /** 明确动作：查询里有、卡片核心完全没有时视为「不是同一件事」，大幅降权。 */
    private val strongActions = listOf(
        "安装", "卸载", "导出", "导入", "发送", "删除", "下载", "上传", "录制", "截图", "导航", "翻译", "总结", "分享",
        "登录", "注册", "支付", "购买", "播放", "打车", "点餐", "扫码", "拨号", "闹钟", "提醒",
    )

    // ---- 轻量分词（保留给相似度/测试用） ----

    /** 轻量分词：ASCII 单词 + 中文二元组（单字成词），过滤常见虚词组合。 */
    fun tokens(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val lower = text.lowercase()
        val out = LinkedHashSet<String>()
        asciiWord.findAll(lower).forEach { match -> out += match.value }
        cjkRun.findAll(lower).forEach { match ->
            val run = match.value
            if (run.length == 1) {
                if (run[0] !in weakChars) out += run
            } else {
                for (i in 0 until run.length - 1) {
                    val bigram = run.substring(i, i + 2)
                    if (bigram in stopTokens) continue
                    if (bigram[0] in weakChars && bigram[1] in weakChars) continue
                    out += bigram
                }
            }
        }
        return out
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return if (union == 0) 0f else inter.toFloat() / union.toFloat()
    }

    // ---- 规范化与匹配原语 ----

    /** 小写 + 同义词归一（搜索结果与卡片文本走同一套规则，保证两边可比）。 */
    internal fun canonicalize(text: String): String {
        if (text.isBlank()) return ""
        var out = text.lowercase()
        for ((regex, canonical) in synonymRules) {
            out = regex.replace(out, canonical)
        }
        return singleSearch.replace(out, "搜索")
    }

    /** 查询文本：归一化后再去掉「帮我 / 一下 / 看看」这类口语填充词。 */
    private fun cleanQuery(query: String): String = fillerRegex.replace(canonicalize(query), " ")

    private fun isGeneric(sub: String): Boolean {
        var rest = sub
        for (word in genericSorted) {
            if (word.length >= 2) rest = rest.replace(word, "")
        }
        return rest.all { it in weakChars || it == ' ' || it == '_' }
    }

    /** 中文按「最长公共子串」贪心覆盖查询内容，返回 (片段, 长度) 列表；不足 2 字的不算命中。 */
    private fun longestMatches(q: String, field: String): List<Pair<String, Int>> {
        if (q.isEmpty() || field.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        var i = 0
        val n = q.length
        while (i < n) {
            var best = 0
            val maxLen = minOf(MAX_MATCH_LEN, n - i)
            for (len in maxLen downTo 2) {
                if (field.contains(q.substring(i, i + len))) {
                    best = len
                    break
                }
            }
            if (best >= 2) {
                out += q.substring(i, i + best) to best
                i += best
            } else {
                i += 1
            }
        }
        return out
    }

    private fun isWordChar(c: Char): Boolean = c in 'a'..'z' || c in '0'..'9' || c == '_'

    /** ASCII 词按整词命中（eta 不会命中 meta / beta）。 */
    private fun asciiHit(tok: String, field: String): Boolean {
        var from = 0
        while (true) {
            val idx = field.indexOf(tok, from)
            if (idx < 0) return false
            val beforeOk = idx == 0 || !isWordChar(field[idx - 1])
            val end = idx + tok.length
            val afterOk = end >= field.length || !isWordChar(field[end])
            if (beforeOk && afterOk) return true
            from = idx + 1
        }
    }

    private fun cjkMass(text: String): Int {
        var mass = 0
        for (c in text) {
            if (c in '\u4e00'..'\u9fff' && c !in weakChars) mass += 1
        }
        return mass
    }

    // ---- 打分索引（一次召回构建一次） ----

    internal data class CanonicalCard(
        val id: String,
        val title: String,
        val keywords: List<String>,
        val keywordsText: String,
        val trigger: String,
        val body: String,
        val rawTitle: String,
    )

    internal class ExperienceScoreIndex(val cards: List<CanonicalCard>) {
        private val count = cards.size.coerceAtLeast(1)
        private val idfCache = HashMap<String, Float>()

        /** 片段在库里的出现程度：出现卡片越多越普通，权重越低；范围约 0.75~1.25。 */
        fun idfBoost(sub: String): Float {
            idfCache[sub]?.let { return it }
            var df = 0
            for (card in cards) {
                if (sub in card.title || sub in card.keywordsText || sub in card.trigger || sub in card.body) df += 1
            }
            val idf = ln(1.0 + count.toDouble() / (1 + df)) / ln(1.0 + count)
            val boost = (0.75 + 0.5 * idf).toFloat()
            idfCache[sub] = boost
            return boost
        }
    }

    private fun canonicalCard(record: ExperienceRecord): CanonicalCard {
        val keywords = record.keywords.map { canonicalize(it).trim() }.filter { it.isNotEmpty() }
        val body = canonicalize(
            buildString {
                append(record.preconditions.orEmpty())
                append(' ')
                append(record.steps.joinToString(" "))
                append(' ')
                append(record.pitfalls.joinToString(" "))
                append(' ')
                append(record.verification.orEmpty())
            },
        )
        return CanonicalCard(
            id = record.id,
            title = canonicalize(record.title),
            keywords = keywords,
            keywordsText = keywords.joinToString(" "),
            trigger = canonicalize(record.trigger),
            body = body,
            rawTitle = record.title,
        )
    }

    internal fun buildIndex(records: List<ExperienceRecord>): ExperienceScoreIndex =
        ExperienceScoreIndex(records.map { canonicalCard(it) })

    // ---- 召回打分 ----

    private fun fieldCoverage(
        field: String,
        qRuns: List<String>,
        qAscii: List<String>,
        index: ExperienceScoreIndex,
    ): Float {
        if (field.isEmpty()) return 0f
        var matched = 0f
        for (run in qRuns) {
            for ((sub, len) in longestMatches(run, field)) {
                val factor = if (isGeneric(sub)) 0.60f else 1.0f
                matched += len * factor * index.idfBoost(sub)
            }
        }
        for (tok in qAscii) {
            if (asciiHit(tok, field)) {
                matched += 2.0f * (if (tok in genericWords) 0.5f else 1.0f)
            }
        }
        return matched
    }

    /** 当前虚拟屏/前台应用命中卡片时，按剩余空间的比例加权（0.2 = 向 1 靠近 20%）。 */
    const val STATE_MATCH_BOOST = 0.20f
    /** 略低于绝对阈值时的相对兜底：最低可到 minScore × 0.84（默认 0.50 → 0.42）。 */
    const val RELAX_FLOOR_FACTOR = 0.84f
    /** 相对兜底要求 top1 至少领先第二名这么多分，避免「两张都差不多」时瞎猜。 */
    const val RELAX_MARGIN = 0.08f

    private fun matchStateHint(stateHints: List<String>, record: ExperienceRecord, card: CanonicalCard): String? {
        if (stateHints.isEmpty()) return null
        val declared = record.appHints.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val text = buildString {
            append(record.title).append(' ')
            append(record.trigger).append(' ')
            append(record.keywords.joinToString(" ")).append(' ')
            append(record.preconditions.orEmpty()).append(' ')
            append(record.steps.joinToString(" ")).append(' ')
            append(record.pitfalls.joinToString(" ")).append(' ')
            append(record.verification.orEmpty())
        }.lowercase(Locale.ROOT)
        for (hintRaw in stateHints) {
            val hint = hintRaw.trim().lowercase(Locale.ROOT)
            if (hint.length < 2) continue
            val hintAscii = isAsciiText(hint)
            val declaredHit = declared.any { app ->
                val appAscii = isAsciiText(app)
                when {
                    app == hint -> true
                    // 中文应用名允许包含关系（「示例应用」与「示例应用专业版」）；ASCII 包名/应用名只认整词相等，避免 eta/beta 误配。
                    !hintAscii || !appAscii -> app.contains(hint) || hint.contains(app)
                    else -> false
                }
            }
            if (declaredHit) return hintRaw.trim()
            if (hintAscii) {
                if (asciiHit(hint, text)) return hintRaw.trim()
            } else if (text.contains(hint)) {
                return hintRaw.trim()
            }
            // 卡片文本里可能只写了应用名（如「示例应用」），而状态提示是包名：用 card 的规范化文本再兜底一次。
            if (hintAscii && hint.count { it == '.' } >= 1) {
                val last = hint.substringAfterLast('.').takeIf { it.length >= 4 }
                if (last != null && !last.all(Char::isDigit) && asciiHit(last, text)) return hintRaw.trim()
            }
        }
        return null
    }

    private fun isAsciiText(text: String): Boolean = text.all { it.code < 128 }

    /**
     * 单张卡的完整打分（含明细）。[stateHints] 是当前界面状态提示（本会话虚拟屏/前台应用的包名与应用名）；
     * [now] 非 null 时同时计算过期降权（检索 / 打分用）。
     */
    internal fun evaluate(
        query: String,
        record: ExperienceRecord,
        index: ExperienceScoreIndex,
        stateHints: List<String> = emptyList(),
        now: Long? = null,
    ): ExperienceScoreDetail {
        if (query.isBlank() || record.status == "archived") return ExperienceScoreDetail()
        val card = index.cards.firstOrNull { it.id == record.id } ?: canonicalCard(record)
        val canonicalQuery = canonicalize(query)
        val cleaned = fillerRegex.replace(canonicalQuery, " ")
        val qRuns = cjkRun.findAll(cleaned).map { it.value }.filter { run -> run.any { it !in weakChars } }.toList()
        val qAscii = asciiWord.findAll(cleaned).map { it.value }.filter { !it.all(Char::isDigit) }.toList()
        val queryMass = cjkMass(cleaned) + 2 * qAscii.size
        if (queryMass == 0) return ExperienceScoreDetail()
        val mass = queryMass.toFloat()

        val titleCov = (fieldCoverage(card.title, qRuns, qAscii, index) / mass).coerceAtMost(1f)
        val keywordCov = (fieldCoverage(card.keywordsText, qRuns, qAscii, index) / mass).coerceAtMost(1f)
        val triggerCov = (fieldCoverage(card.trigger, qRuns, qAscii, index) / mass).coerceAtMost(1f)
        val bodyCov = (fieldCoverage(card.body, qRuns, qAscii, index) / mass).coerceAtMost(1f)

        // 标题是卡片最凝练的主题，关键词/触发次之；正文步骤只做弱辅助。
        val coreCov = maxOf(titleCov, keywordCov * 0.92f, triggerCov * 0.72f)

        var titleBonus = 0f
        var keywordBonus = 0f
        val lowerQuery = query.lowercase()
        if (card.rawTitle.length in 3..24 && lowerQuery.contains(card.rawTitle.lowercase())) titleBonus += 0.25f
        if (card.keywords.any { it.length >= 2 && it in canonicalQuery }) keywordBonus += 0.12f

        var raw = coreCov + 0.15f * bodyCov + titleBonus + keywordBonus

        // 明确动作对不上：例如查询「安装 apk 到虚拟屏」，卡片核心只讲「打开 App 并搜索」→ 不是同一件事。
        val queryActions = strongActions.filter { it in canonicalQuery }
        var actionConflict = false
        if (queryActions.isNotEmpty()) {
            val cardCore = card.title + " " + card.keywordsText + " " + card.trigger
            if (queryActions.none { it in cardCore }) {
                raw *= 0.35f
                actionConflict = true
            }
        }
        raw = raw.coerceIn(0f, 1f)

        // 当前界面状态触发（类似 OpenHands 的 PathTrigger）：命中的是「上下文先验」，按剩余空间加权，文本完全不沾边时仍为 0。
        val stateHit = matchStateHint(stateHints, record, card)
        val stateBoost = if (stateHit != null) (1f - raw) * STATE_MATCH_BOOST else 0f
        val prePenalty = (raw + stateBoost).coerceIn(0f, 1f)

        val statusFactor = if (record.status == "needs_review") 0.6f else 1f
        val failFactor = if (record.failCount > 0) 0.85f else 1f
        // 卡片里写着「每次动作前重新 ui / 截图确认」这类与当前工具协议冲突的旧建议：降权，减少被主动检索到。
        val protocolFactor = if (hasProtocolConflictAdvice(record)) 0.5f else 1f
        val staleFactor = if (now != null && prePenalty > 0f && isStale(record, now)) STALE_SCORE_FACTOR else 1f

        val finalScore = (prePenalty * statusFactor * failFactor * protocolFactor * staleFactor).coerceIn(0f, 1f)
        return ExperienceScoreDetail(
            titleCov = titleCov,
            keywordCov = keywordCov,
            triggerCov = triggerCov,
            bodyCov = bodyCov,
            titleBonus = titleBonus,
            keywordBonus = keywordBonus,
            actionConflict = actionConflict,
            stateHit = stateHit,
            stateBoost = stateBoost,
            prePenalty = prePenalty,
            statusFactor = statusFactor,
            failFactor = failFactor,
            protocolFactor = protocolFactor,
            staleFactor = staleFactor,
            finalScore = finalScore,
        )
    }

    /** 当前提问与一条经验卡的相关度（0~1）。[library] 用于计算片段在库里的稀有度，默认只含这一条卡。 */
    fun score(
        query: String,
        record: ExperienceRecord,
        library: List<ExperienceRecord> = listOf(record),
        stateHints: List<String> = emptyList(),
    ): Float = evaluate(query, record, buildIndex(library), stateHints, null).finalScore

    internal fun score(query: String, record: ExperienceRecord, index: ExperienceScoreIndex): Float =
        evaluate(query, record, index, emptyList(), null).finalScore

    /** 旧自动召回资格判定（打分 / 单测沿用；现在是否注入由用户手动勾选，不受此限）。 */
    fun recallEligible(record: ExperienceRecord): Boolean =
        record.status == "active" &&
            record.confidence >= MIN_RECALL_CONFIDENCE &&
            record.failCount < MAX_RECALL_FAIL_STREAK &&
            !hasProtocolConflictAdvice(record)

    /** 卡片是否还在教「每次动作前重新 ui / 截图确认」这类与当前工具协议冲突的旧流程。 */
    fun hasProtocolConflictAdvice(record: ExperienceRecord): Boolean =
        record.steps.any { isProtocolConflictAdvice(it) } || record.pitfalls.any { isProtocolConflictAdvice(it) }

    /** 经验卡是否可能过期（超过 [STALE_AFTER_MS] 没更新）。 */
    fun isStale(record: ExperienceRecord, now: Long = System.currentTimeMillis()): Boolean =
        now - record.updatedAt > STALE_AFTER_MS

    /** 打分辅助：在 [score] 基础上对可能过期的卡降权（并标注「可能过期」）。 */
    fun recallScore(
        query: String,
        record: ExperienceRecord,
        now: Long = System.currentTimeMillis(),
        library: List<ExperienceRecord> = listOf(record),
        stateHints: List<String> = emptyList(),
    ): Float = recallScore(query, record, now, buildIndex(library), stateHints)

    internal fun recallScore(
        query: String,
        record: ExperienceRecord,
        now: Long,
        index: ExperienceScoreIndex,
        stateHints: List<String> = emptyList(),
    ): Float = evaluate(query, record, index, stateHints, now).finalScore

    /**
     * 召回挑选规则（纯函数，旧自动召回逻辑与单测沿用；现在是否注入由用户在经验库手动勾选）。
     * - 有卡达到绝对阈值 minScore → 按分数取 topK（近分并列都交给模型判断）；
     * - 一张都没达到 → 允许「明显领先的一张」兜底：top1 ≥ minScore × 0.84（默认 0.42 左右）
     *   且 top1 - top2 ≥ 0.08 才只召回 top1；两张接近时宁可不召回，避免瞎猜。
     */
    internal fun selectRecalls(scored: List<ExperienceScored>, topK: Int, minScore: Float): List<ExperienceHit> {
        if (scored.isEmpty()) return emptyList()
        val sorted = scored.sortedWith(
            compareByDescending<ExperienceScored> { it.score }.thenByDescending { it.record.hitCount },
        )
        val limit = topK.coerceAtLeast(1)
        val strict = sorted.filter { it.score >= minScore }
        if (strict.isNotEmpty()) {
            return strict.take(limit).map { ExperienceHit(it.record, it.score, it.detail) }
        }
        val top = sorted.first()
        val relaxedFloor = (minScore * RELAX_FLOOR_FACTOR).coerceAtLeast(0f)
        val runnerUp = sorted.getOrNull(1)?.score ?: 0f
        return if (top.score >= relaxedFloor && top.score - runnerUp >= RELAX_MARGIN - 1e-4f) {
            listOf(ExperienceHit(top.record, top.score, top.detail))
        } else {
            emptyList()
        }
    }

    // ---- App 线索：抽取 / 归一 ----

    /** 形如 com.ss.android.ugc.aweme 的包名（至少三段）。 */
    private val appPackageRegex = Regex("(?<![a-z0-9_])[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*){2,}(?![a-z0-9_])")
    private val packageNoisePrefixes = listOf(
        "android.", "androidx.", "java.", "javax.", "kotlin.", "kotlinx.", "dalvik.", "sun.",
        "org.jetbrains.", "org.json.", "org.xml.", "org.w3c.", "org.apache.", "com.google.android.material.",
        "com.pencilcore.vapor", "studio.unl.vapor",
    )
    private val packageNoiseSuffixes = setOf(
        "apk", "db", "json", "txt", "xml", "kt", "java", "md", "png", "jpg", "jpeg", "webp", "log", "sh", "zip",
        "mp3", "mp4", "html", "js", "py", "yaml", "yml", "toml", "gradle", "properties", "ktx", "so", "ttf", "pdf", "csv",
    )

    /** 从工具调用摘要里找目标 App 的包名（如 display open_app package=com.example.app），过滤掉文件/资源/自身包名噪声。 */
    fun extractAppHints(toolLines: List<String>): List<String> {
        if (toolLines.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        for (line in toolLines) {
            val lower = line.lowercase(Locale.ROOT)
            for (match in appPackageRegex.findAll(lower)) {
                val pkg = match.value
                if (pkg.substringAfterLast('.') in packageNoiseSuffixes) continue
                if (packageNoisePrefixes.any { pkg.startsWith(it) }) continue
                out += pkg
                if (out.size >= 6) return out.toList()
            }
        }
        return out.toList()
    }

    /** 归一 App 线索：去空、限长 60 字、去重、最多 6 条。 */
    fun normalizeAppHints(raw: List<String>): List<String> = raw.mapNotNull { hint ->
        hint.trim().takeIf { it.isNotEmpty() }?.take(60)
    }.distinct().take(6)

    // ---- 去重相似度 ----

    /** 文本字符差集 Dice 系数（去掉空格标点，按小写比较）：标题几乎一样时直接给高相似度。 */
    private fun charDice(a: String, b: String): Float {
        val ca = a.filter { it.isLetterOrDigit() }
        val cb = b.filter { it.isLetterOrDigit() }
        if (ca.isEmpty() || cb.isEmpty()) return 0f
        val counts = HashMap<Char, Int>()
        for (c in ca) counts[c] = (counts[c] ?: 0) + 1
        var common = 0
        for (c in cb) {
            val left = counts[c] ?: 0
            if (left > 0) {
                common += 1
                counts[c] = left - 1
            }
        }
        return 2f * common / (ca.length + cb.length)
    }

    /** 两条经验是否在讲同一件事：标题相似度为主（权重一半），触发/关键词/步骤重合度作辅助。 */
    fun similarity(a: ExperienceRecord, b: ExperienceRecord): Float {
        val titleSim = charDice(canonicalize(a.title), canonicalize(b.title))
        val triggerSim = jaccard(tokens(canonicalize(a.trigger)), tokens(canonicalize(b.trigger)))
        val kwSim = jaccard(
            tokens(a.keywords.joinToString(" ") { canonicalize(it) }),
            tokens(b.keywords.joinToString(" ") { canonicalize(it) }),
        )
        val stepSim = jaccard(tokens(a.steps.joinToString(" ")), tokens(b.steps.joinToString(" ")))
        val sim = 0.50f * titleSim + 0.22f * triggerSim + 0.18f * kwSim + 0.10f * stepSim
        return abs(sim).coerceIn(0f, 1f)
    }

    /**
 * 与当前虚拟屏工具协议冲突的旧经验建议：
 * 例如「每次动作前重新 display ui 获取新坐标」「无反应时截图核对」「截图确认导航栏布局」。
 * 动作回包本身已经携带最新界面树并续期坐标凭据，再教模型反复读屏/截图只会把它带进「ui→ui→screenshot」死循环；
 * 而且部分模型不支持图片输入，screenshot 永远不会成功。存量卡片在设备数据库里，改提炼提示救不了旧卡，必须在输出侧净化。
 */
private val PROTOCOL_CONFLICT_ADVICE = Regex(
    "((每次|每次动作|每个动作|动作)?前|之前).{0,8}(重新|再|先).{0,12}(display|ui|读屏|读界面|观察|截图|获取.{0,4}坐标)" +
        "|(重新|再).{0,6}(display(\\s*\\(?\\s*action\\s*=?\\s*\"?ui\"?\\s*\\)?)?|读屏|读界面|截图|观察).{0,10}(确认|核对|检查|获取|刷新|新坐标)" +
        "|截图.{0,8}(确认|核对|检查)" +
        "|screenshot.{0,12}(confirm|verify|check)" +
        "|confirm.{0,12}(ui|screenshot)" +
        "|(call|use|re-?call).{0,10}(display|ui|screenshot).{0,10}(before|every|confirm|check)",
    RegexOption.IGNORE_CASE,
)

/** 这条经验步骤/坑提示是否在教模型反复读屏/截图（与当前工具协议冲突）。 */
fun isProtocolConflictAdvice(line: String): Boolean = PROTOCOL_CONFLICT_ADVICE.containsMatchIn(line)

/** 把会诱导「看看看」死循环的旧建议从经验卡步骤/坑列表里剔除；其余内容原样保留。 */
fun withoutDisplayLoopAdvice(lines: List<String>): List<String> = lines.filterNot { isProtocolConflictAdvice(it) }

/** 去掉文本里的屏幕坐标片段（(x,y)、（x，y）、x=.. y=..）；清完只剩空动作词/标点的片段返回空串。 */
    fun stripCoordinates(text: String): String {
        var out = COORD_PARENS.replace(text, "")
        out = COORD_XY.replace(out, "")
        out = out
            .replace(Regex("\\s{2,}"), " ")
            .replace(Regex("\\s+([，,。;；、])"), "$1")
            .trim()
            .trim('，', ',', '：', ':', '；', ';', '、')
            .trim()
        if (out.isEmpty()) return ""
        if (out.all { it.isWhitespace() || it in "，,。;；、：:()（） " }) return ""
        if (out.lowercase() in BARE_ACTION_ONLY) return ""
        return out
    }

    /** 归一化步骤：去掉「1.」「-」等编号/项目符号与坐标片段，去空、限长 160 字、最多 10 条。 */
    fun normalizeSteps(raw: List<String>): List<String> = raw.mapNotNull { step ->
        val cleaned = stripCoordinates(
            step.trim().replace(Regex("^(\\d+[.、)）]|[-*•·])\\s*"), ""),
        ).trim()
        cleaned.takeIf { it.isNotEmpty() }?.take(160)
    }.distinct().take(10)

    fun normalizeKeywords(raw: List<String>): List<String> = raw.mapNotNull { keyword ->
        keyword.trim().trim('#').takeIf { it.isNotEmpty() }?.take(16)
    }.distinct().take(8)

    /** 把一次任务回合压成提炼输入：用户请求、工具调用记录、助手最终回答。 */
    fun buildDigest(turn: ExperienceTurnInput, maxChars: Int = 6500): String {
        val builder = StringBuilder()
        builder.append("【用户请求】\n")
        builder.append(turn.userText.trim().take(900)).append("\n\n")
        builder.append("【工具调用记录】\n")
        if (turn.toolLines.isEmpty()) {
            builder.append("（本次没有调用工具）\n")
        } else {
            turn.toolLines.take(24).forEachIndexed { index, line ->
                builder.append(index + 1).append(". ").append(line.trim().take(200)).append('\n')
            }
        }
        builder.append("\n【助手最终回答】\n")
        builder.append(turn.assistantText.trim().take(1800))
        val text = builder.toString().trim()
        return if (text.length <= maxChars) text else text.take(maxChars) + "\n…（已截断）"
    }
}