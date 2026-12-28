// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.web.WebProviderIds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.ui.components.VaporLogoToyPresets
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.tts.TtsModelPackage
import studio.unl.vapor.workspace.linux.LinuxSandboxSpec

/**
 * vapor_update_settings 的扩展设置项：把设置页里其余全部开关 / 数值 / 列表都暴露给模型
 * （顶层杂项、工具审批模板、隐私、知识库、长期记忆、工具检索、经验库、联网搜索、MCP、
 * 语音、我的 Vapor、我的人设、语音唤醒、系统小帮手、闪记、Linux 镜像）。
 *
 * 主列表见 VaporSettingsRegistry.kt；这里独立成文件，避免主列表继续膨胀。
 * 每一项目都走 App 侧校验与归一化（normalized / clamped），非法值抛 [SettingException]。
 */

// ---- 通用解析 / 构造辅助 ----

private fun optionalStrSpec(key: String, description: String, apply: (ChatViewModel, String) -> String): SettingSpec =
    SettingSpec(key, description, SettingValueType.STRING) { vm, element ->
        val raw = when (element) {
            is JsonPrimitive -> element.contentOrNull?.trim().orEmpty()
            else -> throw SettingException("$key 需要一个字符串")
        }
        apply(vm, raw)
    }

private fun numListSpec(key: String, description: String, apply: (ChatViewModel, List<Double>) -> String): SettingSpec =
    SettingSpec(key, description, SettingValueType.NUMBER_LIST) { vm, element ->
        val array = element as? JsonArray ?: throw SettingException("$key 需要数字数组，例如 [0.37, 0, 0.63, 1]")
        val numbers = array.map { item ->
            val primitive = item as? JsonPrimitive ?: throw SettingException("$key 需要数字数组")
            val value = primitive.contentOrNull?.trim()?.toDoubleOrNull()
                ?: throw SettingException("$key 需要数字数组，收到：${primitive.contentOrNull}")
            if (!value.isFinite()) throw SettingException("$key 需要有效数字")
            value
        }
        apply(vm, numbers)
    }

// ---- 顶层杂项（悬浮球 / 联网倾向 / 前台倾向 / 置顶模型） ----

private val CORE_EXTRA_SPECS: List<SettingSpec> = listOf(
    boolSpec(
        "floatingBallEnabled",
        "Floating ball master switch: off hides the floating ball / capsule everywhere (default on)",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(floatingBallEnabled = enabled) }
        "悬浮球已${onOffLabel(enabled)}"
    },
    strSpec(
        "networkTendency",
        "Network lookup tendency (2D switch: prefer / only × web search / browser, plus auto). " +
            "Effect is applied at the tool layer immediately: prefer (web_search / browser) makes that entry resident (always in the tool list) and the other on demand; " +
            "only (web_search_only / browser_only) additionally disables the other tool group (not sent, not searchable, direct calls rejected). " +
            "web_search (prefer web search) / browser (prefer built-in browser) / web_search_only (only web search, browser disabled) / " +
            "browser_only (only browser, web_search and web_fetch disabled) / auto (model decides, defaults unchanged)",
        listOf("web_search", "browser", "web_search_only", "browser_only", "auto"),
    ) { vm, raw ->
        val tendency = when (raw.trim().lowercase()) {
            "web_search", "web", "search", "联网", "联网搜索", "倾向联网" -> NetworkTendency.WEB_SEARCH
            "browser", "浏览器", "倾向浏览器" -> NetworkTendency.BROWSER
            "web_search_only", "web_only", "search_only", "仅联网", "只联网", "仅联网搜索" -> NetworkTendency.WEB_SEARCH_ONLY
            "browser_only", "only_browser", "仅浏览器", "只用浏览器" -> NetworkTendency.BROWSER_ONLY
            "auto", "自动" -> NetworkTendency.AUTO
            else -> throw SettingException(
                "未知联网倾向：$raw。可用：web_search / browser / web_search_only / browser_only / auto",
            )
        }
        vm.applyNetworkTendency(tendency)
        "联网倾向：${tendency.label}"
    },
    strSpec(
        "screenTendency",
        "On-screen execution tendency (2D switch: prefer / only × virtual display / foreground, plus auto): " +
            "virtual (prefer virtual display) / foreground (prefer foreground overlay) / virtual_only (only virtual display, never foreground) / " +
            "foreground_only (only foreground, never virtual display) / auto (model decides)",
        listOf("virtual", "foreground", "virtual_only", "foreground_only", "auto"),
    ) { vm, raw ->
        val tendency = when (raw.trim().lowercase()) {
            "virtual", "虚拟屏", "倾向虚拟屏" -> ScreenTendency.VIRTUAL
            "foreground", "前台", "倾向前台" -> ScreenTendency.FOREGROUND
            "virtual_only", "only_virtual", "仅虚拟屏", "只用虚拟屏" -> ScreenTendency.VIRTUAL_ONLY
            "foreground_only", "only_foreground", "仅前台", "只用前台" -> ScreenTendency.FOREGROUND_ONLY
            "auto", "自动" -> ScreenTendency.AUTO
            else -> throw SettingException(
                "未知前台倾向：$raw。可用：virtual / foreground / virtual_only / foreground_only / auto",
            )
        }
        vm.applyScreenTendency(tendency)
        "前台实现倾向：${tendency.label}"
    },
    strListSpec(
        "pinnedModels",
        "Models pinned at the top of the model picker, as entries like \"providerId/modelId\" or a model name/id (replaces the list; empty clears; max ${VaporSettings.MAX_PINNED_MODELS})",
    ) { vm, items ->
        if (items.isEmpty()) {
            vm.applySelfSettings { it.copy(pinnedModels = emptyList()) }
            return@strListSpec "已清空置顶模型"
        }
        val resolved = items.map { query ->
            vm.resolveModel(query) ?: throw SettingException("找不到模型：$query。可先调用 vapor_list_models 查看。")
        }.distinctBy { it.first.id to it.second.modelId }.take(VaporSettings.MAX_PINNED_MODELS)
        vm.applySelfSettings { s ->
            s.copy(pinnedModels = resolved.map { (provider, model) -> RecentModelRef(provider.id, model.modelId) })
        }
        "已置顶 ${resolved.size} 个模型：" + resolved.joinToString("、") { "${it.first.name}/${it.second.title}" }
    },
)

// ---- 工具审批（模板切换 / 编辑 / 新建 / 删除；命令黑名单 / 白名单） ----

private val APPROVAL_EXTRA_SPECS: List<SettingSpec> = listOf(
    strSpec(
        "toolApproval.templateName",
        "Rename the active approval template (1–16 chars)",
    ) { vm, raw ->
        val applied = vm.applySelfSettings { s ->
            s.copy(toolApproval = s.toolApproval.withActiveTemplate { it.copy(name = raw) })
        }.toolApproval
        "当前审批模板已重命名为「${applied.activeTemplate().name}」"
    },
    boolSpec(
        "toolApproval.confirmSensitive",
        "Active approval template: whether sensitive tools require the confirmation dialog (false = all tools run directly without prompts)",
    ) { vm, enabled ->
        val applied = vm.applySelfSettings { s ->
            s.copy(toolApproval = s.toolApproval.withActiveTemplate { it.copy(confirmSensitive = enabled) })
        }.toolApproval
        approvalSummary(vm, applied)
    },
    strListSpec(
        "toolApproval.commandBlacklist",
        "Replace the active template's command blacklist (glob patterns like \"rm -rf *\"; matching shell/root commands are refused; empty list clears)",
    ) { vm, patterns ->
        val applied = vm.applySelfSettings { s ->
            s.copy(toolApproval = s.toolApproval.withActiveTemplate { it.copy(commandBlacklist = patterns) })
        }.toolApproval
        val list = applied.activeTemplate().commandBlacklist
        if (list.isEmpty()) "已清空当前模板的命令黑名单" else "当前模板命令黑名单 ${list.size} 条：${list.joinToString("、")}"
    },
    strListSpec(
        "toolApproval.commandWhitelist",
        "Replace the global command whitelist (glob patterns; matching shell/root/terminal commands skip confirmation, the command blacklist and hard blocks — high risk; empty list clears)",
    ) { vm, patterns ->
        val applied = vm.applySelfSettings { s ->
            s.copy(toolApproval = s.toolApproval.copy(commandWhitelist = patterns))
        }.toolApproval
        val list = applied.commandWhitelist
        if (list.isEmpty()) "已清空命令白名单" else "命令白名单 ${list.size} 条：${list.joinToString("、")}（命中即跳过确认与拦截）"
    },
    strSpec(
        "toolApproval.newTemplate",
        "Create a new custom approval template by copying the active one and switch to it (name ≤ 16 chars; max ${ApprovalTemplate.MAX_TEMPLATES} templates)",
    ) { vm, name ->
        var newId: String? = null
        val applied = vm.applySelfSettings { s ->
            val current = s.toolApproval.normalized()
            val pair = current.withNewTemplate(current.activeTemplate(), name)
                ?: throw SettingException("审批模板已达上限（${ApprovalTemplate.MAX_TEMPLATES} 个），请先删除一个自定义模板")
            newId = pair.second
            s.copy(toolApproval = pair.first)
        }.toolApproval
        "已新建并切换到模板：${applied.activeTemplate().name}（$newId）"
    },
    strSpec(
        "toolApproval.deleteTemplate",
        "Delete a custom (non-builtin) approval template by id or name; if it was active, switches back to ask (built-in templates cannot be deleted)",
    ) { vm, query ->
        val current = vm.settings.toolApproval.normalized()
        val cleaned = query.trim()
        val target = current.templates.firstOrNull {
            !it.builtin && (it.id.equals(cleaned, ignoreCase = true) || it.name.equals(cleaned, ignoreCase = true))
        } ?: throw SettingException(
            "找不到可删除的自定义模板：$query。内置模板不可删除；自定义模板：" +
                current.templates.filter { !it.builtin }.joinToString("、") { "${it.name}(${it.id})" }.ifEmpty { "无" },
        )
        val applied = vm.applySelfSettings { s ->
            val cur = s.toolApproval.normalized()
            s.copy(
                toolApproval = cur.copy(
                    templates = cur.templates.filterNot { it.id == target.id },
                    mode = if (cur.mode == target.id) ToolApprovalSettings.MODE_ASK else cur.mode,
                ),
            )
        }.toolApproval
        "已删除模板「${target.name}」（${approvalSummary(vm, applied)}）"
    },
)

// ---- 隐私（网络） ----

private val PRIVACY_EXTRA_SPECS: List<SettingSpec> = listOf(
    boolSpec(
        "privacy.allowInsecureHttp",
        "Allow plain HTTP (not HTTPS) connections to remote model endpoints (default off; local / LAN addresses are always allowed)",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(privacy = it.privacy.copy(allowInsecureHttp = enabled)) }
        "允许明文 HTTP 模型端点已${onOffLabel(enabled)}"
    },
)

// ---- 知识库 / 长期记忆 / 工具检索 / 经验库（编排页） ----

private val RETRIEVAL_EXTRA_SPECS: List<SettingSpec> = listOf(
    boolSpec(
        "knowledge.autoInject",
        "Knowledge base: automatically retrieve and inject relevant entries before each turn",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(knowledge = it.knowledge.copy(autoInject = enabled).clamped()) }
        "知识库自动注入已${onOffLabel(enabled)}"
    },
    intSpec("knowledge.maxInjectChars", "Knowledge base: max injected characters per turn (1000–30000)", 1000.0, 30_000.0) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(knowledge = it.knowledge.copy(maxInjectChars = value).clamped()) }.knowledge
        "知识库注入预算：${applied.maxInjectChars} 字符"
    },
    intSpec("knowledge.defaultTopK", "Knowledge base: default number of entries to retrieve (1–20)", 1.0, 20.0) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(knowledge = it.knowledge.copy(defaultTopK = value).clamped()) }.knowledge
        "知识库默认召回条数：${applied.defaultTopK}"
    },
    numSpec("knowledge.minScore", "Knowledge base: minimum relevance score for recall (0.10–0.60; hybrid score = vector 0.72 + keyword 0.28)", 0.10, 0.60) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(knowledge = it.knowledge.copy(minScore = value.toFloat()).clamped()) }.knowledge
        "知识库召回最低相关度：${"%.2f".format(applied.minScore)}"
    },

    intSpec(
        "memory.maxChars",
        "memory.md: max characters assembled into each conversation's context (300–8000; longer content is truncated with a note, memory_read still returns the full file)",
        300.0,
        8000.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(memory = it.memory.copy(maxChars = value).clamped()) }.memory
        "memory.md 拼装上限：${applied.maxChars} 字"
    },
    intSpec(
        "memory.trashRetentionDays",
        "Trash auto-delete days shared by conversations / flashes: 0 = never auto-delete, otherwise 1–365 (default 30)",
        0.0,
        365.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(memory = it.memory.copy(trashRetentionDays = value).clamped()) }.memory
        if (applied.trashRetentionDays <= 0) "回收站：永不自动删除" else "回收站：${applied.trashRetentionDays} 天后自动删除"
    },

    intSpec("toolRetrieval.topK", "Tool retrieval: number of most relevant tools recalled each turn (3–10)", 3.0, 10.0) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(toolRetrieval = it.toolRetrieval.copy(topK = value).clamped()) }.toolRetrieval
        "工具检索条数：${applied.topK}"
    },
    numSpec("toolRetrieval.minScore", "Tool retrieval: minimum relevance score threshold (0.10–0.60)", 0.10, 0.60) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(toolRetrieval = it.toolRetrieval.copy(minScore = value.toFloat()).clamped()) }.toolRetrieval
        "工具检索最低相关度：${applied.minScore}"
    },

    boolSpec(
        "automation.promptExtract",
        "Automation / experience bank: show a prompt asking whether to extract an experience card after a successful task",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(automation = it.automation.copy(promptExtract = enabled).clamped()) }
        "任务成功后提示提炼经验已${onOffLabel(enabled)}"
    },
    intSpec(
        "automation.promptThreshold",
        "Automation / experience bank: minimum tool steps before offering to extract an experience card (12–50, default 12)",
        12.0,
        50.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(automation = it.automation.copy(promptThreshold = value).clamped()) }.automation
        "提炼提示所需最少工具步骤：${applied.promptThreshold}"
    },
    // 经验库注入已改为用户在界面手动勾选（automation.injectIds），不再有自动召回开关 / topK / 阈值；injectIds 只允许用户选择，模型不可写。
)

// ---- 联网搜索后端配置（开关与 prefer 见 features.webSearch / features.webSearchPrefer） ----

private val WEB_SEARCH_EXTRA_SPECS: List<SettingSpec> = listOf(
    strSpec(
        "webSearch.provider",
        "Web search backend: " + WebProviderIds.ALL.joinToString(" / ") { "${it}(${WebProviderIds.label(it)})" },
        WebProviderIds.ALL,
    ) { vm, raw ->
        val provider = WebProviderIds.ALL.firstOrNull {
            it.equals(raw.trim(), ignoreCase = true) || WebProviderIds.label(it).equals(raw.trim(), ignoreCase = true)
        } ?: throw SettingException(
            "未知搜索后端：$raw。可用：" + WebProviderIds.ALL.joinToString(" / ") { "${it}(${WebProviderIds.label(it)})" },
        )
        vm.applySelfSettings { it.copy(webSearch = it.webSearch.copy(provider = provider).clamped()) }
        "联网搜索后端：${WebProviderIds.label(provider)}（$provider）"
    },
    optionalStrSpec(
        "webSearch.apiKey",
        "Web search backend API key (empty string clears; not shown in results)",
    ) { vm, raw ->
        vm.applySelfSettings { it.copy(webSearch = it.webSearch.copy(apiKey = raw).clamped()) }
        if (raw.isEmpty()) "联网搜索 API Key 已清空" else "联网搜索 API Key 已保存"
    },
    optionalStrSpec(
        "webSearch.baseUrl",
        "SearXNG instance base URL (only used when webSearch.provider = searxng; empty string clears)",
    ) { vm, raw ->
        val applied = vm.applySelfSettings { it.copy(webSearch = it.webSearch.copy(baseUrl = raw).clamped()) }.webSearch
        if (applied.baseUrl.isEmpty()) "SearXNG 地址已清空" else "SearXNG 地址：${applied.baseUrl}"
    },
    intSpec("webSearch.maxResults", "Web search: number of results per search (1–10, default 5)", 1.0, 10.0) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(webSearch = it.webSearch.copy(maxResults = value).clamped()) }.webSearch
        "联网搜索返回条数：${applied.maxResults}"
    },
    intSpec("webSearch.timeoutSec", "Web search: request timeout in seconds (5–60, default 20)", 5.0, 60.0) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(webSearch = it.webSearch.copy(timeoutSec = value).clamped()) }.webSearch
        "联网搜索超时：${applied.timeoutSec} 秒"
    },
    intSpec(
        "webSearch.fetchMaxChars",
        "Web fetch: max characters kept from a fetched page (1000–20000, default 8000)",
        1000.0,
        20_000.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(webSearch = it.webSearch.copy(fetchMaxChars = value).clamped()) }.webSearch
        "网页抓取最大字符数：${applied.fetchMaxChars}"
    },
)

// ---- MCP（Client / 外部 Server 列表 / 内置 Server 监听 / 访问档位） ----

private fun parseMcpServers(key: String, element: JsonElement): List<McpServerConfig> {
    val array = when (element) {
        is JsonArray -> element
        is JsonPrimitive -> {
            val text = element.contentOrNull?.trim().orEmpty()
            if (text.isEmpty()) return emptyList()
            val parsed = runCatching { Json.parseToJsonElement(text) }.getOrNull()
            parsed as? JsonArray
                ?: throw SettingException("$key 需要 JSON 数组，例如 [{\"id\":\"fs\",\"name\":\"Files\",\"url\":\"http://...\"}]")
        }
        else -> throw SettingException("$key 需要 JSON 数组，例如 [{\"id\":\"fs\",\"name\":\"Files\",\"url\":\"http://...\"}]")
    }
    return array.map { item ->
        val obj = item as? JsonObject
            ?: throw SettingException("$key 的每一项需要是对象 {id,name,url,headers,enabled}")
        fun str(name: String): String = (obj[name] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val id = str("id")
        val url = str("url")
        if (id.isEmpty() || url.isEmpty()) throw SettingException("$key 的每一项都需要非空的 id 和 url")
        val headers = (obj["headers"] as? JsonObject)?.entries?.mapNotNull { (headerName, headerValue) ->
            val value = (headerValue as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            headerName.trim().takeIf { it.isNotEmpty() }?.let { it to value }
        }?.toMap() ?: emptyMap()
        val enabled = (obj["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true
        McpServerConfig(id = id, name = str("name"), url = url, headers = headers, enabled = enabled)
    }
}

private val MCP_EXTRA_SPECS: List<SettingSpec> = listOf(
    boolSpec(
        "mcp.enabled",
        "MCP Client master switch: let Vapor call tools on the external MCP servers in mcp.servers",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(mcp = it.mcp.copy(enabled = enabled).normalized()) }
        "MCP Client 已${onOffLabel(enabled)}"
    },
    intSpec("mcp.port", "Built-in MCP server listening port (1024–65535, default 8765)", 1024.0, 65_535.0) { vm, value ->
        if (value !in 1024..65_535) throw SettingException("MCP 端口需要在 1024–65535 之间，收到：$value")
        val applied = vm.applySelfSettings { it.copy(mcp = it.mcp.copy(port = value).normalized()) }.mcp
        "内置 MCP 端口：${applied.port}"
    },
    boolSpec(
        "mcp.allowLan",
        "Built-in MCP server listen on the LAN (true) or only 127.0.0.1 (false)",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(mcp = it.mcp.copy(allowLan = enabled).normalized()) }
        "内置 MCP 允许局域网访问已${onOffLabel(enabled)}"
    },
    optionalStrSpec(
        "mcp.token",
        "Built-in MCP server bearer token (empty string auto-generates a new token while external access is on; value is never shown in results)",
    ) { vm, raw ->
        val applied = vm.applySelfSettings { it.copy(mcp = it.mcp.copy(token = raw).normalized()) }.mcp
        if (applied.token.isEmpty()) "MCP token 已清空" else "MCP token 已更新（不回显）"
    },
    SettingSpec(
        "mcp.servers",
        "External MCP servers list as an array of objects {id, name, url, headers?, enabled?} (replaces the list; empty array clears). " +
            "id and url are required; name defaults to url; headers is an object of string values; enabled defaults to true. " +
            "A JSON-encoded array string is also accepted",
        SettingValueType.OBJECT_ARRAY,
    ) { vm, element ->
        val servers = parseMcpServers("mcp.servers", element)
        val applied = vm.applySelfSettings { it.copy(mcp = it.mcp.copy(servers = servers).normalized()) }.mcp
        if (applied.servers.isEmpty()) "已清空外部 MCP Server 列表" else
            "外部 MCP Server ${applied.servers.size} 个：" + applied.servers.joinToString("、") {
                "${it.name}${if (it.enabled) "" else "（停用）"}"
            }
    },
    strSpec(
        "mcp.security.accessLevel",
        "Built-in MCP server access level for external callers: off (default, not listening) / read_only / standard (sensitive pages need user confirmation) / full (everything except permanently forbidden tools)",
        McpSecuritySettings.LEVELS,
    ) { vm, raw ->
        val cleaned = raw.trim().lowercase()
        val level = when (cleaned) {
            "off", "none", "关", "关闭" -> McpSecuritySettings.LEVEL_OFF
            "read_only", "readonly", "read", "只读" -> McpSecuritySettings.LEVEL_READ_ONLY
            "standard", "标准" -> McpSecuritySettings.LEVEL_STANDARD
            "full", "all", "完全", "全部", "完全访问" -> McpSecuritySettings.LEVEL_FULL
            else -> throw SettingException("未知 MCP 访问档位：$raw。可用：off / read_only / standard / full")
        }
        val applied = vm.applySelfSettings {
            it.copy(mcp = it.mcp.copy(security = it.mcp.security.copy(accessLevel = level)).normalized())
        }.mcp
        "外部 MCP 访问档位：${applied.security.accessLevel}"
    },
    strListSpec(
        "mcp.security.excludedTools",
        "Built-in MCP server: tool names excluded from the current access level (can only remove tools; replaces the set; empty clears)",
    ) { vm, names ->
        val applied = vm.applySelfSettings {
            it.copy(mcp = it.mcp.copy(security = it.mcp.security.copy(excludedTools = names.toSet())).normalized())
        }.mcp
        val excluded = applied.security.excludedTools
        if (excluded.isEmpty()) "已清空 MCP 排除工具" else "MCP 排除工具：${excluded.joinToString("、")}"
    },
)

// ---- 语音（朗读 / 合成 / 识别 / 远端 TTS / ZONOS3 调校 / 在线语音） ----

private val VOICE_EXTRA_SPECS: List<SettingSpec> = listOf(
    boolSpec("voice.autoReadReplies", "Voice: automatically read assistant replies aloud") { vm, enabled ->
        vm.applySelfSettings { it.copy(voice = it.voice.copy(autoReadReplies = enabled).normalized()) }
        "自动朗读回复已${onOffLabel(enabled)}"
    },
    boolSpec("voice.followReading", "Voice: while reading aloud, highlight the current sentence in chat and auto-scroll to it") { vm, enabled ->
        vm.applySelfSettings { it.copy(voice = it.voice.copy(followReading = enabled).normalized()) }
        "朗读跟随已${onOffLabel(enabled)}"
    },
    strSpec(
        "voice.ttsModelId",
        "Voice TTS engine id: " + VoiceModels.TTS_MODELS.joinToString(" / ") { "${it.id}(${it.title})" } +
            " / ${TtsModelPackage.REMOTE_TTS_ID}(远端 Style-Bert-VITS2) / user-tts-… (imported model)",
    ) { vm, raw ->
        val id = raw.trim()
        if (!VoiceModels.isBuiltinTtsId(id) && !VoiceModels.isUserTtsId(id) && !VoiceModels.isRemoteTtsId(id)) {
            throw SettingException(
                "未知语音合成模型：$raw。内置：${VoiceModels.TTS_MODELS.joinToString(" / ") { it.id }}；远端：${TtsModelPackage.REMOTE_TTS_ID}；导入模型：user-tts-…",
            )
        }
        val applied = vm.applySelfSettings { it.copy(voice = it.voice.copy(ttsModelId = id).normalized()) }.voice
        "语音合成模型：${applied.ttsModelId}"
    },
    intSpec(
        "voice.ttsSpeakerId",
        "Voice TTS speaker / voice id (clamped to the selected model's valid range: Kokoro 3–57, VITS 0–186, ZONOS3 0–26, imported 0–255)",
        0.0,
        255.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(voice = it.voice.copy(ttsSpeakerId = value).normalized()) }.voice
        "音色：${applied.ttsSpeakerId}（模型 ${applied.ttsModelId}）"
    },
    numSpec("voice.ttsSpeed", "Voice TTS speaking speed multiplier (0.5–2.0, default 1.0)", 0.5, 2.0) { vm, value ->
        val applied = vm.applySelfSettings { it.copy(voice = it.voice.copy(ttsSpeed = value.toFloat()).normalized()) }.voice
        "语速：${applied.ttsSpeed}×"
    },
    strSpec(
        "voice.ttsMode",
        "Voice output mode: offline (local models / imported model / remote Style-Bert-VITS2) / online (OpenAI-compatible /audio/speech)",
        listOf("offline", "online"),
    ) { vm, raw ->
        val mode = when (raw.trim().lowercase()) {
            "offline", "local", "离线" -> VoiceSettings.TTS_MODE_OFFLINE
            "online", "在线" -> VoiceSettings.TTS_MODE_ONLINE
            else -> throw SettingException("未知语音合成模式：$raw。可用：offline / online")
        }
        vm.applySelfSettings { it.copy(voice = it.voice.copy(ttsMode = mode).normalized()) }
        "语音合成模式：${if (mode == VoiceSettings.TTS_MODE_ONLINE) "在线" else "离线"}"
    },
    strSpec(
        "voice.asrMode",
        "Voice input mode: offline (local ASR models) / online (OpenAI-compatible /audio/transcriptions)",
        listOf("offline", "online"),
    ) { vm, raw ->
        val mode = when (raw.trim().lowercase()) {
            "offline", "local", "离线" -> VoiceSettings.ASR_MODE_OFFLINE
            "online", "在线" -> VoiceSettings.ASR_MODE_ONLINE
            else -> throw SettingException("未知语音输入模式：$raw。可用：offline / online")
        }
        vm.applySelfSettings { it.copy(voice = it.voice.copy(asrMode = mode).normalized()) }
        "语音输入模式：${if (mode == VoiceSettings.ASR_MODE_ONLINE) "在线" else "离线"}"
    },
    strSpec(
        "voice.asrModelId",
        "Offline ASR final-pass model: " + VoiceModels.ASR_MODELS.joinToString(" / ") { "${it.id}(${it.title})" },
        VoiceModels.ASR_MODELS.map { it.id },
    ) { vm, raw ->
        val cleaned = raw.trim()
        val id = VoiceModels.ASR_MODELS.firstOrNull { it.id.equals(cleaned, ignoreCase = true) }?.id
            ?: when (cleaned.lowercase()) {
                "sense", "sensevoice", "sense_voice" -> VoiceModels.SENSE_ID
                "firered", "fireredasr", "firered-ctc", "asr-firered" -> VoiceModels.ASR_ID
                else -> null
            }
            ?: throw SettingException(
                "未知离线识别模型：$raw。可用：" + VoiceModels.ASR_MODELS.joinToString(" / ") { "${it.id}(${it.title})" },
            )
        vm.applySelfSettings { it.copy(voice = it.voice.copy(asrModelId = id).normalized()) }
        "离线识别模型：$id"
    },
    strListSpec(
        "voice.hotwords",
        "Voice recognition hotwords for correction (replaces the list; strings or newline-separated text; max ${VoiceSettings.MAX_HOTWORDS}; empty clears)",
    ) { vm, items ->
        val words = items.flatMap { it.split('\n', '\r') }.map { it.trim() }.filter { it.isNotEmpty() }
        val applied = vm.applySelfSettings { it.copy(voice = it.voice.copy(hotwords = words).normalized()) }.voice
        "语音热词 ${applied.hotwords.size} 个"
    },

    boolSpec(
        "voice.remoteTts.enabled",
        "Remote Style-Bert-VITS2 TTS service enabled (used when voice.ttsModelId = ${TtsModelPackage.REMOTE_TTS_ID})",
    ) { vm, enabled ->
        vm.applySelfSettings { it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(enabled = enabled)).normalized()) }
        "远端 TTS 已${onOffLabel(enabled)}"
    },
    optionalStrSpec("voice.remoteTts.baseUrl", "Remote Style-Bert-VITS2 service base URL (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(baseUrl = raw)).normalized())
        }.voice.remoteTts
        if (applied.baseUrl.isEmpty()) "远端 TTS 地址已清空" else "远端 TTS 地址：${applied.baseUrl}"
    },
    optionalStrSpec("voice.remoteTts.modelName", "Remote Style-Bert-VITS2 model name (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(modelName = raw)).normalized())
        }.voice.remoteTts
        if (applied.modelName.isEmpty()) "远端 TTS 模型名已清空" else "远端 TTS 模型名：${applied.modelName}"
    },
    intSpec("voice.remoteTts.modelId", "Remote Style-Bert-VITS2 model id (≥ 0)", 0.0, null) { vm, value ->
        if (value < 0) throw SettingException("voice.remoteTts.modelId 需要 ≥ 0，收到：$value")
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(modelId = value)).normalized())
        }.voice.remoteTts
        "远端 TTS modelId：${applied.modelId}"
    },
    optionalStrSpec("voice.remoteTts.speakerName", "Remote Style-Bert-VITS2 speaker name (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(speakerName = raw)).normalized())
        }.voice.remoteTts
        if (applied.speakerName.isEmpty()) "远端 TTS 音色名已清空" else "远端 TTS 音色名：${applied.speakerName}"
    },
    intSpec("voice.remoteTts.speakerId", "Remote Style-Bert-VITS2 speaker id (≥ 0)", 0.0, null) { vm, value ->
        if (value < 0) throw SettingException("voice.remoteTts.speakerId 需要 ≥ 0，收到：$value")
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(speakerId = value)).normalized())
        }.voice.remoteTts
        "远端 TTS speakerId：${applied.speakerId}"
    },
    optionalStrSpec("voice.remoteTts.style", "Remote Style-Bert-VITS2 style name (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(style = raw)).normalized())
        }.voice.remoteTts
        if (applied.style.isEmpty()) "远端 TTS 风格已清空" else "远端 TTS 风格：${applied.style}"
    },
    numSpec("voice.remoteTts.styleWeight", "Remote Style-Bert-VITS2 style weight (0–5, default 1.0)", 0.0, 5.0) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(styleWeight = value.toFloat())).normalized())
        }.voice.remoteTts
        "远端 TTS 风格权重：${applied.styleWeight}"
    },
    strSpec(
        "voice.remoteTts.language",
        "Remote Style-Bert-VITS2 language: AUTO (detect per text) / ZH / EN / JP",
        listOf("AUTO", "ZH", "EN", "JP"),
    ) { vm, raw ->
        val lang = when (raw.trim().uppercase()) {
            "AUTO", "自动" -> "AUTO"
            "ZH", "CN", "中文" -> "ZH"
            "EN", "英文" -> "EN"
            "JP", "JA", "日文" -> "JP"
            else -> throw SettingException("未知远端 TTS 语言：$raw。可用：AUTO / ZH / EN / JP")
        }
        vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(language = lang)).normalized())
        }
        "远端 TTS 语言：$lang"
    },
    numSpec("voice.remoteTts.lengthScale", "Remote Style-Bert-VITS2 length scale / speed factor (0.5–2.5, default 1.0)", 0.5, 2.5) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(remoteTts = it.voice.remoteTts.copy(lengthScale = value.toFloat())).normalized())
        }.voice.remoteTts
        "远端 TTS 语速系数：${applied.lengthScale}"
    },

    numSpec("voice.zonos3.temperature", "ZONOS3-Mini TTS: sampling temperature (0–1.5, default 0.75; 0 = greedy)", 0.0, 1.5) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(zonos3 = it.voice.zonos3.copy(temperature = value.toFloat())).normalized())
        }.voice.zonos3
        "ZONOS3 temperature：${applied.temperature}"
    },
    numSpec("voice.zonos3.topP", "ZONOS3-Mini TTS: top-p sampling (0–1, default 0.69)", 0.0, 1.0) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(zonos3 = it.voice.zonos3.copy(topP = value.toFloat())).normalized())
        }.voice.zonos3
        "ZONOS3 topP：${applied.topP}"
    },
    intSpec("voice.zonos3.topK", "ZONOS3-Mini TTS: top-k candidates (0–300, default 80; 0 disables)", 0.0, 300.0) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(zonos3 = it.voice.zonos3.copy(topK = value)).normalized())
        }.voice.zonos3
        "ZONOS3 topK：${applied.topK}"
    },
    numSpec(
        "voice.zonos3.repetitionPenalty",
        "ZONOS3-Mini TTS: repetition penalty (1–4, default 2.4; 1 disables)",
        1.0,
        4.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(zonos3 = it.voice.zonos3.copy(repetitionPenalty = value.toFloat())).normalized())
        }.voice.zonos3
        "ZONOS3 repetitionPenalty：${applied.repetitionPenalty}"
    },
    intSpec(
        "voice.zonos3.seed",
        "ZONOS3-Mini TTS: random seed (-1 = random each time; 0–2147483647 = fixed for reproducible output)",
        -1.0,
        null,
    ) { vm, value ->
        if (value < -1) throw SettingException("voice.zonos3.seed 需要 ≥ -1，收到：$value")
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(zonos3 = it.voice.zonos3.copy(seed = value)).normalized())
        }.voice.zonos3
        "ZONOS3 seed：${applied.seed}"
    },
    numSpec(
        "voice.zonos3.speakerCfgScale",
        "ZONOS3-Mini TTS: speaker CFG scale / voice adherence (1–2, default 1.0; above 1 is slower)",
        1.0,
        2.0,
    ) { vm, value ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(zonos3 = it.voice.zonos3.copy(speakerCfgScale = value.toFloat())).normalized())
        }.voice.zonos3
        "ZONOS3 speakerCfgScale：${applied.speakerCfgScale}"
    },

    optionalStrSpec("voice.onlineTts.baseUrl", "Online TTS (OpenAI-compatible /audio/speech): base URL, usually ending with /v1 (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(onlineTts = it.voice.onlineTts.copy(baseUrl = raw)).normalized())
        }.voice.onlineTts
        if (applied.baseUrl.isEmpty()) "在线语音合成地址已清空" else "在线语音合成地址：${applied.baseUrl}"
    },
    optionalStrSpec("voice.onlineTts.apiKey", "Online TTS: API key (empty clears; not shown in results)") { vm, raw ->
        vm.applySelfSettings { it.copy(voice = it.voice.copy(onlineTts = it.voice.onlineTts.copy(apiKey = raw)).normalized()) }
        if (raw.isEmpty()) "在线语音合成 API Key 已清空" else "在线语音合成 API Key 已保存"
    },
    optionalStrSpec("voice.onlineTts.model", "Online TTS: model name, e.g. tts-1 (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(onlineTts = it.voice.onlineTts.copy(model = raw)).normalized())
        }.voice.onlineTts
        if (applied.model.isEmpty()) "在线语音合成模型已清空" else "在线语音合成模型：${applied.model}"
    },
    optionalStrSpec("voice.onlineTts.voice", "Online TTS: voice name, e.g. alloy (empty = server default)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(onlineTts = it.voice.onlineTts.copy(voice = raw)).normalized())
        }.voice.onlineTts
        if (applied.voice.isEmpty()) "在线语音合成音色已清空" else "在线语音合成音色：${applied.voice}"
    },
    optionalStrSpec("voice.onlineAsr.baseUrl", "Online ASR (OpenAI-compatible /audio/transcriptions): base URL, usually ending with /v1 (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(onlineAsr = it.voice.onlineAsr.copy(baseUrl = raw)).normalized())
        }.voice.onlineAsr
        if (applied.baseUrl.isEmpty()) "在线语音输入地址已清空" else "在线语音输入地址：${applied.baseUrl}"
    },
    optionalStrSpec("voice.onlineAsr.apiKey", "Online ASR: API key (empty clears; not shown in results)") { vm, raw ->
        vm.applySelfSettings { it.copy(voice = it.voice.copy(onlineAsr = it.voice.onlineAsr.copy(apiKey = raw)).normalized()) }
        if (raw.isEmpty()) "在线语音输入 API Key 已清空" else "在线语音输入 API Key 已保存"
    },
    optionalStrSpec("voice.onlineAsr.model", "Online ASR: model name, e.g. whisper-1 (empty clears)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(onlineAsr = it.voice.onlineAsr.copy(model = raw)).normalized())
        }.voice.onlineAsr
        if (applied.model.isEmpty()) "在线语音输入模型已清空" else "在线语音输入模型：${applied.model}"
    },
    optionalStrSpec("voice.onlineAsr.language", "Online ASR: language hint like zh / en (empty = auto-detect)") { vm, raw ->
        val applied = vm.applySelfSettings {
            it.copy(voice = it.voice.copy(onlineAsr = it.voice.onlineAsr.copy(language = raw)).normalized())
        }.voice.onlineAsr
        if (applied.language.isEmpty()) "在线语音输入语言已清空（自动识别）" else "在线语音输入语言：${applied.language}"
    },
)

// ---- 我的 Vapor（Logo 小玩具参数，独立存档） ----

private fun toyBoolSpec(
    key: String,
    description: String,
    update: (LogoToySettings, Boolean) -> LogoToySettings,
): SettingSpec = boolSpec(key, description) { vm, enabled ->
    vm.updateLogoToy(update(vm.logoToy, enabled).clamped())
    "我的 Vapor 已更新（${key.removePrefix("logoToy.")} = ${onOffLabel(enabled)}）"
}

private fun toyNumSpec(
    key: String,
    description: String,
    min: Double,
    max: Double,
    update: (LogoToySettings, Float) -> LogoToySettings,
): SettingSpec = numSpec(key, description, min, max) { vm, value ->
    vm.updateLogoToy(update(vm.logoToy, value.toFloat()).clamped())
    "我的 Vapor 已更新（${key.removePrefix("logoToy.")}）"
}

private val LOGO_TOY_SPECS: List<SettingSpec> = listOf(
    strSpec(
        "logoToy.presetId",
        "My Vapor logo toy preset (applies that preset's animation values and selects its chip): " +
            VaporLogoToyPresets.joinToString(" / ") { "${it.id}(${it.label})" },
        VaporLogoToyPresets.map { it.id },
    ) { vm, raw ->
        val cleaned = raw.trim()
        val preset = VaporLogoToyPresets.firstOrNull {
            it.id.equals(cleaned, ignoreCase = true) || it.label.equals(cleaned, ignoreCase = true)
        } ?: throw SettingException(
            "未知我的 Vapor 预设：$raw。可用：" + VaporLogoToyPresets.joinToString(" / ") { "${it.id}(${it.label})" },
        )
        vm.updateLogoToy(vm.logoToy.withPreset(preset))
        "我的 Vapor 预设：${preset.label}（${preset.id}）"
    },
    toyBoolSpec("logoToy.petWhale", "My Vapor logo toy: wear the DeepSeek whale pet on the cloud's top-right corner") { s, on ->
        s.copy(petWhale = on)
    },
    toyBoolSpec("logoToy.cloudSpin", "My Vapor logo toy: cloud spin animation on/off") { s, on -> s.copy(cloudSpin = on) },
    toyNumSpec("logoToy.cloudSpinPeriod", "My Vapor logo toy: cloud spin period in seconds (0.4–60, default 12)", 0.4, 60.0) { s, v ->
        s.copy(cloudSpinPeriod = v)
    },
    numSpec("logoToy.cloudSpinDir", "My Vapor logo toy: cloud spin direction (-1 = reverse, 1 = forward; default 1)", -1.0, 1.0) { vm, value ->
        val dir = if (value < 0) -1f else 1f
        vm.updateLogoToy(vm.logoToy.copy(cloudSpinDir = dir).clamped())
        "我的 Vapor 已更新（cloudSpinDir = ${if (dir < 0) "反转" else "正向"}）"
    },
    toyBoolSpec("logoToy.rotAuto", "My Vapor logo toy: automatic cloud rotation on/off") { s, on -> s.copy(rotAuto = on) },
    toyNumSpec("logoToy.rotPeriod", "My Vapor logo toy: auto rotation period in seconds (0.3–30, default 3.6)", 0.3, 30.0) { s, v ->
        s.copy(rotPeriod = v)
    },
    toyNumSpec("logoToy.rotAmp", "My Vapor logo toy: auto rotation amplitude (0–2, default 1)", 0.0, 2.0) { s, v ->
        s.copy(rotAmp = v)
    },
    toyNumSpec("logoToy.orbitTilt", "My Vapor logo toy: eye orbit tilt in degrees (0–90, default 22)", 0.0, 90.0) { s, v ->
        s.copy(orbitTilt = v)
    },
    toyNumSpec("logoToy.orbitBend", "My Vapor logo toy: eye orbit bend in degrees (0–150, default 48)", 0.0, 150.0) { s, v ->
        s.copy(orbitBend = v)
    },
    toyBoolSpec("logoToy.ballAuto", "My Vapor logo toy: automatic eye / ball motion on/off") { s, on -> s.copy(ballAuto = on) },
    toyNumSpec("logoToy.ballPeriod", "My Vapor logo toy: eye / ball auto motion period in seconds (0.3–30, default 3.6)", 0.3, 30.0) { s, v ->
        s.copy(ballPeriod = v)
    },
    toyNumSpec("logoToy.eyeGain", "My Vapor logo toy: eye response gain (0–2, default 1)", 0.0, 2.0) { s, v ->
        s.copy(eyeGain = v)
    },
    toyBoolSpec("logoToy.eyeShrink", "My Vapor logo toy: eyes shrink while breathing on/off") { s, on -> s.copy(eyeShrink = on) },
    toyNumSpec("logoToy.eyeShrinkAmp", "My Vapor logo toy: eye shrink amplitude (0–0.9, default 0.10)", 0.0, 0.9) { s, v ->
        s.copy(eyeShrinkAmp = v)
    },
    toyNumSpec("logoToy.eyeShrinkRate", "My Vapor logo toy: eye shrink speed (1–300, default 14)", 1.0, 300.0) { s, v ->
        s.copy(eyeShrinkRate = v)
    },
    toyNumSpec("logoToy.scale", "My Vapor logo toy: overall logo scale (0.2–1.25, default 1)", 0.2, 1.25) { s, v ->
        s.copy(scale = v)
    },
    toyBoolSpec("logoToy.breathe", "My Vapor logo toy: breathing animation on/off") { s, on -> s.copy(breathe = on) },
    toyNumSpec("logoToy.breatheAmp", "My Vapor logo toy: breathing amplitude (0–0.9, default 0.10)", 0.0, 0.9) { s, v ->
        s.copy(breatheAmp = v)
    },
    toyNumSpec("logoToy.breatheRate", "My Vapor logo toy: breathing speed (1–300, default 14)", 1.0, 300.0) { s, v ->
        s.copy(breatheRate = v)
    },
    toyNumSpec("logoToy.innerRatio", "My Vapor logo toy: inner shape size ratio (0–1, default 0.80)", 0.0, 1.0) { s, v ->
        s.copy(innerRatio = v)
    },
    toyBoolSpec("logoToy.innerAnim", "My Vapor logo toy: inner shape animation on/off") { s, on -> s.copy(innerAnim = on) },
    toyNumSpec("logoToy.innerAmp", "My Vapor logo toy: inner shape animation amplitude (0–1, default 0.08)", 0.0, 1.0) { s, v ->
        s.copy(innerAmp = v)
    },
    toyNumSpec("logoToy.innerRate", "My Vapor logo toy: inner shape animation speed (1–240, default 10)", 1.0, 240.0) { s, v ->
        s.copy(innerRate = v)
    },
    numListSpec(
        "logoToy.ease",
        "My Vapor logo toy: cubic-bezier easing curve as 4 numbers in [0,1], e.g. [0.37, 0, 0.63, 1] (smooth) / [0, 0, 1, 1] (linear)",
    ) { vm, numbers ->
        if (numbers.size != 4) throw SettingException("logoToy.ease 需要正好 4 个数字，收到 ${numbers.size} 个")
        val next = vm.logoToy.copy(ease = numbers.map { it.toFloat() }).clamped()
        vm.updateLogoToy(next)
        "我的 Vapor 缓动曲线：${next.ease.joinToString(", ")}"
    },
)

// ---- 我的人设（设置 → 人格 → 我的人设 {{user}}，独立存档 UserPersona） ----

private val USER_PERSONA_SPECS: List<SettingSpec> = listOf(
    optionalStrSpec(
        "userPersona.name",
        "Your persona name as the user ({{user}} name in persona prompts; max 24 chars; empty restores the default name)",
    ) { vm, raw ->
        vm.saveUserPersona(raw, vm.userPersona.description)
        "我的人设姓名：${vm.userPersona.displayName}"
    },
    optionalStrSpec(
        "userPersona.description",
        "Your persona description as the user ({{user}} identity, appearance, personality, relationship to the character…; empty clears)",
    ) { vm, raw ->
        vm.saveUserPersona(vm.userPersona.name, raw)
        "我的人设描述已更新（${vm.userPersona.description.length} 字）"
    },
)

// ---- 语音唤醒 / 系统小帮手 / 闪记 / Linux 镜像 ----

private val SYSTEM_EXTRA_SPECS: List<SettingSpec> = listOf(
    boolSpec(
        "wake.enabled",
        "Voice wake word (\"嘿 Vapor / 小V\") listening switch. Needs microphone + notification permissions and battery-optimization exemption; if missing, returns where to enable it",
    ) { vm, enabled ->
        if (enabled) {
            val blocked = vm.enableWakeFromTool()
            if (blocked != null) throw SettingException(blocked)
            "语音唤醒已开启"
        } else {
            vm.onWakeSwitch(false)
            "语音唤醒已关闭"
        }
    },
    boolSpec(
        "wake.chargeOnly",
        "Voice wake word: listen only while charging (saves battery)",
    ) { vm, enabled ->
        vm.onWakeChargeOnlyChange(enabled)
        "语音唤醒仅在充电时监听已${onOffLabel(enabled)}"
    },
    boolSpec(
        "systemHelper.preferForeground",
        "System helper: prefer foreground actions (operate directly on the real main screen; virtual display only as fallback; default on)",
    ) { vm, enabled ->
        vm.applySystemHelperPreferForeground(enabled)
        "小帮手优先前台操作已${onOffLabel(enabled)}"
    },
    boolSpec(
        "systemHelper.autoListen",
        "System helper (default assistant screen): automatically start offline voice listening when opened",
    ) { vm, enabled ->
        vm.applySystemHelperAutoListen(enabled)
        "小帮手唤起时自动聆听已${onOffLabel(enabled)}"
    },
    boolSpec(
        "flash.captureEnabled",
        "Flash capture (闪记): enable three-finger swipe up to capture the screen",
    ) { _, enabled ->
        FlashBank.updateCaptureEnabled(enabled)
        "三指上滑闪记已${onOffLabel(enabled)}"
    },
    boolSpec(
        "flash.takeoverColorOS",
        "Flash capture (闪记): take over the ColorOS three-finger swipe gesture (turns off XiaoBu memory's same gesture)",
    ) { _, enabled ->
        FlashBank.updateTakeoverColorOS(enabled)
        "接管 ColorOS 三指上滑已${onOffLabel(enabled)}"
    },
    boolSpec(
        "flash.autoAnalyze",
        "Flash capture (闪记): automatically analyze each new capture with the active model",
    ) { _, enabled ->
        FlashBank.updateAutoAnalyzeEnabled(enabled)
        "闪记自动分析已${onOffLabel(enabled)}"
    },
    boolSpec(
        "flash.autoKnowledge",
        "Flash capture (闪记): automatically write analyzed captures with a matched record type into Records (Library → Quick notes → Records, not the knowledge base)",
    ) { _, enabled ->
        FlashBank.updateAutoKnowledgeEnabled(enabled)
        "闪记自动记入记录已${onOffLabel(enabled)}"
    },
    boolSpec(
        "flash.autoTrashAfterAnalyze",
        "Flash capture (闪记): automatically move a capture into the recycle bin after its AI analysis completes",
    ) { _, enabled ->
        FlashBank.updateAutoTrashAfterAnalyze(enabled)
        "闪记分析完成后自动移入回收站已${onOffLabel(enabled)}"
    },
    intSpec(
        "flash.autoTrashDays",
        "Flash capture (闪记): automatically move captures older than N days into the recycle bin (0 = off, 1–365)",
        0.0,
        365.0,
    ) { _, value ->
        FlashBank.updateAutoTrashDays(value)
        if (FlashBank.autoTrashDays <= 0) "闪记自动移入回收站：关闭" else "闪记保存 ${FlashBank.autoTrashDays} 天后自动移入回收站"
    },
    strSpec(
        "linux.mirror",
        "Linux tool environment download / apt mirror: " + LinuxSandboxSpec.MIRRORS.joinToString(" / ") { "${it.id}(${it.name})" },
        LinuxSandboxSpec.MIRRORS.map { it.id },
    ) { vm, raw ->
        val cleaned = raw.trim()
        val mirror = LinuxSandboxSpec.MIRRORS.firstOrNull {
            it.id.equals(cleaned, ignoreCase = true) || it.name.equals(cleaned, ignoreCase = true) ||
                it.host.equals(cleaned, ignoreCase = true)
        } ?: throw SettingException(
            "未知 Linux 镜像：$raw。可用：" + LinuxSandboxSpec.MIRRORS.joinToString(" / ") { "${it.id}(${it.name})" },
        )
        if (!vm.selectLinuxMirrorFromTool(mirror.id)) {
            throw SettingException("无法切换 Linux 镜像：环境正在安装或运行中（或镜像不可用）")
        }
        "Linux 镜像源：${mirror.name}"
    },
)

/** 扩展设置项全集（顺序稳定，保证 schema 与报错列表可复现）。 */
internal val VAPOR_EXTRA_SETTING_SPECS: List<SettingSpec> =
    CORE_EXTRA_SPECS +
        APPROVAL_EXTRA_SPECS +
        PRIVACY_EXTRA_SPECS +
        RETRIEVAL_EXTRA_SPECS +
        WEB_SEARCH_EXTRA_SPECS +
        MCP_EXTRA_SPECS +
        VOICE_EXTRA_SPECS +
        LOGO_TOY_SPECS +
        USER_PERSONA_SPECS +
        SYSTEM_EXTRA_SPECS

/** 扩展设置项 → schema 条目（vaporSettingSchemaEntries 用）。 */
internal val VAPOR_EXTRA_SETTING_ENTRIES: List<SettingSchemaEntry> = VAPOR_EXTRA_SETTING_SPECS.map {
    SettingSchemaEntry(it.key, it.description, it.type, it.enumValues, it.min, it.max)
}
