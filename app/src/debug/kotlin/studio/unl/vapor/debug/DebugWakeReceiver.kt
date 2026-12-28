// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import studio.unl.vapor.resources.ResourceManager
import studio.unl.vapor.voice.VoiceModels
import studio.unl.vapor.voice.toResourceSpec
import studio.unl.vapor.wake.KeywordSpotterEngine
import studio.unl.vapor.wake.WakeKeywords
import studio.unl.vapor.wake.WakeWordService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 语音唤醒调试入口（仅 debug 构建，adb 可发广播）：
 * - `studio.unl.vapor.DEBUG_WAKE_TRIGGER`：让语音唤醒服务直接走「命中后」分支（验证后台拉起小帮手）；
 * - `studio.unl.vapor.DEBUG_WAKE_TEST`（extra `wav`=设备上的 16k 16bit 单声道 wav 路径）：
 *   用与常驻服务完全相同的 [KeywordSpotterEngine] 离线跑一遍 wav，结果写到 logcat 的 `VaporWakeDebug`。
 */
class DebugWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TRIGGER -> {
                runCatching {
                    context.startForegroundService(
                        Intent(context, WakeWordService::class.java).setAction(WakeWordService.ACTION_DEBUG_HIT),
                    )
                }.onFailure { Log.w(TAG, "trigger failed: ${it.message}") }
            }
            ACTION_TEST -> {
                val path = intent.getStringExtra("wav") ?: return
                val pendingResult = goAsync()
                Thread {
                    val out = runCatching { runWav(context.applicationContext, File(path)) }
                        .getOrElse { "ERROR ${it.javaClass.simpleName}: ${it.message}" }
                    Log.i(TAG, out)
                    pendingResult.finish()
                }.start()
            }
        }
    }

    private fun runWav(context: Context, file: File): String {
        val bytes = file.readBytes()
        val dataOffset = findDataOffset(bytes)
        val count = (bytes.size - dataOffset) / 2
        val shorts = ShortArray(count)
        ByteBuffer.wrap(bytes, dataOffset, count * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        val rm = ResourceManager.get(context)
        val spec = VoiceModels.WAKE.toResourceSpec()
        val engine = KeywordSpotterEngine(rm.dirOf(spec), WakeKeywords.ensureFile(context))
        val hits = ArrayList<String>()
        val chunk = 1600
        var i = 0
        try {
            while (i < shorts.size) {
                val end = minOf(i + chunk, shorts.size)
                val f = FloatArray(end - i) { shorts[i + it] / 32768f }
                engine.accept(f, KeywordSpotterEngine.SAMPLE_RATE)?.let { hits.add("${i / 16}ms->$it") }
                i = end
            }
            // 补 0.3s 静音冲尾
            val pad = FloatArray(KeywordSpotterEngine.SAMPLE_RATE * 3 / 10)
            var k = 0
            while (k < pad.size) {
                val end = minOf(k + chunk, pad.size)
                engine.accept(pad.copyOfRange(k, end), KeywordSpotterEngine.SAMPLE_RATE)?.let { hits.add("tail->$it") }
                k = end
            }
        } finally {
            engine.release()
        }
        return "wav=${file.name} samples=${shorts.size} hits=$hits"
    }

    private fun findDataOffset(bytes: ByteArray): Int {
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") return pos + 8
            pos += 8 + size + (size and 1)
        }
        return 44
    }

    private companion object {
        const val TAG = "VaporWakeDebug"
        const val ACTION_TRIGGER = "studio.unl.vapor.DEBUG_WAKE_TRIGGER"
        const val ACTION_TEST = "studio.unl.vapor.DEBUG_WAKE_TEST"
    }
}