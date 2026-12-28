// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 西语词典 · 分块 22（submenús de accesos rápidos de la nueva conversación: resumen de estado, explicación de tendencias, estado vacío…）。 */
internal fun vEsExact22(): Map<String, String> = mapOf(
    // 菜单标题 / 开关 / 分组
    "网络搜索" to "Búsqueda web",
    "联网倾向" to "Tendencia de red",
    "搜索引擎" to "Motor de búsqueda",
    "虚拟屏能力" to "Pantalla virtual",
    "屏幕倾向" to "Tendencia de pantalla",
    "工具能力" to "Acceso a herramientas",
    "对话模式" to "Modo de conversación",
    "预设人格" to "Personas predefinidas",
    "角色扮演" to "Rol",
    // 开关状态
    "已开启" to "Activado",
    "已关闭" to "Desactivado",
    // 状态摘要与禁用提示
    "工具能力未开启" to "Acceso a herramientas desactivado",
    "虚拟屏已关闭" to "Pantalla virtual desactivada",
    "仅任务模式可用" to "Solo en modo tarea",
    "已关闭虚拟屏能力：模型只能在前台操作主屏" to "Pantalla virtual desactivada: el modelo solo puede operar la pantalla principal en primer plano",
    "已关闭虚拟屏能力：当前为仅虚拟屏倾向，模型不会改在前台操作；请开启虚拟屏能力或切换倾向" to "Pantalla virtual desactivada y tendencia de solo pantalla virtual: el modelo no pasará al primer plano; activa la pantalla virtual o cambia la tendencia",
    "先开启「工具能力」后才能使用屏幕操作" to "Activa primero «Acceso a herramientas» para usar el control de pantalla",
    "聊天模式只下发下方开启的工具" to "El modo chat solo envía las herramientas activadas abajo",
    "先开启「工具能力」后再打开经验库" to "Activa primero «Acceso a herramientas» y luego el banco de experiencias",
    // 联网 / 屏幕倾向的一句话释义
    "优先用内置浏览器搜索、打开并阅读网页" to "Usa primero el navegador integrado para buscar, abrir y leer páginas",
    "由模型按需选择：查资料用联网搜索，需要交互时用浏览器" to "Lo elige el modelo: búsqueda en línea para consultar datos y navegador para páginas interactivas",
    "优先用联网搜索，需要点击、登录或看完整网页时再用浏览器" to "Usa primero la búsqueda en línea; el navegador solo para clics, inicio de sesión o páginas completas",
    "在后台虚拟屏里操作，不打断当前屏幕" to "Opera en una pantalla virtual en segundo plano sin interrumpir la pantalla actual",
    "由模型按需选择，默认使用后台虚拟屏" to "Lo elige el modelo; pantalla virtual en segundo plano por defecto",
    "直接在真实主屏上操作，过程可见" to "Opera directamente en la pantalla principal real, de forma visible",
    // 倾向标签 / 二维开关
    "联网" to "Web",
    "前台" to "Primer plano",
    "倾向" to "Preferir",
    "仅" to "Solo",
    "倾向联网" to "Preferir búsqueda web",
    "倾向浏览器" to "Preferir navegador",
    "仅联网" to "Solo búsqueda web",
    "仅浏览器" to "Solo navegador",
    "倾向虚拟屏" to "Preferir pantalla virtual",
    "倾向前台" to "Preferir primer plano",
    "仅虚拟屏" to "Solo pantalla virtual",
    "仅前台" to "Solo primer plano",
    "只用内置浏览器，不调用联网搜索" to "Usa solo el navegador integrado; nunca la búsqueda web",
    "只用联网搜索，不调用内置浏览器" to "Usa solo la búsqueda web; nunca el navegador integrado",
    "只在后台虚拟屏里操作，不使用真实主屏" to "Opera solo en la pantalla virtual en segundo plano; nunca en la pantalla principal real",
    "只在真实主屏上操作，不使用虚拟屏" to "Opera solo en la pantalla principal real; nunca en la pantalla virtual",
    // 经验库空态 / 知识库
    "完成任务后会自动提炼经验卡并保存在这里" to "Las tarjetas de experiencia se extraen y guardan aquí al completar tareas",
    "搜索知识标题与内容" to "Buscar títulos y contenido de la base de conocimiento",
    "已导入文件，正在后台解析并建立索引" to "Archivo importado; analizando e indexando en segundo plano",
    // 设置 → 显示与文字 → 思考过程（分档滑块）
    "思考过程" to "Proceso de pensamiento",
    "默认展开方式" to "Expansión predeterminada",
    "全折叠" to "Todo contraído",
    "思考时显示" to "Mostrar al pensar",
    "仅显示阶段文本" to "Solo texto de etapa",
    "全显示" to "Mostrar todo",
)

internal fun vEsPattern22(): List<Pair<String, String>> = listOf(
    "已开启 · {} · {}" to "Activado · {} · {}",
    "已开启 · 已启用 {} / {}" to "Activado · {} de {} activadas",
    "已开启 · 已选择 {} 项" to "Activado · {} seleccionadas",
    "已开启 · {}" to "Activado · {}",
    "已有 {} 条经验" to "{} experiencias",
)