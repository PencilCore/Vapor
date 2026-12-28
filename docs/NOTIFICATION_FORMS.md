# 通知形态清单

本文盘点仓库内所有提示 / 提醒 / 通知形态，并约定同一类提示只走同一种形态表达。
分组：错误、轻提示、需用户处理、进度 / 状态。界面样式一律复用现有主题 token，不另造主题体系。

## 一、分类与规范形态

| 类别 | 含义 | 规范形态 | 入口 / 组件 |
|---|---|---|---|
| 错误 | 本轮请求失败、运行中断、输出异常等需要用户知情的问题 | 对话流持久化行：`ChatNoticeRow`；当前视图内可随手关闭的错误：`VaporInlineNotice`（Error 语气）；需要明确确认的阻断错误：`VaporPromptDialog`（Error 语气） | `chat/ChatNoticeRow.kt`、`ui/components/VaporInlineNotice.kt`、`VaporPrompt.kt` |
| 轻提示 | 一次性动作反馈（复制 / 导出 / 导入 / 删除 / 分享等），无后续操作 | 系统 `Toast`（短 / 长时长按文案取舍） | 调用方 `Toast.makeText(...)` |
| 需用户处理 | 模型挂起等待用户回答 / 确认 / 放行 | 前台面板 / 弹层：`AskQuestionPanel`、`ApprovalDialog`、`PrivacyBypassDialog`、`VaporConfirmDialog`；其他会话挂起请求的跨会话提醒条：`AskQuestionNoticeHost`；App 在后台或停在其他页面时由系统通知兜底 | `AskQuestionPanel.kt`、`ChatScreen.kt`、`ui/components/VaporOverlay.kt`、`chat/AskQuestionNotice.kt`、`chat/RunNotice.kt` |
| 进度 / 状态 | 任务运行中、排队中、上下文状态、悬浮服务状态等持续信息 | 对话流 / 输入区状态条：`ChatQueueStrip`、`BrowserAgentBanner`、悬浮球与任务面板；系统常驻前台服务通知 | `chat/ChatQueueStrip.kt`、`workspace/WorkspaceScreen.kt`、`overlay/`、`chat/RunNotice.kt` |

### 归一规则

1. 同一类提示不得并存两套样式：错误只走 `ChatNoticeRow` / `VaporInlineNotice` / `VaporPromptDialog` 三选一，不再为同类场景另写独立横幅；轻提示只走 `Toast`；需要用户决策的挂起请求只走面板 / 确认弹层，不写成自动消失的轻提示。
2. 跨会话的挂起请求（其他会话的 ask_question、工具确认、临时去敏申请）在前台通过应用内提醒条 / 面板可见；系统通知只是 App 不在前台时的兜底，不能只靠系统通知。
3. 新增提示先按上表归类，再选对应规范组件；样式颜色只取 `VaporColors` 现有 token，不新建主题符号。
4. 设置开关统一登记在 `docs/settings-fields.md`；本次应用内提醒条无独立设置项（跟随现有通知开关与应用内界面）。

## 二、系统通知（NotificationManager）

| 渠道 / 通知 | 类别 | 触发场景 | 组件 / 文件位置 |
|---|---|---|---|
| `vapor_agent_run` 常驻通知 | 进度 | Agent 轮次运行中的前台服务常驻通知（系统要求，不受通知开关影响） | `chat/RunNotice.kt` `RunNotice.create`；`chat/AgentRunService.kt` |
| `vapor_agent_done` 任务完成通知 | 状态 | 后台任务结束 / 失败后提醒，点击回到对应会话；受「任务完成提醒」开关控制 | `chat/RunNotice.kt` `RunNotice.notifyFinished`；`ChatViewModel.kt` 收尾处调用 |
| `vapor_permission_request` 权限请求通知 | 需用户处理 | App 在后台或停在其他页面时，ask_question / 工具确认 / 临时去敏申请挂起；点击回到对应会话；受「权限请求提醒」开关控制 | `chat/RunNotice.kt` `RunNotice.notifyPermissionRequest`；`ChatViewModel.kt` `syncPermissionNotification` |
| 外部 MCP 确认通知 | 需用户处理 | 外部 MCP 命中敏感页面请求确认，60 秒超时自动拒绝；应用内确认框照常，系统通知为兜底 | `mcp/McpApprovalBroker.kt` |
| `vapor_mcp_server` 常驻通知 | 进度 | 外部 MCP Server 运行期间的前台保活通知（端口 / 局域网范围 / 停止按钮） | `mcp/McpServerService.kt` |
| `vapor_reminders` 定时提醒 | 需用户处理（到点提醒） | 闹钟到点发提醒通知，点击拉起 App | `vapor-android/.../ReminderReceiver.kt`；调度见 `vapor-android/.../ReminderScheduler.kt` |
| 语音唤醒常驻通知 | 进度 | 语音唤醒前台服务（microphone 类型）保活通知 | `wake/WakeWordService.kt` |
| `vapor_agent` 模型通知 | 状态 | 模型通过 `post_notification` 工具主动向通知栏发一条标题 + 正文 | `vapor-android/.../ActionsTools.kt` `postNotification` |

## 三、应用内弹层 / 面板（需用户处理）

| 形态 | 触发场景 | 组件 / 文件位置 |
|---|---|---|
| 提问面板（上滑贴输入框） | ask_question 挂起等待用户回答；选项选择 / 跳过 / 自定义答案走主输入框；标明来自哪个后台会话 | `AskQuestionPanel.kt` `AskQuestionPanel`；状态 `AskQuestionDraftState`；调用处 `ChatScreen.kt` |
| 工具审批对话框 | 敏感工具调用挂起等待「允许 / 拒绝」；标明后台会话来源 | `ChatScreen.kt` `ApprovalDialog` |
| 临时去敏确认对话框 | `request_unredacted` 挂起等待同意 / 拒绝，展示申请理由与自动恢复说明 | `ChatScreen.kt` `PrivacyBypassDialog` |
| 统一确认弹层 | 删除 / 清空 / 开关切换等普通二次确认；跨设置页、会话列表、知识库、人格、MCP、虚拟屏、终端等复用 | `ui/components/VaporOverlay.kt` `VaporConfirmDialog` |
| 外部 MCP 敏感页确认框 | 外部 Agent 命中敏感页面，应用内即时确认；与系统通知同属一个挂起请求 | `MainActivity.kt`（`mcp/McpApprovalBroker.kt` 状态驱动） |
| 统一提示弹框（排队） | 错误 / 成功 / 注意 / 自动化经验卡等需要确认的提示；全应用唯一弹框宿主，一次一条其余排队 | `VaporPrompt.kt` `VaporPromptHost` / `VaporPromptDialog`；入口 `ChatViewModel.showPrompt` / `showErrorPrompt` |
| 跨会话提问提醒条 | 其他会话挂起的 ask_question，前台可见；条目带会话名 + 问题要点，点击整条切到对应会话作答；已在面板展示的首条不重复出现 | `chat/AskQuestionNotice.kt` `AskQuestionNoticeHost`；数据 `PendingAskNotice`；调用处 `ChatScreen.kt` `composerNotices` |

## 四、应用内提示条 / 行（错误、轻状态、进度）

| 形态 | 类别 | 触发场景 | 组件 / 文件位置 |
|---|---|---|---|
| 内联提示条 | 错误 / 注意 / 轻提示 / 成功 | 输入区上方可随手关闭的即时提示；错误条（`viewModel.error`）、语音反馈条、临时去敏状态条都复用该组件，按语气着色 | `ui/components/VaporInlineNotice.kt` `VaporInlineNotice`；语音条 `voice/VoiceUi.kt` `VoiceFeedbackBanner`；去敏条 `ChatScreen.kt` `PrivacyBypassBanner`；错误条 `ChatScreen.kt` `composerNotices` |
| 对话流系统通知行 | 错误 / 中断 / 进度 | 消息流内持久化的运行通知：重试、失败、中断、停止、截断、空结果、输出异常；可展开错误详情、继续 / 重试 / 复制 | `chat/ChatNoticeRow.kt`；模型 `chat/ChatNotices.kt` `ChatNotice` / `NoticeKind` |
| 排队消息条 | 进度 | 输入框上方展示排队中 / 插话中 / 待发送消息，可撤回、立即插话、移除 | `chat/ChatQueueStrip.kt` `ChatQueueStrip` |
| 浏览器智能体状态条 | 进度 | 内置浏览器被 AI 驱动时，标签条下方展开「智能体正在使用此页面」与当前动作 | `workspace/WorkspaceScreen.kt` `BrowserAgentBanner` |
| 经验卡建议卡 | 轻提示（建议） | 助手正文末尾内联建议提炼经验卡，可确认提炼或暂不提炼 | `chat/ExperienceSuggestionCard.kt`；状态 `ChatViewModel.experienceSuggestion` |
| 新开会话建议 | 轻提示（建议） | 上下文 / 缓存 / 轮次等命中阈值时，输入区给出新开会话建议 | `NewChatSuggestion.kt`；`ChatViewModel.newChatSuggestion` |
| 悬浮球 / 任务面板 | 进度 / 状态 | 跨应用悬浮球与展开面板：运行阶段、思考、步骤、暂停 / 停止 / 插话；学习录制胶囊、触摸反馈、唤醒 Logo 等独立悬浮层 | `overlay/ForegroundBallOverlay.kt`、`overlay/OverlayTaskPanel.kt`、`overlay/LearnCapsuleOverlay.kt`、`overlay/ForegroundTouchFeedback.kt`、`overlay/FloatingVaporLogo.kt` |
| 语音输入悬浮层 | 进度 | 语音录音 / 转写 / 纠错期间的全屏悬浮层 | `voice/VoiceUi.kt`；调用处 `ChatScreen.kt` `VoiceListeningOverlay` |

## 五、轻提示（系统 Toast）

仅限一次性动作反馈，不承担错误展示或决策引导。

| 场景 | 文件位置 |
|---|---|
| 复制成功 / 无应用可打开链接 | `chat/ChatClipboard.kt` |
| 会话导出成功 / 失败、复制文本成功 / 过长失败 | `home/HomeScreen.kt` |
| 角色卡读取失败 / 格式不识别 / 导入成功 / 人设保存成功 | `PersonaSettingsScreen.kt` |
| 虚拟屏移交 / 重启 / 文字输入 / 删除成功或失败 | `home/VirtualScreenPage.kt`、`home/VirtualScreenSlots.kt`、`home/VirtualScreenMainUse.kt`、`home/VirtualTakeoverActivity.kt` |
| Linux 文件分享 / 删除 / 操作结果 | `workspace/LinuxFilesUi.kt` |
| 备份恢复提示 | `DataRecovery.kt` |
| 调试：虚拟屏打开 / 失败 | `app/src/debug/.../DisplayOverlayDebugActivity.kt` |

## 六、徽标（状态标记，非通知）

徽标只做静态状态标注，不承担提醒职责；需要提醒时归入上面的提示条 / 面板。

| 徽标 | 场景 | 文件位置 |
|---|---|---|
| 会话标签徽标 | 会话列表标签 / 多余标签数量 | `home/HomeScreen.kt` `ConversationTagBadge` |
| 品牌图标徽标 | 模型 / 提供商品牌图标回退 | `ModelControls.kt` `ModelBrandBadge`、`ProviderScreens.kt` |
| 权限状态徽标 | 权限中心条目状态（未解锁 / 待授权） | `PermissionCenterScreen.kt` `PermissionStatusBadge` |
| 知识库状态徽标 | 知识库条目状态 | `KnowledgeWorkspaceUi.kt` `KnowledgeStatusBadge` |
| 外部 MCP 徽标 | 虚拟屏槽位标注外部 MCP 来源 | `home/VirtualScreenSlots.kt` `ExternalMcpBadge` |
| 设置入口图标徽标 | 设置行前导图标 | `ModelControls.kt` `SettingsIconBadge` 等 |

## 七、输入框占位与无障碍文案

占位文字（placeholder）不属于通知，仅标注输入用途：

- 主输入框占位：`ChatScreen.kt` `composerPlaceholder`（空输入时同时挂到 `contentDescription` 供无障碍读取）。
- 通用输入框占位：`GlassUi.kt` `placeholder` 参数。
- 知识库 / 自动化搜索等表单占位：`KnowledgeScreens.kt`、`AutomationScreen.kt` 等字段 `placeholder` 参数。

## 八、已知偏差（后续对齐）

- `BrowserAgentBanner` 已改用 `VaporColors.Success` 语义色，不再写死明暗色值。
- 个别 Toast 仍承载失败结果（如移交失败、重启失败、导出 / 删除失败等），按规范失败类提示应迁移到内联提示条；本次保留现状，不做跨模块重构。
- `doc_extract` / `ocr` / `file_info` 的失败反馈沿用内联结果文案，不弹系统 Toast。
