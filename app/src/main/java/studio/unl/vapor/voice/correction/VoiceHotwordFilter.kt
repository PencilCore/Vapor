// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.correction

/**
 * 语音输入动态词表的清洗与配额（纯函数，便于单测）。
 *
 * 界面上的无障碍标签又多又杂（整屏按钮、时间、状态栏数字、URL……），全部塞进纠错候选池会把真正有用的专名淹没，
 * 还容易误把常见 UI 文案当成专名候选。所以进词表前统一做三件事：
 * 1. 丢掉空白 / 超长 / 纯数字 / 纯标点 / URL / UUID 这类不可能出现在听写槽位里的文本；
 * 2. 丢掉「确定 / 取消 / 返回 / the / and」这类常见界面停用词；
 * 3. 中文词最多 [MAX_CHINESE_TERMS] 个、英文（ASCII）词最多 [MAX_ENGLISH_TERMS] 个，按出现顺序取先到的。
 *
 * 输入框草稿另走 [draftTerms]：引号 / 书名号里的词优先，其次英文 / 型号词，最后 2–8 字中文短段，最多 [MAX_DRAFT_TERMS] 条。
 */
internal object VoiceHotwordFilter {
    const val MAX_CHINESE_TERMS = 6
    const val MAX_ENGLISH_TERMS = 10
    const val MAX_DRAFT_TERMS = 10

    private val ASCII_TERM = Regex("""^[A-Za-z][A-Za-z0-9+#._-]*$""")
    private val URL_OR_PATH = Regex("""^(?:https?://|www\.|/|[A-Za-z]:\\)""", RegexOption.IGNORE_CASE)
    private val URL_IN_TEXT = Regex("""(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
    private val UUID_LIKE = Regex("""^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$""")
    private val QUOTED = Regex("""[「『“"《]([^」』”"》\n]{1,16})[」』”"》]""")
    private val ASCII_TOKEN = Regex("""[A-Za-z][A-Za-z0-9+#._-]{2,31}""")
    private val NON_CJK_RUN = Regex("""[^\u4e00-\u9fff]+""")

    private val EN_STOP_WORDS = setOf(
        "the", "and", "for", "you", "are", "but", "not", "with", "this", "that", "from",
        "have", "was", "were", "will", "can", "your", "our", "its", "his", "her", "they",
        "them", "then", "than", "too", "very", "just", "all", "any", "only", "one", "two",
        "how", "what", "when", "where", "who", "why", "yes", "ok", "okay", "app", "apps",
        "http", "https", "www", "com", "net", "org", "cn", "more", "back", "close", "open",
    )

    private val ZH_STOP_WORDS = setOf(
        "确定", "取消", "返回", "关闭", "打开", "发送", "搜索", "更多", "设置", "完成",
        "复制", "粘贴", "删除", "编辑", "分享", "收藏", "保存", "下一步", "上一步", "跳过",
        "允许", "拒绝", "知道了", "好的", "重新", "刷新", "加载", "正在", "已经", "可以",
        "输入", "点击", "选择", "全部", "今天", "昨天", "明天", "现在",
    )

    /** 当前界面（会话开始时的快照）里的短标签 → 清洗并按中英文配额截断。 */
    fun screenTerms(labels: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        var chinese = 0
        var english = 0
        for (raw in labels) {
            val term = raw.trim()
            if (term in out || !isUsableTerm(term, maxLength = 16) || isStopTerm(term)) continue
            if (isAsciiTerm(term)) {
                if (english >= MAX_ENGLISH_TERMS) continue
                english++
            } else {
                if (chinese >= MAX_CHINESE_TERMS) continue
                chinese++
            }
            out.add(term)
        }
        return out.toList()
    }

    /** 从输入框草稿里抽取专名候选：引号 / 书名号 → 英文 / 型号词 → 2–8 字中文短段。 */
    fun draftTerms(draftText: String): List<String> {
        val text = draftText.trim()
        if (text.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        for (match in QUOTED.findAll(text)) {
            val term = match.groupValues[1].trim()
            if (isUsableTerm(term, maxLength = 16) && !isStopTerm(term)) out.add(term)
            if (out.size >= MAX_DRAFT_TERMS) return out.toList()
        }
        val withoutUrls = URL_IN_TEXT.replace(text, " ")
        for (match in ASCII_TOKEN.findAll(withoutUrls)) {
            val term = match.value.trimEnd('.')
            if (term.length !in 3..32) continue
            if (isStopTerm(term) || UUID_LIKE.matches(term)) continue
            out.add(term)
            if (out.size >= MAX_DRAFT_TERMS) return out.toList()
        }
        for (segment in text.split(NON_CJK_RUN)) {
            val term = segment.trim()
            if (term.length !in 2..8) continue
            if (!isUsableTerm(term, maxLength = 8) || isStopTerm(term)) continue
            out.add(term)
            if (out.size >= MAX_DRAFT_TERMS) return out.toList()
        }
        return out.toList()
    }

    private fun isUsableTerm(term: String, maxLength: Int): Boolean {
        if (term.length !in 2..maxLength) return false
        if (term.any { it.isWhitespace() }) return false
        if (term.none { it.isLetter() }) return false
        if (term.any { it in SENTENCE_PUNCTUATION }) return false
        if (URL_OR_PATH.containsMatchIn(term) || term.contains("://")) return false
        if (UUID_LIKE.matches(term)) return false
        return true
    }

    private fun isAsciiTerm(term: String): Boolean = ASCII_TERM.matches(term)

    private fun isStopTerm(term: String): Boolean {
        if (term in ZH_STOP_WORDS) return true
        return isAsciiTerm(term) && term.lowercase() in EN_STOP_WORDS
    }

    private const val SENTENCE_PUNCTUATION = "，。！？,.!?；;：:\n\r"
}