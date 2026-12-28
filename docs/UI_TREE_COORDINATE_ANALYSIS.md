# 模型读图点错：坐标空间根因分析与修复

## 1. 坐标空间约定

- 内部一律在**源显示器像素空间**存数据：界面树原始文本、观察快照/摘要/增量比对、无障碍手势都落在 main display 或虚拟屏的 `width × height`。
- 给模型看的附图**必须与屏幕同分辨率（1:1，不缩放）**：`DisplayVisionPolicy.VISION_IMAGE_MAX_SIDE = 0`（屏幕缩放必须和屏幕一致），1080×2376 的屏幕读屏图就是 1080×2376，主屏/虚拟屏一致；不再提供 `max_size` 降采样参数（落盘给用户看的截图同样是原图）。
- **读屏图坐标系（模型空间）= 屏幕像素**：模型侧坐标就是屏幕的像素坐标（原点左上角，x 向右、y 向下，范围 `0..屏宽-1 × 0..屏高-1`）——附图本身就是屏幕原分辨率截图，所见即坐标。界面树文本（节点中心 `(cx,cy)`、可交互 `[l,t,r,b]`、窗口 `bounds=(l,t,r,b)`、主屏几何行 `screen=WxH ...`，以及输入框摘要）由 `DisplayVisionPolicy.treeToModelSpace` 换算到读屏图像素空间（与源屏 1:1 时原样返回，保留比例换算兜底任何缩图情形）；模型照抄树里的坐标，或直接给目标在截图里的像素位置后调 `tap/swipe/sequence`；输入侧在 `AgentDisplay.modelToSourceX/Y`、`ForegroundModelSpace` 里自动换算回源屏像素。每次附图（`ui` / `screenshot` / 动作后画面 / 恢复画面）都会把这张图的像素尺寸记录为模型坐标空间（= 屏幕像素）；屏幕旋转或尺寸变化导致坐标空间变化时，动作后增量树失效、自动回退全量树。没有附图的文本模型坐标空间同样是屏幕像素（1:1）。
- 节点行内坐标：`(cx, cy)` 为中心落点；可交互节点额外带 `[l,t,r,b]` 完整 bounds。
- 主屏界面树头部固定一行屏幕几何信息：`screen=WxH status_bar=S nav_bar=N cutout=C`（同样位于读屏图坐标空间，即屏幕像素），供模型识别顶部系统栏 / 刘海偏移。

## 2. 根因清单

### 2.1 附图像素空间与界面树坐标系不一致（最高频）
（历史问题；曾出现附图被缩放或界面树仍是源屏像素，模型在附图上估位置或拿树里坐标混用就整体偏移、点到相邻控件。现统一为「模型坐标 = 屏幕像素，附图与屏幕 1:1 不缩放」：附图与界面树永远同一坐标系，界面树/提示词/回包都会写明当前坐标范围 `${屏宽}x${屏高}`，见 §1）
- 触发条件：视觉模型只能看附图估位置（自绘/游戏/WebView 外壳），或旧上下文/换模型残留旧空间坐标（如旋转屏幕后）。
- 现有防线：工具描述、界面树头部、`OUT_OF_BOUNDS` 与成功回包统一声明「坐标 = 屏幕像素（与所附截图同尺寸、1:1 不缩放），原点左上角」；附图附带说明直接要求按图上像素位置给坐标；输入侧统一自动换算回源屏像素，多模态网关服务端再缩图不影响（模型看的是它实际收到的那张图；若网关二次缩图导致模型按收到图估坐标，属网关侧行为，Vapor 无法感知）。

### 2.2 缩放与宽高比
附图与屏幕 1:1、不缩放，宽高比即屏幕宽高比；源屏存在分屏 / 横竖屏切换 / 虚拟屏重建时，以最新界面树与附图尺寸为准（每次附图都重新记录坐标空间）。
- 触发条件：虚拟屏被 resize、旋转、多屏并列时取帧。

### 2.3 状态栏 / 刘海偏移
应用视图 bounds 通常已扣除状态栏与导航栏；截图顶部仍含状态栏，刘海区域占据顶部一部分高度。模型从附图估计「第一行按钮」的 y 时，如果没有减去状态栏 / 刘海高度，落点会偏高，命中状态栏或被遮挡区域。
- 触发条件：沉浸式 / edge-to-edge 页面、顶部有刘海的机型。

### 2.4 截图与界面树不同步
- 帧陈旧：helper 回退最近缓存帧并标 `fresh=false`；模型看到的画面可能早于当前界面树。
- 非原子采集：截图与界面树分两次读取，页面在中间跳转 / 滚动，导致「树是新的、图是旧的」或反之。
- 黑帧 / 空帧被当成成功画面（历史问题，已在取帧侧拒绝）。

### 2.5 悬浮窗坐标混入
主屏悬浮窗（小帮手、胶囊、悬浮球）节点也在主屏坐标空间里；界面树若把这些窗口与底层应用并列，模型可能把悬浮控件当成目标应用内容点击。当前已按包名 / 窗口标记 / 标题过滤自有窗口。给模型的主屏截图同理：Vapor 自己的无障碍浮层（悬浮球 / 悬浮胶囊等）不再出现在模型画面里，而是用浮层下方窗口的实时画面补齐对应矩形（`VaporAccessibilityService.captureOverlayFreeScreenBitmap`），模型看到的是浮层下面真正的应用界面；点击 / 滑动注入期间浮层整窗触摸穿透（`setInjectionShield`），不受模型操作影响。

### 2.6 越界落点
模型给出的坐标超出源屏宽高时，旧路径直接注入手势，落点被系统裁掉或落到边缘控件；主屏 tap / swipe 此前未做显式边界夹紧。

## 3. 本次落地的修复

| 编号 | 问题 | 修复 | 位置 |
|---|---|---|---|
| F1 | 状态栏 / 刘海偏移不可见 | 界面树头部输出 `screen=WxH status_bar nav_bar cutout` 几何行；`ScreenGeometry` 经 `WindowMetrics` 读取 insets，低版本回退资源尺寸 | `display/ScreenGeometry.kt`、`VaporAccessibilityService.decorateMainDisplayText` |
| F2 | 越界落点 | 主屏 `tapAt` / `swipe` 入口先把坐标夹紧到 `displayMetrics` 宽高，再走拟人抖动与手势派发 | `VaporAccessibilityService.tapAt` / `swipe` |
| F3 | 附图 / 树坐标系不一致 | 模型坐标 = 屏幕像素（附图与屏幕 1:1、不缩放）：界面树/输入框摘要/几何行由 `treeToModelSpace` 换算到读屏图像素空间（1:1 时原样返回）；`tap/double_tap/long_press/swipe/capture_input/sequence` 入参在 `AgentDisplay` / `ForegroundModelSpace` 按同一比例换算回源屏；每次附图记录读屏图像素尺寸为模型坐标空间（`setModelSpace`，与屏幕同尺寸；文本模型/无图=源屏像素），坐标空间变化时增量树自动回退全量；虚拟屏动作后附图与重置/重启/首屏树、主屏 `ui`/`screenshot` 均用同一读屏图坐标 | `display/DisplayVision.kt`、`display/AgentDisplay.kt`、`display/VirtualDisplayManager.kt`、`VirtualDisplayTools.kt`、`ForegroundTools.kt` |
| F4 | WebView / 容器内容读不到 | 进入 WebView 子树后放宽可见性判定（仍要求非空 bounds）；节点文本合并 `text → contentDescription → stateDescription`；容器节点（WebView/ScrollView/LinearLayout）即使无文字也保留占位行；标记位补 `长`（长按） | `VaporAccessibilityService.collectDisplayNode`、`display/host/HostTree.collectDisplayNode` |

## 4. 残留风险与后续建议

- **旧上下文/跨轮次坐标**：模型无需自己换算；坐标始终等于屏幕像素（附图与屏幕 1:1）。旋转 / 重启 / 屏幕尺寸变化后坐标空间可能变，以最新 `ui/screenshot/action` 回包里的树和尺寸为准（坐标空间变化时增量树回退全量树、主屏观察凭据直接判 `STALE_SNAPSHOT`）；虚拟屏 `OUT_OF_BOUNDS` 提示按屏幕像素尺寸取坐标。
- **帧陈旧标注**：附图携带 `fresh` / `ageMs`，模型侧规则可据此优先信界面树；陈旧帧不用于点击定位。
- **分屏 / 折叠屏**：`WindowMetrics` 随窗口变化，几何行每次随界面树重新读取，避免缓存旧尺寸。
- **自绘游戏 / Canvas 页面**：无障碍节点为空时只能靠附图；这类页面点错概率天然偏高，需要视觉模型直接给出它在所附截图里的像素位置，再由工具按同一比例换算回源屏像素。

## 5. 界面树对外接口（自动化组）

结构化快照定义在 `vapor-android/display/UiTreeSnapshot.kt`，与紧凑文本树同一份节点遍历结果。

### 5.1 `UiTreeNode`

| 字段 | 类型 | 说明 |
|---|---|---|
| `text` | `String` | 节点主文本（`AccessibilityNodeInfo.text`） |
| `description` | `String` | 内容描述（`contentDescription`） |
| `className` | `String` | 控件类名短名（去掉包名） |
| `viewId` | `String?` | 视图 id 短名（去掉 `package:`） |
| `bounds` | `Rect` | 屏幕坐标系下的节点完整 bounds（`getBoundsInScreen`） |
| `clickable` | `Boolean` | 是否可点击 |
| `longClickable` | `Boolean` | 是否可长按 |
| `editable` | `Boolean` | 是否输入框 |
| `scrollable` | `Boolean` | 是否可滚动 |
| `checkable` / `checked` | `Boolean` | 勾选状态 |
| `selected` / `focused` / `enabled` | `Boolean` | 选中 / 聚焦 / 可用 |
| `visible` | `Boolean` | 无障碍可见性（WebView 子树放宽后的原始值） |
| `children` | `List<UiTreeNode>` | 子节点 |
| `centerX` / `centerY` | `Int` | bounds 中心，默认落点 |
| `label` | `String` | 展示标签：`text` 为空时取 `description` |

### 5.2 `UiTreeSnapshot`

| 字段 | 类型 | 说明 |
|---|---|---|
| `displayId` | `Int` | 来源显示器 |
| `windowCount` | `Int` | 应用窗口数 |
| `activePackage` | `String` | 前台窗口包名 |
| `activeTitle` | `String` | 前台窗口标题 |
| `windowSignature` | `String` | 窗口 id / type / pkg / title 签名，用于识别页面切换 |
| `availableDisplayIds` | `List<Int>` | 当时无障碍通道可见的显示器 |
| `nodes` | `List<UiTreeNode>` | 各窗口根节点 |

### 5.3 入口函数

```kotlin
// 服务端实例（主线程调用）
fun buildUiTreeSnapshot(displayId: Int): UiTreeSnapshot

// 对外挂点（协程调用，服务未连接返回 null）
suspend fun VaporAccessibilityService.captureUiTree(displayId: Int): UiTreeSnapshot?
```

### 5.4 紧凑文本树行格式（模型 / 老接口沿用）

```
<缩进>「<label>」#<viewId>[<标记>]<ClassName>提示「<hint>」(<cx>,<cy>)[<l>,<t>,<r>,<b>]
```

标记单字：`点` 可点击、`长` 可长按、`输` 输入框、`滚` 可滚动、`勾/未` 勾选、`选` 选中、`焦` 聚焦、`禁` 不可用。完整 `bounds` 仅可交互节点附带；纯文本节点只给中心坐标。
