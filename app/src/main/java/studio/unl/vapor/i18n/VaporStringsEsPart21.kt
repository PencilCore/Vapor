// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 西语词典 · 分块 21（Apariencia → fondo propio por personalidad）。 */
internal fun vEsExact21(): Map<String, String> = mapOf(
    "设置对象" to "Aplicar a",
    "全局" to "Global",
    "未单独设置 · 跟随全局背景" to "Sin configurar · Usa el fondo global",
    "会先复制当前全局背景，之后可以单独调整。" to "Primero copia el fondo global actual; después puedes ajustarlo por separado.",
)

internal fun vEsPattern21(): List<Pair<String, String>> = listOf(
    "{} · 已设" to "{} · Personalizado",
    "「{}」当前跟随全局背景；单独设置后只在这个人格生效，深色与浅色同样独立保存。" to "«{}» usa el fondo global; una vez configurado por separado, solo se aplica a esta personalidad, con fondo oscuro y claro guardados de forma independiente.",
    "正在编辑「{}」的专属背景：只在这个人格生效，深色与浅色独立保存。" to "Editando el fondo propio de «{}»: solo se aplica a esta personalidad; el oscuro y el claro se guardan por separado.",
    "为「{}」单独设置背景" to "Configurar un fondo propio para «{}»",
    "仅对「{}」生效" to "Solo se aplica a «{}»",
)