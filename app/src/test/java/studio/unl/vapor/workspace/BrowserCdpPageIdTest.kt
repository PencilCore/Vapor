// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CDP page id 必须带会话 key：不同会话的 tab-1 不能撞成同一个 page target。 */
class BrowserCdpPageIdTest {
    @Test
    fun pageIdsDifferAcrossConversations() {
        val a = BrowserCdpHost.pageIdOf("conv-a", 1)
        val b = BrowserCdpHost.pageIdOf("conv-b", 1)
        val draft = BrowserCdpHost.pageIdOf(WorkspaceSessionStore.DRAFT_KEY, 1)
        assertNotEquals(a, b)
        assertNotEquals(a, draft)
        assertNotEquals(draft, b)
        assertTrue(a.contains("conv-a"))
        assertTrue(a.endsWith(".tab-1"))
    }
}