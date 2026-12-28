# Vapor 小玩具（Logo 互动玩具）实现计划

> 目标：把 `design/logo-studio.html` 的「可调、可玩」体验收成一个手机上的小玩具，入口放在 **设置 → 关于** 列表里。点进去就能直接摸 Vapor 的 6 气泡云 Logo：拖、戳、捏、换动作、调参数，改完记住。

---

## 1. 现状盘点

| 资产 | 位置 | 说明 |
|---|---|---|
| 网页版 Logo 设计器 | `design/logo-studio.html`（1839 行） | 桌面双栏布局：左舞台 + 右参数面板。已实现 6 组参数（云朵自转/眼睛轨道/圆球跟随/云朵大小呼吸/内半径/缓动曲线）、5 个动画预设 + 自定义曲线 + 导出 SVG。舞台交互：拖动圆球让眼睛跟随、左右拖云朵手动旋转、`showPath` 时拖轨道手柄。 |
| Compose 原生 Logo 渲染器 | `app/.../ui/components/VaporLogo.kt`（674 行） | 网页版的完整数学移植：`geom / orbitMaxScale / ease / wave / 弹簧 look / 相位累加 / 650ms smootherstep 参数插值`。已内置 5 套预设：`Afk / Thinking / Searching / Soft / Bubble`。`VaporLogo(modifier, state, playing, tint, contentDescription)` 无交互，只响应状态切换。 |
| 关于列表 | `app/.../SettingsScreen.kt` L376–410 | `group-about` 下目前 3 行只读信息：版本 / 内核 / 编排层。 |
| 设置页路由 | `SettingsScreen.kt` L75–178 | `depth` 整数切页：0 根 / 1 模型服务 / 2 服务商详情 / 3 外观 / 4 触感 / 5 行距 / 6 联网搜索 / 7 工具权限 / 8 语音。**注意：`when(level)` 的 `else ->` 兜底给了 ToolApproval，新增深度必须显式写分支。** |
| AI 导航分区 | `VaporSelfControlLogic.kt` L37–51 | `settingsDepthForSection()`，供应用内入口直达设置子页（模型不提供切页工具）。 |
| 持久化范式 | `SettingsStore.kt` / `AppearanceSettings.kt` / `HapticSettings.kt` | `SharedPreferences + kotlinx.serialization JSON`，ViewModel 里 `by mutableStateOf(store.load())` + `updateXxx()` 落盘。 |
| 可复用 UI 组件 | `ui/components/` | `VaporLazyPage`、`VaporGroupTitle`、`VaporListItem`、`VaporSwitchRow`、`VaporSlider`、`VaporText`、`VaporColors`（深色 Vapor 风，直角、无毛玻璃）。 |

**结论**：渲染、物理、预设都已有原生 Kotlin 实现，缺的只是「交互层 + 参数编辑页 + 入口 + 存储」。推荐走 **原生 Compose 扩展**，不引入 WebView。

---

## 2. 方案选型

| | A. 原生 Compose 扩展 VaporLogo（推荐） | B. WebView 嵌 `logo-studio.html` |
|---|---|---|
| 复用度 | 高：数学、预设、渲染直接复用，只加交互与面板 | 需把 84KB 桌面 HTML 重排成手机竖屏 |
| 观感 | 与 App 深色 Vapor 完全一致 | 网页浅色卡片风，割裂 |
| 交互 | Compose `pointerInput` 做拖/戳/捏/双击，配合弹簧/惯性手感好 | 可移植原 JS 事件，但触摸与滚动冲突难控 |
| 体量/性能 | 单 Canvas，无额外进程；离屏合成挖空眼睛 | 设置页里常驻一个 WebView，内存与生命周期更重 |
| 发布 | 纯 Kotlin 文件，无新依赖 | 需把 HTML 打进 assets 并维护两套渲染逻辑 |

选 A。网页版保留在设计目录，作为参数范围与预设数值的「真源」。

---

## 3. 入口与页面结构

### 3.1 关于列表新增一行

`SettingsScreen.kt` 的 `group-about` 内，排在「版本」之前或之后（建议放在「版本」下面）：

- key: `row-logo-toy`
- 标题：**Vapor 小玩具**
- 副标题：`摸摸 Logo · 拖一拖、戳一戳、捏一捏`
- 图标：`Icons.Outlined.Toys`（或 `SportsEsports` / `TouchApp`）
- 带 chevron，`ShowTopHairline = true`，`onClick = { depth = 9 }`

路由改动：
- `SettingsScreen.kt` 顶部注释更新，`when(level)` 在 `else ->` **之前**加 `9 -> VaporToyScreen(...)`。
- `goBack()` 现有逻辑 `depth > 0 -> depth = 0` 已可用，无需改。
- 可选：`settingsDepthForSection` 增加 `"toy", "logo_toy", "玩具", "小玩具" -> 9`，已移除 `vapor_navigate`，应用内入口可直接传 `logo_toy`。

### 3.2 玩具页布局（竖屏，自上而下）

```
┌──────────────────────────────┐
│ ←   Vapor 小玩具              │  顶栏（VaporLazyPage，largeTitle=false）
├──────────────────────────────┤
│                              │
│        ☁  (白色 6 气泡云)      │  舞台：正方形，占屏宽，深灰底 + 强调色微光晕
│         👀 透明镂空眼          │  整个舞台接手势
│                              │
│  拖一拖云朵转圈 · 戳一戳眨眼    │  提示文案，随进度轮换
├──────────────────────────────┤
│ [标准][AFK][思考][搜索][气泡]  │  动作/预设横向 chip，点击平滑切换
├──────────────────────────────┤
│ 云朵  自转速度 ▬▬▬●▬  5.0 BPM │  参数面板（可滚动），VaporSlider/VaporSwitchRow
│ 眼睛  轨道幅度 / 周期          │
│ 呼吸  幅度 / 节奏              │
│ 形状  云朵大小 / 内半径         │
│ ▸ 高级（倾角、弯曲、缓动曲线…） │  折叠，默认收起
├──────────────────────────────┤
│ [ 重置标准 ]   [ 随机玩一下 ]   │  底部按钮
└──────────────────────────────┘
```

- 视觉：`VaporLazyPage` + `VaporGroupTitle` 分组；参数行沿用 `AppearanceSettingsScreen.kt` 里 `VaporSlider` 的写法（左标题、右数值、下方滑条）。
- 舞台不放进 `LazyColumn` 滚动区里（固定在上半屏），避免拖拽与纵向滚动手势打架；参数区独立滚动。

---

## 4. 互动设计（与 Vapor 玩）

Logo 坐标系与 `VaporLogo.kt` 一致：viewBox 1000×1000，云心 (500, 503.3)，云外接半径 386，`FIT_RATIO = 0.97`。舞台边长 `S` 时云半径 ≈ `0.485·S`。

| 手势 | 触发区域 | 效果 | 物理/实现 |
|---|---|---|---|
| **拖云朵转圈** | 按住云朵横向拖动 | 云朵跟手旋转；松手带惯性继续转，摩擦衰减后并回自转相位 | 新增 `spinOffsetDeg`，`rotDeg = BASE_ANGLE + spinPhase·180/π + spinOffsetDeg`；横向满屏 ≈ 240°；`VelocityTracker` 记速度，松手按 `exp(-k·t)` 衰减 |
| **拖一下眼睛** | 舞台任意处（或下半区）横向按住拖动 | 眼睛看向手指方向（`look` 跟手，±1.08 限幅）；松手弹回自动跟随 | 新增 `lookOverride: Float?`；`want = override`，复用现有弹簧积分 `acc = 170·(want-look) - 23·lookVel` |
| **戳一下** | 单击云朵 | Q 弹：云朵快速压扁再弹回、眼睛瞬间眨一下、轻微左右晃 + 轻触震动 | `squash` 冲量（0→1→0 弹簧回弹）× `blinkImpulse`（快速衰减，叠加到 `eyeScale`）× `wobbleDeg`；150ms 冷却防连点抖 |
| **捏一捏** | 双指捏合 | 改云朵大小 `scale`（20%–125%），松手落盘到参数 | 双指距离映射 `scale`，写入可持久化参数而非临时层 |
| **双击 / 连戳** | 双击云朵 | 开心转一圈：360° 快速自转 + 轻轻一蹦 + 眯眼 | `happySpin` 0→1 的缓动进度叠加到 `spinOffsetDeg` |
| **闲置** | 8s 无操作 | 临时层归零，回到当前预设的自动动画 | 计时器重置 `spinOffsetDeg/lookOverride/squash/...` |

- 反馈：`haptic`（`SettingsScreen` 已有参数）控制是否触发轻震；不新增权限。
- 所有互动冲量都是「叠加在预设动画之上的临时层」，不破坏预设本身的周期与相位；退出页面即释放。

---

## 5. 可调参数面板

两档呈现：**常用（默认展开）** + **高级（折叠）**。数值与范围全部对齐 `logo-studio.html`：

**动作预设（chip 一行）**：`标准`（网页版 `DEFAULTS`：12s/3.6s/1.0/22°/48/…/内半径 80%）＋已有的 `AFK / 思考 / 搜索 / 气泡呼吸 / 轻柔呼吸` 共 6 个。点按即切换，复用 `VaporLogo` 原有的 650ms 平滑插值。

**常用参数**（每组一个 `VaporGroupTitle`）：

| 组 | 控件 | 范围 / 默认 |
|---|---|---|
| 云朵 | 自转速度（BPM） | 1–150，默认 5.0（= 周期 12s） |
| 云朵 | 自转方向 | 顺时针 / 逆时针 |
| 云朵 | 云朵大小 | 20–125%，默认 100% |
| 眼睛 | 往返周期 | 0.3–30s，默认 3.6s |
| 眼睛 | 轨道幅度 | 0–200%，默认 100% |
| 呼吸 | 开关 + 幅度 + 节奏 | 0–90%（默认 10%）、1–300 次/分（默认 14） |
| 形状 | 内半径 | 0–100%，默认 80%（100% = 正圆，0% = 六瓣花） |

**高级（默认折叠）**：
- 眼睛收缩（眨眼）：开关、幅度 0–90%（默认 10%）、节奏 1–300 次/分（默认 14）
- 轨道：倾角 0–90°（默认 22°）、弯曲 0–150（默认 48）
- 内半径动画：开关、幅度 0–100%（默认 ±8%）、节奏 1–240（默认 10）
- 缓动：下拉预设（平滑缓入缓出 / 线性 / 标准缓入缓出 / 快启慢停 / 慢启快停）
- （P2）显示轨道 / 手柄拖动

**底部**：`重置标准`（当前预设恢复 `DEFAULTS`）；`随机玩一下`（在合法范围内随机一套参数，制造惊喜）。

---

## 6. 数据与持久化

新增 `app/.../LogoToySettings.kt`（与 `AppearanceSettings.kt` 同款范式）：

```kotlin
@Serializable
data class LogoToySettings(
    val presetId: String = "standard",
    val cloudSpin: Boolean = true, val cloudSpinPeriod: Float = 12f, val cloudSpinDir: Float = 1f,
    val rotAuto: Boolean = true, val rotPeriod: Float = 3.6f, val rotAmp: Float = 1f,
    val orbitTilt: Float = 22f, val orbitBend: Float = 48f,
    val ballAuto: Boolean = true, val ballPeriod: Float = 3.6f, val eyeGain: Float = 1f,
    val eyeShrink: Boolean = true, val eyeShrinkAmp: Float = 0.10f, val eyeShrinkRate: Float = 14f,
    val scale: Float = 1f, val breathe: Boolean = true, val breatheAmp: Float = 0.10f, val breatheRate: Float = 14f,
    val innerRatio: Float = 0.80f, val innerAnim: Boolean = false, val innerAmp: Float = 0.08f, val innerRate: Float = 10f,
    val ease: List<Float> = listOf(0.37f, 0f, 0.63f, 1f),
)
fun LogoToySettings.clamped(): LogoToySettings  // 越界/NaN 收敛到合法范围
class LogoToyStore(context: Context)           // prefs "vapor_logo_toy"，JSON 存取
```

接线：
- `ChatViewModel.kt`：`private val logoToyStore = LogoToyStore(application)`；`var logoToy by mutableStateOf(logoToyStore.load())`；`fun updateLogoToy(next: LogoToySettings) { val n = next.clamped(); logoToy = n; logoToyStore.save(n) }`。
- `MainActivity.kt` 调 `SettingsScreen` 处多传 `logoToy = viewModel.logoToy` 与 `onLogoToyChange = { viewModel.updateLogoToy(it) }`。
- `SettingsScreen` 新增两个参数并透传给 `VaporToyScreen`（第 9 页）。

> 说明：预设选择只切 `presetId` 并回填该预设的默认参数；一旦手动改滑条即视为自定义（`presetId = "custom"`），重启 App 仍保留上次调到的那套。

---

## 7. 代码改动清单

| 文件 | 改动 | 预估 |
|---|---|---|
| `ui/components/VaporLogo.kt` | 1) `VaporLogoMotion`、`LiveParams`、`drawVaporLogo` 从 `private` 提升为 `internal`；2) `VaporLogoMotion` 增加临时交互层：`spinOffsetDeg / spinVelocity / lookOverride: Float? / squash / blinkImpulse / wobbleDeg / happySpin`，在 `step()` 尾部积分衰减，绘制时叠加；3) 新增 `stepToy(dt, target)`（或 `step` 重载）处理手动叠加；4) `retarget(preset)`：同一预设对象被滑条实时改参时直接写 `to`（短平滑 100–150ms），避免每次滑条 tick 都走 650ms 造成「慢半拍」；5) 新增 `InteractiveVaporLogo(preset, modifier, tint, playing, controller)` 组合函数（或独立文件）；**不改动**现有 `VaporLogo(...)` 的签名与行为。 | +150–200 行 |
| `VaporToyScreen.kt`（新） | 玩具页：舞台 + 手势状态机（`awaitEachGesture` 自写，统一处理单指拖/戳/双击与双指捏，避免多个 `pointerInput` 互相抢事件）+ 预设 chip + 参数面板 + 重置/随机。 | ~450 行 |
| `LogoToySettings.kt`（新） | 数据类 + `clamped()` + `LogoToyStore`。 | ~120 行 |
| `SettingsScreen.kt` | 关于组新增一行；`when(level)` 新增 `9 ->`；签名 +2 参数并透传。 | ~25 行 |
| `MainActivity.kt` | 传 `logoToy` / `onLogoToyChange`。 | ~4 行 |
| `ChatViewModel.kt` | Store 字段 + 状态 + `updateLogoToy`。 | ~12 行 |
| `VaporSelfControlLogic.kt` | （可选）`"logo_toy" -> 9` 与 hint 追加。 | ~3 行 |
| `docs/LOGO_TOY_PLAN.md` | 本计划。 | — |

---

## 8. 分阶段实施

**P0 · 能玩起来（一次交付）**
1. 关于列表入口 + 第 9 页路由 + 玩具页骨架。
2. 舞台渲染（复用 `VaporLogo` 走 `标准` 预设）。
3. 三个核心手势：拖云旋转（带惯性）、拖眼睛跟手、戳一下 Q 弹眨眼。
4. 6 个动作预设 chip（标准 + 现有 5 个）。
5. 常用参数滑条：自转速度/方向、云朵大小、轨道幅度/周期、呼吸幅度/节奏、内半径。
6. `LogoToySettings` 持久化（`ChatViewModel` → `MainActivity` → `SettingsScreen` 透传）+ 重置标准。
7. 编译 + 单元测试 + `assembleDebug`，真机安装截图验收。

**P1 · 好玩一点**
- 双指捏合改大小、双击开心转圈；
- 高级折叠面板（倾角/弯曲/缓动预设/眨眼/内半径动画）；
- 随机玩一下；触感反馈接入 `HapticFeedbackSettings`；
- 可选：应用内入口直达 `logo_toy`（模型不提供切页工具）。

**P2 · 锦上添花（按需）**
- 「把玩具造型应用到聊天页 / 抽屉 Logo」开关（同一渲染器天然可复用）；
- 导出当前帧 SVG / 存 PNG（对齐网页版导出）；
- 轨道可视化与手柄拖动（`showPath`），自定义缓动曲线编辑器。

---

## 9. 验收与风险

**验收**
- `.\gradlew.bat :app:testDebugUnitTest :vapor-provider:test --console=plain` 通过。
- `.\gradlew.bat :app:assembleDebug --console=plain` 通过，真机安装。
- 设置 → 关于 → Vapor 小玩具可进入；返回键先回设置根页（`goBack` 逻辑）。
- 聊天页空态 / 抽屉的 `VaporLogo` 动画与现在完全一致（未改原调用路径）。
- 杀掉 App 重开，上次调好的参数还在。

**风险点与对策**
1. **手势冲突**：舞台固定不滚动；单指纵向滑动仍分发给父级滚动，横向拖/点按/双指捏由舞台消费。用单个 `awaitEachGesture` 状态机，按下后按位移阈值区分「戳」与「拖」。
2. **实时改参的插值延迟**：`step()` 目前仅在 `preset.id` 变化时重设 `to` 目标并走 650ms 插值；滑条连续改参要单独走「快速重定位」（短平滑或直写 `to`），否则手感拖沓。
3. **透明镂空渲染**：眼睛靠 `BlendMode.Clear` + `CompositingStrategy.Offscreen` 挖空，舞台底板需画在 Canvas 外部（`Box` 背景），不要把底色画进同一个离屏层。
4. **性能**：单 Canvas，与现网 Logo 同频（AFK 30fps / 运动态满帧，已有 `VaporEffects.powerSave` 降档）；互动冲量全为纯数学字段，无额外分配。
5. **预设数据一致**：`VaporLogoPreset` 缺 `showPath` 字段（网页版有、Compose 未用），P0/P1 不涉及；`ease` 在 Compose 是 `FloatArray`，持久化用 `List<Float>` 转换。

---

## 10. 待确认

1. 入口名字用 **「Vapor 小玩具」** 还是「Logo 玩具 / 摸摸 Vapor」？
2. 玩具里改出来的造型，**只留在玩具里**，还是加一个开关让它同步到聊天页空态 / 抽屉上的 Logo？（计划里列为 P2）
3. P0 先做「拖云转 + 眼睛跟手 + 戳一下」，**捏合 / 双击 / 高级参数**放 P1，是否同意？