// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.voice.correction.APP_LEXICON_WEIGHT
import studio.unl.vapor.voice.correction.AsrCorrector
import studio.unl.vapor.voice.correction.CorrectionContext
import studio.unl.vapor.voice.correction.LexiconEntry

class AsrCorrectorTest {

    private val apps = listOf("星图", "星图钱包", "青鸟", "支付", "云帆视频", "星图地图", "设置", "社交")
    private val contacts = listOf("张三", "李四")
    private val corrector = AsrCorrector(
        apps.map { LexiconEntry(it) } + contacts.map { LexiconEntry(it, source = "contact") },
    )

    @Test
    fun homophoneInSlotIsCorrected() {
        val r = corrector.correct("打开星途")
        assertEquals("打开星图", r.correctedText)
        assertEquals(1, r.applied.size)
        assertEquals("OPEN_APP", r.applied[0].rule)
        assertFalse(r.hasUncertainty)
    }

    @Test
    fun nearHomophoneIsCorrected() {
        val r = corrector.correct("打开星途")
        assertEquals("打开星图", r.correctedText)
        assertEquals(1, r.applied.size)
    }

    @Test
    fun lowConfidenceSlotOnlySuggests() {
        val r = corrector.correct("打开新图")
        assertEquals("打开新图", r.correctedText)
        assertTrue(r.applied.isEmpty())
        assertTrue(r.hasUncertainty)
        assertEquals("星图", r.suggestions[0].candidates[0].text)
        assertTrue(r.confirmationPrompt()!!.contains("新图"))
        assertTrue(r.confirmationPrompt()!!.contains("星图"))
    }

    @Test
    fun contactCorrectionKeepsSource() {
        val r = corrector.correct("给张珊发消息")
        assertEquals("给张三发消息", r.correctedText)
        assertEquals("SEND_TO", r.applied[0].rule)
        assertEquals("contact", r.applied[0].source)
    }

    @Test
    fun longerEntityWins() {
        val r = corrector.correct("打开星途钱包")
        assertEquals("打开星图钱包", r.correctedText)
    }

    @Test
    fun trailingParticleIsPreserved() {
        val r = corrector.correct("打开星途吧")
        assertEquals("打开星图吧", r.correctedText)
        assertEquals("星途", r.applied[0].original)
    }

    @Test
    fun correctTextIsUntouched() {
        val r = corrector.correct("打开星图")
        assertEquals("打开星图", r.correctedText)
        assertTrue(r.applied.isEmpty() && r.suggestions.isEmpty())
    }

    @Test
    fun nonSlotTextIsNotTouched() {
        val r = corrector.correct("把字体放大")
        assertEquals("把字体放大", r.correctedText)
        assertTrue(r.applied.isEmpty() && r.suggestions.isEmpty())
    }

    @Test
    fun digitsAreNotCorrected() {
        val r = corrector.correct("打开123")
        assertEquals("打开123", r.correctedText)
        assertTrue(r.applied.isEmpty())
    }

    @Test
    fun multipleSlotsAndConjunctionPreserved() {
        val r = corrector.correct("打开星途，然后给张珊发消息")
        assertEquals("打开星图，然后给张三发消息", r.correctedText)
        assertEquals(2, r.applied.size)
    }

    @Test
    fun ambiguityDoesNotAutoApply() {
        val c = AsrCorrector(listOf(LexiconEntry("李蕾", source = "contact"), LexiconEntry("李磊", source = "contact")))
        val r = c.correct("给李雷发消息")
        assertEquals("给李雷发消息", r.correctedText)
        assertTrue(r.applied.isEmpty())
        val names = r.suggestions[0].candidates.map { it.text }.toSet()
        assertTrue(names.containsAll(setOf("李蕾", "李磊")))
    }

    @Test
    fun recentConfirmedTextDisambiguates() {
        val c = AsrCorrector(listOf(LexiconEntry("李蕾", source = "contact"), LexiconEntry("李磊", source = "contact")))
        val r = c.correct("给李雷发消息", CorrectionContext(recentConfirmedTexts = listOf("刚才给李蕾打过电话")))
        assertEquals("给李蕾发消息", r.correctedText)
        assertTrue(r.applied.isNotEmpty())
    }

    @Test
    fun screenLabelsProvideDynamicLexicon() {
        val c = AsrCorrector(emptyList())
        val r = c.correct(
            "打开星途",
            CorrectionContext(screenTexts = listOf("星图", "发送", "动态")),
        )
        assertEquals("打开星图", r.correctedText)
        assertEquals("screen", r.applied[0].source)
    }

    @Test
    fun appNamesCarryHighWeightAndWinSameSimilarityCompetition() {
        // 应用名（source="app"）带 APP_LEXICON_WEIGHT，和普通词条同音同时，综合分领先 ≥ 0.04，可直接自动纠正。
        val weighted = AsrCorrector(
            listOf(
                LexiconEntry("星图", weight = APP_LEXICON_WEIGHT, source = "app"),
                LexiconEntry("形图", weight = 1.0, source = "screen"),
            ),
        )
        val r = weighted.correct("打开兴图")
        assertEquals("打开星图", r.correctedText)
        assertEquals("app", r.applied[0].source)
        assertFalse(r.hasUncertainty)

        // 同样两个候选都用默认权重时只给候选、不自动改字，证明差异来自权重而不是相似度。
        val plain = AsrCorrector(
            listOf(
                LexiconEntry("星图", source = "app"),
                LexiconEntry("形图", source = "screen"),
            ),
        )
        val plainResult = plain.correct("打开兴图")
        assertEquals("打开兴图", plainResult.correctedText)
        assertTrue(plainResult.hasUncertainty)
    }

    @Test
    fun blankAndChatTextAreSafe() {
        assertEquals("", corrector.correct("").correctedText)
        val r = corrector.correct("今天天气怎么样")
        assertEquals("今天天气怎么样", r.correctedText)
        assertTrue(r.applied.isEmpty() && r.suggestions.isEmpty())
    }
}