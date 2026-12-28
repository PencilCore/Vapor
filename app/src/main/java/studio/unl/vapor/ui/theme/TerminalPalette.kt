// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 终端（xterm.js）整套配色：画布底色、正文墨色、光标与选区、ANSI 16 色。
 * 由 [terminalPaletteFor] 按当前深浅模式与强调色派生：
 * - 深色沿用原近黑控制台与深底 ANSI 色板，光标 / 选区改取当前强调色；
 * - 浅色切到白底 + 深墨正文 + 浅底可读的 ANSI 色板（红绿黄与浅色状态色同色相），光标 / 选区同样取当前强调色。
 */
@Immutable
data class VaporTerminalPalette(
    val background: Color,
    val foreground: Color,
    val cursor: Color,
    val cursorAccent: Color,
    val selectionBackground: Color,
    val selectionInactiveBackground: Color,
    val black: Color,
    val red: Color,
    val green: Color,
    val yellow: Color,
    val blue: Color,
    val magenta: Color,
    val cyan: Color,
    val white: Color,
    val brightBlack: Color,
    val brightRed: Color,
    val brightGreen: Color,
    val brightYellow: Color,
    val brightBlue: Color,
    val brightMagenta: Color,
    val brightCyan: Color,
    val brightWhite: Color,
) {
    /** 转成 xterm.js `ITheme` 的 JSON 字符串（键名与 xterm.js 一致；只含固定色值，无需转义）。 */
    fun toXtermThemeJson(): String = buildString {
        append('{')
        fun field(name: String, value: String) {
            append('"').append(name).append("\":\"").append(value).append("\",")
        }
        field("background", background.toCssHex())
        field("foreground", foreground.toCssHex())
        field("cursor", cursor.toCssHex())
        field("cursorAccent", cursorAccent.toCssHex())
        field("selectionBackground", selectionBackground.toCssRgba())
        field("selectionInactiveBackground", selectionInactiveBackground.toCssRgba())
        field("black", black.toCssHex())
        field("red", red.toCssHex())
        field("green", green.toCssHex())
        field("yellow", yellow.toCssHex())
        field("blue", blue.toCssHex())
        field("magenta", magenta.toCssHex())
        field("cyan", cyan.toCssHex())
        field("white", white.toCssHex())
        field("brightBlack", brightBlack.toCssHex())
        field("brightRed", brightRed.toCssHex())
        field("brightGreen", brightGreen.toCssHex())
        field("brightYellow", brightYellow.toCssHex())
        field("brightBlue", brightBlue.toCssHex())
        field("brightMagenta", brightMagenta.toCssHex())
        field("brightCyan", brightCyan.toCssHex())
        field("brightWhite", brightWhite.toCssHex())
        setLength(length - 1)
        append('}')
    }
}

/** 按当前深浅模式与强调色派生终端配色；强调色做光标与选区色，让终端跟整体配色方案一致。 */
internal fun terminalPaletteFor(isLight: Boolean, accent: Color): VaporTerminalPalette =
    if (isLight) {
        VaporTerminalPalette(
            background = Color(0xFFFFFFFF),
            foreground = Color(0xFF1C1C1F),
            cursor = accent,
            cursorAccent = Color(0xFFFFFFFF),
            selectionBackground = accent.copy(alpha = 0.24f),
            selectionInactiveBackground = accent.copy(alpha = 0.12f),
            black = Color(0xFF1C1C1F),
            red = Color(0xFFB3261E),
            green = Color(0xFF237F50),
            yellow = Color(0xFF8A5A00),
            blue = Color(0xFF006EB0),
            magenta = Color(0xFF8E3FA8),
            cyan = Color(0xFF0F766E),
            white = Color(0xFF6E6E76),
            brightBlack = Color(0xFF5A5A62),
            brightRed = Color(0xFFC5221F),
            brightGreen = Color(0xFF1A7F37),
            brightYellow = Color(0xFF9A5B00),
            brightBlue = Color(0xFF0969DA),
            brightMagenta = Color(0xFFA23DB8),
            brightCyan = Color(0xFF0B7C93),
            brightWhite = Color(0xFF8C8C94),
        )
    } else {
        VaporTerminalPalette(
            background = Color(0xFF1A1A1A),
            foreground = Color(0xFFD8D8D8),
            cursor = accent,
            cursorAccent = Color(0xFF1A1A1A),
            selectionBackground = accent.copy(alpha = 0.32f),
            selectionInactiveBackground = accent.copy(alpha = 0.16f),
            black = Color(0xFF1A1A1A),
            red = Color(0xFFE06C75),
            green = Color(0xFF98C379),
            yellow = Color(0xFFD6B46A),
            blue = Color(0xFF61AFEF),
            magenta = Color(0xFFC678DD),
            cyan = Color(0xFF56B6C2),
            white = Color(0xFFD8D8D8),
            brightBlack = Color(0xFF6B6B6B),
            brightRed = Color(0xFFEF7E86),
            brightGreen = Color(0xFFB4D89A),
            brightYellow = Color(0xFFE8C97C),
            brightBlue = Color(0xFF82C3F5),
            brightMagenta = Color(0xFFD79BE8),
            brightCyan = Color(0xFF7FD0DA),
            brightWhite = Color(0xFFF2F2F2),
        )
    }

private fun Color.toCssHex(): String = "#" + (toArgb() and 0xFFFFFF).toString(16).padStart(6, '0')

private fun Color.toCssRgba(): String {
    val r = (red * 255f).roundToInt().coerceIn(0, 255)
    val g = (green * 255f).roundToInt().coerceIn(0, 255)
    val b = (blue * 255f).roundToInt().coerceIn(0, 255)
    return String.format(Locale.US, "rgba(%d,%d,%d,%.2f)", r, g, b, alpha)
}