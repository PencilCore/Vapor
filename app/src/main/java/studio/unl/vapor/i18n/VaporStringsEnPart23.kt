// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 英文词典 · 分块 23（新建页「库」快捷面板：记忆库 / 知识库页签的开关提示与空态文案）。 */
internal fun vEnExact23(): Map<String, String> = mapOf(
    // 记忆库页签
    "已关闭：不注入、不召回、不提供记忆工具；数据仍保留" to "Off: memories are not injected, recalled, or offered as tools; data is kept",
    "在「库 → 记忆库」里新建，或对话里让 AI 记住这个人格的事" to "Create one in Library → Memory Bank, or ask the AI to remember things for this persona in chat",
    // 知识库页签
    "已关闭：不参与对话召回，也不提供知识工具；数据仍保留" to "Off: knowledge is not recalled in chat and knowledge tools are off; data is kept",
    "已开启：还没有知识库，去「库 → 知识库」添加" to "On: no knowledge base yet — add one in Library → Knowledge base",
    "还没有知识条目" to "No knowledge entries yet",
    "在「库 → 知识库」里点右上角 ＋ 添加笔记、文件或网页链接" to "In Library → Knowledge base, tap + at the top right to add a note, file, or web link",
    // 闪记草稿层与记忆设置
    "待整理" to "To sort",
    "都整理完了，没有待整理的闪记" to "All sorted — nothing left to sort",
    "已归档" to "Archived",
    "还没有归档的闪记；在闪记详情点「存为记忆」后会出现在这里" to "No archived flashes yet; tap “Save to memory” in a flash's detail page and it will appear here",
    "存为记忆" to "Save to memory",
    "已存为记忆" to "Saved to memory",
    "正在存入记忆库…" to "Saving to memory bank…",
    "记忆摘要" to "Memory summary",
    "改写" to "Edit",
    "还没有常驻记忆。把重要的事实或偏好标成「长期事实 / 长期偏好」就会出现在这里。" to "No standing memories yet. Mark important facts or preferences as Long-term fact / Long-term preference and they will show up here.",
    "任务模式按需查记忆" to "Recall memories on demand in Task mode",
    "聊天模式按需查记忆" to "Recall memories on demand in Chat mode",
    "人格记忆分离" to "Separate memory per persona",
    "人格与指令" to "Persona & instructions",
    "按人格分离" to "Per persona",
    "全部人格共用" to "Shared by all personas",
    "常驻指令" to "Standing instructions",
    "已开启：人格记忆分离已关闭，所有人格共用一份记忆" to "On: persona separation is off — all personas share one memory pool",
    "全部人格的记忆" to "All personas' memories",
    "还没有记忆" to "No memories yet",
    "只在问题相关时按需召回，不是每轮都塞：一次最多几条、同一条在一个会话里最多命中一次、24 小时内再命中降权。" to "Recalled only when relevant, not stuffed into every turn: a few entries at most, each memory hits at most once per conversation, and hits within 24 hours are down-weighted.",
    "记忆摘要最多 3 条（置顶优先），在「记忆库」顶部可直接查看和改写，每次对话都带着，不用等召回。" to "Up to 3 standing memory items (pinned first). View and edit them at the top of Memory bank; they ride along every conversation without waiting for recall.",
    "闪记是记忆库的草稿层：闪记本身全局共用、不会自动注入或召回；只有整理成记忆的条目才参与这里的规则。关闭后不注入、不召回、不提供记忆工具，已有条目与回收站保留。" to "Flashes are the draft layer of the memory bank: flashes stay global and are never injected or recalled automatically; only entries saved as memories follow these rules. When off, nothing is injected or recalled and memory tools are off; existing entries and trash are kept.",
    "你自己写的长期要求，每次对话都生效；和自动学到的记忆分开保存、分开注入。" to "Long-term rules you write yourself, applied to every conversation; stored and injected separately from learned memories.",
    "开：每个会话只注入、召回、读写自己人格名下的记忆；闪记不受影响，始终全局共用。" to "On: each conversation only injects, recalls and reads memories of its own persona; flashes are unaffected and always shared.",
    "关：所有人格共用一份记忆（注入、召回与记忆工具都能看到全部）；每条记忆的归属仍保留，重新打开开关后会按原归属恢复分离。" to "Off: all personas share one memory pool (injection, recall and memory tools see everything); each memory keeps its owner, so separation is restored when you turn it back on.",
    "临时会话" to "Temporary chat",
    "临时会话已打开" to "Temporary chat is on",
    "打开临时会话" to "Turn on temporary chat",
    "关闭临时会话" to "Turn off temporary chat",
    "临时会话：已开启，关闭后本会话将保留为普通会话" to "Temporary chat: on. Turn it off to keep this conversation as a normal chat.",
    "离开即弃，关闭后转为普通会话" to "Discarded when you leave; turn off to keep as a normal chat",
)

internal fun vEnPattern23(): List<Pair<String, String>> = listOf(
    "已存入记忆库：{}（可在「库 → 记忆库」查看或编辑）" to "Saved to memory bank: {} (view or edit in Library → Memory bank)",
    "存入记忆库失败：{}" to "Failed to save to memory bank: {}",
    "每次对话都带上的常驻内容（最多 {} 条、置顶优先）；点一条可直接改写，其余记忆按需召回。" to "Standing content carried into every conversation (up to {} items, pinned first); tap one to edit it, other memories are recalled on demand.",
    "已开启：按人格记忆，只注入 / 召回「{}」名下的记忆" to "On: remembered per persona; only “{}” memories are injected / recalled",
    "「{}」的记忆" to "Memories of “{}”",
    "「{}」还没有记忆" to "“{}” has no memories yet",
    "已开启：按提问自动召回「{}」里的知识" to "On: knowledge in “{}” is recalled automatically based on your question",
    "「{}」的知识条目" to "“{}” knowledge entries",
    "「{}」还没有知识条目" to "“{}” has no knowledge entries yet",
    // 临时会话（新建页开关 / 对话页下拉）
)
