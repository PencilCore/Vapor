# Vapor 现状与路线（2026-12-21）

> 开发指南见 [DEVELOPMENT.md](DEVELOPMENT.md)，权限模型见 [PERMISSIONS.md](PERMISSIONS.md)。
> 本文只记录"现在有什么、下一步做什么"；版本 `0.1.0`（versionCode `2026122801`）。

## 1. 一页摘要

| 项 | 现状（2026-12-21） |
|---|---|
| 模块 | `vapor-core` / `vapor-provider` / `vapor-orchestrator` / `vapor-web` / `vapor-mcp` / `vapor-browser-bridge` / `vapor-data`（Room v4）/ `vapor-android` / `app` |
| 主源码 | 约 49.5k 行（app 约 35.5k、vapor-android 约 6.5k、vapor-core 约 2.5k、vapor-provider 约 1.3k、vapor-web 约 1.2k、vapor-orchestrator 约 1.1k、vapor-data 约 0.8k、vapor-browser-bridge 约 0.8k） |
| 单测 | 8 个模块共 50 个测试文件、约 6.3k 行；命令见 DEVELOPMENT.md §4 |
| 对话 | OpenAI 兼容流式（reasoning / 工具调用 / usage）、多服务商与模型、思考强度、上下文球与自动压缩、Room 持久化与杀进程恢复、历史抽屉/文件夹/搜索、排队消息与插话、斜杠命令、消息操作菜单、人格（设置 → 交互 → 人格） |
| 渲染 | Markdown + LaTeX（RaTeX）、公式字体、工作过程时间线、逐字流式与线性马达触感、Vapor 主题/背景/透明度/壁纸/行距 |
| 附件与媒体 | 图片（视觉模型）与文本文件附件；模型图片输出、全屏预览与保存相册 |
| 工具 | 约 100 个注册项：78 个设备工具 + 3 演示 + 2 联网 + 15 自控 + 4 记忆库 + MCP 动态工具 + 元工具；四级权限中心（普通/无障碍/Shizuku/Root）、工具审批（按需确认/无需确认）与工具检索（RAG） |
| MCP | `vapor-mcp` 协议核心：Vapor 调用外部 MCP Server（Streamable HTTP，工具注册为 `mcp__<server>__<tool>`）＋ 内置 MCP Server（`POST /mcp`，Bearer token）供外部 Agent 调用；访问档位（关闭/只读/标准/完全）与返回脱敏在「设置 → 安全 → 隐私」，服务器管理在「设置 → 能力 → MCP」 |
| 联网 | `web_search` 五后端（Tavily / SearXNG / 博查 / DuckDuckGo / Bing 免 Key）+ `web_fetch`（正文提取、编码识别、SSRF 防护） |
| 工作台 | 内置浏览器（13 个 `browser_*` 工具、页面桥与稳定引用）；原生 PTY 交互终端（网格渲染、ANSI/SGR、按键条、输入法/硬件键盘、回放恢复）与 AI `terminal` 工具（`exec`/`open`/`close`/`list`，持久会话、超时与输出截断）；外部 CDP 桥（127.0.0.1 + token） |
| Root / 虚拟屏 | Root 状态机与持久化、重装后自动恢复无障碍、虚拟屏后台运行与操控应用（实验） |
| 离线语音 | sherpa-onnx 本地识别（Paraformer / SenseVoice，含流式输入 / 标点 / 热词）与 VITS / Kokoro / ZONOS3-Mini 合成，按需下载 + SHA-256 校验；自动朗读回复（模型不调用朗读工具，直接输出文字，由 App 播报） |
| 记忆库 | 文字笔记与用户画像（长期事实 / 偏好），本地 Room `memory` 表，`memory_*` 工具；与闪记隔离 |
| 闪记 / 知识库 | 三指上滑 / 小帮手摘取屏幕存入 `flash_capture`，只归知识库；按标签模板抽取 `kb_entry` |

## 2. 硬规则

- **R1 单一循环**：新能力通过 `AgentLoopConfig` hook 或 orchestrator 组件接入，app 层不出现第二套 Agent 循环或工具分发。
- **R2 纯 JVM 边界**：`vapor-core` / `vapor-provider` / `vapor-orchestrator` / `vapor-web` / `vapor-browser-bridge` 不出现 `import android.`。
- **R3 先数据后功能**：涉及持久化的功能先定表/模型与迁移，再写 UI。
- **R4 可验证**：改动配单测或真机验收；构建与相关模块测试必须通过。

## 3. 已完成的主要阶段

| 阶段 | 内容 | 状态 |
|---|---|---|
| 内核 | `vapor-core`（Pi 风格 Agent 循环与事件协议）、`vapor-provider`（OpenAI 兼容 SSE） | ✅ |
| 编排 | PromptBuilder 分段、ToolRegistry（分组/启停/DIRECT/DEFERRED/tool_search）、SkillCatalog + `load_skill`、ApprovalGate、ContextCompactor、RetryingStreamFn、SubagentTool、编排页 | ✅ |
| 工具检索（RAG） | `ToolRetriever` 向量索引（复用知识库嵌入模型）+ 关键词混合召回，每轮 top-k（默认 5）/ 阈值设置、tool_search 语义检索、嵌入失败回退与提示词稳定化；编排→工具页开关与编排快照展示 | ✅ |
| 持久化 | `vapor-data` Room：`conversation` / `folder` / `message` / `run` / `run_checkpoint` / `memory`，中断运行修复与敏感结果脱敏 | ✅ |
| 设备能力 | `vapor-android`：27 项能力判定、78 个设备工具、三级权限中心、Root 状态持久化、权限自动恢复 | ✅ |
| 工具审批 | 按需确认 / 无需确认 / 逐工具豁免，设置页与审批弹窗 | ✅ |
| 联网搜索 | `vapor-web` 四后端与 `web_fetch`，设置页与测试 | ✅ |
| 内置浏览器 | 页面桥、稳定元素引用、增量观察、页面策略、`browser_*` 工具、外部 CDP 桥 | ✅ |
| 语音 / 记忆库 / 虚拟屏 | 离线语音、三指上滑闪记与记忆库工具、虚拟屏特权 helper（实验） | ✅ |
| 自控能力 | 15 个 `vapor_*` 工具：页面导航、会话管理、模型/思考/外观/触感/工具开关/审批切换 |
| 设置与人格 | 新 Vapor 设置首页分组：模型 / 能力（编排、MCP、联网搜索、记忆与知识、Linux 工具环境）/ 安全（隐私、权限）/ 交互（外观、行距、触感、悬浮球、语言、人格、语音、系统小帮手）/ 性能 / 存储与关于 |
| MCP | 外部 MCP Server 管理（Client）＋ 内置 MCP Server（Server，局域网 + Bearer 鉴权 + 敏感页确认）+ 访问档位与返回脱敏 | ✅ |
| 持续目标（Goal） | 会话级持久目标（`create_goal` / `get_goal` / `update_goal`）+ 每轮动态附注 + 停下时内核自动续跑 + `/goal` 命令 + 聊天页输入框上方目标条（暂停 / 继续 / 清除）+ 长任务默认调用规则（`goal_policy`）；设计见 [GOAL_PLAN.md](GOAL_PLAN.md) | 已接入（待编译 / 真机验收） |

## 4. 后续路线（按优先级）

| 优先级 | 事项 | 说明 |
|---|---|---|
| P0 | 仓库整理 | 清理根目录构建日志/截图后提交完整代码，补 `.gitignore`，避免源码只存在于工作区 |
| P0 | 拆分巨型文件 | `WorkspaceSessions.kt`、`ChatViewModel.kt`、`VaporHistoryDrawer.kt`、`WorkspaceScreen.kt`、`ModelControls.kt`、`ChatScreen.kt` 按职责拆分，详见 DEVELOPMENT.md §8 |
| P1 | 权限元数据单一来源 | 用声明式能力表统一 `DeviceCapability` / `CapabilityGate` / `PermissionCenter` / Manifest / 工具声明 |
| P1 | 工具装配解耦 | 从 `ChatViewModel` 抽出 `Toolbox` / `ToolCatalog`，便于新增工具组与单测 |
| P1 | ProviderRegistry | 按 `ProviderProfile.type` 分发 `StreamFn`，接入 Anthropic Messages 等；完善模型能力矩阵 |
| P1 | 基础 CI | 全模块测试 + `assembleDebug` + 纯 JVM `import android.` 扫描 |
| P2 | 会话体验 | 会话导出/分支、更多搜索与归档能力；按需补充 |
| P2 | 数据层加固 | Room 开启 `exportSchema`、迁移测试；API Key 考虑接入 Keystore 加密 |
| P2 | 测试补齐 | 优先覆盖权限判定/工具注册表/会话恢复等纯逻辑；真机回归清单化 |
| P3 | 可选能力 | 图片/文件读取增强、更多 Provider 协议（Anthropic Messages 等）等按需排期 |

## 5. 常用命令

```powershell
# 构建 Debug APK
.\gradlew.bat :app:assembleDebug --console=plain

# 全量单元测试
.\gradlew.bat :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain
```