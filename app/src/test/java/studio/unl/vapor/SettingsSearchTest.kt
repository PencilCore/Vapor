// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.i18n.VaporStringsEn

/**
 * 设置搜索：英文为基准（与当前界面语言无关）+ 模糊匹配（拼写容错 / 有界子序列 / 中英文别名）。
 */
class SettingsSearchTest {

    private val entries = settingsSearchEntries(includeVirtualScreen = true)

    private fun targets(query: String, list: List<SettingsSearchEntry> = entries): List<SettingsSearchTarget> =
        SettingsSearch.search(query, list).map { it.entry.target }

    @Test
    fun englishKeywordsFindEntries() {
        assertEquals(SettingsSearchTarget.Haptics, targets("haptic").first())
        assertEquals(SettingsSearchTarget.NetworkCapability, targets("network").first())
        assertEquals(SettingsSearchTarget.Appearance, targets("dark").first())
        assertEquals(SettingsSearchTarget.Appearance, targets("theme").first())
        assertEquals(SettingsSearchTarget.Voice, targets("tts").first())
        assertEquals(SettingsSearchTarget.VirtualScreen, targets("vd").first())
        assertEquals(SettingsSearchTarget.Subagent, targets("subagent").first())
        assertEquals(SettingsSearchTarget.Mcp, targets("mcp").first())
        assertEquals(SettingsSearchTarget.Terminal, targets("terminal").first())
        assertEquals(SettingsSearchTarget.Privacy, targets("privacy").first())
        assertTrue(targets("voice input").contains(SettingsSearchTarget.Voice))
        assertEquals(SettingsSearchTarget.DisplayCurrency, targets("display currency").first())
        assertEquals(SettingsSearchTarget.ModelRetry, targets("retry").first())
    }

    @Test
    fun fuzzySpellingMatchesWithTyposAndAbbreviations() {
        assertEquals(SettingsSearchTarget.Haptics, targets("hapitc").first())
        assertEquals(SettingsSearchTarget.NetworkCapability, targets("netwrk").first())
        assertEquals(SettingsSearchTarget.NetworkCapability, targets("ntwrk").first())
        assertEquals(SettingsSearchTarget.Appearance, targets("apprearance").first())
        assertEquals(SettingsSearchTarget.VirtualScreen, targets("vscreen").first())
        assertEquals(SettingsSearchTarget.VirtualScreen, targets("vdisp").first())
        // 多词查询里每个词都要命中：一个词拼错仍能靠容错找到。
        assertEquals(SettingsSearchTarget.Appearance, targets("dark mod").first())
    }

    @Test
    fun chineseKeywordsAndAliasesAlsoMatch() {
        assertEquals(SettingsSearchTarget.Appearance, targets("深色").first())
        assertEquals(SettingsSearchTarget.Appearance, targets("深色模式").first())
        assertEquals(SettingsSearchTarget.Storage, targets("备份").first())
        assertEquals(SettingsSearchTarget.ContextCompaction, targets("压缩").first())
        assertEquals(SettingsSearchTarget.Voice, targets("语音").first())
        assertEquals(SettingsSearchTarget.Haptics, targets("震动").first())
        assertEquals(SettingsSearchTarget.Privacy, targets("审批").first())
    }

    @Test
    fun searchStaysEnglishBasedUnderAnyDisplayLanguage() {
        // 模拟非英文界面：标题 / 分组都换成完全不含英文关键词的译文。
        val localizedTitle = { e: SettingsSearchEntry ->
            when (e.target) {
                SettingsSearchTarget.Appearance -> "Apariencia y tema"
                SettingsSearchTarget.Haptics -> "Vibración táctil"
                else -> e.title
            }
        }
        val localizedGroup = { e: SettingsSearchEntry ->
            when (e.group) {
                "交互" -> "Interacción"
                "能力" -> "Capacidades"
                else -> e.group
            }
        }
        val byEnglish = SettingsSearch.search("haptic", entries, displayTitle = localizedTitle, displayGroup = localizedGroup)
        assertEquals(SettingsSearchTarget.Haptics, byEnglish.first().entry.target)
        val byTypo = SettingsSearch.search("apprearance", entries, displayTitle = localizedTitle, displayGroup = localizedGroup)
        assertEquals(SettingsSearchTarget.Appearance, byTypo.first().entry.target)
        // 当前语言的本地化标题只作为补充匹配面。
        val byLocalized = SettingsSearch.search("apariencia", entries, displayTitle = localizedTitle, displayGroup = localizedGroup)
        assertEquals(SettingsSearchTarget.Appearance, byLocalized.first().entry.target)
    }

    @Test
    fun multiTokenQueriesRequireEveryToken() {
        assertEquals(SettingsSearchTarget.Appearance, targets("dark mode").first())
        assertEquals(SettingsSearchTarget.Voice, targets("voice input").first())
        assertEquals(SettingsSearchTarget.DisplayCurrency, targets("display currency").first())
        assertTrue(targets("dark terminal").isEmpty())
        assertTrue(targets("voice zzzzzzzz").isEmpty())
    }

    @Test
    fun blankOrUnknownQueryReturnsNoHits() {
        assertTrue(targets("").isEmpty())
        assertTrue(targets("   ").isEmpty())
        assertTrue(targets("zzzzqqqq").isEmpty())
    }

    @Test
    fun virtualScreenEntryRespectsAvailability() {
        assertTrue(entries.any { it.target == SettingsSearchTarget.VirtualScreen })
        val withoutVirtualScreen = settingsSearchEntries(includeVirtualScreen = false)
        assertFalse(withoutVirtualScreen.any { it.target == SettingsSearchTarget.VirtualScreen })
        assertTrue(targets("virtual", withoutVirtualScreen).none { it == SettingsSearchTarget.VirtualScreen })
    }

    @Test
    fun everyEntryHasCanonicalEnglishNameMatchingDictionary() {
        assertEquals(32, entries.size)
        for (entry in entries) {
            assertTrue("${entry.target} 缺英文规范名", entry.english.isNotBlank())
            assertTrue("${entry.target} 缺检索关键字", entry.keywords.isNotEmpty())
            // 规范英文名必须与英文界面词典的译文一致；MCP 这类非中文词没有词典条目，要求原文即英文。
            val dictionary = VaporStringsEn.translate(entry.title)
            if (dictionary != null) {
                assertEquals("${entry.target} 的英文规范名与词典不一致", dictionary, entry.english)
            } else {
                assertEquals(entry.title, entry.english)
            }
            // 每条都能用自己的英文名搜到自己。
            assertTrue("${entry.target} 搜不到自己的英文名", targets(entry.english).contains(entry.target))
        }
    }
}