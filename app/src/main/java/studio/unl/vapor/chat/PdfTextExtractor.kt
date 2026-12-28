// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.Inflater

/**
 * Minimal pure-JVM PDF text extractor for the attachment tools.
 * Decodes Flate content streams, parses Tj/TJ text operators and applies embedded ToUnicode CMaps.
 * Scanned/image-only PDFs return null so callers can fall back to page rendering + OCR.
 */
object PdfTextExtractor {
    private val ISO = Charset.forName("ISO-8859-1")
    private val OBJ_HEADER = Regex("""(\d+)\s+(\d+)\s+obj\b""")
    private val STREAM_START = Regex("""\bstream(\r\n|\n|\r)""")

    fun extract(bytes: ByteArray): String? {
        if (bytes.size < 8) return null
        val head = String(bytes, 0, minOf(bytes.size, 1024), ISO)
        if (!head.contains("%PDF-")) return null
        val raw = String(bytes, ISO)
        val cmap = LinkedHashMap<String, String>()
        val contentStreams = ArrayList<String>()
        for (header in OBJ_HEADER.findAll(raw)) {
            val bodyStart = header.range.last + 1
            val endObj = raw.indexOf("endobj", bodyStart)
            if (endObj < 0) continue
            val body = raw.substring(bodyStart, endObj)
            val streamMatch = STREAM_START.find(body) ?: continue
            val dict = body.substring(0, streamMatch.range.first)
            val dataStart = bodyStart + streamMatch.range.last + 1
            val endStream = raw.indexOf("endstream", dataStart)
            if (endStream < 0 || endStream < dataStart) continue
            val streamBytes = raw.substring(dataStart, endStream).trimEnd('\r', '\n').toByteArray(ISO)
            val decoded = decodeStream(dict, streamBytes) ?: continue
            val text = String(decoded, ISO)
            if (text.contains("beginbfchar") || text.contains("beginbfrange")) {
                parseToUnicode(text, cmap)
                continue
            }
            if (looksLikeContentStream(text)) {
                contentStreams += text
            }
        }
        if (contentStreams.isEmpty()) return null
        val out = StringBuilder()
        for (stream in contentStreams) {
            val part = extractFromContent(stream, cmap).trim()
            if (part.isNotEmpty()) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(part)
            }
        }
        return out.toString()
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
            .ifEmpty { null }
    }

    private fun decodeStream(dict: String, data: ByteArray): ByteArray? {
        val lower = dict.lowercase()
        return try {
            when {
                lower.contains("/flatedecode") -> inflate(data)
                lower.contains("/asciihexdecode") -> decodeAsciiHex(String(data, ISO))
                !lower.contains("/filter") -> data
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun inflate(data: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = ByteArrayOutputStream(data.size.coerceAtLeast(64))
        val buffer = ByteArray(8192)
        try {
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buffer, 0, n)
                }
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    private fun decodeAsciiHex(text: String): ByteArray {
        val hex = text.filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
        val padded = if (hex.length % 2 == 0) hex else hex + "0"
        val out = ByteArray(padded.length / 2)
        for (i in out.indices) {
            out[i] = padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun looksLikeContentStream(text: String): Boolean {
        val hasTextObject = text.contains("BT")
        val hasShow = text.contains("Tj") || text.contains("TJ")
        return hasTextObject && hasShow
    }

    private fun parseToUnicode(cmapText: String, target: MutableMap<String, String>) {
        Regex("""beginbfchar(.*?)endbfchar""", RegexOption.DOT_MATCHES_ALL).findAll(cmapText).forEach { block ->
            Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""").findAll(block.groupValues[1]).forEach { m ->
                target[normalizeHex(m.groupValues[1])] = hexToUnicode(m.groupValues[2])
            }
        }
        Regex("""beginbfrange(.*?)endbfrange""", RegexOption.DOT_MATCHES_ALL).findAll(cmapText).forEach { block ->
            Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*(<([0-9A-Fa-f]+)>|\[(.*?)\])""", RegexOption.DOT_MATCHES_ALL)
                .findAll(block.groupValues[1]).forEach { m ->
                    val start = m.groupValues[1].toLong(16)
                    val end = m.groupValues[2].toLong(16)
                    val width = normalizeHex(m.groupValues[1]).length
                    val direct = m.groupValues[4].takeIf { it.isNotEmpty() }
                    val list = m.groupValues[5]
                    if (list.isNotEmpty()) {
                        Regex("""<([0-9A-Fa-f]+)>""").findAll(list).forEachIndexed { index, item ->
                            val code = start + index
                            if (code <= end) {
                                target[code.toString(16).uppercase().padStart(width, '0')] = hexToUnicode(item.groupValues[1])
                            }
                        }
                    } else if (direct != null) {
                        val base = hexToUnits(direct)
                        for (code in start..end) {
                            val units = base.copyOf()
                            if (units.isNotEmpty()) units[units.size - 1] = units[units.size - 1] + (code - start).toInt()
                            val key = code.toString(16).uppercase().padStart(width, '0')
                            target[key] = String(units)
                        }
                    }
                }
        }
    }

    private fun normalizeHex(hex: String): String {
        val upper = hex.uppercase()
        return if (upper.length % 2 == 0) upper else "0$upper"
    }

    private fun hexToUnicode(hex: String): String {
        val units = hexToUnits(hex)
        return String(units)
    }

    /** ToUnicode destinations are UTF-16BE code units: every 4 hex digits form one Char. */
    private fun hexToUnits(hex: String): CharArray {
        val normalized = normalizeHex(hex)
        val padded = if (normalized.length % 4 == 0) normalized else normalized.padStart((normalized.length / 4 + 1) * 4, '0')
        val chars = CharArray(padded.length / 4)
        for (i in chars.indices) {
            chars[i] = padded.substring(i * 4, i * 4 + 4).toInt(16).toChar()
        }
        return chars
    }

    private fun extractFromContent(content: String, cmap: Map<String, String>): String {
        val out = StringBuilder()
        val operands = ArrayList<Any>()
        val arrays = ArrayDeque<MutableList<Any>>()
        var lastY = 0.0

        fun addValue(value: Any) {
            if (arrays.isNotEmpty()) arrays.last().add(value) else operands.add(value)
        }

        fun appendText(text: String) {
            if (text.isEmpty()) return
            out.append(text)
        }

        fun newline() {
            if (out.isNotEmpty() && !out.endsWith('\n')) out.append('\n')
        }

        val lexer = ContentLexer(content)
        while (true) {
            val token = lexer.next() ?: break
            when (token) {
                is ContentToken.Str -> addValue(token.bytes)
                is ContentToken.Num -> addValue(token.value)
                is ContentToken.Name -> addValue(token.value)
                ContentToken.ArrayStart -> arrays.addLast(ArrayList())
                ContentToken.ArrayEnd -> {
                    if (arrays.isNotEmpty()) {
                        val done = arrays.removeLast()
                        addValue(done)
                    }
                }
                is ContentToken.Other -> Unit
                is ContentToken.Op -> {
                    when (token.value) {
                        "Tj" -> {
                            val bytes = operands.lastOrNull { it is ByteArray } as? ByteArray
                            if (bytes != null) appendText(decodePdfString(bytes, cmap))
                        }
                        "TJ" -> {
                            val array = operands.lastOrNull { it is List<*> } as? List<*>
                            if (array != null) {
                                for (item in array) {
                                    when (item) {
                                        is ByteArray -> appendText(decodePdfString(item, cmap))
                                        is Double -> if (item < -180.0) out.append(' ')
                                    }
                                }
                            }
                        }
                        "'" -> {
                            newline()
                            val bytes = operands.lastOrNull { it is ByteArray } as? ByteArray
                            if (bytes != null) appendText(decodePdfString(bytes, cmap))
                        }
                        "\"" -> {
                            newline()
                            val bytes = operands.lastOrNull { it is ByteArray } as? ByteArray
                            if (bytes != null) appendText(decodePdfString(bytes, cmap))
                        }
                        "T*" -> newline()
                        "Td", "TD" -> {
                            val nums = operands.filterIsInstance<Double>()
                            val ty = nums.getOrNull(nums.size - 1) ?: 0.0
                            if (kotlin.math.abs(ty) > 0.5) newline()
                        }
                        "Tm" -> {
                            val nums = operands.filterIsInstance<Double>()
                            val y = nums.getOrNull(5)
                            if (y != null) {
                                if (out.isNotEmpty() && kotlin.math.abs(y - lastY) > 0.5) newline()
                                lastY = y
                            }
                        }
                        "ET" -> newline()
                        else -> Unit
                    }
                    operands.clear()
                }
            }
        }
        return out.toString()
    }

    private fun decodePdfString(bytes: ByteArray, cmap: Map<String, String>): String {
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            val chars = CharArray((bytes.size - 2) / 2)
            for (i in chars.indices) {
                val hi = bytes[2 + i * 2].toInt() and 0xFF
                val lo = bytes[3 + i * 2].toInt() and 0xFF
                chars[i] = ((hi shl 8) or lo).toChar()
            }
            return String(chars)
        }
        if (cmap.isEmpty()) {
            val printable = bytes.count { val v = it.toInt() and 0xFF; v >= 32 || v == 9 || v == 10 || v == 13 }
            if (printable * 10 < bytes.size * 8) return ""
            return String(bytes, ISO)
        }
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            var matched = false
            if (i + 1 < bytes.size) {
                val two = byteHex(bytes[i]) + byteHex(bytes[i + 1])
                val mapped = cmap[two]
                if (mapped != null) {
                    sb.append(mapped)
                    i += 2
                    matched = true
                }
            }
            if (!matched) {
                val one = byteHex(bytes[i])
                val mapped = cmap[one]
                if (mapped != null) {
                    sb.append(mapped)
                    i += 1
                    matched = true
                }
            }
            if (!matched) {
                val v = bytes[i].toInt() and 0xFF
                if (v in 32..126) sb.append(v.toChar())
                i += 1
            }
        }
        return sb.toString()
    }

    private fun byteHex(value: Byte): String = (value.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0')

    private sealed interface ContentToken {
        data class Str(val bytes: ByteArray) : ContentToken
        data class Num(val value: Double) : ContentToken
        data class Name(val value: String) : ContentToken
        data class Op(val value: String) : ContentToken
        data object ArrayStart : ContentToken
        data object ArrayEnd : ContentToken
        data object Other : ContentToken
    }

    private class ContentLexer(private val text: String) {
        private var index = 0

        fun next(): ContentToken? {
            while (index < text.length) {
                val c = text[index]
                when {
                    c.isWhitespace() || c == '\u0000' -> index++
                    c == '%' -> {
                        while (index < text.length && text[index] != '\n' && text[index] != '\r') index++
                    }
                    c == '(' -> return readLiteral()
                    c == '<' -> {
                        if (index + 1 < text.length && text[index + 1] == '<') {
                            index += 2
                            return ContentToken.Other
                        }
                        return readHexString()
                    }
                    c == '>' -> {
                        if (index + 1 < text.length && text[index + 1] == '>') index += 2 else index++
                        return ContentToken.Other
                    }
                    c == '[' -> { index++; return ContentToken.ArrayStart }
                    c == ']' -> { index++; return ContentToken.ArrayEnd }
                    c == '/' -> {
                        index++
                        val start = index
                        while (index < text.length && !text[index].isWhitespace() && text[index] !in "()<>[]{}/%") index++
                        return ContentToken.Name(text.substring(start, index))
                    }
                    c in "+-.0123456789" -> return readNumber()
                    c in "()<>[]{}/%" -> { index++; return ContentToken.Other }
                    else -> {
                        val start = index
                        while (index < text.length && !text[index].isWhitespace() && text[index] !in "()<>[]{}/%") index++
                        val word = text.substring(start, index)
                        if (word.isEmpty()) { index++; return ContentToken.Other }
                        return ContentToken.Op(word)
                    }
                }
            }
            return null
        }

        private fun readNumber(): ContentToken? {
            val start = index
            while (index < text.length && text[index] in "+-.0123456789") index++
            val raw = text.substring(start, index)
            val value = raw.toDoubleOrNull()
            return if (value != null) ContentToken.Num(value) else ContentToken.Op(raw)
        }

        private fun readLiteral(): ContentToken.Str {
            index++ // (
            var depth = 1
            val out = ByteArrayOutputStream()
            while (index < text.length && depth > 0) {
                val c = text[index++]
                when (c) {
                    '(' -> { depth++; out.write('('.code) }
                    ')' -> { depth--; if (depth > 0) out.write(')'.code) }
                    '\\' -> {
                        if (index >= text.length) break
                        val e = text[index++]
                        when (e) {
                            'n' -> out.write('\n'.code)
                            'r' -> out.write('\r'.code)
                            't' -> out.write('\t'.code)
                            'b' -> out.write('\b'.code)
                            'f' -> out.write(12)
                            '(' -> out.write('('.code)
                            ')' -> out.write(')'.code)
                            '\\' -> out.write('\\'.code)
                            '\r' -> if (index < text.length && text[index] == '\n') index++
                            '\n' -> Unit
                            in '0'..'7' -> {
                                var octal = e - '0'
                                var count = 1
                                while (count < 3 && index < text.length && text[index] in '0'..'7') {
                                    octal = octal * 8 + (text[index++] - '0')
                                    count++
                                }
                                out.write(octal and 0xFF)
                            }
                            else -> out.write(e.code and 0xFF)
                        }
                    }
                    else -> out.write(c.code and 0xFF)
                }
            }
            return ContentToken.Str(out.toByteArray())
        }

        private fun readHexString(): ContentToken.Str {
            index++ // <
            val digits = StringBuilder()
            while (index < text.length && text[index] != '>') {
                val c = text[index++]
                if (c.isDigit() || c in 'a'..'f' || c in 'A'..'F') digits.append(c)
            }
            if (index < text.length && text[index] == '>') index++
            if (digits.length % 2 == 1) digits.append('0')
            val out = ByteArray(digits.length / 2)
            for (i in out.indices) {
                out[i] = digits.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return ContentToken.Str(out)
        }
    }
}