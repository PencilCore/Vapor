// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

/**
 * 边识别边回填时的预览稳定器。
 *
 * 中间结果经常先把末尾改短、下一次又长回来；如果逐次照搬，输入框里的字会忽长忽短前后跳。
 * 规则：变长立即跟上；变短后要持续 [holdMs] 仍没长回来才收拢（中间若出现别的短文本则重新计时）。
 */
internal class PreviewStabilizer(private val holdMs: Long = 600L) {
    private var shown = ""
    private var pendingShort = ""
    private var pendingSince = 0L

    /** 传入最新预览，返回应显示的文本；null 表示本次不更新。 */
    fun offer(text: String, nowMs: Long): String? {
        if (text == shown) {
            pendingShort = ""
            return null
        }
        if (text.length >= shown.length) {
            shown = text
            pendingShort = ""
            return shown
        }
        if (pendingShort != text) {
            pendingShort = text
            pendingSince = nowMs
            return null
        }
        if (nowMs - pendingSince < holdMs) return null
        shown = text
        pendingShort = ""
        return shown
    }

    fun reset() {
        shown = ""
        pendingShort = ""
        pendingSince = 0L
    }
}

/**
 * 送 sherpa 离线识别前在句首 / 句尾补一点静音（句首 160ms、句尾 320ms）：
 * 句段两端直接压在硬边界上时，离线模型更容易漏字或把末字读破。
 */
internal fun padForOfflineAsr(samples: FloatArray, sampleRate: Int = 16000): FloatArray {
    if (samples.isEmpty()) return samples
    val lead = sampleRate * 160 / 1000
    val trail = sampleRate * 320 / 1000
    val out = FloatArray(lead + samples.size + trail)
    System.arraycopy(samples, 0, out, lead, samples.size)
    return out
}