// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.orchestrator.Skill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SkillStore 的纯逻辑部分：技能名清洗与 SKILL.md 序列化 / 回读。 */
class SkillStoreCodecTest {

    @Test
    fun sanitizeNameKeepsOnlySafeCharacters() {
        assertEquals("my-skill", SkillStore.sanitizeName("My Skill!"))
        assertEquals("upper_case-1", SkillStore.sanitizeName("  UPPER_case-1  "))
        assertEquals("a-b", SkillStore.sanitizeName("--a   b--"))
        assertEquals("usage-cost", SkillStore.sanitizeName("usage-cost"))
        assertNull(SkillStore.sanitizeName(""))
        assertNull(SkillStore.sanitizeName("   "))
        assertNull(SkillStore.sanitizeName("!!!"))
        // 目录穿越写法被清洗成普通名字，不会出现斜杠或点
        val traversal = SkillStore.sanitizeName("../evil/path")
        assertFalse(traversal!!.contains('/'))
        assertFalse(traversal.contains('.'))
        assertEquals(48, SkillStore.sanitizeName("a".repeat(100))!!.length)
    }

    @Test
    fun markdownRoundTripKeepsNameDescriptionToolsAndBody() {
        val skill = Skill(
            name = "my-skill",
            description = "Line1\nLine2",
            body = "  # Body\nDo stuff  ",
            allowedTools = listOf("get_time", "web_search"),
            source = Skill.SOURCE_USER,
        )
        val md = SkillStore.toMarkdownText(skill)
        assertTrue(md.startsWith("---\nname: my-skill\ndescription: Line1 Line2\nallowed-tools: get_time, web_search\n---\n"))
        assertTrue(md.endsWith("# Body\nDo stuff\n"))

        val parsed = Skill.parseMarkdown(md, fallbackName = "ignored", source = Skill.SOURCE_USER)
        assertEquals("my-skill", parsed.name)
        assertEquals("Line1 Line2", parsed.description)
        assertEquals(listOf("get_time", "web_search"), parsed.allowedTools)
        assertEquals("# Body\nDo stuff", parsed.body)
        assertEquals(Skill.SOURCE_USER, parsed.source)
        assertTrue(parsed.enabled)
    }

    @Test
    fun markdownOmitsAllowedToolsWhenEmpty() {
        val md = SkillStore.toMarkdownText(
            Skill(name = "plain", description = "desc", body = "body", allowedTools = null, source = Skill.SOURCE_USER),
        )
        assertFalse(md.contains("allowed-tools"))
        val parsed = Skill.parseMarkdown(md, source = Skill.SOURCE_USER)
        assertEquals("plain", parsed.name)
        assertEquals("desc", parsed.description)
        assertEquals("body", parsed.body)
        assertNull(parsed.allowedTools)
    }
}