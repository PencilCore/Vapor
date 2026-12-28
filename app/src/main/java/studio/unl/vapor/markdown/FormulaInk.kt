// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import androidx.compose.ui.graphics.Color
import io.ratex.DisplayItem
import io.ratex.DisplayList
import io.ratex.RaTeXColor

/**
 * 把编译时写入的透明哨兵色替换成当前正文墨色。
 * 规则：不透明项（`\color` 显式指定）原样保留；透明项填墨色；半透明项在墨色半透明时叠乘透明度。
 */
internal fun DisplayList.recolorInk(ink: Color): DisplayList {
    if (items.isEmpty()) return this
    return copy(items = items.map { item ->
        when (item) {
            is DisplayItem.GlyphPath -> item.copy(color = item.color.underInk(ink))
            is DisplayItem.Line -> item.copy(color = item.color.underInk(ink))
            is DisplayItem.Rect -> item.copy(color = item.color.underInk(ink))
            is DisplayItem.Path -> item.copy(color = item.color.underInk(ink))
        }
    })
}

private fun RaTeXColor.underInk(ink: Color): RaTeXColor {
    if (a > 0f) return if (ink.alpha < 1f) copy(a = a * ink.alpha) else this
    return RaTeXColor(r = ink.red, g = ink.green, b = ink.blue, a = ink.alpha)
}