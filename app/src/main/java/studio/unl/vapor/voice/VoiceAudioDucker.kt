// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log

/**
 * 语音输入 / 朗读回复期间自动处理其他应用的声音：
 * - 语音输入（录音到识别收尾）：直接把媒体音量（STREAM_MUSIC）静音到 0，结束后恢复原音量。
 *   不依赖其他应用是否遵守音频焦点，音乐、视频、游戏都会被静音，麦克风拾音也更干净。
 *   开始录音前 Vapor 已经停掉自己的朗读，静音期间不会把自己的声音一起静掉。
 * - 朗读回复：申请 AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK 音频焦点，让正在播放的媒体自动闪避；
 *   这里不能直接调低 STREAM_MUSIC，否则 Vapor 自己的朗读音量也会一起变小。
 * 朗读收尾与下一次录音可能短暂重叠，用 token 计数，所有语音操作都结束才恢复。
 */
internal class VoiceAudioDucker(context: Context) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val focusTokens = LinkedHashSet<Any>()
    private val volumeTokens = LinkedHashSet<Any>()
    private var focusHeld = false
    private var savedMediaVolume: Int? = null

    private val focusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change ->
                Log.i(TAG, "audio focus change: ${focusChangeName(change)}")
            }
            .build()
    }

    /** [muteMediaVolume] 为 true 时静音媒体流（语音输入）；否则只申请闪避焦点（朗读回复）。 */
    fun acquire(token: Any, muteMediaVolume: Boolean) {
        synchronized(this) {
            if (muteMediaVolume) {
                if (volumeTokens.add(token) && volumeTokens.size == 1) muteMediaVolumeLocked()
            } else {
                if (focusTokens.add(token) && !focusHeld) requestFocusLocked()
            }
        }
    }

    fun release(token: Any) {
        synchronized(this) {
            if (volumeTokens.remove(token) && volumeTokens.isEmpty()) restoreMediaVolumeLocked()
            if (focusTokens.remove(token) && focusTokens.isEmpty()) abandonFocusLocked()
        }
    }

    /** 语音总控销毁时的兜底恢复，避免焦点或音量停留在静音 / 闪避状态。 */
    fun releaseAll() {
        synchronized(this) {
            volumeTokens.clear()
            focusTokens.clear()
            restoreMediaVolumeLocked()
            abandonFocusLocked()
        }
    }

    private fun muteMediaVolumeLocked() {
        val am = audioManager ?: return
        if (savedMediaVolume != null) return
        val current = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: return
        if (current <= 0) return
        val applied = runCatching {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        }.isSuccess
        if (!applied) return
        val actual = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 0
        if (actual != 0) return
        savedMediaVolume = current
        Log.i(TAG, "media volume muted: $current -> 0")
    }

    private fun restoreMediaVolumeLocked() {
        val original = savedMediaVolume ?: return
        savedMediaVolume = null
        val am = audioManager ?: return
        val current = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: return
        if (current != 0) {
            // 静音期间用户自己调了音量：以用户的新音量为准，不要覆盖回去。
            Log.i(TAG, "media volume changed during mute (0 -> $current), keep it")
            return
        }
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0) }
            .onSuccess { Log.i(TAG, "media volume restored: $current -> $original") }
            .onFailure { Log.w(TAG, "media volume restore failed", it) }
    }

    private fun requestFocusLocked() {
        val am = audioManager ?: return
        val result = runCatching { am.requestAudioFocus(focusRequest) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        focusHeld = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        Log.i(TAG, "duck focus request result=$result")
    }

    private fun abandonFocusLocked() {
        if (!focusHeld) return
        focusHeld = false
        runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
        Log.i(TAG, "duck focus abandoned")
    }

    private fun focusChangeName(change: Int): String = when (change) {
        AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
        AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT"
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "LOSS_TRANSIENT_CAN_DUCK"
        else -> change.toString()
    }

    companion object {
        private const val TAG = "VaporAudioDuck"
    }
}