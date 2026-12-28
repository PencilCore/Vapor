// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.i18n.VaporLanguage
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 费用展示币种：用量统计页、聊天框上下文面板与工具输出共用同一套口径。
 *
 * - 默认币种按界面语言分配：简体 / 繁體中文 → CNY，其余语言 → USD；
 * - 用户手动改过就记住：在用量页点币种或设置 → 显示币种里选过之后，改界面语言也不再跟随；
 * - 只影响展示：模型价格仍按各自保存的币种（[ModelPrice.currency]）存储，不改写；
 * - 汇率：USD ↔ CNY 联网获取并缓存在本机（24 小时过期），失败时沿用上次汇率，
 *   从未拿到过实时汇率时用兜底参考汇率 [FALLBACK_USD_CNY]。
 */
object DisplayCurrency {
    /** 自动：按界面语言分配默认币种（用户没手动改过）。 */
    const val AUTO = ""
    const val USD = "USD"
    const val CNY = "CNY"

    /** 手动可选的展示币种（按用量页币种切换的显示顺序）。 */
    val manualOptions: List<String> = listOf(CNY, USD)

    /** 从未获取到实时汇率时的兜底参考汇率：1 USD ≈ 7.2 CNY。 */
    const val FALLBACK_USD_CNY = 7.2

    private const val PREFS_NAME = "vapor_currency"
    private const val KEY_PREFERENCE = "display_currency"
    private const val KEY_RATE = "usd_cny_rate"
    private const val KEY_RATE_AT = "usd_cny_rate_at"

    private const val RATE_TTL_MS = 24 * 60 * 60 * 1000L

    /** 汇率来源（按顺序尝试）：open.er-api.com → jsDelivr currency-api。 */
    private const val RATE_URL_PRIMARY = "https://open.er-api.com/v6/latest/USD"
    private const val RATE_URL_FALLBACK = "https://cdn.jsdelivr.net/npm/@fawazahmed0/currency-api@latest/v1/currencies/usd.json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private var appContext: Context? = null

    /** 用户的显式选择：[AUTO] = 跟随界面语言（默认）；[USD] / [CNY] = 用户手动改过。 */
    var preference by mutableStateOf(AUTO)
        private set

    /** 当前用于换算的汇率：1 USD 折合多少 CNY。 */
    var usdToCny by mutableStateOf(FALLBACK_USD_CNY)
        private set

    /** 上次成功获取汇率的时间（毫秒）；0 表示还没拿到过实时汇率（当前 [usdToCny] 是兜底值或旧缓存）。 */
    var rateUpdatedAt by mutableStateOf(0L)
        private set

    /** 是否正在联网刷新汇率。 */
    var refreshing by mutableStateOf(false)
        private set

    /** 当前生效的展示币种（读 Compose 状态：改语言或手动切换后界面自动重组）。 */
    val active: String
        get() = resolveDisplayCurrency(preference, VaporI18n.effectiveLanguage)

    /** 用户是否手动改过币种（false = 跟随界面语言）。 */
    val isManual: Boolean get() = normalizeDisplayCurrencyPreference(preference) != AUTO

    /** 进程启动时（VaporApplication.onCreate）装载已保存的币种偏好与汇率缓存。 */
    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val prefs = runCatching { ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
        preference = normalizeDisplayCurrencyPreference(prefs?.getString(KEY_PREFERENCE, null))
        val cachedRate = prefs?.getString(KEY_RATE, null)?.toDoubleOrNull()
        val cachedAt = prefs?.getLong(KEY_RATE_AT, 0L) ?: 0L
        if (cachedRate != null && cachedRate.isFinite() && cachedRate > 0.0) {
            usdToCny = cachedRate
            rateUpdatedAt = cachedAt
        }
    }

    /**
     * 手动切换展示币种：传 "CNY" / "USD" 记为「用户手动改过」并持久化；
     * 传 null / "" / "auto" 恢复跟随界面语言。
     */
    fun select(code: String?) {
        val next = normalizeDisplayCurrencyPreference(code)
        if (next == preference) return
        preference = next
        persist { it.putString(KEY_PREFERENCE, next) }
    }

    /**
     * 需要时联网刷新 USD→CNY 汇率：缓存未过期（[RATE_TTL_MS]）直接跳过，[force] 强制刷新。
     * 全部来源都失败时保持现有汇率不变（有缓存用缓存，没有用兜底值）；返回是否刷新成功。
     */
    suspend fun refreshRateIfStale(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && rateUpdatedAt > 0L && now - rateUpdatedAt in 0 until RATE_TTL_MS) return@withContext false
        if (refreshing) return@withContext false
        refreshing = true
        try {
            val rate = fetchUsdCnyRate() ?: return@withContext false
            usdToCny = rate
            rateUpdatedAt = now
            persist {
                it.putString(KEY_RATE, rate.toString())
                it.putLong(KEY_RATE_AT, now)
            }
            true
        } finally {
            refreshing = false
        }
    }

    private fun persist(block: (SharedPreferences.Editor) -> Unit) {
        val ctx = appContext ?: return
        runCatching {
            val editor = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            block(editor)
            editor.apply()
        }
    }

    private fun fetchUsdCnyRate(): Double? {
        getJson(RATE_URL_PRIMARY)?.let { body -> parseUsdCnyRate(body)?.let { return it } }
        getJson(RATE_URL_FALLBACK)?.let { body -> parseUsdCnyFallbackRate(body)?.let { return it } }
        return null
    }

    private fun getJson(url: String): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "vapor-agent/1.0")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    }.getOrNull()
}

/** 按界面语言分配的默认展示币种：简体 / 繁體中文 → CNY，其余语言 → USD。 */
internal fun defaultDisplayCurrency(language: VaporLanguage): String = when (language) {
    VaporLanguage.ZH, VaporLanguage.ZH_HANT -> DisplayCurrency.CNY
    else -> DisplayCurrency.USD
}

/** 规范化币种偏好：CNY / RMB / ¥ → CNY，USD / $ → USD，其余（含 null、auto）→ 跟随语言 [DisplayCurrency.AUTO]。 */
internal fun normalizeDisplayCurrencyPreference(code: String?): String = when (code?.trim()?.uppercase(Locale.ROOT)) {
    "CNY", "RMB", "¥" -> DisplayCurrency.CNY
    "USD", "$" -> DisplayCurrency.USD
    else -> DisplayCurrency.AUTO
}

/** 实际展示币种：用户手动选过（CNY / USD）就用户优先；否则按界面语言分配默认币种。 */
internal fun resolveDisplayCurrency(preference: String?, language: VaporLanguage): String {
    val manual = normalizeDisplayCurrencyPreference(preference)
    return if (manual == DisplayCurrency.AUTO) defaultDisplayCurrency(language) else manual
}

/** 换算说明文案：如「按 1 USD ≈ ¥6.71 换算」；从未联网拿到过实时汇率时用「参考汇率」措辞。 */
internal fun exchangeRateNote(usdToCny: Double, fetched: Boolean): String {
    val rateText = ModelPricing.currencySymbol(DisplayCurrency.CNY) + String.format(Locale.US, "%.2f", usdToCny)
    return if (fetched) "按 1 USD ≈ $rateText 换算" else "按参考汇率 1 USD ≈ $rateText 换算"
}

/** 设置页「显示币种」选项：跟随语言 / 人民币 / 美元。 */
internal val DISPLAY_CURRENCY_OPTION_LABELS: List<String> = listOf("跟随语言", "人民币 (¥)", "美元 ($)")

/** 与 [DISPLAY_CURRENCY_OPTION_LABELS] 一一对应的偏好值：AUTO / CNY / USD。 */
internal val DISPLAY_CURRENCY_OPTION_CODES: List<String> =
    listOf(DisplayCurrency.AUTO, DisplayCurrency.CNY, DisplayCurrency.USD)

/** 当前偏好对应选项表里的下标（未知值按「跟随语言」处理）。 */
internal fun displayCurrencyOptionIndex(preference: String?): Int {
    val target = normalizeDisplayCurrencyPreference(preference)
    return DISPLAY_CURRENCY_OPTION_CODES.indexOf(target).coerceAtLeast(0)
}

/** 设置行右侧的当前值文案：只显示币种名，不带符号。 */
internal fun displayCurrencyOptionLabel(preference: String?): String = when (displayCurrencyOptionIndex(preference)) {
    1 -> "人民币"
    2 -> "美元"
    else -> "跟随语言"
}

/** 解析 open.er-api.com 的汇率返回：`{"result":"success","rates":{"CNY":7.12,...}}`。 */
internal fun parseUsdCnyRate(body: String): Double? = runCatching {
    val root = currencyJson.parseToJsonElement(body) as? JsonObject ?: return null
    val result = (root["result"] as? JsonPrimitive)?.contentOrNull
    if (result != null && result != "success") return null
    val rates = root["rates"] as? JsonObject ?: return null
    (rates["CNY"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
}.getOrNull()?.takeIf { it.isFinite() && it > 0.0 }

/** 解析 jsDelivr currency-api 的汇率返回：`{"date":"...","usd":{"cny":7.12,...}}`。 */
internal fun parseUsdCnyFallbackRate(body: String): Double? = runCatching {
    val root = currencyJson.parseToJsonElement(body) as? JsonObject ?: return null
    val table = root["usd"] as? JsonObject ?: return null
    (table["cny"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
}.getOrNull()?.takeIf { it.isFinite() && it > 0.0 }

private val currencyJson = Json { ignoreUnknownKeys = true; isLenient = true }