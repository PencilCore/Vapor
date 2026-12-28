// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 「系统小帮手」界面上的建议问法：chip 上显示的短标签 → 实际交给 Vapor 的完整提示词。 */
data class SystemHelperSuggestion(val label: String, val prompt: String)

/** 三条常用建议，分别对应 Vapor 现有的读屏 / 设备能力；都走同一轮普通对话。 */
val SystemHelperSuggestions: List<SystemHelperSuggestion> = listOf(
    SystemHelperSuggestion("屏幕上是什么？", "帮我看看当前屏幕上显示的是什么，简单说说"),
    SystemHelperSuggestion("总结当前屏幕", "总结一下我当前屏幕上的内容"),
    SystemHelperSuggestion("看看通知", "帮我看看最近的通知里有什么重要内容"),
)

/** 设置首页 / 小帮手设置页共用的默认助理状态摘要。 */
fun systemHelperStatusSummary(isDefault: Boolean, canRequestRole: Boolean): String = when {
    isDefault -> "已设为默认助理 · 长按主页键 / 电源键唤起"
    canRequestRole -> "未设置 · 设为默认助理，替代系统默认助理"
    else -> "未设置 · 需在系统「语音输入与助手」里选择 Vapor"
}

/** 小帮手设置项（本机 SharedPreferences 存档，独立于模型设置）。 */
@Serializable
data class SystemHelperSettings(
    /** 唤起后自动开始离线语音聆听；识别模型未就绪或没有麦克风权限时自动改用键盘输入。 */
    val autoListen: Boolean = true,
    /**
     * 小帮手会话优先在前台操作：直接在真实主屏上用 foreground 操作（过程可见），虚拟屏只作回退。
     * 关闭后小帮手会话回到「自动」屏幕倾向，由模型按需选择前台或后台虚拟屏。
     */
    val preferForeground: Boolean = true,
)

class SystemHelperStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_system_helper", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): SystemHelperSettings {
        val raw = prefs.getString(KEY, null) ?: return SystemHelperSettings()
        return runCatching { json.decodeFromString<SystemHelperSettings>(raw) }.getOrDefault(SystemHelperSettings())
    }

    fun save(settings: SystemHelperSettings) {
        prefs.edit().putString(KEY, json.encodeToString(settings)).apply()
    }

    private companion object {
        const val KEY = "settings_json"
    }
}