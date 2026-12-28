// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.android.display.AppGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 应用端不可逆删除硬拦截（AppGuard.inspectDestructive）的纯 JVM 测试。 */
class AppGuardDestructiveTest {

    @Test
    fun blocksGalleryBatchSelectionPages() {
        val pages = listOf(
            "照片\n相册\n已选 3 项\n全选\n删除",
            "所有照片\n全选\n已选 12 张\n移至回收站\n取消",
            "图库\n1 项已选\n删除(1)",
            "Photos\nSelect all\n3 selected\nDelete",
            "相册\n已选 2 项\n移除\nIMG_20240101_120000.jpg",
        )
        pages.forEach { page ->
            val verdict = AppGuard.inspectDestructive(page)
            assertNotNull("应判定为批量删除高危页：$page", verdict)
            assertEquals("批量删除", verdict!!.label)
        }
    }

    @Test
    fun blocksDeleteConfirmDialogs() {
        val pages = listOf(
            "删除这 3 张照片吗？\n此操作无法恢复\n取消\n删除",
            "确定要删除选中的 2 个视频吗？\n取消\n确定",
            "允许“相册”删除此照片吗？\n取消\n允许",
            "移至回收站？\n取消\n移至回收站",
            "清空回收站\n确定清空回收站吗？\n取消\n清空",
            "确定要删除吗？\n取消\n删除",
        )
        pages.forEach { page ->
            assertNotNull("应判定为删除确认页：$page", AppGuard.inspectDestructive(page))
        }
    }

    @Test
    fun blocksExplicitDeleteAllPhrases() {
        listOf("永久删除", "清空相册", "清空最近删除", "格式化SD卡", "恢复出厂设置", "Delete all photos").forEach { text ->
            val verdict = AppGuard.inspectDestructive(text)
            assertNotNull("应拦截强特征短语：$text", verdict)
            assertEquals("批量删除/清空", verdict!!.label)
        }
    }

    @Test
    fun ignoresNormalPagesAndNonMediaBulkActions() {
        val safePages = listOf(
            // 相册单张查看页（只有普通操作按钮，尚未进入删除确认）
            "照片\n2024年1月1日\n分享\n收藏\n编辑\n删除\n信息",
            // 相册列表页
            "照片\n相册\n相机\n最近项目\nIMG_20240101_120000.jpg",
            // 购物车批量删商品（非媒体/文件场景，不应误判）
            "购物车\n全选\n已选 3 件\n删除\n合计",
            // 普通设置页
            "设置\n存储\n清除缓存\n取消",
            "",
        )
        safePages.forEach { page ->
            assertNull("不应拦截：$page", AppGuard.inspectDestructive(page))
        }
    }

    @Test
    fun inspectReturnsDestructiveRiskBeforeSensitivePage() {
        val verdict = AppGuard.inspect("相册\n已选 5 项\n全选\n删除")
        assertNotNull(verdict)
        assertEquals(AppGuard.Risk.DESTRUCTIVE_ACTION, verdict!!.risk)
    }
}