// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.knowledge.BuiltinTags
import studio.unl.vapor.knowledge.TagField
import studio.unl.vapor.knowledge.TagTemplate

/** 闪记字段手动填写：归一化、校验、默认时间。 */
class FlashFieldsTest {

    private val ledger = BuiltinTags.ledger

    @Test
    fun normalizeOrdersByTemplateAndDropsBlanks() {
        val items = listOf(
            linkedMapOf(
                "note" to "  额外  ",
                "time" to "2026/12/20 12:30",
                "category" to "餐饮",
                "amount" to "¥25.00",
                "merchant" to " 麦当劳 ",
                "content" to "",
            ),
        )
        val clean = normalizeFlashFieldItems(ledger, items).single()
        assertEquals(listOf("amount", "merchant", "category", "time", "note"), clean.keys.toList())
        assertEquals("25", clean["amount"])
        assertEquals("麦当劳", clean["merchant"])
        assertEquals("2026-12-20 12:30", clean["time"])
        assertEquals("额外", clean["note"])
    }

    @Test
    fun emptyItemsAreDropped() {
        val items = listOf(emptyMap(), mapOf("amount" to " "), mapOf("amount" to "10"))
        val clean = normalizeFlashFieldItems(ledger, items)
        assertEquals(1, clean.size)
        assertEquals("10", clean.single()["amount"])
    }

    @Test
    fun rawFieldsAreKeptWhenNoTemplate() {
        val clean = normalizeFlashFieldItems(null, listOf(mapOf("plate" to " 沪A12345 "))).single()
        assertEquals("沪A12345", clean["plate"])
    }

    @Test
    fun validationRequiresAtLeastOneField() {
        assertEquals("请至少填写一个字段", validateFlashFieldItems(ledger, listOf(emptyMap())))
        assertEquals("请先选择记录类型并填写字段", validateFlashFieldItems(null, listOf(emptyMap())))
    }

    @Test
    fun validationReportsMissingRequiredField() {
        assertEquals(
            "缺少必填字段：金额",
            validateFlashFieldItems(ledger, listOf(mapOf("merchant" to "麦当劳"))),
        )
        assertEquals(
            "第 2 条缺少必填字段：金额",
            validateFlashFieldItems(ledger, listOf(mapOf("amount" to "25"), mapOf("merchant" to "麦当劳"))),
        )
    }

    @Test
    fun validationRejectsNonNumericNumberField() {
        assertEquals(
            "「金额」请填写数字",
            validateFlashFieldItems(ledger, listOf(mapOf("amount" to "二十"))),
        )
        assertEquals(
            "第 2 条「金额」请填写数字",
            validateFlashFieldItems(ledger, listOf(mapOf("amount" to "25"), mapOf("amount" to "二十"))),
        )
    }

    @Test
    fun validItemsPassValidation() {
        assertNull(validateFlashFieldItems(ledger, listOf(mapOf("amount" to "25元", "merchant" to "麦当劳"))))
    }

    @Test
    fun defaultTimeFieldIsPrefilledFromFlashTime() {
        val preset = TagTemplate(
            id = "t",
            name = "体重",
            fields = listOf(
                TagField(key = "weight", label = "体重", type = TagField.TYPE_NUMBER, unit = "kg"),
                TagField(key = "date", label = "日期", type = TagField.TYPE_DATETIME),
            ),
        )
        val filled = withFlashDefaultTime(preset, mapOf("weight" to "80"), 1766200000000L)
        assertTrue(filled["date"].orEmpty().isNotBlank())
        val kept = withFlashDefaultTime(preset, mapOf("date" to "2026-12-01 08:00"), 1766200000000L)
        assertEquals("2026-12-01 08:00", kept["date"])
    }

    @Test
    fun defaultTimeDoesNotApplyToNonPrimaryDateField() {
        val todo = TagTemplate(
            id = "t",
            name = "待办",
            fields = listOf(
                TagField(key = "content", label = "事项"),
                TagField(key = "due", label = "截止时间", type = TagField.TYPE_DATETIME),
            ),
        )
        val out = withFlashDefaultTime(todo, mapOf("content" to "交作业"), 1766200000000L)
        assertNull(out["due"])
    }
}