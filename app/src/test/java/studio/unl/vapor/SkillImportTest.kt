// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillImportTest {

    private fun zipOf(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // ── URL 归一化与候选地址（纯函数）──────────────────────────────────────

    @Test
    fun ownerRepoShorthandBecomesGithubUrl() {
        assertEquals("https://github.com/owner/repo", SkillImport.normalizeUrl("owner/repo"))
        assertEquals("https://github.com/owner/repo", SkillImport.normalizeUrl("  \"owner/repo\"  "))
        assertTrue(SkillImport.looksLikeUrl("owner/repo"))
        assertFalse(SkillImport.looksLikeUrl("/usage-cost"))
        assertFalse(SkillImport.looksLikeUrl("some plain text"))
    }

    @Test
    fun githubRepoRootExpandsToRawSkillMdCandidates() {
        val c = SkillImport.urlCandidates("https://github.com/owner/repo")
        assertEquals(
            listOf(
                "https://raw.githubusercontent.com/owner/repo/HEAD/SKILL.md",
                "https://raw.githubusercontent.com/owner/repo/main/SKILL.md",
                "https://raw.githubusercontent.com/owner/repo/master/SKILL.md",
            ),
            c,
        )
        assertEquals("owner" to "repo", SkillImport.githubRepoOf("https://github.com/owner/repo/"))
        assertEquals("owner" to "repo", SkillImport.githubRepoOf("owner/repo.git"))
    }

    @Test
    fun githubBlobAndTreeLinksConvertToRawUrls() {
        assertEquals(
            listOf("https://raw.githubusercontent.com/owner/repo/main/skills/foo/SKILL.md"),
            SkillImport.urlCandidates("https://github.com/owner/repo/blob/main/skills/foo/SKILL.md"),
        )
        val tree = SkillImport.urlCandidates("https://github.com/owner/repo/tree/dev/skills/foo")
        assertEquals("https://raw.githubusercontent.com/owner/repo/dev/skills/foo/SKILL.md", tree.first())
        assertTrue(tree.contains("https://raw.githubusercontent.com/owner/repo/HEAD/skills/foo/SKILL.md"))
        // tree 指向目录，不是仓库根：不走 trees API 兜底
        assertNull(SkillImport.githubRepoOf("https://github.com/owner/repo/tree/dev/skills/foo"))
    }

    @Test
    fun githubArchiveZipIsKeptAsIs() {
        val url = "https://github.com/owner/repo/archive/refs/heads/main.zip"
        assertEquals(listOf(url), SkillImport.urlCandidates(url))
    }

    @Test
    fun rawAndGistAndPlainLinksAreNormalized() {
        assertEquals(
            listOf("https://raw.githubusercontent.com/owner/repo/HEAD/SKILL.md"),
            SkillImport.urlCandidates("https://raw.githubusercontent.com/owner/repo/HEAD/SKILL.md"),
        )
        assertEquals(
            listOf("https://gist.github.com/user/abc/raw"),
            SkillImport.urlCandidates("https://gist.github.com/user/abc"),
        )
        assertEquals(
            listOf("https://example.com/skills/demo/SKILL.md"),
            SkillImport.urlCandidates("https://example.com/skills/demo/"),
        )
        assertEquals(
            listOf("https://example.com/skill.zip?token=1"),
            SkillImport.urlCandidates("https://example.com/skill.zip?token=1"),
        )
        assertTrue(SkillImport.urlCandidates("not a url / at all").isEmpty())
        assertTrue(SkillImport.urlCandidates("javascript:alert(1)").isEmpty())
    }

    @Test
    fun fallbackNameComesFromRepoOrLastSegment() {
        assertEquals("repo", SkillImport.fallbackNameOf("https://github.com/owner/repo"))
        assertEquals("my-skill", SkillImport.fallbackNameOf("https://example.com/downloads/my-skill"))
        assertEquals("skill-pack", SkillImport.fallbackNameOf("https://example.com/a/skill-pack.zip"))
        assertEquals("imported-skill", SkillImport.fallbackNameOf("https://example.com/"))
    }

    // ── 内容识别 ──────────────────────────────────────────────────────────

    @Test
    fun detectsZipMagicAndHtml() {
        assertTrue(SkillImport.isZip(zipOf("SKILL.md" to "hello")))
        assertFalse(SkillImport.isZip("---\nname: x\n---\nbody".toByteArray()))
        assertTrue(SkillImport.looksLikeHtml("<!DOCTYPE html><html>..."))
        assertTrue(SkillImport.looksLikeHtml("  <html lang=\"zh\"><head></head></html>"))
        assertFalse(SkillImport.looksLikeHtml("---\nname: demo\n---\n# Body"))
    }

    // ── zip 解析 ──────────────────────────────────────────────────────────

    @Test
    fun readZipPicksShallowestSkillMdAndKeepsBundledFiles() {
        val bytes = zipOf(
            "__MACOSX/my-skill/._SKILL.md" to "junk",
            "my-skill/scripts/run.py" to "print('hi')",
            "my-skill/SKILL.md" to "---\nname: my-skill\ndescription: demo\n---\n# Do things",
            "my-skill/nested/SKILL.md" to "deeper",
            "my-skill/references/api.md" to "# API",
            "other/README.md" to "not mine",
        )
        val pkg = SkillImport.readZip(bytes)
        assertNotNull(pkg)
        assertEquals("my-skill", pkg!!.rootFolder)
        assertTrue(pkg.markdown.contains("# Do things"))
        assertEquals(setOf("scripts/run.py", "references/api.md"), pkg.files.keys)
        assertEquals("# API", pkg.files.getValue("references/api.md").toString(Charsets.UTF_8))
    }

    @Test
    fun readZipWithFlatLayoutTreatsRootAsSkillFolder() {
        val bytes = zipOf(
            "SKILL.md" to "---\nname: flat\n---\nbody",
            "notes.txt" to "extra",
        )
        val pkg = SkillImport.readZip(bytes)
        assertNotNull(pkg)
        assertEquals("", pkg!!.rootFolder)
        assertEquals(setOf("notes.txt"), pkg.files.keys)
    }

    @Test
    fun readZipFallsBackToSingleTopLevelMarkdown() {
        // 两个顶层 md（README 不算）：无法判断哪个是技能正文
        val bytes = zipOf("demo.md" to "# Demo skill", "other.md" to "# Other")
        assertNull(SkillImport.readZip(bytes))
        val withReadme = zipOf("demo.md" to "# Demo skill", "README.md" to "readme")
        assertEquals("# Demo skill", SkillImport.readZip(withReadme)?.markdown)
    }

    @Test
    fun readZipRejectsGarbage() {
        assertNull(SkillImport.readZip("this is not a zip".toByteArray()))
        assertNull(SkillImport.readZip(zipOf("docs/readme.txt" to "no skill here")))
    }
}