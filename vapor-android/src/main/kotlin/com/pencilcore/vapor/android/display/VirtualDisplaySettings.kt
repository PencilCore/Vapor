// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

/**
 * 虚拟屏需要的少量 App 设置读取入口。
 *
 * vapor-android 不依赖 app 模块、拿不到 SettingsStore，以前由 VirtualDisplayManager 直接解析
 * `vapor_settings` 里 `settings_json` 的 JSON 字段；设置结构一改字段名就会静默退回默认值。
 * 现在由 app 的 VaporApplication.onCreate 用 SettingsStore 的读取入口安装这三个 hook。
 */
object VirtualDisplaySettings {
    /** 同时可开启的后台虚拟屏数量上限（2–4，默认 [PhoneSeatsPolicy.DEFAULT_MAX]）。 */
    @Volatile
    var maxSeats: () -> Int = { PhoneSeatsPolicy.DEFAULT_MAX }

    /** 虚拟屏实时预览的高性能模式：开启后 60fps + 原生分辨率，默认关闭。 */
    @Volatile
    var highPerf: () -> Boolean = { false }

    /** 加速模式：工具层据此采用更快的默认动作节奏，默认关闭。 */
    @Volatile
    var speedMode: () -> Boolean = { false }

    /** 实时语音操控模式进行中：前台屏幕工具的动作节奏压到最短档（与加速模式同款），退出即恢复，默认关闭。 */
    @Volatile
    var voiceControlFastPacing: () -> Boolean = { false }
}