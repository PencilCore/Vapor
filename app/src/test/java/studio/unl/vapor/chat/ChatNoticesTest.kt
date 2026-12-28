// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import org.junit.Assert.*
import org.junit.Test

class ChatNoticesTest {
    private fun assertFailureCode(expected: String, raw: String?) {
        assertEquals(expected, ChatFailures.codeOf(raw))
    }

    @Test
    fun failureCodeDerivation() {
        assertFailureCode("HTTP 401", "HTTP 401: {\"error\":{\"message\":\"bad key\"}}")
        assertFailureCode("HTTP 503", "upstream said http 503 busy")
        assertFailureCode("CONTENT_FILTER", "Response blocked by content filter (finish_reason: content_filter)")
        assertFailureCode("ABORTED", "Request was aborted")
        assertFailureCode("UNKNOWN", "   ")
        assertFailureCode("UnknownHostException", "java.net.UnknownHostException: Unable to resolve host \"api.example.com\"")
        assertFailureCode("REQUEST_FAILED", "something odd happened")
        assertEquals("line one line two", ChatFailures.oneline("line one\n\n  line two  \n"))
    }

    @Test
    fun failedNoticeOffersContinueAndShowsCopyText() {
        val failed = ChatNotice(kind = NoticeKind.RuntimeFailed, detail = "HTTP 500: boom", failureCode = "HTTP 500")
        assertTrue(failed.hasDetail && failed.canContinue && failed.canRetry)
        assertEquals("HTTP 500: boom", failed.caption)
        assertEquals("本轮运行失败\n错误码：HTTP 500\nHTTP 500: boom", failed.toCopyText())
    }

    @Test
    fun stoppedAndRetryNoticesFollowTheirKind() {
        val stopped = ChatNotice(kind = NoticeKind.Stopped, detail = "Request was aborted")
        assertFalse(stopped.hasDetail)
        assertTrue(stopped.canContinue && stopped.canRetry)
        assertEquals("已停止生成", stopped.title)
        assertNull(stopped.caption)

        val truncated = ChatNotice(kind = NoticeKind.Truncated)
        assertFalse(truncated.hasDetail)
        assertTrue(truncated.canContinue && truncated.canRetry)
        assertEquals("回答达到长度上限，已截断", truncated.title)
        assertNotNull(truncated.caption)

        val retry = ChatNotice(kind = NoticeKind.ModelRetry, attempt = 2, maxAttempts = 3, retrying = true)
        assertFalse(retry.canRetry || retry.hasDetail)
        assertEquals("模型请求失败，正在重试（第 2/3 次）", retry.title)
        assertEquals("模型请求已重试成功（第 2/3 次）", retry.copy(retrying = false, retryRecovered = true).title)
    }

    @Test
    fun incompleteNoticeOffersContinueLikeTruncated() {
        val incomplete = ChatNotice(kind = NoticeKind.Incomplete)
        assertFalse(incomplete.hasDetail)
        assertTrue(incomplete.canContinue && incomplete.canRetry)
        assertEquals("回复似乎没写完，已停在半句", incomplete.title)
        assertNotNull(incomplete.caption)
    }
}