// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.core.privacy.SensitiveFilter
import com.pencilcore.vapor.orchestrator.Skill
import com.pencilcore.vapor.orchestrator.ToolExposure
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun okResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun errorResult(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

private fun strProp(description: String): JsonObject = buildJsonObject {
    put("type", "string")
    put("description", description)
}

private fun boolProp(description: String): JsonObject = buildJsonObject {
    put("type", "boolean")
    put("description", description)
}

private fun schema(required: List<String> = emptyList(), block: JsonObjectBuilder.() -> Unit = {}): JsonObject =
    buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject(block))
        if (required.isNotEmpty()) {
            put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
        }
    }

private fun JsonElement?.str(name: String): String? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonElement?.bool(name: String): Boolean? {
    val primitive = (this as? JsonObject)?.get(name) as? JsonPrimitive ?: return null
    primitive.booleanOrNull?.let { return it }
    return when (primitive.contentOrNull?.trim()?.lowercase()) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> null
    }
}

private fun onOff(value: Boolean): String = if (value) "开启" else "关闭"

/**
 * 技能管理工具组（并入 vapor 组，group = "vapor"）：
 * 让模型能看已装技能、读技能正文、从链接 / Markdown / 参数安装或保存技能、启停与删除。
 * 读取类不敏感；安装 / 保存 / 启停 / 删除都是敏感写操作，默认弹窗让用户确认。
 */
internal fun vaporSkillTools(viewModel: ChatViewModel): List<VaporSelfToolEntry> = listOf(
    listSkills(viewModel),
    readSkill(viewModel),
    installSkill(viewModel),
    saveSkill(viewModel),
    setSkillEnabled(viewModel),
    deleteSkill(viewModel),
)

private fun listSkills(viewModel: ChatViewModel): VaporSelfToolEntry = VaporSelfToolEntry(
    tool = AgentTool(
        name = "vapor_list_skills",
        description = "List Vapor's installed skills (builtin and user-installed): name, description, enabled / disabled state, source, body length, " +
            "allowed tools and bundled resource files. Skills are loaded on demand and not listed in the system prompt: discover them with tool_search or this tool, " +
            "then call load_skill or vapor_read_skill for the body. " +
            "Use it before installing, editing, enabling, disabling or deleting a skill.",
        label = "列出技能",
        parameters = schema {
            put("query", strProp("Optional keyword to filter by name or description"))
        },
    ) { _, params, _, _ ->
        val query = params.str("query")
        val all = viewModel.skillInfos()
        val matched = if (query.isNullOrEmpty()) all else all.filter {
            it.name.contains(query, ignoreCase = true) || it.description.contains(query, ignoreCase = true)
        }
        if (all.isEmpty()) return@AgentTool okResult("还没有安装任何技能。")
        if (matched.isEmpty()) return@AgentTool okResult("没有名称或描述包含「$query」的技能（共 ${all.size} 个）。")
        buildString {
            appendLine("已安装技能（共 ${all.size} 个，启用 ${all.count { it.enabled }} 个）")
            matched.forEach { skill ->
                val source = if (skill.source == Skill.SOURCE_USER) "自定义" else "内置"
                val state = if (skill.enabled) "已启用" else "已停用"
                appendLine("- ${skill.name}（$source，$state，正文 ${skill.bodyLength} 字）${skill.description}")
                skill.allowedTools?.takeIf { it.isNotEmpty() }?.let { appendLine("  允许工具：${it.joinToString(", ")}") }
                if (skill.files.isNotEmpty()) appendLine("  附带文件(${skill.files.size})：${skill.files.joinToString(", ")}")
            }
            append("聊天框可直接输入 /技能名 [附加要求] 调用；安装用 vapor_install_skill，启停用 vapor_set_skill_enabled，删除用 vapor_delete_skill。")
        }.trimEnd().let { okResult(it) }
    },
    exposure = ToolExposure.DEFERRED,
    sensitive = false,
)

private fun readSkill(viewModel: ChatViewModel): VaporSelfToolEntry = VaporSelfToolEntry(
    tool = AgentTool(
        name = "vapor_read_skill",
        description = "Read the full instructions (body) of one installed skill by name, plus its bundled resource file list. " +
            "Unlike load_skill this also works for disabled skills (the state is noted) and for inspecting a skill before editing it.",
        label = "读取技能正文",
        parameters = schema(required = listOf("name")) {
            put("name", strProp("Skill name from vapor_list_skills"))
        },
    ) { _, params, _, _ ->
        val name = params.str("name") ?: return@AgentTool errorResult("需要 name（技能名）。")
        val info = viewModel.skillInfos().firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return@AgentTool errorResult(
                "找不到技能：$name。可用技能：${viewModel.skillInfos().joinToString("、") { it.name }.ifEmpty { "（无）" }}",
            )
        val body = viewModel.skillBody(info.name).orEmpty()
        okResult(
            buildString {
                appendLine("技能 ${info.name}（${if (info.source == Skill.SOURCE_USER) "自定义" else "内置"}，${if (info.enabled) "已启用" else "已停用"}）")
                if (info.description.isNotBlank()) appendLine("描述：${info.description}")
                info.allowedTools?.takeIf { it.isNotEmpty() }?.let { appendLine("允许工具：${it.joinToString(", ")}") }
                if (info.files.isNotEmpty()) appendLine("附带文件：${info.files.joinToString(", ")}")
                appendLine()
                append(body)
            }.trimEnd(),
        )
    },
    exposure = ToolExposure.DEFERRED,
    sensitive = false,
)

private fun installSkill(viewModel: ChatViewModel): VaporSelfToolEntry = VaporSelfToolEntry(
    tool = AgentTool(
        name = "vapor_install_skill",
        description = "Install (or overwrite) a user skill in Vapor. Provide one source: " +
            "'url' — an http/https link to a SKILL.md, a .zip skill package (SKILL.md plus optional scripts / references), " +
            "a GitHub repo / tree / blob link, or owner/repo shorthand; " +
            "'markdown' — raw SKILL.md text (front matter optional: name / description / allowed-tools / keywords); " +
            "or 'name' + 'body' (+ optional 'description', 'allowed_tools', 'keywords') to author a new skill. " +
            "The app downloads the link itself; never paste a whole skill body from memory if a link was given. " +
            "Sensitive write: the user confirms before anything is saved.",
        label = "安装技能",
        parameters = schema {
            put("url", strProp("Link to SKILL.md, a .zip skill package, a GitHub repo / file page, or owner/repo"))
            put("markdown", strProp("Raw SKILL.md text, front matter optional"))
            put("name", strProp("Skill name (letters, digits, - and _), used with body or as fallback name"))
            put("description", strProp("One-line description used by tool_search to find the skill"))
            put("body", strProp("Skill instructions (Markdown), used with name"))
            put("allowed_tools", strProp("Comma-separated preferred tool names (optional)"))
            put("keywords", strProp("Comma-separated search keywords / aliases, e.g. Chinese wording (optional, helps tool_search find the skill)"))
        },
    ) { _, params, _, _ ->
        val url = params.str("url")
        val markdown = params.str("markdown")
        val name = params.str("name")
        val body = params.str("body")
        val description = params.str("description").orEmpty()
        val allowedTools = params.str("allowed_tools")
            ?.split(',', ' ', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val keywords = Skill.splitSkillKeywords(params.str("keywords"))
        when {
            url != null -> {
                if (!SkillImport.looksLikeUrl(url)) return@AgentTool errorResult("url 不是可下载的链接：$url")
                val result = viewModel.installSkillFromUrl(url)
                if (!result.ok) return@AgentTool errorResult("安装失败：${result.error.orEmpty()}")
                okResult(describeInstall(result))
            }
            markdown != null -> {
                val bytes = markdown.toByteArray(Charsets.UTF_8)
                val result = viewModel.installSkillBytes(bytes, sourceUrl = null, fallbackName = name ?: "imported-skill")
                if (!result.ok) return@AgentTool errorResult("安装失败：${result.error.orEmpty()}")
                okResult(describeInstall(result))
            }
            name != null && body != null -> {
                val saved = viewModel.saveUserSkill(name, description, body, allowedTools, keywords)
                    ?: return@AgentTool errorResult("保存失败：名称只能包含字母、数字、- 与 _，且不能与内置技能重名。")
                okResult("已保存技能 $saved。聊天框可输入 /$saved 直接调用，或在技能页查看。")
            }
            else -> errorResult("需要 url、markdown，或 name + body 之一。")
        }
    },
    exposure = ToolExposure.DEFERRED,
    sensitive = true,
)

private fun describeInstall(result: SkillInstallResult): String = buildString {
    append("已安装技能 ${result.name}（")
    append(if (result.overwritten) "覆盖了同名技能" else "新技能")
    if (result.files > 0) append("，附带文件 ${result.files} 个")
    result.sourceUrl?.let { append("，来源：$it") }
    append("）。聊天框可输入 /${result.name} 直接调用，或在「设置 → 能力 → 技能」里管理。")
}

private fun saveSkill(viewModel: ChatViewModel): VaporSelfToolEntry = VaporSelfToolEntry(
    tool = AgentTool(
        name = "vapor_save_skill",
        description = "Create or overwrite a user skill from name + description + body (+ optional allowed_tools, keywords). " +
            "Use vapor_install_skill instead when the skill comes from a link, a zip package or a SKILL.md document. " +
            "Cannot overwrite builtin skills (copy them to a new name first). Sensitive write: the user confirms.",
        label = "保存技能",
        parameters = schema(required = listOf("name", "body")) {
            put("name", strProp("Skill name (letters, digits, - and _)"))
            put("description", strProp("One-line description used by tool_search to find the skill"))
            put("body", strProp("Skill instructions (Markdown)"))
            put("allowed_tools", strProp("Comma-separated preferred tool names (optional)"))
            put("keywords", strProp("Comma-separated search keywords / aliases (optional; omitted = keep the skill's existing keywords)"))
        },
    ) { _, params, _, _ ->
        val name = params.str("name") ?: return@AgentTool errorResult("需要 name（技能名）。")
        val body = params.str("body") ?: return@AgentTool errorResult("需要 body（技能正文）。")
        val description = params.str("description").orEmpty()
        val sensitive = SensitiveFilter.hitAny(description, body)
        if (sensitive != null) {
            return@AgentTool errorResult("未保存：技能内容里有${sensitive.label}等敏感信息（密码、验证码、证件号、卡号、API Key 不允许写进技能草稿）。")
        }
        val allowedTools = params.str("allowed_tools")
            ?.split(',', ' ', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val keywords = Skill.splitSkillKeywords(params.str("keywords"))
        val saved = viewModel.saveUserSkill(name, description, body, allowedTools, keywords)
            ?: return@AgentTool errorResult("保存失败：名称只能包含字母、数字、- 与 _，且不能与内置技能重名。")
        okResult("已保存技能 $saved。聊天框可输入 /$saved 直接调用，或在「设置 → 能力 → 技能」里编辑。")
    },
    exposure = ToolExposure.DEFERRED,
    sensitive = true,
)

private fun setSkillEnabled(viewModel: ChatViewModel): VaporSelfToolEntry = VaporSelfToolEntry(
    tool = AgentTool(
        name = "vapor_set_skill_enabled",
        description = "Enable or disable an installed skill (builtin or user). A disabled skill is no longer found by tool_search and cannot be loaded or used; " +
            "it stays installed and can be enabled again. Sensitive write: the user confirms.",
        label = "启停技能",
        parameters = schema(required = listOf("name", "enabled")) {
            put("name", strProp("Skill name"))
            put("enabled", boolProp("true to enable, false to disable"))
        },
    ) { _, params, _, _ ->
        val name = params.str("name") ?: return@AgentTool errorResult("需要 name（技能名）。")
        val enabled = params.bool("enabled") ?: return@AgentTool errorResult("需要 enabled（true / false）。")
        val info = viewModel.skillInfos().firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return@AgentTool errorResult("找不到技能：$name。")
        viewModel.setSkillEnabled(info.name, enabled)
        okResult("技能 ${info.name} 已${onOff(enabled)}。")
    },
    exposure = ToolExposure.DEFERRED,
    sensitive = true,
)

private fun deleteSkill(viewModel: ChatViewModel): VaporSelfToolEntry = VaporSelfToolEntry(
    tool = AgentTool(
        name = "vapor_delete_skill",
        description = "Delete a user-installed skill from this device (its SKILL.md and bundled files). " +
            "Builtin skills cannot be deleted — disable them with vapor_set_skill_enabled instead. Sensitive and irreversible: the user confirms.",
        label = "删除技能",
        parameters = schema(required = listOf("name")) {
            put("name", strProp("User skill name"))
        },
    ) { _, params, _, _ ->
        val name = params.str("name") ?: return@AgentTool errorResult("需要 name（技能名）。")
        val info = viewModel.skillInfos().firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return@AgentTool errorResult("找不到技能：$name。")
        if (info.source != Skill.SOURCE_USER) {
            return@AgentTool errorResult("内置技能不能删除，可用 vapor_set_skill_enabled 停用 ${info.name}。")
        }
        val ok = viewModel.deleteUserSkill(info.name)
        if (ok) okResult("已删除技能 ${info.name}。") else errorResult("删除失败：${info.name}")
    },
    exposure = ToolExposure.DEFERRED,
    sensitive = true,
)