// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 读页面失败要说清是「页面尚未就绪」还是「无法读取内容」：前者可重试，后者重试没用，不能混成同一句。 */
class PageReadFailureTest {
    private fun classify(
        hasView: Boolean = true,
        viewWidth: Int = 1080,
        viewHeight: Int = 1920,
        needsLoad: Boolean = false,
        wedged: Boolean = false,
        loading: Boolean = false,
        progress: Int = 100,
        loadError: String? = null,
    ): PageReadFailure = classifyPageReadFailure(
        hasView = hasView,
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        needsLoad = needsLoad,
        wedged = wedged,
        loading = loading,
        progress = progress,
        loadError = loadError,
    )

    @Test
    fun notReadyStatesAreClassifiedApartFromUnreadableContent() {
        // 页面尚未就绪：没有 WebView、未布局、未开始加载、脚本无响应、还在加载。
        assertEquals(PageReadFailure.NO_VIEW, classify(hasView = false))
        assertEquals(PageReadFailure.NOT_LAID_OUT, classify(viewWidth = 0))
        assertEquals(PageReadFailure.NOT_LAID_OUT, classify(viewHeight = 0))
        assertEquals(PageReadFailure.NOT_STARTED, classify(needsLoad = true))
        assertEquals(PageReadFailure.NOT_STARTED, classify(progress = 0))
        assertEquals(PageReadFailure.UNRESPONSIVE, classify(wedged = true, progress = 0))
        assertEquals(PageReadFailure.LOADING, classify(loading = true, progress = 42))
        // 无法读取内容：加载失败，以及页面已加载完但脚本读不出东西。
        assertEquals(PageReadFailure.LOAD_FAILED, classify(loadError = "net::ERR_NAME_NOT_RESOLVED"))
        assertEquals(PageReadFailure.NO_CONTENT, classify())
    }

    @Test
    fun noticeUsesTwoDistinctTopLevelPrefixes() {
        val notReady = listOf(
            PageReadFailure.NO_VIEW,
            PageReadFailure.NOT_LAID_OUT,
            PageReadFailure.NOT_STARTED,
            PageReadFailure.LOADING,
            PageReadFailure.UNRESPONSIVE,
        )
        val unreadable = listOf(PageReadFailure.LOAD_FAILED, PageReadFailure.NO_CONTENT)
        notReady.forEach { failure ->
            val notice = pageReadFailureNotice(failure, progress = 37, loadError = null)
            assertTrue("$failure 应归为页面尚未就绪", notice.startsWith("页面尚未就绪："))
        }
        unreadable.forEach { failure ->
            val notice = pageReadFailureNotice(failure, progress = 100, loadError = "net::ERR_CONNECTION_TIMED_OUT")
            assertTrue("$failure 应归为无法读取内容", notice.startsWith("无法读取内容："))
        }
        // 具体原因也要带上，模型才知道是还在加载还是加载失败。
        assertTrue(pageReadFailureNotice(PageReadFailure.LOADING, progress = 37).contains("37%"))
        val failed = pageReadFailureNotice(PageReadFailure.LOAD_FAILED, loadError = "net::ERR_NAME_NOT_RESOLVED")
        assertTrue(failed.contains("net::ERR_NAME_NOT_RESOLVED"))
    }
}