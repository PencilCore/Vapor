// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentRulesTest {

    @Test
    fun detectsFileKindsByExtensionOrMime() {
        val r = AttachmentTextRules
        val textNames = listOf(
            "notes.md" to "application/octet-stream",
            "main.kt" to "application/octet-stream",
            "data" to "application/json",
            "README" to "application/octet-stream",
        )
        for ((name, mime) in listOf("photo.JPG" to "application/octet-stream", "blob" to "image/webp")) {
            assertTrue(name, r.isImage(name, mime))
        }
        for ((name, mime) in textNames) assertTrue(name, r.isTextLike(name, mime))
        for ((name, mime) in listOf("archive.zip" to "application/zip", "song.mp3" to "audio/mpeg")) {
            assertFalse(name, r.isTextLike(name, mime))
        }
        assertTrue(r.isDocx("简历.docx", "application/octet-stream"))
        assertTrue(r.isDocx("blob", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertTrue(r.isPdf("paper.PDF", "application/octet-stream"))
        assertTrue(r.isLegacyWord("old.doc", "application/msword"))
    }

    @Test
    fun decodesUtf8GbkAndRejectsBinary() {
        assertEquals("你好，Vapor", AttachmentTextRules.decodeText("你好，Vapor".toByteArray(Charsets.UTF_8)))
        assertEquals("中文测试", AttachmentTextRules.decodeText("中文测试".toByteArray(Charset.forName("GB18030"))))
        assertEquals("a\nb", AttachmentTextRules.decodeText("a\r\nb".toByteArray(Charsets.UTF_8)))
        assertEquals("带 BOM", AttachmentTextRules.decodeText(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "带 BOM".toByteArray()))
        assertEquals("", AttachmentTextRules.decodeText(ByteArray(0)))
        // NUL 字节 → 二进制
        assertNull(AttachmentTextRules.decodeText(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00, 0x00)))
    }

    @Test
    fun extractsDocxParagraphsAndUnescapesEntities() {
        val xml = minimalDocxDocumentXml(listOf("第一段 <标题> & 说明", "第二段", "", " 第三段 缩进"))
        val bytes = buildZipBytes(
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "word/document.xml" to xml.toByteArray(Charsets.UTF_8),
            ),
        )
        val extracted = AttachmentTextRules.extractDocxText(bytes)
        assertNotNull(extracted)
        assertEquals("第一段 <标题> & 说明\n第二段\n\n 第三段 缩进", extracted)
        assertNull(AttachmentTextRules.extractDocxText("not a zip".toByteArray()))
        assertNull(AttachmentTextRules.extractDocxText(buildZipBytes(mapOf("a.txt" to "hi".toByteArray()))))
    }

    @Test
    fun docxXmlKeepsTabsAndLineBreaks() {
        val xml = "<w:body><w:p><w:r><w:t>A</w:t></w:r><w:r><w:tab/><w:t>B</w:t></w:r>" +
            "<w:r><w:br/><w:t>C</w:t></w:r></w:p></w:body>"
        assertEquals("A\tB\nC", AttachmentTextRules.docxXmlToText(xml))
    }

    @Test
    fun clampsVeryLongTextAndNotesTruncation() {
        val long = "字".repeat(120)
        val clamped = AttachmentTextRules.clampText(long, limit = 100)
        assertTrue(clamped.startsWith("字".repeat(100)))
        assertTrue(clamped.contains("已截断"))
        assertEquals("短文本", AttachmentTextRules.clampText("短文本", limit = 100))
    }

    @Test
    fun buildsPromptWithFileBlocks() {
        val prompt = AttachmentTextRules.buildPromptWithFiles(
            "总结一下",
            listOf("a.md" to "hello", "b \"quoted\".txt" to "world\n"),
        )
        assertTrue(prompt.startsWith("总结一下\n\n"))
        assertTrue(prompt.contains("用户随消息附加了以下文件"))
        assertTrue(prompt.contains("<file name=\"a.md\">\nhello\n</file>"))
        assertTrue(prompt.contains("<file name=\"b 'quoted'.txt\">\nworld\n</file>"))
        // 没有文件时原样返回用户输入
        assertEquals("只有文字", AttachmentTextRules.buildPromptWithFiles("只有文字", emptyList()))
        // 只有文件没有文字：不产生开头的空段落
        val filesOnly = AttachmentTextRules.buildPromptWithFiles("   ", listOf("x.txt" to "xx"))
        assertTrue(filesOnly.startsWith("用户随消息附加了以下文件"))
        assertFalse(filesOnly.startsWith("\n"))
    }

    @Test
    fun formatsAttachmentSummary() {
        val image = ChatAttachment(id = "1", kind = ATTACHMENT_KIND_IMAGE, name = "a.jpg", width = 1024, height = 768)
        assertEquals("1024×768", image.summary)
        val pdfPage = ChatAttachment(id = "2", kind = ATTACHMENT_KIND_IMAGE, name = "a.pdf · 第 1 页", sizeBytes = 2048)
        assertEquals("2 KB", pdfPage.summary)
        val doc = ChatAttachment(id = "3", kind = ATTACHMENT_KIND_FILE, name = "n.txt", sizeBytes = 4096, textChars = 1200)
        assertEquals("1200 字", doc.summary)
        assertEquals("1.5 MB", formatAttachmentSize(1024L * 1024L * 3 / 2))
    }
}