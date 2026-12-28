// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** 一次技能安装的结果；[name] 非空表示成功，否则看 [error]。 */
data class SkillInstallResult(
    val name: String? = null,
    val error: String? = null,
    val overwritten: Boolean = false,
    /** 随包一起写入的技能目录文件数（不含 SKILL.md）。 */
    val files: Int = 0,
    /** 实际下载 / 引用的来源链接。 */
    val sourceUrl: String? = null,
) {
    val ok: Boolean get() = !name.isNullOrEmpty()
}

/**
 * 技能安装 / 导入的工具层：
 * - 链接整理：GitHub 仓库、仓库子目录、blob 文件页都转成 raw 地址；普通链接补 SKILL.md；
 * - 下载：10MB 上限，只接受 zip（PK 头）或看起来像 SKILL.md / Markdown 的文本；
 * - zip 解析：取最浅的 SKILL.md（忽略 __MACOSX），把它所在目录下的其它文件作为技能附带资源；
 * - GitHub 仓库根目录没有 SKILL.md 时，用 trees API 找最浅的一处 SKILL.md（最多 2000 条路径）。
 */
object SkillImport {
    private const val MAX_BYTES = 10 * 1024 * 1024
    private const val MAX_FILES = 40
    private const val MAX_FILE_BYTES = 1024 * 1024
    private const val MAX_FILES_TOTAL_BYTES = 6 * 1024 * 1024
    private const val USER_AGENT = "vapor-agent/1.0"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** zip 里解析出的技能包。 */
    data class ZipSkill(
        val markdown: String,
        val files: Map<String, ByteArray>,
        val rootFolder: String,
    )

    /** 下载回来的内容。 */
    data class Fetched(val url: String, val bytes: ByteArray)

    // ── 链接整理（纯函数，可单测）────────────────────────────────────────────

    /** 把输入整理成 URL：支持 `owner/repo` 简写，去掉首尾空白与引号。 */
    fun normalizeUrl(raw: String): String {
        val t = raw.trim().trim('"', '\'', '“', '”', '「', '」')
        if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) return t
        if (Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(t)) return "https://github.com/$t"
        return t
    }

    private data class ParsedUrl(val scheme: String, val host: String, val path: String, val query: String?)

    private fun parse(url: String): ParsedUrl? {
        val m = Regex("^(https?)://([^/?#]+)([^?#]*)(\\?[^#]*)?(#.*)?$", RegexOption.IGNORE_CASE).find(url.trim())
            ?: return null
        return ParsedUrl(
            scheme = m.groupValues[1].lowercase(),
            host = m.groupValues[2].lowercase().substringBefore(':'),
            path = m.groupValues[3].ifEmpty { "/" },
            query = m.groupValues[4].takeIf { it.isNotEmpty() },
        )
    }

    private fun rawGithub(owner: String, repo: String, ref: String, path: String): String =
        "https://raw.githubusercontent.com/$owner/$repo/$ref/" + path.trim('/')

    /**
     * 把一个链接展开成按顺序尝试的下载地址：
     * - github.com/owner/repo → raw HEAD / main / master 的 SKILL.md；
     * - github.com/owner/repo/blob/ref/path → raw.githubusercontent.com/...；
     * - github.com/owner/repo/tree/ref/dir → raw .../dir/SKILL.md；
     * - gist.github.com/... → 末尾补 /raw；
     * - 其它链接：路径为空或以 / 结尾时补 SKILL.md，否则原样尝试。
     */
    fun urlCandidates(raw: String): List<String> {
        val url = normalizeUrl(raw)
        val p = parse(url) ?: return emptyList()
        val out = LinkedHashSet<String>()
        when (p.host) {
            "raw.githubusercontent.com" -> out += url.substringBefore('#')
            "github.com", "www.github.com" -> {
                val segs = p.path.split('/').filter { it.isNotEmpty() }
                if (segs.size >= 2) {
                    val owner = segs[0]
                    val repo = segs[1].removeSuffix(".git")
                    when {
                        segs.size == 2 -> {
                            out += rawGithub(owner, repo, "HEAD", "SKILL.md")
                            out += rawGithub(owner, repo, "main", "SKILL.md")
                            out += rawGithub(owner, repo, "master", "SKILL.md")
                        }
                        segs[2] == "blob" && segs.size >= 5 -> {
                            val ref = segs[3]
                            val path = segs.drop(4).joinToString("/")
                            out += rawGithub(owner, repo, ref, path)
                        }
                        segs[2] == "tree" && segs.size >= 4 -> {
                            val ref = segs[3]
                            val dir = segs.drop(4).joinToString("/")
                            val file = if (dir.endsWith(".md", ignoreCase = true)) dir else "$dir/SKILL.md"
                            out += rawGithub(owner, repo, ref, file)
                            out += rawGithub(owner, repo, "HEAD", file)
                        }
                        segs[2] == "raw" && segs.size >= 5 -> {
                            val ref = segs[3]
                            val path = segs.drop(4).joinToString("/")
                            out += rawGithub(owner, repo, ref, path)
                        }
                        else -> out += url.substringBefore('#')
                    }
                }
            }
            "gist.github.com" -> {
                val base = "${p.scheme}://${p.host}${p.path.trimEnd('/')}"
                out += if (base.endsWith("/raw")) base else "$base/raw"
            }
            else -> {
                val base = "${p.scheme}://${p.host}${p.path}"
                out += if (p.path == "/" || p.path.endsWith("/")) base.trimEnd('/') + "/SKILL.md" else url.substringBefore('#')
            }
        }
        return out.toList()
    }

    /** github.com/owner/repo 仓库根链接（用于候选都失败后再用 trees API 找子目录里的 SKILL.md）。 */
    fun githubRepoOf(raw: String): Pair<String, String>? {
        val p = parse(normalizeUrl(raw)) ?: return null
        if (p.host != "github.com" && p.host != "www.github.com") return null
        val segs = p.path.split('/').filter { it.isNotEmpty() }
        if (segs.size != 2) return null
        return segs[0] to segs[1].removeSuffix(".git")
    }

    /** 从链接推断默认技能名（只有解析不出 front matter name 时才会用到）。 */
    fun fallbackNameOf(raw: String): String {
        githubRepoOf(raw)?.let { (_, repo) -> return SkillStore.sanitizeName(repo) ?: "imported-skill" }
        val url = normalizeUrl(raw)
        val last = parse(url)?.path?.trimEnd('/')?.substringAfterLast('/').orEmpty()
        val stem = last.substringBeforeLast('.').ifBlank { last }
        return SkillStore.sanitizeName(stem) ?: "imported-skill"
    }

    /** 链接看起来是不是「待安装的地址」（http(s) 或 owner/repo 简写）。 */
    fun looksLikeUrl(raw: String): Boolean {
        val t = normalizeUrl(raw)
        return t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)
    }

    // ── 内容判断（纯函数）──────────────────────────────────────────────────

    /** zip 本地文件头：PK\x03\x04（空包 PK\x05\x06）。 */
    fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte()) &&
            (bytes[3] == 0x04.toByte() || bytes[3] == 0x06.toByte())

    /** 下载回来的是不是 HTML 页面（404 页 / 仓库首页），这类内容不能当 SKILL.md 解析。 */
    fun looksLikeHtml(text: String): Boolean {
        val head = text.trimStart().take(512).lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.contains("<head>") && head.contains("<body")
    }

    /**
     * 解析 zip 字节：找最浅的 `SKILL.md`（忽略大小写、跳过 `__MACOSX` 与 `._` 开头的隐藏文件）；
     * 没有 SKILL.md 时退而取唯一的顶层 `.md`。它所在目录视为技能根目录，
     * 其余位于该目录下的文件作为附带资源（单文件 1MB、最多 40 个、合计 6MB）。
     */
    fun readZip(bytes: ByteArray): ZipSkill? {
        val entries = LinkedHashMap<String, ByteArray>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    if (name.isEmpty()) continue
                    if (name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith(".")) continue
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = zip.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) break
                        buf.write(chunk, 0, n)
                    }
                    if (total <= MAX_BYTES) entries[name] = buf.toByteArray()
                }
            }
        }.onFailure { return null }
        if (entries.isEmpty()) return null

        val skillDocs = entries.keys
            .filter { it.substringAfterLast('/').equals("SKILL.md", ignoreCase = true) }
            .sortedBy { it.count { c -> c == '/' } }
        val docPath = skillDocs.firstOrNull() ?: run {
            val topMds = entries.keys.filter {
                it.count { c -> c == '/' } == 0 && it.endsWith(".md", ignoreCase = true) &&
                    !it.equals("README.md", ignoreCase = true)
            }
            topMds.singleOrNull() ?: return null
        }
        val rootFolder = docPath.substringBeforeLast('/', "")
        val markdown = entries.getValue(docPath).toString(Charsets.UTF_8)
        val files = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0
        for ((path, data) in entries) {
            if (path == docPath) continue
            val rel = when {
                rootFolder.isEmpty() -> path
                path.startsWith("$rootFolder/") -> path.removePrefix("$rootFolder/")
                else -> continue
            }
            if (rel.isEmpty() || rel.substringAfterLast('/').equals("SKILL.md", ignoreCase = true)) continue
            if (data.size > MAX_FILE_BYTES) continue
            if (files.size >= MAX_FILES) break
            if (totalBytes + data.size > MAX_FILES_TOTAL_BYTES) continue
            files[rel] = data
            totalBytes += data.size
        }
        return ZipSkill(markdown = markdown, files = files, rootFolder = rootFolder)
    }

    // ── 网络（只做 IO，不做业务判断）──────────────────────────────────────

    private fun get(url: String): Result<ByteArray> = runCatching {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept", "*/*").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body ?: error("空响应")
            val len = body.contentLength()
            if (len > MAX_BYTES) error("文件太大（${len / 1024 / 1024}MB，上限 ${MAX_BYTES / 1024 / 1024}MB）")
            val stream = body.byteStream()
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(16384)
            var total = 0
            while (true) {
                val n = stream.read(chunk)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) error("文件超过 ${MAX_BYTES / 1024 / 1024}MB 上限")
                buf.write(chunk, 0, n)
            }
            buf.toByteArray()
        }
    }

    /** 用 GitHub trees API 找仓库里最浅的 SKILL.md（分支按默认分支解析）。 */
    private fun findGithubSkillPath(owner: String, repo: String): String? = runCatching {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/git/trees/HEAD?recursive=1")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        val text = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val root = json.parseToJsonElement(text) as? JsonObject ?: return null
        val tree = root["tree"] as? JsonArray ?: return null
        tree.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
            val path = (obj["path"] as? JsonPrimitive)?.contentOrNull
            if (type == "blob" && path != null && path.substringAfterLast('/').equals("SKILL.md", ignoreCase = true)) path else null
        }.minByOrNull { it.count { c -> c == '/' } }
    }.getOrNull()

    /**
     * 依次尝试候选地址；zip 一定接受，文本要求「不是 HTML」才接受（旧式 .md 的下载链接 404 页会被跳过）。
     * 全部失败且输入是 GitHub 仓库根链接时，用 trees API 找到仓库子目录里的 SKILL.md 再下载一次。
     */
    suspend fun fetch(rawUrl: String): Result<Fetched> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val candidates = urlCandidates(rawUrl)
        if (candidates.isEmpty()) return@withContext Result.failure(IllegalArgumentException("无法识别这个链接"))
        var lastError = "下载失败"
        for (url in candidates) {
            val res = get(url)
            if (res.isFailure) {
                lastError = res.exceptionOrNull()?.message ?: lastError
                continue
            }
            val bytes = res.getOrThrow()
            if (bytes.isEmpty()) {
                lastError = "下载到空内容"
                continue
            }
            if (isZip(bytes)) return@withContext Result.success(Fetched(url, bytes))
            val text = bytes.toString(Charsets.UTF_8)
            if (looksLikeHtml(text)) {
                lastError = "链接返回的是网页而不是技能文件（HTTP 页面）"
                continue
            }
            return@withContext Result.success(Fetched(url, bytes))
        }
        val repo = githubRepoOf(rawUrl)
        if (repo != null) {
            val path = findGithubSkillPath(repo.first, repo.second)
            if (path != null) {
                val url = rawGithub(repo.first, repo.second, "HEAD", path)
                val res = get(url)
                if (res.isSuccess && res.getOrThrow().isNotEmpty()) {
                    return@withContext Result.success(Fetched(url, res.getOrThrow()))
                }
                lastError = res.exceptionOrNull()?.message ?: lastError
            } else {
                lastError = "仓库里没有找到 SKILL.md"
            }
        }
        Result.failure(IllegalStateException(lastError))
    }
}