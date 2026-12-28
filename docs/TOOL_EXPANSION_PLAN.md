# 工具大扩充计划：用 Shell / Shizuku / Root 把设备工具铺满

> 日期：2026-12-20｜状态：待确认｜范围：`vapor-android`（执行底座 + 新工具）、`vapor-orchestrator`（提示词 / 技能）、`app`（权限中心 / 编排页 / ToolPresentation）
> 承接 `docs/CAPABILITY_GAP_PLAN.md`。那篇讲「怎么发现缺口」，这篇讲「怎么一次补一大批」。

## 0. 结论

- 现有 60 个设备工具里**查询/只读占了一半多**，真正能「动手改」的少；`run_command` 只有 6 个只读白名单（`date uptime getprop df uname id`），`terminal` 是 app 身份，`am / pm / cmd / svc / settings put / dumpsys` 在 app 身份下基本都会被 SecurityException 拒掉；`root_command` 依赖 Root；**Shizuku 已经引入工程（`ShizukuGateway` + 虚拟屏 UserService），但只给虚拟屏用，没开放成通用 shell**。
- 所以真正的瓶颈不是「缺几个工具」，而是缺一个**分级执行底座**。底座打通后，通过 `cmd / pm / am / svc / settings / dumpsys` 一次能开出 40+ 个设备工具，大部分不用写原生 Android 代码。
- 计划：先做底座（`ShellRunner`：app → Shizuku(uid 2000) → Root 自动升级），再加一个通用 `shell` 工具 + 命令手册技能兜底，然后按 P0/P1/P2 三批铺 40+ 个语义化工具。

---

## 1. 执行底座：`ShellRunner`（三段身份）

| 身份 | 怎么来 | 能干什么 | 现状 |
|---|---|---|---|
| `APP` | `sh -c`，app uid | 普通 API、app 私有目录、少量只读命令 | 已有 `terminal` / `run_command` |
| `SHIZUKU` | Shizuku UserService 里 `Runtime.exec`（shell uid 2000） | `pm` `am` `cmd` `svc` `settings` `dumpsys` `screencap` `screenrecord` `content`… 免 Root | **有依赖、有网关，只接了虚拟屏** |
| `ROOT` | `su -c` | 以上全部 + 系统级限制项 | 已有 `root_command` |

要做的事：
1. `ShellRunner`（`vapor-android`）：统一 `exec(command, tier, timeoutMs)`；返回 `stdout/stderr/exitCode/tierUsed`；超时强杀；输出截断复用 `DeviceLogic.truncate`。
2. `ShizukuShell`：优先复用现有 UserService 通道（`HostTransport` 同款 binder），或 `Shizuku.newProcess`；Shizuku 未运行/未授权返回统一引导文案（复用 `ShizukuGateway.describe`）。
3. 升级 `run_command` → 改名/新增 `shell` 工具：参数 `command` + `tier: auto | app | shizuku | root`（默认 `auto`：按工具要求的能力自动选，Shizuku 不可用再退 Root）；保留危险命令黑名单（`rm -rf`、`mkfs`、`dd if=`、`reboot`、`pm uninstall --user 0` 等需显式参数确认）；`sensitive = true`、审批弹窗显示实际执行身份。
4. `CapabilityGate` 增加 `SHELL_SHIZUKU`、`SHELL_ROOT`；权限中心「二级 Tab」显示三种身份的可用状态 + Shizuku 授权/激活入口；每个设备工具元数据加 `requiredTier`，编排页和审批弹窗显示「需要 Root / 需要 Shizuku」。
5. **能力探针**：权限中心一键跑 `id`（app / shizuku / root 各一次），把结果写进缓存；工具执行前先用缓存判定，缺档位直接给引导，不浪费一次调用。
6. 配套技能 `shell-cookbook`：常用命令速查（见 §3），供模型在 `shell` 工具上自行组合没被封装的意图。

---

## 2. 工具清单（40+，按优先级）

> 实现列：**API** = Java/Kotlin 系统 API（app 身份即可）；**SH** = `ShellRunner` 跑命令（需 Shizuku 或 Root）；**监听** = 复用 `NotificationListenerService`；**无障** = 无障碍/`display` 组合。审批：默认敏感，标 ★ 的高危项要二次确认。

### P0：先做，最高频（12 个，约 1.5–2 天）

| # | 工具名 | 做什么 | 实现 | 依赖 | 备注 |
|---|---|---|---|---|---|
| 1 | `dismiss_notifications` | 清除单条 / 按应用 / 全部通知 | 监听 | 通知使用权 | 已在上一份计划里，保留 |
| 2 | `media_control` | 播放/暂停/上一首/下一首/当前媒体 | 监听 `getActiveSessions` | 通知使用权 | 不用 Shizuku |
| 3 | `ringer_mode` | 静音 / 振动 / 响铃 | API | 勿扰权限（或无） | 部分 ROM 需 DND 权限 |
| 4 | `dnd_mode` | 勿扰模式开/关/定时、读当前状态 | SH `cmd notification set_dnd on\|off` + API 读 | Shizuku | 也可以走 `NotificationManager` + ACCESS_NOTIFICATION_POLICY |
| 5 | `wifi_control` | 开/关 Wi‑Fi、列出已连/已保存网络 | SH `svc wifi enable\|disable`；列表 API | Shizuku | 连接新网络仍需系统界面确认 |
| 6 | `bluetooth_control` | 开/关蓝牙、列出已配对设备 | SH `cmd bluetooth_manager enable\|disable`；列表 API | Shizuku | |
| 7 | `mobile_data_control` | 移动数据开/关、状态 | SH `svc data enable\|disable` | Shizuku | |
| 8 | `airplane_mode` | 飞行模式开/关 | SH `cmd connectivity airplane-mode enable\|disable` | Shizuku | 替代 `settings put global` + 广播的老写法 |
| 9 | `force_stop_app` | 强行停止指定应用 | SH `am force-stop <pkg>` | Shizuku | ★ 会杀后台 |
| 10 | `app_usage_stats` | 今日/近 7 天各应用使用时长、次数、最后使用时间 | API（UsageStatsManager） | 使用情况访问权限 | 权限中心加条目 |
| 11 | `calendar_write` | 新建 / 修改 / 删除日历日程 | API（CalendarContract） | 读+写日历 | 补现有只能读 + Intent 预填 |
| 12 | `location_switch` | 定位总开关开/关、读状态 | SH `cmd location set-location-enabled true\|false` | Shizuku | 和 `get_location` 配套 |

### P1：第二批（16 个，约 2–3 天）

| # | 工具名 | 做什么 | 实现 | 依赖 |
|---|---|---|---|---|
| 13 | `clear_app_data` | 清空某应用全部数据 | SH `pm clear <pkg>` | Shizuku ★ |
| 14 | `uninstall_app` | 卸载应用 | SH `pm uninstall --user 0 <pkg>` 或 Intent 卸载确认框 | Shizuku ★ |
| 15 | `install_apk` | 安装指定路径 APK | SH `pm install -r <path>` 或 Intent 安装器 | Shizuku ★ |
| 16 | `grant_permission` | 授予 / 撤销运行时权限 | SH `pm grant \| revoke <pkg> <perm>` | Shizuku ★ |
| 17 | `foreground_app` | 当前前台应用 / 最近任务列表 | SH `dumpsys activity activities` 解析或 API | Shizuku（或无障碍） |
| 18 | `file_list` | 列目录（/sdcard、下载、相册目录…） | SH `ls`/`find` 或 `MediaStore` | Shizuku |
| 19 | `file_search` | 按文件名/后缀/时间搜文件 | SH `find` | Shizuku |
| 20 | `file_read` | 读文本文件前 N 行 | SH `cat`/`head` | Shizuku |
| 21 | `screen_record` | 录屏 N 秒并保存 | SH `screenrecord --time-limit` 或 MediaProjection | Shizuku（或 API） |
| 22 | `app_data_usage` | 各应用移动/Wi‑Fi 流量消耗 | API（NetworkStatsManager） | 使用情况访问权限 |
| 23 | `sms_send` | 直接发短信（不必打开短信 App） | API（SmsManager） | SEND_SMS ★ |
| 24 | `contacts_write` | 新增 / 修改联系人 | API | 写联系人 ★ |
| 25 | `alarm_list` | 读系统闹钟列表（尽力）/ Vapor 提醒列表 | 尝试 `content://` 查询 + 兜底 `reminder` | 部分 ROM 不可用，降级说明 |
| 26 | `system_settings` 扩容 | 白名单从 9 个扩到 30+：旋转锁定、字体缩放、动画时长、振动强度、网络时间服务器、默认音量、通知亮度… | 复用现有工具，只扩 `SystemSettingsLogic.specs` + 走 SH `settings put` | Shizuku / Root |
| 27 | `stay_awake` | 插电常亮开关 | SH `svc power stayon true\|false` | Shizuku |
| 28 | `photo_delete` | 删除相册照片 | API `MediaStore.createDeleteRequest`（系统确认框） | 需用户点确认 |

### P2：第三批（12 个，约 2 天）

| # | 工具名 | 做什么 | 实现 | 依赖 |
|---|---|---|---|---|
| 29 | `hotspot_control` | 热点开/关 | SH `cmd wifi start-softap` / `svc`（ROM 差异大，先探针后开放） | Shizuku / Root |
| 30 | `nfc_control` | NFC 开/关 | SH `svc nfc enable\|disable` | Shizuku |
| 31 | `gps_provider_toggle` | 仅 GPS / 高精度模式 | SH `settings put secure location_mode` | Shizuku |
| 32 | `app_ops` | 查 / 改 appops（如禁止某应用后台定位、读剪贴板） | SH `cmd appops get\|set <pkg> <op> allow\|ignore` | Shizuku ★ |
| 33 | `disable_component` | 启用 / 禁用应用组件（精简预装） | SH `pm disable-user --user 0 <pkg>/<cls>`、`pm enable` | Shizuku ★ |
| 34 | `notify_reply` | 直接回复通知（聊天应用/短信） | 监听 `RemoteInput` | 通知使用权（能力因 App 而异） |
| 35 | `dial_direct` | 直接拨号 | API `ACTION_CALL` | CALL_PHONE ★ |
| 36 | `wallpaper_set` | 设置壁纸 | API `WallpaperManager` | |
| 37 | `ringtone_set` | 设置铃声 | API `RingtoneManager` | |
| 38 | `battery_detail` | 电池健康、温度、循环次数、耗电排行摘要 | API + SH `dumpsys battery` | Shizuku（部分字段 API 可读） |
| 39 | `locale_info`? 不单独做 | 语言/时区改由 `system_settings` 覆盖 | — | — |
| 40 | `wireless_debug_control` | 开关无线调试（方便激活 Shizuku） | SH `settings put global adb_wifi_enabled 1` | Shizuku / Root（可选） |

> 合计 **40 个**（P0 12 + P1 16 + P2 12），加底座升级的通用 `shell` 工具 = 41。多数 30–80 行一个，因为有 `ShellRunner` 和 `env.tool(...)` 现成脚手架。

---

## 3. 命令手册（`shell-cookbook` 技能 + 探针用例）

需要 shell(2000)/root 身份；app 身份执行会 SecurityException，工具内部会自动升级或给出引导。

| 意图 | 命令 |
|---|---|
| 谁在跑 / 探针 | `id`；`getprop ro.build.version.release` |
| 强制停止 | `am force-stop <pkg>` |
| 清数据 / 卸载 / 安装 | `pm clear <pkg>` / `pm uninstall --user 0 <pkg>` / `pm install -r <apk>` |
| 权限 | `pm grant <pkg> android.permission.CAMERA`；`pm revoke …` |
| 组件禁用 | `pm disable-user --user 0 <pkg>/<component>` |
| 启动界面 | `am start -a android.settings.WIFI_SETTINGS` |
| Wi‑Fi / 数据 / 蓝牙 / NFC | `svc wifi enable`；`svc data disable`；`cmd bluetooth_manager enable`；`svc nfc enable` |
| 飞行模式 | `cmd connectivity airplane-mode enable` |
| 勿扰 | `cmd notification set_dnd on`（`priority` / `off`） |
| 定位开关 | `cmd location set-location-enabled true` |
| 屏幕常亮 | `svc power stayon true` |
| 写系统设置 | `settings put system screen_brightness 128`；`settings put system accelerometer_rotation 1`；`settings get …` |
| 前台应用 | `dumpsys activity activities \| grep -E 'mResumedActivity\|topResumedActivity'` |
| 电池 | `dumpsys battery` |
| 截屏 / 录屏 | `screencap -p /sdcard/x.png`；`screenrecord --time-limit 10 /sdcard/x.mp4` |
| 文件 | `ls -la /sdcard/Download`；`find /sdcard -iname '*.pdf' -mtime -7`；`head -n 50 <file>` |
| 通知 | `cmd notification help`（能力随版本） |

各工具落地前跑一遍探针（`shizuku` 身份 `id` → 期望 `uid=2000(shell)`），ROM 不支持的（热点、闹钟列表）在 `CapabilityGate` 标「本机不支持」并给替代路径，不硬报错。

---

## 4. 工作包

### Phase 0：底座（必做，先于一切新工具，约 1 天）
| 编号 | 内容 |
|---|---|
| S1 | `ShellRunner` + `ShizukuShell`（复用现有 UserService 通道）+ 三级身份与超时/截断 |
| S2 | 通用 `shell` 工具（`tier: auto\|app\|shizuku\|root`，危险命令黑名单，审批显示身份） |
| S3 | `CapabilityGate` 增 `SHELL_SHIZUKU` / `SHELL_ROOT`；`DeviceTool.requiredTier`；权限中心状态与探针；`ToolPresentation` 增「需要 Shizuku / Root」徽章 |
| S4 | `shell-cookbook` 内置技能 |

### Phase 1：P0 十二个（1.5–2 天）
按 §2 P0 表顺序落；每个：工具实现 + `ToolPresentation` 元数据（中文名/图标/keywords/摘要规则）+ 单测（纯逻辑筛选与命令拼装放 `DeviceLogic` 可 JVM 测）+ 权限中心文案。

### Phase 2：P1 十六个（2–3 天）
重点先做 `clear_app_data / uninstall_app / grant_permission / foreground_app / file_* / system_settings 扩容`——这些全靠 `ShellRunner`，单个成本最低。

### Phase 3：P2 十二个（2 天）+ 迭代
按真实使用频次（缺口榜）决定先后；ROM 不稳的（热点、通知回复、闹钟列表）先只做探针 + 降级文案。

---

## 5. 测试与验收

- **单测**：`ShellRunner` 命令拼装/黑名单判断/输出解析（`AndroidToolsLogicTest`）；`DeviceLogic` 新增纯函数（`parseForegroundActivity`、`parseDumpsysBattery`、`filterFiles` 等）。
- **探针验收**（真机）：`id` 在 app / Shizuku / root 三档各返回预期 uid；每批工具至少各跑 1 条成功用例 + 1 条缺权限用例（确认返回引导而非崩溃）。
- **回归**：`:vapor-android:testDebugUnitTest`、`:app:testDebugUnitTest`、`:app:assembleDebug`；已有 60 个工具行为不变（`run_command` 原白名单语义保留）。
- **安全验收**：★ 工具在「按需确认」模式下必弹窗且写明身份与影响；`shell` 工具遇到黑名单命令拒绝并说明原因。

## 6. 风险与对策

| 风险 | 对策 |
|---|---|
| Shizuku 未安装 / 未激活（重启后需重新激活） | `CapabilityGate` 统一判定 + 权限中心显示状态与激活入口；工具返回引导，不报未知错误 |
| ROM 差异导致 `cmd`/`svc` 子命令缺失 | 探针先验；不支持的标「本机不支持」；每工具提供 API 或无障碍替代 |
| 40+ 新工具让模型选错 / 提示词膨胀 | 全部 `DEFERRED`，只靠 `tool_search` 激活；描述里带中英文关键词；`ToolPresentation` 摘要规则统一 |
| 高危操作（清数据、卸载、appops、拨号、发短信） | 默认 `sensitive = true` + ★ 二次确认；审批弹窗显示包名与后果；黑名单拦自毁命令 |
| Shizuku 授权被滥用 | 只在本应用内调用；通用 `shell` 审计每条命令到本地日志（截断、可查看） |
| 工具数量多、维护散 | 按 `vapor-android` 既有分类文件（ActionsTools/AppTools/MediaTools/PersonalTools…）归位，不新建平行目录 |