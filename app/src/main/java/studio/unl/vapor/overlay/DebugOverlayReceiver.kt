// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 临时真机验证入口：验证完立即删除，不进入最终构建。 */
class DebugOverlayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "studio.unl.vapor.DEBUG_VIRTUAL_SHOW" -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val manager = VirtualDisplayManager.get(context.applicationContext)
                        val wanted = intent.getStringExtra("id")?.takeIf { it.isNotBlank() }
                        var info = wanted?.let { manager.info(it) } ?: manager.list().firstOrNull()
                        if (info == null) {
                            runCatching { manager.openApp("com.android.settings", -2, null) }
                                .onSuccess { info = manager.info(it.id) }
                                .onFailure { Log.w("DebugOverlay", "openApp failed, fallback fake virtual ball", it) }
                        }
                        val id = info?.id
                        val pkg = info?.packageName ?: "com.android.settings"
                        withContext(Dispatchers.Main) {
                            AgentRunControl.onRunStarted()
                            AgentRunControl.setStage("正在查看设置")
                            VirtualDisplayOverlayBus.activate(id, pkg, "设置", "点击屏幕")
                        }
                        Log.i("DebugOverlay", "virtual ball activated id=$id pkg=$pkg")
                    } catch (t: Throwable) {
                        Log.e("DebugOverlay", "activate failed", t)
                    } finally {
                        pending.finish()
                    }
                }
            }
            "studio.unl.vapor.DEBUG_HIDE_BALL" -> {
                VirtualDisplayOverlayBus.dismiss()
                com.pencilcore.vapor.android.ForegroundOverlayBus.dismiss()
                AgentRunControl.stop()
            }
            // 仅调试：只激活主屏前台球，不建虚拟屏（避免验证时留下虚拟屏会话）。
            "studio.unl.vapor.DEBUG_BALL_SHOW" -> {
                val pending = goAsync()
                val stageExtra = intent.getStringExtra("stage")
                val thoughtExtra = intent.getStringExtra("thought").orEmpty()
                val outputExtra = intent.getStringExtra("output").orEmpty()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val pkg = runCatching { com.pencilcore.vapor.android.VaporAccessibilityService.foregroundPackage() }.getOrNull()
                        val label = pkg?.let {
                            runCatching {
                                val pm = context.packageManager
                                pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString()
                            }.getOrNull()
                        } ?: "前台操作"
                        withContext(Dispatchers.Main) {
                            AgentRunControl.onRunStarted()
                            AgentRunControl.setStage(stageExtra?.takeIf { it.isNotBlank() } ?: "正在操作前台")
                            AgentRunControl.setStageOutput(outputExtra)
                            if (thoughtExtra.isNotBlank()) AgentRunControl.setThought(thoughtExtra)
                            com.pencilcore.vapor.android.ForegroundOverlayBus.activate(pkg, label, "点击屏幕")
                        }
                        Log.i("DebugOverlay", "foreground ball activated pkg=$pkg label=$label")
                    } catch (t: Throwable) {
                        Log.e("DebugOverlay", "foreground activate failed", t)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}