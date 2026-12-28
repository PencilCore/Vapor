// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Structured UI tree node for automation consumers.
 *
 * This is the machine-readable counterpart of the compact per-line tree text returned by
 * `display(action="ui")` / the accessibility service dump. Coordinates are always in the
 * source display pixel space (the same space used by tap / swipe gestures); bounds are
 * reported via [bounds], and [centerX] / [centerY] are the tap point used by default.
 */
data class UiTreeNode(
    val text: String,
    val description: String,
    val className: String,
    val viewId: String?,
    val bounds: Rect,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val selected: Boolean,
    val focused: Boolean,
    val enabled: Boolean,
    val visible: Boolean,
    val children: List<UiTreeNode> = emptyList(),
) {
    val centerX: Int get() = bounds.centerX()
    val centerY: Int get() = bounds.centerY()

    /** Combined label shown to a model: text first, then content description. */
    val label: String
        get() = text.ifEmpty { description }
}

/**
 * One captured UI tree for a display.
 *
 * [nodes] holds the visible application windows; [activePackage] / [activeTitle] identify the
 * foreground window, and [windowSignature] is a window-id/type/pkg/title signature used to
 * detect page switches. [availableDisplayIds] lists displays the accessibility channel could
 * see at capture time.
 */
data class UiTreeSnapshot(
    val displayId: Int,
    val windowCount: Int,
    val activePackage: String,
    val activeTitle: String,
    val windowSignature: String,
    val availableDisplayIds: List<Int>,
    val nodes: List<UiTreeNode>,
)

/**
 * Pure mapper from accessibility node trees to [UiTreeNode]. Reused by the app-side
 * accessibility service and the privileged helper so the structured interface matches the
 * compact text tree line for line.
 */
object UiTreeMapper {
    const val MAX_DEPTH = 48

    /** Whether the node is a WebView / browser container (its descendants carry the web content). */
    fun isWebViewContainer(node: AccessibilityNodeInfo): Boolean {
        val cls = runCatching { node.className?.toString() }.getOrNull() ?: return false
        return cls.endsWith("WebView") || cls.contains("webview", ignoreCase = true)
    }

    /** Read the node's primary label: text, then content description, then state description. */
    fun primaryLabel(node: AccessibilityNodeInfo): String {
        val text = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
        if (text.isNotEmpty()) return text
        val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
        if (desc.isNotEmpty()) return desc
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            runCatching { node.stateDescription?.toString() }.getOrNull()?.trim()?.let { if (it.isNotEmpty()) return it }
        }
        return ""
    }

    /**
     * Walk one node and its descendants. Returns null only when the node itself is null.
     * A node with no readable label and no interactive role still appears as a container node
     * (so WebView / ScrollView / LinearLayout wrappers are not lost), and its subtree is kept.
     */
    fun fromNode(node: AccessibilityNodeInfo, depth: Int = 0): UiTreeNode? {
        val bounds = Rect()
        runCatching { node.getBoundsInScreen(bounds) }
        val className = runCatching { node.className?.toString() }.getOrNull()
            ?.substringAfterLast('.').orEmpty()
        val viewId = runCatching { node.viewIdResourceName }.getOrNull()
            ?.substringAfterLast('/').orEmpty().ifEmpty { null }
        val clickable = runCatching { node.isClickable }.getOrDefault(false)
        val longClickable = runCatching { node.isLongClickable }.getOrDefault(false)
        val editable = runCatching { node.isEditable }.getOrDefault(false)
        val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
        val checkable = runCatching { node.isCheckable }.getOrDefault(false)
        val checked = runCatching { node.isChecked }.getOrDefault(false)
        val selected = runCatching { node.isSelected }.getOrDefault(false)
        val focused = runCatching { node.isFocused }.getOrDefault(false)
        val enabled = runCatching { node.isEnabled }.getOrDefault(true)
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        val children = if (depth < MAX_DEPTH) {
            val count = runCatching { node.childCount }.getOrDefault(0)
            (0 until count).mapNotNull { index ->
                runCatching { node.getChild(index) }.getOrNull()?.let { fromNode(it, depth + 1) }
            }
        } else {
            emptyList()
        }
        return UiTreeNode(
            text = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim(),
            description = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim(),
            className = className,
            viewId = viewId,
            bounds = bounds,
            clickable = clickable,
            longClickable = longClickable,
            editable = editable,
            scrollable = scrollable,
            checkable = checkable,
            checked = checked,
            selected = selected,
            focused = focused,
            enabled = enabled,
            visible = visible,
            children = children,
        )
    }

    /** Map a list of window roots to structured nodes. */
    fun fromRoots(roots: List<AccessibilityNodeInfo>): List<UiTreeNode> =
        roots.mapNotNull { fromNode(it) }

    /** 悬浮标注用的节点预算：再大的界面最多读这么多个节点，避免富界面把一次快照拖到几秒。 */
    const val LITE_MAX_NODES = 900

    /**
     * 悬浮标注（画编号 / 语音点按）专用的轻量映射：
     * - 每个节点少读 5~6 次无障碍跨进程属性（viewId、longClickable 之外的 checked/selected/focused 都不读），
     *   这些属性每次都是 binder 往返，目标 App 主线程忙时一次要等几毫秒；
     * - `isVisibleToUser == false` 的节点整棵子树直接跳过（读一个属性就省掉整棵子树的读取）；
     * - 超过 [LITE_MAX_NODES] 个节点后停止遍历。
     * 返回的 [UiTreeNode] 字段口径与 [fromNode] 一致（未读的字段给默认值），标注层只用 bounds / 文字 / 交互标记。
     */
    fun fromRootsLite(roots: List<AccessibilityNodeInfo>): List<UiTreeNode> {
        val budget = intArrayOf(LITE_MAX_NODES)
        return roots.mapNotNull { fromNodeLite(it, 0, budget) }
    }

    private fun fromNodeLite(node: AccessibilityNodeInfo, depth: Int, budget: IntArray): UiTreeNode? {
        if (budget[0] <= 0) return null
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        if (!visible) return null
        budget[0]--
        val bounds = Rect()
        runCatching { node.getBoundsInScreen(bounds) }
        val className = runCatching { node.className?.toString() }.getOrNull()
            ?.substringAfterLast('.').orEmpty()
        val children = if (depth < MAX_DEPTH && budget[0] > 0) {
            val count = runCatching { node.childCount }.getOrDefault(0)
            val list = ArrayList<UiTreeNode>(minOf(count, 16))
            for (index in 0 until count) {
                if (budget[0] <= 0) break
                val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
                fromNodeLite(child, depth + 1, budget)?.let { list += it }
            }
            list
        } else {
            emptyList()
        }
        return UiTreeNode(
            text = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim(),
            description = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim(),
            className = className,
            viewId = null,
            bounds = bounds,
            clickable = runCatching { node.isClickable }.getOrDefault(false),
            longClickable = runCatching { node.isLongClickable }.getOrDefault(false),
            editable = runCatching { node.isEditable }.getOrDefault(false),
            scrollable = runCatching { node.isScrollable }.getOrDefault(false),
            checkable = runCatching { node.isCheckable }.getOrDefault(false),
            checked = false,
            selected = false,
            focused = false,
            enabled = runCatching { node.isEnabled }.getOrDefault(true),
            visible = true,
            children = children,
        )
    }
}
