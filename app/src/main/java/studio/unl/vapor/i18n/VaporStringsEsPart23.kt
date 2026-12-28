// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** Español 词典 · 分块 23（panel rápido «Biblioteca» de la página nueva: avisos y estados vacíos de Memoria / Conocimiento）。 */
internal fun vEsExact23(): Map<String, String> = mapOf(
    // 记忆库页签
    "已关闭：不注入、不召回、不提供记忆工具；数据仍保留" to "Desactivado: no se inyectan ni recuperan recuerdos y no se ofrecen herramientas de memoria; los datos se conservan",
    "在「库 → 记忆库」里新建，或对话里让 AI 记住这个人格的事" to "Crea uno en Biblioteca → Base de memoria, o pide a la IA en el chat que recuerde cosas de esta personalidad",
    // 知识库页签
    "已关闭：不参与对话召回，也不提供知识工具；数据仍保留" to "Desactivado: el conocimiento no se usa en la recuperación del chat y las herramientas de conocimiento están desactivadas; los datos se conservan",
    "已开启：还没有知识库，去「库 → 知识库」添加" to "Activado: aún no hay base de conocimiento; añádela en Biblioteca → Base de conocimientos",
    "还没有知识条目" to "Aún no hay entradas de conocimiento",
    "在「库 → 知识库」里点右上角 ＋ 添加笔记、文件或网页链接" to "En Biblioteca → Base de conocimientos, pulsa + arriba a la derecha para añadir una nota, un archivo o un enlace web",
    "待整理" to "Por ordenar",
    "都整理完了，没有待整理的闪记" to "Todo ordenado: no quedan capturas por ordenar",
    "已归档" to "Archivadas",
    "还没有归档的闪记；在闪记详情点「存为记忆」后会出现在这里" to "Aún no hay capturas archivadas; pulsa «Guardar en memoria» en el detalle de una captura y aparecerá aquí",
    "存为记忆" to "Guardar en memoria",
    "已存为记忆" to "Guardado en memoria",
    "正在存入记忆库…" to "Guardando en la base de memoria…",
    "记忆摘要" to "Resumen de memoria",
    "改写" to "Editar",
    "还没有常驻记忆。把重要的事实或偏好标成「长期事实 / 长期偏好」就会出现在这里。" to "Aún no hay memorias fijas. Marca hechos o preferencias importantes como «Hecho a largo plazo / Preferencia a largo plazo» y aparecerán aquí.",
    "任务模式按需查记忆" to "Recuperar memorias a demanda en modo Tarea",
    "聊天模式按需查记忆" to "Recuperar memorias a demanda en modo Chat",
    "人格记忆分离" to "Separar la memoria por personalidad",
    "人格与指令" to "Personalidad e instrucciones",
    "按人格分离" to "Por personalidad",
    "全部人格共用" to "Compartida por todas",
    "常驻指令" to "Instrucciones permanentes",
    "已开启：人格记忆分离已关闭，所有人格共用一份记忆" to "Activado: la separación por personalidad está desactivada y todas comparten una sola memoria",
    "全部人格的记忆" to "Memorias de todas las personalidades",
    "还没有记忆" to "Aún no hay memorias",
    "只在问题相关时按需召回，不是每轮都塞：一次最多几条、同一条在一个会话里最多命中一次、24 小时内再命中降权。" to "Se recuperan solo cuando son relevantes, no en cada turno: pocas entradas como máximo, cada memoria acierta como mucho una vez por conversación y los aciertos en 24 h tienen menos peso.",
    "记忆摘要最多 3 条（置顶优先），在「记忆库」顶部可直接查看和改写，每次对话都带着，不用等召回。" to "Hasta 3 elementos fijos (primero los anclados). Puedes verlos y editarlos arriba en Base de memoria; acompañan cada conversación sin esperar a la recuperación.",
    "闪记是记忆库的草稿层：闪记本身全局共用、不会自动注入或召回；只有整理成记忆的条目才参与这里的规则。关闭后不注入、不召回、不提供记忆工具，已有条目与回收站保留。" to "Las capturas son la capa de borradores de la base de memoria: las capturas son globales y nunca se inyectan ni recuperan automáticamente; solo las entradas guardadas como memoria siguen estas reglas. Si se desactiva, no se inyecta ni recupera nada y no hay herramientas de memoria; las entradas y la papelera se conservan.",
    "你自己写的长期要求，每次对话都生效；和自动学到的记忆分开保存、分开注入。" to "Reglas a largo plazo escritas por ti, aplicadas a cada conversación; se guardan e inyectan aparte de las memorias aprendidas.",
    "开：每个会话只注入、召回、读写自己人格名下的记忆；闪记不受影响，始终全局共用。" to "Activado: cada conversación solo inyecta, recupera y lee/escribe memorias de su propia personalidad; las capturas no se ven afectadas y siempre son globales.",
    "关：所有人格共用一份记忆（注入、召回与记忆工具都能看到全部）；每条记忆的归属仍保留，重新打开开关后会按原归属恢复分离。" to "Desactivado: todas las personalidades comparten una memoria (la inyección, la recuperación y las herramientas ven todo); cada memoria conserva su dueño y al reactivarlo se recupera la separación.",
    "临时会话" to "Chat temporal",
    "临时会话已打开" to "Chat temporal activado",
    "打开临时会话" to "Activar chat temporal",
    "关闭临时会话" to "Desactivar chat temporal",
    "临时会话：已开启，关闭后本会话将保留为普通会话" to "Chat temporal: activado. Desactívalo para conservar esta conversación como un chat normal.",
    "离开即弃，关闭后转为普通会话" to "Se descarta al salir; desactívalo para convertirlo en un chat normal",
)

internal fun vEsPattern23(): List<Pair<String, String>> = listOf(
    "已存入记忆库：{}（可在「库 → 记忆库」查看或编辑）" to "Guardado en la base de memoria: {} (puedes verlo o editarlo en Biblioteca → Base de memoria)",
    "存入记忆库失败：{}" to "No se pudo guardar en la base de memoria: {}",
    "每次对话都带上的常驻内容（最多 {} 条、置顶优先）；点一条可直接改写，其余记忆按需召回。" to "Contenido fijo que acompaña cada conversación (hasta {} elementos, primero los anclados); toca uno para editarlo; el resto se recupera a demanda.",
    "已开启：按人格记忆，只注入 / 召回「{}」名下的记忆" to "Activado: memoria por personalidad; solo se inyectan o recuperan los recuerdos de «{}»",
    "「{}」的记忆" to "Recuerdos de «{}»",
    "「{}」还没有记忆" to "«{}» aún no tiene recuerdos",
    "已开启：按提问自动召回「{}」里的知识" to "Activado: el conocimiento de «{}» se recupera automáticamente según la pregunta",
    "「{}」的知识条目" to "Entradas de conocimiento de «{}»",
    "「{}」还没有知识条目" to "«{}» aún no tiene entradas de conocimiento",
    // 临时会话（新建页开关 / 对话页下拉）
)
