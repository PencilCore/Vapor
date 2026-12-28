// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import com.pencilcore.vapor.data.ExperienceRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExperienceTextTest {

    private val NOW = 2_000_000_000_000L

    private fun hotListCard(id: String = "exp-hot", status: String = "active") = ExperienceRecord(
        id = id,
        createdAt = NOW,
        updatedAt = NOW,
        title = "打开APP读取热榜榜单经验",
        trigger = "用户要求打开某手机APP查看热榜/榜单/排行等页面内容",
        keywords = listOf("list_apps", "open_app", "display ui", "热榜", "搜索页榜单"),
        steps = listOf("用 list_apps 找到目标应用包名", "display open_app 在虚拟屏打开应用", "读取榜单文字并整理前十条"),
        verification = "榜单条目已读到目标条数",
        status = status,
        confidence = 0.8f,
    )

    private fun virtualSearchCard() = ExperienceRecord(
        id = "exp-vd",
        createdAt = NOW,
        updatedAt = NOW,
        title = "后台虚拟屏打开App并搜索",
        trigger = "用户要求在后台屏或虚拟屏打开某个 App 并搜索、查看内容",
        keywords = listOf("display", "open_app", "list_apps", "虚拟屏", "搜索"),
        steps = listOf("用 display open_app 打开应用", "tap 输入框输入关键词", "查看结果列表"),
        verification = "结果列表出现目标条目",
        confidence = 0.9f,
    )

    private fun modelPricingCard() = ExperienceRecord(
        id = "exp-price",
        createdAt = NOW,
        updatedAt = NOW,
        title = "为当前模型定价",
        trigger = "用户要求为当前模型定价、查询模型价格或补全未定价模型",
        keywords = listOf("vapor_get_prices", "vapor_set_model_", "usage-cost", "价格"),
        steps = listOf("用 vapor_get_prices 查看未定价模型", "搜索官方价格", "用 vapor_set_model_ 写入价格"),
        verification = "vapor_get_prices 返回目标模型的新价格",
        confidence = 0.9f,
    )

    private fun modelListCard() = ExperienceRecord(
        id = "exp-models",
        createdAt = NOW,
        updatedAt = NOW,
        title = "查询网页上需展开的模型列表",
        trigger = "用户要求查询某产品官网/控制台上的模型列表、免费额度、订阅价格等信息，且列表默认折叠需点击展开",
        keywords = listOf("web_search", "browser", "模型列表", "官方文档"),
        steps = listOf("用 browser 打开官网", "点击展开模型列表", "读取并统计条目"),
        verification = "展开后的页面正文中能看到全部模型条目",
        confidence = 0.85f,
    )

    private fun library() = listOf(hotListCard(), virtualSearchCard(), modelPricingCard(), modelListCard())

    private fun record(
        id: String = "exp-1",
        title: String = "用浏览器查网页并总结",
        trigger: String = "用户要求打开某个网页看内容并总结要点",
        keywords: List<String> = listOf("浏览器", "网页", "总结"),
        steps: List<String> = listOf("用 browser 打开目标网址", "读取页面正文", "整理要点回答"),
        status: String = "active",
    ) = ExperienceRecord(
        id = id,
        createdAt = 1L,
        updatedAt = 1L,
        title = title,
        trigger = trigger,
        keywords = keywords,
        steps = steps,
        status = status,
    )

    @Test
    fun tokensIncludeAsciiWordsAndCjkBigramsAndSkipBlank() {
        assertTrue(ExperienceText.tokens("   ").isEmpty())
        val tokens = ExperienceText.tokens("用Browser打开网页")
        assertTrue("browser" in tokens)
        assertTrue("打开" in tokens)
        assertTrue("网页" in tokens)
    }

    @Test
    fun scorePrefersTriggerMatchAndPenalizesInactiveStates() {
        val active = record()
        val relevant = ExperienceText.score("帮我用浏览器打开网页看看", active)
        val unrelated = ExperienceText.score("今天晚饭吃什么", active)
        assertTrue("relevant=$relevant", relevant > 0.22f)
        assertEquals(0f, unrelated, 0.0001f)

        val review = ExperienceText.score("帮我用浏览器打开网页看看", record(status = "needs_review"))
        val archived = ExperienceText.score("帮我用浏览器打开网页看看", record(status = "archived"))
        assertTrue(review > 0f && review < relevant)
        assertEquals(0f, archived, 0.0001f)
    }

    @Test
    fun scoreIsZeroForBlankQuery() {
        assertEquals(0f, ExperienceText.score("  ", record()), 0.0001f)
    }

    @Test
    fun similarityIsHighForDuplicateProcedureAndLowForUnrelated() {
        val a = record()
        val b = record(id = "exp-2", title = "用浏览器打开网页并总结", steps = listOf("打开目标网页", "读正文", "总结要点"))
        val c = record(
            id = "exp-3",
            title = "给联系人发短信",
            trigger = "用户要求给某人发短信",
            keywords = listOf("短信", "联系人"),
            steps = listOf("打开短信应用", "选择联系人", "输入内容发送"),
        )
        assertTrue(ExperienceText.similarity(a, b) >= 0.5f)
        assertTrue(ExperienceText.similarity(a, c) < 0.2f)
    }

    @Test
    fun normalizeStepsStripsNumberingDeduplicatesAndCaps() {
        val raw = (0 until 14).map { index ->
            when (index) {
                0 -> "1. 第一步"
                1 -> "- 第二步"
                2 -> "2、第二步"
                3 -> "   "
                else -> "步骤$index"
            }
        }
        val normalized = ExperienceText.normalizeSteps(raw)
        assertEquals("第一步", normalized.first())
        assertEquals("第二步", normalized[1])
        assertEquals(10, normalized.size)
        assertFalse(normalized.contains(""))
        assertEquals(1, normalized.count { it == "第二步" })
    }

    @Test
    fun normalizeStepsTruncatesLongStep() {
        val normalized = ExperienceText.normalizeSteps(listOf("长".repeat(300)))
        assertEquals(160, normalized.single().length)
    }

    @Test
    fun normalizeKeywordsStripsHashAndCaps() {
        val raw = listOf("#浏览器", " 网页 ", "浏览器", "", "#") + (1..10).map { "关键词$it" }
        val normalized = ExperienceText.normalizeKeywords(raw)
        assertEquals("浏览器", normalized.first())
        assertEquals("网页", normalized[1])
        assertEquals(8, normalized.size)
        assertEquals(1, normalized.count { it == "浏览器" })
    }

    @Test
    fun buildDigestIncludesSectionsAndCapsToolLines() {
        val lines = (1..40).map { "tool_$it 参数: " + "x".repeat(260) }
        val digest = ExperienceText.buildDigest(
            ExperienceTurnInput(
                userText = "帮我查天气",
                assistantText = "已经查好了",
                toolLines = lines,
            )
        )
        assertTrue(digest.contains("【用户请求】"))
        assertTrue(digest.contains("【工具调用记录】"))
        assertTrue(digest.contains("【助手最终回答】"))
        assertTrue(digest.contains("1. tool_1"))
        assertTrue(digest.contains("24. tool_24"))
        assertFalse(digest.contains("25. tool_25"))

        val short = ExperienceText.buildDigest(ExperienceTurnInput("问题", "回答"))
        assertTrue(short.contains("（本次没有调用工具）"))
    }

    @Test
    fun buildDigestRespectsMaxChars() {
        val digest = ExperienceText.buildDigest(
            ExperienceTurnInput("问".repeat(2000), "答".repeat(4000), listOf("工具")),
            maxChars = 500,
        )
        assertTrue(digest.length <= 520)
        assertTrue(digest.endsWith("（已截断）"))
    }

    // ---- v2 召回打分：基于真机经验卡样本 ----

    @Test
    fun hotListQueryRecallsHotListCardAndSynonymsWork() {
        val lib = library()
        val exact = ExperienceText.score("帮我打开问答应用看看热榜前十", hotListCard(), lib)
        assertTrue("exact=$exact", exact >= 0.50f)
        // 同义说法：热搜 → 热榜；口语里的「看看」不稀释匹配
        val synonym = ExperienceText.score("帮我查一下社交应用热搜", hotListCard(), lib)
        assertTrue("synonym=$synonym", synonym >= 0.50f)
        // 只说「去内容应用看看热榜」也应命中，但不相关的卡片不应被带上
        val shortQuery = ExperienceText.score("去内容应用看看热榜", hotListCard(), lib)
        assertTrue("shortQuery=$shortQuery", shortQuery >= 0.50f)
        val unrelated = ExperienceText.score("打开相册找一下昨天的照片", hotListCard(), lib)
        assertTrue("unrelated=$unrelated", unrelated < 0.30f)
        val chat = ExperienceText.score("帮我看看今天天气", hotListCard(), lib)
        assertTrue("chat=$chat", chat < 0.10f)
    }

    @Test
    fun mismatchedActionOrTopicIsNotRecalled() {
        val lib = library()
        // 浏览器 + 网页只撞到「模型列表」卡的一个标题词，动作「总结」对不上 → 不该召回
        val webSummary = ExperienceText.score("帮我用浏览器打开网页总结一下", modelListCard(), lib)
        assertTrue("webSummary=$webSummary", webSummary < 0.30f)
        // 提到「虚拟屏」但要做的是「安装 apk」，不是「打开 App 并搜索」→ 动作冲突大幅降权
        val installApk = ExperienceText.score("安装一个apk到虚拟屏", virtualSearchCard(), lib)
        assertTrue("installApk=$installApk", installApk < 0.30f)
    }

    @Test
    fun specificCardOutranksPartiallyOverlappingCard() {
        val lib = library()
        val query = "帮我给这个模型设置一下价格"
        val pricing = ExperienceText.score(query, modelPricingCard(), lib)
        val modelList = ExperienceText.score(query, modelListCard(), lib)
        assertTrue("pricing=$pricing", pricing >= 0.50f)
        assertTrue("pricing=$pricing modelList=$modelList", pricing > modelList + 0.10f)
        assertTrue("modelList=$modelList", modelList < 0.50f)
    }

    @Test
    fun duplicateHotListCardsMergeViaTitleSimilarity() {
        val a = hotListCard()
        val b = hotListCard(id = "exp-hot-2").copy(
            trigger = "需要启动某手机APP并逐条读取榜单/列表内容（如热榜前十）",
            keywords = listOf("list_apps", "open_app", "display ui", "热榜", "虚拟屏", "swipe"),
            steps = listOf("用 list_apps 检索应用包名", "display open_app 打开应用", "swipe 翻页读取榜单前十条"),
        )
        val sim = ExperienceText.similarity(a, b)
        assertTrue("sim=$sim", sim >= 0.50f)
    }

    // ---- 相对阈值 / 当前应用状态触发 / 分数明细 / App 线索 ----

    @Test
    fun selectRecallsKeepsStrictHitsAndCapsTopK() {
        val a = record(id = "a")
        val b = record(id = "b")
        val c = record(id = "c")
        val scored = listOf(
            ExperienceScored(a, 0.66f),
            ExperienceScored(b, 0.60f),
            ExperienceScored(c, 0.30f),
        )
        assertEquals(listOf("a", "b"), ExperienceText.selectRecalls(scored, topK = 3, minScore = 0.50f).map { it.record.id })
        assertEquals(listOf("a"), ExperienceText.selectRecalls(scored, topK = 1, minScore = 0.50f).map { it.record.id })
        assertTrue("空候选返回空", ExperienceText.selectRecalls(emptyList(), 3, 0.50f).isEmpty())
    }

    @Test
    fun selectRecallsAllowsClearWinnerSlightlyBelowThresholdOnly() {
        val a = record(id = "a")
        val b = record(id = "b")
        // 0.44 略低于 0.50，但达到相对底线（0.50 × 0.84 = 0.42）且领先第二名 0.14 → 单独召回
        val clearWinner = listOf(ExperienceScored(a, 0.44f), ExperienceScored(b, 0.30f))
        assertEquals(listOf("a"), ExperienceText.selectRecalls(clearWinner, 3, 0.50f).map { it.record.id })
        // 第二名只差 0.03 → 两张都不过线时不瞎猜，宁可不召回
        val ambiguous = listOf(ExperienceScored(a, 0.46f), ExperienceScored(b, 0.43f))
        assertTrue(ExperienceText.selectRecalls(ambiguous, 3, 0.50f).isEmpty())
        // 低于相对底线 0.42 → 不召回
        val tooLow = listOf(ExperienceScored(a, 0.40f), ExperienceScored(b, 0.10f))
        assertTrue(ExperienceText.selectRecalls(tooLow, 3, 0.50f).isEmpty())
    }

    @Test
    fun stateHintBoostsCardsForCurrentAppAndAppearsInDetail() {
        val appCard = record(
            id = "exp-app",
            title = "打开目标应用读取热榜",
            trigger = "用户要查看某应用的热榜榜单",
            keywords = listOf("热榜", "榜单"),
            steps = listOf("用 display open_app 打开目标应用", "读取榜单"),
        )
        val q = "今天热榜有什么"
        val withApp = appCard.copy(appHints = listOf("com.example.news"))
        val lib = listOf(withApp, virtualSearchCard())
        val index = ExperienceText.buildIndex(lib)
        val base = ExperienceText.evaluate(q, withApp, index, emptyList(), null).finalScore
        val boosted = ExperienceText.evaluate(q, withApp, index, listOf("com.example.news"), null)
        assertTrue("boosted=${boosted.finalScore} base=$base", boosted.finalScore > base)
        assertEquals("com.example.news", boosted.stateHit)
        assertTrue(boosted.stateBoost > 0f)
        assertTrue(boosted.explain().contains("state[com.example.news]"))
        // 当前界面是另一个应用：不匹配、不加权
        val other = ExperienceText.evaluate(q, withApp, index, listOf("com.example.chat"), null)
        assertEquals(null, other.stateHit)
        assertEquals(base, other.finalScore, 0.0001f)
        // 老卡没有 appHints，但正文里写了应用名：当前应用名也能命中状态
        val textCard = appCard.copy(trigger = "用户在问答应用查看热榜榜单")
        val textIndex = ExperienceText.buildIndex(listOf(textCard))
        val textDetail = ExperienceText.evaluate(q, textCard, textIndex, listOf("问答应用"), null)
        assertEquals("问答应用", textDetail.stateHit)
        assertTrue(textDetail.finalScore > ExperienceText.evaluate(q, textCard, textIndex, emptyList(), null).finalScore)
    }

    @Test
    fun evaluateReportsScoreBreakdownForPricingAndActionConflict() {
        val index = ExperienceText.buildIndex(library())
        val pricing = ExperienceText.evaluate("帮我给这个模型设置一下价格", modelPricingCard(), index, emptyList(), null)
        assertTrue("pricing=${pricing.finalScore}", pricing.finalScore >= 0.50f)
        assertTrue(pricing.titleCov > 0f || pricing.keywordCov > 0f)
        val text = pricing.explain()
        assertTrue(text.contains("title "))
        assertTrue(text.contains("keyword "))
        assertTrue(text.contains("trigger "))
        assertTrue(text.contains("→"))
        val mismatch = ExperienceText.evaluate("安装一个apk到虚拟屏", virtualSearchCard(), index, emptyList(), null)
        assertTrue(mismatch.actionConflict)
        assertTrue(mismatch.explain().contains("actionMismatch"))
    }

    @Test
    fun extractAppHintsFindsPackagesAndSkipsNoise() {
        val lines = listOf(
            "display [成功] 参数:{\"action\":\"open_app\",\"package\":\"com.example.content\"} → 已打开内容应用",
            "foreground [成功] 参数:com.example.qa",
            "ui [成功] 参数:{\"id\":\"com.example.qa:id/title\"} → 问答应用热榜",
            "screenshot [成功] → /storage/emulated/0/Download/file.png",
            "vapor.db / demo.app.json / androidx.compose.ui",
            "list_apps [成功] → com.pencilcore.vapor / android.widget.TextView",
        )
        val hints = ExperienceText.extractAppHints(lines)
        assertTrue(hints.toString(), "com.example.content" in hints)
        assertTrue(hints.toString(), "com.example.qa" in hints)
        assertFalse(hints.any { it.endsWith(".json") || it.endsWith(".db") || it.endsWith(".png") })
        assertFalse(hints.any { it.startsWith("androidx.") || it.startsWith("android.") || it.startsWith("com.pencilcore.vapor") })
        assertTrue(ExperienceText.extractAppHints(emptyList()).isEmpty())
    }

    @Test
    fun normalizeAppHintsTrimsDeduplicatesAndCaps() {
        val raw = listOf("  星图 ", "星图", "com.example.xingtu", "", "x".repeat(100)) + (1..8).map { "app$it" }
        val out = ExperienceText.normalizeAppHints(raw)
        assertEquals("星图", out.first())
        assertEquals(1, out.count { it == "星图" })
        assertEquals(6, out.size)
        assertTrue(out.all { it.length <= 60 })
        assertFalse(out.contains(""))
    }
}