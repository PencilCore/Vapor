# 参与贡献 Vapor

感谢你愿意花时间。Vapor 是一个**大部分代码由 AI 撰写**的开源项目（见 [.vibe.yaml](.vibe.yaml) 与 [report.md](report.md)），所以我们不反对 AI 辅助开发——默认你大概率会用到它。但在这个仓库，规则只有一条：

> **AI 可以写代码，人必须是作者，并对每一行负责。**

Issue 和 PR 用中文或英文都可以。动手前请先读 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)，里面写清了模块边界、构建命令和「改哪里」。如果你用 AI 编码代理帮忙，把仓库根目录的 [AGENTS.md](AGENTS.md) 交给它——那是给代理的硬约定（红线、改动地图、验证要求）。

## 1. 四条底线

1. **人负责**：你是提交的作者。任意一段改动，维护者问起时，你要能**不靠 AI** 说清「改了什么、为什么、怎么验证」。解释不了就先弄懂，或者别提交。
2. **要披露**：PR 描述里如实写明是否用了 AI、哪个工具或模型、用在哪部分（代码 / 测试 / 文档）。没用就写「未使用 AI」。
3. **先自查**：提交前亲自读完整个 diff，并在本地跑过构建和测试。「AI 说能跑」不是证据，没执行过的代码不要提交。
4. **真人互动**：issue、PR、评论和评审回复都由你本人用自己的话写。不要用 AI Agent 自动提 PR、自动回帖或自动 review——维护者想对话的是你，不是你的 Agent。

## 2. 这些提交不接受

- 未经审阅的大块 AI 生成代码（prompt dump / 「vibe coding」式提交）、几分钟就能看出的机械错误、把调试和收尾工作丢给维护者的 PR
- 由 AI Agent 自动提交的 PR / issue，或通篇 AI 腔、没人读过的说明
- 未披露 AI 使用；commit message 是 AI 生成的，或带 `Co-Authored-By: <AI>` 之类把功劳归于 AI 的尾注
- 与 GPL-3.0 不兼容的依赖，或来源不明的代码、模型、素材
- 没先开 issue 讨论过的大规模重构、破坏性改动、修改 `applicationId`、缺少迁移的数据库改动
- 一个 PR 混多个无关主题，或整文件格式化制造噪声 diff
- 公开贴出真实密钥、手机号、短信、联系人或未脱敏的日志 / 截图

不遵守的 PR 会被直接关闭；反复提交可能被拒绝后续参与。

## 3. PR 与提交规范

**粒度**：一个 PR 只做一件事，改动尽量小。从主分支切出 `fix/…`、`feat/…` 分支。

**Commit message** 自己写，遵循 Conventional Commits（仓库历史里已有 `feat:`、`fix(app):`、`chore:` 这类写法）：

`<type>(<scope>): <一句话摘要>`，type 取 `feat` `fix` `refactor` `perf` `test` `docs` `chore` `build` `ci` `revert`。

每次提交带 DCO 签名（只能是真人身份）：

```powershell
git commit -s -m "fix(app): 修复低版本壁纸采样"
```

`git commit -s` 生成的 `Signed-off-by` 表示你确认有权按项目许可证（GPL-3.0）提交这份改动。只由真人签署，不要在 commit 里加把功劳归于 AI 的尾注。

**PR 描述模板**（直接复制）：

```markdown
## 改动
-

## 关联 issue
Fixes #

## AI 使用披露
- 是否使用 AI：是 / 否
- 工具与模型：（如 Codex / Claude / DeepSeek；不知道具体版本就写「未知」）
- 用在哪里：代码 / 测试 / 文档 / 仅查资料
- 我亲自验证了：构建 / 单元测试 / 真机（设备型号、Android 版本）
- 没有验证的部分：

## 截图（UI 改动必填）
```

## 4. 许可与来源

- 项目以 **GPL-3.0** 发布。提交 PR 即表示你同意按同一许可证（GPL-3.0）授权你的贡献，并保证自己有权提交。
- 新增第三方代码、库、模型、字体或素材前，先确认许可证与 GPL-3.0 兼容，并在 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 登记来源链接、版本 / commit 和许可证原文。
- **主动溯源**：AI 给出高度具体的算法或实现时，请自己找到上游出处并在代码注释或 PR 里标注，不要提交 AI「凭记忆」复现的代码。
- README「鸣谢」里列为思路参考的项目只借鉴思路，**不要复制其代码或注释**。
- 拿不准版权或授权时，先开 issue 问，不要硬提。

## 5. 代码约定

完整版见 [docs/DEVELOPMENT.md §5](docs/DEVELOPMENT.md)，开工前至少记住这些硬约束：

| 约定 | 要点 |
|---|---|
| 单一 Agent 循环 | 新能力只通过 `vapor-core` 的 hook 或 `vapor-orchestrator` 组件接入；`app` 层不得再写第二套循环或工具分发 |
| 纯 JVM 边界 | `vapor-core` / `vapor-provider` / `vapor-orchestrator` / `vapor-web` / `vapor-knowledge` / `vapor-browser-bridge` / `vapor-mcp` 不得 `import android.`；设备信息用接口 / 回调注入 |
| 工具是数据 | 注册时写清 `group`、`exposure`（`DIRECT` / `DEFERRED`）、`sensitive`；设备工具另填 `capability`、`tier`、`grantable` |
| 默认安全 | 读取隐私数据或执行系统动作的工具默认 `sensitive = true`；缺权限不崩溃、不静默失败，走 `gate.isAvailable(...)` / `gate.status(...)` 返回引导；敏感工具结果不入库 |
| 数据只增不改语义 | 新设置字段必须带默认值并走 `schemaVersion` 升级；改 Room 实体必须新增 `Migration`、提升版本、加入 `migrations()` 并提交 `vapor-data/schemas/` 新生成的 JSON |
| 设置字段台账 | **改设置 = 改代码 + 改同一份文档，同一提交完成**：新增/修改/删除设置字段时同步更新 [`docs/settings-fields.md`](docs/settings-fields.md)，并运行 `python tools/check_settings_fields.py` 确认无缺项 |
| UI 与文案 | 用 `ui/components`、`ui/theme` 的组件与 Token；界面文案以中文原文写在代码里，并在 `i18n/` 词典补齐各语言条目（简中、繁中、日、韩、西、英） |
| 依赖与格式 | 新依赖统一走 `gradle/libs.versions.toml` 并在 PR 里说明理由；格式遵循 `.editorconfig`（UTF-8、LF、Kotlin 4 空格、行宽 120、文件末尾换行） |

## 6. 提交前必须自己跑过

环境：JDK 21、Android SDK（`compileSdk = 37`）。以下命令与 CI（[`.github/workflows/ci.yml`](.github/workflows/ci.yml)）一致：

```powershell
# 全量单元测试
.\gradlew.bat :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test :vapor-knowledge:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain

# Debug 构建（输出 app/build/outputs/apk/debug/Vapor-debug.apk）
.\gradlew.bat :app:assembleDebug --console=plain
```

- CI 只跑单元测试和 Debug 构建，**不跑真机、端到端，也不发布 Release**。涉及 Root / Shizuku / 无障碍 / 虚拟屏 / 系统权限的改动，必须在 PR 里写明真机验证情况。
- 改了 `vapor-mcp` 请另跑 `.\gradlew.bat :vapor-mcp:test --console=plain`（CI 暂未包含）。
- 修 bug 请补回归测试；新功能请给纯逻辑加单测（参考 `AndroidToolsLogicTest` 等）；UI 改动附截图。
- 如果改动影响 `.vibe.yaml` 里的披露（测试方式、已知限制等），同步更新它，并保留真人 attestation。

## 7. Issue

- 先搜一下是否已有相同 issue。
- 写清：版本（见 README 或 设置 → 关于）、设备型号、Android 版本、复现步骤、预期与实际、脱敏后的日志或截图。
- 可以用 AI 帮你整理日志，但请自己读一遍再发；不要直接粘贴 AI 的长篇分析或猜测式结论。
- **安全漏洞不要公开开 issue**，请走 GitHub 的私密安全报告或仓库主页的联系方式。

## 8. 维护者怎么审

- 维护者可能请你用自己的话解释任意一段 diff；解释不了会被要求先补充说明或直接关闭。
- 回复评审意见请用自己的话；改完 push 到同一分支即可，不要自动生成回复。
- 反复提交未审阅的 AI PR，按第 2 节处理。

## 9. 使用 Claude Code / 其他 AI 编码代理

仓库提供了两份代理上下文：

- [CLAUDE.md](CLAUDE.md)：给 Claude Code 的精简入口（JDK 21 / Android SDK 环境、构建与测试命令、10 个模块的架构、关键文件）。
- [AGENTS.md](AGENTS.md)：仓库级硬约定（红线、改动地图、验证要求）。它是给所有 AI 编码代理（Claude Code、Codex、Cursor、Copilot 等）的权威规则，与本文冲突时以本文为准。

在仓库根目录运行 `claude` 会自动读取 `CLAUDE.md`；使用其他代理时把 `AGENTS.md` 直接交给它。无论工具多强，**提交前的人为审阅、验证与 AI 使用披露**（见第 1 节）责任都在提交者本人，代理不得自动提 PR、回帖或 review。

---

## 参考的社区实践

本指南综合了以下开源社区的 AI / vibecoding 贡献规范：

- [Kubernetes — AI guidance for pull requests](https://www.kubernetes.dev/docs/guide/pull-requests/#ai-guidance)
- [Joomla — Generative AI policy](https://developer.joomla.org/generative-ai-policy.html)
- [OpenCue — Policy on AI Coding Assistants](http://docs.opencue.io/docs/developer-guide/ai-policy/)
- [ASE — Contributing with AI: The "Vibe Coding" Guide](https://docs.ase-lib.org/development/vibecoding.html)
- [Flux — AI Coding Assistants Guidance](https://fluxcd.io/contributing/flux/)
- [PageAgent — CONTRIBUTING.md](https://github.com/alibaba/page-agent/blob/main/CONTRIBUTING.md)
- [K8GB — AI Contribution Policy](https://www.k8gb.io/master/AI_POLICY/)
- [checkvibe — Vibe Transparency Standard / `.vibe.yaml`](https://www.npmjs.com/package/checkvibe)
- Ghostty、Euro-Office 的 AI 使用政策（能解释自己的改动；禁止 prompt dump）