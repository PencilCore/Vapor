// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.DisplayCutout
import android.view.WindowInsets
import android.view.WindowManager

/**
 * Source-display geometry for coordinate mapping.
 *
 * Tree node bounds and tap/swipe gestures live in the source display pixel space. The vision
 * screenshot is an encoded frame that may be scaled down for token budget; the model must map
 * image fractions back to this source space. [statusBarInsetPx] / [navBarInsetPx] / [cutoutTopPx]
 * describe the system bars and cutout offset so a top-row target is not mistaken for the status bar.
 */
data class ScreenGeometry(
    val width: Int,
    val height: Int,
    val statusBarInsetPx: Int,
    val navBarInsetPx: Int,
    val cutoutTopPx: Int,
) {
    /** Whether the point is inside the source display bounds. */
    fun contains(x: Float, y: Float): Boolean =
        x >= 0f && y >= 0f && x < width.toFloat() && y < height.toFloat()

    /** Human-readable geometry line attached to the tree header. */
    fun toHeaderLine(): String =
        "screen=${width}x${height} status_bar=${statusBarInsetPx} nav_bar=${navBarInsetPx} cutout=${cutoutTopPx}"

    companion object {
        /** Read the geometry for the default display the app is attached to. Never throws. */
        fun from(context: Context): ScreenGeometry {
            val fallback = fallbackMetrics(context)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return fallback
            return runCatching { readFromWindowMetrics(context) }.getOrDefault(fallback)
        }

        private fun readFromWindowMetrics(context: Context): ScreenGeometry {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = wm.currentWindowMetrics
            val bounds: Rect = metrics.bounds
            val insets: WindowInsets = metrics.windowInsets
            val statusBar = insets.getInsets(WindowInsets.Type.statusBars()).top
            val navBar = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            val cutout: DisplayCutout? = insets.displayCutout
            val cutoutTop = cutout?.boundingRects?.maxOfOrNull { it.top } ?: 0
            return ScreenGeometry(
                width = bounds.width().coerceAtLeast(1),
                height = bounds.height().coerceAtLeast(1),
                statusBarInsetPx = statusBar,
                navBarInsetPx = navBar,
                cutoutTopPx = cutoutTop,
            )
        }

        private fun fallbackMetrics(context: Context): ScreenGeometry {
            val res = context.resources
            val statusBar = runCatching {
                val id = res.getIdentifier("status_bar_height", "dimen", "android")
                if (id != 0) res.getDimensionPixelSize(id) else 0
            }.getOrDefault(0)
            val navBar = runCatching {
                val id = res.getIdentifier("navigation_bar_height", "dimen", "android")
                if (id != 0) res.getDimensionPixelSize(id) else 0
            }.getOrDefault(0)
            return ScreenGeometry(
                width = res.displayMetrics.widthPixels.coerceAtLeast(1),
                height = res.displayMetrics.heightPixels.coerceAtLeast(1),
                statusBarInsetPx = statusBar,
                navBarInsetPx = navBar,
                cutoutTopPx = 0,
            )
        }
    }
}
