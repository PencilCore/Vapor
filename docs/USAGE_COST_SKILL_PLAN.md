# 用量费用化 + 技能系统完善 计划

> 目标：用量统计页排布优化并显示预估费用；**聊天框上下文统计面板（上下文球）同步显示预估费用**；模型页可填写/抓取价格；加「AI 按模型定价总结」按钮并把它做成技能；同时完善技能系统，支持在聊天框直接选取技能。
> 约束：只改本计划列出的文件与局部，其余保持不变；沿用 Vapor/UNL 视觉语言（Surface1 卡片、2dp 间距、现有直角规则）；所有改动落在真实工程 `vapor-agent` 仓库根目录，编译 + 真机截图验收。

## 0. 现状核对（已读代码）

- `app/src/main/java/studio/unl/vapor/UsageStatsScreen.kt`：VaporLazyPage，Hero（总 tokens + 输入/输出条）→ 3 行两列指标卡（缓存命中/写入、推理/请求、模型用时/覆盖会话）→ 时间范围 → 按模型卡片 → 会话排行 → 说明。全页没有任何价格概念。
- `TotalUsage.kt`：`summarizeUsage()` 聚合 `UsageRecord`；`UsageModelRow` 只有 input/output/cacheRead/cacheWrite/reasoning/requests/durationMs；`formatTotalUsage()` 供工具输出文本。
- `SettingsStore.kt`：`ProviderModel(modelId, displayName, enabled, contextLength, maxOutputTokens, capabilities)`，`@Serializable`，`Json { ignoreUnknownKeys = true; encodeDefaults = true }`，providers 以 JSON 存 SharedPreferences → **新增带默认值的字段无需迁移**。
- `ProviderScreens.kt`：`fetch()` / `parseModels()`（已解析 `context_length`、`max_output_tokens`、能力标签）、`fillMissingModelMeta()`、`mergeFetchedModels()`、`ModelEditDialog()`（约 1585 行）。
- 技能：`vapor-orchestrator/.../Skills.kt`（`Skill` + `SkillCatalog` + `load_skill` 工具 + `parseMarkdown` front matter）；app 层 `BuiltinSkills.kt` 4 个内置技能；`ChatViewModel` 用 `SkillCatalog(BuiltinSkills.all())` 一次性注入，`skillInfos()` 只读；`OrchestrationScreen.SkillsPage` 只读展示并注明「技能导入与资源读取仍为规划项」。
- 斜杠/输入框：`SlashCommands.kt`（BuiltIn + Template 两类，`ComposerSlashPopup`），`ChatViewModel.submit()` 解析；运行中或带附件时不解析。
- 聊天框上下文统计：`ContextStats.kt` —— `computeContextStats(messages)` 从转录派生 `ContextStats`（contextTokens、last* 上次请求构成、total* 会话累计、turns/steps/toolCalls、llmMs、lastModel），**不区分模型**（只有 `lastModel`）；`ContextUsageButton`（输入条右侧 34dp 上下文球）+ `ContextUsagePopup`（环形占比、上次请求构成堆叠条、会话累计 StatCell、运行节奏、压缩按钮）。`ChatViewModel.contextStats` / `refreshContextStats()`，`ChatScreen.kt` 与 `assistant/SystemHelperActivity.kt` 共用同一套面板，`VaporSelfTools` 的 `vapor_get_state` 也读它。
- 工具：`VaporSelfTools.kt`（`vapor_get_usage`）、`VaporProviderTools.kt`（`vapor_manage_provider`）、`vapor-web`（`web_search` / `web_fetch`）、`ToolRegistry.activateTools/activateDeferred`、`ApprovalGate` 敏感审批。

## 1. 决策点（默认值如下，实施前请确认）

| # | 决策 | 推荐默认 |
|---|---|---|
| 1 | 计价口径 | 每百万 tokens 单价；每个模型存输入/输出/缓存读/缓存写 4 个价 + 币种（USD/CNY），全局默认 USD；用量页按币种分组展示，**不做汇率折算** |
| 2 | 缓存与输入的关系 | `input` 含缓存命中部分：非缓存输入 = `input - cacheRead`（下限 0）按输入价；缓存读按缓存读价（未填则回退输入价）；缓存写按缓存写价（未填回退输入价）；输出按输出价 |
| 3 | AI 写回价格 | 需走现有敏感操作审批；只在用户点「AI 定价总结」或主动选中技能时触发 |
| 4 | 技能系统范围 | 内置技能（可禁用、可复制为自定义）+ 用户自定义技能（SKILL.md 导入/粘贴/编辑/删除）；聊天框可多选 |
| 5 | 按钮触发位置 | 用量页顶栏新增「AI 定价总结」按钮；点击后跳到对话页并以预选技能方式发送 |

## 2. 阶段一：数据层（模型价格）

- `SettingsStore.kt` → `ProviderModel` 新增字段（全部带默认值）：
  `inputPrice / outputPrice / cacheReadPrice / cacheWritePrice: Double = 0.0`、`priceCurrency: String = "USD"`、`priceSource: String = ""`（`manual` / `api` / `ai`）。
- 新增 `ModelPricing.kt`（纯函数，便于单测）：
  - `costOf(row: UsageModelRow, price: ModelPrice): Double`（按决策 2 口径，缺价回退）；
  - `formatPrice()` / `formatCost()`（`$` / `¥`、自适应小数位）、`isPriced()`；
  - `parsePricePerMillion(raw: String?): Double?`（兼容「每 token」字符串如 `"0.000003"` → ×1e6）。
- `ProviderScreens.kt`：
  - `parseModels()` 扩展解析价格字段：OpenRouter 风格 `pricing.prompt / completion / input_cache_read / input_cache_write`、中转站常见 `input_price / output_price / price / cost`；解析成功标 `priceSource = "api"`；
  - `fillMissingModelMeta()` 同步补价格（本地已有值优先，不覆盖手填）；
  - `ModelEditDialog` 增加价格输入区（4 个价格 + 币种选择 + 「从接口抓取」按钮；「让 AI 查」入口跳对话并预选技能）。

## 3. 阶段二：用量统计页（排布 + 费用）

- `TotalUsage.kt`：
  - `UsageModelRow` 增加费用派生（价格从设置注入，不进流水）：`cost`、`priced`、`unitSummary`；
  - `TotalUsage` 增加 `costByCurrency: Map<String, Double>`、`pricedModelCount`、`unpricedModels`；`formatTotalUsage()` 同步输出费用行与未定价清单（工具与页面同源）。
- `UsageStatsScreen.kt` 重排（视觉语言不变）：
  - **Hero**：主数字改为「预估总费用」（按币种，如 `$12.34`；多币种分行），副行保留总 tokens 与输入/输出占比条；全部未定价时回退 tokens 为主数字并提示「尚未填写模型价格」。
  - **指标区**：3 行两列压缩为 2 行（缓存命中+写入合并为「缓存」卡、推理+请求合并为「请求」卡、模型用时+覆盖会话合并为「会话」卡），减少首屏占用。
  - **顶栏 actions**：新增「AI 定价总结」图标按钮；新增排序切换（按 tokens / 按费用）。
  - **按模型卡片**：右侧主数字为费用，次行 tokens；第三行显示单价摘要（`输入 $3/M · 输出 $15/M`）；未定价模型显示「未定价 · 去填写」可点击跳转模型页。
  - **会话排行**：默认只显示前 3 条 + 「展开全部」，其余保持不变。
- `MainActivity.kt`：用量页回调增加 `onAskPricing`、`onOpenModelPricing(modelId)`。

### 3.1 聊天框上下文统计面板（上下文球点开的「上下文用量」）

- `ContextStats.kt`：
  - `computeContextStats()` 增加按模型聚合（`byModel: List<ContextModelUsage>`：model / requests / input / output / cacheRead / cacheWrite / reasoning），口径与 `summarizeUsage` 一致，供费用计算使用；`lastModel` 与现有字段保持不变；
  - 费用不进 `ContextStats`（价格来自设置而非转录）：由 UI 层用 `ModelPricing` 按 `byModel` 现算，避免价格改动后要重建转录。
- `ContextUsagePopup`（只增不重排，保持圆环、堆叠条、运行节奏、压缩按钮不动）：
  - 「会话累计」区新增一行 StatCell：**预估费用**（按币种；多币种分行）与 **未定价模型数**；费用为主数字，tokens 保持原位；
  - 「上次请求构成」三行（缓存命中 / 新输入 / 输出）右侧各加一行小字费用（可开关，默认显示）；
  - 若本会话用到的模型都没定价：费用格显示「未定价」+ 可点击「去填写」跳模型页；
  - 顶部徽标在有价格时补价格来源（`api` / `manual` / `ai`）。
- `ChatViewModel.refreshContextStats()`：把当前价格表（`settings.providers` 里的模型价格）随 `settings` 版本号一起传入，保证在模型页改完价格返回对话页后立即刷新。
- `VaporSelfTools` 的 `vapor_get_state`：输出追加会话预估费用与未定价模型（与面板同源）。
- 口径复用阶段一 `ModelPricing`（非缓存输入 = `input - cacheRead`、缓存读写单独计价、缺价回退），不做汇率折算。

## 4. 阶段三：工具与「AI 定价总结」按钮

- `VaporSelfTools.kt` 新增：
  - `vapor_get_prices`：列出各模型价格、来源、缺失清单；
  - `vapor_set_model_price`：写单个模型价格（`sensitive = true`，走审批）；
  - `vapor_get_usage` 输出追加费用与未定价模型。
- `VaporProviderTools.kt`：`vapor_manage_provider` 的 `add_model` 可选接受价格参数。
- `BuiltinSkills.kt` 新增技能 `usage-cost`（英文正文，与现有技能一致）：
  1. `vapor_get_usage` 取按模型用量；
  2. `vapor_get_prices` 取已配置价格；
  3. 缺失价格的模型用 `web_search` / `web_fetch` 查官方定价页，记录来源链接与抓取时间；
  4. 汇总建议价格表，调用 `vapor_set_model_price` 写回（需审批，注明来源与不确定项）；
  5. 输出按模型费用总结（模型 / tokens / 单价 / 费用 / 占比 + 合计），并提示价格可能过期。
- `ChatViewModel.kt`：新增 `sendWithSkills(skillNames, displayText, promptText)`（或 submit 增加预选技能参数），把技能正文注入本轮 prompt 并按 `allowedTools` 激活工具；按钮点击后切到对话页发送，气泡显示「按模型定价总结用量」。

## 5. 阶段四：技能系统完善（聊天框可选取）

- `vapor-orchestrator/Skills.kt`：`Skill` 增加 `source`（builtin/user）与 `enabled`；`SkillCatalog` 增加 `setEnabled()`、`reload()`、`indexText()` 只列启用项；`load_skill` 保持不变。
- 新增 `SkillStore.kt`（app 层）：`files/skills/<name>/SKILL.md` 读写（复用 `Skill.parseMarkdown`）；内置技能只读但可禁用、可「复制为自定义」；支持导入（SAF `OpenDocument` 选 .md）、粘贴文本新建、重命名、编辑、删除；变更后即时 `register/unregister` 并刷新提示词与编排页。
- `OrchestrationScreen.SkillsPage`：由只读改为可操作（启用开关、导入、新建、编辑、删除、查看正文、复制为自定义），删除复用敏感操作审批；保留「模型只看到名称与描述，命中时 load_skill」说明。
- 聊天框选取（`SlashCommands.kt` + `ChatScreen.kt`）：
  - 斜杠面板新增「技能」分区（`/skill <名称>` 或独立分组），选中后在输入框上方显示技能 chip，可多选、可移除；
  - 发送时把所选技能正文注入本轮 prompt（等价自动 `load_skill`），并按 `allowed-tools` 激活对应工具；
  - 编排页技能项增加「在对话中使用」快捷入口。
- Token 约束：默认仍只把「名称 + 描述」索引进提示词，仅在用户预选技能时注入正文。

## 6. 阶段五：验证

- 单测：`ModelPricing` 费用计算（含缓存口径、缺价回退）、`summarizeUsage` 费用聚合、`computeContextStats` 按模型聚合与会话费用、`Skill.parseMarkdown` / `SkillStore` 读写、`vapor_get_prices` / `vapor_set_model_price`、斜杠技能解析与多选注入。
- 编译：`gradlew :app:assembleDebug` + 相关 `test` 任务，保留日志。
- 真机：安装后截图验收用量页新排布与费用显示、模型编辑价格区与接口抓取、**聊天框上下文球面板的费用行与未定价提示**、AI 定价总结全链路（查价 → 审批写回 → 页面刷新）、聊天框选取技能；**adb 操作前先征得同意，无线调试端口随机，失联时由你重新提供**。

## 7. 风险与回退

- 价格口径易错（缓存是否计入输入）→ 全部集中在 `ModelPricing`，用单测锁死；用量页与上下文面板共用同一套计算。
- 上下文面板原先不区分模型 → 先补 `byModel` 聚合再算费用，避免用 `lastModel` 的单价误算整个会话。
- 多币种混杂 → 按币种分组，不自动折算，避免误导。
- AI 抓取的价格可能过期或抓错 → 必须带来源链接与时间，写回走审批，页面标 `ai` 来源。
- 技能正文注入增加 token → 仅预选时注入；不预选时行为与现在一致。
- 每阶段独立可编译；任一阶段失败可单独回退，不影响其余阶段。

## 8. 实施顺序

阶段一 → 阶段二 → 阶段三 → 阶段四 → 阶段五（每阶段结束编译一次，可单独验收）。
