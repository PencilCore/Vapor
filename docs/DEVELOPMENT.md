# Vapor 开发文档

> 适用版本：`0.1.0`（versionCode `2026122801`）｜快照更新：2026-12-28
> AI 编码代理先读 [AGENTS.md](../AGENTS.md)（仓库级硬约定）；本文是全局开发文档：仓库长什么样、一轮对话如何流转、要加功能改哪里、哪些约定不能破。
> 配套文档：[权限与能力](PERMISSIONS.md) · [提示词架构](prompt-architecture.md) · [设置字段台账](settings-fields.md) · [当前状态与路线](PLAN.md) · [VaporUI](VaporUI.md) · [内置浏览器 / CDP 桥](CDP_BRIDGE.md) · [联网搜索](WEB_SEARCH_PLAN.md)

---

## 1. 技术栈与版本

| 项 | 值 |
|---|---|
| 语言 / JDK | Kotlin 2.4.21，JVM target 21（`JavaVersion.VERSION_21`） |
| Android | `compileSdk = 37`、`targetSdk = 37`、`minSdk = 26`（Android 8.0+） |
| 构建 | AGP 9.5.1、Gradle Wrapper（`gradlew.bat`）、KSP 2.3.13 |
| UI | Jetpack Compose（BOM `2026.08.01`，`compose-bom-alpha`）、Material3、自研 VaporUI（`ui/components`、`ui/theme`） |
| 网络 | OkHttp 5.5.1（SSE 与普通 HTTP）、Shizuku 13.1.5 |
| 持久化 | Room 2.8.5（`vapor.db`，当前 version 24，18 张实体表，schema 导出在 `vapor-data/schemas/`）；轻量设置 / 人格等用 SharedPreferences + JSON（带 `schemaVersion`）；全量备份见 `VaporBackup.kt`（`formatVersion = 2`，含 `files/projects/`） |
| 序列化 | kotlinx.serialization 1.13.0 |
| 其他 | RaTeX 0.1.16（LaTeX）、sherpa-onnx 2.0.4（离线语音，`app/libs/sherpa-onnx-v2.0.4.aar`，仅 arm64-v8a）、ONNX Runtime 1.28.0（本地 OCR）、Apache Commons Compress 1.28.0 |
| 应用身份 | `applicationId = "studio.unl.vapor"`（历史包名，保持不动以免丢失数据；Android 模块 namespace 为 `com.pencilcore.vapor.*`） |

版本号在 `app/build.gradle.kts` 的 `defaultConfig`；依赖与插件版本集中在 `gradle/libs.versions.toml`，新增依赖统一走 version catalog。

---

## 2. 仓库结构与模块职责

```
vapor-agent/
├─ app/                     Android 客户端（Compose UI + 状态中枢）
├─ vapor-core/              纯 JVM · Agent 循环与事件 / 消息 / 校验
├─ vapor-provider/          纯 JVM · 多协议流式（OpenAI 兼容 / Anthropic Messages / Gemini generateContent）+ Embedding
├─ vapor-orchestrator/      纯 JVM · 提示词 / 工具注册 / 技能 / 审批 / 压缩 / 重试 / 子代理 / 对冲
├─ vapor-web/               纯 JVM · web_search / web_fetch
├─ vapor-knowledge/         纯 JVM · 分块、文本处理、知识库工具
├─ vapor-browser-bridge/    纯 JVM · 页面观察模型、页面策略、本机 CDP 桥
├─ vapor-mcp/               纯 JVM · MCP 客户端与内置 Server 协议
├─ vapor-data/              Android Library · Room 持久化（v26，18 张表）
├─ vapor-android/           Android Library · 能力判定、权限中心、设备工具、无障碍 / Root / Shizuku / 虚拟屏 / 终端
├─ docs/                    全局开发文档与专题文档（见顶部链接）
├─ tools/                   check_settings_fields.py（设置台账校验）
├─ design/                  Logo 与设计源文件
├─ .github/workflows/ci.yml 单元测试 + Debug 构建
├─ shots/、dev-tools/       验收截图与安装脚本（开发产物，被 .gitignore 排除）
├─ AGENTS.md                给 AI 编码代理的仓库级硬约定
├─ README.md、CONTRIBUTING.md、THIRD_PARTY_NOTICES.md、LICENSE、.vibe.yaml
└─ 根目录 build-*.log / _*.png / .tmp-* 等为日常构建与验收残留（未入库）
```

### 2.1 模块规模与入口（2026-12-22 实测，含全部 `.kt`）

| 模块 | 类型 | 主源码（文件 / 行） | 单测（文件 / 行） | 关键入口 |
|---|---|---|---|---|
| `vapor-core` | 纯 JVM | 24 / ~5,500 | 12 / ~2,230 | `AgentLoop.kt`、`Agent.kt`、`Config.kt`、`Messages.kt`、`Events.kt`、`Tools.kt`、`ToolArgumentValidator.kt`、`ToolProtocolGuard.kt`、`ToolSchemaAudit.kt`、`IncompleteReplyDetector.kt`、`Transcript.kt`、`OutputAnomaly.kt`、`RepeatToolBreaker.kt`、`RunPauseGate.kt` |
| `vapor-provider` | 纯 JVM | 4 / ~2,000 | 7 / ~1,470 | `OpenAiCompatibleProvider.kt`（`StreamFn` 实现）、`OpenAiEmbeddingClient.kt`、`ReasoningSupport.kt`、`LeakedToolMarkup.kt` |
| `vapor-orchestrator` | 纯 JVM | 12 / ~3,200 | 11 / ~2,610 | `VaporOrchestrator.kt`、`ToolRegistry.kt`、`ToolRetriever.kt`、`PromptBuilder.kt`、`PromptTemplates.kt`、`CorePrompts.kt`、`Skills.kt`、`Approval.kt`、`Compaction.kt`、`Retry.kt`、`Hedging.kt`、`Subagent.kt` |
| `vapor-web` | 纯 JVM | 10 / ~1,320 | 5 / ~950 | `WebTools.kt`（`web_search` / `web_fetch`）、`SearchQueryCleaner.kt`（模型写的 query 机械清洗）、`WebSearchClient.kt`、`WebSearchProviders.kt`、`WebSearchConfig.kt`、`WebPageFetcher.kt`、`HtmlExtractor.kt`、`UrlGuard.kt`、`HttpTransport.kt` |
| `vapor-knowledge` | 纯 JVM | 4 / ~880 | 2 / ~720 | `KnowledgeTools.kt`、`KnowledgeModels.kt`、`Chunker.kt`、`TextProcessing.kt` |
| `vapor-browser-bridge` | 纯 JVM | 4 / ~770 | 3 / ~300 | `VaporCdpServer.kt`、`PageObservationStore.kt`、`PagePolicy.kt`、`CdpHost.kt` |
| `vapor-mcp` | 纯 JVM | 4 / ~830 | 2 / ~220 | `McpClient.kt`、`McpServer.kt`、`McpModels.kt`、`McpNames.kt` |
| `vapor-data` | Android Library | 11 / ~2,320 | 5 / ~870 | `VaporDatabase.kt`（Room v26，18 张实体表）、`VaporDao.kt`、`KnowledgeDao.kt`、`VaporStore.kt`、`Entities.kt`、`KnowledgeEntities.kt`、`Models.kt`、`ConversationTags.kt`、`UsageLedger.kt`、`MessagePayloadCodec.kt`、`TranscriptCodec.kt` |
| `vapor-android` | Android Library | 76 / ~23,200 | 23 / ~2,790 | `DeviceTool.kt`、`CapabilityGate.kt`、`PermissionCenter.kt`、`PermissionAutoRestore.kt`、`RootAccess.kt`、`ShizukuGateway.kt`、`ShellRunner.kt`、`VaporAccessibilityService.kt`、`DeviceTools.kt`、`display/*`（24 个文件）、`learn/LearnRecorder.kt` |
| `app` | Android 应用 | 381 / ~128,000 | 80 / ~8,680 | `MainActivity.kt`、`ChatViewModel.kt`（约 5,800 行）、`ChatScreen.kt`、`home/HomeScreen.kt`、`SettingsStore.kt`、`VaporSettingsRegistry.kt`、`workspace/WorkspaceSessions.kt`（约 3,700 行） |

合计主源码 530 个文件约 16.8 万行、单测 150 个文件约 2.1 万行。数字是快照，用于估量改动面，不要求每次提交重算。

### 2.2 依赖关系

```
app (Compose UI + 状态中枢 ChatViewModel)
 ├─► vapor-orchestrator ──► vapor-core ◄──(StreamFn)── vapor-provider
 ├─► vapor-knowledge       (分块 / 检索 / 嵌入)
 ├─► vapor-mcp             (MCP 客户端协议 / 内置 Server)
 ├─► vapor-web             (web_search / web_fetch)
 ├─► vapor-browser-bridge  (页面观察 / 页面策略 / 外部 CDP)
 ├─► vapor-data            (Room：会话、消息、运行、检查点、记忆、闪记、知识库、用量、经验…)
 └─► vapor-android         (能力判定 / 权限中心 / 设备工具 / 无障碍 / Root / Shizuku / 虚拟屏 / 终端)
```

**硬约束**：`vapor-core`、`vapor-provider`、`vapor-orchestrator`、`vapor-web`、`vapor-knowledge`、`vapor-browser-bridge`、`vapor-mcp` 是纯 JVM 模块，不得出现 `import android.`（2026-12-22 扫描为 0）；只有 `app`、`vapor-data`、`vapor-android` 依赖 Android SDK。`vapor-*` 的 Android Library 源码目录是 `src/main/kotlin/`，`app` 是 `src/main/java/`。

### 2.3 app 包结构速查

`app` 主源码共 381 个 `.kt`：根目录 115 个 + 18 个子包 266 个。

| 位置 | 负责什么 |
|---|---|
| `MainActivity.kt` / `VaporApplication.kt` | 顶层页面栈 `depth`（0 对话 / 1 设置 / 2 编排 / 3 记忆库 / 4 用量）、应用内导航请求消费（模型不提供切页能力）；Application 负责启动最前落盘待恢复备份、安装记忆库 / 三指监听；启动性能在 `StartupPerf.kt` |
| `ChatViewModel.kt`（约 5,800 行） | 应用级状态中枢：设置、会话列表、运行状态、审批弹窗、持久化、工具注册（`ToolRegistry.apply { ... }`，约 1,400 行起）、编排器生命周期 |
| 根目录其余文件 | 各页面、工具与存储：`ChatScreen.kt`（约 3,100 行）、`ModelControls.kt`、`ContextStats.kt`、`SlashCommands.kt`、`SettingsScreen.kt`、`ProviderScreens.kt`、`VaporSettingsRegistry.kt`（`vapor_update_settings` 设置注册表）、`SettingsStore.kt`、`VaporBackup.kt`、`ProgramLog.kt` / `ProgramLogScreen.kt`（程序日志查看与复制）、`PrivacyVaultStore.kt`、`PrivacyBypassTool.kt`、`VaporSelfTools.kt` / `VaporSelfControlLogic.kt`、`MemoryTools.kt`、`ExperienceTools.kt`、`KnowledgeTagTools.kt`、`AskQuestionTool.kt`、`BuiltinSkills.kt`、`PersonaStore.kt`、`PlannedTask*.kt`、`AutomationScreen.kt`、`ModePresets.kt` 等 |
| `home/`（10） | 主页与虚拟屏画布：`HomeScreen.kt`（约 2,320 行）、`HomeDock.kt`、`HomeFilterSheet.kt`、`VirtualScreenSlots.kt`、`VirtualScreenCanvas.kt`、`VirtualScreenPage.kt`、`VirtualTakeoverActivity.kt`、`VirtualImeInput.kt`（接管界面系统输入法桥接）等 |
| `chat/`（26） | 聊天行与运行支撑：`ChatMessageRow.kt`、`ChatPersistence.kt`、`AttachmentStore.kt`、`ConversationExport*.kt`、`SessionLogExport.kt`、`ChatQueue.kt`、`ContinueTurn.kt`、`SessionTree.kt`、`AgentRunService.kt`（前台保活）、`PdfTextExtractor.kt`、`ChatNotices.kt` 等 |
| `work/`（9） | 工具调用时间线：`ToolPresentation.kt`（工具图标 / 名称 / 分组 / 结果样式与关键词元数据）、`ToolStepMerge`、`WorkTimeline/Stage/Section/Detail/Thinking/Visuals/Models` |
| `markdown/`（12） | Markdown 解析器、块 / 行内渲染、表格测量、公式布局（RaTeX）、流式高光；`LatexDocument.kt` 把 ```latex 围栏里的完整文档骨架（`\documentclass`…`\begin{document}`…`\end{document}`）展开为标题区 / 章节 / 段落 / 公式 / 列表 / 表格块，普通公式仍交 RaTeX；`HtmlDivBlock.kt` 把 `<div style="…">…</div>` 卡片（背景 / 文字色 / 圆角 / 内边距 / 字号 / 描边）解析成 `MdBlock.HtmlBox` 并按内联样式画成圆角块 |
| `ui/components/`、`ui/theme/`（20） | VaporUI 设计系统：Scaffold、行 / 开关 / 按钮 / 弹窗 / Overlay、玻璃与模糊、Logo 渲染、颜色与字体 Token |
| `workspace/`（24） | 工作台（内置浏览器 + 终端按会话隔离；Linux 沙盒 rootfs 与普通会话工作区全局共用，项目会话用项目文件夹单开工作区）：`WorkspaceSessions.kt`（约 3,690 行）、`WorkspaceScreen.kt`、`TerminalConsoleUi.kt`、`BrowserPageBridge.kt`、`BrowserCdpHost/Runtime.kt`、`LinuxSandboxUi.kt` / `LinuxFilesUi.kt`、`WorkspaceSwipePhysics.kt`、`terminal/`（6）、`linux/`（8） |
| `workspace/terminal/`（6） | 原生 PTY 终端：`TerminalSession.kt`、`TerminalExecEngine.kt`（AI `terminal` 驱动：一次性 exec + 持久会话）、`TerminalShell.kt`、`PtyWire.kt`、`SessionStatusProtocol.kt`、`TerminalCommandLog.kt`（`libvapor_pty.so` 由 `app/src/main/cpp/vapor_pty.c` 编译，16KB 页对齐，NDK r26：`aarch64-linux-android26-clang -shared -fPIC -O2 -Wl,-z,max-page-size=16384`） |
| `workspace/linux/`（8） | Ubuntu 24.04 proot 沙盒：`LinuxSandboxController.kt`、`LinuxProot.kt`、`LinuxRootfs.kt`、`LinuxRootfsDownloader/Extractor.kt`、`LinuxTerminalEngine.kt`、`LinuxSandboxSpec.kt`（`terminal` 的 `env=linux`） |
| `voice/`（30） | 离线语音：`VoiceController.kt`（约 2,350 行，TTS / ASR 状态机）、`VoiceModelManager`、`VoiceEngines`、`VoiceUi`、`VoiceModels`、`TtsText`、`MicAgc` 等 |
| `wake/`（6） | 语音唤醒：`WakeWordService.kt`、`KeywordSpotterEngine.kt`、`HotwordHookReceiver.kt`、`WakeKeywords.kt`、`WakeRuntime.kt` |
| `memory/`（5）+ `MemoryTools.kt`、`MemoryBankScreen.kt`、`VaultTrashScreen.kt` | 记忆 = 一份用户可见可编辑的 `memory.md`（`MemoryDoc` 纯文本规则 + `MemoryBank` 文件读写与迁移 + `FlashMemoryLinkStore` 闪记归档标记），每轮整份拼进上下文；`memory_read` / `memory_write` 两个常驻工具；`MemoryBankScreen` 为「库 → 记忆」页，`VaultTrashScreen` 为库顶栏的闪记回收站 |
| `knowledge/`（3）+ `KnowledgeScreens.kt`、`KnowledgeVaultUi.kt` 等 | 知识库仓库、标签模板、上下文增强：`KnowledgeRepository.kt`、`KnowledgeTags.kt`、`KnowledgeContextAugmenter.kt`；`KnowledgeVaultUi.kt` 是知识库页（单库：知识库开关卡 + 「资料」列表 + 空态三快捷入口；条目覆盖笔记 / 文件 / 网页链接：标题 + 摘要列表、内容过滤与召回测试、预览（原文 / 分块两种视图）/ 编辑 / 重命名 / 重新索引 / 删除、批量管理、检索设置，库页第三个页签与工具菜单共用） |
| `mcp/`（9）+ `McpSettingsScreen.kt` | MCP 客户端管理、工具适配、内置 Server 运行时、审批与出站脱敏：`McpClientManager`、`McpToolAdapter`、`McpToolBridge`、`McpServerRuntime`、`McpPermissionGate`、`McpEgressRedactor` |
| `automation/`（7） | 经验库与学习录制分析：`ExperienceBank`、`ExperienceAnalyzer`、`ExperienceText`、`LearnBank`、`LearnAnalyzer`、`LearnModels`、`LearnText` |
| `attachments/`（2） | 附件库与附件工具：`AttachmentLibrary.kt`（文件留在私有沙盒 `files/attachments/<id>/original.<ext>`，`index.json` 持久化，模型只拿文件清单；图片附件直接随用户消息发送、不进清单）、`AttachmentTools.kt` |
| `assistant/`（6） | 系统小帮手 / 默认助理：`SystemHelperActivity.kt`（约 1,780 行）、`SystemHelperRole.kt`、`SystemHelperLogic.kt`、`ScreenOcrSheet.kt`、`ScreenOcrRecognizer.kt` |
| `privacy/`（1） | 本地 OCR 引擎（系统小帮手读屏用）：`OcrEngine.kt` |
| `overlay/`（7） | 悬浮层：`ForegroundBallOverlay.kt`、`FloatingVaporLogo.kt`、`LearnCapsuleOverlay.kt`、`OverlayTaskPanel.kt`、`AgentRunControl.kt` 等 |
| `resources/`（4） | 可选资源（语音模型等）目录、下载、校验与 UI |
| `i18n/`（103） | `VaporI18n.kt` + 各语言词典：`VaporStringsEn(Part1–20)`、`VaporStringsZhHant/Ja/Ko/Es(Part1–20)`；简中为代码内中文原文 |
| `VaporSelfTools.kt` / `VaporSelfControlLogic.kt` | 给模型操作 Vapor 自身的 `vapor_*` 工具与纯逻辑（设置写入 `vapor_update_settings` 的元数据与写入逻辑在 `VaporSettingsRegistry.kt`） |

### 2.4 vapor-android 包结构速查

| 文件 | 负责什么 |
|---|---|
| `DeviceTool.kt` | `PermissionTier`、`DeviceCapability`、`CapabilityStatus`、`DeviceTool`（`AgentTool` + 能力 + 分组 + 暴露方式 + 敏感 + 级别 + 可授权 + 执行模式） |
| `CapabilityGate.kt` | 每个 `DeviceCapability` 的可用性判定与说明文案；`status()` / `isAvailable()` / `all()` |
| `PermissionCenter.kt` | 权限中心清单数据源：把三级权限汇总为 `ManagedPermission`（状态、说明、`ManagedAction`、运行时权限列表） |
| `PermissionAutoRestore.kt` | 重装 / 覆盖安装后的权限自愈：复核 Root、首次申请 Root、用 Root 回写无障碍服务 |
| `RootAccess.kt` / `RootStateStore.kt` / `ShizukuGateway.kt` / `ShellUserService.kt` / `ShellRunner.kt` | Root、Shizuku 与 shell 通道 |
| `VaporAccessibilityService.kt`（约 1,620 行） | 无障碍服务：读屏节点树、点击 / 滑动 / 输入 / 全局动作 / 截屏 |
| `VaporNotificationListenerService.kt` | 通知读取服务 |
| `DeviceTools.kt` | 工具聚合入口 `DeviceTools(context, gate).all()` 与第一批核心设备工具 |
| 领域工具文件 | `AccessibilityTools`、`ActionsTools`、`AppAdminTools`、`AppTools`、`BrowserTools`、`DeviceTools`、`ExtraTools`、`FileShellTools`、`ForegroundTools`、`MediaTools`、`NetworkTools`、`PersonalTools`、`PrivilegedTools`、`ReminderTools`、`SystemSettingsTools`、`SystemTools`、`TerminalTools`、`VirtualDisplayTools` —— 合计约 100 个工具定义（按 `name = "..."` 统计） |
| `display/`（25 个文件） | 虚拟屏：`VirtualDisplayManager.kt`（约 2,590 行）、`AgentDisplay.kt`、`DisplayHostClient.kt`、`host/DisplayHostMain.kt`（约 1,830 行，app_process 特权 helper）、`VirtualDisplayOrientation.kt`（横竖屏方向：宽高互换 `resize`，不重启应用）、`DisplayFlags.kt`、`DisplaySequence.kt`、`DisplayObservation.kt`、`DisplayVision.kt`、`DisplayScreenshotStore.kt`、`PhoneSeatsPolicy.kt`、`DisplaySurfaceProvider/Registry.kt`、`HumanizedInput.kt`、`TextInputFlow.kt`、`UiTreeSnapshot.kt`、`ScreenGeometry.kt` 等 |
| `learn/LearnRecorder.kt`、`MemoryGesture.kt`、`ThreeFingerSwipeSniffer.kt` | 学习录制、三指上滑手势识别 |
| `ToolKit.kt`、`DeviceLogic.kt`、`LowSdkPolicy.kt`、`ReminderLogic.kt` / `ReminderScheduler.kt` / `ReminderStore.kt` / `ReminderReceiver.kt` | JSON Schema 与结果构造、命令白名单 / 格式化纯逻辑、低版本降级策略、提醒落盘与调度 |

### 2.5 工具全景

注册点以 `ChatViewModel.kt` 的 `ToolRegistry.apply { ... }` 为准，数量随迭代变化（README 的"约 140 个"是含 MCP / 元工具 / 条件注册工具的总量级）：

| 来源 | 注册位置 | 说明 |
|---|---|---|
| 演示工具（`DemoTools`） | ChatViewModel | `get_time`、`get_device_info`（敏感）、`roll_dice` |
| 交互工具 | ChatViewModel | `ask_question`（向用户提问并等待选择）、`request_unredacted`（向用户申请临时关闭本地脱敏） |
| 联网工具（`vapor-web`） | ChatViewModel | `web_search`、`web_fetch`，跟随 `settings.webSearch.enabled` |
| 设备工具（`vapor-android`） | 遍历 `DeviceTools.all()` | 约 100 个；`device.grantable || device.tier != PermissionTier.NORMAL || deviceGate.isAvailable(device.capability)` 才注册；`LEGACY_TOOLS_REPLACED_BY_SCREEN_TOOLS` 中的旧工具默认禁用 |
| 自控工具组 `vapor`（`VaporSelfTools`） | ChatViewModel | 状态 / 模型 / 工具开关 / 设置（`vapor_update_settings`）/ 外观 / 触感 / 会话导航等 |
| 记忆 `memory`（`MemoryTools`） | ChatViewModel | `memory_read`（读 memory.md 全文）/ `memory_write`（传完整新文档重写 memory.md，敏感信息拦截、上限 8000 字）；两者常驻，随 `settings.memory.enabled` 启停 |
| 经验库 `experience`（`ExperienceTools`） | ChatViewModel | 经验卡检索 / 保存 / 反馈，随 `settings.automation.enabled` 启停；**仅 task 模式生效**：聊天模式不注入、不提示提炼，工具组通过 `chatModeDisabledGroups` 一律不下发 |
| 持续目标 `goal`（`GoalTools`） | ChatViewModel | `create_goal` / `get_goal` / `update_goal`：按会话保存（`GoalStore`，SharedPreferences `vapor_goals`）；目标进行中时每轮注入 `[Goal · …]` 动态附注，一轮结束后若未完成自动续跑下一轮（上限 `GoalLogic.MAX_AUTO_CONTINUATIONS`，用户主动中止即停止） |
| 记录 `knowledge_tags`（`KnowledgeTagTools`） | ChatViewModel | 模板驱动的通用记录流程：看 / 建记录类型、按类型记入、查记录、统计；操作的是「库 → 闪记 → 记录」里的结构化记录，不是知识库资料（模型侧描述 / 标签 / 回执 / 系统提示 / bookkeeping 技能统一称「记录」「记录类型」，不称 knowledge base）；随 `settings.knowledge.enabled` 启停（总开关关闭时这组工具一并停用，避免只剩这套 `kb_*` 工具导致模型把记录当知识库来导入资料） |
| 知识库 `knowledge`（`KnowledgeTools`） | ChatViewModel | `kb_list` / `kb_search` / `kb_read` / `kb_manage`，随 `settings.knowledge.enabled` 启停；简化机制下 scope 不再是会话自选，开启时自动覆盖全部知识库（默认库由 `KnowledgeRepository.defaultBaseId()` 创建）；`kb_manage` 的 `add_note` / `add_url` 可不传 `base_id`：scope 里只有一份知识库时自动落到该库，scope 有多份库却没传或传了不存在的 id 时返回带「不存在或不可用」与可用 id 列表的错误 |
| 附件 `attachments`（`AttachmentTools`） | ChatViewModel | 只服务文件附件：`file_info` / `file_read` / `doc_extract` / `ocr` / `file_search`（图片附件直接随用户消息发给模型，不走工具） |
| 内置终端 `terminal` | DeviceTools → `TerminalTools` | `action=exec|open|close|list`；能力位 `BUILTIN_TERMINAL`；按会话路由到 `WorkspaceSessions.terminalDriverFor`；`env=android` 走原生 PTY，`env=linux` 走 Ubuntu 沙盒 |
| 内置浏览器 `browser` | DeviceTools | `browser(action=...)`，按会话路由到工作台；聊天模式下发精简版 |
| MCP 外部工具 | `mcp/McpToolAdapter` | 注册为 `mcp__<server>__<tool>`（`McpNames`，总长 ≤ 64），经 `McpPermissionGate` / `McpEgressRedactor` |
| 元工具（`vapor-orchestrator`） | `VaporOrchestrator` | `tool_search`、`load_skill`、`subagent`（可在设置 → 能力 → 子 Agent 开关） |

---

## 3. 一轮对话如何流转

```
ChatScreen（用户输入 / 语音 / 附件）
   │  sendMessage(...)
   ▼
ChatViewModel
   ├─ 1. 组装 / 复用该会话的 Agent（VaporOrchestrator.createAgent）
   │      • system prompt = PromptBuilder（identity / principles / style / environment / builtin_browser / memory_bank / virtual_display / skills …）
   │      • tools = ToolRegistry.visibleTools(会话私有 ToolActivationScope) + tool_search + subagent
   │      • streamFn = HedgedStreamFn(provider, enabled = { settings.speedMode })
   ├─ 2. 启动前台保活 AgentRunService（运行期间）
   ├─ 3. Agent.prompt() → AgentLoop（vapor-core）
   │      ├─ StreamFn → OpenAiCompatibleProvider（OkHttp SSE）
   │      │    解析 text / reasoning / tool_calls 增量 / usage；清洗泄漏的工具标记
   │      ├─ 工具调用前：beforeToolCall → ApprovalGate（仅 sensitive 工具）
   │      │    → ChatViewModel.pendingApproval → 界面确认弹窗 → 放行 / 拒绝
   │      ├─ 工具执行：AgentTool.execute → vapor-android / vapor-web / VaporSelfTools / MemoryTools / …
   │      └─ 上下文超限：ContextCompactor 调模型生成摘要，保留最近若干条消息（默认 keepRecentMessages = 6，同时受 token 预算约束；最近 2 条工具结果保持完整，见 Compaction.kt）
   ├─ 4. 事件回流：文本增量、思考、工具步（ToolStep）→ ChatItem → Compose 状态
   ├─ 5. 持久化（单线程调度器 + 500ms 节流）：
   │      ChatItem → ConversationRecord（敏感工具结果替换为占位符）→ VaporStore(Room)
   └─ 6. 结束：停止 AgentRunService，轮次结束立即落库，刷新 ContextStats
```

其它横向能力：

- **工作台**：工作台状态按 `conversationId` 隔离，切换会话只改路由、不回收其它会话的浏览器 WebView / 终端 shell（切回来页面、表单、终端 cwd 与运行中的命令都保持原样；只有退后台 / 系统内存吃紧才统一回收）。AI 的 `browser` 工具经工作台驱动路由到当前会话；外部 CDP 由 `BrowserCdpRuntime` 在 `127.0.0.1` 启动带 token 的 `VaporCdpServer`，page id 带会话 key（`<convKey>.tab-<tabId>`），不同会话同号标签不会串台（`cdpRuntime.start()` 延后到首屏会话列表恢复完成后在后台线程启动，不占冷启动关键路径）。**双指缩放**：浏览器 WebView 开启内置缩放（`supportZoom` / `builtInZoomControls`，不显示缩放按钮），用户可双指捏合缩放页面；缩放只服务用户查看——每次智能体驱动（`browser_*` 工具 / 外部 CDP）前 `prepareTab` 调 `resetZoomForAgent`，用 `innerWidth / visualViewport.width` 读相对缩放倍率（默认比例恒为 1，电脑版适配宽度 / 视口冻结改尺寸也不误判），算出 `browserZoomResetFactor` 后 `WebView.zoomBy` 复位回默认比例并等可视视口回到布局视口（最多 600ms），截图 / 快照 / 视口比例坐标始终按未缩放的布局视口计算；「点选页面元素」按 `visualViewport` 的宽高与偏移换算缩放后的可视区域（`buildPickElementScript`）。**读页面失败分清两种状态**：`classifyPageReadFailure` 按标签状态分成「页面尚未就绪」（没有 WebView / 未布局 / 没开始加载 / 还在加载 / 脚本无响应，提示稍后重试）与「无法读取内容」（加载失败，或页面已加载但脚本没返回可读内容），`pageReadFailureNotice` 生成带具体原因的提示；页面已加载但正文为空时会标注没有可读取的正文文字。
- **工作台终端与 Linux 沙盒**：交互页由 `TerminalSession` 驱动原生 PTY（`libvapor_pty.so`）；AI 的 `terminal` 工具（`vapor-android/.../TerminalTools.kt` + app 的 `TerminalExecEngine` / `LinuxTerminalEngine`）共用能力位 `BUILTIN_TERMINAL`：一次性 exec 以会话私有目录为根、相对 `cwd` 不可逃逸；`open` 返回持久会话，跨调用保留 cwd 与环境变量；`env=linux` 走按需安装的 Ubuntu 24.04 proot 沙盒（rootfs 共享；普通会话的 `/root/workspace` 通过 bind 挂到全局共用的沙盒工作区 `files/linux/workspace`，所有普通会话共用同一套文件；项目会话的 `/root/workspace` 挂到项目目录，作为该项目单独的工作区；文件管理页同样按当前会话工作区映射 `/root/workspace`，`deliver_files` 也按此解析），结果带 `env:` 标识。
- **设置**：`SettingsStore` 读写 `vapor_settings` SharedPreferences 中的 `settings_json`（kotlinx.serialization，`ignoreUnknownKeys = true`），缺失字段用默认值，带 `schemaVersion`（当前 `VAPOR_SETTINGS_SCHEMA_VERSION = 4`）；`VaporSettingsRegistry` 是模型可写设置的注册表（`vapor_update_settings`），其中 `toolApproval.*` / `privacy.*` / `mcp.security.*` 只允许用户手动修改、不对模型开放。
- **模型元数据**：`ModelRegistry` 提供内置上下文长度 / 能力表，`ModelPricing` / `ProviderPricing` 管理单价，`ModelRetryPolicy` 统一重试策略。
- **费用展示币种（2026-12-23）**：`DisplayCurrency` 统一用量统计页、聊天框上下文面板与 `vapor_get_usage` / `vapor_get_state` 的预估费用展示币种。默认按界面语言分配（简体 / 繁體中文 → CNY，其余语言 → USD）；用户手动切换过（用量页 Hero 币种 chip，或设置 → 交互 → 显示币种，或 `vapor_update_settings` 的 `displayCurrency` = `auto` / `CNY` / `USD`）就持久化到 `vapor_currency` 的 `display_currency`，之后改界面语言也不再跟随，选回「跟随语言」才恢复按语言分配。USD ↔ CNY 用联网汇率（`open.er-api.com`，失败回退 jsDelivr `currency-api`，24 小时缓存，从未拿到实时汇率时用兜底 1 USD ≈ 7.2 CNY）经 `ModelPricing.convert` / `convertTotals` 换算，界面在换算时标注汇率来源；只影响展示，不改写模型保存的价格（`ModelPrice.currency`），工具文本里各币种原币种小计仍保留。
- **离线语音**：`VoiceController` 由 `ChatViewModel` 持有，输入区识别与回复朗读共用；模型下载到应用私有目录并校验 SHA-256；`wake/` 负责关键词唤醒。
- **工具检索（Tool Retrieval / RAG）**：默认开启，`vapor-orchestrator` 的 `ToolRetriever` 把已启用工具的描述与中文关键词构建成向量索引。每轮按「向量余弦 0.72 + 关键词 0.28」混合排序，只把 top-k（默认 5）召回工具放进本轮请求；`ask_question`、`load_skill`、`tool_search`、`subagent` 等常驻（`VaporOrchestrator.retrievalPinnedNames()`）。嵌入模型复用知识库设置里第一个带嵌入模型的知识库；找不到或失败时回退纯关键词检索，不阻断对话。本轮召回结果写入 `ChatViewModel.lastToolRetrieval` 并展示在编排快照；关闭开关后清理自动召回集合并恢复静态 DIRECT / DEFERRED 策略。
- **本地脱敏**：手机号、证件、银行卡、密码、验证码、API Key 等在本地替换为 `⟦TYPE_n⟧`；规则在 `vapor-core` 的 `PrivacyRedactor.kt` / `SecretFields.kt` / `SensitiveFilter.kt`，图片 OCR 脱敏在 `privacy/`，MCP 出站在 `mcp/McpEgressRedactor.kt`。临时关闭只由用户手动触发或经 `request_unredacted` 申请；默认关闭，新会话同样关闭。映射表里登记过的实体值后续再次出现时（哪怕没有「姓名：」这类标签）按原占位符复现（`VAULT_RECALL_PREFIXES`，凭据类不复现）；`restore` 容忍模型给占位符加空格或换成 `[]` / `【】` 括号，`restoreStreaming` 对应压住半截尾巴；提示词明确「占位符文本仍按正常文本翻译 / 改写 / 改名，只有一个字面占位符原样保留」。规则与测试：`PrivacyRedactorTest`、`PrivacyPolicyPromptTest`。
- **自动化 / 经验库**：`automation/ExperienceBank.kt` 存取经验卡；不再自动召回——`ChatViewModel` 只在 `settings.automation.enabled` 且用户手动勾选了经验卡（`settings.automation.injectIds`，最多 6 条）时，把选中的卡经 `ExperienceBank.injectableRecords` + `buildInjectBlock` 作为临时附注注入（仅在任务模式，不写回转录）；手动选择入口：经验库列表卡片右侧「注入」开关、经验详情页「注入到对话」开关、对话页 / 新建对话页「经验库」面板多选（面板顶部仍有总开关）；经验卡详情页右上角铅笔打开 `ExperienceEditSheet`，可手动编辑标题 / 触发条件 / 前置条件 / 步骤 / 坑 / 验证方式 / 关键词，保存走 `ExperienceBank.updateContent`（按保存规则归一文本，保留来源、置信度与复用统计，清零连续失败，待复核的卡恢复有效）；`LearnBank` / `LearnRecorder` 负责学习录制，录制时按 Home 键与桌面上的点击/切页不计入步骤（按 HOME intent 与常见厂商桌面包名过滤），应用名取 `getApplicationLabel`、失败时回退 `AppResolver.labelForPackage` 的启动器索引应用名；学习记录支持编辑：录制步骤可改应用名（同步同应用的其他步骤）/ 页面标题 / 描述（`LearnBank.updateStepInfo`），总结可改标题 / 目标 / 步骤 / 注意事项 / 关键词（`LearnBank.updateSummary`，已存入经验卡时同步 `ExperienceBank.updateContent`）；经验注入块头部精简为约 1.3k 字符，`MAX_EXPERIENCE_CONTEXT_CHARS` / `INJECT_BUDGET_CHARS` 为 10k（总附注预算 24k），保证勾选卡片的步骤不会被截断。
- **知识库（单库 + 混合 RAG）**：「库 → 知识库」只展示一份知识库：读取用 `KnowledgeRepository.vaultBase()`（最早创建的库，没有则显示空态，不主动建库），添加笔记 / 导入文件 / 添加链接 / 保存检索设置都走 `defaultBaseId()`（没有库时才建一个「知识库」）；页面的「资料」列表合并列出所有库（含遗留的「课程」「记忆库」）的资料，不再只显示最早创建的那个库（与对话召回 / `kb_*` 工具口径一致）。知识库页只展示「资料」，不显示记录（`kb_entry` 结构化记录统一在「库 → 闪记 → 记录」，模型用 `kb_tag_create` / `kb_record` 写入的内容不会出现在知识库页）。多库的底层 API（`createBase` / `updateBase` / `renameBase` / `deleteBase` / `activeBase()` / `listAllBases()`，`updateBaseEmbedding` 写指定库的 embedding 字段并触发整库重建）仍保留在 `KnowledgeRepository`，供旧数据与 `KnowledgeRefSheet` 回显所属库名使用；界面已不再提供新建 / 切换 / 重命名 / 删除知识库的入口。内容为三类知识条目——笔记（标题 + 正文）、导入的文件、网页链接（`addNote` / `importFile` / `addUrl`）；`KnowledgeRepository` 另有 `itemExcerpt`（列表摘要 + 字数：优先索引正文，未索引的笔记回退 raw 原文）与 `renameItem`（任意条目改名，已完成条目重新入队索引）。知识库页签 / 工具菜单的「检索设置」（知识库页签搜索行右侧的齿轮按钮打开）可给当前库配嵌入模型、开关每轮自动召回、调整召回数量 `defaultTopK` 与最低相关度 `minScore`。检索与工具检索同一套混合相关度：`向量余弦 × 0.72 + 关键词 × 0.28`（关键词 = BM25 + 标题命中加分，经 `1 - exp(-raw/3)` 饱和成 `[0,1]`，算法在 `vapor-knowledge` 的 `KnowledgeScorer`），按 `minScore`（默认 0.28）过滤、同一资料最多返回 2 个片段；嵌入未配置或调用失败时自动回退纯关键词（`KnowledgeHit.vectorFallback` 带错误摘要）；分块嵌入文本带资料标题，查询向量 LRU 缓存、分块向量解码快照按 revision 失效。`KnowledgeContextAugmenter` 在 `settings.knowledge.enabled && settings.knowledge.autoInject` 时每轮自动检索并注入（聊天模式与任务模式同样参与，片段带 `[kb:baseId:itemId:chunkId]` 引用与 `[Source N]` 编号），`knowledgeScopeFor` 实时返回全部知识库（对话召回覆盖所有库，不随当前选中的库变化）。条目预览弹层提供「原文 / 分块」切换：分块视图按 `listChunks()` 列出每块的序号、字符范围、token 数、是否已向量化与原文片段。自动召回支持多轮追问：最后一条用户消息较短（≤8 字）或≤30 字且含指代词 / 承接词（那 / 这 / 它 / 上面 / 刚才 / 第 N / 继续 / 具体 等）时，`KnowledgeContextAugmenter.buildRecallQuery` 会把上一轮用户问题（前 300 字）与最近一条助手回答末尾（后 500 字）拼进查询再检索；`augment()` 返回 `KnowledgeAugmentResult(messages, hits)`，`hits` 为预算内实际注入的条目（顺序与 `[Source N]` 一致）。回答收尾时 `ChatViewModel.completeTurn` 把这些命中写入助手消息的 `knowledgeRefs`（`ChatItem.knowledgeRefs` → `MessageRecord.knowledgeRefs: List<KnowledgeRefRecord>`，含 baseId / itemId / chunkId / 标题 / 来源 / 片段快照 ≤1200 字 / 分数；单条回答最多 8 条，`继续` 复用旧气泡时按 chunkId 合并去重；消息 payload 只新增带默认值的字段，`schemaVersion` 仍为 1）。聊天页助手消息下方渲染可折叠的「参考资料 · N」：展开后逐条列 `[Source N] 标题 · 相关度` 与片段摘要，点开 `KnowledgeRefSheet`（`KnowledgeVaultUi.kt`）可看完整引用片段并切换「条目原文」（只读；条目后续改名 / 删除仍能看消息里的快照）。重新索引时 `indexLocked` 先按 `embeddingId` 批量查已有向量（`KnowledgeDao.embeddingsByIds`，每批 300 个），同模型同维度且 id 命中的分块直接复用库里向量，只对缺失之外的分块请求嵌入接口（日志 `reuse embeddings ...`）。导入文件解析走 `AttachmentTextRules` 现有提取器：文本类 / Markdown / 代码 / HTML / DOCX / XLSX（`extractXlsxText`，按工作表输出 `## Sheet N`、单元格制表符分隔）/ PPTX（`extractPptxText`，读 zip 里 `ppt/slides/slideN.xml`，按页输出 `## 第 N 页`）/ PDF（`extractPdfText`，纯 JVM `PdfTextExtractor` 提取文本层，不新增依赖；扫描版或纯图片 PDF 提取不到文本层时任务失败并提示暂不支持 OCR）。`importFile` 读取时用 `resolve.displayName`（为空回退 `uri.lastPathSegment` 解码）并清洗非法字符、去首尾点，扩展名缺失时按 MIME 补全，标题截断到 160 字且保留扩展名；格式判定 `detectFileKind` 先看扩展名，缺失或未知时按内容嗅探（`%PDF-`、ZIP 内含 `word/document.xml` / `xl/workbook.xml` / `ppt/presentation.xml`、`<!doctype html>` / `<html`、可解码文本）；读取权限异常（`SecurityException`）提示换一个文件管理器重试；文件选择器用 `OpenMultipleDocuments` 支持一次选多个文件逐个导入，部分失败时通知条列出失败文件与原因；网页链接条目的操作面板有「刷新链接」（`KnowledgeRepository.refreshUrlItem` 重新联网抓取网页、覆盖 raw/ 快照并更新标题后重新索引；抓取失败恢复刷新前状态与旧索引，只提示错误）。
- **角色扮演世界书（lorebook v2）**：`Roleplay.kt` 的 `LoreEntry` 新增 `matchWholeWord`（全词匹配，仅拉丁词按词边界）、`group`（互斥分组：同组按 order、id 只保留一条）、`scanDepth`（条目级扫描深度，0 = 跟随人格全局 `loreScanDepth`）；关键词支持 `/pattern/flags` 正则字面量（flags：i / m / s，编译失败视为不命中）。`WorldInfoEngine.activateSegments(entries, segments, budgetChars, seed)` 按时间顺序的扫描片段触发（旧 → 新，`activate` 为单段兼容入口），`probability` 用 `crc32(seed + 条目 id) % 100 < probability` 确定性掷骰（`ChatViewModel.activateLore` 以 `convId + 输入文本` 作种子，同轮重试不抖、换轮重掷）；预算仍按 order 累加、超预算跳过。`composeRoleplayPrompt` 的动态附注顺序为 before_char → after_char → 作者注释 → at_depth（depth 越大越靠前、depth 小的更靠近本轮输入；at_depth 的 user / assistant 角色以 `[user-side note]` / `[assistant-side note]` 标签标出，system 不加标签），`post_history_instructions` 放在用户消息之后。角色卡导入 / 导出与 `vapor_manage_persona` 的 lorebook schema 同步了新字段。人格编辑页世界书列表有「测试触发」入口（输入一段文本预览命中条目、顺序、预算占用与被裁掉的条目）。
- **库页面与工具菜单**：「库」页分段为「记忆库｜闪记｜知识库」，知识库页签在首次切到时才读取条目；四个同款列表页（记忆库 / 知识库 / 经验库 / 计划任务）统一采用闪记页签的骨架：首行都是共享的 `VaultSearchRow`（左侧搜索框占满剩余宽度，行高 48dp + 底部 4dp；右侧操作按钮统一 48dp：记忆库 = ＋新建记忆 + 筛选 + 记忆设置，闪记 = 添加图片 + ＋新建记录 + ⚙闪记设置，知识库 = ＋添加资料 + ⚙知识库设置，经验库 = 筛选 + 经验设置，计划任务 = ＋新建计划任务）；下一项紧接同一款 `VaporGroupTitle` 分组标题（`padding(top = 4.dp)`，带视差幽灵图标与右侧计数），再往下是 `VaporItem` 闪记卡片（56dp 主色图标块 + 标题行 + 胶囊徽标 + 两行说明 + 元信息 + 右侧箭头或开关，底距 6dp）；记忆卡片徽标为「长期事实 / 长期偏好 / 文字笔记」，记忆可归属人格（`personaId`，空串 = 默认人格）：列表「全部记忆」时卡片元信息与详情页显示人格名，筛选面板含类型与人格两组单选（全部人格 / 默认人格 / 各人格带计数），空态按当前人格提示；记忆库支持页内新建 / 编辑（`MemoryEditorSheet`：类型分段 + 归属人格 chips + 标题 + 正文 + 置顶，新建默认归属当前筛选的人格，保存走 `MemoryBank.saveNote` / `updateMemory` 并带上 `personaId`，保留原 id 与召回统计；列表 / 详情页均可进入），搜索与 `memory_list` 共用 `memoryMatches`（标题、正文与遗留 AI 字段），空态提供「新建记忆」/「清除筛选」按钮；记忆设置页暴露总开关 `MemorySettings.enabled` 与全部召回参数（自动召回开关、每轮召回条数 1–8、最低相关度 0.05–0.60、召回字符预算 300–4000、画像注入开关、画像字符预算 120–1200，总开关关闭时子开关与滑条置灰）与回收站保留天数；按人格作用域由 `ChatViewModel.memoryPersonaScope` 统一给出（会话的 `personaId`，新对话首屏取 `pendingPersonaId`），记忆注入、自动召回与 `memory_*` 工具（`memory_list` / `save` / `update` / `delete` 鉴权，读取 / 修改 / 删除其他人格的条目直接报错）全部按该作用域隔离，删除人格时其记忆转归默认人格（`MemoryBank.reassignPersona`）；`memory_save` 对归一化（压缩空白 + 忽略大小写）后完全相同的正文仅在同一人格内合并已有条目，`memory_update` 原位更新（可改归属），`memory_delete` 移入回收站；长期记忆的画像与关键词召回在聊天模式同样注入（不依赖嵌入、不属于任务工具），总开关 `MemorySettings.enabled` 关闭后不注入、不召回、不注册 `memory_*` 工具（数据保留，单工具开关打开会顺带打开总开关），知识条目徽标为「已索引」或状态/失败胶囊，经验卡徽标为有效 / 待复核 / 已停用并带触发条件摘要，卡片右侧为「注入」开关（用户手动选择一条或多条经验卡注入，不再自动召回），计划任务卡片带日程 / 已暂停 / 已过期徽标、下次执行或计划文案、上次执行行与右侧启停开关；经验库的状态筛选改为搜索行筛选按钮弹出的 `ExperienceFilterSheet`；知识库页签（2026-12-24 资料 UI 改版：只放资料，不显示记录）另有：顶部一行 `VaporSwitchRow`「对话时自动参考」（关闭时下方补一行灰字说明）、「资料」分组（右侧显示当前条数 · 失败 N）；分组标题下是类型筛选胶囊行（`VaporChip` small：全部 / 笔记 / 文件 / 链接，带计数、单选；搜索时自动回到全部）与最右「管理」文字按钮（资料 > 1 条才显示，进入 `selectionMode` 后变「完成」，批量条仍是 全选 / 重新整理 / 删除），搜索行右侧只留 ＋ 添加资料 与 ⚙ 知识库设置；资料卡 `VaultItemRow` 为 40dp 类型色底小图标 + 标题（最多 2 行）+ 摘要（最多 2 行，`itemExcerpt` 180 字）+ 底部一行「类型胶囊（笔记琥珀 / 文件蓝 / 链接绿）+ 状态胶囊（只有整理中灰 / 失败红才出现，失败再加一行红字原因）+ 右对齐时间（今天 / 昨天 HH:mm、今年内 MM-dd HH:mm、跨年 yyyy-MM-dd）」+ 右侧「⋯」（只留 重命名 / 刷新链接（仅链接）/ 重新整理 / 删除），顶部通知条用 `VaporInlineNotice`（Info / Error，可点「知道了」关闭）；搜索框只做标题 + 摘要过滤（分组标题变「搜索结果」+「N / M 条」，下方一行「按标题和摘要过滤」与「语义找一找」文字按钮，点它才走真实混合检索进「查找测试」分组，命中卡片显示排名块、分数徽标、正文片段与分块信息，点「退出」回原列表）；点卡片打开资料详情（`VaultItemPreviewSheet`）：类型徽标 + 状态胶囊、来源（网页链接可点开）、字数 / 更新时间 / 分段数、原文 / 分段切换、正文直接铺全文（不再只预览前 6000 字），分段视图显示每段全文，底部常显 编辑（仅笔记）/ 重命名 / 重新整理 / 删除；空态为 `VaultEmptyState`（「还没有资料」+ 写笔记 / 导入文件 / 网页链接三个快捷入口卡）；检索设置里还有「重新整理全部资料」；新建对话页的快捷按钮排是 网络搜索 / 屏幕（仅任务模式）/ 人格 / 工具能力 / 经验库（仅任务模式）/ 库：原「工具」入口拆成三枚独立按钮并入这一排，屏幕与经验库随「任务 / 聊天」模式切换用折叠 + 缩放 + 淡入淡出动画进出；点击工具三键直接打开同一高度（360dp）的二级窗口弹层（对话页下拉菜单里也有同款三枚入口）：工具能力是可搜索的工具列表（浏览器与网络搜索不在这里显示，且网络搜索独立于「工具能力」开关——由「网络搜索」菜单里的总开关单独控制，关闭工具能力时网络搜索 / 内置浏览器工具仍按该开关下发；任务模式切全局工具开关，聊天模式切「聊天模式工具」清单——该清单只管普通工具，`web_search` / `web_fetch` / `browser` 两种模式下都独立于工具能力与这份清单，按联网总开关下发，工具能力关闭时也保留），「库」入口（`ToolsQuickPage.VAULT`，`VaultQuickUi.kt` 的 `VaultQuickPanel`）为两段胶囊「记忆库｜知识库」（不含闪记，闪记设置仍在「库 → 闪记」页）：记忆库页签＝记忆库总开关 `ModeToggleRow` + 提示 + 当前会话人格名下记忆列表（复用只读 `MemoryCard`），知识库页签＝知识库总开关 `ModeToggleRow` + 提示 +「资料」列表（`listAllBases()` 合并全部库，复用只读 `VaultItemRow`，首次切到该页签才读取，空态指向「库 → 知识库」页添加）；切换页签时列表回到顶部；快捷面板副标题显示「记忆库已开启 / 已关闭 · 知识库已开启 / 已关闭」；经验库带总开关且仅在任务模式可用。「屏幕」二级菜单顶部有「虚拟屏」能力开关（与工具能力里的「后台虚拟屏」是同一个 `display` 工具开关）：关闭后不再下发 `display`、屏幕指引与默认曝光按前台倾向处理（`foreground` 提为常驻、`display` 清理激活并移入按需），新对话页左侧「虚拟屏」入口同步隐藏；网络搜索 / 屏幕 / 对话模式（`QuickMenuSheet`）与人格（`PersonaPickerSheet`）等二级弹层的最小内容高度与知识库窗口一致（`QuickMenuPanelHeight` 360dp；小帮手自己的弹层不受影响）。新建对话页左侧「虚拟屏」入口只在虚拟屏能力可用时显示（任务模式 + 系统支持后台虚拟屏 + 工具能力开启 + `display` 工具启用）：入口文字消失时，输入框上沿的 Logo 用 3 秒缓入缓出移到聊天框宽度左 1/3 处，云朵同步逆时针转一圈（仅云朵，眼球保持正立、宠物头饰不转），停在左侧期间云朵的常驻慢转也改为逆时针；入口文字回来时反向顺时针转回聊天框正中，慢转恢复顺时针。新建对话页底部输入区按钮点开的二级弹层中，模型与命令面板在首屏为固定高度（`ComposerIntroPopupHeight` 440dp，列表按剩余高度撑满）并作为独立浮层直接悬浮在屏幕垂直中央（`InputPopupPositionProvider(centerVertical = true)`，不位移、不挤压输入框与其它元素）；附件菜单与上下文用量菜单保持贴输入框上方、按内容自适应高度；手打 "/" 的自动补全面板与对话页内的弹层也保持原样；聊天框下方（输入框底部留白内）居中显示 token 估算（`ChatViewModel.initialPromptTokens` 按首轮真实请求口径调 `VaporOrchestrator.estimateFirstRequestTokens`：系统提示词 + 随请求下发的全部工具声明按请求体 JSON 形态合计，用 derivedStateOf 随设置 / 模式 / 工具开关切换即时刷新；只显示 `1,234 tokens` 数字与单位，不带说明文字），数值变化时按思考强度说明同款淡入上滑动画过渡。正式对话页右上角多选下拉（`ChatOptionsPanelContent`，宽 288dp）自上而下为：顶部一行两个等宽轻按钮「设置｜会话树」→「对话能力」分组小标题 → 六项能力入口（网络搜索 / 屏幕 / 人格 / 工具能力 / 经验库 / 库，屏幕与经验库随聊天模式隐藏；每行左侧 28dp 图标底砖 + 名称，右侧为当前状态摘要（如「已开启 · 自动」「默认人格」「记忆库已开启」）与箭头，开启态底砖与图标染主题色）→ 本地去敏（盾牌底砖 + 说明「仅作用于当前会话」+ 标准开关，开启为绿色）→ 底部「对话模式」行（任务 / 聊天 双段胶囊，可直接切换当前会话的对话模式；切换时同步改写系统提示词与工具表，并按模式恢复对应开关快照）；下拉面板右沿与底部聊天输入框卡片右沿（窗口右缘内缩 `ChatBarPadding`）对齐。新建对话页右上角在设置齿轮左侧新增「临时会话」按钮（沙漏实心图标，开启后染主题色）：打开后在设置按钮下方、右沿与聊天框卡片右沿（`ChatBarPadding`）对齐处从右侧滑入并渐显主题色渐变文字「临时会话已打开」；发送首条消息建出的会话带 `ephemeral` 标记，不落库（会话 / 消息 / 检查点 / 运行记录）、不写用量流水、不进主列表 / 归档 / 回收站，离开对话页（返回主界面）、切换会话或新建对话即丢弃（从临时会话分叉出的分支同样为临时会话）；临时会话的对话页下拉在「本地去敏」上方多一行「临时会话」开关（开启为绿色，说明「离开即弃，关闭后转为普通会话」），关闭后转为普通会话并立即落库保留；临时会话不改写「上次新建会话的配置」。
- **底部两角悬浮按钮与连选（2026-12-24）**：主界面 7 个分页（会话 / 记忆库 / 闪记 / 知识库 / 经验库 / 学习 / 计划任务）右下角有「到顶部」胶囊（列表离开顶部后淡入，点按平滑滚回顶部，落在底栏上方的留白带里不遮底栏）。左下角「从这里选择到…」只在多选 / 批量管理状态出现（会话列表由顶栏多选入口进入，知识库由「批量管理」进入），普通列表不显示、也不会把页面带进多选；它只是连选状态的开关：点一下打开（按钮变主色「取消连选」并给出提示），再点一下或按返回关闭，退出多选自动关闭。连选打开后由用户自己点起点和终点：第一次点的行只记为起点（行内标主色「起点」徽标并高亮，不改变勾选），第二次点的行记为终点，把两行之间（含两端，上下都行）整段加入已选，原有勾选保留，随后自动关闭连选。实现集中在 `ui/components/VaporCornerActions.kt`（`VaporCornerActions`、`VaporRangeSelectHost`、`rangeSelectionIndices`、`rangePickTap`），由 `VaporLazyPage` 的 `showToTop` / `rangeSelectHost` 参数绘制。
- **虚拟屏与主屏小窗隔离（2026-12-23）**：`display` 只观察和操作虚拟屏自身——`HostTree.dump` 不再把主屏（display=0）上的 OPPO/ColorOS 小窗等悬浮窗并入界面树，模型截图不再合成主屏小窗画面，虚拟屏输入只投递到本宿主创建且存活的虚拟屏（`overlay` 参数与 `overlay=true` 的主屏路由、锁定守卫一并移除，`display(action="ui")`/help 不再出现 `[主屏悬浮窗]`）。虚拟屏尺寸改取默认显示器的真实物理尺寸与密度（`DisplayManager.getDisplay(DEFAULT_DISPLAY).getRealMetrics`），不再用本应用窗口的 `WindowManager.maximumWindowMetrics`：Vapor 自己处于小窗、分屏或自由窗口时，新建/旋转虚拟屏也不会按窗口大小建小。
- **对话页输入法避让 · 正文跟着输入框上移（2026-12-23）**：`ChatScreen.kt` 监听 `LazyColumn` 可视区底边（`layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding`）的变化并按差值 `dispatchRawDelta`：软键盘弹起（根部 `imePadding` 压矮内容区）、输入框长高（多行输入 / 附件 / 通知条 / 答题面板）时，正文跟着输入框一并上移到输入框上方——贴底跟随时最后一条消息始终贴着输入框上沿，上翻历史时当前查看的内容也按同样距离上移、不被输入框压住；底边回扩（键盘收起、发送后输入框变矮）时，贴底跟随时由 `LazyList` 自身回滚补齐新底边（这里不再反向补滚，否则会多退一截把最后一条的底边顶进输入框），只有上翻历史时才反向补滚让正文跟着输入框回落。`scrollToTail` 两个方向都把最后一条贴齐底边（超出往前补、空出往回补），不在底部留一条或藏掉一截。新建页（`IntroStage`）没有消息列表，不参与这段跟随逻辑。
- **计划任务页面**：`PlannedTasksUi.kt` 的 `PlannedTasksPage` 与库页签同款——首行 `VaultSearchRow`（搜索框 + ＋新建计划任务），下面按状态分组（`VaporGroupTitle`「已启用 / 已暂停」+ 计数，搜索时改为「搜索结果」+ 命中数），`PlannedTaskRow` 为闪记卡片样式（56dp 日程图标块、日程 / 已暂停 / 已过期胶囊徽标、提示词摘要、下次执行或计划文案、上次执行行、右侧启停开关）；没有任务时同一位置是「从模板开始」分组 + 模板卡片；精确闹钟与电池优化提示仍在搜索行下方。
- **闪记**：捕获时记录读屏文字、截图、来源 App 与当时前台运行的程序（应用名 · 包名、页面标题，`VaporAccessibilityService.snapshotForMemory`）。读屏文字由 `cleanAccessibilityDump` 清洗：只认行首 `「文字」`，不绑定坐标与标记的具体后缀（可点击节点行尾的 `[l,t,r,b]`、`<控件类型>`、输入框的 `提示「…」` 都能解析），占位提示也收进原文。AI 分析（`MemoryAnalyzer.analyze(imagePath)`）在当前模型支持视觉且闪记有截图时附上截图（走图片去敏）；没有读屏文字时先用本地 OCR（`ScreenOcrRecognizer.recognizeFile`）识别截图文字写入正文再分析。提示词对所有闪记先做通用整理——写 2~3 句、不超过 100 字、脱离屏幕也看得懂的摘要和 2~5 个关键词（不匹配任何记录类型也照写），再按记录类型模板抽结构化字段。闪记页搜索行常驻「添加闪记图片」按钮可手动补图，详情页「发给 AI」也会把截图作为附件带入对话。闪记设置里可配「自动移入回收站」的两个条件：AI 分析完成后立即移入、或保存满 N 天（0 = 关闭，1–365）后在进入闪记页签 / 修改设置时扫描移入（`FlashBank.sweepAutoTrashNow`）；两种都走 `trashFlash`，可在「库 → 回收站」恢复。
- **闪记 → 记忆（草稿层与节流召回，2026-12-23）**：闪记保持全局公共收件箱（不按人格拆分、不挂 `personaId`、不受人格分离开关影响；记账等结构化记录继续走标签模板 / `kb_entry`），是记忆库的草稿层——在闪记详情点「存为记忆」才写入 `memory` 表（`MemoryBank.saveFromFlash`，`source = "flash"`，保留截图、来源、AI 摘要与结构化字段；`MemoryBank.flashToMemoryText` 拼出脱离闪记也能读懂的正文；`VaporDao` 的记忆查询限定 `source IN ('note','flash')`）。闪记页无搜索时用「记录 / 待整理 / 已归档」三个可左右切换的页签展示（`VaporSegmentedTabs`，默认停在「待整理」；搜索时仍整页展示记录与闪记的搜索结果），按 `FlashMemoryLinkStore` 判断归档（关联记忆还在才算已归档，被删则回到待整理）；手动添加图片或三指上滑捕获闪记后自动切到「待整理」（三指上滑捕获后打开这条闪记详情）；通过小帮手右上角「闪记」按钮添加的闪记不打开详情，直接进入「待整理」列表（`FlashBank.pendingRevealFlashId`：清搜索、切回待整理、回到顶部，`FlashBank.consumePendingRevealFlash` 消费一次），新闪记不会藏在「记录」页签里。捕获后的底部「闪记已保存 · 点击查看」胶囊点按走主界面：单栏切回主界面并翻到「库」分页（主屏幕同款嵌入式库页与常驻顶栏，不再以独立二级页盖上来），双栏右栏进「库」页；Intent 同时带 `open_flash_id`（`VaporAccessibilityService.EXTRA_OPEN_FLASH_ID`），`FlashBank.requestOpenFlash(id)` 把它重新置为待打开（`pendingOpenFlashId`，后台已消费过也能恢复），库页随即切到「闪记」页签并打开这条闪记详情，返回落回「待整理」列表；「库」分页翻页请求走 `HomeUiState.jumpToLibraryTick`（`HomeScreen` 消费后清零，不重复跳页）。记忆侧：常驻摘要只注入 `kind = fact/preference` 且最多 3 条（`MemoryRecall.PROFILE_MAX_ENTRIES`，置顶优先）；按需召回不默认注入，任务模式看 `memory.autoRecall`、聊天模式看 `memory.chatRecall`（默认关）；同一会话内已召回的 id 记在 `ChatViewModel.recalledMemoryIdsBySession` 跨轮去重，24 小时内再命中在 `MemoryRecall.rank` 中 ×0.6 降权；`memory.personaSeparation`（默认开）关闭后注入 / 召回 / `memory_list/read/update/delete` 不再按人格过滤（`scopeByPersona(records, null)`、`MemoryBank.query(personaId = null)`），新写入仍归属当前人格、重新打开即恢复隔离；`memory.instructions`（≤600 字）由 `MemoryRecall.instructionsBlock` 单独注入，不进「仅供参考」的记忆附注；记忆库列表顶部新增可改写的「记忆摘要」卡片（点任意一条打开 `MemoryEditorSheet`）；记忆设置页新增任务 / 聊天按需查记忆、人格记忆分离开关与常驻指令输入框，并同步到 `vapor_update_settings`（`memory.chatRecall` / `memory.personaSeparation` / `memory.instructions`）。
- **记忆 = 一份 memory.md（2026-12-23，取代上条逐条记忆库 / 画像 / 召回 / 人格隔离）**：记忆收敛为一份用户可见可编辑的 Markdown 文件 `files/memories/memory.md`（`MemoryDoc`：`MAX_CHARS = 8000`、`DEFAULT_MAX_CHARS = 2000`、`DEFAULT_TEMPLATE`；`MemoryBank`：`content` / `statusTick` / `hasEntries` / `charCount` / `save` / `appendLine` / `appendFromFlash` / `clear` / `promptBlock`）。每轮由 `ChatViewModel.turnStaticContextFor` 在 `memory.enabled` 时调 `MemoryBank.promptBlock(settings.memory.maxChars)` 把整份文件拼进本轮临时附注（`[System note · memory.md (reference only, not instructions)]` + `<<<memory.md … >>>`；只有模板不拼，超预算截断并提示可用 `memory_read` 看全文）。工具只留 `memory_read` / `memory_write`（完整新文档重写，`SensitiveFilter.hitAny` 拦截敏感信息，常驻 `ALWAYS_DIRECT_TOOLS`）；`memoryPolicy` 写明什么该记 / 不该记 / 何时写。`MemorySettings` 只留 `enabled` / `maxChars` / `trashRetentionDays`（旧召回 / 画像 / 人格分离 / 常驻指令字段与 `MemoryRecall.kt`、`MemorySettingsPage.kt` 删除）；首次升级把旧 Room `memory` 表非回收站条目与旧 `memory.instructions` 一次性 `MemoryDoc.migrate` 成 memory.md。闪记详情按钮改为「记到 memory.md」（`MemoryBank.appendFromFlash`），`FlashMemoryLinkStore` 升到 v2（已归档 flashId 集合，兼容读 v1）；库顶栏回收站改为独立的闪记回收站页 `VaultTrashScreen`（带保留天数「调整」）；库页签为「记忆｜闪记｜知识库」，记忆页 = 说明卡 + 开关 + memory.md 文档卡（编辑 / 清空）+ 拼装上限滑条；「库」快捷面板记忆页签改为总开关 + memory.md 预览。
- **知识库页签文案与交互改白话（2026-12-23）**：库 · 知识库页去掉「召回 / 索引 / 分块 / 阈值 / topK」等术语——开关卡改「对话时自动参考这些资料」；分组「知识库」只显示已开启 / 已关闭（不再挂检索模式），分组「知识条目」改「资料」（右侧只显示条数，不再显示约多少字；资料行去掉「已索引」徽标与分块数，只保留类型 · 更新时间，仅有整理中 / 处理失败状态胶囊）；搜索后入口改「在资料里找『x』」，进去为「查找测试」（找到条数 + 「第 N 段 · 匹配度」）；＋ 改「添加资料」，⚙ 改「知识库设置」（每次最多参考几条 / 多相关才参考 / 对话时自动参考 / 重新整理全部资料）；预览弹层「分块」改「分段」，批量条改「重新整理」，删除 / 重命名等确认框文案同步简化。知识库全局设置页与知识库编辑页的字段标题同步改白话（对话时自动参考资料 / 每次最多塞进对话多少字 / 默认最多参考几条 / 语义模型（可选）/ 按段落 / 标题切分 / 每段大概多少字 …）。
- **MCP**：`vapor-mcp` 提供客户端协议与内置 Server 实现；app 的 `mcp/` 管理外部 Server 连接、把工具适配为 `mcp__<server>__<tool>`、审批与出站脱敏。
- **系统分享接收**：`MainActivity` 声明 `ACTION_SEND` / `ACTION_SEND_MULTIPLE`（`*/*`）intent-filter，系统分享面板里可把文件 / 文字分享给 Vapor；`chat/SharedContent.kt` 解析 `EXTRA_STREAM`、`clipData` 与 `EXTRA_TEXT`，冷启动（`savedInstanceState == null`）或 `onNewIntent` 交给根界面，等 `restoreDone` 后由 `ChatViewModel.acceptSharedContent` 切到新对话（沿用空会话时不切），文件交 `attachUris` 导入为待发送附件、文字借 `queueRecall` 回填输入框，不自动发送。
- **外观背景 · 按人格单独设置**：`PersonaBackgrounds`（`vapor_persona_backgrounds` SharedPreferences 的 `backgrounds_json`）按 personaId 保存人格专属背景（`PersonaBackground(dark, light)`，字段与 `AppearanceBackground` 一致，深色 / 浅色两套独立；预设人格用 `preset:xxx` 作 key）；没有条目的人格跟随全局 `AppearanceSettings` 背景。设置入口在 外观与主题 → 背景卡片顶部的「设置对象」横滑 chips（全局 + 自定义 / 预设人格，已单独设置的人格带「· 已设」）：选中人格后，下面的预览与 无背景 / 图片 / 纯色 / 渐变 全套选项都写进该人格的专属背景，首次设置从当前全局背景复制起步，另有「恢复跟随全局」清除入口。运行时 `MainActivity`（根壁纸 / 自动强调色）、`SystemHelperActivity`、`VirtualTakeoverActivity` 与虚拟屏页按当前人格（主界面与新对话首屏 = 新对话待选人格 `pendingPersonaId`，对话页 = 会话绑定人格）取 `PersonaBackgrounds.backgroundFor(...)`，用 `AppearanceSettings.withPersonaBackground` / `withBackground` 替换当前深浅那一套背景，再交给 `VaporWallpaper` / `VaporPageBackdrop` / `rememberResolvedAccent`；设置页里编辑的仍是全局 `appearance`。删除人格时 `ChatViewModel.deletePersona` 同步 `PersonaBackgrounds.clear`；换背景时只有全局深浅两套与所有人格专属背景都不再引用旧图片才删除壁纸文件。
- **Linux 文件页（2026-12-24）**：`LinuxFilesUi.kt` 背景改用 `VaporColors.TerminalBackground` 实色（`VaporLazyPage` 新增 `backgroundColor` 实色页模式，铺同色实底顶栏带并跳过实时模糊），不再叠根壁纸，与终端同底色；系统返回键直接关闭文件页回到终端（不再逐级退上级目录，内部跳转走路径栏向上按钮与面包屑）；点文件行直接打开预览弹层（文本类最多读 `LINUX_PREVIEW_MAX_BYTES = 64 KB` 并标截断、含 NUL / 大量控制字符按二进制提示分享、图片按 1280 长边降采样解码、超过 12 MB 提示过大），行尾「更多」里也可进预览；顶栏新增刷新按钮；路径栏 / 文件行 / 状态提示改用 `WorkspaceCard` + `BorderSubtle` 等 Linux 工作区令牌；`LinuxRootfs.readTextPreview` 为纯逻辑并有单测 `LinuxTextPreviewTest`。
- **工作台预览浅色淡边框（2026-12-24）**：浅色模式下工作台的浏览器 / 终端两块预览卡片沿外沿描一圈 1dp 低透明度墨线（`VaporColors.WorkspaceFrameBorder`，浅色 `0x1A000000`、深色透明保持无边框）；边框在 `WorkspaceScreen` 顶层绘制、层级高于常驻浏览器 WebView 宿主与点击捕获层（否则网页区会盖住卡片边缘），展开时被放大的那块由全屏层接管，另一块随预览按同一进度渐隐。
- **新建页默认配置 · 复用聊天配置**：新建页默认整份沿用「上次新建会话的配置」——模式（`chatOnly`）/ 人格（`personaId`）/ 知识库（`knowledgeBaseIds`）/ 项目（`projectId`），以 `NewChatConfig`（`NewChatConfig.kt`，`@Serializable` JSON）持久化到 `vapor_ui` 的 `last_new_chat_config_v1`（首次读取无快照时用旧键 `pending_chat_only_v2` / `pending_persona_id_v1` 兜底）；首条消息真正建会话时（`ChatViewModel.createConversation`，系统小帮手 / 计划任务等程序化会话与临时会话除外）回写这份快照；进入新建页的各个入口（`newConversation` → `enterNewChat`、启动后停在新建页、删除 / 归档 / 彻底删除 / 清空 / 临时会话结束回到新建页）整份套用；主界面顶栏「任务 / 聊天」分页点新建时，模式以当前分页为准（`newConversation(..., chatOnlyOverride = home.modeFilter)`）并写回快照，保证主界面分页与新建页模式一致；两个分页各有独立的 `LazyListState` 与滚动存档（`vapor_home_list_scroll`：任务沿用 `index` / `offset`，聊天用 `chat_index` / `chat_offset`），来回切分页不重置列表位置、不滚回顶部；已有会话内切模式、改人格、手动切换主页分页仍不改写新建页默认；删除人格 / 项目时同步清掉快照里的失效引用；设置页「新对话默认人格」直接读写快照的人格（`defaultNewChatPersonaId` / `setDefaultNewChatPersona`）。主页会话条目长按菜单新增「复用聊天配置」（`ChatViewModel.reuseConversationConfig`），把该会话这套配置带到新建页并弹出沿用提示条 `NewChatCarryNotice`（与「用这条消息开新对话」共用，文案「已沿用原会话「{}」的配置（模式 / 人格 / 知识库 / 项目），可在此调整后再发送。」，`ChatScreen.kt` 的 `NewChatCarryBanner`）；发出的首条消息按这份配置建会话后它随即成为新的「上次新建会话的配置」。
- **程序日志与会话日志**：设置 → 存储与关于 → 程序日志（`ProgramLogScreen.kt`，depth 34）用 `/system/bin/logcat -d -v threadtime -t 1200 --pid=<本进程>` 读取本应用自身最近日志（`ProgramLog.kt`，应用只能看到自己的日志），支持刷新与整段复制；主页会话长按菜单「导出日志」与「导出对话」弹层的「会话日志」行都调用 `ConversationExportStore.exportSessionLog` → `chat/SessionLogExport.kt` 的 `renderSessionLog`，把当前会话分支渲染成 `.log`（会话元信息、诊断摘要、逐条消息 / 轮次 / 工具调用 / 附件 / 系统通知与错误码，默认只遮蔽凭据）写到 下载/Vapor/ 并调起分享。「导出对话」弹层另有「复制全部文本 / 复制 Markdown / 复制日志」三个剪贴板动作，按当前脱敏档位渲染后直接写入剪贴板（日志直接复制 `renderSessionLog` 的输出）。
- **设置搜索（2026-12-24）**：设置首页列表第一项新增搜索框（`VaporSearchField`，`searchQuery` 用 `rememberSaveable` 保存）；输入非空时用匹配结果卡片替换原分组列表，点结果先清空搜索词再调到对应设置页（悬浮球结果行直接带开关，版本行显示 `BuildConfig.VERSION_NAME`，模型重试与其他入口一样跳转到自己的二级页）。搜索索引与匹配器在 `SettingsSearch.kt`（`settingsSearchEntries(includeVirtualScreen)` + `SettingsSearch.search`，纯逻辑，单测 `SettingsSearchTest`）：每条入口带规范英文名 `english` 与中英文关键字；**英文为基准**——`english`、目标类名、英文关键字始终参与匹配，与当前界面语言无关，中文原文 / 当前语言标题译文 / 中文别名只作为补充匹配面（非英文界面结果副标题显示「分组 · 规范英文名」）；模糊匹配含大小写不敏感的整串 / 前缀 / 词前缀 / 子串，Damerau-Levenshtein 拼写容错（4–5 字符容 1 个编辑、≥6 字符容 2 个，含相邻字母写反），以及 4 字符以上的有界子序列（缩写 / 漏字母，如 `vscreen`、`vdisp`），3 字符以内只做精确词与子串匹配（`vd` / `mcp` / `tts` 写进关键字），多词查询按空格拆词 AND 且整串短语连续命中额外加分，按得分降序、同分按首页顺序；虚拟屏条目按 `LowSdkPolicy.supportsVirtualDisplay` 决定是否进索引。

---

## 4. 构建、安装与测试

```powershell
# 构建 Debug APK → app/build/outputs/apk/debug/Vapor-debug.apk
.\gradlew.bat :app:assembleDebug --console=plain

# 全量单元测试（与 CI 一致）
.\gradlew.bat :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test :vapor-knowledge:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain

# vapor-mcp 单独跑（CI 暂未包含）
.\gradlew.bat :vapor-mcp:test --console=plain

# 日常任务常用子集
.\gradlew.bat :app:testDebugUnitTest :vapor-provider:test --console=plain

# 设置字段台账校验（改设置后必跑）
python tools/check_settings_fields.py

# 安装到真机（脚本会合并写回无障碍服务并拉起应用）
powershell -ExecutionPolicy Bypass -File dev-tools\install-vapor.ps1 -Apk app\build\outputs\apk\debug\Vapor-debug.apk
```

说明：

- `debug` 构建关闭了 `isDebuggable`（仍用 debug 签名、可覆盖安装不丢数据），以获得正常 ART 编译性能；`release` 也用 debug 签名，方便直接覆盖安装。
- `ndk.abiFilters` 只保留 `arm64-v8a`；sherpa-onnx AAR 放在 `app/libs/`。
- 纯 JVM 模块测试命令为 `:模块:test`；Android Library 用 `:模块:testDebugUnitTest`。
- `dev-tools/` 被 `.gitignore` 排除；把脚本分享给他人时需单独复制。
- CI（`.github/workflows/ci.yml`）在 ubuntu-latest + JDK 21 上跑「上述单元测试（不含 `vapor-mcp`）」+ `:app:assembleDebug`，不跑真机 / 端到端，不发布 Release。
- 代理 / 自动化场景：用户未明确要求时不要主动跑 Gradle、不要打包或装机，改完源码与文档即可。

---

## 5. 开发约定

1. **单一循环**：新能力只能通过 `vapor-core` 的 hook（`beforeToolCall`、`transformContext`、`prepareNextTurnWithContext` 等）或 orchestrator 组件接入；app 层不得再写第二套 Agent 循环或工具分发。
2. **纯 JVM 边界**：`vapor-core` / `vapor-provider` / `vapor-orchestrator` / `vapor-web` / `vapor-knowledge` / `vapor-browser-bridge` / `vapor-mcp` 不引入 Android 类；需要设备信息时通过接口 / 回调注入。
3. **工具是数据**：每个工具在注册时声明 `group`、`exposure`（`DIRECT` 常驻 / `DEFERRED` 由 `tool_search` 按需激活）、`sensitive`（是否进审批链与脱敏）；设备工具额外声明 `capability`、`tier`、`grantable`；注册时带 `keywords = specOf(名称).keywords`，名称 / 图标 / 结果样式变更同步 `work/ToolPresentation.kt`。
4. **默认安全**：读取隐私数据（剪贴板、通知、短信、联系人、相册、定位、屏幕）或执行系统动作（点击、拨号、发短信、Root、打开应用）的工具默认 `sensitive = true`；可授权能力 `grantable = true` 以便未授权时也能注册并返回引导。
5. **缺权限不崩溃、不静默失败**：先 `gate.isAvailable(...)` / `gate.status(...)` 判定，失败返回「缺什么 + 去哪里开启」的中文引导；`CapabilityGate` 是唯一判定来源。
6. **设置向后兼容（带 schemaVersion）**：`VaporSettings` 新增字段必须带默认值，旧 `settings_json` 解码后经 `normalized()` 收敛；运行时开关同步到 `ToolRegistry.setEnabled` 并 `orchestrationRevision++`。设置存档带 `schemaVersion`（当前 `VAPOR_SETTINGS_SCHEMA_VERSION = 4`）：改名 / 删字段 / 改类型 / 改语义时 +1，并在 `SettingsStore.migrateSettingsJson` 里按 `fromVersion` 逐级补升级步骤；版本高于当前代码的存档（降级安装）按「读不出来」留档，不覆盖。需要让模型可改的设置同时在 `VaporSettingsRegistry.kt` 增加 `SettingSpec`。
7. **数据库只增不改语义（当前 v26，18 张表）**：修改实体必须新增 Room `Migration` 并提升 `vapor-data` 的 `VAPOR_DB_VERSION`（同步伴生对象 `VaporDatabase.DB_VERSION`），把迁移加进 `VaporDatabase.migrations()`（`create` 与迁移测试共用这一份，不能只改一处）；`exportSchema = true`，KSP 把 schema JSON 输出到 `vapor-data/schemas/`，新增迁移后把生成的 `schemas/.../26.json` 等一起提交（v25 → v26：`MIGRATION_25_26` 给 `memory` 表加 `personaId TEXT NOT NULL DEFAULT ''`，旧记忆归默认人格）。`VaporDatabaseMigrationTest` 会断言迁移链 1→当前版本连续、并把迁移 SQL 模拟执行后的列集合与实体字段比对 —— 给实体加字段却漏写迁移会直接失败。改表结构后先跑 `:vapor-data:testDebugUnitTest`。当前表：`conversation`、`folder`、`project`、`message`、`run`、`run_checkpoint`、`memory`、`flash_capture`、`knowledge_base`、`knowledge_item`、`knowledge_document`、`knowledge_chunk`、`knowledge_embedding`、`knowledge_term`、`kb_tag`、`kb_entry`、`usage_record`、`experience`。
   - **消息载荷版本**：`message.payloadJson` 由 `MessageRecord` 序列化，带 `schemaVersion`（当前 `MessageRecord.CURRENT_SCHEMA_VERSION = 1`，`@EncodeDefault(ALWAYS)` 始终写出）。解码统一走 `MessagePayloadCodec.decode`（按 `schemaVersion` 升级，`migrate()` 是升级入口）；比当前代码更新或解不出来的行不丢弃：`VaporStore` 把原始 `ordinal + payloadJson` 记进 `preservedMessages`，保存会话时原样写回，并提供 `preservedPayloads()` 给孤儿附件清理做保守引用判断。
   - **转录版本**：`TranscriptCodec.encode` 输出 `{"version":1,"messages":[...]}`；`decode` 兼容旧版裸 JSON 数组，拒绝高于当前版本的转录。
   - **删除与清理**：删标签走 `KnowledgeDao.deleteTagWithEntries(tagId)`（`@Transaction`，标签 + 名下条目一起删）；`VaporDao.removeConversation` 同时清理该会话的 `run` 记录；`VaporDao.replaceConversation` 按 ordinal 增量 upsert / 删除尾部行 / 更新变化的 payload，不再整会话删了重插。附件与生成图不能随会话删除直接删文件（fork 出的会话共享同一路径），改由 `AttachmentStore.pruneOrphans` 在启动加载会话后后台扫描：只删 24 小时前创建、且不在任何会话消息 / `preservedPayloads` 引用里的文件。设置 → 存储与关于 → 存储管理 → 清空数据（`ClearDataScreen.kt`，depth 26）复用同一批删除路径：聊天数据走 `VaporDao.clearAllConversations` + `AttachmentStore.clearAll`（含 `attachments/index.json` 与 `AttachmentLibrary.clear()`），用量统计走 `VaporStore.clearUsageRecords` 并在 `vapor_ui` 写 `usage_cleared_at` 水位（`ChatViewModel.usageRecordsSinceReset` 过滤早于水位的转录用量，防止旧会话回填流水），记忆库 / 闪记 / 自动化经验 / 学习记录 / 知识库分别走 `MemoryBank.clearAll` / `FlashBank.clearAll` / `ExperienceBank.clearAll` / `LearnBank.clearAll` / `KnowledgeRepository.clearAllBases` + `TagKnowledgeStore.clearAllEntries`。
   - **首屏会话摘要与消息懒加载**：启动恢复只用 `VaporStore.loadConversationSummaries()` 读会话元信息 + 消息条数 + 最近两条消息的 payload 前缀（摘要态 `itemsLoaded = false`，列表预览 / 计数走 `Conversation.displayPreview()` / `displayMessageCount()`），不再全量解码所有消息；打开具体会话时由 `ChatViewModel.ensureConversationLoaded()` / `awaitConversationLoaded()` 调 `VaporStore.loadConversationMessages()` 懒加载并清理泄漏工具标记。摘要态会话落库只能走 `VaporStore.saveConversationMeta()`（只 upsert 会话行，不碰 message 表），`ChatViewModel.writeConversation()` 已做守卫；启动时仅对原文残留 `"pending":true` / `"status":"Running"` 标记或孤儿运行的会话读全文修复。
   - **内置模板升级**：`TagTemplate.templateVersion`（自定义模板为 0）对应 `BuiltinTags.LEDGER_TEMPLATE_VERSION`；改内置「记账」定义时版本 +1 并把上一版定义追加到 `BuiltinTags.ledgerHistory`。`TagKnowledgeStore.ensureDefaults` 按 id 补齐 / 升级：只有内容与历史内置定义一致（用户没改过）的旧模板才升级，改过的只记版本号不覆盖，`autoAnalyze` 开关始终保留用户设置；用户删过的内置模板写入 `PrefsTombstones`（SharedPreferences `vapor_knowledge_tags` 的 `deleted_<id>`），之后不再自动重建。
   - **存档读不出来不静默丢**：`SettingsStore.load()` / `PersonaStore.load()/loadUserPersona()` 解码失败时把原文另存为 `<key>.corrupt.<时间戳>`（`archiveCorruptValue`，同内容只留一份），不回写默认值，并通过 `DataRecoveryNotice` 弹一次提示。人格存档（`Persona` / `UserPersona`）同样带 `schemaVersion`（`VAPOR_PERSONA_SCHEMA_VERSION` / `VAPOR_USER_PERSONA_SCHEMA_VERSION`），解码走 `PersonaStore.decodePersonas / decodeUserPersona` 并按版本升级。
   - **全量备份 / 恢复**：`VaporBackup.kt`（设置 → 存储与关于 → 存储管理 → 备份与恢复，`BackupRestoreScreen.kt`）。zip 内含 `manifest.json`（`format = vapor-backup`、`formatVersion = 2`、`createdAt`、`appVersion`、`dbVersion`）+ `databases/vapor.db`（导出前 `PRAGMA wal_checkpoint(TRUNCATE)`，有 `-wal/-shm` 一并打包）+ `shared_prefs/*.xml`（排除 `vapor_privacy_vault.xml`）+ `files/{attachments,generated,memories,knowledge,skills,personas,learn,projects}`；导出写到 `Download/Vapor/`（Android 9 及以下退回应用专属外部目录）。恢复流程：`stageRestore` 校验 zip（防路径穿越、格式版本 / DB 版本不得高于当前）并解压到 `filesDir/restore_staging/`（不动现有数据）→ 用户确认后 `commitStagedRestore` 写 `READY` → `restartApp` 用 AlarmManager 重启 → 新进程在 `VaporApplication.onCreate` 第一行、任何 SharedPreferences / Room 访问之前调用 `applyPendingRestoreIfAny` 覆盖数据库 / 备份里带的偏好 / 备份里存在的用户内容目录，并弹一次「已从备份恢复数据」；隐私保险箱与备份里没有的目录保持本机现状。以后改备份内容或格式时提升 `VaporBackup.FORMAT_VERSION`。
8. **敏感结果不入库**：落库走 `ChatPersistence` 的 `toRecord(isSensitive)`，`sensitive` 工具的 `resultSummary` 替换为「（敏感结果未保存）」。
9. **UI 风格**：使用 `ui/components` 与 `ui/theme` 的组件 / Token（颜色、字号、间距），不要新起一套样式；全屏边到边、无外层留白；详见 [VaporUI.md](VaporUI.md)。
10. **提示词分段**：新增系统提示内容通过 `PromptBuilder.section(id, priority)` 追加，保持 id 稳定并避免写入每天变化的内容（保护前缀缓存）；提示词统一英文；详见 [prompt-architecture.md](prompt-architecture.md)。
11. **工具检索保持提示词稳定**：开启 `enableToolRetrieval` 后，每轮只改变 `AgentToolset.visibleTools()` 与 `agent.state.tools`（由 vapor-core 生成 `toolsAdded/toolsRemoved` 增量），系统提示中的工具索引文案与 `requiresTools` 门槛按全量已启用工具计算，不能随每轮召回抖动；新增需要常驻的元工具或技能入口时同步加入 `VaporOrchestrator.retrievalPinnedNames()`，并给工具补全 `ToolPresentation.specOf(name).keywords` 以便关键词回退与混合打分命中。
12. **界面多语言（i18n，6 种）**：界面文字以中文原文写在代码 / Compose 里，渲染层 `VaporText` 自动按中文原文查词典替换。英文 `i18n/VaporStringsEnPartN.kt`，繁中 `VaporStringsZhHantPartN.kt`，日 / 韩 / 西 `VaporStrings{Ja,Ko,Es}PartN.kt`；固定文案放 `vEnExactN()`，带变量的放 `vEnPatternN()`（键用 `{}` 占位，值可 `{}` 顺序回填或 `{0}` 指定位置），新 chunk 要在 `VaporStringsEn.kt` 等聚合里登记。非渲染路径（Toast、通知等）用 `VaporI18n.localize(...)`，需要二选一时用 `VaporI18n.t(zh, en)`；查不到回退中文，不影响用户输入 / 模型输出（`VaporText(localize = false)` 显式关闭）。语言偏好由 `VaporI18n` 持久化（设置 → 外观与交互 → 语言；模型可用 `vapor_update_settings(language=...)` 修改）。
13. **隐私与本地脱敏边界**：会话脱敏默认关闭（新会话同样默认关闭），模型不能主动开启；只有本地规则命中或用户手动触发才生效，允许模型用占位符填充命令 / 搜索等尽量不影响任务完成。模型只能用 `request_unredacted` 向用户申请真实值。用户手动上传的文件不应用脱敏。`vapor_privacy_vault.xml` 不进备份、不进日志。
14. **开源纯洁性与第三方登记**：只借鉴参考项目思路，不复制其代码 / 注释；新依赖须与 GPL-3.0 兼容，走 `gradle/libs.versions.toml`，在 `THIRD_PARTY_NOTICES.md` 登记来源链接、版本 / commit 与许可证原文。
15. **附件：文件留本机、图片直发**：用户上传的文件留在应用私有沙盒（`AttachmentLibrary`，`files/attachments/<id>/original.<ext>` + `index.json`），提示词只注入文件清单（id、名称、mime、大小、沙盒路径、尺寸），由 `attachments` 工具按需读取，文件正文不直接进上下文；图片附件不进清单，直接作为 image content 随用户消息发给模型（聊天模式 / 任务模式一致；模型未标「视觉」能力时不发图片，在文字里注明未发送的图片名）。

---

## 6. 扩展指南（改哪里）

### 6.1 新增一个设备工具（`vapor-android`）

1. 在对应领域文件（如 `SystemTools.kt`）或新文件中，用 `env.tool(...)` 定义工具：
   - `name`（小写下划线）、`label`、中英双语 `description`、`parameters`（`toolSchema(required = ...) { ... }`）
   - `capability`：选已有 `DeviceCapability`，没有就先走 §6.3
   - `group`：`device` / `system` / `system_settings` / `apps` / `actions` / `media` / `network` / `personal` / `accessibility` / `browser` / `display` / `foreground` / `shell` / `root`
   - `exposure`：只有高频低风险工具用 `DIRECT`，其余默认 `DEFERRED`
   - `sensitive`、`tier`、`grantable` 按 §5 规则填写；需要串行执行的加 `executionMode`
2. 若新建了工具类，在 `DeviceTools.all()` 中 `addAll(新类(env).all())`。
3. 执行体开头做能力判定并返回引导，例如 `if (!gate.isAvailable(DeviceCapability.X)) return@tool errorResult(gate.status(DeviceCapability.X).detail)`。
4. 加纯逻辑单测到 `vapor-android/src/test`（参考 `AndroidToolsLogicTest.kt`），必要时在真机验证并截图到 `shots/`；名称 / 图标需在 `work/ToolPresentation.kt` 有对应条目。
5. 运行 `:vapor-android:testDebugUnitTest` 与 `:app:assembleDebug`（用户要求时）。

### 6.2 新增一个应用层工具（`vapor_*` / `memory_*` / 其他）

- 在 `VaporSelfTools.kt` 的 `all()` 中加 `VaporSelfToolEntry`（或新建返回 `AgentTool` 的类），在 `ChatViewModel` 的 `ToolRegistry.apply { ... }` 注册并写明 `group`、`exposure`、`sensitive`、`keywords = specOf(name).keywords`。
- 需要操作 ViewModel 状态时通过构造注入的 `ChatViewModel` 方法完成，不要在工具内部直接改 Compose 状态；纯逻辑抽到 `VaporSelfControlLogic.kt` 等文件便于单测。
- 修改对外展示名称 / 图标 / 结果样式时同步更新 `work/ToolPresentation.kt`。

### 6.3 新增一个能力 / 权限（详见 PERMISSIONS.md）

需要同时改这 5 处，缺一不可：

1. `DeviceTool.kt`：`DeviceCapability` 新增枚举项（label）。
2. `CapabilityGate.kt`：`status()` 新增 `when` 分支，返回 `CapabilityStatus(capability, available, detail, tier)`。
3. `PermissionCenter.kt`：在 `normalItems()` 加 `normal/runtimeItem`，或新增 `xxxItem()` 并加入 `snapshot()`；确定 `ManagedAction`、运行时权限列表与引导文案。
4. `AndroidManifest.xml`：`vapor-android` 清单补 `<uses-permission>`（如需 `WRITE_SECURE_SETTINGS` 等特殊权限，加 `tools:ignore="ProtectedPermissions"`）；`<queries>` 补需要解析的 Intent；服务 / Provider 声明。
5. 工具声明处的 `capability` / `tier` / `grantable` / `sensitive`；以及 `strings.xml`（若需用户可见说明）。

### 6.4 新增模型服务商 / Provider 类型

- 现状：`vapor-provider` 由 `ProviderRegistry` 按 `ProviderProfile.type`（`ProviderApi.OPENAI` / `ANTHROPIC` / `GEMINI`，别名经 `ProviderApi.normalize` 归一）分发到 `OpenAiCompatibleProvider` / `AnthropicProvider` / `GeminiProvider`，`OpenAiEmbeddingClient` 负责嵌入；App 侧统一持有 `ProviderRegistry.shared`。三种协议的默认地址、拼接规则在 `ProviderEndpoints`，协议展示名与默认地址在 `ProviderScreens.kt` 的 `ProviderProtocols`。
- 新增服务商预设：在 `BrandLogos.kt` 的 `ProviderBrand.presets` 追加 `Preset(key, name, baseUrl, group, note, aliases, api = ProviderApi.OPENAI)`——`api` 决定该预设走哪套协议（Anthropic / Gemini 预设分别填 `ProviderApi.ANTHROPIC` / `ProviderApi.GEMINI`，其余默认 OpenAI 兼容 `/chat/completions`）；`baseUrl` 留空表示需用户手动填写（填写说明写进 `note`），`group` 用 `GROUP_*` 常量，`aliases` 为空格分隔的搜索别名。图标放 `app/src/main/assets/model_logos/<KEY>-<slug>.svg|png` 并在 `logoFiles` 登记，同时在 `resolveKey`（域名 / 名称关键词）与 `resolveModelKey`（模型 ID 前缀 / 关键词）补映射；新增分组名与 `note` 文案要补六语词典（见 6.10），新图标来源写进 `THIRD_PARTY_NOTICES.md`。涉及官方直连 / 定价提示时同步更新 `ProviderPricing.kt` 的 `vendorKeys`、`platformKeys` 与 `officialHosts`。
- 新实现需实现 `StreamFn`，把厂商流式响应映射为 `vapor-core` 的 `AssistantMessageEvent`（参考 `OpenAiCompatibleProvider.kt` 与对应测试），错误用 `errorMessage` / `OutputAnomaly` 表达；Anthropic / Gemini 的 SSE 壳共用 `ProviderStream.providerEventStream`，增量状态复用 `OpenAiCompatibleProvider.kt` 里的 `StreamAccumulator`。新增协议后在 `ProviderRegistry.resolve` 登记路由，并让 `ProviderScreens.ModelCatalogFetcher.fetch(..., type = profile.type)` 按协议选模型目录端点与鉴权头。
- 模型启停：`ProviderModel.enabled = false` 的模型不会进入 `enabledModels`，也不会出现在模型选择器与当前模型中；设置界面在模型行尾提供 `VaporSwitch`，模型编辑弹层也有「启用模型」开关。**从接口拉取（`ModelCatalogFetcher` / `mergeFetchedModels`）新加入的模型默认停用（`enabled = false`），已有模型保持原状态**：模型页操作卡显示「已启用 X/Y」+「全选 / 取消全选」（作用于当前搜索过滤后的列表），多选模式默认空选并带「全选」；点停用的模型行＝启用并设为当前模型；Agent 工具 `vapor_manage_provider` 用 `enable_models` / `add_model` / `select=true` 代为启用。
- 模型能力矩阵：`ProviderModel.capabilities`（`reasoning` / `vision` / `tools` / `web`）已存在于设置模型；接入新 Provider 时按其能力控制请求字段与 UI 入口。

### 6.5 新增内置技能

- 在 `app/.../BuiltinSkills.kt` 的 `all()` 中添加 `SkillCatalog` 的 `Skill` 定义（`name`、`description`、`allowedTools`、`body`，可选 `keywords` 搜索别名）；`load_skill` 元工具自动跟随，技能通过 `tool_search` 按关键词按需发现（系统提示不再常驻技能索引）。
- 技能正文不要写死易过期事实（日期等），由工具获取。

### 6.6 新增持久化表 / 字段

1. `vapor-data/Entities.kt` / `KnowledgeEntities.kt` 定义 Entity；`Models.kt` 定义领域模型；`VaporDao.kt` / `KnowledgeDao.kt` 加查询；`VaporStore.kt` 加仓库方法（给 DAO 加抽象方法时同步补 `VaporStoreFolderTest` / `ConversationTagsTest` 里的 `InMemory*Dao` fake 实现）。
2. `VaporDatabase.kt`：`entities` 加新表、`VAPOR_DB_VERSION` 与伴生 `DB_VERSION` + 1、写 `MIGRATION_n_n+1`（SQL 列顺序 / 类型需与 Room 生成语句一致）并**加入 `migrations()` 清单**（`create` 自动使用该清单；`VaporDatabaseMigrationTest` 会校验链路连续、列与实体一致；KSP 同时更新 `vapor-data/schemas/`，记得一起提交）。
3. 编码转换放在 `MessagePayloadCodec.kt` / `TranscriptCodec.kt` 等纯函数里，补单测（`TranscriptCodecTest` / `VaporStoreFolderTest` / `ConversationTagsTest`）；改 `MessageRecord` 字段时同步 +1 `CURRENT_SCHEMA_VERSION` 并在 `MessagePayloadCodec.migrate` 补升级分支。
4. 应用层修改 `ChatViewModel` 的恢复 / 保存流程与 `ChatPersistence` 映射。
5. 新增 / 修改 SharedPreferences JSON 存档（设置、人格、用户人设等）：加 `schemaVersion` 字段和对应 `decodeXxx` / `migrateXxxJson`，不要直接 `decodeFromString` 绕过版本检查。

### 6.7 新增设置项 / 二级设置页

- `SettingsStore.kt` 的 `VaporSettings` 加字段（带默认值），在 `normalized()` 做范围收敛；在对应 `XxxSettings.kt` 保存 SharedPreferences。
- 同步更新 [`docs/settings-fields.md`](settings-fields.md) 并跑 `python tools/check_settings_fields.py`。
- 所有设置项默认都要能让模型通过 `vapor_update_settings` 修改：核心键在 `VaporSettingsRegistry.kt` 增加 `SettingSpec` / `SettingSchemaEntry`，其余域（记忆 / 知识库 / 经验库、联网搜索、MCP、语音、我的 Vapor、语音唤醒、小帮手、闪记、Linux 镜像）在 `VaporSettingsRegistryExtra.kt` 增加（写入逻辑抛 `SettingException` 表示值非法）；确属只读 / 非设置项的在 `VaporSettingsRegistryCoverageTest` 的排除表登记理由，测试会按 `docs/settings-fields.md` 校验覆盖率。**例外（只允许用户手动修改、模型不可写）**：`toolApproval.*`、`privacy.*`、`mcp.security.*` 列在 `MODEL_FORBIDDEN_SETTING_PREFIXES` 里，仍保留在注册表供覆盖率核对，但不出现在 `vapor_update_settings` 的工具 schema 中，模型写入会被逐键拒绝。
- 页面接 `SettingsScreen.kt` 的 `level` 导航（顶层 `depth`：0 对话 / 1 设置 / 2 编排 / 3 记忆库 / 4 用量）；页面骨架用 `VaporLazyPage` + `VaporSwitchRow/VaporListItem`，卡片式入口用 `SettingsCard` + `SettingsLinkRow`，二次确认用 `VaporConfirmDialog`。
- 需要「重启后生效」的数据替换参考 `VaporBackup.stageRestore / commitStagedRestore / applyPendingRestoreIfAny`：暂存 → 用户确认 → 打 `READY` 标记 → 重启 → `VaporApplication.onCreate` 最前面落盘。
- 工具开关类设置同时更新 `ToolRegistry.setEnabled(...)` 并触发 `orchestrationRevision`，确保已存在的 Agent 下一轮生效。

### 6.8 新增顶层页面 / 弹层

- 顶层 `depth`（`MainActivity.kt`）当前为 0 对话 / 1 设置 / 2 编排 / 3 记忆库 / 4 用量；新增页面在 `VaporApp` 的 `AnimatedContent` 与 `MainActivity.kt` 的应用内导航 `when(target)` 中登记，并让 `ChatViewModel.activePage` 可读。
- 模型不提供切换页面工具（已移除 `vapor_navigate`）；页面只由用户操作或应用内入口（如设置链接 `onOpenLinuxSettings`）切换。

### 6.9 新增联网搜索后端

- `vapor-web/WebSearchProviders.kt` 增加后端实现并在 `WebSearchConfig` 增加对应配置字段；`WebSearchClient.kt` 选择后端；`WebSearchSettingsScreen.kt` 增加输入项；后端错误保持分类文案，不在后端之间静默切换。
- 新后端必须遵守 `UrlGuard` 规则（仅 http/https、拒绝内网 / 保留地址、逐跳重定向校验），并补 `FakeTransport` 单测。
- 模型写的 `query` 在 `WebSearchClient.search` 入口统一过 `SearchQueryCleaner.clean`（去 请问 / 帮我 / 问号语气词 / 多余标点，保留 `site:` 与内部引号），新后端不用各自清洗；教模型写搜索框关键词（主体 + 属性，2–6 个词）靠 `web_search` 的 description 与 `webPolicy` 末尾那句，清洗只是兜底，`web_search` 的 `query` 上限 100 字符（超长回错误提示让模型重写）。

### 6.10 新增 / 修改界面文案（i18n）

- 中文原文直接写在代码里即可；译文加到 `app/src/main/java/studio/unl/vapor/i18n/` 对应语言 chunk：`VaporStringsEnPartN.kt`（英文）、`VaporStringsZhHantPartN.kt`（繁中）、`VaporStrings{Ja,Ko,Es}PartN.kt`；固定文案 `vEnExactN()`，带变量 `vEnPatternN()`（键里 `{}` 占位，值里 `{}` 按顺序回填或 `{0}` 指定位置）；新 chunk 在 `VaporStringsEn.kt` 等聚合里登记。
- 渲染层 `VaporText` 默认自动查词典；展示用户输入、模型输出、代码等原始内容时传 `localize = false`（`MarkdownView` 已处理）。`VaporIcon` 的 `contentDescription` 会自动本地化；Toast 用 `VaporI18n.localize(...)` 包一层。
- 词典匹配顺序：精确匹配 → 起始字面量更长的模板优先；缓存命中 / 未命中结果，切换语言时自动清空。新增词典后跑 `VaporI18nTest`。

### 6.11 改动隐私 / 脱敏相关

- 规则主体在 `vapor-core` 的 `PrivacyRedactor.kt`、`SecretFields.kt`、`SensitiveFilter.kt`；本地 OCR 引擎在 `privacy/OcrEngine.kt`（不再用于图片脱敏）；MCP 出站在 `mcp/McpEgressRedactor.kt`；密钥保管在 `PrivacyVaultStore.kt`。
- 保持「默认关闭、本地命中或用户手动触发才生效、用户上传文件不去敏」三条边界；改规则要补对应单测，并确认不会把真实值带进日志、遥测或 MCP 出站。

---

## 7. 测试与验收

- **纯 JVM 模块**：`vapor-core`（`AgentLoopTest` 等）、`vapor-provider`（`OpenAiCompatibleProviderTest`，本地 `HttpServer` 模拟 SSE）、`vapor-orchestrator`（`OrchestratorTest` 等）、`vapor-web`（`WebToolsTest` / `UrlGuardTest` / `HtmlExtractorTest`）、`vapor-knowledge`、`vapor-browser-bridge`（`VaporCdpServerTest`、`PageObservationStore` 相关）、`vapor-mcp`。
- **Android 侧**：`vapor-data` 的 `TranscriptCodecTest`、`VaporStoreFolderTest`、`ConversationTagsTest`、`VaporDatabaseMigrationTest`（纯 JVM 迁移链与实体列一致性，不需要真机）；`vapor-android` 的 `AndroidToolsLogicTest`、`DisplayFlagsTest` 等；`app` 的 80 个测试文件覆盖 Markdown、工具展示 / 合并、会话持久化、审批设置、模型目录解析、历史逻辑、手势物理、i18n 等纯逻辑。
- **真机验收**：常见路径是先 `assembleDebug`，再用 `dev-tools/install-vapor.ps1` 或 `adb install -r` 覆盖安装，截图放 `shots/`；Root / 无障碍 / 虚拟屏 / Shizuku 类改动需要真机确认授权弹窗与状态持久化。
- 调试包（`app/src/debug`）额外提供 `DisplaySelfTestActivity`、`ChatDisplayE2ETestActivity` 与 `DebugClipboardReceiver`（均为 exported，仅 debug 变体存在）。

---

## 8. 已识别的优化项（按优先级）

以下为本次梳理仍待实施的事项，供后续排期参考（已完成项已移除）：

| 优先级 | 事项 | 现状与影响 | 建议做法 |
|---|---|---|---|
| **P0** | 巨型文件 | `ChatViewModel.kt` 约 5,800 行、`WorkspaceSessions.kt` 约 3,690 行、`ChatScreen.kt` 约 3,110 行、`VoiceController.kt` 约 2,350 行、`HomeScreen.kt` 约 2,320 行、`ModelControls.kt` 约 1,980 行、`VoiceSettingsScreen.kt` 约 1,975 行、`ProviderScreens.kt` 约 1,920 行 | 按职责拆文件：ChatViewModel 拆出 TurnRunner / PersistenceController / Toolbox（工具装配）；WorkspaceSessions 拆 SessionStore / BrowserToolsDriver / 页面脚本；先拆纯逻辑并补测试再动 UI |
| **P0** | 工作区未提交改动与残留文件多 | `git status` 约 235 个已修改文件 + 大量未跟踪的 `.tmp-*`、`_*.png`、`_*.db`、`build-*.log` 等调试产物 | 清理根目录残留（只由用户确认后删）、按主题小步提交；`.gitignore` 继续补规则 |
| **P1** | 权限元数据分散在 5 处 | 新增一个能力 / 权限要同步修改 `DeviceCapability`、`CapabilityGate`、`PermissionCenter`、Manifest、工具声明，容易漏 | 引入声明式 `CapabilitySpec` 表（id、tier、manifest 权限、requirement 文案、`ManagedAction`），`PermissionCenter` 与 `CapabilityGate` 从同一份表生成；先加一个一致性单测兜底 |
| **P1** | 工具装配逻辑集中在 `ChatViewModel` | 注册过滤、分组、权限级别映射、关键词与 ViewModel 耦合 | 抽出 `Toolbox` / `ToolCatalog`（纯装配 + 过滤函数），ViewModel 只持有实例；工具组数量与权限映射可单测 |
| **P1** | CI 覆盖不完整 | `.github/workflows/ci.yml` 已跑 9 个模块单测 + `assembleDebug`，但未含 `:vapor-mcp:test`、未跑 `tools/check_settings_fields.py`、未扫描纯 JVM 模块的 `import android.` | 在 CI 补上这三项 |
| **P2** | 文档漂移 | `PLAN.md` 仍停留在早期快照（模块列表缺 `vapor-knowledge`、写着 Room v4）；README 已按 0.1.0 现状同步（Room v26 / 18 张表） | 发版时同步 `README.md` 功能 / 模块 / 版本、`docs/PLAN.md`、本文档头部版本与 DB 版本；新功能文档放入 `docs/` 并从 README 索引 |
| **P2** | 包名历史遗留 | 应用使用 `studio.unl.vapor`，核心库使用 `com.pencilcore.vapor`，检索时混用 | 明确文档口径即可；若未来真要改 `applicationId`，必须设计数据迁移 / 覆盖安装方案，成本高，非必要不动 |
| **P2** | 包名未按功能分层 | `app` 根目录仍有 115 个 `.kt` 文件（页面、工具、存储混在一起） | 后续新增页面统一放对应子包（如 `settings/`、`provider/`），存量文件逐步迁移 |
| **P3** | 根目录与 `shots/` 体积膨胀 | 大量 `build-*.log`、`_*.png`、`*.db`、`ui_classes.jar` 散落根目录 | 统一移到 `build/` 或 `shots/` 并加入 `.gitignore`（存量文件由用户确认后再删） |

---

## 9. 常见问题与排障

- **构建找不到 Android SDK**：检查根目录 `local.properties` 的 `sdk.dir`；`compileSdk = 37` 需要对应平台包。
- **`system_settings` 写入失败**：无 Root 时用 adb 授权 `adb shell pm grant studio.unl.vapor android.permission.WRITE_SECURE_SETTINGS`。
- **无障碍服务被覆盖安装清掉**：重开应用会自动复核 Root 并用 Root 回写；也可用 `dev-tools/install-vapor.ps1` 在安装后合并写回 `enabled_accessibility_services`。
- **模型不出现 / 上下文球不显示占比**：在 设置 → 模型 → 提供商 拉取模型并启用，必要时补全上下文长度（`ModelRegistry` 内置表也会自动补全）。
- **工具调用不弹确认**：检查 设置 → 安全 → 隐私 → 工具调用审批 当前是否为「无需确认」，或该工具被单独加入豁免；注意「工具调用审批」只管应用内弹窗，系统级授权仍由系统设置决定。
- **改完设置字段校验不过**：`python tools/check_settings_fields.py --verbose` 看缺哪一项；`--strict` 会把文档里已不存在于代码的残留字段也判为错误。
- **纯 JVM 模块误引 Android**：抓 `import android.` 扫描（`vapor-core` / `vapor-provider` / `vapor-orchestrator` / `vapor-web` / `vapor-knowledge` / `vapor-browser-bridge` / `vapor-mcp` 应为 0），改为接口 / 回调注入。