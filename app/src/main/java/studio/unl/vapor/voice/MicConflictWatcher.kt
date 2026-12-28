// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import android.content.Context
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * 监听「别的应用正在使用麦克风」：Vapor 朗读期间一旦有外部录音活动，就立刻闭嘴。
 *
 * - Android 10+ 注册 [AudioManager.AudioRecordingCallback]，录音配置一变（其他应用开录）马上回调；
 * - 同时提供 [isOtherAppUsingMic] 轮询（[AudioManager.activeRecordingConfigurations] 从 API 24 起可用），
 *   覆盖回调延迟或不触发的机型。
 *
 * 朗读时 Vapor 自己不占用麦克风（语音输入开始前会先停掉朗读），所以只要活跃录音配置非空就说明是别的应用在用麦克风。
 */
internal class MicConflictWatcher(context: Context) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private var registered = false
    private var onConflict: (() -> Unit)? = null

    private val callback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            if (configs.isNullOrEmpty()) return
            if (configs.any { isOtherClient(it) }) onConflict?.invoke()
        }
    }

    /** 这条活跃录音配置是不是「别的应用」：本应用自己的录音（如播报期间的开口打断检测）不算冲突。 */
    private fun isOtherClient(config: AudioRecordingConfiguration): Boolean {
        val session = runCatching { config.clientAudioSessionId }.getOrDefault(0)
        if (session != 0 && ownSessions.contains(session)) return false
        // 部分机型 clientAudioSessionId 拿不到；能拿到 clientUid 时直接按 UID 判断（Android 12+）。
        val uid = runCatching {
            val m = AudioRecordingConfiguration::class.java.getMethod("getClientUid")
            (m.invoke(config) as? Int) ?: -1
        }.getOrDefault(-1)
        if (uid == android.os.Process.myUid()) return false
        return true
    }

    /**
     * 当前系统里是否存在**别的应用**正在录音的客户端。
     * Vapor 自己播报时会开一个「开口打断检测」录音（AEC 回声消除），它的 sessionId 通过 [registerOwnSession] 登记，
     * 这里会被过滤掉，不会把自家打断检测误判成别的应用占用麦克风而把朗读掐掉。
     */
    fun isOtherAppUsingMic(): Boolean {
        val configs = runCatching { audioManager?.activeRecordingConfigurations }.getOrNull() ?: return false
        return configs.any { isOtherClient(it) }
    }

    /** 开始监听；[onConflict] 可能在任意线程被调用。重复调用会替换回调。 */
    fun start(onConflict: () -> Unit) {
        this.onConflict = onConflict
        if (registered || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val am = audioManager ?: return
        registered = runCatching {
            am.registerAudioRecordingCallback(callback, mainHandler)
            true
        }.getOrDefault(false)
    }

    fun stop() {
        onConflict = null
        if (!registered) return
        registered = false
        runCatching { audioManager?.unregisterAudioRecordingCallback(callback) }
    }

    companion object {
        /** 本应用自己登记的录音 sessionId（开口打断检测等），冲突检测时跳过。 */
        private val ownSessions: MutableSet<Int> = java.util.Collections.synchronizedSet(mutableSetOf())

        fun registerOwnSession(sessionId: Int) {
            if (sessionId != 0) ownSessions.add(sessionId)
        }

        fun unregisterOwnSession(sessionId: Int) {
            if (sessionId != 0) ownSessions.remove(sessionId)
        }
    }
}