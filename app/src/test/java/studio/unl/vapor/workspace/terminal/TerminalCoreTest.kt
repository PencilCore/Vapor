// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalCoreTest {

    // ---------- SessionStatusProtocol / shellQuote ----------

    @Test
    fun markerIsRandomAndStatusCommandPrintsTabSeparatedFields() {
        val first = SessionStatusProtocol.newMarker()
        val second = SessionStatusProtocol.newMarker()
        assertTrue(first.matches(Regex("VPRS_DONE_[0-9a-f]{32}")))
        assertNotEquals(first, second)
        assertEquals(
            "printf '\\n%s\\t%s\\t%s\\n' 'VPRS_DONE_test' \"\$?\" \"\$PWD\"",
            SessionStatusProtocol.statusCommand("VPRS_DONE_test"),
        )
    }

    @Test
    fun commandLineEvalsQuotedCommandThenPrintsStatusOnSameLine() {
        val marker = "VPRS_DONE_test"
        val line = SessionStatusProtocol.commandLine(marker, "echo hi; cd /tmp")
        assertEquals(
            "eval 'echo hi; cd /tmp'; " + SessionStatusProtocol.statusCommand(marker),
            line,
        )
        // 命令里的单引号必须被 POSIX 单引号转义吃掉，不能提前闭合 eval 字符串
        assertTrue(
            SessionStatusProtocol.commandLine(marker, "echo it's")
                .startsWith("eval 'echo it'\\''s'; "),
        )
        assertFalse(line.contains("\n"))
    }

    @Test
    fun shellQuoteWrapsAndEscapesSingleQuotes() {
        assertEquals("''", shellQuote(""))
        assertEquals("'echo hi'", shellQuote("echo hi"))
        assertEquals("'it'\\''s'", shellQuote("it's"))
        assertEquals("'a'\\''b'\\''c'", shellQuote("a'b'c"))
        assertEquals("'\$(rm -rf /)'", shellQuote("\$(rm -rf /)"))
    }

    @Test
    fun statusLineParsingHandlesExitCodesCwdAndMalformedInput() {
        val marker = "VPRS_DONE_m"
        assertTrue(SessionStatusProtocol.isStatusLine("$marker\t0\t/data/terminal", marker))
        assertFalse(SessionStatusProtocol.isStatusLine("$marker 0 /data/terminal", marker))
        assertFalse(SessionStatusProtocol.isStatusLine("VPRS_DONE_other\t0\t/", marker))

        assertEquals(
            SessionStatusProtocol.Status(exitCode = 0, cwd = "/data/terminal"),
            SessionStatusProtocol.parseStatusLine("$marker\t0\t/data/terminal", marker),
        )
        assertEquals(
            SessionStatusProtocol.Status(exitCode = 127, cwd = "/data/terminal/a b"),
            SessionStatusProtocol.parseStatusLine("$marker\t127\t/data/terminal/a b", marker),
        )
        assertEquals(
            SessionStatusProtocol.Status(exitCode = 3, cwd = null),
            SessionStatusProtocol.parseStatusLine("$marker\t3\t", marker),
        )
        assertEquals(
            SessionStatusProtocol.Status(exitCode = -1, cwd = "/tmp"),
            SessionStatusProtocol.parseStatusLine("$marker\toops\t/tmp", marker),
        )
        assertEquals(
            SessionStatusProtocol.Status(exitCode = -1, cwd = null),
            SessionStatusProtocol.parseStatusLine("$marker\t", marker),
        )
        assertNull(SessionStatusProtocol.parseStatusLine("$marker\t0\t/tmp", "another_marker"))
        assertNull(SessionStatusProtocol.parseStatusLine("plain output", marker))
    }

    // ---------- ByteArrayOutputCollector ----------

    @Test
    fun collectorReadsEverythingWhenUnderLimit() {
        val collector = ByteArrayOutputCollector()
        collector.readFrom(ByteArrayInputStream("hello 世界".toByteArray()), maxBytes = 1024)
        assertEquals("hello 世界", collector.text())
        assertEquals("hello 世界".toByteArray().size.toLong(), collector.totalBytesRead())
        assertFalse(collector.isTruncated())
    }

    @Test
    fun collectorTruncatesAtLimitButCountsAllBytes() {
        val collector = ByteArrayOutputCollector()
        val payload = "0123456789".repeat(10)
        collector.readFrom(ByteArrayInputStream(payload.toByteArray()), maxBytes = 25)
        assertEquals(25, collector.bytes().size)
        assertEquals("0123456789012345678901234", collector.text())
        assertEquals(100L, collector.totalBytesRead())
        assertTrue(collector.isTruncated())

        collector.clear()
        assertEquals("", collector.text())
        assertEquals(0L, collector.totalBytesRead())
        assertFalse(collector.isTruncated())
    }

    @Test
    fun collectorToleratesThrowingStreamByReturningWhatWasRead() {
        val collector = ByteArrayOutputCollector()
        val stream = object : InputStream() {
            private var sent = 0
            override fun read(): Int {
                if (sent < 4) return 'a'.code + sent++
                throw java.io.IOException("closed")
            }
        }
        collector.readFrom(stream, maxBytes = 100)
        assertEquals("abcd", collector.text())
        assertFalse(collector.isTruncated())
    }

    // ---------- PtyWire ----------

    @Test
    fun dataFrameUsesFiveByteHeaderWithBigEndianLength() {
        val frame = PtyWire.data("hi".toByteArray())
        assertArrayEquals(
            byteArrayOf(1, 0, 0, 0, 2, 'h'.code.toByte(), 'i'.code.toByte()),
            frame,
        )
        assertArrayEquals(ByteArray(0), PtyWire.data(ByteArray(0)))
    }

    @Test
    fun resizeFrameCarriesRowsAndColsBigEndian() {
        assertArrayEquals(
            byteArrayOf(2, 0, 0, 0, 4, 0, 30, 0, 100),
            PtyWire.resize(rows = 30, cols = 100),
        )
    }

    @Test
    fun resizeFrameRejectsOutOfRangeDimensions() {
        assertArrayEquals(ByteArray(0), PtyWire.resize(0, 80))
        assertArrayEquals(ByteArray(0), PtyWire.resize(24, 0))
        assertArrayEquals(ByteArray(0), PtyWire.resize(1001, 80))
        assertArrayEquals(ByteArray(0), PtyWire.resize(24, 1001))
    }

    // ---------- 终端回显换行归一化 ----------

    @Test
    fun bareLineFeedsBecomeCrlfSoEveryEchoLineStartsAtColumnZero() {
        assertEquals("a\r\nb\r\nc", normalizeTerminalLineEndings("a\nb\nc"))
        assertEquals("E: Unable\r\nto locate", normalizeTerminalLineEndings("E: Unable\nto locate"))
        assertEquals("line1\r\nline2", normalizeTerminalLineEndings("line1\r\nline2"))
    }

    @Test
    fun lineEndingNormalizationLeavesLoneCrAndPlainTextUntouched() {
        assertEquals("", normalizeTerminalLineEndings(""))
        assertEquals("no newline", normalizeTerminalLineEndings("no newline"))
        assertEquals("50%\r100%", normalizeTerminalLineEndings("50%\r100%"))
        assertEquals("\r\n", normalizeTerminalLineEndings("\n"))
    }
}