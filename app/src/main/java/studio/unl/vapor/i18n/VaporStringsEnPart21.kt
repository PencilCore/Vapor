// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 英文词典 · 分块 21（外观 → 背景按人格单独设置）。 */
internal fun vEnExact21(): Map<String, String> = mapOf(
    "设置对象" to "Apply to",
    "全局" to "Global",
    "未单独设置 · 跟随全局背景" to "Not set · Follows global background",
    "会先复制当前全局背景，之后可以单独调整。" to "Starts from a copy of the current global background; you can adjust it afterwards.",
)

internal fun vEnPattern21(): List<Pair<String, String>> = listOf(
    "{} · 已设" to "{} · Custom",
    "「{}」当前跟随全局背景；单独设置后只在这个人格生效，深色与浅色同样独立保存。" to "“{}” is using the global background. Once you set one separately, it applies only to this persona; dark and light are saved independently.",
    "正在编辑「{}」的专属背景：只在这个人格生效，深色与浅色独立保存。" to "Editing the custom background for “{}”: applies only to this persona, with dark and light saved independently.",
    "为「{}」单独设置背景" to "Set a separate background for “{}”",
    "仅对「{}」生效" to "Applies to “{}” only",
)