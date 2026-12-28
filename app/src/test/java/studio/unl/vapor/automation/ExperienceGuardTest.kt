// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import com.pencilcore.vapor.data.ExperienceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 经验卡防误用：坐标清洗、召回资格过滤、过期/低置信标注、假设型提示词。 */
class ExperienceGuardTest {

    private fun record(
        id: String = "exp-1",
        title: String = "用浏览器查网页并总结",
        trigger: String = "用户要求打开某个网页看内容并总结要点",
        keywords: List<String> = listOf("浏览器", "网页", "总结"),
        steps: List<String> = listOf("用 browser 打开目标网址", "读取页面正文", "整理要点回答"),
        verification: String? = "页面正文摘要已出现在回复里",
        confidence: Float = 0.65f,
        failCount: Int = 0,
        status: String = "active",
        updatedAt: Long = System.currentTimeMillis(),
    ) = ExperienceRecord(
        id = id,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        title = title,
        trigger = trigger,
        keywords = keywords,
        steps = steps,
        verification = verification,
        status = status,
        confidence = confidence,
        failCount = failCount,
    )

    @Test
    fun stripCoordinatesRemovesPixelPositions() {
        assertEquals("点击发送", ExperienceText.stripCoordinates("点击发送 (540,2200)"))
        assertEquals("点击发送", ExperienceText.stripCoordinates("点击发送（540，2200）"))
        assertEquals("点击搜索框", ExperienceText.stripCoordinates("点击搜索框 x=540 y=410"))
        // 只剩空动作词/坐标的步骤直接清空
        assertEquals("", ExperienceText.stripCoordinates("tap (540,2200)"))
        assertEquals("", ExperienceText.stripCoordinates("点击 (100, 200)"))
        assertEquals("", ExperienceText.stripCoordinates("   "))
    }

    @Test
    fun normalizeStepsStripsCoordinatesAndDropsEmptyOnes() {
        val steps = ExperienceText.normalizeSteps(
            listOf(
                "1. 点击搜索框 (540,410)",
                "点击 (100,200)",
                "2、输入关键词「天气」",
                "点击发送（980，2210）",
            ),
        )
        assertEquals(listOf("点击搜索框", "输入关键词「天气」", "点击发送"), steps)
    }

    @Test
    fun recallEligibilityFiltersRiskyCards() {
        assertTrue(ExperienceText.recallEligible(record()))
        assertFalse("待复核的卡不应自动召回", ExperienceText.recallEligible(record(status = "needs_review")))
        assertFalse("已归档的卡不应自动召回", ExperienceText.recallEligible(record(status = "archived")))
        assertFalse("低置信的卡不应自动召回", ExperienceText.recallEligible(record(confidence = 0.4f)))
        assertFalse("连续失败 2 次的卡不应自动召回", ExperienceText.recallEligible(record(failCount = 2)))
        assertTrue("失败 1 次仍可召回但会被降权", ExperienceText.recallEligible(record(failCount = 1)))
    }

    @Test
    fun staleCardsAreFlaggedAndDownranked() {
        val now = System.currentTimeMillis()
        val fresh = record(updatedAt = now)
        val stale = record(id = "exp-2", updatedAt = now - ExperienceText.STALE_AFTER_MS - 1_000L)
        assertFalse(ExperienceText.isStale(fresh, now))
        assertTrue(ExperienceText.isStale(stale, now))
        val q = "帮我用浏览器打开网页看看"
        val freshScore = ExperienceText.recallScore(q, fresh, now)
        val staleScore = ExperienceText.recallScore(q, stale, now)
        assertTrue("stale=$staleScore fresh=$freshScore", staleScore < freshScore)
        // 失败过的卡分数也会降
        val failedOnce = record(id = "exp-3", failCount = 1, updatedAt = now)
        assertTrue(ExperienceText.score(q, failedOnce) < ExperienceText.score(q, fresh))
    }

    @Test
    fun recallBlockTreatsCardsAsHypothesesAndWarnsOnStaleOrLowConfidence() {
        val now = System.currentTimeMillis()
        val risky = record(
            id = "exp-old",
            confidence = 0.55f,
            failCount = 1,
            updatedAt = now - ExperienceText.STALE_AFTER_MS - 5_000L,
        )
        val block = ExperienceBank.buildInjectBlock(listOf(risky))!!
        assertTrue(block.contains("user-selected cards"))
        assertTrue(block.contains("HYPOTHESIS / checklist"))
        assertTrue(block.contains("not a script"))
        assertTrue(block.contains("verify its Trigger and Preconditions against the CURRENT"))
        assertTrue(block.contains("never from a card or memory"))
        assertTrue(block.contains("stop following the card at once"))
        assertTrue(block.contains("Never retry a card that already failed in this task"))
        assertTrue(block.contains("experience_feedback(id, success=false"))
        assertTrue(block.contains("display(action=\"sequence\""))
        assertTrue(block.contains("expect"))
        assertTrue(block.contains("Only call experience_feedback(id, success=true) after"))
        assertTrue(block.contains("re-anchor every action on the current UI tree"))
        assertTrue(block.contains("failed 1 time(s) in a row"))
        assertTrue(block.contains("possibly outdated"))
        assertTrue(block.contains("low confidence"))
        assertTrue(block.contains("id=exp-old"))
    }

    @Test
    fun freshConfidentCardHasNoStaleOrLowConfidenceMarks() {
        val block = ExperienceBank.buildInjectBlock(listOf(record(confidence = 0.85f)))!!
        assertFalse(block.contains("possibly outdated"))
        assertFalse(block.contains("low confidence"))
        assertFalse(block.contains("needs review"))
        assertTrue(block.contains("Verification: 页面正文摘要已出现在回复里"))
    }

    @Test
    fun injectBlockKeepsAllCardStepsWithinChatBudget() {
        val cards = (1..6).map { i ->
            record(
                id = "exp-$i",
                title = "经验卡 $i",
                trigger = "触发条件 $i：用户要在设置里完成一项操作".repeat(2),
                steps = (1..7).map { s -> "第 $s 步：在设置页面找到对应选项并点击「确定」" },
                verification = "第 $i 个任务完成后的确认页面出现",
                keywords = listOf("设置", "操作", "第$i"),
            )
        }
        val block = ExperienceBank.buildInjectBlock(cards, budget = 10_000)!!
        assertTrue("block length=${block.length}", block.length <= 10_000)
        for (i in 1..6) {
            assertTrue("missing card $i", block.contains("id=exp-$i"))
        }
        assertTrue("steps must not be clipped away", block.contains("第 7 步：在设置页面找到对应选项并点击「确定」"))
    }

    @Test
    fun analyzerPromptForbidsCoordinatesAndDemandsObservableVerification() {
        val prompt = ExperienceAnalyzer.buildSystemPrompt()
        assertTrue(prompt.contains("absolutely no screen coordinates"))
        assertTrue(prompt.contains("observable confirmation state"))
        assertTrue(prompt.contains("reference hypothesis"))
    }
}