// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import org.junit.Assert.assertEquals
import org.junit.Test

/** 下载链接提示里的文件名推断：Content-Disposition 优先，其次 URL 路径，且始终清洗成安全文件名。 */
class BrowserDownloadNameTest {
    @Test
    fun prefersContentDispositionFileName() {
        assertEquals(
            "游荔.png",
            guessDownloadFileName(
                "https://xinredian.net/dl/flower-shop-rival-youli.png",
                "attachment; filename=\"youli.png\"; filename*=UTF-8''%E6%B8%B8%E8%8D%94.png",
            ),
        )
        assertEquals(
            "card.png",
            guessDownloadFileName("https://example.com/dl?id=1", "attachment; filename=\"card.png\""),
        )
    }

    @Test
    fun fallsBackToUrlLastSegmentAndSanitizes() {
        assertEquals(
            "flower-shop-rival-youli.png",
            guessDownloadFileName("https://xinredian.net/dl/flower-shop-rival-youli.png?token=abc#top", ""),
        )
        assertEquals("download.bin", guessDownloadFileName("https://example.com/", ""))
        assertEquals("a_b.png", guessDownloadFileName("https://example.com/a%2Fb.png", ""))
    }
}