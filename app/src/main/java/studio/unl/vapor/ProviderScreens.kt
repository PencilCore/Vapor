// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.pencilcore.vapor.provider.ProviderApi
import com.pencilcore.vapor.provider.ProviderEndpoints
import okhttp3.OkHttpClient
import okhttp3.Request
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporInputDialog
import studio.unl.vapor.ui.components.VaporItem
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporListItem
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSegmentedTabs
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import java.util.concurrent.TimeUnit
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import studio.unl.vapor.ui.components.VaporBackButton
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporTopScrim
import studio.unl.vapor.ui.components.vaporEdgeBlur
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize

/** 自定义服务商可选的三种协议（Anthropic / Gemini / OpenAI 兼容），添加入口与详情页共用。 */
internal object ProviderProtocols {
    data class Option(
        val type: String,
        val title: String,
        val note: String,
        val defaultName: String,
        val defaultBaseUrl: String,
        val brand: String,
    )

    val options: List<Option> = listOf(
        Option(
            type = ProviderApi.ANTHROPIC,
            title = "Anthropic 协议",
            note = "Messages API · Claude 官方及兼容网关",
            defaultName = "Anthropic",
            defaultBaseUrl = ProviderEndpoints.ANTHROPIC_DEFAULT_BASE_URL,
            brand = "ANTHROPIC_GENERIC",
        ),
        Option(
            type = ProviderApi.GEMINI,
            title = "Gemini 协议",
            note = "generateContent API · Google Gemini 及兼容网关",
            defaultName = "Gemini",
            defaultBaseUrl = ProviderEndpoints.GEMINI_DEFAULT_BASE_URL,
            brand = "GEMINI_GENERIC",
        ),
        Option(
            type = ProviderApi.OPENAI,
            title = "OpenAI 兼容",
            note = "Chat Completions · 各类兼容网关与本地服务",
            defaultName = "新服务商",
            defaultBaseUrl = SettingsStore.DEFAULT_BASE_URL,
            brand = "",
        ),
    )

    fun of(type: String?): Option = options.firstOrNull { it.type == ProviderApi.normalize(type) } ?: options.last()

    fun title(type: String?): String = of(type).title

    /** 切换协议时，若当前还是某个协议的默认地址（或留空），就换成新协议的默认地址；自定义地址保持不动。 */
    fun switchBaseUrl(currentBaseUrl: String, target: Option): String {
        val current = currentBaseUrl.trim().trimEnd('/')
        if (current.isEmpty()) return target.defaultBaseUrl
        val isProtocolDefault = options.any { it.defaultBaseUrl.trimEnd('/') == current }
        return if (isProtocolDefault) target.defaultBaseUrl else currentBaseUrl
    }
}

/** 从服务商的模型目录接口拉取模型列表（按协议选择端点与鉴权头；参考常见交互方式）。 */
object ModelCatalogFetcher {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun fetch(
        baseUrl: String,
        apiKey: String,
        headers: Map<String, String> = emptyMap(),
        type: String = ProviderApi.OPENAI,
    ): Result<List<ProviderModel>> = withContext(Dispatchers.IO) {
        runCatching {
            val root = baseUrl.trim().trimEnd('/')
            require(root.isNotEmpty()) { "Base URL 不能为空" }
            val api = ProviderApi.normalize(type)
            val url = when (api) {
                ProviderApi.ANTHROPIC -> ProviderEndpoints.anthropicModelsUrl(root) + "?limit=1000"
                ProviderApi.GEMINI -> ProviderEndpoints.geminiModelsUrl(root) + "?pageSize=1000"
                else -> "$root/models"
            }
            val request = Request.Builder()
                .url(url)
                .apply {
                    val key = apiKey.trim()
                    if (key.isNotEmpty()) {
                        when (api) {
                            ProviderApi.ANTHROPIC -> {
                                header("x-api-key", key)
                                header("anthropic-version", ProviderEndpoints.ANTHROPIC_VERSION)
                            }
                            ProviderApi.GEMINI -> header("x-goog-api-key", key)
                            else -> header("Authorization", "Bearer $key")
                        }
                    }
                    // 自定义头后写，同名时覆盖默认头（与聊天请求的合并顺序一致）
                    for ((name, value) in headers) {
                        if (name.isNotBlank() && value.isNotBlank()) header(name.trim(), value.trim())
                    }
                    // OpenCode Go 网关要求带客户端标识与会话 ID；未手动配置时补默认值，避免 400 MissingSessionID。
                    if (api == ProviderApi.OPENAI && root.contains("opencode.ai", ignoreCase = true)) {
                        if (headers.keys.none { it.equals("x-opencode-session", ignoreCase = true) }) {
                            header("x-opencode-session", "vapor-catalog")
                        }
                        if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                            header("User-Agent", "vapor-agent/1.0")
                        }
                    }
                }
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("HTTP ${response.code}：${body.take(160)}")
                parseModels(body, api).ifEmpty { error("接口返回了空的模型列表") }
            }
        }
    }

    /**
     * 解析模型目录返回：OpenAI 兼容 / Anthropic 为 `data[]`，Gemini 为 `models[]`（name 带 models/ 前缀，
     * 只保留支持 generateContent 的对话模型）。
     * 有的网关会在每个模型对象里带上上下文长度（context_length / context_window / max_context_length…）、
     * 最大输出与能力（字段兼容常见目录格式）；
     * 没带的用 [ModelDefaults] 按模型名预填，之后可在模型编辑里手动改。
     */
    internal fun parseModels(body: String, type: String = ProviderApi.OPENAI): List<ProviderModel> {
        val api = ProviderApi.normalize(type)
        val root = json.parseToJsonElement(body)
        val array: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        if (api == ProviderApi.GEMINI) return parseGeminiModels(array)
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = (obj["id"] ?: obj["name"]) as? JsonPrimitive ?: return@mapNotNull null
            val modelId = id.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val displayName = ((obj["display_name"] ?: obj["displayName"]) as? JsonPrimitive)?.contentOrNull.orEmpty()
            val context = firstPositiveInt(
                obj,
                "context_length", "contextLength", "context_window", "contextWindow",
                "max_context_length", "maxContextLength", "input_token_limit",
            ) ?: ModelDefaults.guessContextLength(modelId)
            val maxOutput = firstPositiveInt(
                obj,
                "max_output_tokens", "maxOutputTokens", "max_completion_tokens", "output_token_limit",
            ).let { if (it != null && it > 0) it else ModelDefaults.guessMaxOutputTokens(modelId) }
            val price = parsePrice(obj)
            ProviderModel(
                modelId = modelId,
                displayName = displayName,
                contextLength = context,
                maxOutputTokens = maxOutput,
                capabilities = parseCapabilities(obj),
                inputPrice = price.input,
                outputPrice = price.output,
                cacheReadPrice = price.cacheRead,
                cacheWritePrice = price.cacheWrite,
                priceCurrency = price.currency,
                priceSource = if (price.isPriced) PriceSources.API else "",
            )
        }.distinctBy { it.modelId }
    }

    /** Gemini 原生目录（`GET {base}/models`）：只留支持 generateContent 的模型，去掉 `models/` 前缀。 */
    private fun parseGeminiModels(array: JsonArray): List<ProviderModel> = array.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val rawName = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val methods = (obj["supportedGenerationMethods"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()
        if (methods.isNotEmpty() && methods.none { it == "generateContent" || it == "streamGenerateContent" }) return@mapNotNull null
        val modelId = ProviderEndpoints.geminiModelId(rawName)
        if (modelId.isEmpty()) return@mapNotNull null
        val displayName = ((obj["displayName"] ?: obj["display_name"]) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val context = firstPositiveInt(obj, "inputTokenLimit", "input_token_limit")
            ?: ModelDefaults.guessContextLength(modelId)
        val maxOutput = firstPositiveInt(obj, "outputTokenLimit", "output_token_limit")
            ?: ModelDefaults.guessMaxOutputTokens(modelId)
        ProviderModel(
            modelId = modelId,
            displayName = displayName,
            contextLength = context,
            maxOutputTokens = maxOutput,
            capabilities = parseCapabilities(obj),
        )
    }.distinctBy { it.modelId }

    /** 从 /models 单条模型对象里解析出的价格（每百万 tokens）。 */
    private data class FetchedPrice(
        val input: Double = 0.0,
        val output: Double = 0.0,
        val cacheRead: Double = 0.0,
        val cacheWrite: Double = 0.0,
        val currency: String = ModelPricing.DEFAULT_CURRENCY,
    ) {
        val isPriced: Boolean get() = input > 0.0 || output > 0.0
    }

    /**
     * 解析价格：优先 `pricing` 子对象（OpenRouter 风格，每 token 字符串），再退回顶层字段
     * （中转站常见 input_price / output_price / cache_read_price…）。字段名里带 per_token / 1k 时按对应口径换算。
     */
    private fun parsePrice(obj: JsonObject): FetchedPrice {
        val pricing = obj["pricing"] as? JsonObject
        val sources = listOfNotNull(pricing, obj)
        fun first(vararg keys: String): Double? {
            for (source in sources) {
                for (key in keys) {
                    val raw = (source[key] as? JsonPrimitive)?.contentOrNull ?: continue
                    val lower = key.lowercase()
                    val perToken = lower.contains("per_token") || lower.contains("per-token")
                    val per1k = lower.contains("1k")
                    val value = ModelPricing.parsePricePerMillion(raw, perToken = perToken) ?: continue
                    return if (per1k) value * 1000.0 else value
                }
            }
            return null
        }
        val currency = sequenceOf(pricing?.get("currency"), obj["currency"], obj["price_currency"])
            .filterIsInstance<JsonPrimitive>()
            .mapNotNull { it.contentOrNull }
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.uppercase()
            ?: ModelPricing.DEFAULT_CURRENCY
        return FetchedPrice(
            input = first("prompt", "input", "input_price", "prompt_price", "price_in", "input_cost") ?: 0.0,
            output = first("completion", "output", "output_price", "completion_price", "price_out", "output_cost") ?: 0.0,
            cacheRead = first(
                "input_cache_read", "cache_read", "cache_read_price", "cached_input", "input_cache_read_price",
            ) ?: 0.0,
            cacheWrite = first(
                "input_cache_write", "cache_write", "cache_write_price", "cache_creation", "input_cache_write_price",
            ) ?: 0.0,
            currency = currency,
        )
    }

    private fun firstPositiveInt(obj: JsonObject, vararg keys: String): Int? {
        for (key in keys) {
            val value = (obj[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: continue
            if (value > 0) return value.toInt()
        }
        return null
    }

    private fun parseCapabilities(obj: JsonObject): List<String> {
        val found = mutableListOf<String>()
        (obj["capabilities"] as? JsonArray)?.forEach { element ->
            (element as? JsonPrimitive)?.contentOrNull?.let { found.add(it) }
        }
        fun supportedFlag(entry: JsonElement?): Boolean = when (entry) {
            is JsonObject -> (entry["supported"] as? JsonPrimitive)?.contentOrNull?.lowercase() in setOf("true", "1", "yes")
            is JsonPrimitive -> entry.contentOrNull?.lowercase() in setOf("true", "1", "yes")
            else -> false
        }
        // 有的网关（如 OpenCode）把能力写成对象：{ "tools": { "supported": true }, ... }
        (obj["capabilities"] as? JsonObject)?.let { caps ->
            if (supportedFlag(caps["reasoning"]) || supportedFlag(caps["thinking"])) found.add(ModelCapabilities.REASONING)
            if (supportedFlag(caps["tools"]) || supportedFlag(caps["tool_calls"]) || supportedFlag(caps["function_calling"])) {
                found.add(ModelCapabilities.TOOLS)
            }
            if (supportedFlag(caps["vision"]) || supportedFlag(caps["image_input"])) found.add(ModelCapabilities.VISION)
        }
        fun truthy(key: String): Boolean =
            (obj[key] as? JsonPrimitive)?.contentOrNull?.lowercase() in setOf("true", "1", "yes")
        if (truthy("reasoning") || truthy("supports_reasoning") || truthy("thinking")) found.add(ModelCapabilities.REASONING)
        // DeepSeek 新式 /models 元数据用 effort.supported_levels 声明推理档位，没有 reasoning 布尔字段；
        // 不认这个字段的话，带 input_modalities:["text","image"] 的 deepseek-flash 会只剩 ["vision"]，被误判成非推理模型。
        val effortLevels = ((obj["effort"] as? JsonObject)?.get("supported_levels") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { level -> level.isNotEmpty() } }
            .orEmpty()
        if (effortLevels.isNotEmpty()) found.add(ModelCapabilities.REASONING)
        if (truthy("tool_call") || truthy("tool_use") || truthy("tools") || truthy("function_calling") || truthy("function_call")) {
            found.add(ModelCapabilities.TOOLS)
        }
        if (truthy("vision") || truthy("supports_vision")) found.add(ModelCapabilities.VISION)
        val inputModalities = ((obj["modalities"] as? JsonObject)?.get("input") as? JsonArray)
            ?: (obj["input_modalities"] as? JsonArray)
        inputModalities?.forEach { element ->
            val name = (element as? JsonPrimitive)?.contentOrNull?.lowercase() ?: return@forEach
            // OpenCode 的 modalities.input 会列到 MIME 级（image/jpeg、image/png…），image 开头都算能读图。
            if (name == "image" || name.startsWith("image/")) found.add(ModelCapabilities.VISION)
        }
        return ModelCapabilities.normalize(found)
    }
}

/**
 * 把远端 /models 拉回来的元数据合并进本地模型列表：
 * 已有模型保留启用状态、显示名和用户手动改过的字段，只补空缺（上下文长度 / 最大输出 / 能力）；
 * 远端新出现的模型追加到末尾，并默认停用（enabled = false）。
 */
internal fun fillMissingModelMeta(existing: List<ProviderModel>, fetched: List<ProviderModel>): List<ProviderModel> {
    val fetchedById = fetched.associateBy { it.modelId }
    return existing.map { local ->
        val remote = fetchedById[local.modelId] ?: return@map local
        val fillsPrice = !local.price.isPriced && remote.price.isPriced
        local.copy(
            contextLength = if (local.contextLength > 0) local.contextLength else remote.contextLength,
            maxOutputTokens = if (local.maxOutputTokens > 0) local.maxOutputTokens else remote.maxOutputTokens,
            capabilities = if (local.capabilities.isNotEmpty()) local.capabilities else remote.capabilities,
            inputPrice = if (local.inputPrice > 0.0) local.inputPrice else remote.inputPrice,
            outputPrice = if (local.outputPrice > 0.0) local.outputPrice else remote.outputPrice,
            cacheReadPrice = if (local.cacheReadPrice > 0.0) local.cacheReadPrice else remote.cacheReadPrice,
            cacheWritePrice = if (local.cacheWritePrice > 0.0) local.cacheWritePrice else remote.cacheWritePrice,
            priceCurrency = if (local.price.isPriced) local.priceCurrency else remote.priceCurrency,
            priceSource = if (local.price.isPriced) local.priceSource else if (fillsPrice) remote.priceSource else local.priceSource,
        )
    }
}

internal fun mergeFetchedModels(existing: List<ProviderModel>, fetched: List<ProviderModel>): List<ProviderModel> {
    val existingIds = existing.map { it.modelId }.toSet()
    // 接口新拉回来的模型一律默认停用（未勾选）：由用户在服务商「模型」页点「全选」一次启用，或逐个手点开关；
    // 已有模型保留原来的启用状态，只补空缺字段。
    val added = fetched.filterNot { it.modelId in existingIds }.map { it.copy(enabled = false) }
    return fillMissingModelMeta(existing, fetched) + added
}

/** 模型列表里的紧凑价格摘要：只保留输入 / 输出单价，避免一行元信息被缓存价挤爆。 */
private fun compactPriceLabel(model: ProviderModel): String {
    val price = model.price
    if (!price.isPriced) return "未定价"
    val symbol = ModelPricing.currencySymbol(price.currency)
    val parts = buildList {
        if (price.input > 0.0) add("入 $symbol${ModelPricing.trimNumber(price.input)}/M")
        if (price.output > 0.0) add("出 $symbol${ModelPricing.trimNumber(price.output)}/M")
    }
    return parts.joinToString(" · ").ifBlank { "未定价" }
}

/**
 * 模型服务列表页（设置 → 模型 → 提供商；主界面侧栏「提供商」直达）：
 * 与设置首页、联网搜索等二级设置页共用同一套卡片语言——
 * VaporLazyPage 顶栏 + VaporGroupTitle 分组标题 + SettingsCard 卡片 + 设置行
 * （34dp 浅底品牌徽标 + 标题 + 说明 + 右侧状态 / 箭头）。
 */
@Composable
fun ProviderListPage(
    settings: VaporSettings,
    onSettingsChange: (VaporSettings) -> Unit,
    onOpenProvider: (String) -> Unit,
    onBack: () -> Unit,
) {
    val activeProvider = settings.activeProvider
    val activeModel = settings.activeModel
    var showPresetSheet by remember { mutableStateOf(false) }

    VaporLazyPage(
        title = "模型服务",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-current") {
            VaporGroupTitle(
                title = "当前模型",
                ghost = VaporGhostIcons.Sparkle,
                aside = activeProvider?.name,
            )
        }
        item(key = "card-current") {
            SettingsCard {
                if (activeProvider != null && activeModel != null) {
                    CurrentModelRow(provider = activeProvider, model = activeModel)
                } else {
                    CurrentModelEmptyRow()
                }
            }
        }

        item(key = "group-providers") {
            VaporGroupTitle(
                title = "服务商",
                ghost = VaporGhostIcons.Hub,
                aside = "${settings.providers.size} 个",
            )
        }
        item(key = "card-providers") {
            SettingsCard {
                settings.providers.forEachIndexed { index, provider ->
                    if (index > 0) SettingsRowDivider()
                    ProviderListRow(
                        provider = provider,
                        isActive = provider.id == activeProvider?.id,
                        onClick = { onOpenProvider(provider.id) },
                    )
                }
                if (settings.providers.isNotEmpty()) SettingsRowDivider()
                AddProviderRow(onClick = { showPresetSheet = true })
            }
        }
    }

    if (showPresetSheet) {
        ProviderPresetSheet(
            onPick = { preset ->
                val id = "provider-${System.currentTimeMillis().toString(36)}"
                onSettingsChange(
                    settings.upsertProvider(
                        ProviderProfile(
                            id = id,
                            name = preset.name,
                            type = preset.api,
                            baseUrl = preset.baseUrl,
                            brand = preset.key,
                        ),
                    ).selectModel(id, ""),
                )
                showPresetSheet = false
                onOpenProvider(id)
            },
            onCustom = { option ->
                val id = "provider-${System.currentTimeMillis().toString(36)}"
                onSettingsChange(
                    settings.upsertProvider(
                        ProviderProfile(
                            id = id,
                            name = option.defaultName,
                            type = option.type,
                            baseUrl = option.defaultBaseUrl,
                            brand = option.brand,
                        ),
                    ).selectModel(id, ""),
                )
                showPresetSheet = false
                onOpenProvider(id)
            },
            onDismiss = { showPresetSheet = false },
        )
    }
}

/**
 * 服务商预设选择弹层：搜索 + 分组卡片 + 品牌行，与「选择模型」弹层同一套卡片与行样式。
 * 顶部的「自定义提供商」分组直接列出 Anthropic / Gemini / OpenAI 兼容三种协议，任选其一创建。
 */
@Composable
private fun ProviderPresetSheet(
    onPick: (ProviderBrand.Preset) -> Unit,
    onCustom: (ProviderProtocols.Option) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    val customOptions = remember(q) {
        ProviderProtocols.options.filter { option ->
            q.isEmpty() ||
                "自定义提供商".contains(q, ignoreCase = true) ||
                option.title.contains(q, ignoreCase = true) ||
                option.note.contains(q, ignoreCase = true) ||
                option.type.contains(q, ignoreCase = true)
        }
    }
    val groupedPresets = remember(q) {
        ProviderBrand.presets
            .filter { preset ->
                q.isEmpty() ||
                    preset.name.contains(q, ignoreCase = true) ||
                    preset.group.contains(q, ignoreCase = true) ||
                    preset.baseUrl.contains(q, ignoreCase = true) ||
                    preset.key.contains(q, ignoreCase = true) ||
                    preset.aliases.contains(q, ignoreCase = true) ||
                    preset.note.contains(q, ignoreCase = true)
            }
            .groupBy { it.group }
    }
    VaporSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            VaporSheetHeader(
                title = "添加服务商",
            )
            VaporSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索品牌或服务商",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 20.dp),
            ) {
                if (customOptions.isNotEmpty()) {
                    item(key = "preset-custom") {
                        ModelPickGroupLabel(text = "自定义提供商")
                        ModelPickCard {
                            customOptions.forEachIndexed { index, option ->
                                if (index > 0) ModelPickDivider()
                                PresetRow(
                                    name = option.title,
                                    logoKey = option.brand.ifBlank { null },
                                    note = option.note,
                                    onClick = { onCustom(option) },
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
                if (groupedPresets.isEmpty() && customOptions.isEmpty()) {
                    item(key = "preset-empty") {
                        VaporEmptyState(
                            title = "没有匹配的服务商",
                            subtitle = "换个关键词，或清除搜索后选择「自定义提供商」",
                        )
                    }
                }
                groupedPresets.forEach { (group, presets) ->
                    item(key = "preset-group-$group") {
                        ModelPickGroupLabel(text = group, count = presets.size)
                        ModelPickCard {
                            presets.forEachIndexed { index, preset ->
                                if (index > 0) ModelPickDivider()
                                PresetRow(
                                    name = preset.name,
                                    logoKey = preset.key,
                                    note = preset.note,
                                    onClick = { onPick(preset) },
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
    }
}

/** 预设行：32dp 品牌徽标 + 名称（附可选说明）+ 箭头，与「选择模型」弹层的模型行同一规格。 */
@Composable
private fun PresetRow(
    name: String,
    logoKey: String?,
    note: String = "",
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover))
            .vaporClickable(interaction, onClick = onClick)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (logoKey != null) {
            ModelBrandBadge(providerName = name, size = 32.dp, providerBrand = logoKey)
        } else {
            ModelBrandBadge(providerName = null, size = 32.dp)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = name,
                style = VaporType.BodySmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (note.isNotBlank()) {
                VaporText(
                    text = note,
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.TextTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            VaporIcon(
                imageVector = VaporIcons.Check,
                contentDescription = VaporI18n.localize("已选中"),
                modifier = Modifier.padding(start = 2.dp).size(20.dp),
                tint = VaporColors.Primary,
            )
        } else {
            VaporIcon(
                imageVector = VaporIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.padding(start = 2.dp).size(20.dp),
                tint = VaporColors.TextTertiary,
            )
        }
    }
}

/** 协议选择弹层：在 Anthropic / Gemini / OpenAI 兼容三种协议间切换当前服务商。 */
@Composable
private fun ProviderProtocolSheet(
    selectedType: String,
    onPick: (ProviderProtocols.Option) -> Unit,
    onDismiss: () -> Unit,
) {
    val current = ProviderApi.normalize(selectedType)
    VaporSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            VaporSheetHeader(title = "协议类型")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ModelPickCard {
                    ProviderProtocols.options.forEachIndexed { index, option ->
                        if (index > 0) ModelPickDivider()
                        PresetRow(
                            name = option.title,
                            logoKey = option.brand.ifBlank { null },
                            note = option.note,
                            selected = option.type == current,
                            onClick = { onPick(option) },
                        )
                    }
                }
                VaporText(
                    text = "切换协议只改变请求格式与默认地址，已填写的 API Key 与模型列表会保留。",
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = VaporColors.TextTertiary,
                )
            }
        }
    }
}

/**
 * 与 SettingsLinkRow 同规格的设置行：前导可换成品牌徽标（SettingsLinkRow 只接受线性图标），
 * 右侧可带一段状态文字（「使用中」），其余内边距、字阶、箭头与设置页完全一致。
 */
@Composable
private fun ProviderSettingsRow(
    title: String,
    leading: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    titleColor: Color = VaporColors.OnSurface,
    value: String? = null,
    valueColor: Color = VaporColors.OnSurfaceVariant,
    showChevron: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val interaction = rememberVaporInteractionSource()
    val clickable = onClick != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (clickable) Modifier.vaporPressOverlay(interaction) else Modifier)
            .then(if (clickable) Modifier.vaporClickable(interaction, onClick = onClick!!) else Modifier)
            .padding(start = 14.dp, end = if (showChevron) 10.dp else 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.padding(end = 12.dp)) { leading() }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VaporText(
                text = title,
                style = SettingsTitleStyle,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (value != null) {
            VaporText(
                text = value,
                modifier = Modifier.padding(start = 10.dp),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
                color = valueColor,
                maxLines = 1,
            )
        }
        if (showChevron) {
            VaporIcon(
                imageVector = VaporIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.padding(start = 2.dp).size(20.dp),
                tint = VaporColors.TextTertiary,
            )
        }
    }
}

/** 当前模型行：34dp 品牌徽标 + 模型名 / 来源，右侧「使用中」状态；不显示箭头（非跳转项）。 */
@Composable
private fun CurrentModelRow(
    provider: ProviderProfile,
    model: ProviderModel,
) {
    ProviderSettingsRow(
        title = model.title,
        leading = {
            ModelBrandBadge(
                providerName = provider.name,
                providerBaseUrl = provider.baseUrl,
                providerBrand = provider.brand,
                modelId = model.modelId,
            )
        },
        value = "使用中",
        valueColor = VaporColors.Primary,
        showChevron = false,
    )
}

/** 当前模型为空时的占位行：与其它设置行同布局，提示从下方添加服务商。 */
@Composable
private fun CurrentModelEmptyRow() {
    ProviderSettingsRow(
        title = "还没有可用模型",
        leading = { SettingsIconBadge(icon = VaporIcons.Bot) },
        showChevron = false,
    )
}

/** 列表页的服务商行：34dp 品牌徽标 + 名称 / 模型数 · 地址，当前服务商右侧显示「使用中」。 */
@Composable
private fun ProviderListRow(
    provider: ProviderProfile,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    ProviderSettingsRow(
        title = provider.name.ifBlank { "未命名服务商" },
        leading = {
            ModelBrandBadge(
                providerName = provider.name.ifBlank { provider.baseUrl.ifBlank { "?" } },
                providerBaseUrl = provider.baseUrl,
                providerBrand = provider.brand,
                dimmed = !provider.enabled,
            )
        },
        value = if (isActive) "使用中" else null,
        valueColor = VaporColors.Primary,
        onClick = onClick,
    )
}

/** 列表页的「添加服务商」行：主色浅底加号徽标 + 主色标题，与设置页其它入口行同款。 */
@Composable
private fun AddProviderRow(onClick: () -> Unit) {
    ProviderSettingsRow(
        title = "添加服务商",
        leading = { SettingsIconBadge(icon = VaporIcons.Add) },
        titleColor = VaporColors.Primary,
        onClick = onClick,
    )
}

/**
 * 服务商详情页：与设置页其余二级页面共用同一套卡片语言——
 * VaporLazyPage 顶栏（返回 + 名称 + 多选 / 删除操作）+ VaporGroupTitle 分组标题 + SettingsCard 卡片
 * + 设置页同款输入框 / 开关 / 链接行；顶部分段页签与设置页分段块同款（SurfaceContainer 轨道 + 选中胶囊）。
 * - 设置页：连接配置（名称 / API Key 带眼睛 / API 地址与请求地址预览）、服务设置（启用、供应商类型、自定义请求头）。
 * - 模型页：「获取模型 / 添加模型 / 移除」操作卡片（含状态）+ VaporSearchField 搜索 + 设置卡片模型列表；
 *   点模型行可设为当前模型，行尾图钉置顶、滑杆编辑名称、上下文长度、最大输出与能力标签，多选后批量移除。
 */
@Composable
fun ProviderDetailPage(
    settings: VaporSettings,
    providerId: String,
    onSettingsChange: (VaporSettings) -> Unit,
    onBack: () -> Unit,
) {
    val provider = settings.providers.firstOrNull { it.id == providerId }
    if (provider == null) {
        onBack()
        return
    }
    var name by remember(providerId) { mutableStateOf(provider.name) }
    var baseUrl by remember(providerId) { mutableStateOf(provider.baseUrl) }
    var apiKey by remember(providerId) { mutableStateOf(provider.apiKey) }
    var showKey by remember(providerId) { mutableStateOf(false) }
    var query by remember(providerId) { mutableStateOf("") }
    var fetching by remember(providerId) { mutableStateOf(false) }
    var fetchMessage by remember(providerId) { mutableStateOf<String?>(null) }
    var fetchFailed by remember(providerId) { mutableStateOf(false) }
    // 地址或 Key 一改，上一次的获取结果 / 报错就不再对应当前配置：立即清掉，
    // 避免「改了 Base URL 还挂着旧地址的 获取失败 横幅」误导人（人和 Agent 都会以为没保存成功）。
    LaunchedEffect(baseUrl, apiKey) {
        fetchMessage = null
        fetchFailed = false
    }
    var showAddModel by remember(providerId) { mutableStateOf(false) }
    var confirmDelete by remember(providerId) { mutableStateOf(false) }
    var editingModel by remember(providerId) { mutableStateOf<ProviderModel?>(null) }
    var showHeaders by remember(providerId) { mutableStateOf(false) }
    var showProtocolSheet by remember(providerId) { mutableStateOf(false) }
    // 页签：0 = 设置，1 = 模型
    var detailTab by remember(providerId) { mutableStateOf(0) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun commit(update: (ProviderProfile) -> ProviderProfile) {
        val latest = settings.providers.firstOrNull { it.id == providerId } ?: return
        onSettingsChange(settings.upsertProvider(update(latest)))
    }

    fun headerSnapshot(): Map<String, String> =
        settings.providers.firstOrNull { it.id == providerId }?.customHeaders.orEmpty()

    // 首次进来：没有模型或模型缺上下文长度时自动补全。
    // 1) 先查公共模型目录（models.dev；选用公共目录的常见做法）补上下文长度 / 输出 / 能力；
    // 2) 仍缺时再拉服务商 /models（有的网关会带 context_length / context_window 字段）。
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(providerId) {
        val needsModels = provider.models.isEmpty()
        val needsMeta = provider.models.any { it.contextLength <= 0 }
        val needsPrice = provider.models.any { !it.price.isPriced }
        if (baseUrl.isNotBlank() && !fetching && (needsModels || needsMeta || needsPrice)) {
            fetching = true
            fetchMessage = null
            val registry = runCatching { ModelRegistry.load(appContext) }.getOrDefault(emptyMap())
            val localModels = ModelRegistry.enrichModels(
                settings.providers.firstOrNull { it.id == providerId }?.models ?: provider.models,
                registry,
            )
            val stillNeedsFetch = localModels.isEmpty() || localModels.any { it.contextLength <= 0 }
            if (stillNeedsFetch) {
                val requestUrl = baseUrl
                val requestKey = apiKey
                val result = ModelCatalogFetcher.fetch(requestUrl, requestKey, headerSnapshot(), type = provider.type)
                // 请求期间用户（或工具）改了地址 / Key：这次结果已不是当前配置的结论，不再写回提示。
                val stillCurrent = baseUrl == requestUrl && apiKey == requestKey
                result.onSuccess { fetched ->
                    commit { p ->
                        p.copy(models = mergeFetchedModels(ModelRegistry.enrichModels(p.models, registry), fetched))
                    }
                    if (stillCurrent) {
                        fetchMessage = if (needsModels) {
                            "获取到 ${fetched.size} 个模型（默认未启用）"
                        } else {
                            "已自动补全模型信息（接口共返回 ${fetched.size} 个）"
                        }
                        fetchFailed = false
                    }                }.onFailure {
                    if (localModels.isNotEmpty()) {
                        commit { p -> p.copy(models = ModelRegistry.enrichModels(p.models, registry)) }
                        if (stillCurrent) {
                            fetchMessage = "已按内置模型目录补全；服务商列表获取失败：${it.message ?: it.javaClass.simpleName}"
                        }
                    } else if (stillCurrent) {
                        fetchMessage = "获取失败：${it.message ?: it.javaClass.simpleName}"
                    }
                    if (stillCurrent) fetchFailed = localModels.isEmpty()
                }
            } else if (registry.isNotEmpty()) {
                commit { p -> p.copy(models = ModelRegistry.enrichModels(p.models, registry)) }
                if (needsMeta || needsPrice) {
                    fetchMessage = when {
                        needsMeta && needsPrice -> "已按公共目录补全上下文长度与价格"
                        needsPrice -> "已按公共目录补全模型价格"
                        else -> "已自动补全上下文长度"
                    }
                    fetchFailed = false
                }
            }
            fetching = false
        }
    }

    // 「获取模型列表」：手动从 /models 拉取并合并，补全上下文长度等信息。
    fun fetchModels() {
        if (fetching || baseUrl.isBlank()) return
        scope.launch {
            fetching = true
            fetchMessage = null
            val registry = runCatching { ModelRegistry.load(appContext) }.getOrDefault(emptyMap())
            val requestUrl = baseUrl
            val requestKey = apiKey
            val result = ModelCatalogFetcher.fetch(requestUrl, requestKey, headerSnapshot(), type = provider.type)
            val stillCurrent = baseUrl == requestUrl && apiKey == requestKey
            result.onSuccess { fetched ->
                val remoteIds = fetched.map { it.modelId }.toSet()
                val localIds = (settings.providers.firstOrNull { it.id == providerId }?.models ?: provider.models)
                    .map { it.modelId }.toSet()
                val added = remoteIds.count { it !in localIds }
                commit { p ->
                    p.copy(models = mergeFetchedModels(ModelRegistry.enrichModels(p.models, registry), fetched))
                }
                if (stillCurrent) {
                    fetchMessage = if (added == 0) {
                        "模型列表已是最新（共 ${fetched.size} 个），已补全上下文长度等信息"
                    } else {
                        "新增 $added 个模型（默认未启用），并补全已有模型的上下文长度等信息"
                    }
                    fetchFailed = false
                }
            }.onFailure {
                if (stillCurrent) {
                    fetchMessage = "获取失败：${it.message ?: it.javaClass.simpleName}"
                    fetchFailed = true
                }
            }
            fetching = false
        }
    }

    // 多选：进入后点行勾选，顶部操作卡批量移除。
    var selecting by remember(providerId) { mutableStateOf(false) }
    var selectedIds by remember(providerId) { mutableStateOf(setOf<String>()) }
    var confirmRemoveSelected by remember(providerId) { mutableStateOf(false) }

    val pinnedKeys = remember(settings.pinnedModels) {
        settings.pinnedModels.map { it.providerId to it.modelId }.toSet()
    }
    val rawVisibleModels = if (query.isBlank()) {
        provider.models
    } else {
        val q = query.trim().lowercase()
        provider.models.filter { model ->
            model.title.lowercase().contains(q) ||
                model.modelId.lowercase().contains(q) ||
                model.capabilities.any { cap ->
                    val label = ModelCapabilities.options.firstOrNull { it.id == cap }?.label?.lowercase()
                    cap.lowercase().contains(q) || (label != null && label.contains(q))
                }
        }
    }
    // 未搜索时手动置顶的模型排在本服务商列表最前，其余保持原有顺序。
    val visibleModels = if (query.isBlank() && pinnedKeys.isNotEmpty()) {
        rawVisibleModels.sortedBy { model -> if ((provider.id to model.modelId) in pinnedKeys) 0 else 1 }
    } else {
        rawVisibleModels
    }

    VaporLazyPage(
        title = name.ifBlank { "服务商" },
        onBack = onBack,
        largeTitle = false,
        listState = listState,
        actions = {
            if (detailTab == 1) {
                VaporIconButton(
                    icon = if (selecting) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                    contentDescription = VaporI18n.localize(if (selecting) "退出多选" else "多选模型"),
                    onClick = {
                        selecting = !selecting
                        selectedIds = emptySet()
                    },
                    tint = if (selecting) VaporColors.Primary else VaporColors.OnSurface,
                )
            }
            VaporIconButton(
                icon = Icons.Outlined.DeleteOutline,
                contentDescription = VaporI18n.localize("删除服务商"),
                onClick = { confirmDelete = true },
                tint = VaporColors.Error,
            )
        },
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "details-overview") {
            val isActiveProvider = provider.id == settings.activeProvider?.id
            val statusText = when {
                isActiveProvider -> "使用中"
                !provider.enabled -> "已停用"
                else -> "已启用"
            }
            SettingsCard(
                modifier = Modifier.padding(top = 2.dp),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ModelBrandBadge(
                        providerName = provider.name.ifBlank { provider.baseUrl.ifBlank { "?" } },
                        providerBaseUrl = provider.baseUrl,
                        providerBrand = provider.brand,
                        dimmed = !provider.enabled,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        VaporText(
                            text = provider.name.ifBlank { "未命名服务商" },
                            style = SettingsTitleStyle,
                            color = VaporColors.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    VaporText(
                        text = statusText,
                        style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
                        color = if (isActiveProvider) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
        item(key = "details-tabs") {
            // 与设置页分段块同款：SurfaceContainer 内凹轨道 + 选中胶囊，放顶栏卡片下方。
            Box(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .fillMaxWidth()
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.SurfaceContainer)
                    .padding(3.dp),
            ) {
                VaporSegmentedTabs(
                    tabs = listOf("设置", "模型"),
                    selectedIndex = detailTab,
                    onSelect = { index ->
                        if (index != detailTab) {
                            if (selecting) {
                                selecting = false
                                selectedIds = emptySet()
                            }
                            detailTab = index
                            scope.launch { listState.scrollToItem(0) }
                        }
                    },
                    small = true,
                    equalWidth = true,
                )
            }
        }
        if (detailTab == 0) {
            item(key = "group-conn") {
                VaporGroupTitle(title = "连接配置", ghost = VaporGhostIcons.Key)
            }
            item(key = "conn-card") {
                SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)) {
                    VaporText(
                        text = "名称",
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(6.dp))
                    VaporTextField(
                        value = name,
                        onValueChange = {
                            name = it
                            commit { p -> p.copy(name = it.trim()) }
                        },
                        placeholder = "例如 自定义 AI",
                    )
                    Spacer(Modifier.height(14.dp))
                    VaporText(
                        text = "API Key",
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        VaporTextField(
                            value = apiKey,
                            onValueChange = {
                                apiKey = it
                                commit { p -> p.copy(apiKey = it.trim()) }
                            },
                            modifier = Modifier.weight(1f),
                            placeholder = "sk-…",
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        )
                        EyeToggle(visible = showKey, onToggle = { showKey = !showKey })
                    }
                    Spacer(Modifier.height(14.dp))
                    VaporText(
                        text = "API 地址",
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(6.dp))
                    VaporTextField(
                        value = baseUrl,
                        onValueChange = {
                            baseUrl = it
                            commit { p -> p.copy(baseUrl = it.trim()) }
                        },
                        placeholder = ProviderProtocols.of(provider.type).defaultBaseUrl,
                    )
                }
            }

            item(key = "group-manage") {
                VaporGroupTitle(title = "服务设置", ghost = VaporGhostIcons.Tune)
            }
            item(key = "manage-card") {
                SettingsCard {
                    val headerCount = provider.customHeaders.count { it.key.isNotBlank() && it.value.isNotBlank() }
                    SettingsSwitchRow(
                        title = "启用服务商",
                        checked = provider.enabled,
                        onCheckedChange = { checked -> commit { p -> p.copy(enabled = checked) } },
                    )
                    SettingsRowDivider()
                    SettingsLinkRow(
                        title = "协议类型",
                        value = ProviderBrand.presetName(provider.brand)
                            ?.takeIf { it != ProviderProtocols.title(provider.type) }
                            ?.let { "$it · ${ProviderProtocols.title(provider.type)}" }
                            ?: ProviderProtocols.title(provider.type),
                        onClick = { showProtocolSheet = true },
                    )
                    SettingsRowDivider()
                    SettingsLinkRow(
                        title = "自定义请求头",
                        value = if (headerCount > 0) "$headerCount 项" else null,
                        onClick = { showHeaders = true },
                    )
                }
            }
        } else {
            val statusText = when {
                fetching -> "正在从接口获取模型列表…"
                fetchMessage != null -> fetchMessage
                else -> null
            }
            item(key = "group-models") {
                VaporGroupTitle(
                    title = "模型",
                    ghost = VaporGhostIcons.Bot,
                    aside = if (selecting) {
                        "已选 ${selectedIds.size} / ${provider.models.size}"
                    } else {
                        "${provider.models.size} 个模型"
                    },
                )
            }
            item(key = "model-actions") {
                SettingsCard(contentPadding = PaddingValues(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VaporButton(
                            text = if (fetching) "获取中…" else "获取模型",
                            enabled = baseUrl.isNotBlank() && !fetching,
                            onClick = { fetchModels() },
                            modifier = Modifier.weight(1f),
                        )
                        VaporButton(
                            text = "添加模型",
                            style = VaporButtonStyle.Ghost,
                            onClick = { showAddModel = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (selecting) {
                        val visibleIds = visibleModels.map { it.modelId }
                        val allVisibleSelected = visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporButton(
                                text = if (allVisibleSelected) "取消全选" else "全选",
                                style = VaporButtonStyle.Ghost,
                                enabled = visibleIds.isNotEmpty(),
                                onClick = {
                                    val ids = visibleModels.map { it.modelId }.toSet()
                                    selectedIds = if (allVisibleSelected) selectedIds - ids else selectedIds + ids
                                },
                                modifier = Modifier.weight(1f),
                            )
                            VaporButton(
                                text = if (selectedIds.isEmpty()) "移除模型" else "移除所选 ${selectedIds.size} 个模型",
                                enabled = selectedIds.isNotEmpty(),
                                style = VaporButtonStyle.Danger,
                                onClick = { if (selectedIds.isNotEmpty()) confirmRemoveSelected = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else if (provider.models.isNotEmpty() && visibleModels.isNotEmpty()) {
                        val allVisibleEnabled = visibleModels.all { it.enabled }
                        Spacer(Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VaporText(
                                text = "已启用 ${provider.enabledModels.size}/${provider.models.size}",
                                modifier = Modifier.weight(1f),
                                style = SettingsSummaryStyle,
                                color = VaporColors.OnSurfaceVariant,
                                maxLines = 1,
                            )
                            VaporTextButton(
                                text = if (allVisibleEnabled) "取消全选" else "全选",
                                onClick = {
                                    val ids = visibleModels.map { it.modelId }.toSet()
                                    commit { p ->
                                        p.copy(
                                            models = p.models.map {
                                                if (it.modelId in ids) it.copy(enabled = !allVisibleEnabled) else it
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    }
                    if (statusText != null) {
                        VaporText(
                            text = statusText,
                            modifier = Modifier.padding(top = 10.dp),
                            style = SettingsSummaryStyle.copy(lineHeight = 17.sp),
                            color = if (fetchFailed && !fetching) VaporColors.Error else VaporColors.OnSurfaceVariant,
                        )
                    }
                }
            }
            if (provider.models.isNotEmpty()) {
                item(key = "model-search") {
                    VaporSearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "搜索模型",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    )
                }
            }
            if (provider.models.isEmpty()) {
                item(key = "models-empty") {
                    VaporEmptyState(
                        title = "还没有模型",
                        subtitle = "点上方「添加模型」或「获取模型」",
                        modifier = Modifier.padding(top = 24.dp),
                    )
                }
            } else if (visibleModels.isEmpty()) {
                item(key = "models-nomatch") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        VaporEmptyState(
                            title = "没有匹配的模型",
                            subtitle = "换个关键词试试",
                        )
                        VaporChip(
                            text = "清除搜索",
                            accent = true,
                            small = true,
                            onClick = { query = "" },
                        )
                    }
                }
            } else {
                item(key = "models-card") {
                    SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                        visibleModels.forEachIndexed { index, model ->
                            if (index > 0) SettingsRowDivider()
                            val isCurrent = provider.id == settings.selectedProviderId && model.modelId == settings.selectedModelId
                            val isPinned = (provider.id to model.modelId) in pinnedKeys
                            val meta = buildList {
                                if (model.title != model.modelId) add(model.modelId)
                                if (model.contextLength > 0) add("${ModelDefaults.formatCompact(model.contextLength)} 上下文")
                                add(compactPriceLabel(model))
                                if (!model.enabled) add("已停用")
                                if (isPinned) add("已置顶")
                            }.joinToString(" · ")
                            ModelPickRow(
                                providerName = provider.name,
                                model = model,
                                selected = isCurrent,
                                onClick = {
                                    if (selecting) {
                                        selectedIds = if (model.modelId in selectedIds) {
                                            selectedIds - model.modelId
                                        } else {
                                            selectedIds + model.modelId
                                        }
                                    } else {
                                        // 停用的模型点行＝启用并设为当前模型（不启用就选它会被 normalized 回退到别的模型）。
                                        val base = if (model.enabled) {
                                            settings
                                        } else {
                                            val latest = settings.providers.firstOrNull { it.id == provider.id } ?: provider
                                            settings.upsertProvider(
                                                latest.copy(
                                                    models = latest.models.map {
                                                        if (it.modelId == model.modelId) it.copy(enabled = true) else it
                                                    },
                                                ),
                                            )
                                        }
                                        onSettingsChange(base.selectModel(provider.id, model.modelId))
                                    }
                                },
                                providerBaseUrl = provider.baseUrl,
                                providerBrand = provider.brand,
                                meta = meta,
                                showCheck = !selecting,
                                dimmed = !model.enabled,
                                trailing = if (selecting) {
                                    {
                                        Box(modifier = Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                                            VaporIcon(
                                                imageVector = if (model.modelId in selectedIds) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                                                contentDescription = VaporI18n.localize(if (model.modelId in selectedIds) "已选中，点按取消" else "点按选择"),
                                                modifier = Modifier.size(22.dp),
                                                tint = if (model.modelId in selectedIds) VaporColors.Primary else VaporColors.TextTertiary,
                                            )
                                        }
                                    }
                                } else {
                                    {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            ModelPinButton(
                                                pinned = isPinned,
                                                onToggle = {
                                                    onSettingsChange(settings.togglePinnedModel(provider.id, model.modelId))
                                                },
                                                buttonSize = 32.dp,
                                                iconSize = 16.dp,
                                            )
                                            VaporIconButton(
                                                icon = Icons.Outlined.Tune,
                                                contentDescription = VaporI18n.localize("编辑 ${model.modelId}"),
                                                onClick = { editingModel = model },
                                                tint = VaporColors.OnSurfaceVariant,
                                                buttonSize = 34.dp,
                                                iconSize = 18.dp,
                                            )
                                            VaporSwitch(
                                                checked = model.enabled,
                                                onCheckedChange = { checked ->
                                                    commit { p ->
                                                        p.copy(
                                                            models = p.models.map {
                                                                if (it.modelId == model.modelId) it.copy(enabled = checked) else it
                                                            },
                                                        )
                                                    }
                                                },
                                                contentDescription = VaporI18n.localize(
                                                    if (model.enabled) "停用 ${model.modelId}" else "启用 ${model.modelId}",
                                                ),
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddModel) {
        GlassInputDialog(
            title = "添加模型",
            message = "输入模型 ID",
            placeholder = "模型 ID",
            confirmText = "添加",
            onConfirm = { value ->
                val modelId = value.trim()
                showAddModel = false
                if (modelId.isNotEmpty() && provider.models.none { it.modelId == modelId }) {
                    val added = ProviderModel(
                        modelId = modelId,
                        contextLength = ModelDefaults.guessContextLength(modelId),
                        maxOutputTokens = ModelDefaults.guessMaxOutputTokens(modelId),
                    )
                    val next = settings.copy(
                        providers = settings.providers.map {
                            if (it.id == provider.id) it.copy(models = it.models + added) else it
                        },
                    )
                    val auto = if (next.selectedModelId.isBlank()) next.selectModel(provider.id, modelId) else next
                    onSettingsChange(auto.normalized())
                }
            },
            onDismiss = { showAddModel = false },
        )
    }

    if (confirmDelete) {
        VaporConfirmDialog(
            title = "删除服务商",
            message = "将同时删除「${provider.name}」下的 ${provider.models.size} 个模型与本地保存的 Key。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                onSettingsChange(settings.removeProvider(provider.id))
                onBack()
            },
            onDismiss = { confirmDelete = false },
        )
    }

    if (confirmRemoveSelected) {
        val count = provider.models.count { it.modelId in selectedIds }
        VaporConfirmDialog(
            title = "移除模型",
            message = "将把选中的 $count 个模型从「${provider.name}」的列表中移除，不会删除服务商本身。",
            confirmText = "移除",
            danger = true,
            onConfirm = {
                confirmRemoveSelected = false
                val ids = selectedIds
                selecting = false
                selectedIds = emptySet()
                val latest = settings.providers.firstOrNull { it.id == providerId }
                if (latest != null) {
                    onSettingsChange(
                        settings.upsertProvider(latest.copy(models = latest.models.filterNot { it.modelId in ids })).normalized(),
                    )
                }
            },
            onDismiss = { confirmRemoveSelected = false },
        )
    }

    editingModel?.let { editing ->
        ModelEditDialog(
            model = editing,
            onSave = { updated ->
                editingModel = null
                commit { p ->
                    p.copy(models = p.models.map { if (it.modelId == updated.modelId) updated else it })
                }
            },
            onDismiss = { editingModel = null },
            onFetchPrice = {
                // 先问服务商 /models（有的网关带 pricing），拿不到再退到公共目录（models.dev）。
                val registry = runCatching { ModelRegistry.load(appContext) }.getOrDefault(emptyMap())
                val remote = if (baseUrl.isNotBlank()) {
                    ModelCatalogFetcher.fetch(baseUrl, apiKey, headerSnapshot(), type = provider.type).getOrNull()
                        ?.firstOrNull { it.modelId.equals(editing.modelId, ignoreCase = true) }
                } else {
                    null
                }
                val cleared = editing.copy(
                    inputPrice = 0.0,
                    outputPrice = 0.0,
                    cacheReadPrice = 0.0,
                    cacheWritePrice = 0.0,
                    priceCurrency = ModelPricing.DEFAULT_CURRENCY,
                    priceSource = "",
                )
                val fromCatalog = ModelRegistry.enrichModels(listOf(cleared), registry).firstOrNull() ?: cleared
                when {
                    remote != null && remote.price.isPriced -> remote
                    fromCatalog.price.isPriced -> fromCatalog
                    else -> null
                }
            },
        )
    }

    if (showProtocolSheet) {
        ProviderProtocolSheet(
            selectedType = provider.type,
            onPick = { option ->
                showProtocolSheet = false
                val previousType = provider.type
                if (option.type == ProviderApi.normalize(previousType)) return@ProviderProtocolSheet
                val nextBaseUrl = ProviderProtocols.switchBaseUrl(baseUrl, option)
                baseUrl = nextBaseUrl
                commit { p -> p.copy(type = option.type, baseUrl = nextBaseUrl.trim()) }
                fetchMessage = null
                fetchFailed = false
            },
            onDismiss = { showProtocolSheet = false },
        )
    }

    if (showHeaders) {
        CustomHeadersDialog(
            headers = provider.customHeaders,
            onSave = { updated ->
                showHeaders = false
                commit { p -> p.copy(customHeaders = updated) }
            },
            onDismiss = { showHeaders = false },
        )
    }
}

/** API Key 输入框右侧的眼睛按钮：切换明文 / 密文。 */
@Composable
private fun EyeToggle(visible: Boolean, onToggle: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier.size(44.dp).clip(VaporCorners.Soft).vaporPressOverlay(interaction).vaporClickable(interaction, onClick = onToggle),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
            contentDescription = VaporI18n.localize(if (visible) "隐藏 API Key" else "显示 API Key"),
            modifier = Modifier.size(20.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
    }
}

/** 弹层底部按钮组：左「取消」描边，右「确认」主色（与联网搜索页同一套 VaporButton）。 */
@Composable
private fun DialogButtons(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmText: String,
    confirmEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VaporButton(
            text = "取消",
            style = VaporButtonStyle.Ghost,
            onClick = onCancel,
            modifier = Modifier.weight(1f),
        )
        VaporButton(
            text = confirmText,
            enabled = confirmEnabled,
            onClick = onConfirm,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 弹层里的单行输入：小标签 + Vapor 输入框。 */
@Composable
private fun ProviderField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    password: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    error: Boolean = false,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        val interaction = rememberVaporInteractionSource()
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = label,
                modifier = Modifier.weight(1f),
                style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
                color = if (error) VaporColors.Error else VaporColors.TextTertiary,
                maxLines = 1,
            )
            if (actionLabel != null && onAction != null) {
                VaporText(
                    text = actionLabel,
                    modifier = Modifier
                        .vaporPressOverlay(interaction)
                        .vaporClickable(interaction, onClick = onAction)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
                    color = VaporColors.Primary,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        VaporTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            placeholder = placeholder,
            idleBorderColor = if (error) VaporColors.Error else VaporColors.Outline,
            textStyle = VaporType.BodySmall.copy(fontSize = 14.5.sp, lineHeight = 20.sp, color = VaporColors.OnSurface),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
}

/** 弹层标题行：标题 + 右侧关闭按钮。 */
@Composable
private fun SheetTitleRow(title: String, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        VaporText(
            text = title,
            modifier = Modifier.weight(1f),
            style = VaporType.SheetTitle.copy(fontSize = 22.sp, lineHeight = 28.sp),
            color = VaporColors.OnSurface,
        )
        VaporIconButton(
            icon = VaporIcons.Close,
            contentDescription = VaporI18n.localize("关闭"),
            onClick = onDismiss,
            tint = VaporColors.OnSurfaceVariant,
            iconSize = 20.dp,
        )
    }
}

/** 添加模型弹层：单行模型 ID 输入 + Vapor 按钮组。 */
@Composable
private fun GlassInputDialog(
    title: String,
    message: String?,
    placeholder: String,
    confirmText: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf("") }
    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
        ) {
            SheetTitleRow(title = title, onDismiss = onDismiss)
            if (!message.isNullOrBlank()) {
                VaporText(
                    text = message,
                    modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
                    style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
                    color = VaporColors.OnSurfaceVariant,
                )
            } else {
                Spacer(Modifier.height(12.dp))
            }
            VaporTextField(
                value = value,
                onValueChange = { value = it },
                placeholder = placeholder,
            )
            Spacer(Modifier.height(16.dp))
            DialogButtons(
                onCancel = onDismiss,
                onConfirm = { onConfirm(value) },
                confirmText = confirmText,
                confirmEnabled = value.isNotBlank(),
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** 编辑模型弹层：模型 ID（只读 + 复制）、模型名称、上下文长度 / 最大输出、能力多选胶囊与价格。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelEditDialog(
    model: ProviderModel,
    onSave: (ProviderModel) -> Unit,
    onDismiss: () -> Unit,
    onFetchPrice: (suspend () -> ProviderModel?)? = null,
) {
    var displayName by remember(model.modelId) { mutableStateOf(model.displayName) }
    var contextText by remember(model.modelId) {
        mutableStateOf(if (model.contextLength > 0) ModelDefaults.formatCompact(model.contextLength) else "")
    }
    var outputText by remember(model.modelId) {
        mutableStateOf(if (model.maxOutputTokens > 0) ModelDefaults.formatCompact(model.maxOutputTokens) else "")
    }
    var capabilities by remember(model.modelId) { mutableStateOf(model.capabilities) }
    var enabled by remember(model.modelId) { mutableStateOf(model.enabled) }
    var copied by remember(model.modelId) { mutableStateOf(false) }
    // 价格：每百万 tokens；留空表示未定价，缓存价留空按输入价计算。
    var inputPriceText by remember(model.modelId) {
        mutableStateOf(if (model.inputPrice > 0.0) ModelPricing.trimNumber(model.inputPrice) else "")
    }
    var outputPriceText by remember(model.modelId) {
        mutableStateOf(if (model.outputPrice > 0.0) ModelPricing.trimNumber(model.outputPrice) else "")
    }
    var cacheReadPriceText by remember(model.modelId) {
        mutableStateOf(if (model.cacheReadPrice > 0.0) ModelPricing.trimNumber(model.cacheReadPrice) else "")
    }
    var cacheWritePriceText by remember(model.modelId) {
        mutableStateOf(if (model.cacheWritePrice > 0.0) ModelPricing.trimNumber(model.cacheWritePrice) else "")
    }
    var currency by remember(model.modelId) {
        mutableStateOf(model.priceCurrency.ifBlank { ModelPricing.DEFAULT_CURRENCY })
    }
    var priceSource by remember(model.modelId) { mutableStateOf(model.priceSource) }
    var priceTouched by remember(model.modelId) { mutableStateOf(false) }
    var fetchingPrice by remember(model.modelId) { mutableStateOf(false) }
    var priceMessage by remember(model.modelId) { mutableStateOf<String?>(null) }
    var priceFailed by remember(model.modelId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    val contextValue = ModelDefaults.parseTokenCount(contextText)
    val outputValue = ModelDefaults.parseTokenCount(outputText)
    val contextInvalid = contextText.isNotBlank() && contextValue <= 0
    val outputInvalid = outputText.isNotBlank() && outputValue <= 0
    val inputPrice = ModelPricing.parseUserPrice(inputPriceText)
    val outputPrice = ModelPricing.parseUserPrice(outputPriceText)
    val cacheReadPrice = ModelPricing.parseUserPrice(cacheReadPriceText)
    val cacheWritePrice = ModelPricing.parseUserPrice(cacheWritePriceText)
    val inputPriceInvalid = inputPriceText.isNotBlank() && inputPrice == null
    val outputPriceInvalid = outputPriceText.isNotBlank() && outputPrice == null
    val cacheReadPriceInvalid = cacheReadPriceText.isNotBlank() && cacheReadPrice == null
    val cacheWritePriceInvalid = cacheWritePriceText.isNotBlank() && cacheWritePrice == null
    val priceInvalid = inputPriceInvalid || outputPriceInvalid || cacheReadPriceInvalid || cacheWritePriceInvalid

    fun priceFilter(value: String): String =
        value.filter { ch -> ch.isDigit() || ch == '.' || ch == '$' || ch == '¥' }

VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            SheetTitleRow(title = "编辑模型", onDismiss = onDismiss)
            Spacer(Modifier.height(2.dp))

            ModelPickGroupLabel(text = "基础信息", modifier = Modifier.padding(top = 4.dp))
            SettingsCard {
                SettingsSwitchRow(
                    title = "启用模型",
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp)) {
                VaporText(
                    text = "模型 ID",
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
                    color = VaporColors.TextTertiary,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    VaporTextField(
                        value = model.modelId,
                        onValueChange = {},
                        enabled = false,
                        modifier = Modifier.weight(1f),
                        textStyle = VaporType.BodySmall.copy(
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = VaporColors.OnSurfaceVariant,
                        ),
                    )
                    VaporTextButton(
                        text = if (copied) "已复制" else "复制",
                        onClick = {
                            clipboard.setText(AnnotatedString(model.modelId))
                            copied = true
                        },
                    )
                }
                Spacer(Modifier.height(12.dp))
                ProviderField(
                    label = "模型名称",
                    value = displayName,
                    onValueChange = { displayName = it },
                    placeholder = model.modelId,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        ProviderField(
                            label = "上下文长度",
                            value = contextText,
                            onValueChange = { value ->
                                contextText = value.filter { ch -> ch.isDigit() || ch == '.' || ch == 'k' || ch == 'K' || ch == 'm' || ch == 'M' }
                            },
                            placeholder = "如 128K / 1M",
                            error = contextInvalid,
                        )
                        VaporText(
                            text = when {
                                contextInvalid -> "格式无法识别，示例：128K、1M、200000"
                                contextValue > 0 -> "= $contextValue tokens"
                                else -> "用于上下文占比与自动压缩"
                            },
                            modifier = Modifier.padding(top = 5.dp),
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = if (contextInvalid) VaporColors.Error else VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ProviderField(
                            label = "最大输出",
                            value = outputText,
                            onValueChange = { value ->
                                outputText = value.filter { ch -> ch.isDigit() || ch == '.' || ch == 'k' || ch == 'K' || ch == 'm' || ch == 'M' }
                            },
                            placeholder = "如 16K",
                            error = outputInvalid,
                        )
                        VaporText(
                            text = when {
                                outputInvalid -> "格式无法识别"
                                outputValue > 0 -> "= $outputValue tokens"
                                else -> "留空表示不限制"
                            },
                            modifier = Modifier.padding(top = 5.dp),
                            style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                            color = if (outputInvalid) VaporColors.Error else VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            ModelPickGroupLabel(text = "模型能力", modifier = Modifier.padding(top = 4.dp))
            SettingsCard(contentPadding = PaddingValues(12.dp)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ModelCapabilities.options.forEach { option ->
                        val selected = option.id in capabilities
                        VaporChip(
                            text = option.label,
                            selected = selected,
                            small = true,
                            icon = if (selected) VaporIcons.Check else null,
                            onClick = {
                                capabilities = if (selected) capabilities - option.id else capabilities + option.id
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 2.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VaporText(
                    text = "价格（每百万 tokens）",
                    modifier = Modifier.weight(1f),
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.4.sp),
                    color = VaporColors.TextTertiary,
                )
                val priceInteraction = rememberVaporInteractionSource()
                VaporText(
                    text = if (fetchingPrice) "抓取中…" else "抓取价格",
                    modifier = Modifier
                        .vaporPressOverlay(priceInteraction, enabled = onFetchPrice != null && !fetchingPrice)
                        .vaporClickable(
                            interactionSource = priceInteraction,
                            enabled = onFetchPrice != null && !fetchingPrice,
                        ) {
                            val fetch = onFetchPrice ?: return@vaporClickable
                            scope.launch {
                                fetchingPrice = true
                                priceMessage = null
                                priceFailed = false
                                val remote = runCatching { fetch() }.getOrNull()
                                if (remote == null || !remote.price.isPriced) {
                                    priceMessage = "接口与公共目录都没有这个模型的价格，请手动填写"
                                    priceFailed = true
                                } else {
                                    inputPriceText = if (remote.inputPrice > 0.0) ModelPricing.trimNumber(remote.inputPrice) else ""
                                    outputPriceText = if (remote.outputPrice > 0.0) ModelPricing.trimNumber(remote.outputPrice) else ""
                                    cacheReadPriceText = if (remote.cacheReadPrice > 0.0) ModelPricing.trimNumber(remote.cacheReadPrice) else ""
                                    cacheWritePriceText = if (remote.cacheWritePrice > 0.0) ModelPricing.trimNumber(remote.cacheWritePrice) else ""
                                    currency = remote.priceCurrency.ifBlank { ModelPricing.DEFAULT_CURRENCY }
                                    priceSource = remote.priceSource
                                    priceTouched = false
                                    priceMessage = "已抓取（来源：${PriceSources.label(remote.priceSource)}），确认后点保存"
                                }
                                fetchingPrice = false
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    style = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
                    color = if (fetchingPrice || onFetchPrice == null) VaporColors.TextTertiary else VaporColors.Primary,
                    maxLines = 1,
                )
            }
            SettingsCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        ProviderField(
                            label = "输入",
                            value = inputPriceText,
                            onValueChange = { value ->
                                inputPriceText = priceFilter(value)
                                priceTouched = true
                            },
                            placeholder = "如 3",
                            error = inputPriceInvalid,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ProviderField(
                            label = "输出",
                            value = outputPriceText,
                            onValueChange = { value ->
                                outputPriceText = priceFilter(value)
                                priceTouched = true
                            },
                            placeholder = "如 15",
                            error = outputPriceInvalid,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        ProviderField(
                            label = "缓存读",
                            value = cacheReadPriceText,
                            onValueChange = { value ->
                                cacheReadPriceText = priceFilter(value)
                                priceTouched = true
                            },
                            placeholder = "留空按输入价",
                            error = cacheReadPriceInvalid,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        ProviderField(
                            label = "缓存写",
                            value = cacheWritePriceText,
                            onValueChange = { value ->
                                cacheWritePriceText = priceFilter(value)
                                priceTouched = true
                            },
                            placeholder = "留空按输入价",
                            error = cacheWritePriceInvalid,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("USD", "CNY").forEach { code ->
                        VaporChip(
                            text = ModelPricing.currencySymbol(code),
                            selected = currency.equals(code, ignoreCase = true),
                            small = true,
                            icon = if (currency.equals(code, ignoreCase = true)) VaporIcons.Check else null,
                            onClick = { currency = code },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    VaporText(
                        text = "来源：${PriceSources.label(priceSource)}",
                        style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
                VaporText(
                    text = when {
                        priceInvalid -> "价格格式无法识别，示例：3、0.15、0.000003（每 token）"
                        else -> "留空表示未定价"
                    },
                    modifier = Modifier.padding(top = 8.dp),
                    style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                    color = if (priceInvalid) VaporColors.Error else VaporColors.TextTertiary,
                    maxLines = 2,
                )
                priceMessage?.let { message ->
                    VaporText(
                        text = message,
                        modifier = Modifier.padding(top = 4.dp),
                        style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                        color = if (priceFailed) VaporColors.Error else VaporColors.OnSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            DialogButtons(
                onCancel = onDismiss,
                onConfirm = {
                    val resolvedSource = when {
                        (inputPrice ?: 0.0) <= 0.0 && (outputPrice ?: 0.0) <= 0.0 -> ""
                        priceTouched -> PriceSources.MANUAL
                        else -> priceSource.ifBlank { PriceSources.MANUAL }
                    }
                    onSave(
                        model.copy(
                            enabled = enabled,
                            displayName = displayName.trim(),
                            contextLength = contextValue,
                            maxOutputTokens = outputValue,
                            capabilities = ModelCapabilities.normalize(capabilities),
                            inputPrice = inputPrice ?: 0.0,
                            outputPrice = outputPrice ?: 0.0,
                            cacheReadPrice = cacheReadPrice ?: 0.0,
                            cacheWritePrice = cacheWritePrice ?: 0.0,
                            priceCurrency = currency,
                            priceSource = resolvedSource,
                        ),
                    )
                },
                confirmText = "保存",
                confirmEnabled = !contextInvalid && !outputInvalid && !priceInvalid,
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** 自定义请求头弹层：逐行编辑 名称 → 值，保存后写回 ProviderProfile.customHeaders。 */
@Composable
private fun CustomHeadersDialog(
    headers: Map<String, String>,
    onSave: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    data class HeaderDraft(val id: Long, val name: String, val value: String)

    var drafts by remember {
        mutableStateOf(
            headers.entries.mapIndexed { index, entry -> HeaderDraft(index.toLong(), entry.key, entry.value) }
                .ifEmpty { listOf(HeaderDraft(0L, "", "")) },
        )
    }

    VaporSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            SheetTitleRow(title = "自定义请求头", onDismiss = onDismiss)
            Spacer(Modifier.height(14.dp))
            drafts.forEach { draft ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ProviderField(
                        label = "名称",
                        value = draft.name,
                        onValueChange = { value ->
                            drafts = drafts.map { if (it.id == draft.id) it.copy(name = value) else it }
                        },
                        placeholder = "X-Title",
                        modifier = Modifier.weight(1f),
                    )
                    ProviderField(
                        label = "值",
                        value = draft.value,
                        onValueChange = { value ->
                            drafts = drafts.map { if (it.id == draft.id) it.copy(value = value) else it }
                        },
                        placeholder = "Vapor",
                        modifier = Modifier.weight(1.3f),
                    )
                    VaporIconButton(
                        icon = Icons.Outlined.DeleteOutline,
                        contentDescription = VaporI18n.localize("删除请求头 ${draft.name}"),
                        onClick = {
                            drafts = if (drafts.size == 1) {
                                listOf(HeaderDraft(0L, "", ""))
                            } else {
                                drafts.filterNot { it.id == draft.id }
                            }
                        },
                        modifier = Modifier.padding(top = 21.dp),
                        tint = VaporColors.TextTertiary,
                        buttonSize = 36.dp,
                        iconSize = 18.dp,
                    )
                }
            }
            VaporTextButton(
                text = "+ 添加请求头",
                onClick = {
                    val id = (drafts.maxOfOrNull { it.id } ?: -1L) + 1L
                    drafts = drafts + HeaderDraft(id, "", "")
                },
            )
            Spacer(Modifier.height(14.dp))
            DialogButtons(
                onCancel = onDismiss,
                onConfirm = {
                    val cleaned = LinkedHashMap<String, String>()
                    drafts.forEach { draft ->
                        val key = draft.name.trim()
                        val value = draft.value.trim()
                        if (key.isNotEmpty() && value.isNotEmpty()) cleaned[key] = value
                    }
                    onSave(cleaned)
                },
                confirmText = "保存",
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}
