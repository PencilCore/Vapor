// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import java.util.Locale
import kotlin.math.roundToInt

/** 新开会话建议的等级：SOFT 轻提示，STRONG 明确建议；等级升级时会再提示一次。 */
enum class NewChatSuggestionLevel(val value: Int) {
    SOFT(1),
    STRONG(2),
}

/** 建议原因，决定文案与展示色调。 */
enum class NewChatSuggestionReason {
    /** 上下文占模型窗口 ≥ 90%。 */
    CONTEXT_NEAR_FULL,

    /** 上下文占模型窗口 ≥ 75%。 */
    CONTEXT_LONG,

    /** 本会话发生过上下文压缩（摘要已写入，前缀缓存失效）。 */
    COMPACTED,

    /** 最近几次请求的缓存命中率偏低，每轮都在重复计费。 */
    CACHE_LOW,

    /** 会话累计输入 token 很高、轮次很多。 */
    LONG_ACCUMULATED,
}

data class NewChatSuggestion(
    val level: NewChatSuggestionLevel,
    val reason: NewChatSuggestionReason,
    /** 单行展示文案（输入框顶部细条上只有一行）。 */
    val message: String,
)

/**
 * 新开会话建议的本地判定：只看现有 [ContextStats] 与压缩状态，不调用任何模型、不额外消耗 token。
 * 纯函数，便于单测；是否展示（运行中 / 压缩中 / 审批中隐藏）由界面层决定。
 */
object NewChatSuggestionPolicy {
    /** 少于这么多轮不提示，避免刚开聊就打扰。 */
    const val MIN_TURNS = 3
    /** 上下文占窗口比例达到该值 → 轻提示。 */
    const val SOFT_CONTEXT_RATIO = 0.75f
    /** 上下文占窗口比例达到该值 → 明确建议。 */
    const val STRONG_CONTEXT_RATIO = 0.90f
    /** 缓存命中偏低只在上下文已经不小的时候才提示，避免短会话第一次请求「无缓存」误报。 */
    const val MIN_CONTEXT_TOKENS_FOR_CACHE = 6_000
    const val CACHE_HIT_LOW_THRESHOLD = 0.40f
    const val MIN_TURNS_FOR_CACHE = 4
    /** 会话累计输入 token 达到该值且轮次足够多 → 轻提示。 */
    const val LONG_TOTAL_INPUT_TOKENS = 150_000L
    const val LONG_TURNS = 25

    /**
     * @param stats 当前会话的上下文统计
     * @param contextWindow 当前模型的上下文窗口（<=0 表示未配置，跳过占比类判断）
     * @param compacted 本会话是否发生过上下文压缩（转录里有摘要，或编排层记录过压缩次数）
     * @param dismissedLevel 用户在本会话里已忽略过的最高等级（1 / 2）
     */
    fun evaluate(
        stats: ContextStats,
        contextWindow: Int,
        compacted: Boolean,
        dismissedLevel: Int,
    ): NewChatSuggestion? {
        if (stats.isEmpty || stats.turns < MIN_TURNS) return null
        val ratio = if (contextWindow > 0) stats.contextTokens.toFloat() / contextWindow else null
        val recentHit = stats.recentCacheHitRate
        val candidate = when {
            ratio != null && ratio >= STRONG_CONTEXT_RATIO -> NewChatSuggestion(
                level = NewChatSuggestionLevel.STRONG,
                reason = NewChatSuggestionReason.CONTEXT_NEAR_FULL,
                message = "上下文已用 ${percentText(ratio)}，开个新会话继续更省 token",
            )
            compacted -> NewChatSuggestion(
                level = NewChatSuggestionLevel.STRONG,
                reason = NewChatSuggestionReason.COMPACTED,
                message = "本会话已压缩过历史，开个新会话能重新命中缓存",
            )
            recentHit != null &&
                recentHit < CACHE_HIT_LOW_THRESHOLD &&
                stats.contextTokens >= MIN_CONTEXT_TOKENS_FOR_CACHE &&
                stats.turns >= MIN_TURNS_FOR_CACHE -> NewChatSuggestion(
                level = NewChatSuggestionLevel.STRONG,
                reason = NewChatSuggestionReason.CACHE_LOW,
                message = "最近缓存命中只有 ${percentText(recentHit)}，开个新会话更省 token",
            )
            ratio != null && ratio >= SOFT_CONTEXT_RATIO -> NewChatSuggestion(
                level = NewChatSuggestionLevel.SOFT,
                reason = NewChatSuggestionReason.CONTEXT_LONG,
                message = "上下文已用 ${percentText(ratio)}，开个新会话更轻松",
            )
            stats.totalInput >= LONG_TOTAL_INPUT_TOKENS && stats.turns >= LONG_TURNS -> NewChatSuggestion(
                level = NewChatSuggestionLevel.SOFT,
                reason = NewChatSuggestionReason.LONG_ACCUMULATED,
                message = "本会话已累计 ${compactTokens(stats.totalInput)} tokens，开个新会话更省",
            )
            else -> null
        } ?: return null
        if (candidate.level.value <= dismissedLevel) return null
        return candidate
    }

    private fun percentText(ratio: Float): String =
        "${(ratio * 100f).roundToInt().coerceIn(0, 100)}%"

    /** 150000 → 150k；1234 → 1.2k。 */
    internal fun compactTokens(tokens: Long): String = when {
        tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000f)
        tokens >= 1_000L -> "${tokens / 1_000L}k"
        else -> tokens.toString()
    }
}