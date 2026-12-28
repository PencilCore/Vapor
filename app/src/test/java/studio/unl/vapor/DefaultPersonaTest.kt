// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultPersonaTest {
    @Test
    fun normalizedDefaultPersonaKeepsNameAndDropsRoleplayFields() {
        val raw = Persona(
            id = "custom-id",
            name = "别的名字",
            avatar = "🤖",
            description = " 简洁回答 ",
            tags = listOf("简洁", " 简洁 ", "专业"),
            prompt = "Be brief.",
            examples = "用户：你好\n你：你好。",
            pinned = true,
            category = "角色扮演",
            personality = "冷淡",
            scenario = "深夜",
            firstMes = "你好呀",
            alternateGreetings = listOf("嗨"),
            systemPrompt = "sys",
            postHistoryInstructions = "post",
            authorNote = "note",
            lorebook = listOf(LoreEntry(id = "l1", content = "设定", keys = listOf("关键词"))),
            avatarImage = "/path/x.png",
        )
        val clean = PersonaStore.normalizeDefaultPersona(raw)
        assertEquals(PersonaStore.DEFAULT_PERSONA_ID, clean.id)
        assertEquals(PersonaStore.DEFAULT_NAME, clean.name)
        assertEquals("🤖", clean.avatar)
        assertEquals("简洁回答", clean.description)
        assertEquals(listOf("简洁", "专业"), clean.tags)
        assertEquals("Be brief.", clean.prompt)
        assertEquals("用户：你好\n你：你好。", clean.examples)
        assertFalse(clean.pinned)
        assertTrue(clean.lorebook.isEmpty())
        assertTrue(clean.alternateGreetings.isEmpty())
        assertEquals("", clean.firstMes)
        assertEquals("", clean.personality)
        assertEquals("", clean.scenario)
        assertEquals("", clean.systemPrompt)
        assertEquals("", clean.postHistoryInstructions)
        assertEquals("", clean.authorNote)
        assertEquals("", clean.avatarImage)
    }

    @Test
    fun contentCheckTreatsEmptyAsNotCustomized() {
        assertFalse(
            PersonaStore.hasDefaultPersonaContent(
                PersonaStore.normalizeDefaultPersona(Persona(id = "default", name = "默认人格")),
            ),
        )
        assertTrue(
            PersonaStore.hasDefaultPersonaContent(
                Persona(id = "default", name = "默认人格", prompt = "Be brief."),
            ),
        )
        assertTrue(
            PersonaStore.hasDefaultPersonaContent(
                Persona(id = "default", name = "默认人格", avatar = "🤖"),
            ),
        )
    }

    @Test
    fun customizedDefaultPersonaBuildsPlainPersonaPrompt() {
        val clean = PersonaStore.normalizeDefaultPersona(
            Persona(id = "default", name = "默认人格", description = "默认风格", prompt = "Answer in plain Chinese."),
        )
        val prompt = buildPersonaPrompt(clean)
        assertTrue(prompt.contains("persona \"${PersonaStore.DEFAULT_NAME}\""))
        assertTrue(prompt.contains("Instructions:\nAnswer in plain Chinese."))
    }
}