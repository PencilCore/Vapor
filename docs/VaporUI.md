# VaporUI 设计规范

VaporUI 是 Vapor Android 客户端唯一的视觉语言。主题入口在 `app/src/main/java/studio/unl/vapor/ui/theme/`：

- `VaporUI.kt`：圆角、间距、组件度量（本次新增的唯一尺寸来源）
- `VaporCorners.kt`：形状别名，统一转发到 `VaporUI.Shapes`
- `VaporTokens.kt`：语义色 `VaporColors`、字阶 `VaporType`、尺寸 `VaporSize`、动效 `VaporMotion`
- `VaporControls.kt`、`VaporRow.kt`、`VaporOverlay.kt`、`VaporScaffold.kt`、`VaporInlineNotice.kt`：标准组件

业务代码只引用语义 token，不直接写 `Color(0x...)`、`RoundedCornerShape(...)` 或组件尺寸。

## 1. Metro 风格盘点与替换记录

盘点范围：`app/src/main/java/studio/unl/vapor` 下全部 Kotlin UI 文件。原始基线没有名为 `Metro` 的独立主题，但残留了一套「直角 + 反白 + 硬投影」的磁贴式表达。

| Metro 元素 | 文件 | 组件 / 使用位置 | 原实现 | VaporUI 替换 |
| --- | --- | --- | --- | --- |
| 直角滑轨 | `ui/components/VaporControls.kt` | `VaporSlider` 轨道、滑块 | `drawRect` 4dp 轨道 + 4×22dp 方块滑块 | 6dp 胶囊轨道 + 20dp 圆形主色滑块，`VaporUI.Slider` |
| 直角 + 硬投影滑块 | `ModelControls.kt` | 思考强度滑块 `Canvas` | 16dp 矩形轨道、8×26dp 竖条滑块、1.5dp 黑色偏移投影 | 不设小标题：16dp 胶囊轨道（两端半圆）+ 12×34dp 圆角竖条滑块、轨道内竖条刻度、1.5dp 黑色偏移投影；档位标签与说明文案紧跟轨道下方，上下留白收紧 |
| 方角开关 | `GlassUi.kt` | `GlassSwitch` | 52×32dp 方角轨道 + 方角滑块，另有独立配色 | 删除第二套实现，委托 `VaporSwitch`（52×30dp 胶囊 + 24dp 圆钮） |
| 细边方角开关 | `ui/components/VaporControls.kt` | `VaporSwitch` | 8dp 圆角 + 2dp 描边 | 胶囊轨道 + 圆形滑块，无描边，`VaporUI.Switch` |
| 点击整块反白 | `ui/components/VaporControls.kt` | `VaporSuggestTile`、`VaporToolTile` | 按下整块变 `OnSurface`、文字变 `InverseOnSurface` | 按压改为 0.985 缩放 + 12% 状态叠加层，内容色不变 |
| 列表行按压反白 | `ui/components/VaporRow.kt` | `VaporItem` | 按下整行反白，内容色用 `lerp` 翻转 | 按压缩放 + 状态叠加层，语义内容色恒定 |
| 方角底部弹层 | `ui/components/VaporOverlay.kt` | `VaporSheet`、确认弹层、输入弹层 | 方角底部面板、48×4dp 方角拖拽条 | 顶部 24dp 圆角 `VaporCorners.Sheet`，36×4dp 胶囊拖拽条 |
| 方角描边 / 提示条 | `ui/components/VaporInlineNotice.kt` | `VaporInlineNotice` | 左侧 6dp 方色块，`border` 未指定 shape（默认直角） | 4×16dp 胶囊语义色条，12dp 圆角描边 |
| 不一致的按钮圆角 / 高度 | `GlassUi.kt`、`voice/VoiceUi.kt`、`chat/ChatNoticeRow.kt` | 弹层按钮、录音条按钮、通知行操作 | 46dp / 30dp 无圆角、36dp 未裁切 | 主按钮 48dp / 次按钮 40dp，统一 12dp 圆角或胶囊，统一状态叠加层 |
| 方角输入 / 斜杠入口 | `SlashCommands.kt` | `ComposerSlashButton`、`ComposerSlashPopup` | 34dp 方角按钮、直角描边 | 34dp + 12dp 圆角，描边使用 `VaporCorners.Soft` |
| 分段控件两套轮廓 | `SettingsUi.kt`、`ui/components/VaporControls.kt` | `SettingsSegmentBlock` / `VaporSegmentedTabs` | 外层 8dp 圆角、内层 8dp 圆角 | 外层与选中胶囊都用 `VaporCorners.Pill` |
| 方角 / 半括号图标 | `ChatScreen.kt`、`chat/ChatGlyphs.kt`、`PersonaUi.kt` | `HalfBracketArrow`、`Retry`、`Continue`、`PersonaChevron` | `StrokeCap.Square/Butt` + `StrokeJoin.Miter` | `StrokeCap.Round` + `StrokeJoin.Round` |
| 大色块 / 硬编码叠层 | `home/VirtualScreenSlots.kt`、`overlay/OverlayTaskPanel.kt`、`home/VirtualScreenCanvas.kt` | 虚拟屏卡片、悬浮胶囊、控制按钮 | 直接写 `Color(0x...)`，浅深色分支分散 | 迁移为 `OverlayGlass*`、`OverlayControl*`、`VirtualStage*` 语义 token，保留功能所需的遮罩对比 |
| 粗体数字 | `ui/theme/VaporTokens.kt` (`VaporType`) | 页面标题、统计数字 | 部分调用点随意覆盖 24–34sp Bold / 16sp Bold | 统一字阶：Display 34 Bold、PageTitle 24 Bold、CardTitle 17 SemiBold、Body 15 Medium、Caption 12 Regular；强调数字只用 PageTitle / Display |
| 硬阴影 | `ModelControls.kt`；全仓无 `Modifier.shadow` / `elevation` | 思考强度滑块投影 | `Color.Black.copy(alpha=0.50f)` 1.5dp 偏移矩形 | 仅思考强度滑块的圆角竖条滑块保留该投影；其余浮层依靠表面色与 1dp 语义描边分层，不引入阴影 |
| 硬编码色值 | 21 个 UI 文件 | 见下方迁移表 | 82 处 `Color(0x...)`，分布在组件与页面 | 除 `ui/theme/` 外全仓 0 处 `Color(0x...)` |

硬编码色值迁移表：

| 文件 | 新语义 token |
| --- | --- |
| `AnnotationReadability.kt` | `AnnotationInk` |
| `AppearanceAccent.kt` | `LightDefaultAccent`、`LightAccentOverrides`、`patternAccentFor`（装饰水印用原始强调色） |
| `ChatModeUi.kt` | `LeafGreen`、`LeafGreenTrack`、`LeafVein` |
| `chat/ChatImage.kt` | `MediaScrim`、`MediaControl*`、`MediaBorder`、`OnMedia`、`OnMediaMuted` |
| `GlassUi.kt` | 删除自绘色值，委托 `VaporSwitch` |
| `KnowledgeWorkspaceUi.kt` | `CategoryBlue/Amber/Green/Violet/Pink` |
| `ModelControls.kt` | `EffortTrack`、`EffortBlue*`、`EffortViolet*` |
| `home/VirtualScreenCanvas.kt` | `VirtualStageBackdrop`、`OnMedia` |
| `home/VirtualScreenMainUse.kt` | `VirtualStageScrim` |
| `home/VirtualScreenSlots.kt` | `OverlayGlass*`、`OverlayControl*` |
| `overlay/OverlayTaskPanel.kt` | `VirtualCaptureBackdrop` |
| `overlay/ForegroundTouchFeedback.kt` | `TouchFlowFallback`、`OnMedia` |
| `VaporColorPicker.kt` | `AnnotationInk`、`OnMedia`、`MediaBorder` |
| `voice/VoiceGlowWave.kt` | `VoiceWavePrimary/Secondary/Core` |
| `voice/VoiceUi.kt` | `VoiceCancelScrim` |
| `WorkspaceSettingsUi.kt` | `TerminalBackground`、`TerminalText` |
| `workspace/TerminalConsoleUi.kt` | `TerminalPalette`、`TerminalBackground`、`TerminalChrome`、`TerminalChip`、`TerminalChipPressed`、`TerminalText*`、`TerminalHairline`、`TerminalRunning`、`TerminalSuccess`、`TerminalError`、`TerminalWarning` |
| `ui/theme/TerminalPalette.kt` | `VaporTerminalPalette`（xterm 画布 / 正文 / 光标与选区 / ANSI 16 色，按深浅模式与强调色派生） |
| `workspace/WorkspaceScreen.kt` | `Workspace*`、`SuccessContainer`、`OnSuccessContainer`、`WarningContainer`、`OnWarningContainer`、`StateOverlayHover` |
| `workspace/WorkspaceSessions.kt` | `WorkspacePageBackground`、`PatternAccent`（起始页图案水印） |
| `workspace/LinuxSandboxUi.kt` | `Workspace*`、`OnSurfaceVariant` |

> 终端（xterm 控制台）整套配色随当前深浅模式与强调色方案切换：`VaporColors.TerminalPalette` 派生 `TerminalBackground`（浅色白底 / 深色近黑）、可读的 ANSI 16 色，以及取当前强调色的光标与选区；外围键条 / 命令面板 / 设置预览使用 `Terminal*` 语义 token（浅色白底浅灰栏深墨字、深色近黑控制台），`terminal.html` 启动时通过 `VaporTerminalBridge.getTheme()` 同步当前主题、外观变化时由 `setTheme()` 实时下发，不再写死深色。图片查看器遮罩、虚拟屏录制底等仍属于固定深底的媒体语义，继续使用 `Media*`、`VirtualCaptureBackdrop` 这类不随浅色主题翻转的 token；按钮、边框、文字仍全部来自 token。

## 2. 圆角

| Token | 值 | 用途 |
| --- | --- | --- |
| `VaporUI.Radius.Tiny` | 4dp | 小色点、微型预览块 |
| `VaporUI.Radius.Small` | 8dp | 紧凑列表内嵌块 |
| `VaporUI.Radius.Medium` | 12dp | 默认圆角：按钮、卡片、输入框、菜单、浮层 |
| `VaporUI.Radius.Large` | 16dp | 大卡片、录音卡片 |
| `VaporUI.Radius.XLarge` | 24dp | 底部弹层、底部停靠栏、贴边胶囊自由端 |
| `VaporUI.Radius.Full` | 999dp | 胶囊：chip、滑轨、开关、分段控件 |

业务代码使用 `VaporCorners`：`Soft`（12dp）、`Bottom`（24dp）、`Pill`、`Sheet`（顶部 24dp）、`Large`、`Small`、`Tiny`、`CapsuleStart/CapsuleEnd`。禁止在业务代码写 `RoundedCornerShape(...)`。

## 3. 间距

`VaporUI.Spacing` 采用 4dp 网格：

| Token | 值 |
| --- | --- |
| `Xxs` | 2dp |
| `Xs` | 4dp |
| `Sm` | 8dp |
| `Md` | 12dp |
| `Lg` | 16dp |
| `Xl` | 20dp |
| `Xxl` | 24dp |
| `Xxxl` | 32dp |

页面左右留白 16dp；卡片内边距 14dp；卡片间距 12dp；表单行垂直间距 8dp；图标与文字间距 8dp。

## 4. 字阶

定义在 `VaporType`（`VaporTokens.kt`）：

| Token | 字号 / 行高 / 字重 | 用途 |
| --- | --- | --- |
| `Display` | 34 / 40 / Bold | 首页大标题、关键数字，仅用于首屏 |
| `PageTitle` | 24 / 30 / Bold | 页面标题、统计数值 |
| `Heading` | 20 / 26 / SemiBold | 分区标题 |
| `CardTitle` | 17 / 22 / SemiBold | 卡片标题、弹层标题 |
| `Body` | 15 / 21 / Regular | 正文 |
| `BodySmall` | 14 / 20 / Regular | 次要正文 |
| `Label` | 13 / 18 / Medium | 标签、按钮辅助文字 |
| `Caption` | 12 / 18 / Regular | 辅助说明、角标 |
| `Mono` / `MonoSmall` | 13 或 12 / 等宽 | 代码、命令、终端 |

字重只用 Regular / Medium / SemiBold / Bold 四档；不再用 900 或随意放大数字制造「磁贴数字」效果。

## 5. 语义色

所有颜色从 `VaporColors` 取，按角色命名而不是按色相命名：

- 背景层级：`Background` → `Surface` → `Surface1` → `SurfaceContainerLow/Container/High/Highest` → `SurfaceOpaque`
- 顶栏背景：`TopBarScrimTop` / `TopBarScrimBottom`（顶栏背底渐变的屏幕顶端 / 栏底不透明度：深色 0.90 → 0.12，浅色 0.98 → 0.55；主界面、对话页、小帮手与二级页顶栏的遮罩共用，浅色下更实。浅色主界面例外：栏底收在 0.12（与深色同档）并同样向下 12dp 淡出，顶端 0.98 一路柔和渐隐，不在栏底硬切；栏底的薄层淡出落到 2dp 下的搜索条上不到 0.1，不影响搜索框）
- 顶栏模糊带：全应用（主界面三个分页、对话页、工作台、二级页、嵌入分页）统一用同一条 `vaporEdgeBlur` 曲线——`topExtent = 状态栏 + 顶栏 + 12dp`，从屏幕顶端满强度起用 smoothstep 渐隐到栏底以下 12dp 归零；不单独给主页把模糊带拉长到搜索区，也不叠加满强度实心区。
- 文本层级：`OnSurface`（主、标题，浅色模式为深灰 `#333333`）→ `OnSurfaceVariant`（次）→ `TextTertiary`（弱）→ `Placeholder`；正文使用 `BodyText`（浅色模式同为深灰 `#333333`，聊天回答、用户气泡、输入框正文）
- 边界：`Hairline`（分割线）、`OutlineVariant`（弱描边）、`Outline`（控件描边）、`BorderSubtle` / `BorderStrong` / `GlassBorder`
- 强调色：`Primary`、`OnPrimary`、`PrimaryTint`、`IconAccent`（功能图标）、`LogoAccent`、`PatternAccent`（浏览器默认页图案等淡化装饰水印：浅色不压暗、保留所选强调色色相，近白 / 无彩回落默认蓝）、`SelectionFill` / `OnSelectionFill`（实心选中块）；`Error`、`Warning`、`Success`
- 状态层：`StateOverlayHover`、`StateOverlayPress`
- 浮层：`Scrim`、`GlassSurface*`、`PopoverSurface`、`SheetSurface`
- 媒体：`MediaScrim`、`MediaControlSurface*`、`OnMedia`、`OnMediaMuted`
- 工作台 / 终端：`Workspace*`、`Terminal*`、`TerminalPalette`；工作台两块预览卡片（浏览器 / 终端）在浅色模式下沿卡片外沿描一圈 1dp 淡边框 `WorkspaceFrameBorder`（低透明度墨线，画在常驻 WebView 宿主之上；深色模式为透明、保持无边框）
- 状态容器：`*Container` 与 `On*Container` 成对使用

规则：

1. 正文与背景的对比度在浅色与深色下都需 ≥ 4.5:1；弱文字仅用于非关键说明。
2. 浅色与深色主题必须同时为新增 token 提供值；用 `VaporColors.isLight` 分支，不在调用点分支。
3. 固定深底的媒体区域（图片查看器遮罩、虚拟屏录制底等）使用对应固定 token，不把浅色主题的 `OnSurface` 直接盖上去；终端不在此列——它跟随深浅模式与强调色（`TerminalPalette` / `Terminal*`），浅色下是白底墨字 + 浅底可读的 ANSI 配色，深色下是近黑控制台。
4. 颜色不做「按下反白」：按压只改变透明度叠加层与缩放。
5. 浅色模式的强调色「克制落点」：只落在语义强调槽位——`Primary`（开关 / 滑块 / 主按钮 / 分区标题 / 标签）、`IconAccent`（顶栏、操作栏、工具等功能图标；`VaporIconButton` / `VaporIcon` 默认色）、`LogoAccent`、`SelectionFill` / `OnSelectionFill`（分段页签、筛选 chip、模式胶囊的实心选中块）；思考过程（工作过程）左侧小标志——摘要行小 Logo、思考 / 工具时间线节点徽章——浅色下也统一用 `Primary`，深色保持原来的墨白。文字仍走中性的 `OnSurface` / `OnSurfaceVariant` / `TextTertiary`，正文走 `BodyText` 的深灰墨色（浅色 `#333333`）；描边 / 分割线 / 按压叠层保持中性黑透明。不要把整张令牌表染成强调色（文字、边框全变强调色会显得滥用）。深色模式下这些槽位与原来的 `OnSurface` / `InverseOnSurface` 同值，观感不变。浏览器默认页的 Logo 图案水印在浅色模式下取 `PatternAccent`（未压暗的强调色原色）淡化铺底，保证图案呈所选强调色而不是压暗后的墨灰。
6. 纯色背景（`AppearanceSettings.solidBackgroundColor` / `lightSolidBackgroundColor`）只通过 `VaporPalette.canvas` 覆写页面底色 `SurfaceOpaque`，**不改变** `effectiveLight()` 与深浅令牌（深浅只由主题模式 / 系统深浅决定）。深色与浅色各存一套独立背景配置（图片 / 渐变 / 纯色 / 模糊 / 透明度），实际渲染按生效明暗模式取 `appearance.background(isLight)`；有图片或渐变背景时，页面底色透明度 0–100% 线性对应不透明度 100%–0%。
7. 默认强调色 / 蓝色预设取 Logo 蓝 `#00B0FF`（`design/VAPOR.svg` 的 rgb(0,176,255)），浅色模式下也直接用 `#00B0FF` 本身、不压暗；其余彩色预设采用莫兰迪配色（低饱和灰调）：青 `#6E9C97`、绿 `#85A283`、黄 `#C9B071`、橙 `#C99470`、红 `#B5736B`、粉 `#C7959B`、紫 `#9C8BA8`（桌面图标底板 `ic_launcher_bg_*` 与 `VaporAppIcon` 同名同色）。浅色模式下预设色查 `LightAccentOverrides` 的浅色专用色：白色预设（浅色下显示为「默认」）与自动取色的近白回落色也用 Logo 蓝 `LightDefaultAccent`（`#00B0FF`，与蓝色预设同色、不压暗），莫兰迪预设压到各自色相下可读的墨色（约 4.6:1）；**预设替换表只对预设生效**，自定义 / 自动取色保留 HSV 色相与饱和度，只二分压明度到相对亮度 ≤ 0.16（避免发灰、色相走样），自定义色不会被预设的浅色替换色覆盖。

## 6. 组件规范

### 按钮

- 标准高 48dp；紧凑文字按钮 40dp；圆角 12dp（`VaporCorners.Soft`）。
- 主按钮 `Primary` 底 + `OnPrimary` 字；次按钮透明底 + `Outline` 1dp 描边 + `OnSurface` 字；危险按钮 `Error` 底 + `OnPrimary` 字。
- 图标 18–20dp，与文字间距 6–8dp；按压缩放 0.985 + 状态叠加层，禁用透明度 42%。
- 统一实现：`VaporButton`、`VaporIconButton`、`GlassDialogButtons`。不再新增自绘按钮。

### 卡片

- 圆角 12dp，1dp 语义描边，内边距 14dp（`VaporCard`）。
- 默认表面 `ComposerSurface` + `ComposerBorder`；信息卡可用 `Surface1`；选中态用 `SurfaceContainerHigh`，不使用整块主题色填充。
- 聊天页用户消息气泡与上翻历史时的 ↑/↓ 悬浮按钮：浅色与输入框同款（`UserBubbleSurface` / `ChatJumpSurface` 取 `ComposerSurface` 纯白底，描边取 `ComposerBorder`），深色维持 `SurfaceContainerHighest` 抬升灰。
- 列表行最小高 56dp，双行 66dp；可点击行必须使用 `vaporPressScale` + `vaporPressOverlay`。

### 输入框

- 最小高 48dp，圆角 12dp，1dp 边框；聚焦时边框转 `Primary`，光标 `Primary`。
- 水平内边距 12dp，垂直 10dp；占位文字 `Placeholder`，正文 `OnSurface`。
- 统一实现：`VaporTextField`、`GlassInputField`。

### 滑条

- 轨道高 6dp，圆角 `Full`；滑块 20dp 圆形，触碰高度至少 40dp。
- 已选填充 `Primary`（特殊语义滑条可用成对 token，但形状不变）；未选轨道 `SurfaceContainerHighest`。
- 支持点按与拖动；禁用透明度 42%。

### 开关

- 52×30dp，圆角 `Full`；滑块 24dp 圆形，内缩 3dp，行程 22dp。
- 关闭轨道 `SurfaceContainerHighest`、滑块 `OnSurfaceVariant`；开启轨道 `Primary`，滑块按主题对比度取 `OnPrimary` / `OnSurface`。
- 颜色 90ms、位移 140ms；只保留 `VaporSwitch` 一套实现。

### 底部弹层

- 顶部圆角 24dp，背景 `SheetSurface`，顶部 1dp 亮线；最大高度 78% 屏高。
- 拖拽条 36×4dp 胶囊；进入 320ms，退出 200ms；遮罩 `Scrim`。

## 7. 验证清单

1. `rg -n "Color\(0x" app/src/main/java/studio/unl/vapor --glob '*.kt'` 仅命中 `ui/theme/VaporTokens.kt`（含由运行时 RGB 构造不透明主题色的 `opaqueRgb(Int)`，业务页面不得自行位或拼色）。
2. `rg -n "RoundedCornerShape\\(" app/src/main/java/studio/unl/vapor --glob '*.kt'` 仅剩系统弹层 / 动态展开进度等必要位置，且全部使用 `VaporCorners.*Radius`。
3. 浅色、深色各打开：首页、对话页、设置页、知识库、虚拟屏、终端、浏览器、语音卡片；检查文字层级、描边、分割线、卡片与背景区分度一致。
4. 长按建议卡片、工具卡片、列表行：只出现缩放 + 透明叠加，不出现整块反白。
5. 点按开关、滑条、分段控件、底部弹层：圆角与拖拽条均为胶囊 / 12dp / 24dp。
6. 编译：`gradlew.bat :app:compileDebugKotlin --console=plain --no-daemon`。