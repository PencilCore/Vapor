// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

/** Debug 源集专用：adb 广播设置剪贴板，便于自动化往聊天输入框粘贴测试文本。 */
class DebugClipboardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text").orEmpty()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("vapor-debug", text))
    }
}