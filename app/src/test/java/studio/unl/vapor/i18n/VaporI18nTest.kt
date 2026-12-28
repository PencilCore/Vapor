// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VaporI18nTest {

    private val originalLocale: Locale = Locale.getDefault()

    @After
    fun tearDown() {
        Locale.setDefault(originalLocale)
        VaporI18n.selectLanguage(VaporLanguage.ZH)
    }

    @Test
    fun englishModeTranslatesExactStrings() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Settings", VaporI18n.localize("设置"))
        assertEquals("Retry", VaporI18n.localize("重试"))
        assertEquals("Language", VaporI18n.localize("语言"))
    }

    @Test
    fun chineseModeKeepsOriginalText() {
        VaporI18n.selectLanguage(VaporLanguage.ZH)
        assertEquals("设置", VaporI18n.localize("设置"))
        assertFalse(VaporI18n.isEnglish())
    }

    @Test
    fun englishModeTranslatesTemplateStrings() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("3 selected", VaporI18n.localize("已选择 3 项"))
        assertEquals("“旧电脑” will be deleted", VaporI18n.localize("「旧电脑」将被删除"))
        assertEquals("3 imported, 2 failed", VaporI18n.localize("已导入 3 个，2 个失败"))
        assertEquals("Exported to /sdcard/Vapor/demo.md", VaporI18n.localize("已导出到 /sdcard/Vapor/demo.md"))
    }

    @Test
    fun autoTitleFailureBannerStringsLocalize() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Auto-title failed: HTTP 429", VaporI18n.localize("自动总结标题失败：HTTP 429"))
        assertEquals("The model didn't return a usable title", VaporI18n.localize("模型没有返回可用的标题"))
        VaporI18n.selectLanguage(VaporLanguage.ZH_HANT)
        assertEquals("自動總結標題失敗：HTTP 429", VaporI18n.localize("自动总结标题失败：HTTP 429"))
    }

    @Test
    fun goalStringsLocalizeIncludingTemplates() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Create goal", VaporI18n.localize("创建持续目标"))
        assertEquals("Goal", VaporI18n.localize("目标"))
        assertEquals("Goal set: 复习五份作业", VaporI18n.localize("已设置持续目标：复习五份作业"))
        assertEquals("Goal: 复习五份作业", VaporI18n.localize("持续目标：复习五份作业"))
        assertEquals(
            "Goal active: 复习五份作业 (auto-continuations 1/3)",
            VaporI18n.localize("持续目标进行中：复习五份作业（自动续跑 1/3）"),
        )
        assertEquals(
            "Goal paused: 复习五份作业 (use /goal resume to continue)",
            VaporI18n.localize("持续目标已暂停：复习五份作业（可用 /goal resume 继续）"),
        )
        assertEquals(
            "Goal blocked: 复习五份作业 — 需要登录",
            VaporI18n.localize("持续目标已受阻：复习五份作业 — 需要登录"),
        )
        assertEquals(
            "Goal complete: 复习五份作业 — 全部提交",
            VaporI18n.localize("持续目标已完成：复习五份作业 — 全部提交"),
        )
        // 目标状态条（GoalStrip）文案与自动续跑模板。
        assertEquals("Goal · Active", VaporI18n.localize("持续目标 · 进行中"))
        assertEquals("Goal · Paused", VaporI18n.localize("持续目标 · 已暂停"))
        assertEquals("Goal · Blocked", VaporI18n.localize("持续目标 · 已受阻"))
        assertEquals("Goal · Complete", VaporI18n.localize("持续目标 · 已完成"))
        assertEquals("Expand goal", VaporI18n.localize("展开持续目标"))
        assertEquals("Collapse goal", VaporI18n.localize("收起持续目标"))
        assertEquals("Pause goal", VaporI18n.localize("暂停目标"))
        assertEquals("Continue", VaporI18n.localize("继续推进"))
        assertEquals("Clear goal", VaporI18n.localize("清除目标"))
        assertEquals("Auto-continuations 3/20", VaporI18n.localize("自动续跑 3/20"))
        VaporI18n.selectLanguage(VaporLanguage.JA)
        assertEquals("継続目標を作成", VaporI18n.localize("创建持续目标"))
        assertEquals("継続目標 · 進行中", VaporI18n.localize("持续目标 · 进行中"))
        assertEquals("自動続行 3/20", VaporI18n.localize("自动续跑 3/20"))
        VaporI18n.selectLanguage(VaporLanguage.KO)
        assertEquals("지속 목표 만들기", VaporI18n.localize("创建持续目标"))
        assertEquals("지속 목표 · 진행 중", VaporI18n.localize("持续目标 · 进行中"))
        assertEquals("자동 계속 3/20", VaporI18n.localize("自动续跑 3/20"))
        VaporI18n.selectLanguage(VaporLanguage.ES)
        assertEquals("Crear objetivo continuo", VaporI18n.localize("创建持续目标"))
        assertEquals("Objetivo · En curso", VaporI18n.localize("持续目标 · 进行中"))
        assertEquals("Continuaciones automáticas 3/20", VaporI18n.localize("自动续跑 3/20"))
        VaporI18n.selectLanguage(VaporLanguage.ZH_HANT)
        assertEquals("建立持續目標", VaporI18n.localize("创建持续目标"))
        assertEquals("持續目標 · 進行中", VaporI18n.localize("持续目标 · 进行中"))
        assertEquals("自動續跑 3/20", VaporI18n.localize("自动续跑 3/20"))
    }

    @Test
    fun unknownTextFallsBackToOriginal() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        // 用户输入 / 模型输出等未收录文本必须原样保留。
        assertEquals("帮我写一段自我介绍，要自然一点", VaporI18n.localize("帮我写一段自我介绍，要自然一点"))
        assertEquals("Settings", VaporI18n.localize("Settings"))
        assertEquals("", VaporI18n.localize(""))
    }

    @Test
    fun switchLanguageInvalidatesLookupCache() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Settings", VaporI18n.localize("设置"))
        VaporI18n.selectLanguage(VaporLanguage.ZH)
        assertEquals("设置", VaporI18n.localize("设置"))
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Settings", VaporI18n.localize("设置"))
    }

    @Test
    fun systemLanguageFollowsChineseLocale() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        VaporI18n.selectLanguage(VaporLanguage.SYSTEM)
        assertFalse(VaporI18n.isEnglish())
        assertEquals("设置", VaporI18n.localize("设置"))

        Locale.setDefault(Locale.US)
        assertTrue(VaporI18n.isEnglish())
        assertEquals("Settings", VaporI18n.localize("设置"))
    }

    @Test
    fun runtimeTwoWayHelper() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Done", VaporI18n.t("完成", "Done"))
        VaporI18n.selectLanguage(VaporLanguage.ZH)
        assertEquals("完成", VaporI18n.t("完成", "Done"))
    }

    private val untranslatedAllowed = setOf("简体中文", "Root")

    @Test
    fun dictionaryHasNoBlankOrUntranslatedEntries() {
        val badExact = VaporStringsEn.exact.filter { (key, value) ->
            value.isBlank() || (value == key && key !in untranslatedAllowed)
        }
        assertTrue("exact 存在空译文或未翻译的条目: ${badExact.keys.take(10)}", badExact.isEmpty())
        val badPatterns = VaporStringsEn.patterns.filter { (key, value) ->
            value.isBlank() || value == key
        }
        assertTrue("patterns 存在空译文或未翻译的条目: ${badPatterns.map { it.first }.take(10)}", badPatterns.isEmpty())
    }

    @Test
    fun patternPlaceholdersMatchBetweenSourceAndTranslation() {
        val bad = VaporStringsEn.patterns.filter { (key, value) ->
            !key.contains("{}") || key.split("{}").size != value.split("{}").size
        }
        assertTrue("模板占位符数量不一致或缺少占位符: ${bad.map { it.first }.take(10)}", bad.isEmpty())
    }

    @Test
    fun duplicateSourcesDoNotResolveToEmptyOrWrongTranslation() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        // 回归：Part6 曾有一条空译文 "来自闪记 · {}" 抢在正常模板前，导致该文案显示为空。
        // 模板只翻译固定文案，占位符里是消息原文（这里保留原样）。
        assertEquals("From note · 测试内容", VaporI18n.localize("来自闪记 · 测试内容"))
        // 回归：Part1 曾重复定义 "{} / {} 条"。
        assertEquals("2 / 5 items", VaporI18n.localize("2 / 5 条"))
    }

    @Test
    fun coversNewlyAddedToolAndPageStrings() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Get time", VaporI18n.localize("获取时间"))
        assertEquals("Read screen", VaporI18n.localize("屏幕读取"))
        assertEquals("System actions", VaporI18n.localize("系统操作"))
        assertEquals("Voice wake", VaporI18n.localize("语音唤醒"))
        assertEquals("Task running", VaporI18n.localize("任务运行中"))
        assertEquals("Time's up", VaporI18n.localize("时间到了"))
        assertEquals("Full", VaporI18n.localize("完全"))
        assertEquals("Interaction", VaporI18n.localize("交互"))
        assertEquals("Plain text", VaporI18n.localize("纯文本"))
    }

    @Test
    fun coversNewlyAddedTemplates() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals(
            "“旧电脑” will be deleted. 2 conversations in it will be moved back to Uncategorized; no conversation content will be lost.",
            VaporI18n.localize("「旧电脑」将被删除，其中的 2 个对话会移回未分类，对话内容不会丢失。"),
        )
        assertEquals(
            "GitHub: connected, 4 tools",
            VaporI18n.localize("GitHub：连接成功，4 个工具"),
        )
        assertEquals("Port 8765 · LAN accessible", VaporI18n.localize("端口 8765 · LAN accessible"))
        assertEquals(
            "2 tools · Standard",
            VaporI18n.localize("外部工具 2 个 · Standard"),
        )
        assertEquals("3 excluded", VaporI18n.localize("3 个已排除"))
        assertEquals("Persona: 小V", VaporI18n.localize("人格：小V"))
        assertEquals("Chat with 小V", VaporI18n.localize("和小V对话"))
        assertEquals("Chat with Vapor", VaporI18n.localize("和Vapor对话"))
        assertEquals("Thinking level: High", VaporI18n.localize("思考强度：High"))
        assertEquals(
            "Local redaction is temporarily off (until 10:30; restores automatically when this turn ends) · Model's reason: needs real address",
            VaporI18n.localize("本地去敏已临时关闭（至 10:30，本轮结束自动恢复）· 模型理由：needs real address"),
        )
        assertEquals(
            "Loading ZONOS3-Mini model 42% (380 / 899 MB)",
            VaporI18n.localize("正在加载 ZONOS3-Mini 模型 42%（380 / 899 MB）"),
        )
        assertEquals("Synthesizing speech…", VaporI18n.localize("正在合成语音…"))
        assertEquals("Voice 01 / 55", VaporI18n.localize("女声 01 / 55"))
        assertEquals("Voice 01", VaporI18n.localize("女声 01"))
        assertEquals("27 voices total", VaporI18n.localize("共 27 种音色"))
        assertEquals("Kokoro ZH/EN TTS", VaporI18n.localize("Kokoro 中英双语语音合成"))
    }

    // ---- 繁體中文 / 日本語 / 한국어 / Español ----

    @Test
    fun traditionalChineseModeTranslatesExactStringsAndTemplates() {
        VaporI18n.selectLanguage(VaporLanguage.ZH_HANT)
        assertFalse(VaporI18n.isEnglish())
        assertEquals("設定", VaporI18n.localize("设置"))
        assertEquals("儲存", VaporI18n.localize("保存"))
        assertEquals("語言", VaporI18n.localize("语言"))
        assertEquals("已選擇 3 項", VaporI18n.localize("已选择 3 项"))
        assertEquals("已匯入 3 個，2 個失敗", VaporI18n.localize("已导入 3 个，2 个失败"))
        // 用户输入 / 未收录文本原样保留。
        assertEquals("帮我写一段自我介绍", VaporI18n.localize("帮我写一段自我介绍"))
    }

    @Test
    fun japaneseModeTranslatesExactStringsAndTemplates() {
        VaporI18n.selectLanguage(VaporLanguage.JA)
        assertFalse(VaporI18n.isEnglish())
        assertEquals("設定", VaporI18n.localize("设置"))
        assertEquals("キャンセル", VaporI18n.localize("取消"))
        assertEquals("システムに従う", VaporI18n.localize("跟随系统"))
        assertEquals("3 項選択済み", VaporI18n.localize("已选择 3 项"))
        assertEquals("3 件がインポートされ、2 件が失敗しました", VaporI18n.localize("已导入 3 个，2 个失败"))
        assertEquals("音声を合成しています…", VaporI18n.localize("正在合成语音…"))
        assertEquals(
            "ローカルマスキングは一時的に無効になっています（10:30まで、本ラウンド終了時に自動で復元されます）· モデル理由：needs real address",
            VaporI18n.localize("本地去敏已临时关闭（至 10:30，本轮结束自动恢复）· 模型理由：needs real address"),
        )
    }

    @Test
    fun koreanModeTranslatesExactStringsAndTemplates() {
        VaporI18n.selectLanguage(VaporLanguage.KO)
        assertFalse(VaporI18n.isEnglish())
        assertEquals("설정", VaporI18n.localize("设置"))
        assertEquals("취소", VaporI18n.localize("取消"))
        assertEquals("다시 시도", VaporI18n.localize("重试"))
        assertEquals("3개 항목 선택됨", VaporI18n.localize("已选择 3 项"))
        assertEquals("3개가 가져오기 완료되었고, 2개는 실패했습니다", VaporI18n.localize("已导入 3 个，2 个失败"))
        assertEquals("음성을 합성하는 중…", VaporI18n.localize("正在合成语音…"))
    }

    @Test
    fun spanishModeTranslatesExactStringsAndTemplates() {
        VaporI18n.selectLanguage(VaporLanguage.ES)
        assertFalse(VaporI18n.isEnglish())
        assertEquals("Configuración", VaporI18n.localize("设置"))
        assertEquals("Reintentar", VaporI18n.localize("重试"))
        assertEquals("Idioma", VaporI18n.localize("语言"))
        assertEquals("Se han seleccionado 3 elementos", VaporI18n.localize("已选择 3 项"))
        assertEquals("Se han importado 3; 2 han fallado", VaporI18n.localize("已导入 3 个，2 个失败"))
        assertEquals("Sintetizando voz...", VaporI18n.localize("正在合成语音…"))
    }

    @Test
    fun newLanguageFallsBackToEnglishThenOriginal() {
        VaporI18n.selectLanguage(VaporLanguage.JA)
        // 词典未收录的中文：渲染层原样返回，显式 t() 回退英文。
        assertEquals("不存在的文案ABC", VaporI18n.localize("不存在的文案ABC"))
        assertEquals("Fallback text", VaporI18n.t("不存在的文案ABC", "Fallback text"))
        // 词典收录的文案按当前语言返回。
        assertEquals("システムに従う", VaporI18n.t("跟随系统", "Follow system"))
        assertEquals("ペルソナ、対話モードと設定", VaporI18n.localize("人格、对话模式与设置"))
    }

    @Test
    fun systemLanguageResolvesTraditionalChineseJapaneseKoreanSpanish() {
        Locale.setDefault(Locale.TRADITIONAL_CHINESE)
        VaporI18n.selectLanguage(VaporLanguage.SYSTEM)
        assertEquals(VaporLanguage.ZH_HANT, VaporI18n.effectiveLanguage)
        assertEquals("設定", VaporI18n.localize("设置"))

        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
        assertEquals(VaporLanguage.ZH, VaporI18n.effectiveLanguage)
        assertEquals("设置", VaporI18n.localize("设置"))

        Locale.setDefault(Locale.JAPANESE)
        assertEquals(VaporLanguage.JA, VaporI18n.effectiveLanguage)
        assertEquals("設定", VaporI18n.localize("设置"))

        Locale.setDefault(Locale.KOREAN)
        assertEquals(VaporLanguage.KO, VaporI18n.effectiveLanguage)
        assertEquals("설정", VaporI18n.localize("设置"))

        Locale.setDefault(Locale("es", "ES"))
        assertEquals(VaporLanguage.ES, VaporI18n.effectiveLanguage)
        assertEquals("Configuración", VaporI18n.localize("设置"))

        Locale.setDefault(Locale.FRANCE)
        assertEquals(VaporLanguage.EN, VaporI18n.effectiveLanguage)
        assertTrue(VaporI18n.isEnglish())
        assertEquals("Settings", VaporI18n.localize("设置"))
    }

    @Test
    fun languageOptionLabelsAreNativeAndSystemIsLocalized() {
        assertEquals("繁體中文", VaporLanguage.ZH_HANT.optionLabel())
        assertEquals("日本語", VaporLanguage.JA.optionLabel())
        assertEquals("한국어", VaporLanguage.KO.optionLabel())
        assertEquals("Español", VaporLanguage.ES.optionLabel())
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("Follow system", VaporLanguage.SYSTEM.optionLabel())
        VaporI18n.selectLanguage(VaporLanguage.JA)
        assertEquals("システムに従う", VaporLanguage.SYSTEM.optionLabel())
        assertEquals(VaporLanguage.JA, VaporLanguage.fromId("ja"))
        assertEquals(VaporLanguage.ZH_HANT, VaporLanguage.fromId("zh-Hant"))
        assertEquals(VaporLanguage.SYSTEM, VaporLanguage.fromId("unknown"))
    }

    @Test
    fun newLanguageDictionariesMatchEnglishKeyCoverage() {
        val enExact = VaporStringsEn.exact.keys
        val enPatterns = VaporStringsEn.patterns.map { it.first }.toSet()
        assertEquals(enExact, VaporStringsZhHant.exact.keys)
        assertEquals(enExact, VaporStringsJa.exact.keys)
        assertEquals(enExact, VaporStringsKo.exact.keys)
        assertEquals(enExact, VaporStringsEs.exact.keys)
        assertEquals(enPatterns, VaporStringsZhHant.patterns.map { it.first }.toSet())
        assertEquals(enPatterns, VaporStringsJa.patterns.map { it.first }.toSet())
        assertEquals(enPatterns, VaporStringsKo.patterns.map { it.first }.toSet())
        assertEquals(enPatterns, VaporStringsEs.patterns.map { it.first }.toSet())
    }

    @Test
    fun cornerActionStringsLocalize() {
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("To top", VaporI18n.localize("到顶部"))
        assertEquals("Select from here to…", VaporI18n.localize("从这里选择到…"))
        assertEquals("Select to here", VaporI18n.localize("选到这里"))
        assertEquals("Start", VaporI18n.localize("起点"))
        assertEquals("Cancel range select", VaporI18n.localize("取消连选"))
        assertEquals("Tap a row as the start, then another as the end", VaporI18n.localize("点一行作为起点，再点一行作为终点"))
        assertEquals(
            "Start: “任务排查” — now tap another row as the end",
            VaporI18n.localize("起点：「任务排查」· 再点一行作为终点"),
        )
    }

    @Test
    fun newLanguageDictionariesHaveNoBlankOrBrokenPlaceholders() {
        assertTableSane("繁中", VaporStringsZhHant.exact, VaporStringsZhHant.patterns)
        assertTableSane("日本語", VaporStringsJa.exact, VaporStringsJa.patterns)
        assertTableSane("한국어", VaporStringsKo.exact, VaporStringsKo.patterns)
        assertTableSane("Español", VaporStringsEs.exact, VaporStringsEs.patterns)
    }

    private fun assertTableSane(name: String, exact: Map<String, String>, patterns: List<Pair<String, String>>) {
        val blank = exact.filterValues { it.isBlank() }.keys + patterns.filter { it.second.isBlank() }.map { it.first }
        assertTrue("$name 存在空译文: ${blank.take(10)}", blank.isEmpty())
        val placeholder = Regex("\\{\\}")
        val broken = patterns
            .filter { (k, v) -> placeholder.findAll(k).count() != placeholder.findAll(v).count() }
            .map { it.first }
        assertTrue("$name 模板占位符数量不一致: ${broken.take(10)}", broken.isEmpty())
    }
}