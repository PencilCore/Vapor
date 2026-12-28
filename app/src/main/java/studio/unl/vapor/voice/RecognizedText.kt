// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

/**
 * 把识别文本接到输入框已有内容后面：
 * - 输入框为空直接作为内容；
 * - 已有内容以空白结尾直接拼接；
 * - 两边都是拉丁字母 / 数字时补一个空格，中文与中文直接相连，避免多余空格。
 */
fun appendRecognizedText(existing: String, recognized: String): String {
    val add = recognized.trim()
    if (add.isEmpty()) return existing
    if (existing.isEmpty()) return add
    if (existing.last().isWhitespace()) return existing + add
    val left = existing.last()
    val right = add.first()
    val needSpace = (left.isLetterOrDigit() && left.code < 0x2E80 && right.isLetterOrDigit() && right.code < 0x2E80)
    return if (needSpace) "$existing $add" else existing + add
}