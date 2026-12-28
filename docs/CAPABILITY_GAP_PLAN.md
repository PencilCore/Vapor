# 能力缺口治理计划：从「清不了通知」到不再一个个补

> 日期：2026-12-20｜状态：待确认｜范围：`vapor-android`（工具 / 通知监听服务）、`vapor-orchestrator`（提示词 / 缺口记录）、`app`（编排页 / 权限中心 / 内置技能）
> 起因：真机说「把通知栏清空」，Agent 回答「没有删除/清除通知的接口」，只给了手动操作和打开通知栏两个替代。

## 0. 结论

1. **Agent 没说错，不是模型笨**：模型如实说明了自己「能读、能推送、不能清」。缺口在工具层——`VaporNotificationListenerService` 只读，`PersonalTools` 只有 `list_notifications`，`ActionsTools` 只有 `post_notification`，没有任何 dismiss/cancel 接口。
2. **确实还有一批同类缺口**，且这次回答暴露了两个可治理的问题：
   - 原子工具缺一个动作（清通知）；
   - 模型没想到用已有积木组合（`global_action(notifications)` 下拉通知栏 + 读屏 + `click_text("清除")`）去完成，也没把「缺什么能力」留下来变成可追踪记录。
3. **方案分三层**：补原子工具 → 建能力台账与缺口上报（把「还有哪些不会」变成能看见的清单）→ 给 Agent 立规矩：先查、先组合、再谈不会。

---

## 1. 根因拆解（对着代码）

| 层 | 现状 | 位置 |
|---|---|---|
| 服务层 | 只读：只实现 `activeNotifications` 读取；`VaporNotification` 没有 `key` 字段，从未调用 `cancelNotification` | `vapor-android/.../VaporNotificationListenerService.kt`（类注释写明「只读通知监听……不修改任何通知」） |
| 工具层 | `list_notifications`（读）、`post_notification`（发自己的本地通知）；无清除/延后/回复 | `PersonalTools.kt`、`ActionsTools.kt` |
| 组合层 | `global_action` 已支持 `notifications`（下拉通知栏），`click_text` 可按文本点「清除」，`read_screen` / `display` 可读界面。但这条路径没写进任何技能或提示词，且「清除 / 全部清除 / 清空」各 ROM 文案不同，模型不会主动赌 | `AccessibilityTools.kt`、`VirtualDisplayTools.kt` |
| 反馈层 | 模型说不会 → 本轮结束。没有记录「哪类需求没有工具」，用户也没法知道整体边界在哪 | `AgentLoop` 工具失败/检索为空路径 |

另外两个放大器：
- 系统提示词只有一条「if something cannot be done, say so and offer an alternative」（`CorePrompts.kt`），**没有「先查延迟工具 → 再想组合 → 再求助用户」的顺序要求**。
- 60 个设备工具里绝大多数是 `DEFERRED`，模型不调 `tool_search` 就只看得见常驻的那几个；这次它知道 `list_notifications` / `post_notification`，说明搜到了，但没往「无障碍组合」想。

---

## 2. 盘子有多大：还有哪些大概率不会

按「怎么补」分三档。

### A. 补原子工具就能做（系统 API 允许，目前没工具）

| 意图 | 现状 | 补法 |
|---|---|---|
| 清除通知（单条 / 按应用 / 全部） | 🔴 无 | 新增 `dismiss_notifications`，复用通知监听服务的 key（见 §3.1） |
| 媒体播放控制（暂停 / 下一首 / 上一首） | 🔴 无 | `NotificationListenerService#getActiveSessions` 拿 `MediaController` → `media_control`；监听权限已有，成本低 |
| 修改 / 删除日历日程 | 🔴 只有 `list_calendar_events` + `create_calendar_event`（Intent 预填） | 按 `_ID` 做 update/delete（需 `READ/WRITE_CALENDAR`） |
| 新增 / 编辑联系人 | 🔴 只有 `search_contacts` | 按 rawContact 写入（`WRITE_CONTACTS`，高危，审批加严） |
| 查看 / 取消已有系统闹钟、定时器 | 🟡 `set_alarm` / `set_timer` 只能打开系统界面预填，看不到也改不了已有项 | 系统时钟无公开 API：写组合配方（UI 自动化）；Vapor 自己的提醒用 `reminder` 工具管理 |
| 查正在播放的媒体 / 当前前台应用 | 🟡 部分可推 | `get_device_state` 不含；可并入 `media_control` 顺手返回 |

### B. 组合已有工具能做，缺的是配方（写进技能即可）

- 清通知（无障碍路径，作为无监听权限时的兜底）
- 在第三方 App 里完成操作（`display` 虚拟屏 / `foreground` + 无障碍，已有）
- 通过系统设置页完成白名单外的设置（`open_settings` 打开页面 + 读屏指路）

### C. 系统硬限制：只能引导用户，或依赖 Root / Shizuku，不承诺

- 直接开关 Wi‑Fi、蓝牙、飞行模式（Android 10+ 普通应用禁止；`system_settings` 白名单可写部分项但需 Root / `WRITE_SECURE_SETTINGS`）
- 直接拨号、直接发短信（需默认拨号 / 短信角色；现有 `dial_number` / `compose_sms` 只预填）
- 任意文件读写（分区存储，需 SAF 交互）
- 卸载 / 强行停止 / 清空其他应用数据（需系统权限或 Root）

---

## 3. 怎么办：三层治理

### 3.1 第一层（立即止血）：`dismiss_notifications`

**服务层** `VaporNotificationListenerService.kt`
- `VaporNotification` 增加字段：`key: String`（`sbn.key`）、`ongoing: Boolean`（`notification.flags` 含 `FLAG_ONGOING_EVENT` 或 `FLAG_FOREGROUND_SERVICE`）。
- 新增 `suspend fun dismiss(keys: List<String>): Int`：逐个 `cancelNotification(key)`，返回成功条数；服务未连接返回 `null`。
- 只在 `sbn.packageName != 本应用` 的通知上工作（沿用现有过滤），常驻通知主动跳过并计入「跳过」。

**工具层** `PersonalTools.kt` 新增 `dismiss_notifications`
- 参数：`app`（可选，应用名 / 包名，模糊匹配 label）、`contains`（可选，标题或正文关键词）、`all`（布尔，默认 `false`，必须显式传才清全部）。
- 三个筛选条件都不给 → 返回错误，要求明确范围，**不允许空参清空**。
- 返回：`已清除 N 条`（按应用列数量）+ `跳过 M 条常驻通知`；没有命中时说明当前通知栏实际有几条。
- 元数据：`capability = NOTIFICATIONS`、`group = "personal"`、`sensitive = true`、`grantable = true`、`exposure = DEFERRED`。
- 审批弹窗摘要（`ToolPresentation`）：`all=true` 时显示「清空通知栏 · 共 N 条」，其余显示「清除通知 · 聊天应用 / 含“验证码”」。
- 权限中心把「通知读取」文案改为「通知读取与清除」，`CapabilityGate.NOTIFICATIONS` 的可用文案同步。

**纯逻辑与测试**
- `DeviceLogic` 加 `filterDismissTargets(list, app, contains, all)`，单测覆盖：只匹配目标应用 / 关键词同时命中标题和正文 / 常驻通知被跳过 / 空条件报错 / 大小写与中文括号。
- 补充 `ToolPresentation` 的中文名、图标、keywords（清通知、清除、通知栏、dismiss、clear）。

**验收**：通知栏 5 条 → 「把聊天应用通知清掉」只清聊天应用；「清空通知栏」清空但保留常驻并说明；未开通知使用权时返回现有引导文案；杀进程重开后仍可用。

### 3.2 第二层：把「不会」变成清单（能力台账 + 缺口上报）

1. **能力台账** `docs/CAPABILITY_MATRIX.md`：一张表按意图域（通知、媒体、日历、联系人、系统开关、文件、应用管理、第三方 App 操作……）列：想做什么 / 现有工具 / 状态（✅ 已覆盖 · 🟡 需组合 · 🔴 未覆盖 · ⛔ 系统限制）/ 依赖权限 / 备注。
   - 加一个单测：所有已注册工具必须在矩阵里出现归类；🔴 行必须写清「为什么不能」与替代路径，防止拍脑袋。
2. **缺口上报（本地、确定性信号，不让模型自由发挥）**：
   - `tool_search` 无命中 → 记一条 `no_tool`（带上原始 query）；
   - 工具返回含「未开启 / 未授权 / 不支持 / 缺少」的失败 → 记 `permission` / `unsupported`（带工具名）。
   - 存本地库（复用现有会话库或新建 `capability_gap` 表，只存 query 摘要、原因、次数、最近时间，不上传）。
   - 设置 → 编排页新增「能力缺口」分组：按次数排序展示，点开可看该 query 触发了什么、复制出来反馈。这样「还有哪些不会」由真实使用长出来，而不是一次列全。
3. **自检**：`vapor_list_tools` 已存在，不动。

### 3.3 第三层：先查、先组合、再谈不会

1. **产品规则**（`VaporPrompts.kt` 产品政策层，一段话）：没有直接工具时按顺序尝试——① `tool_search` 找延迟工具；② 用 `display` / `foreground` / 无障碍动作（`global_action`、`click_text`、`tap_coordinates`、`set_input_text`）组合完成；③ 需要用户点一下的，直接帮他打开对应界面并指路；④ 都不行才说做不到，并明确归因（缺某个工具 / 缺某项权限 / 系统限制），给可执行替代。禁止编造不存在的工具名。
2. **配方优先于新工具**：能用 UI 组合完成、且跨 ROM 稳定的，先写成内置技能（`BuiltinSkills.kt`，从 5 个扩起）：
   - `clear-notifications`：优先 `dismiss_notifications`；没权限或失败时 → `global_action(notifications)` → `read_screen` 找「清除 / 全部清除 / 清空」→ `click_text` → 收起通知栏。
   - 后续按缺口榜补：关闹钟、切 Wi‑Fi/蓝牙（走设置页引导）、发消息（第三方 App 自动化）。
3. **不做什么**：不把直接发短信、直接拨号、开关 Wi‑Fi/蓝牙写成承诺；不为每个缺口写死一句提示词；不解析模型自然语言做遥测（只用上面的确定性信号）。

---

## 4. 工作包与顺序

### Phase 1：清通知（约 1.5–2h）
| 编号 | 内容 | 交付 |
|---|---|---|
| N1 | `VaporNotificationListenerService` 增加 `key` / `ongoing` 与 `dismiss(keys)` | 服务可清除通知，常驻跳过 |
| N2 | `dismiss_notifications` 工具 + `filterDismissTargets` 纯函数 + 单测 | `PersonalTools.kt`、`DeviceLogic.kt`、`AndroidToolsLogicTest.kt` |
| N3 | `ToolPresentation` / 权限中心文案 / 审批摘要 | 中文名「清除通知」、关键词、`all` 摘要 |
| N4 | `clear-notifications` 内置技能（无障碍兜底） | `BuiltinSkills.kt` |

### Phase 2：机制（约 3–4h）
| 编号 | 内容 | 交付 |
|---|---|---|
| G1 | 提示词加「先查 → 先组合 → 再求助 → 最后才说不会」规则 | `VaporPrompts.kt` + 提示词单测（若有） |
| G2 | `docs/CAPABILITY_MATRIX.md` + 一致性单测（每个注册工具都被归类） | 文档 + 单测 |
| G3 | 缺口记录：`tool_search` 空命中 + 工具失败分类落库 | `ToolRegistry` / `AgentLoop` / 存储层 + 单测 |
| G4 | 编排页「能力缺口」列表 | 展示 query 摘要、原因、次数、最近时间 |

### Phase 3：按缺口榜迭代（每项 1–2h）
| 编号 | 内容 |
|---|---|
| C1 | `media_control`（暂停 / 继续 / 上一首 / 下一首 / 当前媒体），复用通知监听权限 |
| C2 | 日历修改 / 删除；联系人新增（高危，审批加严） |
| C3 | 更多配方：关闹钟、系统设置引导类 |

验证：`:vapor-android:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:assembleDebug`；真机按 §3.1 验收清单过一遍。是否装机按当次指令执行。

---

## 5. 验收标准

- 说「清空通知栏」「把聊天应用通知清掉」「清掉带验证码的通知」都能直接完成并回报条数；没有可清的通知时如实说明当前条数。
- Agent 面对没有直接工具的需求，会先 `tool_search`，再尝试组合或帮用户打开界面，而不是第一句就是「没有接口」。
- 编排页能看到最近哪些需求因为没有工具没做成，按次数排序。
- `CAPABILITY_MATRIX.md` 与注册工具一一对应，🔴 项都写了原因与替代方案。

## 6. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 误清重要通知（验证码、银行） | 用户损失 | 默认必须带范围；`all=true` 审批弹窗显示条数；常驻通知一律跳过并说明 |
| 各 ROM 通知监听被回收 / 断连 | 清除失败 | 复用现有「服务已开启但尚未连接」文案 + 技能里的无障碍兜底 |
| 无障碍「清除」按钮文案不一致 | UI 兜底不稳定 | `read_screen` 先读再点，候选词「清除 / 全部清除 / 清空」；找不到就交回用户 |
| 缺口遥测泄露隐私 | 隐私 | 只存 query 摘要、原因、次数、时间，纯本地，不上传 |
| 提示词变长 | 质量下降 | 只加一段规则，配方放技能按需加载 |