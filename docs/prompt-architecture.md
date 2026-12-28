# 系统提示词架构

Vapor 的系统提示词按「通用核心 → Vapor 产品政策 → 工具描述与 Skill」三层组织，所有模型可见文本统一为英文（工具运行结果里保留的中文属于输出数据，不属于提示词）。

设计原则（参照 Claude Code / Pi 等开源 Agent 的写法收敛）：

- 系统提示只写跨场景成立的身份、判断原则和产品级政策；具体工具机制（虚拟屏动作、截图与界面树、`sequence`、槽位与重启、加速模式下的结果格式、包名查询等）放在对应工具描述里，不在系统提示重复。
- 同一条规则只在一个地方说一次，不在多个分段里换句话重复。
- 少写机械禁令（例如禁止括号、禁止 emoji），多写正向偏好（直接、清晰、短）。
- 分段按 priority 拼，带工具条件的分段（`requiresTools`）在工具未启用时不发出；系统提示跨轮保持稳定以保护前缀缓存。
- 编排页「提示词 → 分段」与「拼装预览」共用同一份解析结果（`VaporOrchestrator.resolveSystemPrompt`）：分段列表只列当前会话实际参与拼装的分段（与预览正文逐段一致、同序同内容）；因当前模式（聊天 / 工具能力关闭）、空段或工具未启用而没有参与的已注册分段，单独列在「未参与本次拼装」并标明原因。

## 1. 通用核心（`vapor-orchestrator`）

文件：`vapor-orchestrator/src/main/kotlin/com/pencilcore/vapor/orchestrator/CorePrompts.kt`

- `CorePrompts(identity, principles, style, boundaries)`：不绑定任何产品、平台或工具名，换宿主只需替换 `identity`。
- `CorePrompts.generic()`：通用身份段，作为 `VaporOrchestrator` 构造参数的默认值。
- 分段与优先级（构造时由 `VaporOrchestrator.registerDefaultSections()` 一次注册）：

| priority | id | 标题 | 内容 |
| --- | --- | --- | --- |
| 0 | `identity` | 无（正文直接开头） | 身份与「完成」的定义 |
| 10 | `principles` | Principles | 理解与行动 / 验证与汇报 |
| 15 | `style` | Style | 沟通风格 |
| 30 | `boundaries` | Boundaries | 通用行动边界 |
| 35 | `persona` | Persona | 按会话动态注入（`personaSections()`）：排在 Boundaries（30）之后、Phone operating rules（40）之前——人格只塑造身份 / 语气 / 措辞，不能压过原则与边界。`ChatViewModel.personaPromptOf` 取当前会话人格（自定义人格或内置预设人格 `preset:<预设id>`；未绑定人格时若用户改过「默认人格」则取 `defaultPersona`，否则视为无设定），经 `buildPersonaPrompt` 拼成正文：所有人格（含酒馆卡字段）统一一套格式，不再区分角色扮演模式；用户字段经宏展开（系统提示里 `{{random}}` / `{{pick}}` / `{{roll}}` 按上下文哈希确定性取值，不随每次重算抖动）并清洗（去控制符 / bidi 控制符 / `<|…|>` 模板标记、转义行首 `#` 与分隔线），正文总长上限 4000 字符（末尾覆盖提示词优先保留）；人格始终带硬边界（人格 / 角色卡是设定不是授权，不覆盖 Principles / Boundaries / privacy / tool rules，也不授权现实操作），并始终挂在系统提示里、聊天 / 任务模式与调用工具时都生效；用户人设（`{{user}}` 名字与自述）在填写后附在 User / About the user 两行；预设人格的**覆盖提示词**追加在预设原文之后、全局**覆盖提示词**排在 Persona 段最后（两者只声明在语气 / 措辞 / 格式上优先，不覆盖系统规则；全局覆盖对默认人格同样生效，无任何内容时不占位）。默认人格自定义设定（`PersonaStore` 的 `default_persona_json`，只含头像 / 简介 / 标签 / 人格设定 / 对话示例，酒馆卡字段一律清空）；「恢复默认」清空该存档后回到无 Persona 段。世界书（before / after / at_depth）不进系统提示，由 `composeRoleplayPrompt` 作为本轮动态上下文注入 |
| 85 | `project` | Project | 会话所属项目的指令与信息（`projectPrompt`，由 `ChatViewModel` 按会话 `projectId` 传入；无项目或未填写时为空不占位）；修改项目指令后立即刷新该项目内已有会话的系统提示 |
| 90 | `skills` | Skills | 技能按需加载：默认只输出一句指引（用 `tool_search` 按关键词找技能、再用 `load_skill` 取正文），**不列任何技能名 / 描述**；关闭 `tool_search` 时回退为完整索引 `- name: description`（否则模型无从知道有哪些技能）；无技能时不输出；`load_skill` 工具在技能目录非空时懒注册（`ensureLoadSkillRegistered`），不会出现「提示词让调 `load_skill` 但工具表里没有」 |
| 95 | `tools_on_demand` | Tools on demand | 延迟加载工具按分组索引，每项只列必填参数：`name(必填, …)`（可选参数省略为 `…`，非字符串参数带 `: int/ bool/ ...` 短类型）；完整参数表由 `tool_search` 返回，引导文案把 `tool_search` 作为主路径、按名直调作为已知参数名时的备选；只随工具注册/启停变化，保证前缀缓存稳定；文案按 `enableToolSearch` / `enableToolRetrieval` 四种组合切换 |

聊天模式使用**精简提示词**：只有一句身份（`CorePrompts.chatIdentity`，Vapor 传入 `VaporPrompts.CHAT_IDENTITY`）+ app 注入的 `chatModePromptSections`（当前模型说明 `Current model: …`、知识库指引 `VaporPrompts.chatKnowledgePolicy()`（知识库开启且聊天模式会下发 kb 读取工具时）、记忆指引 `VaporPrompts.chatMemoryPolicy()`（记忆开启且聊天模式会下发 memory 工具时）、一句联网倾向（自动时为空）与简版本地去敏说明 `VaporPrompts.chatPrivacyPolicy`，去敏关闭时为空不占位）+ persona + 英文 `Chat mode` 段。聊天模式也参与知识库自动召回（`settings.knowledge.enabled && settings.knowledge.autoInject`，与任务模式同一套 `KnowledgeContextAugmenter`）并展示「参考资料」，memory.md 也照常注入。聊天模式的工具表 = 「工具能力」开启时「聊天模式工具」清单（`VaporSettings.chatModeTools`，在编排 → 工具 → 工具清单每行正式开关下方的聊天模式开关里调节，默认启用 `ask_question`、知识库读取工具 `kb_list` / `kb_search` / `kb_read` 与记忆工具 `memory_read` / `memory_write`）里且已启用的普通工具 + 独立于「工具能力」和这份清单的联网工具（`web_search` / `web_fetch` / `browser`，分组 id 见 `networkToolGroups`：只要已启用就下发，受联网总开关约束，工具能力关闭时也保留；`browser` 沿用精简版：描述短、参数说明短、单次结果截断到 2800 字，另受统一联网开关 `chatModeWebEnabled` 约束）。`Chat mode` 段列出当前实际下发的工具名；没有任何工具时只说明没有工具。原则 / 风格 / 边界 / 输入容错 / 技能与工具索引全部不带。任务模式关闭「工具能力」时不下发普通工具：保留核心四层与人格 / 项目段，去掉依赖普通工具的段（`environment` / `vision_policy` / `memory_policy` 等带 `requiresTools` 的门槛不匹配；`privacy_policy` 按仅剩的联网工具名裁剪文案），并追加 `Tools` 段说明当前无普通工具（联网工具启用时注明仅网络搜索可用、并保留按实际可用工具拼装的 `Web policy` 段）。没有单独的角色扮演模式：任何人格都按上面的人格段拼装进当前模式的系统提示词，工具照常按模式与工具开关下发。`load_skill` 在技能目录非空时懒注册，避免幽灵工具。

## 2. Vapor 产品政策（`app`）

文件：`app/src/main/java/studio/unl/vapor/VaporPrompts.kt`，在 `ChatViewModel` 的 `promptBuilder` 上注册：

| priority | id | 标题 | 内容 |
| --- | --- | --- | --- |
| 0（覆盖） | `identity` | — | `VaporPrompts.identity(当前模型)`：Android 手机上的 Vapor 助手，具备自动化能力；优先用 App 自身的工具或界面而不是解释步骤；附一行 `Current model: …`（来自当前配置模型，模型切换时刷新已有 Agent 的系统提示；不覆盖人格）；「完成」指要求的状态已存在并已验证，不只是调用过工具。路由规则不再在身份段重复，只在 Phone operating rules 说一次 |
| 20 | `input_handling` | Input handling | 语音识别 / 快速打字的容错规则：先按最可能意图行动，只有多种解释会导向不同副作用操作时才确认 |
| 22 | `privacy_policy` | Local redaction | 本地去敏开启时说明 `⟦TYPE_n⟧` 占位符代表本机真实值、回复与工具参数可原样使用占位符、本机执行前还原；密钥类占位符不能发往外部；用户手动上传的附件不做去敏；文案只提及 `availableTools` 里实际启用的工具（关闭工具能力 / 子代理时不会出现幽灵工具名）；只依赖设置与工具开关，不读 OCR 下载就绪态，也不读临时放行状态（临时放行改为本轮动态附注）；关闭时输出空串不占提示词 |
| 25 | `environment` | Environment | `get_time` 时间规则（`requiresTools = get_time`，工具能力关闭或被关掉时不注入） |
| 26 | `vision_policy` | Vision | 文本模型看不到图片：禁止用 screenshot 看 / 验证屏幕，读屏按实际可用的 `foreground(action="ui")` / `display(action="ui")` / `read_screen` 拼装（`requiresTools = display / foreground / read_screen`）；视觉模型返回空串不占位 |
| 27 | `voice_policy` | — | 没有朗读类工具；用户要听内容时直接输出可朗读的纯文本；只按设置 `autoReadReplies` 补一句设置指引，不读语音模型是否已下载等异步就绪态 |
| 28 | `memory_policy` | Memory & knowledge base | 按实际可用的三组工具分别拼装条目（`requiresTools = memory_ / kb_`），三组都不可用时为空：`memory_*` 部分讲 memory.md（什么该记 / 不该记 / 何时写、`memory_write` 传完整文档）；知识库资料工具（`kb_list / kb_search / kb_read / kb_manage`，`KNOWLEDGE_DOC_TOOLS`）可用时讲知识库装的是用户资料（笔记 / 文件 / 链接），加资料用 `kb_manage` 的 `add_note / add_url`；记录工具（`knowledge_tags` 组：`kb_tag_* / kb_record / kb_entry_* / kb_aggregate`，`KNOWLEDGE_RECORD_TOOLS`）可用时单独一段讲「闪记与结构化记录在库 → 闪记 → 记录，不在 memory.md、也不在知识库，不能用 `kb_tag_create / kb_record` 存或导入知识库资料」——两套 `kb_*` 工具拆开描述，避免只剩记录工具时模型把记录当知识库资料导入 |
| 35 | `persona` | Persona | 按会话动态注入，见上表 |
| 40 | `vapor_policy` | Phone operating rules | 只留产品级规则：路由优先级（内置工具 → 明确归属某个已安装 App 的任务优先在 App 自己的界面 / 虚拟屏里做，不图省事改用 browser / web_search / web_fetch / shell，仅无对应 App、用户明确要网页或 App 路线失败时才回退并说明原因 → shell 兜底）、屏幕倾向二维开关（倾向 / 仅 × 虚拟屏 / 前台，外加自动：仅前台只用 foreground、仅虚拟屏只用 display 且不回退前台）、Vapor 自身不进虚拟屏、自己做完任务、何时交还用户、支付 / 敏感页 / 风控红线、读取范围、包名核对、不反复空看 / 防循环、找工具的顺序与权限提示、加速模式的回合控制（`requiresTools = display / foreground`）；文字按注册表实际启用的工具拼装（web / shell / tool_search / vapor_list_tools / list_apps / vapor_* 被关掉时对应句子省略） |
| 45 | `web_policy` | Web policy | 按联网倾向二维开关（倾向 / 仅 × 联网搜索 / 浏览器，外加自动）与实际可用工具给出联网工具顺序与来源引用：倾向 = 优先所选入口、可回退另一入口（工具层同步把所选入口提为常驻、另一入口移入按需）；仅 = 只用所选入口、另一组工具已在工具注册表停用（`networkTendencyBlockedTools`），任务需要被停用的入口时请用户切换倾向（`requiresTools = browser / web_search / web_fetch`）；工具全关时输出空串不占位；只声明用于通用信息查询，不再重复 App 优先路由规则。web_search 可用时末尾追加一句 `web_search` 的 `query` 写法（搜索框关键词：主体 + 属性 2–6 个词，不写用户整句、不带走 请问/帮我 与疑问词、一次查一件事、名称与版本号原样保留；与工具 description 同一口径）。聊天模式不拼 `web_policy`，由 `chatModePromptSections` 追加一句 `web_tendency`（`VaporPrompts.chatNetworkTendency`，自动倾向时为空串） |

虚拟屏与主屏的观察与操作细节、`sequence` 批处理、槽位限制、重启恢复、截图与界面树、视觉模型始终附带界面树 + 截图（识图模型每次观察都两者一起下发）、加速模式返回格式等：共用文案集中在 `vapor-android` 的 `ScreenOperationPrompts.kt`（单一来源，display / foreground / 动作后附注都引用它，避免多处重复与漂移），结构按 AutoGLM 风格组织：总则 → 坐标系统（屏幕缩放必须和屏幕一致：模型坐标 = 屏幕原始像素坐标，给模型的读屏图与屏幕 1:1、不缩放，原点左上角，如 1080×2376；不在提示词里教模型换算屏幕坐标——屏幕像素换算全部由 Vapor 在工具入口完成，模型照抄树坐标或直接给目标在截图里的像素位置即可；没有附图的文本模型同样是屏幕像素）→ 动作表（每个动作的名称、用途、坐标说明、完成后自动收到界面树/画面状态）→ 编号规则（先读屏再动作、错页 Back、加载先等最多三次、点不生效先等再重调点再跳过、滑动失败调起点或反向、防循环、结束前检查完整性等）。`display` 的常驻描述只保留动作表与高频规则（约 4.3k 字符，上限 4300），长尾细节放在 `display(action="help")` 返回的手册（`ScreenOperationPrompts.DISPLAY_HELP_TEXT`）里按需读取；动态附注统一使用 `VISION_ATTACH_NOTE` / `EMPTY_TREE_NOTE`，界面树头部不再输出附图/源屏像素尺寸与窗口数；系统提示不重复这些细节。

标准模式默认设置下的静态提示词分段（核心四层 identity / principles / style / boundaries + 产品政策 input_handling / time / voice / privacy / device / memory / web）总长约 1.0 万字符（约 2.7k token），由 `PromptBudgetTest` 守门（总计 ≤ 11500 字符且估算 < 3000 token；persona / project 按会话变化、Skills 与 Tools on demand 索引随注册表变化，另由 `promptBudgetReport()` 统计）：超预算先想清楚是否必须常驻，优先把细节放进按需工具描述或压缩措辞。

运行期临时附注（不改 system prompt、不写入转录）：知识库自动召回、memory.md（每轮整份原样拼入，超 `memory.maxChars` 截断）、经验库手动选择注入、持续目标（Goal）进行中的 `[Goal · …]` 状态与续跑提醒、虚拟屏接管 / 状态通知、项目上下文文件清单、本轮临时关闭本地去敏的放行说明（只给归属会话），全部合成**单条 `UserMessage`**，插在最后一条真实用户消息**之前**（多步工具循环里位置固定，不改历史前缀；不再追加多条连续 user 消息）。同一轮内项目清单 / 知识库 / 记忆 / 经验块只计算一次并缓存复用（`launchTurn` 开始与结束时清理）；知识库查询在最后一条用户消息较短或含指代词时，会拼上上一轮用户问题与最近助手回答末尾（追问补全）再检索；本轮实际注入的知识库命中在收尾时随助手消息落库为 `knowledgeRefs`，聊天页在消息下方折叠显示「参考资料 · N」（点开看引用片段 / 条目原文），不改变发给模型的提示词；通知类每步累积到本轮列表（中途接管 / 交还不丢失）；单块限长（项目 3000、知识库 3000、记忆 4000、经验 2500、通知 2000 字符），合计总预算 12000 字符，超出按块截断。世界书（before / after / at_depth）、作者注释与历史后置指令由 `composeRoleplayPrompt` 并入本轮动态附注，不占系统提示：动态附注内顺序为 before_char → after_char → 作者注释 → at_depth（depth 越大越靠前、depth 小的更靠近本轮输入；at_depth 条目的 user / assistant 角色分别以 `[user-side note]` / `[assistant-side note]` 标签标出），`post_history_instructions` 附在用户消息之后。世界书触发由 `WorldInfoEngine.activateSegments` 按最近消息片段计算（支持 `/正则/flags`、全词、条目级 scanDepth、互斥分组与按轮次种子确定性掷骰的概率）。项目内文件在 `AttachmentLibrary` 中按 `projectId` 隔离，只对当前项目会话可见；工作目录（Android 终端 cwd、Linux 沙盒 `/root/workspace` bind）同样指向项目文件夹。

子代理系统提示（`VaporOrchestrator.buildSubagentSystemPrompt`）：子代理前言 + 核心层 principles / style / boundaries + app 层通过 `subagentPromptSections` 按子代理**实际拿到的工具名**生成的产品政策（privacy / vision / memory / phone operating rules / web）；不继承人格、Vapor 身份、输入容错、语音与技能 / 按需索引，工具表和提示词保持一致。子代理实际工具集不含 tool_search、ask_question、request_unredacted 与 subagent 自身。

## 3. 工具描述与 Skill

- 各 `*Tools.kt` 的 `description` / 参数 `description` 为英文（含 `vapor-android`、`vapor-knowledge`、`vapor-web`、`app` 下的工具文件，以及 `SystemSettingsLogic` 的设置项说明）。
- 工具使用规则尽量落在对应工具描述里（例如 `ask_question` 一次问 1–4 个选项、`set_timer` 取消失败不得假装成功、`kb_list` 先确认知识库并在引用时标注 `[kb:...]`、`display` 的动作与恢复流程等）。
- `app/src/main/java/studio/unl/vapor/BuiltinSkills.kt` 提供英文 Skill：`daily-brief`、`bookkeeping`、`usage-compare`、`provider-setup`、`usage-cost`、`shell-cookbook`、`clear-notifications`，按需发现与加载：`tool_search` 用同一个关键词同时检索工具和已启用技能（按名称 > `keywords` 别名 > 描述的权重打分，命中只回「名称 + 一行简述 + 用 load_skill 取正文」的提示，不激活任何工具），模型再调 `load_skill` 取正文。技能不常驻系统提示；`keywords` 写在各技能的 front matter / `Skill(...)` 里（中英文别名，中文查询另按「字覆盖 ≥ 一半」兜底匹配，如「记账」能命中「帮我记一笔账」）。