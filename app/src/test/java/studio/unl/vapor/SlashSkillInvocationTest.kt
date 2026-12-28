// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlashSkillInvocationTest {

    private fun info(name: String, description: String = "", enabled: Boolean = true) = OrchestrationSkillInfo(
        name = name,
        description = description,
        allowedTools = null,
        bodyLength = 10,
        source = "builtin",
        enabled = enabled,
    )

    private val skills = listOf(
        info("usage-cost", "Estimate spend from token usage and look up missing model prices"),
        info("daily-brief", "每日简报"),
        info("disabled-one", "被停用的技能", enabled = false),
    )

    @Test
    fun emptyQueryListsAllEnabledSkills() {
        val names = SlashCommands.matchingSkills(skills, "").map { it.name }
        assertEquals(listOf("usage-cost", "daily-brief"), names)
    }

    @Test
    fun namePrefixWinsOverDescriptionMatch() {
        val matched = SlashCommands.matchingSkills(skills, "usa").map { it.name }
        assertEquals(listOf("usage-cost"), matched)
    }

    @Test
    fun fallsBackToContainsOnNameOrDescription() {
        assertEquals(listOf("usage-cost"), SlashCommands.matchingSkills(skills, "prices").map { it.name })
        assertEquals(listOf("daily-brief"), SlashCommands.matchingSkills(skills, "简报").map { it.name })
        assertTrue(SlashCommands.matchingSkills(skills, "zzz").isEmpty())
    }

    @Test
    fun disabledSkillsNeverMatch() {
        assertTrue(SlashCommands.matchingSkills(skills, "disabled").isEmpty())
    }

    @Test
    fun parsesSkillInvocationWithArgs() {
        val call = SlashCommands.parseSkill("/usage-cost 看看这个月的花费", listOf("usage-cost", "daily-brief"))
        assertEquals("usage-cost", call?.name)
        assertEquals("看看这个月的花费", call?.args)
    }

    @Test
    fun parsesSkillInvocationWithoutArgsAndIgnoresCase() {
        val call = SlashCommands.parseSkill("/Usage-Cost", listOf("usage-cost"))
        assertEquals("usage-cost", call?.name)
        assertEquals("", call?.args)
    }

    @Test
    fun nonSkillSlashTextIsNotAnInvocation() {
        assertNull(SlashCommands.parseSkill("/unknown", listOf("usage-cost")))
        assertNull(SlashCommands.parseSkill("usage-cost", listOf("usage-cost")))
        assertNull(SlashCommands.parseSkill("/", listOf("usage-cost")))
        assertNull(SlashCommands.parseSkill("/usage-cost-x", listOf("usage-cost")))
    }

    @Test
    fun skillNamesDoNotCollideWithBuiltInCommandsOrTemplates() {
        // 技能名不占用命令命名空间：parse 不认识它，submit 才会回落到 parseSkill。
        assertNull(SlashCommands.parse("/usage-cost"))
        assertTrue(SlashCommands.matching("usage-cost").isEmpty())
    }

    @Test
    fun usageOfShowsSlashPrefix() {
        assertEquals("/usage-cost [附加要求]", SlashCommands.usageOf(info("usage-cost")))
    }
}