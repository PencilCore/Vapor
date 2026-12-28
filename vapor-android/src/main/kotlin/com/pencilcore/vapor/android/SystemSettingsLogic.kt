// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import java.util.Locale

/** 受支持的系统设置项值类型。 */
enum class SettingValueType { BOOL, INT }

/** 一条允许模型读写的系统设置项（白名单条目）。 */
data class SettingSpec(
    val id: String,
    val namespace: String,
    val key: String,
    val type: SettingValueType,
    val label: String,
    val description: String,
    val min: Int? = null,
    val max: Int? = null,
)

/**
 * 通用系统设置项的纯逻辑（不依赖 Android，便于 JVM 单测）：
 * 白名单注册表、参数校验与归一化、root 命令构造与展示文案。
 */
object SystemSettingsLogic {
    private val namespaces = setOf("global", "system", "secure")
    private val safeValue = Regex("^[A-Za-z0-9._-]+$")

    /** 只收录「单靠写值就能可靠生效」的低风险设置项；其余能力仍可走 root_command。 */
    val specs: List<SettingSpec> = listOf(
        SettingSpec(
            id = "low_power",
            namespace = "global",
            key = "low_power",
            type = SettingValueType.BOOL,
            label = "Battery Saver",
            description = "System Battery Saver switch: 1=on, 0=off. The system may turn Battery Saver off automatically while the device is charging.",
        ),
        SettingSpec(
            id = "stay_on_while_plugged_in",
            namespace = "global",
            key = "stay_on_while_plugged_in",
            type = SettingValueType.INT,
            label = "Stay awake while plugged in",
            description = "Keep the screen on while plugged in: bitmask 0=off, 1=charger, 2=USB, 4=wireless charger, 7=all.",
            min = 0,
            max = 7,
        ),
        SettingSpec(
            id = "screen_off_timeout",
            namespace = "system",
            key = "screen_off_timeout",
            type = SettingValueType.INT,
            label = "Screen timeout",
            description = "Time before the screen turns off when idle, in milliseconds (30000=30 s, 60000=1 min, 300000=5 min).",
            min = 5000,
            max = 1_800_000,
        ),
        SettingSpec(
            id = "screen_brightness_mode",
            namespace = "system",
            key = "screen_brightness_mode",
            type = SettingValueType.BOOL,
            label = "Auto brightness",
            description = "1=automatic brightness, 0=manual brightness.",
        ),
        SettingSpec(
            id = "screen_brightness",
            namespace = "system",
            key = "screen_brightness",
            type = SettingValueType.INT,
            label = "Screen brightness",
            description = "Raw screen brightness 0-255; to set brightness by percentage use set_brightness instead.",
            min = 0,
            max = 255,
        ),
        SettingSpec(
            id = "accelerometer_rotation",
            namespace = "system",
            key = "accelerometer_rotation",
            type = SettingValueType.BOOL,
            label = "Auto-rotate screen",
            description = "1=allow automatic screen rotation, 0=lock screen orientation.",
        ),
        SettingSpec(
            id = "auto_time",
            namespace = "global",
            key = "auto_time",
            type = SettingValueType.BOOL,
            label = "Automatic time",
            description = "1=sync time from the network automatically, 0=set time manually.",
        ),
        SettingSpec(
            id = "auto_time_zone",
            namespace = "global",
            key = "auto_time_zone",
            type = SettingValueType.BOOL,
            label = "Automatic time zone",
            description = "1=obtain time zone automatically, 0=set time zone manually.",
        ),
        // ---- 扩容：旋转锁定、触感反馈、系统提示音、USB 调试、无线调试 ----
        SettingSpec(
            id = "user_rotation",
            namespace = "system",
            key = "user_rotation",
            type = SettingValueType.INT,
            label = "Locked rotation direction",
            description = "Forced rotation when auto-rotate is off: 0=0°, 1=90°, 2=180°, 3=270°. Use together with accelerometer_rotation=0 to lock orientation.",
            min = 0,
            max = 3,
        ),
        SettingSpec(
            id = "haptic_feedback_enabled",
            namespace = "system",
            key = "haptic_feedback_enabled",
            type = SettingValueType.BOOL,
            label = "Haptic feedback",
            description = "1=vibrate on touch / key presses, 0=off.",
        ),
        SettingSpec(
            id = "sound_effects_enabled",
            namespace = "system",
            key = "sound_effects_enabled",
            type = SettingValueType.BOOL,
            label = "Touch sounds",
            description = "1=play sound on tap, 0=off.",
        ),
        SettingSpec(
            id = "dtmf_tone",
            namespace = "system",
            key = "dtmf_tone",
            type = SettingValueType.BOOL,
            label = "Dial pad tones",
            description = "1=play DTMF tones when dialing, 0=off.",
        ),
        SettingSpec(
            id = "adb_enabled",
            namespace = "global",
            key = "adb_enabled",
            type = SettingValueType.BOOL,
            label = "USB debugging",
            description = "1=USB debugging enabled, 0=disabled. Requires Root or WRITE_SECURE_SETTINGS.",
        ),
        SettingSpec(
            id = "adb_wifi_enabled",
            namespace = "global",
            key = "adb_wifi_enabled",
            type = SettingValueType.BOOL,
            label = "Wireless debugging",
            description = "1=wireless debugging enabled (Android 11+), 0=disabled. Handy for starting Shizuku.",
        ),
        SettingSpec(
            id = "vibrate_when_ringing",
            namespace = "system",
            key = "vibrate_when_ringing",
            type = SettingValueType.BOOL,
            label = "Vibrate for calls",
            description = "1=vibrate when the phone rings, 0=off.",
        ),
    )

    /** 按短 id（如 low_power）或「命名空间:键名」（如 global:low_power）查找白名单条目。 */
    fun find(keyOrAlias: String): SettingSpec? {
        val text = keyOrAlias.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return null
        specs.firstOrNull { it.id == text }?.let { return it }
        val index = text.indexOf(':')
        if (index <= 0) return null
        val namespace = text.substring(0, index).trim()
        val key = text.substring(index + 1).trim()
        if (namespace !in namespaces) return null
        return specs.firstOrNull { it.namespace == namespace && it.key == key }
    }

    /** 把模型给的原始值规范化成写入值；不合法时返回带说明的失败。 */
    fun normalize(spec: SettingSpec, raw: String): Result<String> {
        val text = raw.trim()
        if (text.isEmpty()) return Result.failure(IllegalArgumentException("缺少 value 参数（${spec.id} 需要写入值）"))
        return when (spec.type) {
            SettingValueType.BOOL -> when (text.lowercase(Locale.ROOT)) {
                "1", "true", "on", "yes", "enable", "enabled", "开", "开启", "打开" -> Result.success("1")
                "0", "false", "off", "no", "disable", "disabled", "关", "关闭" -> Result.success("0")
                else -> Result.failure(IllegalArgumentException("${spec.id}（${spec.label}）只接受 0/1 或 开/关，收到：$raw"))
            }
            SettingValueType.INT -> {
                val number = text.toIntOrNull()
                    ?: return Result.failure(IllegalArgumentException("${spec.id}（${spec.label}）需要整数，收到：$raw"))
                if (spec.min != null && number < spec.min) {
                    return Result.failure(IllegalArgumentException("${spec.id}（${spec.label}）不能小于 ${spec.min}，收到：$number"))
                }
                if (spec.max != null && number > spec.max) {
                    return Result.failure(IllegalArgumentException("${spec.id}（${spec.label}）不能大于 ${spec.max}，收到：$number"))
                }
                Result.success(number.toString())
            }
        }
    }

    /** 构造 `settings get` 命令；参数全部来自白名单，不含用户输入。 */
    fun getCommand(spec: SettingSpec): String = "settings get ${spec.namespace} ${spec.key}"

    /** 构造 `settings put` 命令；写入值必须已通过 [normalize] 且只含安全字符。 */
    fun putCommand(spec: SettingSpec, normalizedValue: String): String {
        require(safeValue.matches(normalizedValue)) { "写入值包含不允许的字符：$normalizedValue" }
        return "settings put ${spec.namespace} ${spec.key} $normalizedValue"
    }

    /** 把原始值翻译成更容易读的中文展示。 */
    fun displayValue(spec: SettingSpec, raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text == "null") return "未知"
        return when (spec.type) {
            SettingValueType.BOOL -> when (text) {
                "1" -> "开（1）"
                "0" -> "关（0）"
                else -> text
            }
            SettingValueType.INT -> when (spec.id) {
                "stay_on_while_plugged_in" -> when (text) {
                    "0" -> "关闭（0）"
                    "7" -> "插电即常亮：充电器 + USB + 无线（7）"
                    else -> "位掩码 $text"
                }
                "screen_off_timeout" -> {
                    val ms = text.toLongOrNull()
                    if (ms == null) text else "$ms 毫秒（${formatTimeout(ms)}）"
                }
                else -> text
            }
        }
    }

    private fun formatTimeout(ms: Long): String {
        val seconds = ms / 1000
        return if (seconds >= 60) "${seconds / 60} 分 ${seconds % 60} 秒" else "$seconds 秒"
    }
}