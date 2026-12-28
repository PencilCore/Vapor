// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceTabHistoryTest {
    @Test
    fun keepsSavedPositionWhenCurrentUrlMatches() {
        val (history, index) = reconcileTabHistory(
            savedHistory = listOf("https://a.com", "https://b.com", "https://c.com"),
            savedIndex = 1,
            savedUrl = "https://b.com",
        )
        assertEquals(listOf("https://a.com", "https://b.com", "https://c.com"), history)
        assertEquals(1, index)
    }

    @Test
    fun fixesDriftedIndexByFindingCurrentUrl() {
        val (history, index) = reconcileTabHistory(
            savedHistory = listOf("https://a.com", "https://b.com", "https://c.com"),
            savedIndex = 0,
            savedUrl = "https://c.com",
        )
        assertEquals(2, index)
        assertEquals("https://c.com", history[index])
    }

    @Test
    fun appendsCurrentUrlWhenItWasStillLoadingAndDropsForwardBranch() {
        val (history, index) = reconcileTabHistory(
            savedHistory = listOf("https://a.com", "https://b.com", "https://c.com"),
            savedIndex = 1,
            savedUrl = "https://d.com",
        )
        assertEquals(listOf("https://a.com", "https://b.com", "https://d.com"), history)
        assertEquals(2, index)
    }

    @Test
    fun ignoresBlankAndInternalUrls() {
        val (history, index) = reconcileTabHistory(
            savedHistory = listOf("about:blank", "data:text/html,x", "https://a.com"),
            savedIndex = 2,
            savedUrl = "https://a.com",
        )
        assertEquals(listOf("https://a.com"), history)
        assertEquals(0, index)
    }

    @Test
    fun emptyHistoryStartsWithCurrentUrl() {
        val (history, index) = reconcileTabHistory(emptyList(), -1, "https://a.com")
        assertEquals(listOf("https://a.com"), history)
        assertEquals(0, index)
    }
}