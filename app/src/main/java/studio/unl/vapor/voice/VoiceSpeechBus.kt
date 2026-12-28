// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 进程内朗读状态总线（跨 VoiceController 实例）：
 * - [speaking] 表示当前进程里是否有朗读正在出声，供后台朗读悬浮条等非 Compose 组件观察；
 * - [requestStop] 让悬浮条点按时可以直接让正在朗读的 VoiceController 闭嘴。
 */
object VoiceSpeechBus {
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private var activeToken: Any? = null
    private var stopAction: (() -> Unit)? = null

    /** 某次朗读开始出声：记下它，并登记停止回调。后开始的实例覆盖先开始的。 */
    @Synchronized
    fun started(token: Any, stop: () -> Unit) {
        activeToken = token
        stopAction = stop
        _speaking.value = true
    }

    /** 某次朗读结束：只有当它仍是当前登记的实例时才把状态清掉，避免旧协程误清新一轮朗读。 */
    @Synchronized
    fun finished(token: Any) {
        if (activeToken !== token) return
        activeToken = null
        stopAction = null
        _speaking.value = false
    }

    /** 立即标记为已静音（stopSpeaking 入口调用），不等播放协程收尾。 */
    @Synchronized
    fun silenced() {
        activeToken = null
        stopAction = null
        _speaking.value = false
    }

    /** 请求当前正在朗读的实例立即停止；当前没有实例在朗读时返回 false。 */
    fun requestStop(): Boolean {
        val stop = synchronized(this) { stopAction } ?: return false
        runCatching { stop() }
        return true
    }
}