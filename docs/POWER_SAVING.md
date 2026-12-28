# 省电优化记录（2026-12-19）

依据耗电分析结论（`getevent -lt /dev/input/event12` 空转 93.9% CPU、虚拟屏 helper 进程常驻等）落地的改动。

## 1. 三指上滑监听：不再用 `getevent -lt`，改为阻塞读原始 evdev（最高优先级）

- `vapor-android/.../MemoryGesture.kt`
  - `ThreeFingerSwipeDetector` 抽出 `onEvent(timeMs, type, code, value)` 直接吃原始事件；`onLine` 保留给测试/`getevent` 文本排查。
  - 新增 `Evdev` 常量 + `EvdevDecoder`：把 `cat /dev/input/eventX` 输出的二进制 `struct input_event` 流拆成事件（64 位 24 字节 / 32 位 16 字节自动选择，跨 read() 分块拼接；`looksGarbled` 识别结构体大小猜错的错位流，触发换一种大小重连）。
- `vapor-android/.../ThreeFingerSwipeSniffer.kt`
  - 子进程从 `su -c "exec getevent -lt <dev>"` 改为 `su -c "exec cat <dev>"`：`read()` 直接睡在内核上，有触摸事件才唤醒，空闲 CPU 为 0，不存在设备异常时 `poll()` 立即返回造成的空转。
  - `getevent -pl` 只在探测触摸屏时跑一次短命子进程；监听只针对选中的那一个触摸屏节点。
  - 新增 `setScreenOn(on)`：**息屏即销毁 cat 子进程、释放 fd**，守护线程挂起等待；**亮屏自动重新拉起**。
- `app/.../memory/FlashBank.kt`
  - 注册 `ACTION_SCREEN_ON / ACTION_SCREEN_OFF` 广播，切换三指监听启停；启动监听前按 `PowerManager.isInteractive` 同步一次状态。

## 2. 虚拟屏生命周期：按需常驻 + 降刷新率

- `vapor-android/.../display/host/DisplayHostMain.kt`
  - 最后一块虚拟屏 `release` 后启动 8 秒空闲计时（`IDLE_EXIT_MS`），到期仍无屏且无正在进行的建屏 → `exitProcess(0)` 退出 `app_process` helper；新建屏会取消计时。
  - `create` 支持 `refreshRate` 字段：默认 30Hz（`DEFAULT_REFRESH_RATE_HZ`，SDK 34+ `setRequestedRefreshRate`），只有 App 开启「虚拟屏高性能模式」才请求 60Hz。降低 SurfaceFlinger 合成频率直接省电。
- `vapor-android/.../display/DisplayHostClient.kt`、`AgentDisplay.kt`、`VirtualDisplayManager.kt`
  - 建屏链路透传 `refreshRateHz`；`preferredRefreshRate()` 读取 App 设置 `vapor_settings / settings_json` 的 `virtualDisplayHighPerf`（默认关 → 30Hz，开 → 60Hz）。
  - 已有行为保持不变：`display_present`（移交主屏）/`display_close` 时立即 `VirtualDisplay.release()` 并释放 Surface。说明：主屏全屏接管时应用仍跑在虚拟屏上，这是「移交不重建 Activity」的设计，未改动。

## 3. 外设与后台定时器

- `vapor-android/.../MediaTools.kt`：`toggle_torch` 打开后 5 分钟未操作自动关灯（`TORCH_AUTO_OFF_MS`），再次切换会重置计时。
- `app/.../workspace/WorkspaceSessions.kt`：空闲标签回收定时器（原每 60 秒常驻）改为有工作台会话时才挂上，没有会话时不调度。
- 核对确认无需改动：全工程无 `WakeLock`（无 `PARTIAL_WAKE_LOCK` 等）；定位只用 `getLastKnownLocation`（不发起主动定位）；录音 `MediaRecorder` 在 `stopRecording` 的 `finally` 里 `release()`；TTS 每次朗读完 `stop()+shutdown()`；无 `WorkManager`/`JobScheduler`/`AlarmManager` 周期任务。

## 4. 回归检查

- 单测：`gradlew :vapor-android:testDebugUnitTest`（`MemoryGestureTest` 新增 `EvdevDecoderTest`：24/16 字节布局、分块拼接、二进制流驱动三指手势、错位识别）。
- 真机：`powershell -File dev-tools/battery-check.ps1`（默认取 `adb devices` 第一台在线设备，可用 `-Serial` 指定）：
  - 查看 `dumpsys cpuinfo` 中 `getevent` / `DisplayHostMain` / `studio.unl.vapor` 是否异常占 CPU；
  - 检查是否仍有 `getevent` 常驻，以及息屏后 `cat /dev/input/event*` 是否已退出；
  - 汇总 `batterystats` 的总 CPU 时间与唤醒次数，给出 PASS/WARN。
- 手动验收：亮屏三指上滑能闪记 → 息屏后 `ps -A | grep "cat /dev/input"` 无残留 → 亮屏后三指上滑仍可用；打开虚拟屏再关闭，8 秒后 `ps -A | grep DisplayHostMain` 应消失，再次 `display_open_app` 能正常拉起；关闭「虚拟屏高性能模式」时虚拟屏页预览与操作正常。

---

# 省电优化记录 · 第二轮（2026-12-20）

针对第一轮之后仍然常驻的开销：虚拟屏无限期保活、无障碍服务全程重订阅、预览轮询空转、常驻 800ms 巡检。

## 1. 虚拟屏保活按需化（最高优先级）

- 问题：helper 建屏后 `startAwake` 每 4 秒 `PowerManager.userActivity(displayId, TOUCH)` 一次（必要时还 `wakeDisplayGroup`）；虚拟屏未带 `OWN_DISPLAY_GROUP`，与主屏同显示组 → 只要槽位里还留着会话，整机就会被不断「摸一下」而无法息屏休眠；空闲后 drainer 仍每 ~2.5 秒整帧解码 + 算摘要。
- `vapor-android/.../display/host/HostDisplay.kt`
  - 新增 `lastUsedAtMs` / `lastAwakePokeAtMs` 与 `noteUsed()`；`drainIfIdle(now, idleMs, decode = true)` 支持 `decode=false` 的轻量排空（只丢旧缓冲，不整屏拷贝/算摘要）。
- `vapor-android/.../display/host/DisplayHostMain.kt`
  - 新增 `AWAKE_KEEP_MS = 45s`：`requireHolder` / `handleTouch` 每次记「正在使用」并 `ensureAwake`（距上次 poke ≥4s 才补一次）；定时保活只在 `now - lastUsedAtMs <= 45s` 时 poke，空闲后自动停手，设备按系统策略息屏/休眠。
  - drainer 在空闲超过 45s 后传 `decode=false`；有操作进来立刻恢复完整排空（不卡 SurfaceFlinger，也不再周期性整帧解码）。
  - 效果：任务结束/切到后台 45 秒后，残留的虚拟屏槽位不再阻止息屏；下次预览/操作/接管第一次请求会即时补唤醒。

## 2. 无障碍服务订阅按需升降档

- 问题：`vapor_accessibility_config.xml` 全程订阅 `typeWindowContentChanged`（notificationTimeout=100ms）+ `flagRequestEnhancedWebAccessibility` + `flagIncludeNotImportantViews` + `flagReportViewIds` → 任意应用滚动/动画/输入都高频唤醒本进程；浏览器会被迫常驻开启无障碍 DOM。而绝大多数时间（没在操作主屏、没在录制学习、没在语音输入）并不需要这些。
- `vapor-android/.../VaporAccessibilityService.kt`
  - 连接时先落「空闲省电档」：事件只留 `WINDOW_STATE_CHANGED | WINDOWS_CHANGED | TOUCH_INTERACTION_START | TOUCH_INTERACTION_END`，flags 只留 `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`，notificationTimeout=300ms。
  - 「完整档」保留原 XML 全部事件与 flags（+ 100ms）。`applyPowerMode(rich)` 用 `getServiceInfo()` 拿到的完整副本就地改订阅字段再 `setServiceInfo`，截图等其它能力不丢；同一档位不重复写。
  - 升档触发：`ForegroundOverlayBus.activate()`（主屏前台操作开始，同步升档，保证 `foreground(action="ui")` / tap 前的读屏树完整）→ `dismiss()` 后回落；`LearnRecorder.state.recording`（学习录制中，含暂停；胶囊「待开始」还没开录时不升档）；`holdRich(reason)` / `releaseRich(reason)` 临时持有（`voice` 语音输入会话、`memory` 三指闪记、`read_screen`、无障碍诊断探活）。
- `vapor-android/.../ForegroundOverlayBus.kt`：`activate`/`dismiss` 同步调用 `VaporAccessibilityService.refreshPowerMode()`（不等 Flow 调度，消除升档前读屏的竞态）。
- 调用点：`VoiceController.beginInputDuck/endInputDuck`（voice）、`FlashBank.captureCurrentScreen`（memory）、`DeviceTools.read_screen`、`AccessibilityDiagnostics`。

## 3. 虚拟屏预览轮询与看门狗

- `vapor-android/.../display/AgentDisplay.kt`：`previewLoop` 原来无人订阅时每 120ms `delay` 空转一次。改为 `_frames.subscriptionCount.first { it > 0 }` 挂起等待（零定时器）；画面连续 4 次回报 unchanged 且不在热区窗口时按 `max(base×5, 500ms)` 降频，新帧/模型动作到来立即恢复原帧率。
- `vapor-android/.../display/VirtualDisplayManager.kt`：`autoRestartWatchdog` 原来进程存活期间每 4 秒空转一次。改为无会话且无待重开时挂起在 `_sessions.first { it.isNotEmpty() }`，有会话再恢复守护。

## 4. 常驻 800ms 巡检改为按状态启停

- `app/.../overlay/ForegroundTouchFeedback.kt`：控制器补挂巡检改为只有 `ForegroundOverlayBus.active` 或手势动画播放期间才跑，收起/播完即取消。
- `app/.../overlay/LearnCapsuleOverlay.kt`：录制胶囊补挂巡检改为只在录制中运行，录制结束即取消。

## 5. 回归检查（第二轮）

- 编译：`gradlew :vapor-android:compileDebugKotlin :app:compileDebugKotlin`；单测 `gradlew :vapor-android:testDebugUnitTest`。
- 手动验收：
  - 打开虚拟屏后不操作，约 1 分钟后手机应能按系统超时自动息屏；之后回 Vapor 看预览/点一下，预览应立刻恢复刷新。
  - 前台操作主屏（`foreground(ui/tap)`、`click_text`）读屏树仍带 viewId/完整节点；操作结束后无障碍回到空闲档（可 `dumpsys accessibility` 对比 flags）。
  - 三指闪记、语音输入纠错、学习录制功能正常（各自用完即回落）。
  - 虚拟屏页静态画面停留时轮询降频（helper 的 `dumpsys cpuinfo` 占比下降），有动画/操作时跟手不变。

---

# 省电与锁屏读取记录 · 第三轮（2026-12-20）

目标：手机锁屏后，已打开的虚拟屏仍能被读取（截图 / 界面树），同时主屏照常息屏、不被虚拟屏保活拖醒。

## 1. 虚拟屏改为独立显示组 + 永远解锁

- `vapor-android/.../display/DisplayFlags.kt`：可信建屏（Android 14+，root 通道 helper 以 system uid 1000 建屏）额外请求 `OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED`（系统要求 ALWAYS_UNLOCKED 必须搭配独立显示组，缺一被忽略）。
  - 独立显示组 = 独立电源组：主屏息屏/锁屏（`goToSleep` 只作用于 default group）不再把虚拟屏一起关掉，虚拟屏只在「自己」空闲超时后休眠；
  - ALWAYS_UNLOCKED：系统不在这块屏上显示锁屏，也不因主屏锁屏被遮挡（displayHasContent 保持 true），应用继续渲染；
  - 这两项不列入 `missingDisplayFlags` 硬性自检：个别 ROM 自行剥离时建屏仍可用，只是退化为「锁屏后不可读」。
- `vapor-android/.../display/host/DisplayHostMain.kt`：`ensureAwake` 改为先看这块屏是否 `STATE_ON`：
  - 不在亮屏且是独立显示组 → `wakeUpWithDisplayId(displayId)`（Android 16+ `wakeUpWithDisplayId` 只唤醒该屏所在电源组，不会点亮主屏），等最多 400ms 亮起后再 `userActivity` 刷新活跃计时；
  - 共组降级屏（Shizuku/最小权限兜底）不单独唤醒，避免把锁屏中的主屏点亮。
  - 附带效果：helper 的 4 秒保活 poke 现在只作用于虚拟屏自己的电源组，主屏可以按系统超时正常息屏锁定。

## 2. 锁屏放行读取类操作

- `vapor-android/.../display/host/DisplayHostMain.kt`：`requireUnlocked()` 从 `capture` / `frame_info` / `ui` / `capture_input_field` / `window_count` 移除；仍保留在 `create` / `resize` / `launch` 与全部输入注入（tap/swipe/key/text/delete/set_text/click_paste/touch）上 → 锁屏时读（截图/界面树）可用，输入/新建/重启仍返回 `LOCKED`。
- 文案同步：`DisplayErrors.kt` 的 `LOCKED` 说明、`VirtualDisplayTools.kt` 的 `display(action="help")` 手册（锁屏段：仅拦输入与新建/重启，读取不受影响）、helper 的 `requireUnlocked` 提示均已更新。

## 3. 回归检查（第三轮）

- 编译：`gradlew :vapor-android:compileDebugKotlin :app:compileDebugKotlin`；单测 `gradlew :vapor-android:testDebugUnitTest`（`DisplayFlagsTest` 已更新：API 34 可信屏含 `OWN_DISPLAY_GROUP|ALWAYS_UNLOCKED`，API 33/非可信不含）。
- 真机验收（需装机后）：打开虚拟屏 → 锁屏（电源键）→ 等 10 秒以上再让模型 `display(action="ui")` / `screenshot` 应能拿到画面与界面树；期间 `dumpsys display` 可见该虚拟屏独立 displayGroupId 且 State=ON，`dumpsys power` 主屏照常 DOZING/ASLEEP；`tap`/`text`/`open_app` 仍返回 `LOCKED`。
- 模拟器端到端复核（2026-12-20，emulator-5554，Android 15 userdebug，新 debug APK，adb 以 root 直启 helper 走 JSON 行协议）：
  - `create` 返回 `displayId=4, flags=0x1b80`（TRUSTED|OWN_DISPLAY_GROUP|ALWAYS_UNLOCKED|…），`launch com.android.settings` 确认落到虚拟屏；锁屏前 `capture`/`ui`/`window_count` 均 ok。
  - `input keyevent 26` 后：`dumpsys window` `isKeyguardShowing=true`；`dumpsys display` 主屏 `Display State=OFF`、虚拟屏 `Display State=ON`；`dumpsys power` `mWakefulness=Awake`（虚拟屏所在电源组仍醒着，系统据此把全局 wakefulness 记为 Awake，属预期）。
  - 锁屏后：`capture` 返回 ok 且解出的 JPEG 就是虚拟屏上的 Settings 界面（非黑屏/非旧帧复用）；`ui`、`window_count`、`frame_info` 均 ok；`tap`、`text` 返回 `LOCKED`（"设备处于锁屏状态，虚拟屏输入已拦截；请先解锁手机"）；`release` ok，退出后无残留虚拟屏。
  - 说明：该模拟器上 `ui`/`window_count` 返回空窗口列表在锁屏前后一致（UiAutomation 对虚拟屏窗口列表的老问题），与本次改动无关；锁屏拦截判定走 `IWindowManager.isKeyguardLocked`，与 `isKeyguardShowing=true` 吻合。
  - 用户真机（OnePlus 11 / Android 16）未装机，待装机后按上面的真机验收步骤确认；Android 16 上另有 `wakeUpWithDisplayId` 可走独立电源组唤醒路径。

---

# 省电与锁屏读取记录 · 第四轮（2026-12-22）

问题：锁屏后虚拟屏任务不能继续工作。

## 根因

1. **锁屏后 CPU 深度休眠**：普通对话运行期间 `AgentRunService` 只 `startForeground` 显示常驻通知，没有持有 `PARTIAL_WAKE_LOCK`（计划任务路径有，普通对话路径漏了）。熄屏锁屏后 CPU 休眠，模型请求、流式输出、协程调度和虚拟屏读写请求都会被冻结，表现为虚拟屏「停了」。前台服务通知本身不等于 CPU 唤醒锁。
2. **虚拟屏所在独立电源组休眠后唤醒不可靠**：虚拟屏带 `OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED`，主屏锁屏不会直接关掉它，但空闲超时后它自己的电源组仍会 `ASLEEP`；此时 `PowerManager.userActivity` 在显示组休眠时会被系统直接忽略，原 `ensureAwake` 依赖 `userActivity` + 反射 `wakeUpWithDisplayId`，后者在部分 ROM 上失败会被 `runCatching` 静默吞掉，`pokeUserActivity` 也保不住显示组不睡。

## 修复

- `app/.../chat/AgentRunService.kt`：服务创建时创建 `PARTIAL_WAKE_LOCK`（tag `vapor:agent-run`，非引用计数，6 小时安全超时），`startForeground` 成功后持有；`onDestroy` 释放。任务运行期间锁屏也不再冻结 CPU 和网络/流式输出。
- `vapor-android/.../display/host/DisplayHostMain.kt` + `HostDisplay.kt`：建屏时通过 Android 16 隐藏 API `PowerManager.newWakeLock(levelAndFlags, tag, displayId)` 创建**绑定到该虚拟屏显示组**的屏幕唤醒锁（`SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP`，非引用计数）。
  - 保活窗口内 `ensureAwake` 每 4 秒重新 `acquire`（超时 53 秒）刷新：持续持有期间该显示组保持亮屏并继续渲染，主屏照常锁屏/息屏；
  - `ACQUIRE_CAUSES_WAKEUP` 由系统直接唤醒该显示组，不依赖在休眠组上失效的 `userActivity`；若 ROM 未放行该 flag，仍保留 `wakeUpWithDisplayId` 按 displayId 兜底；
  - 空闲超过保活窗口后锁自动过期，该显示组按系统策略休眠，不影响整机省电；
  - 释放虚拟屏（`handleRelease` / `releaseAll`）时同步释放该唤醒锁；Android 16 以下或反射失败时回退原有 `userActivity` / `wakeUpWithDisplayId` 逻辑。

## 回归检查（第四轮）

- 编译：`gradlew :vapor-android:compileDebugKotlin :app:compileDebugKotlin` 通过；`:app:assembleDebug` 通过。
- 真机验收：打开虚拟屏并让任务运行 → 按电源键锁屏 → 等 1 分钟以上 → 任务应继续执行/出帧；`dumpsys power` 可见 `vapor:agent-run` 的 `PARTIAL_WAKE_LOCK` 与 `vapor:virtual-display:<id>` 的屏幕锁，主屏显示状态仍可正常 OFF；解锁后继续操作正常。

---

# 省电与屏幕常亮记录 · 第五轮（2026-12-24）

需求：省电策略增加「在前台屏时恒亮屏」。

## 改动

- `SettingsStore.kt`：`PowerSaveSettings` 新增 `keepScreenOnForeground: Boolean = true`（前台屏时恒亮屏，默认开启；旧存档缺字段按默认开）。
- `PowerPolicy.kt`：新增纯函数 `shouldKeepForegroundScreenOn(settings, foregroundActive)` = 开关开启 && 正在操作前台屏；不随省电档位 / 电量 / 系统省电模式变化（由用户在省电策略里显式开关）。
- `app/.../overlay/ForegroundScreenAwake.kt`：`ForegroundScreenAwakeHost` 进程级单例（`VaporApplication.onCreate` 安装）：
  - 监听 `ForegroundOverlayBus.state`（真实主屏前台操作激活 = foreground 工具 / 无障碍主屏动作进行中 / 前台屏常驻工具调用中）与设置值；
  - 需要恒亮时持有 `SCREEN_BRIGHT_WAKE_LOCK or ACQUIRE_CAUSES_WAKEUP`（tag `vapor:foreground-screen`，非引用计数，6 小时安全超时），整个前台操作期间（含模型思考间隔）主屏按系统屏幕超时也不会熄灭，屏幕已灭时随首次前台操作点亮；
  - 前台操作结束（任务结束 / 停止 / 回到 Vapor / 无障碍断开使总线 `dismiss`）或关掉开关立即释放；与悬浮球是否显示 / 被隐藏无关；
  - `ChatViewModel.persistSettings` 同步开关变化使其立即生效（模型经 `vapor_update_settings` 的 `powerSave.keepScreenOnForeground` 修改同样走这里）。
- `PowerSaveSettingsScreen.kt`：省电策略「档位」卡片下方新增「前台屏时恒亮屏」开关（说明：操作真实主屏期间保持屏幕常亮），不挂在「触发条件」分组下，档位为「不启用」时也可见可调。
- 注册表 / 文档 / 词典：`powerSave.keepScreenOnForeground`（`VaporSettingsRegistry.kt`）、`docs/settings-fields.md`、五语言词典（Part29）、`PowerPolicyTest` 补前台屏恒亮判定与旧存档默认开用例。

## 回归检查（第五轮）

- 未运行构建 / 单测（按约定未要求不编译）；建议验收时先跑 `gradlew :app:testDebugUnitTest --tests studio.unl.vapor.PowerPolicyTest`。
- 真机验收：开启「前台屏时恒亮屏」→ 让 Agent 用 foreground 工具操作真实主屏（把系统屏幕超时调到 15 秒）→ 模型思考超过超时后主屏应保持亮屏、后续前台动作不因熄屏失败；`dumpsys power` 可见 `vapor:foreground-screen` 唤醒锁。任务结束 / 停止 / 回到 Vapor 界面后该锁应消失，屏幕恢复按系统超时自动熄灭；关掉开关后应立刻释放。关掉开关或隐藏悬浮球不影响任务照常运行。
