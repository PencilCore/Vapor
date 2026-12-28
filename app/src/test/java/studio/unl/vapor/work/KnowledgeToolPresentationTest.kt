// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 知识库 kb_* 工具的展示映射：标题、分组与摘要字段。 */
class KnowledgeToolPresentationTest {

    @Test
    fun knowledgeToolsHaveTitlesAndCategory() {
        assertEquals("知识库", toolCategoryLabel("knowledge"))
        assertEquals("查看知识库", toolTitle("kb_list"))
        assertEquals("搜索知识库", toolTitle("kb_search"))
        assertEquals("读取知识库资料", toolTitle("kb_read"))
        assertEquals("管理知识库", toolTitle("kb_manage"))
    }

    @Test
    fun knowledgeToolSpecsExposeGroupAndSummaryKeys() {
        val search = specOf("kb_search")
        assertEquals("knowledge", search.group)
        assertEquals("知识库", search.groupLabel)
        assertEquals("搜索知识库", search.title)
        assertTrue("query" in search.summaryKeys)

        val read = specOf("kb_read")
        assertTrue("item_id" in read.summaryKeys)
        assertTrue("grep" in read.summaryKeys)

        val manage = specOf("kb_manage")
        assertTrue("action" in manage.summaryKeys)
        assertTrue("item_id" in manage.summaryKeys)

        val list = specOf("kb_list")
        assertTrue("base_id" in list.summaryKeys)
    }

    @Test
    fun experienceToolsBelongToAutomationCategory() {
        assertEquals("自动化", toolCategoryLabel("experience"))
        assertEquals("搜索经验库", toolTitle("experience_search"))
        assertEquals("保存经验卡", toolTitle("experience_save"))
        assertEquals("反馈经验效果", toolTitle("experience_feedback"))
        val search = specOf("experience_search")
        assertEquals("experience", search.group)
        assertEquals("自动化", search.groupLabel)
        assertTrue("query" in search.summaryKeys)
        val save = specOf("experience_save")
        assertTrue("title" in save.summaryKeys && "trigger" in save.summaryKeys)
        val feedback = specOf("experience_feedback")
        assertTrue("id" in feedback.summaryKeys && "success" in feedback.summaryKeys)
    }
}