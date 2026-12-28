// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import io.ratex.DisplayList
import io.ratex.RaTeXEngine
import io.ratex.RaTeXException
import java.util.concurrent.atomic.AtomicBoolean

/** LaTeX 源码到 RaTeX 显示列表的编译器；排版失败返回 null，由调用方回退为源码文本。 */
internal fun interface FormulaLayoutSource {
    fun compile(latex: String, display: Boolean): DisplayList?
}

/**
 * 模型常把论文里的 \label / \eqref 原样带进公式，而 RaTeX 不认这些交叉引用辅助命令，
 * 只要出现一个就会让整条公式解析失败。这里在送进引擎前把它们裁掉，其余源码保持原样。
 */
internal fun normalizeFormulaForEngine(input: String): String {
    if (input.indexOf('\\') < 0) return input
    val out = StringBuilder(input.length)
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if (ch != '\\') {
            out.append(ch)
            i++
            continue
        }
        // 换行符 \\ 不是命令，成对跳过
        if (i + 1 < input.length && input[i + 1] == '\\') {
            out.append("\\\\")
            i += 2
            continue
        }
        var end = i + 1
        while (end < input.length && input[end].isLetter()) end++
        val name = input.substring(i + 1, end)
        when (name) {
            "label" -> {
                val next = skipBracedGroup(input, skipSpaces(input, end))
                if (next > 0) {
                    i = next
                } else {
                    out.append(input, i, end)
                    i = end
                }
            }
            "ref", "eqref" -> {
                val next = skipBracedGroup(input, skipSpaces(input, end))
                if (next > 0) {
                    out.append("(?)")
                    i = next
                } else {
                    out.append(input, i, end)
                    i = end
                }
            }
            else -> {
                out.append(input, i, end)
                i = end
            }
        }
    }
    return out.toString()
}

private fun skipSpaces(s: String, from: Int): Int {
    var p = from
    while (p < s.length && s[p] == ' ') p++
    return p
}

/** 若 [from] 处是 `{...}` 则返回右花括号之后的下标，否则返回 -1。 */
private fun skipBracedGroup(s: String, from: Int): Int {
    if (from >= s.length || s[from] != '{') return -1
    var depth = 0
    var p = from
    while (p < s.length) {
        when (s[p]) {
            '\\' -> p++ // 跳过被转义的字符（如 \{ \}）
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return p + 1
            }
        }
        p++
    }
    return -1
}

internal object RatexLayoutSource : FormulaLayoutSource {
    private const val INK_SENTINEL = 0
    private val broken = AtomicBoolean(false)

    /**
     * 用全透明色编译，结果只与公式内容和 display 标志有关，可被不同主题、字号共享。
     * 原生库缺失或 ABI 不兼容（LinkageError）时永久降级，不再重复尝试加载。
     */
    override fun compile(latex: String, display: Boolean): DisplayList? {
        val source = normalizeFormulaForEngine(latex).trim()
        if (broken.get() || source.isEmpty() || source.indexOf('\u0000') >= 0) return null
        return try {
            RaTeXEngine.parseBlocking(latex = source, displayMode = display, color = INK_SENTINEL)
        } catch (_: RaTeXException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: LinkageError) {
            broken.set(true)
            null
        }
    }
}