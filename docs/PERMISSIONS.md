# Vapor 权限与能力文档

> 适用版本：`0.1.0`｜更新：2026-12-28
> 涉及代码：`vapor-android`（`DeviceTool.kt`、`CapabilityGate.kt`、`PermissionCenter.kt`、`RootAccess.kt`、`RootStateStore.kt`、`PermissionAutoRestore.kt`、`VaporAccessibilityService.kt`、`VaporNotificationListenerService.kt`、`AndroidManifest.xml`）与 `app`（`PermissionCenterScreen.kt`、`ToolApprovalSettingsScreen.kt`、`PrivacyScreen.kt`、`PrivacyVaultStore.kt`、`SettingsStore.kt`、`ChatViewModel.kt`、`ChatPersistence.kt`）及 `vapor-core`（`privacy/PrivacyRedactor.kt`、`VisionCapability.kt`）。

本文说明 Vapor 的权限模型、每一级能力如何判定与授权、工具调用审批如何生效、Root/无障碍状态如何持久化与恢复，以及新增权限时的改动清单。

---

## 1. 模型总览：两条互相独立的线

| 线 | 回答的问题 | 由谁控制 | 默认行为 |
|---|---|---|---|
| **能力可用性（Capability）** | 这台设备现在能不能做这件事？系统权限/服务是否就绪？ | 系统授权 + `CapabilityGate` 判定 + 权限中心引导 | 不可用就不执行，返回「缺什么 + 去哪开」的引导；不可授权的普通能力不注册工具 |
| **调用审批（Approval）** | 这次工具调用要不要先问用户？ | 工具的 `sensitive` 标记 + 设置 → 安全 → 隐私 → 工具调用审批 | 敏感工具默认每次弹窗确认；可切「无需确认」或逐工具豁免 |

> **统一入口**：隐私与审批在 **设置 → 安全 → 隐私**（`PrivacyScreen.kt`），页内两块：① 本地去敏（默认开启，发给模型前把手机号 / 地址 / 证件 / 密钥等替换为 `⟦类型_n⟧` 占位符，本机还原；规则、类别、L3、自定义屏蔽词与映射表都在这里管理）；② 工具调用审批。系统级授权独立在 **设置 → 安全 → 权限**（`PermissionCenterScreen.kt`，按 普通 / 无障碍 / Shizuku / Root 四个 Tab 展示，含各层级工具开关）。MCP（外部工具管理 / 被外部调用）在 **设置 → 能力 → MCP**（`McpSettingsScreen.kt`），其中「外部 MCP 调用」的访问档位与返回脱敏在「设置 → 安全 → 隐私 → 本地去敏」页底部。旧导航别名由 `VaporSelfControlLogic.settingsDepthForSection` 统一映射（`tool_approval` / `privacy` / `隐私` → 隐私页；`permissions` / `权限` / `权限与能力` → 权限页；`mcp` → MCP 页）。

代码里的落点：

- 能力模型：`vapor-android/.../DeviceTool.kt` 的 `PermissionTier`、`DeviceCapability`、`CapabilityStatus`、`DeviceTool`。
- 判定：`vapor-android/.../CapabilityGate.kt`。
- 权限中心数据：`vapor-android/.../PermissionCenter.kt`；界面：`app/.../PermissionCenterScreen.kt`。
- 审批：`vapor-orchestrator/.../Approval.kt`、`VaporOrchestrator.kt` 的 `approvalHook`；设置与弹窗：`SettingsStore.kt` 的 `ToolApprovalSettings`、`ToolApprovalSettingsScreen.kt`、`ChatViewModel.requestApproval`。

---

## 2. 权限分级（`PermissionTier`）

| 级别 | label | 含义 | 典型授权方式 | 典型能力 |
|---|---|---|---|---|
| `NORMAL` | 普通 | 安装时授予、运行时弹窗、系统「特殊访问权限」页或本机服务判定 | 安装即授予 / `REQUEST_PERMISSIONS` / 跳系统设置页 | 电池、网络、存储、剪贴板、应用列表、定位、联系人、短信、通知使用权等 |
| `ACCESSIBILITY` | 无障碍 | 需要用户在系统「无障碍」里手动开启 Vapor 服务 | 跳转 `ACTION_ACCESSIBILITY_SETTINGS`；Root 可用时自动回写 | `read_screen`、`click_text`、`tap_coordinates`、`swipe_screen`、`set_input_text`、`global_action`、`take_screenshot` |
| `SHIZUKU` | Shizuku | 通过 Shizuku（无线调试或 Root 启动）授权，免 Root 获得 ADB 级能力 | 安装并启动 Shizuku 后在权限中心授权 Vapor | ADB 级 shell / 系统设置等能力（Shizuku 可用时） |
| `ROOT` | Root | 设备已 Root 且在 su 弹窗中允许 Vapor | 权限中心「检测 Root」触发 `su` | `root_command`、`system_settings` 写入、`display_*` 虚拟屏 |

分级只用于**归类展示与授权成本排序**（权限中心按这四级分 Tab），不是一道独立的门；真正的门是每个工具声明的 `capability` 对应的 `CapabilityGate.status(...)` 判定。

---

## 3. 能力清单（`DeviceCapability`，27 项）

`CapabilityGate.status(capability)` 是唯一判定入口；返回 `CapabilityStatus(capability, available, detail, tier)`。`available` 决定工具是否注册/是否可执行，`detail` 直接展示在权限中心和工具错误里。

| 能力 | 级别 | 判定依据 | 关联工具（示例） |
|---|---|---|---|
| `BATTERY` | 普通 | `BatteryManager` 服务存在 | `get_battery_status` |
| `NETWORK` | 普通 | 已授予 `ACCESS_NETWORK_STATE` | `get_network_status`、`network_diagnose` |
| `STORAGE` | 普通 | `StatFs` 可读内部存储 | `get_storage_status` |
| `CLIPBOARD` | 普通 | `ClipboardManager` 服务存在（前台可读写） | `clipboard_read`、`clipboard_write` |
| `APPS` | 普通 | `PackageManager` 可用（`QUERY_ALL_PACKAGES`） | `list_apps`、`get_app_info`、`list_packages`、`get_app_permissions` |
| `LAUNCH` | 普通 | 能解析 `VIEW https://example.com` 的浏览器 | `open_app`、`open_url` |
| `SHELL` | 普通 | `/system/bin/sh` 存在（只读白名单命令） | `run_command` |
| `SYSTEM_INFO` | 普通 | 恒为可用 | `get_device_state`、`get_memory_status`、`get_cpu_info`、`get_screen_info`、`get_wifi_info`、`get_uptime`、`list_sensors`、`get_thermal_status`、`get_graphics_info`、`get_network_traffic` |
| `AUDIO` | 普通 | `AudioManager` 服务存在（`MODIFY_AUDIO_SETTINGS` / `VIBRATE`） | `get_volume_status`、`set_volume`、`vibrate` |
| `MICROPHONE` | 普通 | `RECORD_AUDIO` 运行时权限 | 输入区语音识别 / 录音（非 `vapor-android` 工具） |
| `TORCH` | 普通 | 设备有 `FEATURE_CAMERA_FLASH` | `toggle_torch` |
| `WRITE_SETTINGS` | 普通 | `Settings.System.canWrite(context)` | `set_brightness` |
| `SYSTEM_SETTINGS` | Root（adb 授权时按普通可用） | 已授予 `WRITE_SECURE_SETTINGS`，或已获 Root | `system_settings`（写白名单设置项，如省电模式） |
| `INTENTS` | 普通 | 恒为可用 | `open_settings`、`open_app_settings`、`share_text`、`dial_number`、`compose_sms`、`send_email`、`create_calendar_event`、`set_alarm`、`set_timer`、`open_map` |
| `POST_NOTIFICATION` | 普通 | Android 13+ 需通知已开启（`areNotificationsEnabled`）；以下恒可用 | `post_notification` |
| `LOCATION` | 普通 | `ACCESS_FINE_LOCATION` 或 `ACCESS_COARSE_LOCATION` 任一已授予 | `get_location` |
| `CALENDAR` | 普通 | `READ_CALENDAR` 已授予 | `list_calendar_events` |
| `CONTACTS` | 普通 | `READ_CONTACTS` 已授予 | `search_contacts` |
| `CALL_LOG` | 普通 | `READ_CALL_LOG` 已授予 | `list_call_logs` |
| `SMS` | 普通 | `READ_SMS` 已授予 | `list_sms` |
| `MEDIA_LIBRARY` | 普通 | Android 13+ `READ_MEDIA_IMAGES`，否则 `READ_EXTERNAL_STORAGE` | `list_photos` |
| `NOTIFICATIONS` | 普通 | `VaporNotificationListenerService.isEnabled(context)` | `list_notifications` |
| `ACCESSIBILITY_SCREEN` | 无障碍 | 无障碍服务已开启（`isEnabled`） | `read_screen` |
| `ACCESSIBILITY_ACTIONS` | 无障碍 | 无障碍服务已开启（`isEnabled`；`detail` 区分是否已连接） | `click_text`、`tap_coordinates`、`swipe_screen`、`set_input_text`、`global_action`、`take_screenshot`、`screenshot`（截图并保存，主屏来源；虚拟屏来源另需 `VIRTUAL_DISPLAY`） |
| `ROOT_SHELL` | Root | `RootAccess.cachedState() == GRANTED` | `root_command` |
| `BUILTIN_BROWSER` | 普通 | 内置浏览器驱动 `BuiltinBrowser.driver?.available == true` | 13 个 `browser_*` 工具 |
| `VIRTUAL_DISPLAY` | Root | Root 已授权；`detail` 附带本机可用座位数 | `display_open_app`、`display_screenshot`、`display_tap`、`display_swipe`、`display_text`、`display_key`、`display_list`、`display_present`、`display_close` |

**工具注册过滤**（`ChatViewModel` 的 `ToolRegistry.apply`）：

```kotlin
deviceTools.forEach { device ->
    if (device.grantable || device.tier != PermissionTier.NORMAL || deviceGate.isAvailable(device.capability)) {
        register(device.tool, group = device.group, exposure = device.exposure, sensitive = device.sensitive)
    }
}
```

- 普通且不可授权的工具：能力不可用就不注册，模型看不到。
- 可授权能力（`grantable = true`，如运行时权限、无障碍、Root、系统设置）以及无障碍/Root 级别工具：**始终注册**，执行体内部再判定并返回引导文案。
- 内置浏览器与虚拟屏等工具会在每轮 `prepareNextTurnWithContext` 中按可见工具变化动态同步给模型。

---

## 4. 权限中心（`PermissionCenter` + `PermissionCenterScreen`）

### 4.1 数据结构

```kotlin
enum class ManagedAction { NONE, REQUEST_PERMISSIONS, OPEN_ACCESSIBILITY_SETTINGS,
    OPEN_NOTIFICATION_LISTENER_SETTINGS, OPEN_WRITE_SETTINGS, CHECK_ROOT,
    RESTART_ACCESSIBILITY, CHECK_SHIZUKU }

data class ManagedPermission(
    val id: String, val label: String, val tier: PermissionTier,
    val granted: Boolean?,          // true 已获得 / false 未获得 / null 尚未检测（如 Root 未检测、超时）
    val statusText: String, val detail: String, val action: ManagedAction,
    val actionLabel: String?, val permissions: List<String>, // 运行时权限列表
    val unlockSummary: String = "", // 解锁后能做什么：一句人话说明（卡片标题下方）
    val unlocks: List<String> = emptyList(), // 解锁的具体能力标签（已解锁=蓝底✔，未解锁=灰底锁）
)
```

`PermissionCenter.snapshot(rootState)` 汇总所有条目，`PermissionCenterScreen` 用**可视化**方式展示「权限能解锁什么能力」：

- **权限阶梯（顶部切换条）**：普通 / 无障碍 / Shizuku / Root 四个并排磁贴，含级别图标、名称与 `已解锁/总数` 计数（全部解锁时计数变绿）；点击切换级别，同时充当进度可视化。
- **本级总览卡**：动画进度环（已解锁百分比）+ 级别说明 + 能力矩阵（一项权限一格：蓝色已解锁 / 灰色待解锁 / 橙色待检测）+ 图例（已解锁 N · 待解锁 N · 待检测 N）。
- **权限卡片**：前导图标（已解锁主色浅底，未解锁灰底）+ `label` + `unlockSummary` + 状态徽标（绿点已解锁 / 灰点未解锁 / 橙点待检测或检测中）；下面用 `FlowRow` 排布 `unlocks` 能力标签；未解锁时显示 `detail` 开启指引，可操作项在卡片右下角给出主色胶囊按钮（已解锁时退化为文字按钮）。
- 可操作项点击执行 `runAction`（发运行时权限请求、跳系统页、`viewModel.checkRoot()` / `restartAccessibility()` / `checkShizuku()`）。
- 顶部「刷新」调用 `viewModel.refreshPermissions()` 刷新状态；若 Root 已授权且无障碍被清掉，顺带自动回写。
- 新增文案已补齐英文 / 繁體中文 / 日本語 / 한국어 / Español 五份词典（`VaporStrings*Part16/17.kt`）；进度图例使用模板词条 `已解锁 {}` / `待解锁 {}` / `待检测 {}`。
- 约定：每个新增权限条目都要同时填写 `unlockSummary` 与 `unlocks`（见 §8 操作清单），否则卡片只剩权限名，失去「哪些能力被锁着」的可视化信息。

### 4.2 清单条目（按出现顺序）

**普通 Tab（`tier = NORMAL`）**

| id | label | 判定来源 | 操作 |
|---|---|---|---|
| `battery` / `network` / `storage` / `clipboard` / `apps` / `launch` / `shell` / `system_info` / `audio` / `torch` / `intents` | 电池状态、网络状态、存储状态、剪贴板读写、应用列表、打开应用/链接、本机只读命令、系统信息、声音与振动、手电筒、系统操作/跳转 | 对应 `CapabilityGate` | 无动作，仅展示可用状态 |
| `write_settings` | 修改系统设置 | `WRITE_SETTINGS` 能力 | `OPEN_WRITE_SETTINGS` → `ACTION_MANAGE_WRITE_SETTINGS`（带 package URI） |
| `post_notification` | 发送通知 | `POST_NOTIFICATION` 能力 | 未授予且 API 33+ 时 `REQUEST_PERMISSIONS`（`POST_NOTIFICATIONS`） |
| `microphone` | 麦克风 | `RECORD_AUDIO` | `REQUEST_PERMISSIONS` |
| `location` | 定位 | 精细或粗略定位任一 | `REQUEST_PERMISSIONS`（`ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION`） |
| `calendar` | 日历读取 | `READ_CALENDAR` | `REQUEST_PERMISSIONS` |
| `contacts` | 通讯录读取 | `READ_CONTACTS` | `REQUEST_PERMISSIONS` |
| `call_log` | 通话记录读取 | `READ_CALL_LOG` | `REQUEST_PERMISSIONS` |
| `sms` | 短信读取 | `READ_SMS` | `REQUEST_PERMISSIONS` |
| `media_library` | 相册读取 | `READ_MEDIA_IMAGES`（API 33+）或 `READ_EXTERNAL_STORAGE` | `REQUEST_PERMISSIONS` |
| `notification_listener` | 通知使用权 | `VaporNotificationListenerService.isEnabled` | `OPEN_NOTIFICATION_LISTENER_SETTINGS` → `ACTION_NOTIFICATION_LISTENER_SETTINGS` |

**无障碍 Tab**

| id | label | 判定 | 操作 |
|---|---|---|---|
| `accessibility` | 无障碍服务 | `VaporAccessibilityService.isEnabled(context)`；`statusText` 区分「已开启 / 已开启·待连接 / 未开启」 | `OPEN_ACCESSIBILITY_SETTINGS` → `ACTION_ACCESSIBILITY_SETTINGS` |

**Root Tab**

| id | label | 判定 | 操作 |
|---|---|---|---|
| `system_settings` | 系统设置项读写 | `SYSTEM_SETTINGS` 能力（`WRITE_SECURE_SETTINGS` 或 Root 任一可用），条目按 Root 级别归类展示 | 不可用时 `CHECK_ROOT`（检测 Root） |
| `root` | Root 授权 | `RootAccess.cachedState()` 状态机（§6）；`detail` 附上次验证时间与持久化说明 | `CHECK_ROOT`（重新检测，会拉起 su 授权弹窗） |

> 注意：`system_settings` 在 `PermissionCenter` 中归入 Root Tab，但 `CapabilityGate` 在已授予 `WRITE_SECURE_SETTINGS` 时按普通可用返回 `true`，此时无需 Root。

---

## 5. Manifest 权限与服务声明

### 5.1 `app/src/main/AndroidManifest.xml`

| 声明 | 用途 |
|---|---|
| `INTERNET` | 模型请求、联网搜索、内置浏览器 |
| `ACCESS_LOCAL_NETWORK` | Android 17（API 37）起访问本机回环转发 / 局域网地址（如模拟器宿主机 `10.0.2.2`、本地模型服务）所需的运行时权限；`MainActivity.onCreate` 在 API 37+ 未授予时调用 `requestPermissions`，也可用 `adb shell pm grant studio.unl.vapor android.permission.ACCESS_LOCAL_NETWORK` 预先授予 |
| `VIBRATE` | 流式输出触感反馈 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC` | `AgentRunService` 运行期间前台保活（`foregroundServiceType="dataSync"`） |
| `POST_NOTIFICATIONS` | Android 13+ 显示前台运行通知与 `post_notification` 工具 |
| `RECORD_AUDIO` | 输入区语音识别 / 录音 |
| `WRITE_SECURE_SETTINGS`（`tools:ignore="ProtectedPermissions"`） | 通过 adb `pm grant` 授予后让 `system_settings` 免 Root 写入白名单项；未授予时回退 Root |

`<application android:allowBackup="false">`：禁用系统备份/迁移，避免密钥与数据库被备份带走。

### 5.2 `vapor-android/src/main/AndroidManifest.xml`（合并进 app）

| 权限 / 组件 | 说明 |
|---|---|
| `ACCESS_NETWORK_STATE`、`INTERNET`、`VIBRATE` | 网络状态判定、联网、震动 |
| `QUERY_ALL_PACKAGES` | 列出已安装应用（`list_apps` / `list_packages` 等） |
| `POST_NOTIFICATIONS`、`MODIFY_AUDIO_SETTINGS` | 通知、音量调节 |
| `WRITE_SETTINGS`（`tools:ignore="ProtectedPermissions"`） | 调节屏幕亮度（`set_brightness`） |
| `ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION`、`READ_CALENDAR`、`READ_CONTACTS`、`READ_CALL_LOG`、`READ_SMS`、`READ_MEDIA_IMAGES`、`READ_EXTERNAL_STORAGE`（`maxSdkVersion="32"`） | 对应个人数据工具，均为运行时权限 |
| `VaporAccessibilityService` | `exported=false`，`permission=BIND_ACCESSIBILITY_SERVICE`，配置在 `vapor-android/src/main/res/xml/vapor_accessibility_config.xml`（读屏内容、手势、截屏、窗口变化事件）；标签「Vapor 屏幕读取」 |
| `VaporNotificationListenerService` | `exported=true`（受 `BIND_NOTIFICATION_LISTENER_SERVICE` 保护），读取当前通知栏 |
| `DisplaySurfaceProvider` | `exported=false`，`authorities=com.pencilcore.vapor.android.display.surface`，仅 root helper 通过 `getContentProviderExternal` 取虚拟屏 Surface |

### 5.3 `<queries>` 与调试变体

- `vapor-android` 清单的 `<queries>` 声明了需要解析的 Intent：`VIEW`（https/http/geo）、`MAIN/LAUNCHER`、`DIAL`、`SENDTO`（smsto/mailto）、`SEND`（text/plain）、`INSERT`（日历事件）、`SET_ALARM`、`settings.SETTINGS`。新增系统跳转类工具若需要解析目标应用，需补 `<queries>`。
- `app/src/debug/AndroidManifest.xml` 仅 debug 变体增加三个 `exported=true` 组件：`DisplaySelfTestActivity`、`ChatDisplayE2ETestActivity`、`DebugClipboardReceiver`（`studio.unl.vapor.DEBUG_SET_CLIPBOARD`）。发布/日常装机是 release 或非 debuggable 的 debug 包，但仍不要长期把调试接收器暴露给外部 —— 仅在调试时使用。

---

## 6. Root 状态机与持久化

### 6.1 `RootAccess`

- `enum class RootState { UNKNOWN, GRANTED, DENIED, TIMEOUT, UNAVAILABLE }`。
- `KNOWN_SU_PATHS`：`/system/bin/su`、`/system/xbin/su`、`/sbin/su`、`/su/bin/su`、`/debug_ramdisk/su`、`/product/bin/su`、`/vendor/bin/su`、`/data/adb/ksu/bin/su`、`/data/adb/ap/bin/su`、`/data/adb/magisk/su`，最后再尝试 `PATH` 中的 `su`。
- 只有真正执行 `su` 并拿到 `uid=0` 才判定 `GRANTED`；`check()` 会发起真实申请（可能弹出授权窗口），`run(command, timeoutSeconds)` 执行 Root 命令并以 `RootResult(output, exitCode, timedOut, error)` 返回。
- 检测结果由 `RootStateStore` 写入 SharedPreferences `vapor_root`（`state`、`su_path`、`checked_at`）；`RootAccess.bind(context)` 在应用启动时恢复，避免「重启就变回未检测」。持久化状态仅作显示与缓存，执行时以真实 `su` 结果为准，失败会回写状态。

### 6.2 自动恢复（`PermissionAutoRestore`）

应用启动时 `ChatViewModel.init` 调用 `PermissionAutoRestore.ensureRestored(application)`：

1. `RootAccess.bind` 并读取缓存状态；
2. 若状态为 `UNKNOWN`、设备存在 `su` 且 `vapor_permission_guard` 里尚未记录过 `auto_root_requested`，则记下标记并发起一次 Root 申请（避免每次启动都弹窗）；
3. 状态为 `GRANTED` 或刚发起申请时执行 `RootAccess.check()` 复核；
4. 若 Root 已授权而无障碍服务被系统清掉（覆盖安装后常见），通过 `AccessibilityRestore.restoreViaRoot` 用 `su` 读取 `enabled_accessibility_services`，**只追加** Vapor 组件、保留其他无障碍服务，并写入 `accessibility_enabled=1`；
5. `refreshPermissions()` 与 `checkRoot()` 在 Root 已授权时也会再次尝试回写无障碍；`FlashBank.onRootStateChanged()` 同步闪记（ColorOS 接管）的 Root 状态。

权限中心对 Root 的展示与 `RootState` 一一对应：`GRANTED` 已授权、`DENIED` 未授权、`TIMEOUT` 授权超时、`UNAVAILABLE` 不可用、`UNKNOWN` 未检测（`granted = null`）。

---

## 7. 工具调用审批（应用内）

### 7.1 设置模型

```kotlin
@Serializable
data class ToolApprovalSettings(
    val mode: String = MODE_ASK,                    // ASK | AUTO
    val autoApprovedTools: Set<String> = emptySet(), // 按需确认模式下的逐工具豁免
)

fun shouldConfirmApproval(settings, toolName, sensitive = true): Boolean {
    if (settings.mode == MODE_AUTO) return false
    if (toolName in settings.autoApprovedTools) return false
    return sensitive
}
```

- **按需确认（`ASK`，默认）**：只有 `sensitive` 工具每次调用前弹窗；普通工具直接执行。
- **无需确认（`AUTO`）**：所有工具直接执行；设置页切换需要二次确认弹窗（危险提示），并写明「能力检查始终生效，此处只影响确认弹窗」。
- 逐工具开关只在 `ASK` 下生效，可把单个敏感工具加入 `autoApprovedTools` 豁免；`AUTO` 下开关置灰。
- 设置保存在 `VaporSettings.toolApproval`（SharedPreferences `vapor_settings` 的 `settings_json`），默认值保证旧配置兼容。

### 7.2 执行链路

1. `VaporOrchestrator` 创建 Agent 时注入 `beforeToolCall = approvalHook`（子 Agent 共用同一 hook）。
2. `approvalHook` 查 `ToolRegistry.registration(toolCall.name)`：仅当 `registration.sensitive == true` 时调用 `approvalGate.request(ApprovalRequest(toolCallId, toolName, description, arguments))`。
3. app 侧 `approvalGate = ApprovalGate { request -> requestApproval(request) }`：
   - 先走 `shouldConfirmApproval(settings.toolApproval, request.toolName, sensitive = true)`，放行则直接返回 `true`；
   - 否则设置 `pendingApproval`，界面弹出确认框（展示工具名、说明与参数摘要），用户「允许」返回 `true`，拒绝/取消返回 `false`。
4. 拒绝时 hook 返回 `BeforeToolCallResult(block = true, reason = "User denied approval for tool \"…\".")`，Agent 把拒绝作为工具结果告诉模型继续对话，不会绕过审批重试。
5. `sensitive` 工具的调用结果落库时，由 `ChatPersistence.toRecord(isSensitive)` 把 `resultSummary` 替换为「（敏感结果未保存）」（`SENSITIVE_RESULT_PLACEHOLDER`），避免隐私数据写入 `vapor.db`。

### 7.3 敏感工具约定（当前约 30+ 个）

设备工具中标记 `sensitive = true` 的主要有：

- 隐私读取：`clipboard_read`、`read_screen`、`list_notifications`、`list_sms`、`list_call_logs`、`search_contacts`、`list_calendar_events`、`list_photos`、`get_location`
- 系统 / 对外动作：`open_app`、`open_url`、`open_settings`、`open_app_settings`、`open_map`、`share_text`、`dial_number`、`compose_sms`、`send_email`、`create_calendar_event`、`set_alarm`、`set_timer`
- 高权限 / 修改状态：`run_command`、`root_command`、`set_brightness`、`set_volume`、`toggle_torch`（按实现）、无障碍动作 `click_text`、`tap_coordinates`、`swipe_screen`、`set_input_text`、`global_action`、`take_screenshot`
- 自控工具中会改设置/会话的 `vapor_*` 也按需标记 `sensitive = true`（见 `VaporSelfTools.kt`）。

新增工具时：只要涉及用户隐私、对外通信/跳转、修改系统状态或高权限执行，**默认 `sensitive = true`**；是否弹窗交给用户设置决定。

---

## 8. 新增能力 / 权限 / 工具的操作清单

假设要新增一个需要运行时权限 `READ_FOO` 的能力 `FOO` 与工具 `get_foo`：

- [ ] `vapor-android/.../DeviceTool.kt`：`DeviceCapability` 加 `FOO("Foo 数据")`。
- [ ] `vapor-android/.../CapabilityGate.kt`：`status()` 加 `DeviceCapability.FOO -> runtimeStatus(capability, listOf(Manifest.permission.READ_FOO), "可读取 Foo", "Foo 权限未授予：请在权限中心授予")`（特殊权限/服务类似写自定义分支，返回正确 `PermissionTier`）。
- [ ] `vapor-android/.../PermissionCenter.kt`：`normalItems()` 加 `runtimeItem(id = "foo", label = "Foo 读取", capability = DeviceCapability.FOO, permissions = listOf(Manifest.permission.READ_FOO), requirement = "…", unlockSummary = "一句话说明解锁后能做什么", unlocks = listOf("能力标签1", "能力标签2"))`；或新增独立 item 加入 `snapshot()` 并指定 `ManagedAction` 与同样的 `unlockSummary` / `unlocks`；`PermissionCenterScreen.kt` 的 `permissionIcon(id)` 补一个图标；新文案同步补五语言词典（`VaporStrings*Part*.kt`）。
- [ ] `app/.../PermissionCenterScreen.kt`：如新增级别或新可视化交互，同步 `TierLadder` / `TierHeroCard` / `PermissionCard`。
- [ ] `vapor-android/src/main/AndroidManifest.xml`：加 `<uses-permission android:name="android.permission.READ_FOO" />`；如需解析 Intent 补 `<queries>`；如需新服务/Provider 一并声明（注意 `exported` 最小化）。
- [ ] 工具定义处：`env.tool(name = "get_foo", …, capability = DeviceCapability.FOO, group = "personal", exposure = ToolExposure.DEFERRED, sensitive = true, tier = PermissionTier.NORMAL, grantable = true)`；执行体开头 `if (!gate.isAvailable(DeviceCapability.FOO)) return@tool errorResult(gate.status(DeviceCapability.FOO).detail)`。
- [ ] 若新建工具类：在 `DeviceTools.all()` 里 `addAll(FooTools(env).all())`。
- [ ] `work/ToolPresentation.kt`：补充工具的中文展示名/图标/分组（若需要自定义样式）。
- [ ] 测试：`vapor-android/src/test` 加纯逻辑测试；真机走一遍「未授权 → 权限中心去授予 → 工具可用」。
- [ ] 文档：更新本文件的 §3 / §4 表格。

Root / 无障碍新能力：额外确认 `tier` 设置正确（`PermissionTier.ROOT` / `ACCESSIBILITY`），这样注册过滤会放行（始终注册）、权限中心会展示在对应 Tab；Root 能力统一通过 `RootAccess.cachedState()` / `RootAccess.run`，不要自写 `su` 调用。

---

## 9. 安全注意事项与已知改进点

1. **元数据分散**：一个权限要在 enum、`CapabilityGate`、`PermissionCenter`、Manifest、工具声明 5 处同步，漏改会导致「权限中心显示可用但工具失败」或反之。建议引入声明式 `CapabilitySpec` 表统一生成（见 `DEVELOPMENT.md` §8）。
2. **明文存储**：模型 API Key 等保存在 `vapor_settings` SharedPreferences 的 JSON 中，`vapor.db` 也未加密；应用已设 `allowBackup="false"`，但设备已被 Root 或启用调试时仍需注意。后续可接入 Android Keystore 加密 API Key。
3. **Root 缓存状态不是授权凭证**：只用于展示与快速判定；每次实际执行仍由 `su` 决定并在失败时回写状态。
4. **无需确认模式风险**：`AUTO` 会让包括 Root/无障碍/隐私读取在内的工具直接执行且无弹窗，切换已有二次确认；向用户说明时务必强调这一风险。每次 Root 工具调用仍由系统 su 授权与会话审批双重约束（首次 su 授权后后续调用不再弹系统窗，因此审批设置要谨慎）。
5. **调试组件暴露**：`app/src/debug/AndroidManifest.xml` 的 `exported=true` 组件仅用于调试/自测，不要把调试包分发给他人。
6. **权限被系统回收**：运行时权限可能在系统设置中被撤销、通知监听可能被断连、无障碍服务可能被系统关闭；权限中心「刷新」与每轮启动时的 `CapabilityGate` 动态判定是最终依据。
7. **虚拟屏与特权 helper**：`display/host/DisplayHostMain` 通过 `app_process` 运行特权 helper、使用 `hiddenapibypass` 解除隐藏 API 限制，仅在 Root 已授权时可用，属于实验能力；`VIRTUAL_DISPLAY` 能力与 `display_*` 工具均按 Root 级别处理。