// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.AgentTool
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.orchestrator.ToolExposure
import com.pencilcore.vapor.provider.ProviderApi
import com.pencilcore.vapor.provider.ProviderEndpoints
import java.net.URI
import kotlin.random.Random
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 「模型服务商配置」工具（vapor_manage_provider，group = vapor）。
 *
 * 背景：Vapor 的 vapor_* 工具以前只能「列出模型 / 切换模型」，没有任何工具能新增或修改服务商与模型。
 * 于是「配置这个本地模型」这类请求只能靠 display/read_screen 去点设置页，既慢又容易卡死
 * （例如把 Vapor 自己塞进后台虚拟屏、被主屏抢回、重复 recall）。
 *
 * 本工具把「设置 → 模型 → 提供商」里的能力完整搬进工具层：添加/修改/删除服务商、从 /models 拉取模型列表、
 * 手动增删模型、可选切换当前模型。全部写入同一份 VaporSettings（applySelfSettings），界面即时同步。
 */
internal fun vaporManageProviderEntry(viewModel: ChatViewModel): VaporSelfToolEntry =
    VaporSelfToolEntry(
        tool = AgentTool(
            name = "vapor_manage_provider",
            description = "Manage Vapor's own model providers and models (same as Vapor Settings → model providers; do not tap the UI when configuring Vapor itself). When the user names another app, do not use this tool: open that app with display and configure it there. " +
                "action=list shows providers (id, name, type, base_url, models); " +
                "add adds a provider: name + base_url + api_key (optional) + type (openai default | anthropic | gemini); openai uses Chat Completions, anthropic uses the Messages API, gemini uses generateContent; by default it fetches the model list and saves it, or pass model/models, and select=true makes it the current model; " +
                "update changes a provider's name/base_url/api_key/type/enabled (changing the URL, key or type refetches models automatically); " +
                "fetch_models refetches models; add_model / remove_model add or remove models (provider+model); remove deletes a provider. " +
                "Models newly fetched from /models are disabled by default (the user enables them in the UI, or you enable them with enable_models / add_model); enable_models turns models on (all, or model/models); select=true also enables the chosen model. " +
                "For local/LAN models (LM Studio, Ollama, etc.) set base_url to the computer's LAN address (e.g. http://192.168.1.10:1234/v1); never 127.0.0.1 (on the phone that means the phone itself).",
            label = "配置模型服务商",
            parameters = buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    put(
                        "action",
                        buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put(
                                "description",
                                JsonPrimitive("Action: list (default) | add | update | fetch_models | add_model | enable_models | remove_model | remove"),
                            )
                            put(
                                "enum",
                                buildJsonArray {
                                    listOf("list", "add", "update", "fetch_models", "add_model", "enable_models", "remove_model", "remove")
                                        .forEach { add(JsonPrimitive(it)) }
                                },
                            )
                        },
                    )
                    put("provider", pStr("Provider id or name (update/fetch_models/add_model/enable_models/remove_model/remove); add also accepts name"))
                    put("name", pStr("Provider display name (required for add)"))
                    put("type", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Provider protocol: openai = Chat Completions (default), anthropic = Messages API, gemini = generateContent API"))
                        put(
                            "enum",
                            buildJsonArray {
                                listOf(ProviderApi.OPENAI, ProviderApi.ANTHROPIC, ProviderApi.GEMINI).forEach { add(JsonPrimitive(it)) }
                            },
                        )
                    })
                    put("base_url", pStr("Provider base URL, e.g. http://192.168.1.10:1234/v1 (required for add unless type is anthropic/gemini, which fall back to the official default URL)"))
                    put("api_key", pStr("API key (optional)"))
                    put("enabled", pBool("Whether enabled, default true"))
                    put("model", pStr("Model id: the one to add/enable (add/add_model/enable_models), delete (remove_model) or select"))
                    put("models", buildJsonObject {
                        put("type", JsonPrimitive("array"))
                        put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
                        put("description", JsonPrimitive("Model id list to add/enable/remove in bulk (enable_models with no model/models enables every model of the provider)"))
                    })
                    put("display_name", pStr("Model display name (optional)"))
                    put("context_length", pInt("Context length in tokens (optional)"))
                    put("max_output_tokens", pInt("Max output tokens (optional; 0 = unlimited)"))
                    put("capabilities", buildJsonObject {
                        put("type", JsonPrimitive("array"))
                        put("items", buildJsonObject { put("type", JsonPrimitive("string")) })
                        put("description", JsonPrimitive("Capability tags: reasoning, vision, tools, web (reasoning models include reasoning)"))
                    })
                    put("select", pBool("Switch to this model after success, default false"))
                    put("fetch_models", pBool("Whether to fetch /models on add/update; automatic by default"))
                })
            },
        ) { _, params, _, _ -> VaporProviderConfig(viewModel).execute(params) },
        exposure = ToolExposure.DIRECT,
        sensitive = true,
    )

private fun pStr(description: String): JsonObject = buildJsonObject {
    put("type", JsonPrimitive("string"))
    put("description", JsonPrimitive(description))
}

private fun pBool(description: String): JsonObject = buildJsonObject {
    put("type", JsonPrimitive("boolean"))
    put("description", JsonPrimitive(description))
}

private fun pInt(description: String): JsonObject = buildJsonObject {
    put("type", JsonPrimitive("integer"))
    put("description", JsonPrimitive(description))
}

private fun JsonElement?.pStr(name: String): String? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonElement?.pBool(name: String): Boolean? {
    val primitive = (this as? JsonObject)?.get(name) as? JsonPrimitive ?: return null
    primitive.booleanOrNull?.let { return it }
    return when (primitive.contentOrNull?.trim()?.lowercase()) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> null
    }
}

private fun JsonElement?.pInt(name: String): Int? =
    ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()?.toInt()

private fun JsonElement?.pStrList(name: String): List<String> {
    val element = (this as? JsonObject)?.get(name) ?: return emptyList()
    return when (element) {
        is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        is JsonPrimitive -> listOfNotNull(element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() })
        else -> emptyList()
    }
}

private fun vpOk(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = false)

private fun vpErr(text: String): AgentToolResult<Any?> =
    AgentToolResult(content = listOf(TextContent(text)), details = null, isError = true, terminate = false)

/** 只填了 host:port（没有路径）时补上 OpenAI 兼容接口默认的 /v1；去掉末尾斜杠、补全 scheme。 */
internal fun normalizeBaseUrl(raw: String): String {
    var u = raw.trim()
    if (u.isEmpty()) return ""
    if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) u = "http://$u"
    u = u.trimEnd('/')
    val afterScheme = u.substringAfter("://", "")
    if (afterScheme.isEmpty() || !afterScheme.contains('/')) u = "$u/v1"
    return u
}

private fun hostOf(baseUrl: String): String? = runCatching { URI(baseUrl).host }.getOrNull()?.lowercase()

private fun isLoopbackHost(host: String?): Boolean =
    host == "127.0.0.1" || host == "localhost" || host == "0.0.0.0" || host == "::1"

private fun findProvider(providers: List<ProviderProfile>, query: String): ProviderProfile? {
    val q = query.trim()
    if (q.isEmpty()) return null
    return providers.firstOrNull { it.id.equals(q, ignoreCase = true) }
        ?: providers.firstOrNull { it.name.equals(q, ignoreCase = true) }
        ?: providers.firstOrNull { it.name.contains(q, ignoreCase = true) }
        ?: providers.firstOrNull { it.id.contains(q, ignoreCase = true) }
}

private fun newProviderId(used: Set<String>): String {
    val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
    while (true) {
        val id = "provider-" + (1..8).map { chars[Random.nextInt(chars.length)] }.joinToString("")
        if (id !in used) return id
    }
}

private fun deriveProviderName(baseUrl: String): String = hostOf(baseUrl) ?: "新服务商"

/** 解析服务商协议：显式 type 优先；没给时按常见官方域名推断，其余按 OpenAI 兼容处理。 */
private fun providerTypeOf(explicitType: String?, baseUrl: String): String {
    if (!explicitType.isNullOrBlank()) return ProviderApi.normalize(explicitType)
    val host = hostOf(baseUrl) ?: return ProviderApi.OPENAI
    return when {
        host == "api.anthropic.com" -> ProviderApi.ANTHROPIC
        host == "generativelanguage.googleapis.com" -> ProviderApi.GEMINI
        else -> ProviderApi.OPENAI
    }
}

private fun defaultProviderName(type: String, baseUrl: String): String = when (type) {
    ProviderApi.ANTHROPIC -> "Anthropic"
    ProviderApi.GEMINI -> "Gemini"
    else -> deriveProviderName(baseUrl)
}

private fun summarizeIds(ids: List<String>, max: Int = 40): String {
    val shown = ids.take(max).joinToString("、")
    return if (ids.size > max) "$shown …（共 ${ids.size} 个）" else shown
}

/** 拉取回来的新模型默认停用（enabled = false）：告诉调用方怎么启用。 */
private fun appendDisabledByDefaultHint(notes: StringBuilder, freshCount: Int) {
    if (freshCount <= 0) return
    notes.appendLine(
        "新拉取的 $freshCount 个模型默认未启用：用 action=enable_models（带 model / models，省略则全部启用）启用，" +
            "或让用户在服务商「模型」页点「全选」或逐个打开开关。",
    )
}

private fun normalizeCaps(raw: List<String>): List<String> {
    val allowed = setOf(ModelCapabilities.REASONING, ModelCapabilities.VISION, ModelCapabilities.TOOLS, ModelCapabilities.WEB)
    return raw.map { it.trim().lowercase() }.filter { it in allowed }.distinct()
}

private class VaporProviderConfig(private val viewModel: ChatViewModel) {

    suspend fun execute(params: JsonElement): AgentToolResult<*> {
        val action = (params.pStr("action") ?: "list").lowercase()
        return when (action) {
            "list" -> list()
            "add" -> add(params)
            "update", "edit", "set" -> update(params)
            "fetch_models", "fetch", "refresh", "pull_models" -> fetchModels(params)
            "add_model", "add_models", "addmodel" -> addModel(params)
            "enable_models", "enable", "enable_all" -> enableModels(params)
            "remove_model", "delete_model", "remove_models" -> removeModel(params)
            "remove", "delete", "remove_provider" -> removeProvider(params)
            else -> vpErr("未知 action：$action。可用：list / add / update / fetch_models / add_model / enable_models / remove_model / remove")
        }
    }

    private fun appendLoopbackWarning(sb: StringBuilder, baseUrl: String) {
        val host = hostOf(baseUrl)
        if (isLoopbackHost(host)) {
            sb.appendLine(
                "注意：$host 在手机上指向手机自己，连不到电脑上的模型服务。如果模型跑在电脑上，" +
                    "请把 Base URL 改成电脑的局域网 IP（例如 http://192.168.1.10:1234/v1），可用 action=update 修改。",
            )
        }
    }

    private fun list(): AgentToolResult<*> {
        val settings = viewModel.settings
        if (settings.providers.isEmpty()) {
            return vpOk("还没有配置任何服务商。用 action=add 添加（name + base_url + api_key）。")
        }
        val activeProvider = settings.activeProvider
        val activeModel = settings.activeModel
        return vpOk(buildString {
            appendLine(
                "当前：${activeProvider?.name ?: "-"} / ${activeModel?.title ?: "-"}（${activeModel?.modelId ?: "-"}）" +
                    " · 思考强度 ${EffortOption.fromWire(effectiveEffortLevel(settings).name).label}",
            )
            appendLine("服务商 ${settings.providers.size} 个：")
            settings.providers.forEach { p ->
                val current = p.id == activeProvider?.id
                val keyState = if (p.apiKey.isBlank()) "未配置 Key" else "已配置 Key"
                val protocol = ProviderApi.normalize(p.type)
                appendLine(
                    "- ${if (current) "●" else "○"} ${p.name}（id=${p.id}${if (p.enabled) "" else "，已停用"}，协议 $protocol，$keyState）",
                )
                appendLine("    Base URL：${p.baseUrl}")
                if (p.models.isEmpty()) {
                    appendLine("    模型：0 个（还没有模型：用 action=fetch_models 从接口拉取，或 action=add_model 手动添加）")
                } else {
                    val enabledCount = p.models.count { it.enabled }
                    val text = p.models.take(30).joinToString("、") { m ->
                        val mark = if (current && m.modelId == activeModel?.modelId) "（当前）" else ""
                        m.modelId + mark + if (!m.enabled) "（已停用）" else ""
                    }
                    appendLine("    模型 $enabledCount/${p.models.size} 个已启用：$text" + if (p.models.size > 30) " …等" else "")
                }
            }
        }.trimEnd())
    }

    private suspend fun add(params: JsonElement): AgentToolResult<*> {
        val explicitType = params.pStr("type")
        val rawUrl = params.pStr("base_url") ?: params.pStr("baseUrl") ?: params.pStr("url")
            ?: when (ProviderApi.normalize(explicitType)) {
                ProviderApi.ANTHROPIC -> ProviderEndpoints.ANTHROPIC_DEFAULT_BASE_URL
                ProviderApi.GEMINI -> ProviderEndpoints.GEMINI_DEFAULT_BASE_URL
                else -> return vpErr("action=add 需要 base_url（例如 http://192.168.1.10:1234/v1；type=anthropic/gemini 时可省略并使用官方默认地址）")
            }
        val baseUrl = normalizeBaseUrl(rawUrl)
        if (baseUrl.isEmpty()) return vpErr("base_url 无效：$rawUrl")
        val protocol = providerTypeOf(explicitType, baseUrl)
        val settings0 = viewModel.settings
        val sameUrl = settings0.providers.firstOrNull {
            normalizeBaseUrl(it.baseUrl).equals(baseUrl, ignoreCase = true) && ProviderApi.normalize(it.type) == protocol
        }
        if (sameUrl != null) {
            // 同一协议、同一地址已经配过：复用并更新它，不重复创建第二个服务商
            return updateInternal(
                sameUrl,
                params,
                note = "已存在相同 Base URL 的服务商「${sameUrl.name}」（id=${sameUrl.id}），复用它更新而不是重复创建",
            )
        }
        val name = (params.pStr("name") ?: defaultProviderName(protocol, baseUrl)).ifBlank { "新服务商" }
        val apiKey = params.pStr("api_key") ?: params.pStr("apiKey") ?: params.pStr("key") ?: ""
        val id = newProviderId(settings0.providers.map { it.id }.toSet())
        val manualIds = (listOfNotNull(params.pStr("model")) + params.pStrList("models")).distinct()
        val caps = normalizeCaps(params.pStrList("capabilities"))
        val ctx = params.pInt("context_length") ?: 0
        val maxOut = params.pInt("max_output_tokens") ?: 0
        var profile = ProviderProfile(
            id = id,
            name = name,
            type = protocol,
            baseUrl = baseUrl,
            apiKey = apiKey,
            enabled = params.pBool("enabled") ?: true,
            models = manualIds.map { modelId ->
                ProviderModel(
                    modelId = modelId,
                    displayName = if (manualIds.size == 1) params.pStr("display_name") ?: "" else "",
                    contextLength = ctx,
                    maxOutputTokens = maxOut,
                    capabilities = caps,
                )
            },
        )
        viewModel.applySelfSettings { it.upsertProvider(profile) }

        val notes = StringBuilder()
        notes.appendLine("已添加服务商「${profile.name}」（id=$id，协议 ${ProviderApi.normalize(protocol)}）")
        notes.appendLine("Base URL：$baseUrl")
        appendLoopbackWarning(notes, baseUrl)
        if (manualIds.isNotEmpty()) notes.appendLine("手动添加的模型：${manualIds.joinToString("、")}")

        val shouldFetch = params.pBool("fetch_models") ?: profile.models.isEmpty()
        if (shouldFetch) {
            val r = ModelCatalogFetcher.fetch(baseUrl, profile.apiKey, profile.customHeaders, type = profile.type)
            if (r.isSuccess) {
                val fetched = r.getOrThrow()
                val latest = viewModel.settings.providers.firstOrNull { it.id == id } ?: profile
                val merged = mergeFetchedModels(latest.models, fetched)
                viewModel.applySelfSettings { s ->
                    s.providers.firstOrNull { it.id == id }?.let { p -> s.upsertProvider(p.copy(models = merged)) } ?: s
                }
                notes.appendLine("已从 $baseUrl/models 拉取到 ${fetched.size} 个模型：" + summarizeIds(fetched.map { it.modelId }))
                appendDisabledByDefaultHint(notes, merged.size - latest.models.size)
            } else {
                val e = r.exceptionOrNull()
                notes.appendLine(
                    "拉取模型列表失败（$baseUrl/models）：${e?.message ?: e?.javaClass?.simpleName}。" +
                        "可检查地址/网络后用 action=fetch_models 重试，或用 action=add_model 手动添加模型。",
                )
            }
        }
        finishWithOptionalSelect(notes, id, params)
        return vpOk(notes.toString().trimEnd())
    }

    private suspend fun update(params: JsonElement): AgentToolResult<*> {
        val query = params.pStr("provider") ?: params.pStr("id") ?: params.pStr("name") ?: params.pStr("base_url")
            ?: return vpErr("action=update 需要 provider（服务商 id 或名称）")
        val provider = findProvider(viewModel.settings.providers, query)
            ?: return vpErr("找不到服务商：$query。可用 action=list 查看已有服务商。")
        return updateInternal(provider, params, note = null)
    }

    private suspend fun updateInternal(provider: ProviderProfile, params: JsonElement, note: String?): AgentToolResult<*> {
        val rawUrl = params.pStr("base_url") ?: params.pStr("baseUrl")
        val newUrl = if (rawUrl != null) normalizeBaseUrl(rawUrl) else provider.baseUrl
        if (newUrl.isEmpty()) return vpErr("base_url 无效：$rawUrl")
        val newName = (params.pStr("name") ?: provider.name).trim().ifBlank { provider.name }
        val newKey = params.pStr("api_key") ?: params.pStr("apiKey") ?: provider.apiKey
        val newEnabled = params.pBool("enabled") ?: provider.enabled
        val newType = params.pStr("type")?.let { ProviderApi.normalize(it) } ?: ProviderApi.normalize(provider.type)
        val urlChanged = !newUrl.equals(provider.baseUrl, ignoreCase = true)
        val keyChanged = newKey != provider.apiKey
        val typeChanged = newType != ProviderApi.normalize(provider.type)
        val updated = provider.copy(name = newName, type = newType, baseUrl = newUrl, apiKey = newKey, enabled = newEnabled)
        viewModel.applySelfSettings { it.upsertProvider(updated) }

        val notes = StringBuilder()
        if (note != null) notes.appendLine(note)
        notes.appendLine("已更新服务商「${updated.name}」（id=${updated.id}）")
        notes.appendLine("Base URL：${updated.baseUrl}" + if (urlChanged) "（由 ${provider.baseUrl} 修改）" else "")
        if (keyChanged) notes.appendLine("API Key：已更新（${if (updated.apiKey.isBlank()) "已清空" else "已配置"}）")
        if (typeChanged) notes.appendLine("协议：${ProviderApi.normalize(provider.type)} → $newType")
        if (newEnabled != provider.enabled) notes.appendLine(if (newEnabled) "已启用" else "已停用")
        appendLoopbackWarning(notes, updated.baseUrl)

        val shouldFetch = params.pBool("fetch_models") ?: (urlChanged || keyChanged || typeChanged || updated.models.isEmpty())
        if (shouldFetch) {
            val r = ModelCatalogFetcher.fetch(updated.baseUrl, updated.apiKey, updated.customHeaders, type = updated.type)
            if (r.isSuccess) {
                val fetched = r.getOrThrow()
                val latest = viewModel.settings.providers.firstOrNull { it.id == provider.id } ?: updated
                val merged = mergeFetchedModels(latest.models, fetched)
                viewModel.applySelfSettings { s ->
                    s.providers.firstOrNull { it.id == provider.id }?.let { p -> s.upsertProvider(p.copy(models = merged)) } ?: s
                }
                notes.appendLine("已从 ${updated.baseUrl}/models 拉取到 ${fetched.size} 个模型：" + summarizeIds(fetched.map { it.modelId }))
                appendDisabledByDefaultHint(notes, merged.size - latest.models.size)
            } else {
                val e = r.exceptionOrNull()
                notes.appendLine(
                    "拉取模型列表失败（${updated.baseUrl}/models）：${e?.message ?: e?.javaClass?.simpleName}。" +
                        "可检查地址/网络后用 action=fetch_models 重试，或用 action=add_model 手动添加模型。",
                )
            }
        }
        finishWithOptionalSelect(notes, provider.id, params)
        return vpOk(notes.toString().trimEnd())
    }

    /** 在所有修改完成后处理 select=true：顺手把指定（或第一个）模型设为当前模型。 */
    private fun finishWithOptionalSelect(notes: StringBuilder, providerId: String, params: JsonElement) {
        val settings = viewModel.settings
        val provider = settings.providers.firstOrNull { it.id == providerId } ?: return
        val models = provider.models
        if (models.isEmpty()) return
        val preferred = params.pStr("model")
        val target = pickModel(models, preferred) ?: models.first()
        if (params.pBool("select") == true) {
            // 拉回来的模型默认停用：要把 target 设为当前模型，先打开它的开关（否则 activeModel 仍为空，等于没切）。
            if (!target.enabled) {
                val latest = viewModel.settings.providers.firstOrNull { it.id == providerId } ?: provider
                viewModel.applySelfSettings {
                    it.upsertProvider(
                        latest.copy(
                            models = latest.models.map { m ->
                                if (m.modelId == target.modelId) m.copy(enabled = true) else m
                            },
                        ),
                    )
                }
                notes.appendLine("已启用模型 ${target.modelId}")
            }
            viewModel.applySelfSettings { it.selectModel(provider.id, target.modelId) }
            notes.appendLine("已切换当前模型：${provider.name} / ${target.title}（${target.modelId}）")
        } else if (provider.enabledModels.isEmpty()) {
            notes.appendLine(
                "这些模型默认未启用：用 action=enable_models（带 model / models，省略则全部启用）启用，" +
                    "或让用户在服务商「模型」页点「全选」或逐个打开开关。",
            )
        } else {
            notes.appendLine("当前模型未切换。需要切换时调用 vapor_update_settings(changes={\"model\":\"${target.modelId}\"})，或本工具带 select=true。")
        }
    }

    private suspend fun fetchModels(params: JsonElement): AgentToolResult<*> {
        val query = params.pStr("provider") ?: params.pStr("id") ?: params.pStr("name")
            ?: return vpErr("action=fetch_models 需要 provider（服务商 id 或名称）")
        val provider = findProvider(viewModel.settings.providers, query)
            ?: return vpErr("找不到服务商：$query。可用 action=list 查看已有服务商。")
        var profile = provider
        val overrideUrl = params.pStr("base_url")?.let { normalizeBaseUrl(it) }
        val overrideKey = params.pStr("api_key")
        if ((overrideUrl != null && !overrideUrl.equals(provider.baseUrl, ignoreCase = true)) || overrideKey != null) {
            profile = provider.copy(
                baseUrl = overrideUrl ?: provider.baseUrl,
                apiKey = overrideKey ?: provider.apiKey,
            )
            viewModel.applySelfSettings { it.upsertProvider(profile) }
        }
        val url = profile.baseUrl
        val r = ModelCatalogFetcher.fetch(url, profile.apiKey, profile.customHeaders, type = profile.type)
        if (r.isFailure) {
            val e = r.exceptionOrNull()
            return vpErr(
                "获取模型列表失败（请求 $url/models）：${e?.message ?: e?.javaClass?.simpleName}。" +
                    "确认 Base URL 与协议（${ProviderApi.normalize(profile.type)}，openai / anthropic / gemini）匹配且手机能访问该地址。",
            )
        }
        val fetched = r.getOrThrow()
        val latest = viewModel.settings.providers.firstOrNull { it.id == profile.id } ?: profile
        val merged = mergeFetchedModels(latest.models, fetched)
        viewModel.applySelfSettings { s ->
            s.providers.firstOrNull { it.id == profile.id }?.let { p -> s.upsertProvider(p.copy(models = merged)) } ?: s
        }
        val added = merged.size - latest.models.size
        val notes = StringBuilder()
        notes.appendLine(
            "已从 $url/models 获取到 ${fetched.size} 个模型" + if (added > 0) "，新增 $added 个" else "（均已在列表中）",
        )
        notes.appendLine("服务商「${profile.name}」现有 ${merged.size} 个模型：" + summarizeIds(merged.map { it.modelId }))
        appendDisabledByDefaultHint(notes, added)
        appendLoopbackWarning(notes, url)
        finishWithOptionalSelect(notes, profile.id, params)
        return vpOk(notes.toString().trimEnd())
    }

    private fun addModel(params: JsonElement): AgentToolResult<*> {
        val query = params.pStr("provider") ?: params.pStr("id") ?: params.pStr("name")
            ?: return vpErr("action=add_model 需要 provider（服务商 id 或名称）")
        val provider = findProvider(viewModel.settings.providers, query)
            ?: return vpErr("找不到服务商：$query。可用 action=list 查看已有服务商。")
        val ids = (listOfNotNull(params.pStr("model")) + params.pStrList("models")).distinct()
        if (ids.isEmpty()) return vpErr("action=add_model 需要 model（模型 id）")
        val caps = normalizeCaps(params.pStrList("capabilities"))
        val ctx = params.pInt("context_length") ?: 0
        val maxOut = params.pInt("max_output_tokens") ?: 0
        val existingIds = provider.models.map { it.modelId }.toSet()
        val additions = ids.filter { it !in existingIds }.map { modelId ->
            ProviderModel(
                modelId = modelId,
                displayName = if (ids.size == 1) params.pStr("display_name") ?: "" else "",
                contextLength = ctx,
                maxOutputTokens = maxOut,
                capabilities = caps,
            )
        }
        // 拉取回来的模型默认停用：对已存在但停用的模型调 add_model 视作「启用它」。
        val enableExisting = provider.models.filter { it.modelId in ids && !it.enabled }.map { it.modelId }.toSet()
        val updated = provider.copy(
            models = provider.models.map { if (it.modelId in enableExisting) it.copy(enabled = true) else it } + additions,
        )
        viewModel.applySelfSettings { it.upsertProvider(updated) }
        val notes = StringBuilder()
        if (additions.isNotEmpty()) {
            notes.appendLine("已向服务商「${provider.name}」添加 ${additions.size} 个模型：" + additions.joinToString("、") { it.modelId })
        }
        if (enableExisting.isNotEmpty()) {
            notes.appendLine("已启用服务商「${provider.name}」的 ${enableExisting.size} 个模型：" + enableExisting.joinToString("、"))
        }
        val kept = ids.filter { it in existingIds && it !in enableExisting }
        if (kept.isNotEmpty()) notes.appendLine("模型已存在且已启用，无需重复添加：" + kept.joinToString("、"))
        finishWithOptionalSelect(notes, provider.id, params)
        return vpOk(notes.toString().trimEnd())
    }

    /** 启用服务商的模型（默认停用的拉取结果靠它打开）：带 model / models 只启用指定的，都不带则全部启用。 */
    private fun enableModels(params: JsonElement): AgentToolResult<*> {
        val query = params.pStr("provider") ?: params.pStr("id") ?: params.pStr("name")
            ?: return vpErr("action=enable_models 需要 provider（服务商 id 或名称）")
        val provider = findProvider(viewModel.settings.providers, query)
            ?: return vpErr("找不到服务商：$query。可用 action=list 查看已有服务商。")
        if (provider.models.isEmpty()) return vpErr("服务商「${provider.name}」还没有模型，可先用 action=fetch_models 拉取。")
        val ids = (listOfNotNull(params.pStr("model")) + params.pStrList("models")).distinct()
        val targets = if (ids.isEmpty()) {
            provider.models
        } else {
            provider.models.filter { m -> ids.any { it.equals(m.modelId, ignoreCase = true) } }
        }
        if (targets.isEmpty()) {
            return vpErr("服务商「${provider.name}」里没有这些模型：${ids.joinToString("、")}。可用 action=list 查看。")
        }
        val targetIds = targets.map { it.modelId }.toSet()
        val updated = provider.copy(
            models = provider.models.map { if (it.modelId in targetIds) it.copy(enabled = true) else it },
        )
        viewModel.applySelfSettings { it.upsertProvider(updated) }
        val already = provider.models.count { it.modelId in targetIds && it.enabled }
        val notes = StringBuilder()
        val scope = if (ids.isEmpty()) "全部 ${targets.size} 个模型" else "模型（${summarizeIds(targets.map { it.modelId })}）"
        notes.appendLine("已启用服务商「${provider.name}」的$scope" + if (already > 0) "，其中 $already 个原本就已启用" else "")
        finishWithOptionalSelect(notes, provider.id, params)
        return vpOk(notes.toString().trimEnd())
    }

    private fun removeModel(params: JsonElement): AgentToolResult<*> {
        val query = params.pStr("provider") ?: params.pStr("id") ?: params.pStr("name")
            ?: return vpErr("action=remove_model 需要 provider（服务商 id 或名称）")
        val provider = findProvider(viewModel.settings.providers, query)
            ?: return vpErr("找不到服务商：$query。可用 action=list 查看已有服务商。")
        val ids = (listOfNotNull(params.pStr("model")) + params.pStrList("models")).distinct()
        if (ids.isEmpty()) return vpErr("action=remove_model 需要 model（模型 id）")
        val removed = provider.models.filter { it.modelId in ids }.map { it.modelId }
        if (removed.isEmpty()) {
            return vpErr("服务商「${provider.name}」里没有这些模型：${ids.joinToString("、")}。可用 action=list 查看。")
        }
        val updated = provider.copy(models = provider.models.filterNot { it.modelId in ids })
        viewModel.applySelfSettings { it.upsertProvider(updated) }
        return vpOk("已从服务商「${provider.name}」移除 ${removed.size} 个模型：${removed.joinToString("、")}（剩余 ${updated.models.size} 个）")
    }

    private fun removeProvider(params: JsonElement): AgentToolResult<*> {
        val query = params.pStr("provider") ?: params.pStr("id") ?: params.pStr("name")
            ?: return vpErr("action=remove 需要 provider（服务商 id 或名称）")
        val provider = findProvider(viewModel.settings.providers, query)
            ?: return vpErr("找不到服务商：$query。可用 action=list 查看已有服务商。")
        val wasActive = viewModel.settings.activeProvider?.id == provider.id
        viewModel.applySelfSettings { it.removeProvider(provider.id) }
        val after = viewModel.settings.activeProvider
        return vpOk(
            "已删除服务商「${provider.name}」（id=${provider.id}）" +
                if (wasActive) "；当前模型已回退到 ${after?.name ?: "-"} / ${viewModel.settings.activeModel?.modelId ?: "-"}" else "",
        )
    }

    private fun pickModel(models: List<ProviderModel>, preferred: String?): ProviderModel? {
        if (models.isEmpty()) return null
        if (!preferred.isNullOrBlank()) {
            models.firstOrNull { it.modelId.equals(preferred, ignoreCase = true) }?.let { return it }
            models.firstOrNull { it.modelId.contains(preferred, ignoreCase = true) || it.title.contains(preferred, ignoreCase = true) }
                ?.let { return it }
        }
        return models.first()
    }
}