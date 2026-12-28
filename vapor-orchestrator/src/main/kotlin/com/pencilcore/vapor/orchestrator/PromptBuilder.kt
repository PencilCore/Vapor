// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.orchestrator

/** Read-only view of one prompt section, used by the orchestration page preview. */
data class PromptSectionView(
    val id: String,
    val priority: Int,
    val title: String?,
    val content: String,
    /**
     * 调用方传入的工具名集合（Vapor 传所有已启用工具的稳定集合，保证系统提示跨轮不变、前缀缓存不失效）里
     * 存在匹配项（完全相等或以该字符串为前缀）时才注入该段；为空表示始终注入。
     */
    val requiresTools: List<String> = emptyList(),
) {
    fun matches(visibleToolNames: Set<String>): Boolean =
        requiresTools.isEmpty() || requiresTools.any { req ->
            visibleToolNames.any { name -> name == req || name.startsWith(req) }
        }
}

/**
 * Ordered sections that assemble the system prompt: identity, tool guidance and skill index
 * are kept as separate blocks so callers can insert or replace any part independently.
 */
class PromptBuilder {
    private class Section(
        val id: String,
        val priority: Int,
        val title: String?,
        val requiresTools: List<String>,
        val content: () -> String,
    )

    private val sections = mutableListOf<Section>()

    /**
     * Add or replace a section. Lower [priority] values come first; ties keep insertion order.
     *
     * [requiresTools] gates the section on the tools the model can currently see: pass tool
     * names or name prefixes (e.g. `browser_`). Empty means the section is always included.
     */
    fun section(
        id: String,
        priority: Int = 100,
        title: String? = null,
        requiresTools: List<String> = emptyList(),
        content: () -> String,
    ): PromptBuilder {
        val section = Section(id, priority, title, requiresTools, content)
        val existing = sections.indexOfFirst { it.id == id }
        if (existing >= 0) sections[existing] = section else sections.add(section)
        return this
    }

    fun remove(id: String) {
        sections.removeAll { it.id == id }
    }

    fun has(id: String): Boolean = sections.any { it.id == id }

    /**
     * Assemble the system prompt. When [visibleToolNames] is given, sections gated on tools
     * are skipped unless one of their [PromptSectionView.requiresTools] is visible; `null`
     * includes every section (useful for authoring previews).
     */
    fun build(
        visibleToolNames: Set<String>? = null,
        extraSections: List<PromptSectionView> = emptyList(),
    ): String = (snapshot() + extraSections)
        .sortedBy { it.priority }
        .filter { it.content.isNotEmpty() }
        .filter { visibleToolNames == null || it.matches(visibleToolNames) }
        .mapNotNull { section ->
            when {
                section.title.isNullOrBlank() -> section.content
                else -> "## ${section.title}\n${section.content}"
            }
        }
        .joinToString("\n\n")

    /** Sorted, evaluated sections as they will be sent to the model (empty bodies kept so callers can show them as skipped). */
    fun snapshot(): List<PromptSectionView> = sections
        .sortedBy { it.priority }
        .map { section ->
            PromptSectionView(
                id = section.id,
                priority = section.priority,
                title = section.title,
                content = section.content().trim(),
                requiresTools = section.requiresTools,
            )
        }
}