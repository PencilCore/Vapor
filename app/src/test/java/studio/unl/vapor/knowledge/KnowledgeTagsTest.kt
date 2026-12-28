// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class KnowledgeTagsTest {
    private val ledger = BuiltinTags.ledger

    private fun entry(amount: String, category: String, time: String, merchant: String = "", id: String = "e-${amount}-$category") = KbEntry(
        id = id,
        tagId = ledger.id,
        fields = buildMap {
            put("amount", amount)
            put("category", category)
            if (time.isNotBlank()) put("time", time)
            if (merchant.isNotBlank()) put("merchant", merchant)
        },
        createdAt = TagFormat.parseDateMillis(time) ?: System.currentTimeMillis(),
    )

    private fun millisOf(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply {
            set(year, month - 1, day, hour, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun builtinLedgerTemplateCoversRequestedFields() {
        val keys = ledger.fields.map { it.key }
        assertEquals(listOf("amount", "merchant", "content", "category", "location", "time"), keys)
        assertEquals("金额", ledger.field("amount")!!.label)
        assertTrue(ledger.field("amount")!!.required)
        assertEquals("元", ledger.field("amount")!!.unit)
        assertEquals(TagField.TYPE_ENUM, ledger.field("category")!!.type)
        assertTrue(ledger.compactSchema().contains("金额(amount:number 元 required)"))
    }

    @Test
    fun formatsMoneyAndNumbers() {
        assertEquals(25.0, TagFormat.parseNumber("¥25.00元")!!, 0.0001)
        assertEquals(12.5, TagFormat.parseNumber("12.5")!!, 0.0001)
        assertNull(TagFormat.parseNumber("没有数字"))
        assertEquals("¥25", TagFormat.formatNumberWithUnit(25.0, "元"))
        assertEquals("¥12.50", TagFormat.formatNumberWithUnit(12.5, "元"))
        assertEquals("72.5 kg", TagFormat.formatNumberWithUnit(72.5, "kg"))
        assertEquals("25", TagFormat.normalizeNumber("￥25.00"))
    }

    @Test
    fun headlineFollowsTemplateOrderAndFormatting() {
        val line = TagFormat.headline(
            ledger,
            mapOf("amount" to "25", "merchant" to "麦当劳", "content" to "午饭", "category" to "餐饮", "location" to "徐汇"),
        )
        assertEquals("¥25 · 麦当劳 · 午饭 · 餐饮", line)
        val withLocation = TagFormat.headline(
            ledger,
            mapOf("amount" to "25", "category" to "餐饮", "location" to "徐汇"),
        )
        assertEquals("¥25 · 餐饮 · 徐汇", withLocation)
    }

    @Test
    fun parsesDates() {
        val time = TagFormat.parseDateMillis("2026-12-20 12:10")
        assertNotNull(time)
        assertEquals("2026-12-20 12:10", TagFormat.formatTime(time!!, "yyyy-MM-dd HH:mm"))
        assertNull(TagFormat.parseDateMillis("昨天"))
    }

    @Test
    fun tagFieldsRoundTripJson() {
        val json = fieldsToJson(ledger.fields)
        val back = fieldsFromJson(json)
        assertEquals(ledger.fields.size, back.size)
        assertEquals("amount", back[0].key)
        assertEquals("元", back[0].unit)
        assertEquals(ledger.field("category")!!.options, back.first { it.key == "category" }.options)
        assertEquals(TagField.TYPE_ENUM, back.first { it.key == "category" }.type)
    }

    @Test
    fun parsesFieldsArgumentFromToolJson() {
        val raw = """
            {"name":"体重","fields":[{"label":"体重","key":"weight","type":"number","unit":"kg","required":true},{"label":"日期","key":"date","type":"date"},{"label":"备注"}]}
        """.trimIndent()
        val obj = Json.parseToJsonElement(raw) as JsonObject
        val fields = parseTagFieldsArgument(obj)
        assertEquals(3, fields.size)
        assertEquals("weight", fields[0].key)
        assertTrue(fields[0].required)
        assertEquals("kg", fields[0].unit)
        assertEquals(TagField.TYPE_NUMBER, fields[0].type)
        assertEquals(TagField.TYPE_DATETIME, fields[1].type)
        assertEquals(TagField.TYPE_STRING, fields[2].type)
    }

    @Test
    fun aggregateSumsFiltersGroupsAndDateRange() {
        val entries = listOf(
            entry("25", "餐饮", "2026-11-20 12:00"),
            entry("45", "餐饮", "2026-12-02 12:00"),
            entry("12", "交通", "2026-12-05 08:00"),
            entry("30", "交通", "2026-12-19 09:00"),
            entry("100", "购物", "2026-10-01 09:00"),
        )
        val month = TagKnowledgeStore.aggregateOf(
            ledger,
            entries,
            KbAggregateQuery(
                tag = ledger.name,
                sumField = "amount",
                groupBy = "category",
                fromMillis = TagFormat.parseDayStart("2026-12-01"),
                toMillis = TagFormat.parseDayStart("2027-01-01"),
            ),
        )
        assertEquals(87.0, month.total, 0.0001)
        assertEquals(3, month.count)
        assertTrue(month.sumUsed)
        assertEquals(listOf("餐饮" to 45.0, "交通" to 42.0), month.groups)

        val dining = TagKnowledgeStore.aggregateOf(
            ledger,
            entries,
            KbAggregateQuery(tag = ledger.name, sumField = "amount", filterField = "category", filterValue = "餐饮"),
        )
        assertEquals(70.0, dining.total, 0.0001)
        assertEquals(2, dining.count)

        val countOnly = TagKnowledgeStore.aggregateOf(
            ledger,
            entries,
            KbAggregateQuery(tag = ledger.name, filterField = "category", filterValue = "交通"),
        )
        assertEquals(2, countOnly.count)
        assertEquals(2.0, countOnly.total, 0.0001)
        assertTrue(!countOnly.sumUsed)
    }

    @Test
    fun overviewSumsCurrentMonthAndSharesByCategory() {
        val now = millisOf(2026, 12, 20)
        val entries = listOf(
            entry("25", "餐饮", "2026-11-20 12:00"),
            entry("60", "餐饮", "2026-12-02 12:00"),
            entry("40", "交通", "2026-12-05 08:00"),
            entry("100", "购物", "2026-10-01 09:00"),
        )
        val overview = TagKnowledgeStore.overviewOf(ledger, entries, now)
        assertNotNull(overview)
        assertEquals("本月支出", overview!!.title)
        assertEquals("¥100", overview.value)
        assertEquals("2 笔", overview.detail)
        assertEquals(listOf("餐饮", "交通"), overview.shares.map { it.first })
        assertEquals(0.6, overview.shares[0].second, 0.0001)
        assertNull(TagKnowledgeStore.overviewOf(ledger, entries.drop(1).drop(1).drop(1), millisOf(2027, 2, 1)))
    }
}