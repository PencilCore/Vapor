// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pencilcore.vapor.android.DeviceTools
import com.pencilcore.vapor.core.TextContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 临时真机验收入口（仅 debug 构建）：直接执行 set_timer 工具并打印结果。 */
class DebugTimerToolReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val action = intent.getStringExtra("action") ?: "cancel"
                val params = buildJsonObject {
                    put("action", action)
                    intent.getStringExtra("duration")?.let { put("duration", it) }
                    intent.getStringExtra("label")?.let { put("label", it) }
                    if (intent.hasExtra("minutes")) put("minutes", intent.getIntExtra("minutes", 0))
                    if (intent.hasExtra("seconds")) put("seconds", intent.getIntExtra("seconds", 0))
                }
                val tool = DeviceTools(context).all().first { it.tool.name == "set_timer" }.tool
                val result = tool.execute("debug-timer", params, null, null)
                val text = result.content.filterIsInstance<TextContent>().joinToString("") { it.text }
                Log.i("VaporTimerE2E", "action=$action isError=${result.isError} :: $text")
            } catch (t: Throwable) {
                Log.e("VaporTimerE2E", "FAIL action=${intent.getStringExtra("action")}", t)
            } finally {
                pending.finish()
            }
        }
    }
}