// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaporUpdatesTest {
    @Test
    fun normalizeVersionStripsPrefixAndWhitespace() {
        assertEquals("0.2.0", VaporUpdates.normalizeVersion(" v0.2.0 "))
        assertEquals("0.2.0", VaporUpdates.normalizeVersion("V0.2.0"))
        assertEquals("0.1.0-beta1", VaporUpdates.normalizeVersion("v0.1.0-beta1"))
        assertEquals("", VaporUpdates.normalizeVersion("  "))
    }

    @Test
    fun comparesDottedVersionsSegmentBySegment() {
        assertTrue(VaporUpdates.isNewerVersion("v0.2.0", "0.1.0"))
        assertTrue(VaporUpdates.isNewerVersion("0.1.1", "0.1.0"))
        assertTrue(VaporUpdates.isNewerVersion("1.0", "0.9.9"))
        assertTrue(VaporUpdates.isNewerVersion("1.0.0", "0.9.9"))
        assertFalse(VaporUpdates.isNewerVersion("0.1.0", "0.1.0"))
        assertFalse(VaporUpdates.isNewerVersion("v0.1.0", "0.1"))
        assertFalse(VaporUpdates.isNewerVersion("0.1.0", "0.2.0"))
        // 无法解析成数字段时退回字符串比较，至少不会把不同版本误判成相同。
        assertTrue(VaporUpdates.isNewerVersion("nightly", "stable"))
        assertFalse(VaporUpdates.isNewerVersion("same", "same"))
    }

    @Test
    fun selectAssetPrefersMatchingAbiThenUniversalThenAnyApk() {
        val arm64 = VaporReleaseAsset("app-arm64-v8a-release.apk", "https://example.com/arm64.apk", 100L)
        val x86 = VaporReleaseAsset("app-x86_64-release.apk", "https://example.com/x86.apk", 90L)
        val universal = VaporReleaseAsset("app-universal-release.apk", "https://example.com/universal.apk", 200L)
        val notes = VaporReleaseAsset("release-notes.txt", "https://example.com/notes.txt", 4L)

        assertEquals(
            arm64,
            VaporUpdates.selectAsset(listOf(x86, universal, arm64, notes), listOf("arm64-v8a", "x86_64")),
        )
        assertEquals(
            x86,
            VaporUpdates.selectAsset(listOf(x86, arm64), listOf("x86_64", "arm64-v8a")),
        )
        assertEquals(
            universal,
            VaporUpdates.selectAsset(listOf(notes, x86, universal), listOf("armeabi-v7a")),
        )
        // 没有明确 ABI / universal 时退回第一个 APK；完全没 APK 返回 null。
        assertEquals(
            x86,
            VaporUpdates.selectAsset(listOf(notes, x86, arm64), listOf("riscv64")),
        )
        assertNull(VaporUpdates.selectAsset(listOf(notes), listOf("arm64-v8a")))
        assertNull(VaporUpdates.selectAsset(emptyList(), listOf("arm64-v8a")))
    }

    @Test
    fun parseReleaseJsonReadsLatestReleaseAndSkipsInvalidAssets() {
        val json = """
            {
              "tag_name": "v0.2.0",
              "name": "Vapor 0.2.0",
              "body": "Fix crash\nImprove update UI",
              "html_url": "https://github.com/PencilCore/vapor-agent/releases/tag/v0.2.0",
              "assets": [
                {"name": "app-arm64-v8a-release.apk", "browser_download_url": "https://example.com/app.apk", "size": 12345},
                {"name": "invalid-without-url", "size": 1},
                {"name": "", "browser_download_url": "https://example.com/empty.apk"},
                {"name": "app-universal-release.apk", "browser_download_url": "https://example.com/universal.apk", "size": "67890"}
              ]
            }
        """.trimIndent()

        val release = VaporUpdates.parseReleaseJson(json)
        assertNotNull(release)
        release!!
        assertEquals("v0.2.0", release.tag)
        assertEquals("0.2.0", release.version)
        assertEquals("Vapor 0.2.0", release.title)
        assertEquals("Fix crash\nImprove update UI", release.notes)
        assertEquals("https://github.com/PencilCore/vapor-agent/releases/tag/v0.2.0", release.pageUrl)
        assertEquals(2, release.assets.size)
        assertEquals("app-arm64-v8a-release.apk", release.assets[0].name)
        assertEquals(12345L, release.assets[0].sizeBytes)
        assertEquals(67890L, release.assets[1].sizeBytes)
    }

    @Test
    fun parseReleaseJsonFallsBackForMissingOptionalFieldsAndRejectsInvalidInput() {
        val minimal = VaporUpdates.parseReleaseJson("""{"tag_name":"v0.1.0"}""")
        assertNotNull(minimal)
        minimal!!
        assertEquals("0.1.0", minimal.version)
        assertEquals("Vapor 0.1.0", minimal.title)
        assertEquals(VaporUpdates.RELEASES_URL, minimal.pageUrl)
        assertTrue(minimal.assets.isEmpty())
        assertEquals("", minimal.notes)

        assertNull(VaporUpdates.parseReleaseJson("not json"))
        assertNull(VaporUpdates.parseReleaseJson("""{"tag_name":""}"""))
        assertNull(VaporUpdates.parseReleaseJson("""{}"""))
    }
}

class LicenseCatalogParsingTest {
    @Test
    fun parsesNoticeSectionsAndExtractsLicenseTags() {
        val notices = """
            # Third-party notices

            Intro paragraph that is not a section.

            ## Pi (`@earendil-works/pi-agent-core`)

            Released under the **MIT License**.

            ## RaTeX (`io.github.erweixin:ratex-android`)

            ```
            Apache License, Version 2.0
            ```

            ## Fonts

            Licensed under the SIL Open Font License 1.1.
        """.trimIndent()

        val sections = LicenseCatalogLoader.parseSections(notices)
        assertEquals(3, sections.size)
        assertEquals("Pi (@earendil-works/pi-agent-core)", sections[0].title)
        assertEquals(listOf("MIT"), sections[0].tags)
        assertFalse(sections[0].body.contains("**"))
        assertEquals("RaTeX (io.github.erweixin:ratex-android)", sections[1].title)
        assertEquals(listOf("Apache-2.0"), sections[1].tags)
        assertFalse(sections[1].body.contains("```"))
        assertEquals("Fonts", sections[2].title)
        assertTrue(sections[2].tags.contains("OFL-1.1"))
    }

    @Test
    fun parsesEmptyOrIntroOnlyNoticesAsNoSections() {
        assertTrue(LicenseCatalogLoader.parseSections("").isEmpty())
        assertTrue(LicenseCatalogLoader.parseSections("# only intro\n\nhello").isEmpty())
    }

    @Test
    fun extractsCommonLicenseTagsWithoutDuplicates() {
        assertEquals(
            listOf("GPL-3.0", "MIT"),
            LicenseCatalogLoader.extractLicenseTags("SPDX: GPL-3.0-only OR MIT; also GNU General Public License v3.0"),
        )
        assertEquals(
            listOf("GPL-2.0"),
            LicenseCatalogLoader.extractLicenseTags("GNU General Public License v2.0"),
        )
        assertEquals(
            listOf("Apache-2.0", "BSD", "MPL-2.0"),
            LicenseCatalogLoader.extractLicenseTags("Apache-2.0 / BSD-3-Clause / MPL-2.0"),
        )
        assertTrue(LicenseCatalogLoader.extractLicenseTags("No license mentioned here").isEmpty())
    }
}