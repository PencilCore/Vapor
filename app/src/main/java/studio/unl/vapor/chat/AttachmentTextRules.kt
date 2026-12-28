// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/** 单个文件附件注入提示词时的正文字符上限，超出部分截断并注明。 */
const val MAX_ATTACHMENT_TEXT_CHARS = 60_000

/** 单个文件附件的读取上限（字节）：超过后直接提示过大，不读入内存。 */
const val MAX_ATTACHMENT_FILE_BYTES = 20L * 1024L * 1024L

/**
 * 附件类型识别与正文抽取的纯逻辑（不依赖 Android 框架，方便 JVM 单测）。
 */
object AttachmentTextRules {
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif")

    private val TEXT_EXTENSIONS = setOf(
        "txt", "text", "md", "markdown", "mdx", "json", "jsonl", "ndjson", "csv", "tsv", "xml",
        "yaml", "yml", "toml", "ini", "cfg", "conf", "properties", "env", "html", "htm", "xhtml",
        "css", "scss", "sass", "less", "js", "mjs", "cjs", "jsx", "ts", "tsx", "vue", "svelte",
        "kt", "kts", "java", "groovy", "gradle", "scala", "py", "pyw", "rb", "php", "lua", "pl",
        "c", "h", "cpp", "cc", "cxx", "hpp", "hh", "cs", "go", "rs", "swift", "dart", "m", "mm",
        "sh", "bash", "zsh", "bat", "cmd", "ps1", "sql", "graphql", "gql", "proto", "tex", "bib",
        "srt", "vtt", "ass", "log", "diff", "patch", "asm", "s", "r", "dockerfile", "makefile",
        "cmake", "gitignore", "editorconfig", "lock", "pem", "pub", "asc",
    )

    private val TEXT_MIMES = setOf(
        "application/json",
        "application/xml",
        "application/javascript",
        "application/x-javascript",
        "application/ecmascript",
        "application/x-yaml",
        "application/yaml",
        "application/toml",
        "application/x-sh",
        "application/x-httpd-php",
        "application/sql",
        "application/graphql",
        "application/x-ndjson",
        "application/ld+json",
        "application/x-tex",
        "application/x-latex",
        "application/rtf",
        "application/x-subrip",
        "application/x-pem-file",
    )

    private const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    private const val PPTX_MIME = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun isImage(name: String, mimeType: String): Boolean =
        mimeType.lowercase().startsWith("image/") || extensionOf(name) in IMAGE_EXTENSIONS

    fun isDocx(name: String, mimeType: String): Boolean =
        mimeType.lowercase() == DOCX_MIME || extensionOf(name) == "docx"

    fun isPdf(name: String, mimeType: String): Boolean =
        mimeType.lowercase() == "application/pdf" || extensionOf(name) == "pdf"

    fun isXlsx(name: String, mimeType: String): Boolean =
        mimeType.lowercase() == XLSX_MIME || extensionOf(name) == "xlsx"

    fun isPptx(name: String, mimeType: String): Boolean =
        mimeType.lowercase() == PPTX_MIME || extensionOf(name) == "pptx"

    fun isLegacyWord(name: String, mimeType: String): Boolean =
        mimeType.lowercase() == "application/msword" || extensionOf(name) == "doc"

    fun isTextLike(name: String, mimeType: String): Boolean {
        val mime = mimeType.lowercase().substringBefore(';').trim()
        if (mime.startsWith("text/")) return true
        if (mime in TEXT_MIMES || mime.endsWith("+json") || mime.endsWith("+xml")) return true
        val ext = extensionOf(name)
        if (ext in TEXT_EXTENSIONS) return true
        // 无扩展名但 MIME 未知的小文件：按文本尝试解码，解不出来会被 decodeText 拒绝。
        return ext.isEmpty() && (mime.isEmpty() || mime == "application/octet-stream")
    }

    /**
     * 把字节解码成文本：优先严格 UTF-8，失败后退回 GB18030（老的中文 TXT）；
     * 含 NUL 或控制字符比例过高的二进制内容返回 null。
     */
    fun decodeText(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return ""
        if (bytes.any { it == 0.toByte() }) return null
        val decoded = decodeStrict(bytes, Charsets.UTF_8)
            ?: decodeStrict(bytes, Charset.forName("GB18030"))
            ?: return null
        val text = decoded.removePrefix("\uFEFF")
        val sample = text.take(4096)
        if (sample.isNotEmpty()) {
            val bad = sample.count { it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' }
            if (bad * 20 > sample.length) return null
        }
        return text.replace("\r\n", "\n").replace('\u0000', ' ')
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (error: CharacterCodingException) {
        null
    } catch (error: Exception) {
        null
    }

    /** 从 .docx（zip）里取出 word/document.xml 并还原成纯文本；不是合法 docx 返回 null。 */
    fun extractDocxText(bytes: ByteArray): String? {
        return try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (entry.name == "word/document.xml") {
                        val xml = zip.readBytes().toString(Charsets.UTF_8)
                        return docxXmlToText(xml)
                    }
                    entry = zip.nextEntry
                }
                null
            }
        } catch (error: Exception) {
            null
        }
    }

    /** 从 .xlsx（zip）里抽取所有工作表文本：按行输出、单元格用制表符分隔，保留共享字符串 / 内联字符串 / 数值。 */
    fun extractXlsxText(bytes: ByteArray): String? {
        return try {
            val entries = LinkedHashMap<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.startsWith("xl/") && entry.name.endsWith(".xml")) {
                        entries[entry.name] = zip.readBytes()
                    }
                    entry = zip.nextEntry
                }
            }
            if (entries.isEmpty()) return null
            val shared = entries["xl/sharedStrings.xml"]?.toString(Charsets.UTF_8)?.let { xml ->
                Regex("""<si\b[^>]*>(.*?)</si>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { si ->
                    Regex("""<t\b[^>]*>(.*?)</t>""", RegexOption.DOT_MATCHES_ALL)
                        .findAll(si.groupValues[1])
                        .joinToString("") { unescapeXml(it.groupValues[1]) }
                }.toList()
            }.orEmpty()
            val sheetNames = entries.keys
                .filter { Regex("""xl/worksheets/sheet\d+\.xml""").matches(it) }
                .sortedBy { Regex("""sheet(\d+)\.xml""").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
            if (sheetNames.isEmpty()) return null
            val out = StringBuilder()
            for (sheetPath in sheetNames) {
                val xml = entries[sheetPath]?.toString(Charsets.UTF_8) ?: continue
                val sheetIndex = Regex("""sheet(\d+)\.xml""").find(sheetPath)?.groupValues?.get(1) ?: "1"
                val rows = ArrayList<String>()
                for (rowMatch in Regex("""<row\b[^>]*>(.*?)</row>""", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                    val cells = sortedMapOf<Int, String>()
                    var fallbackIndex = 0
                    for (cellMatch in Regex("""<c\b([^>]*?)(?:/>|>(.*?)</c>)""", RegexOption.DOT_MATCHES_ALL).findAll(rowMatch.groupValues[1])) {
                        val attrs = cellMatch.groupValues[1]
                        val inner = cellMatch.groupValues.getOrNull(2).orEmpty()
                        val ref = Regex("""\br="([A-Z]+)\d+""").find(attrs)?.groupValues?.get(1)
                        val col = ref?.let(::columnIndex) ?: fallbackIndex
                        fallbackIndex = col + 1
                        val type = Regex("""\bt="([^"]+)"""").find(attrs)?.groupValues?.get(1).orEmpty()
                        val raw = when {
                            type == "inlineStr" -> Regex("""<t\b[^>]*>(.*?)</t>""", RegexOption.DOT_MATCHES_ALL)
                                .find(inner)?.groupValues?.get(1)?.let(::unescapeXml).orEmpty()
                            else -> Regex("""<v\b[^>]*>(.*?)</v>""", RegexOption.DOT_MATCHES_ALL)
                                .find(inner)?.groupValues?.get(1)?.let(::unescapeXml).orEmpty()
                        }
                        val value = when (type) {
                            "s" -> shared.getOrNull(raw.toIntOrNull() ?: -1).orEmpty()
                            "b" -> if (raw == "1") "TRUE" else if (raw == "0") "FALSE" else raw
                            else -> raw
                        }
                        if (value.isNotEmpty()) cells[col] = value
                    }
                    if (cells.isNotEmpty()) {
                        val lastCol = cells.lastKey()
                        val line = (0..lastCol).joinToString("\t") { cells[it].orEmpty() }.trimEnd('\t')
                        if (line.isNotEmpty()) rows += line
                    }
                }
                if (rows.isNotEmpty()) {
                    if (out.isNotEmpty()) out.append("\n\n")
                    out.append("## Sheet ").append(sheetIndex).append('\n')
                    out.append(rows.joinToString("\n"))
                }
            }
            out.toString().trim().ifEmpty { null }
        } catch (error: Exception) {
            null
        }
    }

    private fun columnIndex(letters: String): Int {
        var value = 0
        for (ch in letters.uppercase()) value = value * 26 + (ch - 'A' + 1)
        return (value - 1).coerceAtLeast(0)
    }

    /** 从 .pptx（zip）里抽取每页幻灯片文本：按页输出「## 第 N 页」，`<a:t>` 文本按出现顺序拼接。 */
    fun extractPptxText(bytes: ByteArray): String? {
        return try {
            val slides = ArrayList<Pair<Int, String>>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) {
                        val index = name.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: 0
                        slides += index to pptxSlideXmlToText(zip.readBytes().toString(Charsets.UTF_8))
                    }
                    entry = zip.nextEntry
                }
            }
            if (slides.isEmpty()) return null
            slides.sortedBy { it.first }
                .filter { it.second.isNotBlank() }
                .mapIndexed { index, (page, text) -> "## 第 ${page.takeIf { it > 0 } ?: (index + 1)} 页\n$text" }
                .joinToString("\n\n")
                .trim()
                .ifEmpty { null }
        } catch (error: Exception) {
            null
        }
    }

    /** 把一页 slideN.xml 还原成文本：保留 `<a:t>` 文本，`</a:p>` 段落结束换行，`<a:br/>` 换行。 */
    fun pptxSlideXmlToText(xml: String): String {
        val token = Regex("""</a:p>|<a:t(?:\s[^>]*)?>(.*?)</a:t>|<a:(?:br|tab)\s*/>""", RegexOption.DOT_MATCHES_ALL)
        val out = StringBuilder()
        for (match in token.findAll(xml)) {
            val raw = match.value
            when {
                raw == "</a:p>" -> out.append('\n')
                raw.startsWith("<a:tab") -> out.append('\t')
                raw.startsWith("<a:br") -> out.append('\n')
                else -> out.append(unescapeXml(match.groupValues[1]))
            }
        }
        return out.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** 从 PDF 文件字节抽取可读文本；扫描件或无法解析时返回 null，由上层提示改用图片 OCR。 */
    fun extractPdfText(bytes: ByteArray): String? = PdfTextExtractor.extract(bytes)

    /** 把 word/document.xml 还原成段落文本：保留 w:t 文本，段落结束换行，制表符/换行/分页保留。 */
    fun docxXmlToText(xml: String): String {
        val token = Regex("""</w:p>|<w:t(?:\s[^>]*)?>(.*?)</w:t>|<w:tab\s*/>|<w:(?:br|cr)\s*/>""", RegexOption.DOT_MATCHES_ALL)
        val out = StringBuilder()
        for (match in token.findAll(xml)) {
            val raw = match.value
            when {
                raw == "</w:p>" -> out.append('\n')
                raw.startsWith("<w:tab") -> out.append('\t')
                raw.startsWith("<w:br") || raw.startsWith("<w:cr") -> out.append('\n')
                else -> out.append(unescapeXml(match.groupValues[1]))
            }
        }
        return out.toString()
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun unescapeXml(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    /** 截断过长文本并注明，避免把整本书糊进提示词。 */
    fun clampText(text: String, limit: Int = MAX_ATTACHMENT_TEXT_CHARS): String {
        if (text.length <= limit) return text
        return text.take(limit) + "\n…（内容过长，已截断，仅保留前 $limit 个字符）"
    }

    /**
     * 把用户输入和文件附件拼成真正发给模型的提示词：
     * 用户文字在前后各占一段，文件内容用 <file name="..."> 包起来，便于模型区分。
     */
    fun buildPromptWithFiles(userText: String, files: List<Pair<String, String>>): String {
        if (files.isEmpty()) return userText
        val trimmed = userText.trim()
        val out = StringBuilder()
        if (trimmed.isNotEmpty()) {
            out.append(trimmed).append("\n\n")
        }
        out.append("用户随消息附加了以下文件，请结合文件内容回答：\n")
        for ((name, content) in files) {
            val safeName = name.replace('"', '\'').replace("\n", " ")
            out.append("<file name=\"").append(safeName).append("\">\n")
            out.append(content.trimEnd('\n'))
            out.append("\n</file>\n")
        }
        return out.toString().trimEnd()
    }

    /** 从文本里提取的开头预览（未使用压缩流，仅测试 / 调试辅助）。 */
    internal fun preview(text: String, max: Int = 80): String {
        val single = text.replace('\n', ' ').trim()
        return if (single.length <= max) single else single.take(max) + "…"
    }
}

/** 测试辅助：把文本写成 docx 所需的最小 document.xml。 */
internal fun minimalDocxDocumentXml(paragraphs: List<String>): String {
    val body = paragraphs.joinToString("") { p ->
        "<w:p><w:r><w:t xml:space=\"preserve\">${p.replace("&", "&amp;").replace("<", "&lt;")}</w:t></w:r></w:p>"
    }
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body</w:body></w:document>"
}

internal fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(out).use { zip ->
        for ((name, bytes) in entries) {
            zip.putNextEntry(java.util.zip.ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}