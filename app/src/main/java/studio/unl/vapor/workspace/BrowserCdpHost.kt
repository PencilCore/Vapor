// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import com.pencilcore.vapor.bridge.CdpException
import com.pencilcore.vapor.bridge.CdpHost
import com.pencilcore.vapor.bridge.CdpPageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** 宿主 → 外部 CDP 事件上报入口（由 [BrowserCdpRuntime] 注册，BrowserSession 在页面加载节点调用）。 */
internal object CdpEventReporter {
    /** 回调参数：会话 key、标签 id、CDP 方法、参数。会话 key 用于拼出全局唯一的 page id。 */
    @Volatile
    var sink: ((conversationKey: String, tabId: Long, method: String, params: JsonObject) -> Unit)? = null
}

/**
 * [CdpHost] 的 Android 侧实现：把当前活跃会话的标签页暴露为 CDP page target，
 * 并把页面级命令转交给对应标签的 [BrowserSession.cdpDispatch]（每页队列 + PagePolicy）。
 *
 * page id 带会话 key（`<convKey>.tab-<tabId>`）：每个会话的标签 id 都从 1 开始，
 * 只带 tabId 会让不同会话的 `tab-1` 撞车；切走会话后旧 page id 也会因为不是当前活跃会话而被拒绝，
 * 不会把命令 / 事件串到另一个会话的浏览器上。
 */
internal class BrowserCdpHost(private val store: WorkspaceSessionStore) : CdpHost {
    override suspend fun pages(): List<CdpPageInfo> = withContext(Dispatchers.Main) {
        val (convKey, browser) = store.activeBrowserEntryOrNull() ?: return@withContext emptyList()
        browser.tabs.toList().map { tab ->
            CdpPageInfo(
                id = pageIdOf(convKey, tab.id),
                title = tab.tabTitle,
                url = if (tab.startPage) "about:blank" else tab.url.ifBlank { "about:blank" },
            )
        }
    }

    override suspend fun dispatch(pageId: String, method: String, params: JsonObject): JsonObject = withContext(Dispatchers.Main) {
        val (convKey, tabId) = parsePageId(pageId) ?: throw CdpException(-32000, "Unknown target: $pageId")
        val browser = store.activeExistingBrowserFor(convKey)
            ?: throw CdpException(-32000, "No active browser session for target: $pageId")
        val tab = browser.tabs.firstOrNull { it.id == tabId }
            ?: throw CdpException(-32000, "Unknown target: $pageId")
        browser.cdpDispatch(tab, method, params)
    }

    companion object {
        private const val TAB_SEP = ".tab-"

        fun pageIdOf(conversationKey: String, tabId: Long): String {
            val key = conversationKey.trim().ifEmpty { WorkspaceSessionStore.DRAFT_KEY }
            return "${WorkspaceSessions.safeDirName(key)}$TAB_SEP$tabId"
        }

        private fun parsePageId(pageId: String): Pair<String, Long>? {
            val cut = pageId.lastIndexOf(TAB_SEP)
            if (cut <= 0) return null
            val key = pageId.substring(0, cut)
            val tabId = pageId.substring(cut + TAB_SEP.length).toLongOrNull() ?: return null
            return key to tabId
        }
    }
}