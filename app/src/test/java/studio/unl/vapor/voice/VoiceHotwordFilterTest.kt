// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.voice.correction.AsrCorrector
import studio.unl.vapor.voice.correction.CorrectionContext
import studio.unl.vapor.voice.correction.LexiconEntry
import studio.unl.vapor.voice.correction.VoiceHotwordFilter

class VoiceHotwordFilterTest {
    @Test
    fun screenTermsApplyChineseAndEnglishQuotas() {
        val chinese = listOf("星图", "动态", "支付", "地图", "视频", "社交", "问答", "笔记")
        val english = (1..12).map { "App$it" }
        val terms = VoiceHotwordFilter.screenTerms(chinese + english)
        assertEquals(VoiceHotwordFilter.MAX_CHINESE_TERMS + VoiceHotwordFilter.MAX_ENGLISH_TERMS, terms.size)
        assertEquals(VoiceHotwordFilter.MAX_CHINESE_TERMS, terms.count { !it.all { ch -> ch.code < 128 } })
        assertEquals(VoiceHotwordFilter.MAX_ENGLISH_TERMS, terms.count { it.all { ch -> ch.code < 128 } })
        assertTrue(terms.take(6).containsAll(chinese.take(6)))
        assertFalse(terms.contains("问答"))
        assertTrue(terms.containsAll((1..10).map { "App$it" }))
        assertFalse(terms.contains("App11"))
    }

    @Test
    fun screenTermsDropNoiseAndStopWords() {
        val labels = listOf(
            "确定", "取消", "the", "Settings",
            "12:30", "•••", "https://example.com/x", "www.vapor.dev",
            "550e8400-e29b-41d4-a716-446655440000",
            "带 空格", "超长超长超长超长超长超长超长超长超长",
            "星图", "星图", "Vapor",
        )
        val terms = VoiceHotwordFilter.screenTerms(labels)
        assertTrue(terms.contains("Settings"))
        assertTrue(terms.contains("星图"))
        assertTrue(terms.contains("Vapor"))
        assertEquals(1, terms.count { it == "星图" })
        assertFalse(terms.any { it == "确定" || it == "取消" || it == "the" })
        assertFalse(terms.any { it.contains("http") || it.contains("www") || it.contains("550e8400") })
        assertFalse(terms.any { it.contains(" ") || it.length > 16 })
    }

    @Test
    fun draftTermsPreferQuotedThenAsciiThenChineseRuns() {
        val draft = "给「开源社区」的同学发 Vapor 2 的消息 TODO 明天准备"
        val terms = VoiceHotwordFilter.draftTerms(draft)
        assertTrue(terms.contains("开源社区"))
        assertTrue(terms.contains("Vapor"))
        assertTrue(terms.contains("TODO"))
        assertFalse(terms.contains("的"))
        assertFalse(terms.contains("http"))
        assertTrue(terms.size <= VoiceHotwordFilter.MAX_DRAFT_TERMS)
        assertTrue(VoiceHotwordFilter.draftTerms("   ").isEmpty())
    }

    @Test
    fun draftTermsSkipUrlsAndStopWords() {
        val draft = "看 https://github.com/henjicc/say-it 的 the app"
        val terms = VoiceHotwordFilter.draftTerms(draft)
        assertFalse(terms.any { it.contains("github") || it.contains("https") })
        assertFalse(terms.contains("the"))
        assertFalse(terms.contains("app"))
    }

    @Test
    fun userHotwordWinsTieAndAutoApplies() {
        val c = AsrCorrector(
            listOf(
                LexiconEntry("李蕾", source = "contact"),
                LexiconEntry("李磊", source = "contact"),
            ),
        )
        val r = c.correct(
            "给李雷发消息",
            CorrectionContext(userHotwords = listOf("李磊")),
        )
        assertEquals("给李磊发消息", r.correctedText)
        assertEquals("hotword", r.applied[0].source)
        assertFalse(r.hasUncertainty)
    }

    @Test
    fun quotedDraftTermProvidesDynamicLexicon() {
        val c = AsrCorrector(emptyList())
        val r = c.correct(
            "打开形图",
            CorrectionContext(draftText = "等下打开「星图」看看"),
        )
        assertEquals("打开星图", r.correctedText)
        assertEquals("draft", r.applied[0].source)
    }

    @Test
    fun draftMentionGivesPriorBonus() {
        val c = AsrCorrector(
            listOf(
                LexiconEntry("李蕾", source = "contact"),
                LexiconEntry("李磊", source = "contact"),
            ),
        )
        val r = c.correct(
            "给李雷发消息",
            CorrectionContext(draftText = "待会给李磊回个电话"),
        )
        assertEquals("给李磊发消息", r.correctedText)
        assertTrue(r.applied.isNotEmpty())
    }
}