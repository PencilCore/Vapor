// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

/**
 * 松手后继续采集尾音的时长决策（纯函数，便于单测）。
 *
 * 用户常常在最后一个字的尾音还没落下时就松开手指；另外音频驱动缓冲里也可能还有没读出来的尾帧。
 * 所以停止录音时不立刻关麦：
 * - 停止前 [VOICE_HOLD_WINDOW_MS] 内 VAD 还判定有人声 → 再采 [TAIL_CAPTURE_MS]；
 * - 否则也留 [BASE_DRAIN_MS] 把驱动缓冲排空，避免“说完立刻停”漏字。
 *
 * 自动静音停止（已经连续静音很久）和取消录音不适用本策略。
 */
internal object StopTailPolicy {
    /** 停止前这段时间内还有人声，就认为“话音未落”。 */
    const val VOICE_HOLD_WINDOW_MS = 500L
    /** 话音未落时多录一小段，接住尾音。 */
    const val TAIL_CAPTURE_MS = 300L
    /** 其余情况也留一小段时间排空音频采集驱动的尾帧。 */
    const val BASE_DRAIN_MS = 140L

    fun tailMs(nowMs: Long, lastSpeechAtMs: Long): Long {
        if (lastSpeechAtMs <= 0L) return BASE_DRAIN_MS
        val age = nowMs - lastSpeechAtMs
        return if (age < VOICE_HOLD_WINDOW_MS) TAIL_CAPTURE_MS else BASE_DRAIN_MS
    }
}