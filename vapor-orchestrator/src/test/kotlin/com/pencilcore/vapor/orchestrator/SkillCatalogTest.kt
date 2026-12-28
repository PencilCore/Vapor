// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

import com.pencilcore.vapor.core.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 技能启用 / 禁用、来源标记与 SKILL.md 解析。 */
class SkillCatalogTest {

    private val builtin = Skill(
        name = "daily-brief",
        description = "Summarize the day",
        body = "BUILTIN BODY",
        allowedTools = listOf("get_time"),
        source = Skill.SOURCE_BUILTIN,
    )
    private val user = Skill(
        name = "my-skill",
        description = "User imported skill",
        body = "USER BODY",
        source = Skill.SOURCE_USER,
    )

    @Test
    fun parseMarkdownDefaultsToUserSourceAndStripsFrontMatter() {
        val text = """
            ---
            name: imported
            description: "Quoted summary"
            allowed-tools: get_time web_search, vapor_get_usage
            ---
            # Title
            Body line.
        """.trimIndent().replace("\n", "\r\n")

        val skill = Skill.parseMarkdown(text)
        assertEquals("imported", skill.name)
        assertEquals("Quoted summary", skill.description)
        assertEquals(listOf("get_time", "web_search", "vapor_get_usage"), skill.allowedTools)
        assertEquals("# Title\nBody line.", skill.body)
        assertEquals(Skill.SOURCE_USER, skill.source)
        assertTrue(skill.enabled)
    }

    @Test
    fun parseMarkdownWithoutFrontMatterUsesFallbackNameAndWholeBody() {
        val skill = Skill.parseMarkdown("# Just a body\nDo this.", fallbackName = "my-skill")
        assertEquals("my-skill", skill.name)
        assertEquals("", skill.description)
        assertEquals("# Just a body\nDo this.", skill.body)
        assertEquals(null, skill.allowedTools)
    }

    @Test
    fun parseMarkdownWithUnclosedFrontMatterFallsBackToWholeText() {
        val skill = Skill.parseMarkdown("---\nname: broken\nno closing fence", fallbackName = "fallback")
        assertEquals("fallback", skill.name)
        assertTrue(skill.body.contains("no closing fence"))
    }

    @Test
    fun parseMarkdownKeepsBuiltinSourceWhenAsked() {
        val skill = Skill.parseMarkdown("---\nname: x\ndescription: d\n---\nbody", source = Skill.SOURCE_BUILTIN)
        assertEquals(Skill.SOURCE_BUILTIN, skill.source)
    }

    @Test
    fun enabledCatalogOnlyExposesEnabledSkills() {
        val catalog = SkillCatalog(listOf(builtin, user))
        assertEquals(listOf("daily-brief", "my-skill"), catalog.enabled().map { it.name })
        assertEquals(listOf("daily-brief", "my-skill"), catalog.all().map { it.name })

        assertTrue(catalog.setEnabled("daily-brief", false))
        assertEquals(listOf("my-skill"), catalog.enabled().map { it.name })
        assertEquals(listOf("- my-skill: User imported skill"), catalog.indexText().lines())
        assertFalse(catalog.get("daily-brief")!!.enabled)

        // 禁用不改动其他条目，重新启用后恢复
        assertTrue(catalog.get("my-skill")!!.enabled)
        assertTrue(catalog.setEnabled("daily-brief", true))
        assertTrue(catalog.indexText().contains("daily-brief: Summarize the day"))
        assertEquals(listOf("daily-brief", "my-skill"), catalog.enabled().map { it.name })

        assertFalse(catalog.setEnabled("nope", false))
    }

    @Test
    fun loadSkillToolRefusesDisabledSkillAndListsAvailableOnes() = runTest {
        val catalog = SkillCatalog(listOf(builtin, user))
        catalog.setEnabled("daily-brief", false)
        val loadTool = catalog.createLoadTool()

        val disabled = loadTool.execute("c1", buildJsonObject { put("name", "daily-brief") }, null, null)
        assertTrue(disabled.isError)
        val disabledText = (disabled.content.first() as TextContent).text
        assertTrue(disabledText.contains("disabled"))
        assertTrue(disabledText.contains("my-skill"))
        assertFalse(disabledText.contains("daily-brief: "))

        val unknown = loadTool.execute("c2", buildJsonObject { put("name", "nope") }, null, null)
        assertTrue(unknown.isError)
        assertFalse((unknown.content.first() as TextContent).text.contains("daily-brief"))

        val ok = loadTool.execute("c3", buildJsonObject { put("name", "my-skill") }, null, null)
        assertFalse(ok.isError)
        assertEquals("USER BODY", (ok.content.first() as TextContent).text)
    }

    @Test
    fun parseMarkdownReadsKeywordsFromFrontMatter() {
        val skill = Skill.parseMarkdown(
            "---\nname: k\ndescription: d\nkeywords: 记账, 账本; expense，weight\n---\nbody",
        )
        assertEquals(listOf("记账", "账本", "expense", "weight"), skill.keywords)
        assertTrue(Skill.parseMarkdown("---\nname: k\n---\nbody").keywords.isEmpty())
    }

    @Test
    fun skillSearchMatchesNameKeywordsAndDescriptionButNeverListsEverything() {
        val catalog = SkillCatalog(
            listOf(
                builtin.copy(keywords = listOf("日报", "简报")),
                user.copy(keywords = listOf("记账", "我的账本")),
            ),
        )
        // 名称命中
        assertEquals(listOf("daily-brief"), catalog.search("daily").map { it.name })
        // keywords 别名命中（中文）
        assertEquals(listOf("daily-brief"), catalog.search("帮我做个日报").map { it.name })
        // 中文按字覆盖兜底：别名「记账」命中「帮我记一笔账」，而「日报」不会因为只有一个字蹭中
        assertEquals(listOf("my-skill"), catalog.search("帮我记一笔账").map { it.name })
        // 描述命中
        assertEquals(listOf("my-skill"), catalog.search("imported").map { it.name })
        // 空 query 绝不能退回「列出全部技能」
        assertTrue(catalog.search("").isEmpty())
        assertTrue(catalog.search("   ").isEmpty())
        assertTrue(catalog.searchHints("").isNullOrEmpty())
        // 无关关键词不命中；禁用后不再被检索到
        assertTrue(catalog.search("zzzz").isEmpty())
        catalog.setEnabled("daily-brief", false)
        assertTrue(catalog.search("daily").isEmpty())

        val hints = catalog.searchHints("记账")!!
        assertTrue(hints.contains("- my-skill: User imported skill"))
        assertTrue(hints.contains("load_skill"))
    }

    @Test
    fun registerReplacesSameNameAndUnregisterRemoves() {
        val catalog = SkillCatalog(listOf(user))
        catalog.register(user.copy(description = "Edited", body = "EDITED"))
        assertEquals("Edited", catalog.get("my-skill")!!.description)
        assertEquals("EDITED", catalog.get("my-skill")!!.body)

        catalog.unregister("my-skill")
        assertEquals(null, catalog.get("my-skill"))
        assertTrue(catalog.enabled().isEmpty())
    }
}