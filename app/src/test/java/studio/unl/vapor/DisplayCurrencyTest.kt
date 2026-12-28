// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.i18n.VaporLanguage

/** 费用展示币种：按语言分配默认币种、手动覆盖、USD ↔ CNY 换算与汇率解析。 */
class DisplayCurrencyTest {

    @After
    fun tearDown() {
        DisplayCurrency.select(null)
        VaporI18n.selectLanguage(VaporLanguage.ZH)
    }

    @Test
    fun defaultCurrencyFollowsLanguage() {
        assertEquals("CNY", defaultDisplayCurrency(VaporLanguage.ZH))
        assertEquals("CNY", defaultDisplayCurrency(VaporLanguage.ZH_HANT))
        assertEquals("USD", defaultDisplayCurrency(VaporLanguage.EN))
        assertEquals("USD", defaultDisplayCurrency(VaporLanguage.JA))
        assertEquals("USD", defaultDisplayCurrency(VaporLanguage.KO))
        assertEquals("USD", defaultDisplayCurrency(VaporLanguage.ES))
    }

    @Test
    fun manualPreferenceOverridesLanguageDefault() {
        // 没手动改过：跟随界面语言
        assertEquals("CNY", resolveDisplayCurrency(DisplayCurrency.AUTO, VaporLanguage.ZH))
        assertEquals("USD", resolveDisplayCurrency(DisplayCurrency.AUTO, VaporLanguage.EN))
        // 手动选过：改语言也不再跟随
        assertEquals("USD", resolveDisplayCurrency("USD", VaporLanguage.ZH))
        assertEquals("CNY", resolveDisplayCurrency("CNY", VaporLanguage.EN))
        // 无效值按「跟随语言」处理
        assertEquals("CNY", resolveDisplayCurrency("EUR", VaporLanguage.ZH))
        assertEquals("CNY", resolveDisplayCurrency(null, VaporLanguage.ZH))
    }

    @Test
    fun preferenceNormalizationAcceptsCommonAliases() {
        assertEquals("CNY", normalizeDisplayCurrencyPreference("cny"))
        assertEquals("CNY", normalizeDisplayCurrencyPreference("RMB"))
        assertEquals("CNY", normalizeDisplayCurrencyPreference("¥"))
        assertEquals("USD", normalizeDisplayCurrencyPreference("usd"))
        assertEquals("USD", normalizeDisplayCurrencyPreference("$"))
        assertEquals(DisplayCurrency.AUTO, normalizeDisplayCurrencyPreference(""))
        assertEquals(DisplayCurrency.AUTO, normalizeDisplayCurrencyPreference("auto"))
        assertEquals(DisplayCurrency.AUTO, normalizeDisplayCurrencyPreference(null))
    }

    @Test
    fun activeCurrencyFollowsLanguageUntilManuallyChanged() {
        VaporI18n.selectLanguage(VaporLanguage.ZH)
        DisplayCurrency.select(null)
        assertEquals("CNY", DisplayCurrency.active)
        assertFalse(DisplayCurrency.isManual)

        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("USD", DisplayCurrency.active)

        // 用户手动切成 CNY：之后改语言也保持 CNY
        DisplayCurrency.select("CNY")
        assertTrue(DisplayCurrency.isManual)
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("CNY", DisplayCurrency.active)
        VaporI18n.selectLanguage(VaporLanguage.ZH)
        assertEquals("CNY", DisplayCurrency.active)

        // 恢复跟随语言
        DisplayCurrency.select(null)
        assertFalse(DisplayCurrency.isManual)
        VaporI18n.selectLanguage(VaporLanguage.EN)
        assertEquals("USD", DisplayCurrency.active)
    }

    @Test
    fun convertBetweenUsdAndCny() {
        assertEquals(70.0, ModelPricing.convert(10.0, "USD", "CNY", 7.0), 1e-9)
        assertEquals(10.0, ModelPricing.convert(70.0, "CNY", "USD", 7.0), 1e-9)
        // 同币种原样返回；币种别名归一（RMB / ¥ 等价于 CNY）
        assertEquals(12.34, ModelPricing.convert(12.34, "CNY", "¥", 7.0), 1e-9)
        assertEquals(70.0, ModelPricing.convert(10.0, "USD", "RMB", 7.0), 1e-9)
        // 汇率无效或不支持的币种不换算
        assertEquals(10.0, ModelPricing.convert(10.0, "USD", "CNY", 0.0), 1e-9)
        assertEquals(10.0, ModelPricing.convert(10.0, "USD", "CNY", Double.NaN), 1e-9)
        assertEquals(10.0, ModelPricing.convert(10.0, "EUR", "CNY", 7.0), 1e-9)
    }

    @Test
    fun convertTotalsMergesMixedCurrenciesIntoDisplayCurrency() {
        val mixed = mapOf("USD" to 10.0, "CNY" to 20.0)
        assertEquals(90.0, ModelPricing.convertTotals(mixed, "CNY", 7.0)!!, 1e-9)
        assertEquals(10.0 + 20.0 / 7.0, ModelPricing.convertTotals(mixed, "USD", 7.0)!!, 1e-9)
        assertNull(ModelPricing.convertTotals(emptyMap(), "CNY", 7.0))

        assertTrue(ModelPricing.needsConversion(mixed, "CNY"))
        assertTrue(ModelPricing.needsConversion(mixed, "USD"))
        assertFalse(ModelPricing.needsConversion(mapOf("CNY" to 20.0), "CNY"))
        assertFalse(ModelPricing.needsConversion(emptyMap(), "CNY"))
    }

    @Test
    fun unitSummaryConvertsToDisplayCurrencyWhenDifferent() {
        val price = ModelPrice(input = 3.0, output = 15.0, currency = "USD")
        // 不传展示币种：保持原币种
        assertEquals("输入 \$3/M · 输出 \$15/M", ModelPricing.unitSummary(price))
        // 展示币种与价格币种相同：不换算
        assertEquals("输入 \$3/M · 输出 \$15/M", ModelPricing.unitSummary(price, "USD", 7.0))
        // 换算到 CNY：3 × 7 = 21，15 × 7 = 105
        assertEquals("输入 ¥21/M · 输出 ¥105/M", ModelPricing.unitSummary(price, "CNY", 7.0))
        // 不支持的展示币种：仍按原币种展示
        assertEquals("输入 \$3/M · 输出 \$15/M", ModelPricing.unitSummary(price, "EUR", 7.0))
        assertEquals("未定价", ModelPricing.unitSummary(null, "CNY", 7.0))
    }

    @Test
    fun exchangeRateNoteMentionsReferenceWhenRateNeverFetched() {
        assertEquals("按 1 USD ≈ ¥7.00 换算", exchangeRateNote(7.0, fetched = true))
        assertEquals("按参考汇率 1 USD ≈ ¥7.00 换算", exchangeRateNote(7.0, fetched = false))
    }

    @Test
    fun currencyOptionSheetIndexAndLabelMatchPreference() {
        assertEquals(0, displayCurrencyOptionIndex(DisplayCurrency.AUTO))
        assertEquals(1, displayCurrencyOptionIndex("CNY"))
        assertEquals(2, displayCurrencyOptionIndex("usd"))
        assertEquals(0, displayCurrencyOptionIndex("unknown"))

        assertEquals("跟随语言", displayCurrencyOptionLabel(""))
        assertEquals("人民币", displayCurrencyOptionLabel("CNY"))
        assertEquals("美元", displayCurrencyOptionLabel("USD"))
    }

    @Test
    fun parseExchangeRateResponses() {
        val primary = """{"result":"success","provider":"https://www.exchangerate-api.com","base_code":"USD","rates":{"USD":1,"CNY":6.7124}}"""
        assertEquals(6.7124, parseUsdCnyRate(primary)!!, 1e-9)
        assertNull(parseUsdCnyRate("""{"result":"error-type","rates":{"CNY":6.7}}"""))
        assertNull(parseUsdCnyRate("""{"result":"success","rates":{"CNY":0}}"""))
        assertNull(parseUsdCnyRate("not json"))

        val fallback = """{"date":"2026-12-22","usd":{"1inch":20.7,"cny":6.7075}}"""
        assertEquals(6.7075, parseUsdCnyFallbackRate(fallback)!!, 1e-9)
        assertNull(parseUsdCnyFallbackRate("""{"date":"2026-12-22","usd":{}}"""))
        assertNull(parseUsdCnyFallbackRate(""))
    }
}