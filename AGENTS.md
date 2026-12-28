# AGENTS.md

本文件是给 AI 编码代理（Codex、Claude Code、Cursor、Copilot 等）的**仓库级工作约定**，每次开工先读。
人类贡献规范见 [CONTRIBUTING.md](CONTRIBUTING.md)；架构、流转与扩展指南见 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)。两者冲突时以 CONTRIBUTING.md 为准。

## 1. 项目速览

- Vapor：开源的 Android Phone Use 智能体。Kotlin 2.4.21 + Jetpack Compose，`minSdk = 26` / `targetSdk = 37`，`applicationId = "studio.unl.vapor"`，当前 `0.1.0`（versionCode `2026122801`）Beta。
- 10 个 Gradle 模块：
  - **纯 JVM（7 个，禁止 `import android.`）**：`vapor-core`（Agent 循环）、`vapor-provider`（Anthropic Messages / Gemini / OpenAI 兼容流式）、`vapor-orchestrator`（提示词 / 工具注册 / 技能 / 审批 / 压缩 / 重试 / 子代理）、`vapor-web`、`vapor-knowledge`、`vapor-browser-bridge`、`vapor-mcp`。
  - **Android**：`vapor-data`（Room v26，18 张表）、`vapor-android`（权限 / 设备工具 / 无障碍 / Root / Shizuku / 虚拟屏）、`app`（Compose 客户端）。
- 路径注意：`vapor-*` 的 Android Library 源码在 `src/main/kotlin/...`（不是 `java/`）；`app` 在 `src/main/java/studio/unl/vapor/...`。Android 模块 namespace 是 `com.pencilcore.vapor.*`，与 `applicationId` 不同，**不要"顺手统一"**。
- 权威文档：`docs/DEVELOPMENT.md`（全局开发文档）、`docs/settings-fields.md`（设置字段台账）、`docs/PERMISSIONS.md`、`docs/prompt-architecture.md`、`docs/VaporUI.md`、`docs/PLAN.md`（现状与路线）。

## 2. 环境与命令（PowerShell，仓库根目录）

JDK 21 + Android SDK（`compileSdk = 37`）。

```powershell
# Debug APK → app/build/outputs/apk/debug/Vapor-debug.apk
.\gradlew.bat :app:assembleDebug --console=plain

# 全量单元测试（与 CI 一致）
.\gradlew.bat :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test :vapor-knowledge:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain

# vapor-mcp 单独跑（CI 暂未包含）
.\gradlew.bat :vapor-mcp:test --console=plain

# 设置字段台账校验（改设置后必跑）
python tools/check_settings_fields.py
```

- 纯 JVM 模块用 `:模块:test`，Android 模块用 `:模块:testDebugUnitTest`；只改某个模块就先跑该模块（仅在用户明确要求跑测试时）。
- CI（`.github/workflows/ci.yml`）只跑单元测试 + Debug 构建，不跑真机、不发布 Release。
- **不编译，除非用户明确要求**：默认只改源码与文档，不跑任何 Gradle 命令（`compile*` / `assemble*` / `test*` / `lint` 都算），不打包 APK、不装机；用户明确说"编译 / 构建 / 打包 / 安装 / 跑测试"才执行。没跑过的验证不要写成"已验证"。

## 3. 红线（违反任何一条都要停下来改方案）

1. **单一 Agent 循环**：新能力只通过 `vapor-core` 的 hook 或 `vapor-orchestrator` 组件接入；`app` 层不得再写第二套 Agent 循环或工具分发。
2. **纯 JVM 边界**：`vapor-core` / `vapor-provider` / `vapor-orchestrator` / `vapor-web` / `vapor-knowledge` / `vapor-browser-bridge` / `vapor-mcp` 不得出现 `import android.`；需要设备信息时用接口 / 回调注入。
3. **工具是数据**：注册时写清 `group`、`exposure`（`DIRECT` / `DEFERRED`）、`sensitive`；设备工具另填 `capability`、`tier`、`grantable`；注册时带 `keywords = specOf(名称).keywords`；名称 / 图标 / 结果样式变更同步 `work/ToolPresentation.kt`。
4. **默认安全**：读取隐私数据（剪贴板、通知、短信、联系人、相册、定位、屏幕）或执行系统动作（点击、拨号、发短信、Root、打开应用）的工具默认 `sensitive = true`、`grantable = true`；缺权限不崩溃、不静默失败，统一走 `gate.isAvailable(...)` / `gate.status(...)` 返回"缺什么 + 去哪里开"；`CapabilityGate` 是唯一判定来源；敏感工具结果不入库（落库替换为占位）。
5. **改设置 = 改代码 + 改同一份文档**：新增 / 修改 / 删除设置字段时，同一提交内同步 `docs/settings-fields.md`，并跑 `python tools/check_settings_fields.py`。`VaporSettings` 新字段必须带默认值并在 `normalized()` 收敛；改名 / 删字段 / 改类型 / 改语义时 +1 `VAPOR_SETTINGS_SCHEMA_VERSION` 并在 `SettingsStore.migrateSettingsJson` 补升级；**所有设置项默认都要能让模型通过 `vapor_update_settings` 修改**：核心键加进 `VaporSettingsRegistry.kt`，其余域加进 `VaporSettingsRegistryExtra.kt`（确属只读 / 非设置项的写入 `VaporSettingsRegistryCoverageTest` 的排除表并注明理由）。**例外**：`toolApproval.*`、`privacy.*`、`mcp.security.*` 是只允许用户手动修改的安全域（`MODEL_FORBIDDEN_SETTING_PREFIXES`），模型不可写，也不要往这些域里加模型可改的键。
6. **数据只增不改语义**：Room 当前 v22（17 张表）。改实体必须新增 `Migration`、+1 `VAPOR_DB_VERSION`（伴生 `DB_VERSION` 同步）、把迁移加入 `VaporDatabase.migrations()`，并提交 KSP 新生成的 `vapor-data/schemas/*.json`；改 `MessageRecord` 字段 +1 `CURRENT_SCHEMA_VERSION` 并在 `MessagePayloadCodec.migrate` 补分支；SharedPreferences JSON（设置、人格、用户人设等）必须走带 `schemaVersion` 的解码入口，解码失败原文留档、不静默覆盖；改备份内容 / 格式时提升 `VaporBackup.FORMAT_VERSION`。
7. **隐私边界**：会话脱敏默认关闭（新会话同样关闭），模型不能主动开启——只有本地规则命中或用户手动触发才生效；模型只能用 `request_unredacted` 向用户申请；用户手动上传的文件不应用脱敏；`vapor_privacy_vault.xml` 永不进备份；不把真实密钥、手机号、短信、联系人、未脱敏日志 / 截图写进代码、文档、提交或回复。
8. **开源纯洁性**：不得复制或改写其他同类项目的代码与注释，只借鉴思路并在注释里注明"参考思路、独立实现"；新依赖先确认 GPL-3.0 兼容，统一走 `gradle/libs.versions.toml`，在 `THIRD_PARTY_NOTICES.md` 登记来源、版本 / commit、许可证；AI 给出的高度具体算法要找到上游出处。
9. **多语言（i18n，6 种）**：界面文案以中文原文写在代码里，渲染层 `VaporText` 自动查词典；新增文案要进词典——英文 `i18n/VaporStringsEnPartN.kt`、繁中 `i18n/VaporStringsZhHantPartN.kt`、日 / 韩 / 西 `i18n/VaporStrings{Ja,Ko,Es}PartN.kt`（固定文案 `vEnExactN()`，带变量 `vEnPatternN()` 用 `{}` 占位）；Toast / 通知等非渲染路径用 `VaporI18n.localize(...)`；改完同步词典（用户要求验证时再跑 `VaporI18nTest`）。
10. **UI 用 VaporUI**：只用 `ui/components`、`ui/theme` 的组件与 Token（颜色、字号、间距），不新起样式；全屏边到边；新增顶层页在 `MainActivity.kt` 的 `depth`（0 对话 / 1 设置 / 2 编排 / 3 记忆库 / 4 用量）与应用内导航（`MainActivity.kt` 的 `navigation` 消费）登记；模型工具不提供切换页面能力（无 `vapor_navigate`）。
11. **提示词稳定**：提示词统一英文；通过 `PromptBuilder.section(id, priority)` 追加，id 稳定、不写每天变化的内容（保前缀缓存）；工具检索召回不得让系统提示内容抖动；改提示词同步 `docs/prompt-architecture.md`。
12. **格式与提交**：遵循 `.editorconfig`（UTF-8、LF、Kotlin 4 空格、行宽 120、文件尾换行）；commit message 遵循 Conventional Commits，`git commit -s` 只能由真人签署，**不加 `Co-Authored-By: <AI>` 之类尾注**；**代理不自行 `git commit` / `push` / 发 PR**，除非用户明确要求。
13. **不编译**：除非用户在当前消息里明确要求（"编译 / 构建 / 打包 / 装机 / 跑测试"），否则不执行任何编译、构建、打包、安装、测试命令——包括 `gradlew.bat` 的任何调用（`compile*`、`assemble*`、`test*`、`lint`）。改完代码就停在源码，回复里如实写"未编译"。

## 4. 改动地图

| 要做什么 | 先改哪里 |
|---|---|
| 新设备工具 | `vapor-android/.../领域Tools.kt` 用 `env.tool(...)` 定义 → `DeviceTools.all()` 登记 → 执行体开头做能力判定 → `vapor-android/src/test` 补纯逻辑单测（DEVELOPMENT §6.1） |
| 新能力 / 权限 | 5 处同步：`DeviceCapability`、`CapabilityGate`、`PermissionCenter`、`AndroidManifest.xml`、工具声明（§6.3） |
| 新应用层工具 | `VaporSelfTools.kt` / `MemoryTools.kt` / `ExperienceTools.kt` / `KnowledgeTagTools.kt` / `attachments/AttachmentTools.kt` 等 → `ChatViewModel.kt` 的 `ToolRegistry.apply { register(...) }` → `work/ToolPresentation.kt` |
| 新设置项 | `SettingsStore.kt`（`VaporSettings` + `normalized()`）→ 对应 `XxxSettings.kt` → 加进 `VaporSettingsRegistry.kt`（核心）/ `VaporSettingsRegistryExtra.kt`（其余域）→ `docs/settings-fields.md` |
| 新页面 / 二级页 | `MainActivity.kt` 顶层 `depth`、`SettingsScreen.kt` 的 `when (level)`、`VaporSelfControlLogic.kt` 的 `settingsDepthForSection` |
| 新持久化表 / 字段 | `vapor-data`：`Entities.kt` / `KnowledgeEntities.kt` → Dao → `VaporStore.kt` → `VaporDatabase.kt`（版本 / Migration / `migrations()` / schemas JSON）→ 补 `vapor-data` 迁移单测（用户要求验证时跑 `:vapor-data:testDebugUnitTest`，§6.6） |
| 新 Provider / 模型接入 | `vapor-provider` 实现 `StreamFn` 并接入 Provider 层 → `ProviderScreens.kt` 同步（§6.4） |
| 新联网搜索后端 | `vapor-web/WebSearchProviders.kt`、`WebSearchConfig.kt`、`WebSearchClient.kt`、`WebSearchSettingsScreen.kt`；遵守 `UrlGuard`，补 `FakeTransport` 单测（§6.9） |
| 内置技能 | `app/.../BuiltinSkills.kt`（§6.5） |
| 内置浏览器 / 终端 / Linux 沙盒 / 虚拟屏 | `workspace/WorkspaceSessions.kt`、`workspace/terminal/*`、`workspace/linux/*`、`vapor-android/.../display/*`、`vapor-browser-bridge/*` |
| 脱敏 / 隐私 | `PrivacyVaultStore.kt`、`PrivacyBypassTool.kt`、`privacy/OcrEngine.kt`、`mcp/McpEgressRedactor.kt`；默认关闭，不要扩大触发面 |
| 自动化 / 经验库 / 学习录制 | `automation/*`（`ExperienceBank`、`LearnBank`、`LearnAnalyzer`）、`overlay/LearnCapsuleOverlay.kt`、`vapor-android/.../learn/LearnRecorder.kt` |
| 附件（文件留本机 / 图片直发模型） | `attachments/AttachmentLibrary.kt`、`attachments/AttachmentTools.kt`、`chat/AttachmentStore.kt`、`chat/ChatPersistence.kt` |
| 闪记 / 记忆库 | `memory/*`、`MemoryTools.kt`、`MemoryBankScreen.kt`、`vapor-android/.../MemoryGesture.kt` |
| 数据备份 / 恢复 | `VaporBackup.kt`、`BackupRestoreScreen.kt` |
| 模型小帮手 / 系统助理 | `assistant/SystemHelperActivity.kt`、`assistant/ScreenOcrSheet.kt`、`assistant/SystemHelperRole.kt` |

## 5. 代理工作方式

- **不编译除非要求**：改完代码默认停在源码，不跑 Gradle、不做编译验证；用户明确说"编译 / 构建 / 打包 / 装机 / 跑测试"才跑，跑完如实说结果。
- **先读再改**：动某个领域前先读 `docs/DEVELOPMENT.md` 对应章节和目标文件；不凭记忆猜 API，不引用不存在的类或参数。
- **不越权**：不改 `applicationId` / namespace；不升 `versionName` / `versionCode`（发版由用户决定）；不删除根目录散落的 `build-*.log`、截图、`.tmp-*`、`dev-tools/`（被 gitignore，是用户的工作现场）；不整文件格式化制造噪声 diff。
- **最小 diff**：`ChatViewModel.kt`（约 5,800 行）、`WorkspaceSessions.kt`（约 3,700 行）、`ChatScreen.kt`（约 3,100 行）等大文件只改必须改的行，不要把逻辑顺手搬来搬去。
- **测试跟随**：修 bug 补回归测试；新功能给纯逻辑加单测（参考 `AndroidToolsLogicTest` 等）；涉及 Root / Shizuku / 无障碍 / 虚拟屏 / 系统权限的改动单测覆盖不到，回复里明确标"需真机验证"。
- **文档同步**：改动影响 `docs/DEVELOPMENT.md`、`docs/settings-fields.md`、`docs/PERMISSIONS.md`、`docs/prompt-architecture.md`、`README.md` 的功能 / 模块 / 版本、`.vibe.yaml` 披露时，同一提交更新；`docs/DEVELOPMENT.md` 的规模数字是快照，不必每次重算，但版本号、数据库版本、模块清单变了要改。
- **回复格式**：直接给结论——改了哪些文件、为什么、跑了什么验证、没验证什么、有什么风险或遗留。不要营销腔，不要重复贴大段代码。
- **不确定时**：先查 `docs/` 与代码；仍不确定就在回复里说明假设，不要自行扩大改动范围。