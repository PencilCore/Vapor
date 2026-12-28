// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.content.Context

/**
 * 输入框草稿持久化：按会话 id（空串 = 主界面点「新对话」进来的新对话窗口）
 * 把还没发送的文字存进 SharedPreferences——退回主界面、切换会话或第二天再打开，
 * 输入框里仍然是上次没写完的内容。
 */
class ComposerDraftStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("vapor_ui", Context.MODE_PRIVATE)

    fun load(key: String): String = prefs.getString(prefKey(key), "").orEmpty()

    /** 保存草稿；文本为空时删掉对应键，不留空草稿。 */
    fun save(key: String, text: String) {
        val editor = prefs.edit()
        if (text.isEmpty()) editor.remove(prefKey(key)) else editor.putString(prefKey(key), text)
        editor.apply()
    }

    private fun prefKey(key: String): String = PREFIX + key

    private companion object {
        const val PREFIX = "composer_draft_"
    }
}