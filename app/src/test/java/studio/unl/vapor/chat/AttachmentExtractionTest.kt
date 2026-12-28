// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentExtractionTest {

    private fun deflate(text: String): ByteArray {
        val deflater = Deflater()
        deflater.setInput(text.toByteArray(Charsets.ISO_8859_1))
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buffer)
            out.write(buffer, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun minimalPdf(contentStream: String, cmapStream: String? = null, flate: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(Charsets.ISO_8859_1))
        val body = if (flate) deflate(contentStream) else contentStream.toByteArray(Charsets.ISO_8859_1)
        val filter = if (flate) " /Filter /FlateDecode" else ""
        out.write("1 0 obj\n<<$filter /Length ${body.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
        cmapStream?.let { cmap ->
            out.write("2 0 obj\n<< /Length ${cmap.length} >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
            out.write(cmap.toByteArray(Charsets.ISO_8859_1))
            out.write("\nendstream\nendobj\n".toByteArray(Charsets.ISO_8859_1))
        }
        out.write("%%EOF\n".toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    @Test
    fun extractsUncompressedTjAndTJLines() {
        val bytes = minimalPdf("BT /F1 12 Tf 72 720 Td (Hello) Tj T* (World) Tj ET")
        assertEquals("Hello\nWorld", PdfTextExtractor.extract(bytes))
    }

    @Test
    fun extractsFlateCompressedContentWithKerningArray() {
        val bytes = minimalPdf("BT [(Hel) 10 (lo) -220 (PDF)] TJ ET", flate = true)
        assertEquals("Hello PDF", PdfTextExtractor.extract(bytes))
    }

    @Test
    fun appliesToUnicodeCmapForHexStrings() {
        val cmap = "/CIDInit /ProcSet findresource begin\nbegincmap\n1 beginbfchar\n<0001> <4F60>\nendbfchar\n1 beginbfrange\n<0002> <0003> <597D>\nendbfrange\nendcmap"
        val bytes = minimalPdf("BT <0001> Tj <00020003> Tj ET", cmapStream = cmap)
        val text = PdfTextExtractor.extract(bytes)
        assertNotNull(text)
        assertTrue(text, text!!.contains("你好"))
    }

    @Test
    fun scannedOrInvalidPdfReturnsNull() {
        assertNull(PdfTextExtractor.extract("not a pdf".toByteArray()))
        val imageOnly = minimalPdf("q 100 0 0 100 0 0 cm /Im0 Do Q")
        assertNull(PdfTextExtractor.extract(imageOnly))
    }

    @Test
    fun extractsXlsxSharedStringsInlineAndNumbers() {
        val shared = "<?xml version=\"1.0\"?><sst><si><t>姓名</t></si><si><r><t>张</t></r><r><t>三</t></r></si></sst>"
        val sheet1 = "<?xml version=\"1.0\"?><worksheet><sheetData>" +
            "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\" t=\"s\"><v>1</v></c></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>42</t></is></c><c r=\"B2\" t=\"b\"><v>1</v></c><c r=\"C2\"><v>3.14</v></c></row>" +
            "</sheetData></worksheet>"
        val sheet2 = "<?xml version=\"1.0\"?><worksheet><sheetData><row r=\"1\"><c r=\"A1\"><v>99</v></c></row></sheetData></worksheet>"
        val bytes = buildZipBytes(
            mapOf(
                "xl/sharedStrings.xml" to shared.toByteArray(Charsets.UTF_8),
                "xl/worksheets/sheet1.xml" to sheet1.toByteArray(Charsets.UTF_8),
                "xl/worksheets/sheet2.xml" to sheet2.toByteArray(Charsets.UTF_8),
            ),
        )
        val text = AttachmentTextRules.extractXlsxText(bytes)
        assertEquals("## Sheet 1\n姓名\t张三\n42\tTRUE\t3.14\n\n## Sheet 2\n99", text)
    }

    @Test
    fun nonZipOrMissingSheetsIsNotXlsx() {
        assertNull(AttachmentTextRules.extractXlsxText("plain text".toByteArray()))
        val zipWithoutSheets = buildZipBytes(mapOf("docProps/core.xml" to "<core/>".toByteArray()))
        assertNull(AttachmentTextRules.extractXlsxText(zipWithoutSheets))
    }
}