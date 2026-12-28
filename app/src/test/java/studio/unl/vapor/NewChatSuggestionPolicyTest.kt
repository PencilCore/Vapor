// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AssistantMessage
import com.pencilcore.vapor.core.StopReason
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.Usage
import com.pencilcore.vapor.core.UserMessage
import com.pencilcore.vapor.orchestrator.ContextCompactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NewChatSuggestionPolicyTest {

    private fun stats(
        turns: Int = 6,
        contextTokens: Int = 2_000,
        totalInput: Long = 10_000L,
        recentCacheHitRate: Float? = 0.8f,
        compacted: Boolean = false,
    ) = ContextStats(
        contextTokens = contextTokens,
        turns = turns,
        steps = turns,
        totalInput = totalInput,
        totalOutput = totalInput / 10,
        recentCacheHitRate = recentCacheHitRate,
        compacted = compacted,
    )

    @Test
    fun shortConversationNeverSuggests() {
        val s = stats(turns = 2, contextTokens = 9_500, totalInput = 200_000L, recentCacheHitRate = 0.05f, compacted = true)
        assertNull(NewChatSuggestionPolicy.evaluate(s, contextWindow = 10_000, compacted = true, dismissedLevel = 0))
    }

    @Test
    fun emptyStatsNeverSuggest() {
        assertNull(NewChatSuggestionPolicy.evaluate(ContextStats(), 10_000, false, 0))
    }

    @Test
    fun softThresholdAt75Percent() {
        val below = stats(contextTokens = 7_400)
        assertNull(NewChatSuggestionPolicy.evaluate(below, contextWindow = 10_000, compacted = false, dismissedLevel = 0))
        val at = stats(contextTokens = 7_500)
        val suggestion = NewChatSuggestionPolicy.evaluate(at, contextWindow = 10_000, compacted = false, dismissedLevel = 0)
        assertNotNull(suggestion)
        assertEquals(NewChatSuggestionLevel.SOFT, suggestion!!.level)
        assertEquals(NewChatSuggestionReason.CONTEXT_LONG, suggestion.reason)
    }

    @Test
    fun strongThresholdAt90PercentWinsOverOthers() {
        val s = stats(contextTokens = 9_100, recentCacheHitRate = 0.1f, compacted = true)
        val suggestion = NewChatSuggestionPolicy.evaluate(s, contextWindow = 10_000, compacted = true, dismissedLevel = 0)
        assertEquals(NewChatSuggestionLevel.STRONG, suggestion!!.level)
        assertEquals(NewChatSuggestionReason.CONTEXT_NEAR_FULL, suggestion.reason)
    }

    @Test
    fun compactedConversationSuggestsEvenWithLowContext() {
        val s = stats(contextTokens = 1_500, recentCacheHitRate = 0.9f, compacted = true)
        val suggestion = NewChatSuggestionPolicy.evaluate(s, contextWindow = 200_000, compacted = true, dismissedLevel = 0)
        assertEquals(NewChatSuggestionLevel.STRONG, suggestion!!.level)
        assertEquals(NewChatSuggestionReason.COMPACTED, suggestion.reason)
    }

    @Test
    fun lowCacheHitSuggestsOnlyWhenContextIsMeaningful() {
        val tooSmall = stats(contextTokens = 5_000, recentCacheHitRate = 0.1f)
        assertNull(NewChatSuggestionPolicy.evaluate(tooSmall, contextWindow = 200_000, compacted = false, dismissedLevel = 0))
        val enough = stats(contextTokens = 8_000, recentCacheHitRate = 0.2f)
        val suggestion = NewChatSuggestionPolicy.evaluate(enough, contextWindow = 200_000, compacted = false, dismissedLevel = 0)
        assertEquals(NewChatSuggestionLevel.STRONG, suggestion!!.level)
        assertEquals(NewChatSuggestionReason.CACHE_LOW, suggestion.reason)
    }

    @Test
    fun nullCacheHitRateDoesNotTriggerCacheRule() {
        // 服务商不上报缓存字段时 recentCacheHitRate 为 null，不能当成 0% 命中。
        val s = stats(contextTokens = 8_000, recentCacheHitRate = null)
        assertNull(NewChatSuggestionPolicy.evaluate(s, contextWindow = 200_000, compacted = false, dismissedLevel = 0))
    }

    @Test
    fun longAccumulatedSoftSuggestion() {
        val s = stats(turns = 30, contextTokens = 3_000, totalInput = 160_000L, recentCacheHitRate = 0.8f)
        val suggestion = NewChatSuggestionPolicy.evaluate(s, contextWindow = 200_000, compacted = false, dismissedLevel = 0)
        assertEquals(NewChatSuggestionLevel.SOFT, suggestion!!.level)
        assertEquals(NewChatSuggestionReason.LONG_ACCUMULATED, suggestion.reason)
    }

    @Test
    fun dismissedLevelSuppressesSameLevelButEscalationShowsAgain() {
        val soft = stats(contextTokens = 7_600)
        assertNull(NewChatSuggestionPolicy.evaluate(soft, 10_000, false, dismissedLevel = 1))
        val strong = stats(contextTokens = 9_200)
        val suggestion = NewChatSuggestionPolicy.evaluate(strong, 10_000, false, dismissedLevel = 1)
        assertEquals(NewChatSuggestionLevel.STRONG, suggestion!!.level)
        assertNull(NewChatSuggestionPolicy.evaluate(strong, 10_000, false, dismissedLevel = 2))
    }

    @Test
    fun computeStatsDetectsSummaryAndRecentCacheHitRate() {
        fun reply(input: Long, cacheRead: Long) = AssistantMessage(
            content = listOf(TextContent("好")),
            model = "m",
            usage = Usage(input = input, output = 10, cacheRead = cacheRead, totalTokens = input + 10),
            stopReason = StopReason.STOP,
        )
        val transcript = listOf(
            UserMessage.ofText("第一轮"),
            reply(1000, 800),
            UserMessage.ofText("第二轮"),
            reply(1200, 900),
            UserMessage.ofText("第三轮"),
            reply(1500, 600),
            UserMessage.ofText("第四轮"),
            reply(2000, 1000),
            UserMessage.ofText("${ContextCompactor.SUMMARY_PREFIX}\n之前的摘要"),
            reply(2000, 0),
        )
        val computed = computeContextStats(transcript)
        assertEquals(true, computed.compacted)
        // 只取最近 3 次带 usage 的回复（压缩后的那次 cacheRead=0）：(600+1000+0)/(1500+2000+2000) ≈ 0.29
        assertEquals(0.291f, computed.recentCacheHitRate!!, 0.01f)

        val noCacheReported = computeContextStats(
            listOf(
                UserMessage.ofText("你好"),
                AssistantMessage(
                    content = listOf(TextContent("你好")),
                    model = "m",
                    usage = Usage(input = 1000, output = 10, totalTokens = 1010),
                    stopReason = StopReason.STOP,
                ),
            ),
        )
        assertNull(noCacheReported.recentCacheHitRate)
        assertEquals(false, noCacheReported.compacted)
    }
}