// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.correction

/**
 * 词表条目：App 名、联系人、歌名、地点、知识库词条等。
 *
 * @param text 标准写法，例如 "星图"、"张三"
 * @param weight 基础权重，越大越优先；默认 1.0
 * @param source 来源标记，会原样带回纠错结果，便于排查
 */
data class LexiconEntry(
    val text: String,
    val weight: Double = 1.0,
    val source: String = "lexicon",
)

/**
 * 每次识别时的动态上下文。
 *
 * 注意：recentConfirmedTexts 只放「已经确认过」的内容（用户确认过的实体、纠错后的上一轮话语），
 * 不要把未经纠正的 ASR 原文反复喂进来，否则识别错误会被当成上下文继续传播。
 *
 * @param screenTexts 当前界面可见的短文本（无障碍节点文字、按钮、标题、前台 App 名）
 * @param recentConfirmedTexts 最近几轮已确认话语，新的排在前面
 * @param userHotwords 用户在语音设置里维护的自定义热词（每行一个，最多 200 条），优先级高于界面标签
 * @param draftText 开始录音前输入框里已有的草稿，用来抽专名候选并给命中的词加先验
 */
data class CorrectionContext(
    val screenTexts: List<String> = emptyList(),
    val recentConfirmedTexts: List<String> = emptyList(),
    val userHotwords: List<String> = emptyList(),
    val draftText: String = "",
)

/**
 * 纠错阈值。默认值按「宁可少改、不确定就追问」调过，可按真实错例再收紧或放宽。
 */
data class CorrectionConfig(
    /** 低于该相似度的候选直接忽略 */
    val minCandidateSimilarity: Double = 0.72,
    /** 自动替换要求的最低相似度（拼音 + 字形加权） */
    val minAutoApplySimilarity: Double = 0.84,
    /** 自动替换要求的最低综合分（相似度 82% + 上下文先验 18%） */
    val minAutoApplyScore: Double = 0.87,
    /** 第一名与第二名的综合分差小于该值时，不自动替换，改为给候选让用户确认 */
    val minMargin: Double = 0.04,
    /** 关掉后只给候选、不自动改字，适合上线初期灰度 */
    val enableAutoApply: Boolean = true,
)

data class ScoredCandidate(
    val text: String,
    val similarity: Double,
    val score: Double,
    val source: String,
)

data class AppliedCorrection(
    val rule: String,
    val original: String,
    val replacement: String,
    val similarity: Double,
    val score: Double,
    val source: String,
)

data class CorrectionSuggestion(
    val rule: String,
    val original: String,
    val candidates: List<ScoredCandidate>,
)

data class CorrectionResult(
    val rawText: String,
    val correctedText: String,
    val applied: List<AppliedCorrection>,
    val suggestions: List<CorrectionSuggestion>,
) {
    val changed: Boolean get() = applied.isNotEmpty()
    val hasUncertainty: Boolean get() = suggestions.isNotEmpty()

    /**
     * 给 Agent / UI 的确认提示；没有低置信槽位时返回 null。
     * 例：语音转写有不确定词：“新图”可能是“星图” / “星途”，请先向用户确认再执行。
     */
    fun confirmationPrompt(): String? {
        if (suggestions.isEmpty()) return null
        val detail = suggestions.joinToString("；") { s ->
            val options = s.candidates.take(2).joinToString(" / ") { "“${it.text}”" }
            "“${s.original}”可能是$options"
        }
        return "语音转写有不确定词：$detail，请先向用户确认再执行。"
    }
}