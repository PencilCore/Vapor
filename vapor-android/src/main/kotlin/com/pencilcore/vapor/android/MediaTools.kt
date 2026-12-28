// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.delay
import java.util.Locale

/** 声音与硬件类工具（8 个）：音量、调节音量、振动、手电筒、亮度、媒体控制、响铃模式、勿扰模式。 */
internal class MediaTools(private val env: ToolEnv) {
    private val context = env.context

    // 不提供「语音朗读」工具：回复文字由 App 自己的离线语音在「自动朗读」开启且模型就绪时播报，
    // 模型只需要直接把文字写出来，不该调用系统 TTS 或搜索朗读类工具。
    fun all(): List<DeviceTool> = listOf(
        volumeStatus(),
        setVolume(),
        vibrate(),
        toggleTorch(),
        setBrightness(),
        mediaControl(),
        ringerMode(),
        dndMode(),
    )

    private fun streamByName(name: String?): Triple<MediaLogic.Stream, Int, String>? = when (name?.trim()?.lowercase(Locale.ROOT).orEmpty().ifEmpty { "music" }) {
        "music", "media", "媒体" -> Triple(MediaLogic.Stream.MUSIC, AudioManager.STREAM_MUSIC, "媒体音量")
        "ring", "ringtone", "铃声" -> Triple(MediaLogic.Stream.RING, AudioManager.STREAM_RING, "铃声音量")
        "alarm", "闹钟" -> Triple(MediaLogic.Stream.ALARM, AudioManager.STREAM_ALARM, "闹钟音量")
        "notification", "通知" -> Triple(MediaLogic.Stream.NOTIFICATION, AudioManager.STREAM_NOTIFICATION, "通知音量")
        "call", "voice", "通话" -> Triple(MediaLogic.Stream.CALL, AudioManager.STREAM_VOICE_CALL, "通话音量")
        else -> null
    }

    private fun volumeStatus(): DeviceTool = env.tool(
        name = "get_volume_status",
        label = "音量状态",
        description = "Read current media/ring/alarm/notification/call volume, max volume and ringer mode.",
        parameters = toolSchema(),
        capability = DeviceCapability.AUDIO,
        group = "media",
    ) { _ ->
        runCatching {
            val audio = context.getSystemService(AudioManager::class.java)
                ?: return@runCatching errorResult("音频服务不可用")
            val streams = listOf(
                "媒体" to AudioManager.STREAM_MUSIC,
                "铃声" to AudioManager.STREAM_RING,
                "闹钟" to AudioManager.STREAM_ALARM,
                "通知" to AudioManager.STREAM_NOTIFICATION,
                "通话" to AudioManager.STREAM_VOICE_CALL,
            )
            val ringerMode = audio.ringerMode
            val ringer = when (ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "静音"
                AudioManager.RINGER_MODE_VIBRATE -> "振动"
                AudioManager.RINGER_MODE_NORMAL -> "响铃"
                else -> "未知"
            }
            okResult(
                buildString {
                    appendLine("响铃模式：$ringer")
                    streams.forEach { (label, stream) ->
                        val current = audio.getStreamVolume(stream)
                        val max = audio.getStreamMaxVolume(stream)
                        val percent = MediaLogic.indexToPercent(current, max)
                        appendLine("$label：$current / $max（$percent%）")
                    }
                    if (ringerMode == AudioManager.RINGER_MODE_SILENT) {
                        appendLine("注意：当前为静音模式，铃声/通知音量被系统锁定为 0；要调高请先调用 ringer_mode(action=\"normal\") 切回响铃模式。")
                    }
                    append("正在播放音频：${if (audio.isMusicActive) "是" else "否"}")
                },
            )
        }.getOrElse { errorResult("读取音量失败：${it.message}") }
    }

    private fun setVolume(): DeviceTool = env.tool(
        name = "set_volume",
        label = "调节音量",
        description = "Set the volume of an audio stream (music/ring/alarm/notification/call) to a percentage 0-100. Requires user approval. " +
            "Ring/notification streams are locked to 0 while ringer mode is silent: switch to normal with ringer_mode first.",
        parameters = toolSchema(required = listOf("volume")) {
            put("stream", stringParam("Audio stream: music (default), ring, alarm, notification, call."))
            put("volume", intParam("Target volume percentage 0-100."))
        },
        capability = DeviceCapability.AUDIO,
        group = "media",
        sensitive = true,
    ) { params ->
        val percent = params.intArg("volume") ?: return@tool errorResult("缺少 volume 参数（0-100）")
        if (percent !in 0..100) return@tool errorResult("volume 必须在 0-100 之间，收到：$percent")
        val stream = streamByName(params.stringArg("stream"))
            ?: return@tool errorResult("不支持的 stream：${params.stringArg("stream")}。可用：music/ring/alarm/notification/call")
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return@tool errorResult("音频服务不可用")
        val (streamKind, streamId, label) = stream
        val max = audio.getStreamMaxVolume(streamId)
        val target = MediaLogic.percentToIndex(percent, max)
        val silent = audio.ringerMode == AudioManager.RINGER_MODE_SILENT
        if (silent && target > 0 && MediaLogic.lockedBySilentMode(streamKind)) {
            return@tool errorResult(
                "当前响铃模式为静音，系统会把${label}锁定为 0，设置不会生效。" +
                    "请先调用 ringer_mode(action=\"normal\") 切回响铃模式，再重新调用 set_volume。",
            )
        }
        val err = runCatching { audio.setStreamVolume(streamId, target, 0) }.exceptionOrNull()
        if (err != null) {
            return@tool errorResult("调节${label}失败：${err.message ?: "系统拒绝（可能在勿扰模式或通过音量键锁定）"}")
        }
        val actual = audio.getStreamVolume(streamId)
        val percentAfter = MediaLogic.indexToPercent(actual, max)
        val nowSilent = audio.ringerMode == AudioManager.RINGER_MODE_SILENT
        when (val result = MediaLogic.evaluateVolume(streamKind, target, actual, max, nowSilent)) {
            is MediaLogic.VolumeResult.Applied ->
                okResult("${label}已设置为 ${result.actual} / ${result.max}（约 ${MediaLogic.indexToPercent(result.actual, result.max)}%）")
            is MediaLogic.VolumeResult.BlockedBySilentMode ->
                errorResult(
                    "设置未生效：当前为静音模式，${label}被系统锁定为 ${result.actual} / ${result.max}（$percentAfter%），" +
                        "无法设为 $percent%。请先调用 ringer_mode(action=\"normal\") 切回响铃模式，再重新设置。",
                )
            is MediaLogic.VolumeResult.NotApplied ->
                errorResult(
                    "设置未生效：请求${label} $percent%（档位 $target / $max），但系统实际为 ${result.actual} / ${result.max}（约 $percentAfter%）；" +
                        "可能被勿扰模式或系统策略覆盖。",
                )
        }
    }

    private fun vibrate(): DeviceTool = env.tool(
        name = "vibrate",
        label = "振动",
        description = "Vibrate the device for the given duration in milliseconds (default 500ms, max 3000ms).",
        parameters = toolSchema {
            put("duration_ms", intParam("Vibration duration in milliseconds, default 500, max 3000."))
        },
        capability = DeviceCapability.AUDIO,
        group = "media",
    ) { params ->
        val duration = (params.intArg("duration_ms") ?: 500).coerceIn(1, 3000)
        runCatching {
            val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                    ?: return@runCatching errorResult("设备没有振动器")
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
                    ?: return@runCatching errorResult("设备没有振动器")
            }
            if (!vibrator.hasVibrator()) return@runCatching errorResult("设备没有振动马达")
            vibrator.vibrate(VibrationEffect.createOneShot(duration.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
            okResult("已振动 ${duration} ms")
        }.getOrElse { errorResult("振动失败：${it.message ?: "缺少 VIBRATE 权限或系统限制"}") }
    }

    private fun toggleTorch(): DeviceTool = env.tool(
        name = "toggle_torch",
        label = "手电筒",
        description = "Turn the flashlight on or off (omit \"on\" to toggle).",
        parameters = toolSchema {
            put("on", boolParam("true to turn on, false to turn off; omit to toggle the current state."))
        },
        capability = DeviceCapability.TORCH,
        group = "media",
    ) { params ->
        val desired = params.boolArg("on") ?: lastTorchOn.not()
        val status = env.gate.status(DeviceCapability.TORCH)
        if (!status.available) return@tool errorResult(status.detail)
        runCatching {
            val manager = context.getSystemService(CameraManager::class.java)
                ?: return@runCatching errorResult("相机服务不可用")
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                runCatching { manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }.getOrDefault(false)
            } ?: return@runCatching errorResult("没有找到带闪光灯的摄像头")
            manager.setTorchMode(cameraId, desired)
            lastTorchOn = desired
            torchHandler.removeCallbacks(torchAutoOff)
            if (desired) {
                lastTorchCameraId = cameraId
                torchHandler.postDelayed(torchAutoOff, TORCH_AUTO_OFF_MS)
                okResult("手电筒已打开（${TORCH_AUTO_OFF_MS / 60_000} 分钟未操作会自动关闭）")
            } else {
                okResult("手电筒已关闭")
            }
        }.getOrElse { errorResult("切换手电筒失败：${it.message ?: "相机可能正被其他应用占用"}") }
    }

    private fun setBrightness(): DeviceTool = env.tool(
        name = "set_brightness",
        label = "调节亮度",
        description = "Set the screen brightness percentage 0-100. Requires \"modify system settings\" permission and user approval.",
        parameters = toolSchema(required = listOf("percent")) {
            put("percent", intParam("Brightness percentage 0-100."))
        },
        capability = DeviceCapability.WRITE_SETTINGS,
        group = "media",
        sensitive = true,
        grantable = true,
    ) { params ->
        val percent = params.intArg("percent") ?: return@tool errorResult("缺少 percent 参数（0-100）")
        if (percent !in 0..100) return@tool errorResult("percent 必须在 0-100 之间，收到：$percent")
        val status = env.gate.status(DeviceCapability.WRITE_SETTINGS)
        if (!status.available) return@tool errorResult(status.detail)
        val value = MediaLogic.brightnessFromPercent(percent)
        val err = runCatching {
            val manualOk = Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val brightnessOk = Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
            if (!manualOk || !brightnessOk) throw IllegalStateException("系统拒绝了写入")
        }.exceptionOrNull()
        if (err != null) return@tool errorResult("设置亮度失败：${err.message ?: "没有修改系统设置权限"}")
        delay(120)
        val stored = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
        val mode = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) }.getOrNull()
        when (MediaLogic.evaluateBrightness(value, stored, mode)) {
            MediaLogic.BrightnessResult.APPLIED ->
                okResult("屏幕亮度已设置为 $percent%（$stored / 255），并已切到手动亮度模式")
            MediaLogic.BrightnessResult.AUTO_MODE ->
                errorResult("亮度未生效：系统仍处于自动亮度模式（回读亮度 ${stored ?: "未知"} / 255），可能有其它设置或系统策略关闭了手动亮度。")
            MediaLogic.BrightnessResult.MISMATCH ->
                errorResult("亮度未完全生效：请求 $percent%（目标 $value / 255），回读为 ${stored ?: "未知"} / 255；可能被自动亮度或最大亮度限制覆盖。")
            MediaLogic.BrightnessResult.UNREADABLE ->
                okResult("已写入屏幕亮度设置（$percent%，目标 $value / 255，手动模式）；系统不允许回读校验，实际效果请以屏幕为准")
        }
    }

    // ---------- 媒体播放控制（复用通知监听权限拿 MediaController） ----------

    private fun activeControllers(): List<MediaController> {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return emptyList()
        val listener = ComponentName(context, VaporNotificationListenerService::class.java)
        return runCatching { msm.getActiveSessions(listener) }.getOrElse { emptyList() }
    }

    private fun playbackLabel(state: Int): String = when (state) {
        PlaybackState.STATE_PLAYING -> "播放中"
        PlaybackState.STATE_PAUSED -> "已暂停"
        PlaybackState.STATE_STOPPED -> "已停止"
        PlaybackState.STATE_BUFFERING -> "缓冲中"
        PlaybackState.STATE_CONNECTING -> "连接中"
        PlaybackState.STATE_NONE -> "空闲"
        else -> "状态 $state"
    }

    private fun controllerLabel(controller: MediaController): String {
        val pkg = controller.packageName
        val app = runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        val meta = controller.metadata
        val title = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = meta?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val state = playbackLabel(controller.playbackState?.state ?: PlaybackState.STATE_NONE)
        return buildString {
            append(app)
            if (title.isNotBlank()) append("《$title》")
            if (artist.isNotBlank()) append(" - $artist")
            append("（$state）")
        }
    }

    private fun mediaControl(): DeviceTool = env.tool(
        name = "media_control",
        label = "媒体播放控制",
        description = "Inspect and control the currently playing media (status / play / pause / toggle / next / previous / stop) via MediaSession. " +
            "Requires notification listener access (same as list_notifications).",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("status | play | pause | toggle | next | previous | stop"))
        },
        capability = DeviceCapability.MEDIA_SESSION,
        group = "media",
        sensitive = true,
        grantable = true,
    ) { params ->
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        if (!VaporNotificationListenerService.isEnabled(context)) {
            return@tool errorResult("媒体控制需要通知使用权：请到权限中心点「通知使用权」开启后再试")
        }
        val controllers = activeControllers()
        if (controllers.isEmpty()) {
            return@tool errorResult("没有检测到活跃的媒体会话（当前没有应用在播放，或通知监听服务尚未连接）")
        }
        val playing = controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val target = playing ?: controllers.first()
        when (action) {
            "status", "get", "" -> return@tool okResult("活跃媒体会话（${controllers.size}）：\n" + controllers.joinToString("\n") { "- ${controllerLabel(it)}" })
            "play", "pause", "toggle", "next", "previous", "stop" -> {
                val controls = target.transportControls
                when (action) {
                    "play" -> controls.play()
                    "pause" -> controls.pause()
                    "toggle" -> if (target.playbackState?.state == PlaybackState.STATE_PLAYING) controls.pause() else controls.play()
                    "next" -> controls.skipToNext()
                    "previous" -> controls.skipToPrevious()
                    "stop" -> controls.stop()
                }
                delay(450)
                val after = activeControllers().firstOrNull { it.packageName == target.packageName } ?: target
                val state = after.playbackState?.state ?: PlaybackState.STATE_NONE
                val label = controllerLabel(after)
                val expectPlaying = action == "play" || (action == "toggle" && target.playbackState?.state != PlaybackState.STATE_PLAYING)
                val ok = when {
                    action == "next" || action == "previous" -> state != PlaybackState.STATE_NONE || true
                    action == "stop" -> state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_NONE || state == PlaybackState.STATE_PAUSED
                    expectPlaying -> state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
                    else -> state == PlaybackState.STATE_PAUSED || state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_NONE
                }
                val text = "已发送 ${action} 指令 → $label"
                if (ok) okResult(text) else errorResult("$text（状态未按预期变化，可能被应用忽略或需要解锁/打开该应用）")
            }
            else -> errorResult("不支持的 action：$action（可用 status / play / pause / toggle / next / previous / stop）")
        }
    }

    // ---------- 响铃模式（静音 / 振动 / 响铃） ----------

    private fun ringerMode(): DeviceTool = env.tool(
        name = "ringer_mode",
        label = "响铃模式",
        description = "Read or set the ringer mode: silent / vibrate / normal. Setting may require Do-Not-Disturb access on Android 7+.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | silent | vibrate | normal"))
        },
        capability = DeviceCapability.AUDIO,
        group = "media",
        sensitive = true,
        grantable = true,
    ) { params ->
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return@tool errorResult("音频服务不可用")
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun label(mode: Int): String = when (mode) {
            AudioManager.RINGER_MODE_SILENT -> "静音"
            AudioManager.RINGER_MODE_VIBRATE -> "振动"
            AudioManager.RINGER_MODE_NORMAL -> "响铃"
            else -> "未知"
        }
        when (action) {
            "get", "status" -> return@tool okResult("当前响铃模式：${label(am.ringerMode)}")
            "silent", "vibrate", "normal" -> {
                val target = when (action) {
                    "silent" -> AudioManager.RINGER_MODE_SILENT
                    "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                    else -> AudioManager.RINGER_MODE_NORMAL
                }
                val err = runCatching { am.ringerMode = target }.exceptionOrNull()
                if (err != null) {
                    return@tool errorResult("切换响铃模式失败（${err.message ?: "被系统拒绝"}）：需要勿扰模式访问权限，请到 系统设置 → 通知 → 勿扰模式访问 允许 Vapor；也可改用 dnd_mode 工具并授权")
                }
                delay(300)
                val currentMode = am.ringerMode
                val now = label(currentMode)
                if (currentMode == target) {
                    val ringNote = if (target == AudioManager.RINGER_MODE_NORMAL) {
                        val ringVol = runCatching { am.getStreamVolume(AudioManager.STREAM_RING) }.getOrDefault(0)
                        val ringMax = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_RING) }.getOrDefault(0)
                        if (ringVol == 0) "；当前铃声音量为 0 / $ringMax，如需调高请再调用 set_volume(stream=\"ring\", volume=...)" else ""
                    } else ""
                    okResult("响铃模式已切换为：$now$ringNote")
                } else {
                    val dndAccess = runCatching {
                        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
                    }.getOrDefault(false)
                    val hint = if (!dndAccess) {
                        "未授予勿扰模式访问权限：请到 系统设置 → 通知 → 勿扰模式访问 允许 Vapor"
                    } else {
                        "可能被勿扰模式策略覆盖，可先用 dnd_mode(action=\"off\") 关闭勿扰模式"
                    }
                    errorResult("已尝试切换为${label(target)}，但当前实际为「$now」（$hint）")
                }
            }
            else -> errorResult("不支持的 action：$action（可用 get / silent / vibrate / normal）")
        }
    }

    // ---------- 勿扰模式 ----------

    private fun dndMode(): DeviceTool = env.tool(
        name = "dnd_mode",
        label = "勿扰模式",
        description = "Read or set Do-Not-Disturb. Actions: on (= priority: only priority/alarms may interrupt; ringer mode and media/ring volumes stay as they are) / off / priority / alarms / none (total silence: the system forces ringer silent and locks media/ring volume to 0 — only use when the user explicitly wants total silence; do NOT use it when they also want custom volumes or vibrate). Requires notification policy access.",
        parameters = toolSchema(required = listOf("action")) {
            put("action", stringParam("get | on | off | priority | alarms | none"))
        },
        capability = DeviceCapability.DND,
        group = "media",
        sensitive = true,
        grantable = true,
    ) { params ->
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return@tool errorResult("通知服务不可用")
        val action = params.stringArg("action")?.trim()?.lowercase().orEmpty()
        fun filterLabel(filter: Int): String = when (filter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "关闭（全部通知正常）"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "开启（完全静音）"
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "仅优先级允许打扰"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "仅闹钟允许打扰"
            else -> "未知（$filter）"
        }
        if (action == "get" || action == "status") {
            return@tool okResult("勿扰模式：${filterLabel(nm.currentInterruptionFilter)}")
        }
        val target = when (action) {
            // "on" 默认走「仅优先级允许打扰」：不会像完全静音那样强制把响铃模式改静音、把媒体/铃声音量锁成 0。
            // 需要完全静音时显式传 none。
            "on", "priority" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
            "none" -> NotificationManager.INTERRUPTION_FILTER_NONE
            "off", "all" -> NotificationManager.INTERRUPTION_FILTER_ALL
            "alarms", "alarm" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
            else -> return@tool errorResult("不支持的 action：$action（可用 get / on / off / priority / alarms / none）")
        }
        if (runCatching { nm.isNotificationPolicyAccessGranted }.getOrDefault(false).not()) {
            return@tool errorResult("未授予「勿扰模式访问」权限：请到 系统设置 → 通知 → 勿扰模式访问 中允许 Vapor，然后再试")
        }
        val err = runCatching { nm.setInterruptionFilter(target) }.exceptionOrNull()
        if (err != null) return@tool errorResult("设置勿扰模式失败：${err.message ?: "被系统拒绝"}")
        delay(400)
        val now = filterLabel(nm.currentInterruptionFilter)
        if (nm.currentInterruptionFilter == target) okResult("勿扰模式已切换为：$now")
        else errorResult("已发送切换指令，但当前实际为：$now（可能被系统策略覆盖）")
    }

    private val torchHandler = Handler(Looper.getMainLooper())

    /** 打开手电筒后超时自动关闭：防止忘了关灯一直耗电。 */
    private val torchAutoOff = Runnable {
        if (!lastTorchOn) return@Runnable
        val cameraId = lastTorchCameraId ?: return@Runnable
        runCatching { context.getSystemService(CameraManager::class.java)?.setTorchMode(cameraId, false) }
        lastTorchOn = false
        Log.i(TAG, "torch auto-off after ${TORCH_AUTO_OFF_MS / 60_000} min")
    }

    private companion object {
        const val TAG = "VaporMedia"
        /** 手电筒单次最长常亮时长。 */
        const val TORCH_AUTO_OFF_MS = 5 * 60_000L

        @Volatile
        var lastTorchOn: Boolean = false

        @Volatile
        var lastTorchCameraId: String? = null
    }
}