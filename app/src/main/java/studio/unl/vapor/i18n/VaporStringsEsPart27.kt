// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** Diccionario español · bloque 27 (página de modelos del proveedor: aviso de modelos obtenidos desactivados por defecto; cápsula flotante: botón Ocultar). */
internal fun vEsExact27(): Map<String, String> = mapOf(
    "隐藏" to "Ocultar",
    "程序日志" to "Registro del programa",
    "复制全部日志" to "Copiar todos los registros",
    "刷新日志" to "Actualizar registros",
    "正在读取程序日志…" to "Leyendo el registro del programa…",
    "暂无程序日志" to "No hay registro del programa",
    "当前系统可能限制了应用读取自身日志" to "Es posible que el sistema limite a la aplicación la lectura de sus propios registros",
    "仅包含 Vapor 本应用的运行日志（Android logcat，最多最近 1200 行）。日志可能包含请求地址或工具参数等运行信息。" to "Solo incluye los registros de ejecución de Vapor (Android logcat, como máximo las últimas 1200 líneas). Los registros pueden contener información de ejecución como URL de solicitudes o argumentos de herramientas.",
    "复制失败，请重试" to "Error al copiar. Inténtalo de nuevo",
    "最近日志" to "Registros recientes",
    "导出日志" to "Exportar registro",
    "分享日志" to "Compartir registro",
    "会话日志" to "Registro de la conversación",
    "复制 Markdown" to "Copiar Markdown",
    "复制日志" to "Copiar registro",
    "含耗时、Token、工具调用与错误详情，用于排查问题" to "Incluye duración, tokens, llamadas a herramientas y detalles de errores para diagnosticar problemas",
    "按 Markdown 语法复制全部内容" to "Copiar todo el contenido en sintaxis Markdown",
    "含诊断信息，按当前档位脱敏后写入剪贴板" to "Incluye diagnósticos; se enmascara según el nivel actual antes de copiar",
    "日志过长，复制失败，请改用导出日志" to "El registro es demasiado largo para copiarlo; usa Exportar registro",
)

internal fun vEsPattern27(): List<Pair<String, String>> = listOf(
    "获取到 {} 个模型（默认未启用）" to "Se han obtenido {} modelos (desactivados por defecto)",
    "新增 {} 个模型（默认未启用），并补全已有模型的上下文长度等信息" to "Se han añadido {} modelos (desactivados por defecto) y se ha completado la información como la longitud del contexto de los modelos existentes",
    "已复制日志（{} 字）" to "Se ha copiado el registro ({} caracteres)",
    "已复制 Markdown（{} 字）" to "Se ha copiado Markdown ({} caracteres)",
    "读取程序日志失败：{}" to "Error al leer el registro del programa: {}",
)