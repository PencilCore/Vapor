# Vapor 全局 MCP：调用（Client）与被调用（Server）实施计划

> 参考实现：[miu-bridge](https://github.com/js8544/miu-bridge)（Android App 内自建 MCP Streamable HTTP 服务 + 后台虚拟屏操控 + token 鉴权）。
> 日期：2026-12-20（v3：按「权限别太散」收敛为一个访问档位 + 沿用现有脱敏规则）。
> 状态：Phase 0 → 3 已落地（2026-12-21：设置首页「能力」分组 + `mcp` 分区映射已补齐）。

## 1. 目标与边界

| 方向 | 内容 |
|---|---|
| **Vapor 调用外部（MCP Client）** | 在 Vapor 里配置外部 MCP Server（Streamable HTTP），拉取它的工具并注册进 Vapor 的 `ToolRegistry`。**全局**生效：所有会话、子代理、计划任务、系统小帮手共用同一份工具池（不是每会话单独配）。 |
| **外部调用 Vapor（MCP Server）** | Vapor 在 App 进程内起一个 MCP 服务（`POST /mcp`，Bearer token），把选定档位的工具（默认是虚拟屏操控 `display`、设备状态、应用、联网、记忆等）暴露给 Claude Code / Codex / 另一台 Vapor 等外部 Agent。默认允许局域网访问。 |
| **MCP 权限控制 + 脱敏** | 只保留**一个访问档位**（关闭 / 只读 / 标准 / 完全），敏感页处理和 `vapor_task` 都跟着档位走，不设逐工具三态、不设单独敏感页开关；返回给外部 Agent 的结果复用现有本地脱敏规则。 |

**首期不做**：stdio 传输（Android 无通用子进程，Linux 沙盒另行考虑）、MCP Resources / Prompts、OAuth 授权、公网 relay 转发、端到端加密、`phone_script` 式代码模式（Vapor 已有 `display(action="sequence")` 一次 12 步）。

## 2. 从 miu-bridge 借鉴什么

| miu-bridge 的做法 | Vapor 对应设计 |
|---|---|
| App 内自建 MCP Streamable HTTP 服务：单端点 `POST /mcp`、`application/json` 响应、Bearer token、单次只跑一个工具调用 | 新建纯 JVM 模块 `vapor-mcp`，`ServerSocket` 手写 HTTP（经验来自现有 `VaporCdpServer`），不引第三方服务器框架；工具调用全局 `Mutex` 串行 |
| Agent 在**后台虚拟屏**工作，不抢用户主屏 | 直接复用 Vapor 现有 `display` 工具（`vapor-android` 虚拟屏），对外不暴露 `foreground` 真机操控 |
| 「Connect an agent」一键复制地址 + token + 用法 | MCP 设置页「复制连接信息」：生成 Claude Code 的 `claude mcp add ...` 命令、通用 URL + Header、以及本机 Wi-Fi 局域网地址 |
| 应用黑白名单、敏感应用默认拦截 | 收敛成一个**访问档位**（只读 / 标准 / 完全），每档工具范围固定；敏感页与二次确认由档位推导 |
| 一次只处理一个调用；失败 / 重启结果带 `notice` | MCP 调用串行；虚拟屏重启等 `notice` 原样透传到工具结果文本里 |
| `handoff` 把应用交还主屏给用户完成支付/登录 | Vapor 接管只能由用户手动进入。外部 Agent 命中支付 / 登录 / 验证 / 风控等敏感页时按档位：标准档 → 需用户确认（通知 / 前台确认框，超时拒绝并提示接管）；完全档 → 允许继续（仍带风险提示） |
| `phone_script` 代码模式 | 首期不做（`sequence` 已覆盖多步） |
| adb 无线调试配对、helper、relay | 不照搬：Vapor 已有自己的虚拟屏 helper、权限中心与本地 HTTP 经验 |

## 3. 现状落点（基于当前代码）

- **工具注册**：`ChatViewModel.kt` L1126 的 `ToolRegistry().apply { ... }`，orchestrator 的 `registry` 是公开属性（`VaporOrchestrator.registry`）。MCP 工具在这里动态注册 / 更新 / 注销。
- **曝光机制**：工具检索模式下 `DIRECT` 常显，`DEFERRED` 靠 `tool_search` / RAG 召回；`resolveOnDemandTool` 支持模型直接点名未召回工具。MCP 工具默认 `DEFERRED`，避免外部 server 塞几十个 schema 撑爆前缀缓存。
- **工具执行**：`AgentTool.execute(toolCallId, params, signal, onUpdate)`；虚拟屏 `display` 按协程里的 `ConversationScope` 做归属校验（`manager.checkOwner`）。MCP Server 调用需要注入合成 scope（如 `ConversationScope("mcp:<client>")`）。
- **设置**：`VaporSettings`（`SettingsStore.kt`，kotlinx.serialization JSON + 默认值）新增 `mcp` 字段即可向后兼容；设置分区在 `settingsDepthForSection` 注册新 key `mcp`（已落地：`mcp` → 深度 20）。
- **现有权限相关设置（不新增平行体系）**：
  - `PermissionCenter`（设备权限与能力）：系统能力授权，原样复用；
  - `ToolApprovalSettings`（工具审批 ASK / AUTO + 豁免）：只管 Vapor 自己模型，MCP 不另设同类三态；
  - `PrivacySettings` + `PrivacyEngine` / `PrivacyRedactor` / `PrivacyVaultStore` + `PrivacyScreen.kt`（设置 → 安全 → 隐私，分区 key `privacy`，深度 14）：MCP 权限与返回脱敏并入这一页与这一套规则。
- **进程级单例**：照 `VaporApplication` 里 `MemoryBank.install(this)` / `AppResolver.install(this)` 的模式装 `McpRuntime`。
- **前台保活**：照 `AgentRunService` + `RunNotice` 的写法新增 `McpServerService`（`foregroundServiceType="dataSync"`）。
- **本地 HTTP**：`VaporCdpServer` 有现成的 HTTP 头解析、端口顺延、Bearer 校验可参考；但**不要**照它把 token 打到 logcat。
- **纯 JVM 边界（R2）**：`vapor-mcp` 不出现 `import android.`；`settings.gradle.kts` 加 `include(":vapor-mcp")`，`app/build.gradle.kts` 加 `implementation(project(":vapor-mcp"))`。

## 4. 总体架构

```
外部 MCP Client（Claude Code / Codex / 另一台 Vapor）
        │  POST /mcp  Authorization: Bearer <token>
        ▼
app · McpServerRuntime（进程级单例，默认监听 0.0.0.0:8765）── McpServerService（前台保活）
        │  访问档位 → McpPermissionGate（off / read_only / standard / full）
        │  → 全局 Mutex 串行 → withContext(ConversationScope("mcp:<client>"))
        ▼
McpToolBridge ──► orchestrator.registry 里的 Vapor 工具（display / web_search / memory_* …）
        │  结果 → McpEgressRedactor（复用本地脱敏规则）→ 返回外部 Client
        ▼
（full 档）vapor_task ──► Vapor 自有 Agent 在独立会话里执行，返回摘要 / 任务状态

Vapor Agent Loop / 子代理 / 计划任务
        │  tool_search 或直接调用 mcp__<server>__<tool>
        ▼
app · McpToolAdapter ──► McpClientManager ──► 外部 MCP Server（Streamable HTTP）
```

## 5. 分阶段实施

### Phase 0 · `vapor-mcp` 协议核心（纯 JVM + 单测）

新增模块 `vapor-mcp`（`java-library` + kotlinx.serialization + okhttp 仅给 client 用）：

| 文件 | 职责 |
|---|---|
| `McpModels.kt` | JSON-RPC 2.0 与 MCP 类型：`initialize` / `tools/list` / `tools/call` / `ping` / `notifications/*`；`content` 块（text / image / resource）；错误码（-32700 / -32600 / -32601 / -32602 / -32603） |
| `McpServer.kt` | Streamable HTTP 服务端：`POST /mcp`（JSON 响应；客户端 `Accept` 只带 `text/event-stream` 时回单条 SSE）、`GET /mcp` → 405、`DELETE /mcp` → 200、通知 → 202 空 body；`Mcp-Session-Id` 可选；校验 `MCP-Protocol-Version`、`Origin`、body 大小上限、请求超时；Bearer 常量时间比较 |
| `McpClient.kt` | 客户端：`initialize` → `notifications/initialized` → `tools/list`（cursor 翻页）→ `tools/call`；解析 `application/json` 与 `text/event-stream` 两种响应；维护 `Mcp-Session-Id`，404 会话过期自动重连一次；连接/调用超时；`notifications/cancelled` 尽力而为 |
| `McpNames.kt` | 本地工具名映射：`mcp__<server>__<tool>`，只留 `[A-Za-z0-9_-]`、总长 ≤ 64，冲突加短哈希后缀；远程原名 ↔ 本地名双向表 |
| `test/…` | JUnit：协议编解码、in-process client↔server 往返、鉴权、会话过期重连、名字映射 |

协议版本：服务端主答 `2025-06-18`，兼容 `2025-03-26`；`capabilities.tools.listChanged = false`。

### Phase 1 · MCP Client（全局调用）

**数据模型**（`SettingsStore.kt`）：

```kotlin
@Serializable data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(), // 如 Authorization: Bearer xxx
    val enabled: Boolean = false,
)
@Serializable data class McpSettings(
    val enabled: Boolean = false,
    val servers: List<McpServerConfig> = emptyList(),
)
```

- `McpClientManager`：每个 server 一份状态（idle / connecting / ready(N 个工具) / error(原因) + lastSync）；懒连接，设置保存、开关切换、手动刷新时重拉 `tools/list`；调用失败不崩，回清晰错误文本。
- `McpToolAdapter`：把每个远程工具包成 `AgentTool`
  - `name` = `McpNames` 映射结果；`label` = `MCP · <server> · <tool>`；`description` = 原名 + 服务端描述（截断保护）；
  - `parameters` = 服务端 `inputSchema` 原样透传（补齐 `type: "object"` / 空 `properties`）；`validateArguments = false`，参数校验交给远程服务端，避免 JSON Schema 方言差异误杀；
  - `execute` → `McpClient.callTool`：content 块映射 `TextContent` / `ImageContent`（base64），其余转文本占位；`isError`、`structuredContent` 对应映射；超长输出沿用现有截断口径。
- **注册进全局注册表**（`ChatViewModel`）：
  - 新增工具组 `mcp`（`MCP_TOOL_GROUP`），组总开关 = `settings.mcp.enabled`；
  - 默认 `exposure = DEFERRED`、`sensitive = true`（外部工具可能改外部系统，默认走现有工具审批 / 可由用户豁免），`keywords = [server 名, tool 名, "mcp"]`；
  - 注册 / 差异更新 / 注销；服务器删除或禁用时同步 `unregister`，并清掉激活集合里的旧名；工具列表变化后刷新检索索引；
  - 暴露 `syncMcpTools()`、`refreshMcpServer(id)` 与状态列表给 UI；启动时异步同步一次。
  - 因为用的是 `orchestrator.registry`，所有会话 / 子代理 / 计划任务 / 系统小帮手天然共享，即「全局」。
- **UI**（设置 → 能力 → MCP 新页）：总开关；「外部工具（调用）」区：服务器列表（启用开关、状态、名称、URL、工具数、编辑、删除）、「+ 添加服务器」表单（名称、URL、鉴权头 / Bearer token、测试连接并拉取工具）、工具清单预览；可选支持粘贴 `mcpServers` JSON 批量导入。
- **验收**：本地起一个测试 MCP server → Vapor 拉取到工具 → 任一会话 `tool_search` 激活 → 调用拿到正确结果；关掉 server 后调用返回清晰错误；删除 server 后工具消失。

### Phase 2 · MCP Server（被调用）

- `McpServerRuntime`（`VaporApplication` 进程级单例）：
  - 配置：端口（默认 8765，被占顺延）、`allowLan`（**默认 true**：监听 `0.0.0.0`；可切回仅 `127.0.0.1`）、`token`（`SecureRandom` 32 字节 hex，可重置）、**访问档位 `accessLevel`**（见 §6，`off` 即不监听，不另设第二个开关）；
  - 局域网地址：通过 `NetworkInterface` 枚举非回环 IPv4 生成连接信息（不依赖定位权限）；仍强制 Bearer token；
  - 启动：`accessLevel != off` 且配置完成时绑定 + 拉起 `McpServerService` 常驻通知（运行中 · 端口 · 停止按钮）；切回 `off` 立即停服；
  - 安全：Bearer 常量时间比较，401 带 `WWW-Authenticate`；token 不进 logcat，只在 UI 里显式「显示 / 复制」。
- `McpToolBridge`（app 实现 `vapor-mcp` 的 server host 接口）：
  - `listTools`：取 `registry` 里已启用 ∩ 当前档位允许 ∩ 高级排除清单之外 ∩ 已具备能力的工具，输出 MCP 工具描述（沿用 Vapor 工具描述，保证外部 Agent 看到完整用法）；
  - `callTool`：档位 / 排除清单 / 敏感页判定（§6）→ 全局 `Mutex` 串行 → `withContext(ConversationScope("mcp:<client>"))` 调 `AgentTool.execute` → 结果 content 映射为 MCP `CallToolResult`（text / image base64），异常 / `isError` → `isError: true` 文本 → 经 `McpEgressRedactor` 脱敏后返回；
  - 全局超时（如 120s）；外部断开时尽力取消；用户接管虚拟屏 / 前台操作进行中时设备类调用返回 BUSY。
  - 默认排除需要 UI 的工具（`ask_question` 等）；不暴露 `foreground_*` 真机操控。
- **UI**（同一个设置 → 能力 → MCP 页的「被调用（MCP Server）」区）：当前档位摘要（点击跳转到「设置 → 安全 → 隐私 → 外部 MCP 调用」修改）、运行状态与端口、局域网开关、局域网地址、「复制连接信息」（Claude Code 命令 + 通用 URL/Header + 局域网地址 + `adb forward` 地址）、重置 token、最近调用日志（最近 50 条：时间、工具、耗时、判定结果、脱敏命中数、成功/失败）。**本页不放权限开关，避免两处配置。**
- **验收**：curl / Claude Code 走完 `initialize` → `tools/list` → `tools/call display(action="ui"/"tap"…)`；同 Wi-Fi 电脑用局域网地址直连；退到后台（服务保活）仍可响应；档位切 `off` 即停；错 token 401；档位外 / 被排除工具返回权限错误。

### Phase 2b · 外部 MCP 权限控制 + 脱敏（并入现有「隐私与权限」页）

> 收敛原则：**只有一个访问档位**，没有逐工具三态、没有单独的敏感页开关、没有单独的 `vapor_task` 权限开关、确认时长固定不可调。

**数据模型**（`SettingsStore.kt`，`McpSettings` 下新增 `security`）：

```kotlin
@Serializable data class McpSecuritySettings(
    /** 外部 MCP 访问档位："off"（默认）| "read_only" | "standard" | "full"。off 即 MCP Server 不监听。 */
    val accessLevel: String = "off",
    /** 高级：在档位允许的工具里再排除某些（只能减、不能加；默认空）。 */
    val excludedTools: Set<String> = emptySet(),
    /** 返回给外部 Agent 的文本结果，按现有本地脱敏规则过滤（默认开）；图片原样返回，不做 OCR 涂黑。 */
    val redactResults: Boolean = true,
)
```

**访问档位（唯一权限入口）**

| 档位 | 工具范围 | 敏感页（支付 / 转账 / 登录 / 验证码 / 风控） | 确认 |
|---|---|---|---|
| **off**（默认） | 服务不监听，`tools/list` 不可达 | — | — |
| **read_only** | 只读观察类：`display(ui/screenshot/list)`、电量 / 网络 / 存储、`list_apps`、`web_search`、`web_fetch`、记忆 / 知识只读 | 不涉及（无点击输入） | 无 |
| **standard**（推荐） | 安全集：`display`（含操作）、电量 / 网络 / 存储、`list_apps`、`open_app`、`read_screen`、`web_search`、`web_fetch`、`memory_*` | **需用户确认**：发通知 / 前台弹确认框（App 不再前台时只发通知），60 秒未点「允许」按拒绝处理，返回 `NEED_USER_TAKEOVER`；用户接管处理完后外部可重试 | 仅敏感页触发，复用 `McpApprovalBroker` |
| **full**（开启需二次确认弹窗） | standard + `vapor_task` + 其余非永久禁止工具 | **允许继续**（结果仍带风险提示 `warning`） | 开启档位时确认一次 |

- **永久禁止清单**（任何档位都不对外、不出现 `tools/list`）：`run_command`、`root_*`、`system_settings_*`、剪贴板读写、`vapor_*` 自控、`foreground_*`、`ask_question`，以及任何依赖会话 UI 的工具。
- **高级（折叠）**：展示当前档位允许的工具，可逐个取消勾选（写入 `excludedTools`），不能勾出档位范围。
- **确认通道**：`McpApprovalBroker` 固定规则——超时 60s、超时拒绝、同请求去重；不提供设置项。
- **`vapor_task`**：属于 `full` 档，不单独设权限开关；内部 Agent 的动作继承当前档位（永久禁止清单同样生效）；防递归（内部 Agent 不能再调 `vapor_task`）。

**脱敏与现有隐私页合并**

- 位置：**现有「设置 → 安全 → 隐私」页**（`PrivacyScreen.kt`）新增「外部 MCP 调用」子块：上面是四档档位选择器 + 高级折叠；下面是两个脱敏开关 + 说明。
  - 复用 `PrivacySettings` 的类别开关（`disabledCategories`）、`l3Enabled`、`customWords`、`allowWords`、`entropyEnabled` —— 一套规则，两个出口（发给模型 / 返回给外部 MCP），不在 MCP 页重复列一份；
  - 新增开关仅 `redactResults` 一个（图片 / 截图不再做 OCR 涂黑）；
  - 说明文案：发给模型走 `PrivacyEngine` 占位符 + 回流还原；**返回给外部 Agent 的脱敏是不可逆替换**（不回填、不留 vault 映射）；
  - 对 `display` 等返回图片的结果：文本树按规则脱敏；截图原样返回。
- 审计：MCP 页最近调用日志记录档位判定 / 敏感页确认结果与脱敏命中条数；不记录 token 与原文敏感值。

### Phase 2c · `vapor_task`（首期一起做，属于 full 档）

- MCP 工具 `vapor_task`：外部 Agent 把一条自然语言任务交给 Vapor 自己的模型 / Agent 循环去完成。
- 参数：`task`（string，必填）、`timeout_ms`（默认 60000，最大 300000）、可选 `new_conversation`（默认 true）。
- 执行方式：在 Vapor 里新建（或复用）一条普通会话「MCP 任务 · <摘要>」（用户在历史里可见、可继续对话、可审计），复用现有单会话单轮运行管线（`ChatViewModel` 的 turn 执行 + `ConversationScope` 注入），不另起第二套 Agent 循环（遵守 R1）。
- 返回：`{ status, task_id, conversation_id, reply, steps, error? }`；`timeout_ms` 内没跑完则返回 `status=running` + `task_id`，配套两个工具：
  - `vapor_task_status(task_id)`：查询状态 / 取最终回复（完成后再取也算一次调用，结果同样脱敏）；
  - `vapor_task_cancel(task_id)`：取消运行中的任务。
- 并发：同一时刻只跑 1 个外部 `vapor_task`（排队或返回 BUSY），避免与手机操控抢占；不影响用户在普通会话里自己聊天。
- 模型与计费：使用当前选定的服务商 / 模型，消耗照常计入用量统计；日志里标出本次消耗。

### Phase 3 · 加固与按需扩展

- 与 Vapor 自身 Agent 的并发：MCP 调用和聊天 run 同时操作虚拟屏时用现有锁 + MCP 全局 `Mutex`；检测到用户接管 / 前台操作时设备类 MCP 调用直接返回 BUSY。
- 被调用扩展（按需）：`vapor_handoff`（发通知 / 拉起接管页请用户处理敏感步骤）。
- 客户端扩展（按需）：旧版 HTTP+SSE（2024-11-05）兼容、Resources / Prompts、OAuth。
- 文档与回归：更新 `docs/PLAN.md`；纯 JVM `import android.` 扫描；全量单测 + `:app:assembleDebug`。

## 6. 关键决策与默认值

| 项 | 默认值 |
|---|---|
| 传输 | 仅 Streamable HTTP（服务端 JSON 响应为主，兼容 SSE 单条响应） |
| Server 监听 | 档位非 `off` 时监听 `0.0.0.0:8765`（**默认允许局域网**），可切回仅 `127.0.0.1` |
| Server 鉴权 | `Authorization: Bearer <64 位 hex>`，可重置，不进日志 |
| Server 并发 | 全局串行（Mutex），单次 120s 超时 |
| **外部访问权限** | **只有一个访问档位**：`off`（默认）/ `read_only` / `standard`（推荐：安全集 + 敏感页需确认）/ `full`（安全集 + `vapor_task` + 敏感页放行，开启需二次确认） |
| 敏感页处理 | 跟着档位：`standard` = 通知 / 前台确认框，60s 超时拒绝并提示接管；`full` = 允许（带 `warning`）；`read_only` 不涉及 |
| 逐工具细化 | 只在「高级」折叠里做减法（`excludedTools`），默认空 |
| 永久禁止 | `run_command`、`root_*`、`system_settings_*`、剪贴板、`vapor_*` 自控、`foreground_*`、`ask_question`、依赖 UI 的工具 |
| 返回脱敏 | 复用 `PrivacySettings` 同一套类别与自定义词；`redactResults` 一个开关，默认开；不可逆替换，不回填；图片原样返回 |
| Client 工具名 | `mcp__<server>__<tool>`；组 `mcp`；默认 `DEFERRED` + `sensitive = true` |
| Client 参数校验 | 透传远程 `inputSchema`，`validateArguments = false`，由远程服务端校验 |
| Client 作用域 | 应用级全局配置，注册进 `orchestrator.registry`，所有会话共享 |
| `vapor_task` | 首期做；仅 `full` 档；单任务并发 1；超时 60s 默认 / 300s 上限，可续查状态 |
| 协议版本 | `2025-06-18`（兼容 `2025-03-26`） |

## 7. 与现有权限体系的关系（避免「散」）

| 现有 / 新增 | 管什么 | 放哪 | 是否新增 |
|---|---|---|---|
| 权限与能力（`PermissionCenter`） | 系统能力授权（无障碍 / Shizuku / Root / 通知…） | 设置 → 安全 → 权限 | 不动 |
| 工具审批（`ToolApprovalSettings`） | Vapor 自己模型调工具要不要确认 | 设置 → 安全 → 隐私 → 工具调用审批 | 不动 |
| 隐私与去敏（`PrivacySettings`） | 发给模型 / 返回外部 Agent 的脱敏规则 | 设置 → 安全 → 隐私 | 加「外部 MCP 调用」子块（已落地） |
| **外部访问档位** | 外部 Agent 能做什么（四选一） | 同上子块 | 新增 1 个字段（已落地） |
| MCP 服务器 / 客户端管理 | 连接、token、端口、日志 | 设置 → 能力 → MCP | 新增页面（已落地），**不放权限开关** |

## 8. 改动文件清单

**新增**
- `vapor-mcp/build.gradle.kts`、`vapor-mcp/src/main/kotlin/com/pencilcore/vapor/mcp/{McpModels,McpServer,McpClient,McpNames}.kt`、`vapor-mcp/src/test/…`
- `app/.../mcp/{McpClientManager,McpToolAdapter,McpServerRuntime,McpToolBridge,McpServerService,McpPermissionGate,McpApprovalBroker,McpEgressRedactor,McpTaskTools}.kt`
- `app/.../McpSettingsScreen.kt`

**修改**
- `settings.gradle.kts`、`app/build.gradle.kts`
- `SettingsStore.kt`（`McpSettings` / `McpServerConfig` / `McpSecuritySettings` / `VaporSettings.mcp`）
- `ChatViewModel.kt`（工具注册 / 同步 / 状态接口 / `vapor_task` 会话执行）
- `VaporApplication.kt`（`McpRuntime` 安装与按档位自启）
- `AndroidManifest.xml`（`McpServerService`、通知权限沿用）
- `PrivacyScreen.kt`（「外部 MCP 调用」子块：档位选择器 + 高级排除 + 两个脱敏开关）
- `SettingsScreen.kt`（已落地：设置首页「能力」分组含编排 / MCP / 联网搜索 / 记忆与知识 / Linux 工具环境；`mcp` → 深度 20 已进 `settingsDepthForSection`）
- `OrchestrationScreen.kt`（`mcp` 分组标签 / 图标）
- `docs/PLAN.md`