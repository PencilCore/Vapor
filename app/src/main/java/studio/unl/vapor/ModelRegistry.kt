// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 公共模型目录（models.dev）里的一条模型元数据（参考常见模型数据字段划分）。 */
data class RegistryModel(
    val contextLength: Int = 0,
    val maxOutputTokens: Int = 0,
    val capabilities: List<String> = emptyList(),
    /** 目录里的价格（每百万 tokens，USD）；0 表示目录没给。 */
    val inputPrice: Double = 0.0,
    val outputPrice: Double = 0.0,
    val cacheReadPrice: Double = 0.0,
    val cacheWritePrice: Double = 0.0,
) {
    val hasPrice: Boolean get() = inputPrice > 0.0 || outputPrice > 0.0
}

/**
 * 自动获取上下文长度用的公共模型目录。
 *
 * 很多 OpenAI 兼容网关的 /models 只返回 `{id, object, created, owned_by}`，拿不到上下文长度；
 * 内置公共目录（models.dev）做兜底的常见做法：
 * 下载 `https://models.dev/api.json` 并按模型 ID 匹配 limit.context / limit.output 与能力标签。
 * 结果缓存 24 小时；网络失败时退回旧缓存，匹配不到则保持原值（仍可在模型编辑里手动填写）。
 */
object ModelRegistry {
    private const val PREFS = "vapor_model_registry"
    private const val KEY_JSON = "catalog_json"
    private const val KEY_TIME = "catalog_time"
    private const val TTL_MS = 24L * 60L * 60L * 1000L
    private const val CATALOG_URL = "https://models.dev/api.json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    private var cache: Map<String, RegistryModel>? = null

    /** 读取目录：内存缓存 → 24h 内的本地缓存 → 联网下载；全部失败返回空表。 */
    suspend fun load(context: Context): Map<String, RegistryModel> = withContext(Dispatchers.IO) {
        cache?.let { return@withContext it }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val savedTime = prefs.getLong(KEY_TIME, 0L)
        val savedRaw = prefs.getString(KEY_JSON, null)
        if (savedRaw != null && now - savedTime in 0..TTL_MS) {
            parseCached(savedRaw)?.takeIf { it.isNotEmpty() }?.let {
                cache = it
                return@withContext it
            }
        }
        val downloaded = runCatching {
            val request = Request.Builder().url(CATALOG_URL).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                response.body?.string().orEmpty()
            }
        }.getOrNull()
        if (!downloaded.isNullOrBlank()) {
            val parsed = parseCatalog(downloaded)
            if (parsed != null && parsed.isNotEmpty()) {
                // 原目录约 7MB，只缓存解析后的精简表（模型 ID → 上下文/输出/能力）
                prefs.edit().putString(KEY_JSON, encodeCatalog(parsed)).putLong(KEY_TIME, now).apply()
                cache = parsed
                return@withContext parsed
            }
        }
        // 联网失败：过期缓存也先拿来用
        savedRaw?.let { parseCached(it) }?.takeIf { it.isNotEmpty() }?.let {
            cache = it
            return@withContext it
        }
        emptyMap()
    }

    private fun encodeCatalog(map: Map<String, RegistryModel>): String {
        val root = JsonObject(
            map.mapValues { (_, meta) ->
                JsonObject(
                    mapOf(
                        "c" to JsonPrimitive(meta.contextLength),
                        "o" to JsonPrimitive(meta.maxOutputTokens),
                        "k" to JsonArray(meta.capabilities.map { JsonPrimitive(it) }),
                        "i" to JsonPrimitive(meta.inputPrice),
                        "p" to JsonPrimitive(meta.outputPrice),
                        "r" to JsonPrimitive(meta.cacheReadPrice),
                        "w" to JsonPrimitive(meta.cacheWritePrice),
                    ),
                )
            },
        )
        return root.toString()
    }

    private fun parseCached(raw: String): Map<String, RegistryModel>? {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val out = HashMap<String, RegistryModel>(root.size)
        for ((key, element) in root) {
            val obj = element as? JsonObject ?: continue
            val caps = (obj["k"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            out[key] = RegistryModel(
                contextLength = (obj["c"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0,
                maxOutputTokens = (obj["o"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0,
                capabilities = caps,
                inputPrice = (obj["i"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0,
                outputPrice = (obj["p"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0,
                cacheReadPrice = (obj["r"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0,
                cacheWritePrice = (obj["w"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0,
            )
        }
        return out
    }

    /** 用目录里的数据补齐模型缺失的上下文长度 / 最大输出 / 能力 / 价格；用户已填的字段保持不变。 */
    fun enrichModels(models: List<ProviderModel>, registry: Map<String, RegistryModel>): List<ProviderModel> {
        if (registry.isEmpty()) return models
        return models.map { local ->
            val meta = lookup(registry, local.modelId) ?: return@map local
            val fillsPrice = !local.price.isPriced && meta.hasPrice
            local.copy(
                contextLength = if (local.contextLength > 0) local.contextLength else meta.contextLength,
                maxOutputTokens = if (local.maxOutputTokens > 0) local.maxOutputTokens else meta.maxOutputTokens,
                capabilities = if (local.capabilities.isNotEmpty()) local.capabilities else meta.capabilities,
                inputPrice = if (local.inputPrice > 0.0) local.inputPrice else meta.inputPrice,
                outputPrice = if (local.outputPrice > 0.0) local.outputPrice else meta.outputPrice,
                cacheReadPrice = if (local.cacheReadPrice > 0.0) local.cacheReadPrice else meta.cacheReadPrice,
                cacheWritePrice = if (local.cacheWritePrice > 0.0) local.cacheWritePrice else meta.cacheWritePrice,
                priceCurrency = if (local.price.isPriced) local.priceCurrency else ModelPricing.DEFAULT_CURRENCY,
                priceSource = if (local.price.isPriced) local.priceSource else if (fillsPrice) PriceSources.CATALOG else local.priceSource,
            )
        }
    }

    private fun lookup(registry: Map<String, RegistryModel>, modelId: String): RegistryModel? {
        val raw = modelId.trim().lowercase()
        if (raw.isEmpty()) return null
        registry[raw]?.let { return it }
        val afterSlash = raw.substringAfterLast('/')
        if (afterSlash != raw) registry[afterSlash]?.let { return it }
        val beforeColon = raw.substringBefore(':')
        if (beforeColon != raw) registry[beforeColon]?.let { return it }
        return null
    }

    private fun parseCatalog(raw: String): Map<String, RegistryModel>? {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val result = HashMap<String, RegistryModel>()
        for ((_, providerElement) in root) {
            val models = (providerElement as? JsonObject)?.get("models") as? JsonObject ?: continue
            for ((mapKey, modelElement) in models) {
                val obj = modelElement as? JsonObject ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: mapKey
                val limit = obj["limit"] as? JsonObject
                val context = (limit?.get("context") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
                val output = (limit?.get("output") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
                val caps = mutableListOf<String>()
                fun truthy(key: String): Boolean =
                    (obj[key] as? JsonPrimitive)?.contentOrNull?.lowercase() in setOf("true", "1", "yes")
                if (truthy("reasoning")) caps.add(ModelCapabilities.REASONING)
                if (truthy("tool_call")) caps.add(ModelCapabilities.TOOLS)
                val inputModalities = (obj["modalities"] as? JsonObject)?.get("input") as? JsonArray
                val hasImage = inputModalities?.any { (it as? JsonPrimitive)?.contentOrNull == "image" } == true
                if (hasImage) caps.add(ModelCapabilities.VISION)
                // models.dev 的 cost 是「每百万 tokens 的美元价」，与本地价格口径一致。
                val cost = obj["cost"] as? JsonObject
                fun costOf(key: String): Double =
                    (cost?.get(key) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it > 0.0 } ?: 0.0
                val meta = RegistryModel(
                    contextLength = context.coerceAtLeast(0),
                    maxOutputTokens = output.coerceAtLeast(0),
                    capabilities = ModelCapabilities.normalize(caps),
                    inputPrice = costOf("input"),
                    outputPrice = costOf("output"),
                    cacheReadPrice = costOf("cache_read"),
                    cacheWritePrice = costOf("cache_write"),
                )
                if (meta.contextLength <= 0 && meta.maxOutputTokens <= 0 && meta.capabilities.isEmpty() && !meta.hasPrice) continue
                put(result, id.lowercase(), meta)
                put(result, mapKey.lowercase(), meta)
                if (id.contains('/')) put(result, id.substringAfterLast('/').lowercase(), meta)
            }
        }
        return result
    }

    private fun put(target: MutableMap<String, RegistryModel>, key: String, meta: RegistryModel) {
        if (key.isBlank()) return
        val prev = target[key]
        target[key] = if (prev == null) {
            meta
        } else {
            RegistryModel(
                contextLength = if (prev.contextLength > 0) prev.contextLength else meta.contextLength,
                maxOutputTokens = if (prev.maxOutputTokens > 0) prev.maxOutputTokens else meta.maxOutputTokens,
                capabilities = (prev.capabilities + meta.capabilities).distinct(),
                inputPrice = if (prev.inputPrice > 0.0) prev.inputPrice else meta.inputPrice,
                outputPrice = if (prev.outputPrice > 0.0) prev.outputPrice else meta.outputPrice,
                cacheReadPrice = if (prev.cacheReadPrice > 0.0) prev.cacheReadPrice else meta.cacheReadPrice,
                cacheWritePrice = if (prev.cacheWritePrice > 0.0) prev.cacheWritePrice else meta.cacheWritePrice,
            )
        }
    }
}