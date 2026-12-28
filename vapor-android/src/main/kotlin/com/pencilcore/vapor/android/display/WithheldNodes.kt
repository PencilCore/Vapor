// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 「应用主动清空无障碍节点（withheld）」识别。
 *
 * 部分聊天应用在较新版本中对第三方无障碍服务返回空白节点：根节点带包名，但无子节点、bounds 为空矩形、class 为空串。
 * 它和「自绘画布 / 页面还没渲染」不同：后者根节点有真实 bounds 或类名，只是没有可读文字。
 * 判定刻意写窄（四个条件同时满足，且排除 Vapor 自己的包），避免把普通页面误判成被清空。
 */
fun isWithheldRootNode(
    packageName: String?,
    ownPackage: String,
    childCount: Int,
    hasBounds: Boolean,
    className: String?,
): Boolean {
    if (packageName.isNullOrBlank() || ownPackage.isBlank() || packageName == ownPackage) return false
    return childCount == 0 && !hasBounds && className.isNullOrBlank()
}

/** AccessibilityNodeInfo 版 [isWithheldRootNode]。 */
fun isWithheldRoot(node: AccessibilityNodeInfo, ownPackage: String): Boolean {
    val packageName = runCatching { node.packageName?.toString() }.getOrNull()
    val childCount = runCatching { node.childCount }.getOrDefault(0)
    val rect = Rect()
    runCatching { node.getBoundsInScreen(rect) }
    val hasBounds = rect.width() > 0 && rect.height() > 0
    val className = runCatching { node.className?.toString() }.getOrNull()
    return isWithheldRootNode(packageName, ownPackage, childCount, hasBounds, className)
}