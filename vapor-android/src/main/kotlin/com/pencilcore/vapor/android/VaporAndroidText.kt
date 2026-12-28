// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/**
 * 宿主 App 注入的本地化钩子。
 *
 * vapor-android 是库模块，拿不到 app 模块的 VaporI18n；App 启动时把
 * `VaporI18n.localize` 赋给 [localize]，库模块里直接显示给用户的文案（通知渠道名、通知标题等）
 * 统一经过它查英文词典；未注入时原样返回中文。
 */
object VaporAndroidText {
    @Volatile
    var localize: (String) -> String = { it }
}