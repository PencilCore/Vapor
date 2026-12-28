// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.web

import org.junit.Assert.assertEquals
import org.junit.Test

class WebUrlNormalizerTest {

    @Test
    fun stripsLegacyPlaceholderScheme() {
        assertEquals("https://example.com/a?x=1", WebUrlNormalizer.normalize("⟦UID_4⟧://example.com/a?x=1"))
        assertEquals("https://example.com/", WebUrlNormalizer.normalize("  ⟦UID_12⟧://example.com/ "))
    }

    @Test
    fun addsHttpsToSchemeLessHosts() {
        assertEquals("https://example.com/path", WebUrlNormalizer.normalize("example.com/path"))
        assertEquals("https://localhost:3000", WebUrlNormalizer.normalize("localhost:3000"))
        assertEquals("https://93.184.216.34/x", WebUrlNormalizer.normalize("93.184.216.34/x"))
        assertEquals("https://example.com/", WebUrlNormalizer.normalize("//example.com/"))
    }

    @Test
    fun leavesExistingSchemesAndSearchQueriesAlone() {
        assertEquals("http://example.com/", WebUrlNormalizer.normalize("http://example.com/"))
        assertEquals("https://example.com/", WebUrlNormalizer.normalize("https://example.com/"))
        assertEquals("上海天气", WebUrlNormalizer.normalize("上海天气"))
        assertEquals("fixture test", WebUrlNormalizer.normalize("fixture test"))
    }
}