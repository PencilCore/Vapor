# Android 工具扩充 + 权限控制 + 工具显示界面优化计划

> 日期：2026-12-17（v2）｜状态：待确认｜范围：`vapor-android`（工具 / 能力 / Root 状态）+ `app`（设置、权限中心、聊天页工作过程、编排页）
> 相对 v1 的变化：① 新增工具 25 → **42 个**；② 新增「工具调用权限控制」（默认按需确认，设置里可切「无需确认」）；③ 新增 Phase 0：修复 Root 状态丢失。

## 0. 目标

1. **工具数量与覆盖面**：设备工具从 11 个扩到 **53 个**（新增 42 个），覆盖系统信息、应用、系统操作、声音与硬件、网络诊断、个人数据、无障碍动作；注册工具总数约 61（含演示/联网/元工具）。
2. **权限控制**：新增「工具权限」设置页——默认「按需确认」（敏感工具每次弹审批）；可在设置里切换为「无需确认」；并支持按工具单独关闭确认。仅作用于应用内审批，不影响系统级授权（运行时权限 / Root / 无障碍 / 通知监听）。
3. **Root 状态不再丢**：修掉「Root 已授权，重启/过一会儿又变成未检测」的问题，授权状态与 su 路径持久化，失败时自动重验。
4. **工具显示界面**：统一元数据驱动的卡片式时间线——一眼看出「哪个工具、干了什么、结果如何、花了多久」，展开后按工具类型展示参数与输出；聊天时间线 / 编排页 / 权限中心三处共用一份元数据。

## 1. 约束与原则

- 沿用 `docs/PLAN.md` 硬规则：R1 单一循环、R4 可验证；纯 JVM 模块不得引入 `import android.`。
- 新增敏感能力（定位、联系人、日历、通知、通话记录、短信、相册、无障碍动作等）**默认 `sensitive = true`**，是否弹窗由「工具权限」设置决定；结果摘要落库沿用脱敏占位逻辑。
- 工具多起来后提示词不能膨胀：**设备工具 DIRECT 只留 4 个**（电量/网络/内存/设备信息），其余全部 `DEFERRED`，由 `tool_search` 按需激活。
- 缺失权限时不崩溃、不静默失败：统一返回「缺什么权限 + 去哪里开启」的引导文案。
- 不改数据表结构：`ToolStep` 字段不变（`toolName / argumentsSummary / command / resultSummary / status / durationMs / startedAt`），旧会话照常显示，新展示层是纯派生逻辑。
- 新增设置字段必须向后兼容旧 `settings_json`（缺省 = 默认值）。

---

## 2. Phase 0：修复 Root 状态丢失

### 2.1 原因定位

- `RootAccess.cached / workingSu` 只存在**进程内存**（`RootAccess.kt`）：应用被杀、系统回收或重启后回到 `UNKNOWN`。
- `ChatViewModel.rootState` 仅在构造时读一次 `RootAccess.cachedState()`；`PermissionCenter` 与 `CapabilityGate.ROOT_SHELL` 都依赖这个缓存 → 重启后权限中心显示「未检测」、能力页显示 Root 不可用、`root_command` 需要重新检测甚至重新弹 su 授权。
- `RootAccess.check()` 的结果没有持久化；`RootAccess.run()` 遇到授权被撤销/找不到 su 时也不会更新缓存状态，可能出现「缓存 GRANTED 但实际失败」。
- 权限中心等待 Root 授权超时后状态会被改成 `TIMEOUT`，之后没有自动恢复。

### 2.2 修复方案

| 项 | 改动 |
|---|---|
| 新增 `RootStateStore`（`vapor-android`） | SharedPreferences（`vapor_root`）保存 `state`、`suPath`、`checkedAt`；json 编解码，读取失败回退 `UNKNOWN` |
| `RootAccess` | 新增 `bind(context)`：恢复内存缓存（`cached` / `workingSu`）；`check()`、`run()` 结果统一走 `update(state, su)` 同时写内存与持久化 |
| `run()` 失败回写 | su 启动失败/退出码异常/输出无权限时：标记 `DENIED` 或 `UNAVAILABLE` 并持久化；`workingSu` 失效时清空并重探测一次 |
| 冷启动行为 | 启动后直接使用持久化的 `GRANTED`（显示「已授权 · 上次验证 hh:mm」），不主动弹 su；首次调用 Root 工具或点「重新检测」时再验证 |
| 权限中心 / 能力页 | 状态文案带「上次验证时间」；`ChatViewModel.rootState` 每次读取 `RootAccess.cachedState()`，`checkRoot()` 结果即写即存 |
| 测试 | `RootStateSnapshot` 编解码单测；`DeviceLogicTest` 补状态迁移用例（GRANTED→DENIED→UNKNOWN 兜底） |

**验收**：Root 授权后杀掉进程重开 → 权限中心仍显示「已授权」，`root_command` 直接可用；撤销授权后调用一次即转为「未授权」并给出去授权的引导。

---

## 3. 第一部分：新增 Android 工具（42 个）

### 3.1 架构调整

| 项 | 现状 | 调整 |
|---|---|---|
| `DeviceTools.kt`（518 行，11 个工具） | 单文件 | 拆为 Facade + 分类文件：`SystemTools.kt` / `AppTools.kt` / `ActionTools.kt` / `MediaTools.kt` / `PersonalTools.kt` / `AccessibilityActionTools.kt`，`DeviceTools.all()` 汇总 |
| `DeviceCapability`（9 项） | 只覆盖现有能力 | 扩到 **23 项**：新增 `SYSTEM_INFO`、`AUDIO`、`TORCH`、`WRITE_SETTINGS`、`INTENTS`、`POST_NOTIFICATION`、`LOCATION`、`CALENDAR`、`CONTACTS`、`CALL_LOG`、`SMS`、`MEDIA_LIBRARY`、`NOTIFICATIONS`、`ACCESSIBILITY_ACTIONS` |
| `DeviceTool` | `tool / capability / group / exposure / sensitive / tier` | 增加 `grantable: Boolean`：可授权能力（运行时权限 / 特殊权限 / 无障碍 / Root）的工具**始终注册**，执行时动态校验并返回引导 |
| `CapabilityGate` | 9 个分支 | 补齐 14 个新能力判定（服务/权限/监听连接/特殊访问） |
| 注册策略（`ChatViewModel`） | NORMAL 工具不可用就不注册 | `grantable = true` 的工具始终注册；其余保持「不可用不注册」 |
| `DeviceLogic`（纯 JVM 可测） | 命令校验/URL/截断/字节格式化 | 新增时间范围解析、结果摘要、格式化的纯函数与单测 |

### 3.2 工具清单（42 个）

> 「审批」= 默认 `sensitive = true`（按需确认模式下弹窗；可在工具权限设置里放宽）；「暴露」= DIRECT 常驻 / DEFERRED 延迟激活。

#### A. 系统信息（group = `system`，普通权限，9 个）

| 工具名 | 中文名 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|
| `get_memory_status` | 内存状态 | RAM 总量 / 可用 / 使用率、是否低内存 | DIRECT | 否 |
| `get_cpu_info` | CPU 信息 | 核心数、ABI、各核频率范围、/proc/cpuinfo 摘要 | DEFERRED | 否 |
| `get_screen_info` | 屏幕信息 | 分辨率、密度、刷新率、亮度、字体缩放 | DEFERRED | 否 |
| `get_wifi_info` | Wi-Fi 详情 | 本机 IPv4、链路速率、信号强度、是否 VPN；SSID 取不到时说明原因 | DEFERRED | 否 |
| `get_uptime` | 运行时长 | 开机时长、时区、语言区域、当前时间 | DEFERRED | 否 |
| `list_sensors` | 传感器列表 | 设备具备的传感器名称与类型 | DEFERRED | 否 |
| `get_thermal_status` | 温度状态 | PowerManager 热状态等级（无/轻/中/重…）+ 说明 | DEFERRED | 否 |
| `get_graphics_info` | 图形信息 | GPU 渲染器、OpenGL ES 版本、设备配置 | DEFERRED | 否 |
| `get_network_traffic` | 流量统计 | 开机以来 Wi-Fi / 移动网络收发字节数、当前是否在用流量 | DEFERRED | 否 |

#### B. 应用（group = `apps`，4 个，原有 `list_apps` / `open_app` 保留）

| 工具名 | 中文名 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|
| `get_app_info` | 应用详情 | 按包名/应用名查版本、安装/更新时间、APK 大小、targetSdk | DEFERRED | 否 |
| `list_packages` | 应用包列表 | 全部已安装包（含未启动器应用）：包名、版本、是否系统应用，可筛选/限量 | DEFERRED | 否 |
| `get_app_permissions` | 应用权限 | 查看某应用申请的权限列表（危险权限标注） | DEFERRED | 否 |
| `open_app_settings` | 应用设置页 | 打开某应用的应用详情设置页（ACTION_APPLICATION_DETAILS_SETTINGS） | DEFERRED | 是 |

#### C. 系统操作 / Intent（group = `actions`，9 个）

| 工具名 | 中文名 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|
| `open_settings` | 打开系统设置 | wifi / bluetooth / display / battery / storage / sound / location / accessibility / notification / apps / home / write_settings 等设置页（白名单 key） | DEFERRED | 是 |
| `share_text` | 分享文本 | ACTION_SEND 系统分享面板（文本 + 可选标题） | DEFERRED | 是 |
| `dial_number` | 打开拨号盘 | ACTION_DIAL 预填号码（不拨出，无需通话权限） | DEFERRED | 是 |
| `compose_sms` | 打开短信编辑 | ACTION_SENDTO `smsto:` 预填号码与正文（不直接发送） | DEFERRED | 是 |
| `send_email` | 写邮件 | ACTION_SENDTO `mailto:` 预填收件人/主题/正文（不直接发送） | DEFERRED | 是 |
| `create_calendar_event` | 新建日历事件 | ACTION_INSERT 打开日历新建并预填标题/时间/地点（免日历权限） | DEFERRED | 是 |
| `set_alarm` | 设置闹钟 | ACTION_SET_ALARM 打开闹钟新建并预填时间/标签（免权限） | DEFERRED | 是 |
| `set_timer` | 设置定时器 | ACTION_SET_TIMER 启动系统时钟倒计时（duration / minutes / seconds，可选标签，默认跳过确认界面） | DEFERRED | 是 |
| `open_map` | 打开地图 | `geo:` URI 搜索地点或导航到坐标（调起地图 App） | DEFERRED | 是 |
| `post_notification` | 发送通知 | 发一条本地通知（标题/正文），用于提醒用户；需通知权限（13+） | DEFERRED | 否 |

#### D. 声音与硬件（group = `media`，6 个）

| 工具名 | 中文名 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|
| `get_volume_status` | 音量状态 | 媒体/铃声/闹钟/通话音量、静音与振动模式 | DEFERRED | 否 |
| `set_volume` | 设置音量 | 设置某音频流音量（0-100%）或静音（MODIFY_AUDIO_SETTINGS 普通权限） | DEFERRED | 是 |
| `vibrate` | 震动 | 按指定毫秒/节奏震动一次（VIBRATE） | DEFERRED | 否 |
| `toggle_torch` | 手电筒 | 开/关/切换手电筒（无闪光灯返回不可用） | DEFERRED | 否 |
| `set_brightness` | 设置亮度 | 调整屏幕亮度 0-100%（需「修改系统设置」特殊授权，未授权返回引导） | DEFERRED | 是 |

#### E. 网络诊断（group = `network`，1 个）

| 工具名 | 中文名 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|
| `network_diagnose` | 网络诊断 | DNS 解析耗时、TCP 连通性/延迟（默认 1.1.1.1:443 等可指定主机与端口） | DEFERRED | 否 |

#### F. 个人数据（group = `personal`，7 个，运行时权限 / 特殊授权，`grantable = true`）

| 工具名 | 中文名 | 所需授权 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|---|
| `get_location` | 获取位置 | 运行时 `ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION` | 最后已知位置 + 单次定位刷新，返回经纬度/精度/时间；超时回退最后已知位置 | DEFERRED | 是 |
| `list_calendar_events` | 查询日历 | 运行时 `READ_CALENDAR` | 查询指定时间范围（默认今天起 7 天）事件：标题/起止/地点 | DEFERRED | 是 |
| `search_contacts` | 搜索联系人 | 运行时 `READ_CONTACTS` | 按姓名/号码关键字查联系人姓名与号码（限量） | DEFERRED | 是 |
| `list_notifications` | 读取通知 | 通知使用权（`NotificationListenerService`，系统设置开启） | 当前通知：应用、标题、正文摘要、时间（过滤本应用） | DEFERRED | 是 |
| `list_call_logs` | 通话记录 | 运行时 `READ_CALL_LOG` | 最近 N 条通话：号码/联系人、类型（来电/去电/未接）、时间、时长；可按号码筛选 | DEFERRED | 是 |
| `list_photos` | 最近照片 | 运行时 `READ_MEDIA_IMAGES`（≤32 为 `READ_EXTERNAL_STORAGE`） | MediaStore 最近照片：文件名、尺寸、时间、大小；可按时间范围/关键字筛选 | DEFERRED | 是 |
| `list_sms` | 读取短信 | 运行时 `READ_SMS` | 最近短信（默认 20 条）：发件人、时间、正文摘要；可按号码/关键词过滤 | DEFERRED | 是 |

#### G. 无障碍动作（group = `accessibility`，6 个，`tier = ACCESSIBILITY`，复用现有服务）

| 工具名 | 中文名 | 作用 | 暴露 | 审批 |
|---|---|---|---|---|
| `click_text` | 点击文字 | 按文本/描述/资源 id 查找控件并 ACTION_CLICK；多命中返回候选列表不硬点 | DEFERRED | 是 |
| `tap_coordinates` | 点击坐标 | 在屏幕 (x, y) 执行一次点击手势（dispatchGesture） | DEFERRED | 是 |
| `global_action` | 系统导航 | 返回 / 主页 / 最近任务 / 下拉通知栏 / 快捷设置 / 锁屏（白名单） | DEFERRED | 是 |
| `swipe_screen` | 滑动屏幕 | 上/下/左/右滑或滚动一屏（固定安全参数，可调距离比例） | DEFERRED | 是 |
| `set_input_text` | 输入文字 | 向当前焦点输入框写入文本（ACTION_SET_TEXT） | DEFERRED | 是 |
| `take_screenshot` | 截屏 | 无障碍 takeScreenshot（API 30+），存到应用缓存；返回路径与尺寸，结果敏感 | DEFERRED | 是 |

> **不纳入**（仅备注）：媒体播放控制（ROM 差异大）、自动开关 Wi‑Fi/蓝牙（系统限制）、通用文件读写（分区存储需 SAF 交互）、直接发短信/拨号（改为调起系统界面确认）。

### 3.3 权限与授权接入

- **Manifest（vapor-android）**：新增 `ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION`、`READ_CALENDAR`、`READ_CONTACTS`、`READ_CALL_LOG`、`READ_SMS`、`READ_MEDIA_IMAGES`、`READ_EXTERNAL_STORAGE(maxSdk=32)`、`MODIFY_AUDIO_SETTINGS`、`WRITE_SETTINGS`（特殊）；新增 `NotificationListenerService` 服务声明（`BIND_NOTIFICATION_LISTENER_SERVICE`）；`queries` 补 `tel:`、`smsto:`、`mailto:`、`geo:`、`ACTION_SET_ALARM`。
- **运行时权限申请**：`ManagedAction` 增加 `REQUEST_PERMISSIONS`（一组权限）、`OPEN_NOTIFICATION_LISTENER_SETTINGS`、`OPEN_WRITE_SETTINGS`（`ACTION_MANAGE_WRITE_SETTINGS`）；`PermissionCenterScreen` 增加 `RequestMultiplePermissions` launcher；授权返回后自动刷新。
- **权限中心条目**：普通 Tab 增加 内存/CPU/屏幕/音频/手电筒/亮度/网络诊断/定位/日历/联系人/通话记录/短信/相册/通知发布/通知读取 等条目（需要授权的带「去授予 / 去开启」）；无障碍 Tab 增加「无障碍动作（点击/滑动/输入/截屏）」说明；三级 Tab 结构不变。
- **能力判定 `CapabilityGate`**：每个新能力返回 `CapabilityStatus`（可用/不可用 + 中文原因 + tier），能力页与权限中心自动列出。
- **执行期兜底**：每个工具执行前校验权限/服务，缺失返回统一文案（如「缺少定位权限：请到 设置 → 编排 → 权限与能力 → 普通 → 获取位置 点『去授予』」）。

### 3.4 暴露策略

- **DIRECT（常驻）**：`get_time`、`get_device_info`、`get_battery_status`、`get_network_status`、`get_memory_status`、`web_search`、`web_fetch`。
- **DEFERRED（其余全部）**：`get_storage_status` 改为延迟；42 个新工具全部延迟；`list_apps` / `run_command` / `root_command` / `roll_dice` 保持延迟。
- **`tool_search` 可检索性**：新工具 description 写清「做什么 + 中文关键词」（如 `获取当前位置坐标… / location / gps / 定位`），中英文关键词都能命中；编排页搜索同步支持中文名。

---

## 4. 第二部分：工具调用权限控制（默认按需确认，可切「无需确认」）

### 4.1 设置模型（`VaporSettings`）

```kotlin
@Serializable
data class ToolApprovalSettings(
    /** ASK = 按需确认（默认）；AUTO = 无需确认 */
    val mode: String = ToolApprovalMode.ASK.name,
    /** 在 ASK 模式下仍然免确认的工具名（逐工具放宽） */
    val autoApprovedTools: Set<String> = emptySet(),
)
```

- `VaporSettings` 增加 `val toolApproval: ToolApprovalSettings = ToolApprovalSettings()`；旧 JSON 缺失时取默认值；`normalized()` 把非法 mode 收敛到 `ASK`。
- 决策纯函数（可单测）：
  ```kotlin
  fun shouldConfirmApproval(settings: ToolApprovalSettings, toolName: String): Boolean =
      settings.mode != ToolApprovalMode.AUTO.name && toolName !in settings.autoApprovedTools
  ```

### 4.2 运行时接入

- `ChatViewModel` 的 `ApprovalGate` 改为：
  ```kotlin
  approvalGate = ApprovalGate { request ->
      if (!shouldConfirmApproval(settings.toolApproval, request.toolName)) true
      else requestApproval(request)
  }
  ```
- 实时读取 `settings`（每轮设置变更后 `settings = store.load()`）；运行中设置页禁用，改动在下一轮生效。
- 拒绝/取消行为不变（block + reason）；`pendingApproval` 的取消清理逻辑保持。
- **边界说明**（写进设置页文案）：此开关只控制**应用内审批弹窗**；系统级运行时权限、Root 的 su 授权、无障碍与通知监听仍由系统管控。

### 4.3 设置页「工具权限」二级页（新增 `ToolApprovalSettingsScreen.kt`）

入口：设置 →「工具权限」（放在「对话」分组上方，图标用盾牌/锁），摘要显示当前模式（`按需确认 · 12 个敏感工具` / `无需确认`）。

页面内容：
1. **调用确认模式**（单选/分段）：`按需确认`（默认，敏感工具每次调用前弹窗）/ `无需确认`（全部直接执行）。
   - 切换到「无需确认」时弹 `VaporConfirmDialog` 二次确认：「关闭后，Root 命令、定位、联系人、短信、无障碍点击等敏感工具将不再询问，确定切换？」
2. **逐工具确认开关**：列出所有 `sensitive = true` 的工具（按分组，中文名 + 工具名），右侧开关「调用前确认」；关闭即加入 `autoApprovedTools`。全局为「无需确认」时整组置灰并提示「全局已设为无需确认」。
3. 底部说明文案：当前模式影响范围、系统级权限不受影响、随时可切回。

### 4.4 审批弹窗优化（随工具显示一起做）

- 弹窗展示改用 `ToolPresentation`：中文工具名 + 分类徽章；参数以键值/单行摘要展示（不再是一行原始 JSON）；风险提示按 tier 显示（普通 / 无障碍 / Root）。
- 按钮保留「拒绝 / 允许」；可加「本会话内允许该工具」快捷项（可选实现）。

### 4.5 测试

- `ToolApprovalSettingsTest`：旧 JSON 无字段 → 默认 ASK；mode 非法值归一化；`shouldConfirmApproval` 对 ASK / AUTO / 工具豁免三种情况；设置存取往返。

---

## 5. 第三部分：工具显示界面优化

### 5.1 现状问题（对应代码）

| # | 问题 | 位置 |
|---|---|---|
| 1 | 工具行标题用参数摘要顶替工具名（如 `web_search` 只剩「上海天气」），两种形态不一致 | `WorkCallRow.kt` `CallHeaderRow` |
| 2 | 中文名/图标映射三套各写各的（`toolDisplayName` / `toolVisual` / `orchestrationToolIcon`），新工具只能显示英文名 + 默认扳手图标 | `WorkModels.kt`、`OrchestrationScreen.kt` |
| 3 | 完成后不显示耗时；仅运行中且 ≥3 秒才显示 | `WorkCallRow.kt` |
| 4 | 结论行 `verdictOf` 机械取「输出最后一行」：电池 5 行结果只剩「充电方式：未接入电源」 | `WorkCallRow.kt` `verdictOf` |
| 5 | 详情把参数原样 pretty JSON 展示；命令行/URL/键值不区分样式 | `WorkDetail.kt` `CallDetail` |
| 6 | 批次行只有「工具名 · N 次」+ 最新参数/失败数，看不到每条摘要与进度 | `WorkBatchRow.kt` |
| 7 | 头部运行中「第 N 步」实际是总调用数；完成态无耗时 | `WorkSection.kt` `WorkHeader` |
| 8 | 编排页/权限中心分组名与图标不统一（权限中心直接显示英文 group id） | `OrchestrationScreen.kt`、`PermissionCenterScreen.kt` |

### 5.2 目标形态

**统一元数据 `ToolPresentation`（新文件 `app/.../work/ToolPresentation.kt`）**

```kotlin
data class ToolUiSpec(
    val title: String,              // 中文名：get_memory_status -> 内存状态
    val category: ToolCategory,     // System / Apps / Actions / Media / Network / Personal / Accessibility / Shell / Root / Web / Time / Fun / Skill
    val glyph: ImageVector,         // 图标
    val argStyle: ArgStyle,         // KeyValue / Command / Url / Query / None
    val resultStyle: ResultStyle,   // Auto / Terminal / KeyValueList / Json
    val keywords: List<String>,     // 中文检索词（tool_search / 编排页搜索共用）
    val summaryRule: SummaryRule,   // 结果一句摘要的提取规则
)
```

- `specOf(toolName)` 未登记工具走兜底（snake_case 转可读名 + 通用图标）；`toolDisplayName` / `toolVisual` / `orchestrationToolIcon` 全部改读它，删重复映射。
- 单测：每个注册工具都有 spec；摘要规则对典型输出提取正确。

**时间线单条工具行（重做 `CallHeaderRow`）**

```
[图标]  内存状态 · 可用 3.2 GB          [成功✓]  0.4s  ⌄
        已用 6.1 GB（66%）· 可用 3.2 GB
```

- 第一行：中文工具名（主）+ `· 参数摘要`（弱化、单行省略），不再互相顶替。
- 第二行：按 `summaryRule` 提取的一句结论（优先关键指标行；失败取错误首行并标红）。
- 右侧：运行中实时秒数（从 1 秒起）；完成后显示 `durationMs`（<1s 如 `0.4s`，≥60s 如 `1m 20s`）。
- 保留折叠箭头、点击展开、三态节点。

**展开详情（重做 `CallDetail`）**

- 参数按 `argStyle`：`Command`（终端卡片，`$ 命令`）、`KeyValue`（键值两列，不再露花括号）、`Url`（链接样式 + 复制）、`None`（不渲染）。
- 结果按 `resultStyle`：`Terminal`（等宽终态框）、`KeyValueList`（键值对齐）、`Json`（自动缩进）、`Auto`（普通文本）。
- 保留标题栏复制、长按玻璃菜单、超 12 行折叠、横向滚动。

**批次行（重做 `BatchRow`）**

- 头部：`中文名 · N 次` + 运行中进度 `2/5` / 失败数 + 总耗时；副行显示最近一次参数摘要或失败原因。
- 展开：紧凑子列表（序号 · 参数摘要 · 结果摘要 · 状态点 · 耗时），点击单条内联展开其参数/输出。
- 合并规则不动：相邻同名成批，顺序沿用已修复的 `mergeToolSteps`。

**工作过程头部（`WorkHeader` / `WorkTally`）**

- 运行中：`正在处理 · 已完成 k/N 步 · 当前：中文工具名 参数摘要`（修正「第 N 步」歧义）。
- 完成：`思考 1 次 · 调用 5 个工具 · 2 个失败 · 共 12.4 秒`（无对应项自动省略）。

**编排页 & 权限中心一致性**

- 图标/中文名读 `ToolPresentation`；分组中文名与排序：`system` 系统信息、`apps` 应用、`actions` 系统操作、`media` 声音与硬件、`network` 网络诊断、`personal` 个人数据、`accessibility` 无障碍、`shell` 终端、`root` Root、`web` 联网、`time` 时间、`fun` 娱乐、`skills` 技能。
- 编排页搜索支持中文名与 `keywords`；权限中心显示中文分组与中文名 + 等宽工具名。

---

## 6. 工作包与顺序

### Phase 0：Root 状态持久化修复

| 编号 | 工作包 | 交付 | 估时 |
|---|---|---|---|
| R1 | `RootStateStore` + `RootAccess` 持久化与失败回写 | SharedPreferences 存取、`bind(context)`、`check/run` 状态同步、`ChatViewModel`/权限中心读取 | 0.5h |
| R2 | 单测 + 文案 | 编解码/迁移用例；权限中心显示「上次验证时间」 | 0.5h |

### Phase 1：Android 工具扩充（42 个）

| 编号 | 工作包 | 交付 | 估时 |
|---|---|---|---|
| T1 | 能力层扩容与文件拆分 | `DeviceCapability` +14、`DeviceTool.grantable`、`CapabilityGate` 新分支、`DeviceTools` Facade + 6 个分类文件；`DeviceLogic` 纯函数 + 单测 | 1.5h |
| T2 | 系统信息 9 个工具 | 见 3.2 A 表 | 2h |
| T3 | 应用 4 + 操作 9 + 媒体 6 + 网络 1（20 个） | 见 3.2 B/C/D/E 表 | 3h |
| T4 | 个人数据 7 个 + 授权链路 | 见 3.2 F 表；`NotificationListenerService`；Manifest 权限/服务/queries；`PermissionCenter` 条目与 3 个新 `ManagedAction`；`PermissionCenterScreen` 多权限 launcher | 3h |
| T5 | 无障碍动作 6 个 | 见 3.2 G 表；`VaporAccessibilityService` 增加节点查找/手势/截屏 | 2h |
| T6 | 注册、暴露与测试 | `ChatViewModel` 注册规则、DIRECT 精简、description 中文关键词；`:vapor-android:test` | 1h |

### Phase 2：权限控制（审批模式）

| 编号 | 工作包 | 交付 | 估时 |
|---|---|---|---|
| P1 | 设置模型与决策函数 | `ToolApprovalSettings`、`shouldConfirmApproval`、`ToolApprovalSettingsTest` | 1h |
| P2 | 接入审批门 | `ChatViewModel` `ApprovalGate` 实时读取设置 | 0.5h |
| P3 | 设置页「工具权限」 | `ToolApprovalSettingsScreen.kt`：模式切换 + 二次确认弹窗 + 敏感工具逐项确认开关；设置首页入口 | 2h |

### Phase 3：工具显示界面优化

| 编号 | 工作包 | 交付 | 估时 |
|---|---|---|---|
| U1 | `ToolPresentation` 单一元数据 | 53+ 工具的中文名/图标/分类/样式/keywords/摘要规则 + 兜底 + 单测；三处映射统一改读 | 2h |
| U2 | 时间线工具行重构 | 标题=中文名+参数摘要、结论按规则、完成耗时、失败标红 | 1.5h |
| U3 | 详情区重构 | 参数类型渲染 + 结果样式渲染、折叠/复制保留 | 1.5h |
| U4 | 批次行优化 | 进度/失败数/总耗时 + 逐条摘要 + 单条内联展开 | 1h |
| U5 | 头部统计修正 | 「已完成 k/N 步」、完成态耗时与失败统计 | 0.5h |
| U6 | 编排页 & 权限中心一致性 | 图标/中文分组/中文搜索；权限中心不显示英文 group id | 1h |
| U7 | 审批弹窗优化 | 中文名 + 键值参数 + tier 风险提示（复用 U1） | 0.5h |
| U8 | 验证与文档 | 摘要规则/耗时格式/兜底单测、`:app:testDebugUnitTest`、README/PLAN 更新 | 1h |

## 7. 验收标准

- 设备工具 11 → **53**；总注册工具约 61；`:vapor-android:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:assembleDebug` 全绿。
- 权限中心可逐项授予运行时/特殊权限并实时反映；未授权调用返回引导文案；所有敏感工具走审批。
- **权限控制**：默认按需确认（敏感工具弹窗）；设置 → 工具权限 可切换「无需确认」（带二次确认）并对单个工具关闭确认；重启后设置保持；切换后下一轮生效。
- **Root**：已授权状态跨进程保持，权限中心显示上次验证时间；撤销后调用一次即识别。
- **显示**：单行/批次/展开三种视图都能读出「工具名、参数、结果、状态、耗时」；新工具无需额外 UI 代码即显示中文名和图标；多步调用顺序保持时间顺序（`ToolStepMergeTest` 回归）。
- **真机清单**：每类工具至少一条用例；Root 杀掉进程重开验证；审批模式切换验证；多工具长回答的时间线视觉检查。

## 8. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| ROM 差异（手电筒/截屏/通知监听/定位/TTS/无障碍手势） | 个别工具失败 | 先能力判定 + 运行时兜底；真机逐项验证 |
| 42 个工具让提示词变长/模型选错 | 质量下降 | DIRECT 只留 4 个设备工具，其余 DEFERRED；description 带中英文关键词 |
| 运行时权限被拒 | 工具报错 | `grantable` 始终注册，执行时返回引导；权限中心一键去授予 |
| 无障碍动作 / 短信 / 通话记录误操作或隐私 | 风险高 | 全部默认敏感逐次确认；设置页切「无需确认」有二次确认 + 风险文案；日志不落原文 |
| 无需确认模式被误开 | 高权限工具无提示执行 | 默认 ASK；切换需二次确认；设置首页摘要常显当前模式 |
| Root 持久化状态过时 | 显示已授权但实际不可用 | 仅作为显示缓存，不当作授权凭证；首次调用失败即回写并重探测 |
| 时间线改版破坏布局/手势 | 回归 | 只改 `work/` 展示层与 `ToolPresentation`，不动 `ToolStep` 结构与合并逻辑；单测 + 手动清单 |
| 权限回归 | 工具与权限声明不一致 | 按 `docs/PERMISSIONS.md` 的新增权限清单逐项核对；跑 `:vapor-android:testDebugUnitTest` |