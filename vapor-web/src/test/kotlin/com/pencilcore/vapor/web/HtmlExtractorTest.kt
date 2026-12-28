// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlExtractorTest {

    @Test
    fun extractStripsScriptsStylesAndDecodesEntities() {
        val html = """
            <html><head>
              <title>测试 &amp; 标题</title>
              <style>body { color: red; }</style>
            </head><body>
              <script>alert('xss')</script>
              <h1>大标题</h1>
              <p>你好&nbsp;世界 &#x4E2D;&#25991;</p>
              <!-- comment -->
              <div>第一段<br>第二段</div>
            </body></html>
        """.trimIndent()
        val page = HtmlExtractor.extract(html)
        assertEquals("测试 & 标题", page.title)
        assertTrue(page.text.contains("大标题"))
        assertTrue(page.text.contains("你好 世界 中文"))
        assertTrue(page.text.contains("第一段\n第二段"))
        assertFalse(page.text.contains("alert"))
        assertFalse(page.text.contains("color: red"))
        assertFalse(page.text.contains("comment"))
        assertFalse(page.text.contains("<"))
    }

    @Test
    fun decodeEntitiesHandlesNamedNumericAndUnknown() {
        assertEquals(
            "<a> & A B © … &unknown;",
            HtmlExtractor.decodeEntities("&lt;a&gt; &amp; &#65; &#x42; &copy; &hellip; &unknown;"),
        )
    }

    @Test
    fun detectCharsetUsesContentTypeAndMetaAndBom() {
        val gbkBytes = "中文测试内容".toByteArray(Charset.forName("GBK"))
        val fromHeader = HtmlExtractor.decode(gbkBytes, "text/html; charset=gbk")
        assertEquals("中文测试内容", fromHeader)

        val metaHtml = "<html><head><meta charset=\"gb2312\"></head><body>" + "中文测试内容" + "</body></html>"
        val metaBytes = metaHtml.toByteArray(Charset.forName("GBK"))
        val fromMeta = HtmlExtractor.decode(metaBytes, "text/html")
        assertTrue(fromMeta.contains("中文测试内容"))

        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hello".toByteArray()
        assertEquals(Charsets.UTF_8, HtmlExtractor.detectCharset("text/html; charset=gbk", bom))
        assertEquals("hello", HtmlExtractor.decode(bom, "text/html").removePrefix("\uFEFF"))
    }

    @Test
    fun truncateKeepsPrefixAndReportsTotalLength() {
        val text = "a".repeat(50)
        val result = HtmlExtractor.truncate(text, 10)
        assertTrue(result.startsWith("aaaaaaaaaa"))
        assertTrue(result.contains("(truncated, total 50 chars)"))
        assertEquals("short", HtmlExtractor.truncate("short", 10))
    }
}