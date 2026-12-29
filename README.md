<p>
  <img src="design/VAPOR_BANNER.svg" alt="Vapor — There is an agent on my phone" width="100%" />
</p>

<p align="center"><strong>There is an agent on my phone.</strong></p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/Jetpack-Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/i18n-6%20languages-7C4DFF" alt="i18n 6 languages">
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue" alt="License GPL-3.0">
  <a href="https://github.com/PencilCore/vapor-agent"><img src="https://img.shields.io/badge/GitHub-PencilCore%2Fvapor-agent-181717?logo=github" alt="GitHub"></a>
  <a href="https://www.npmjs.com/package/is-vibe-coded"><img src="https://img.shields.io/badge/Vibe%20Coded-%F0%9F%A4%96-ff69b4" alt="Vibe Coded"></a>
  <a href="report.md"><img src="badge.svg" alt="checkvibe"></a>
</p>

<p align="center">
  <a href="https://github.com/PencilCore/vapor-agent/releases/latest/download/Vapor-arm64-v8a.apk"><img src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD-ARM64--v8a-3DDC84?logo=android&logoColor=white" alt="下载 ARM64-v8a APK"></a>
  <a href="https://github.com/PencilCore/vapor-agent/releases/latest/download/Vapor-x86_64.apk"><img src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD-x86__64-3DDC84?logo=android&logoColor=white" alt="下载 x86_64 APK"></a>
  <a href="https://github.com/PencilCore/vapor-agent/releases/latest/download/Vapor-universal.apk"><img src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD-Universal-0969DA?logo=android&logoColor=white" alt="下载 Universal APK"></a>
</p>

Vapor 是一个基于 [Pi](https://github.com/earendil-works/pi) 的 Agent，为你提供在手机上进行 Phone Use 与作为通用 Agent 的一些能力。
不论是作为单纯的聊天客户端，还是作为 Agent 在移动端进行调试或开发。Vapor 希望为你提供简洁但功能丰富的体验。  
Vapor 是一个个人项目，针对我的体验及审美进行了特调。

**English** · Vapor is an agent built on [Pi](https://github.com/earendil-works/pi) that brings Phone Use and general-purpose agent capabilities to Android. It works as a minimal chat client or a mobile debugging and development agent, with screen reading, touch automation, a virtual display workbench, a browser, a terminal, voice control, and MCP support.

| 虚拟屏幕工作台 | 文本聊天 | 多彩的选择 | 系统小帮手 |
| :---: | :---: | :---: | :---: |
| <img src="design/screenshot-workbench.jpg" alt="虚拟屏幕工作台：四座虚拟屏同时运行浏览器、日历、终端与笔记" width="100%"> | <img src="design/screenshot-theme-purple.jpg" alt="文本聊天界面" width="100%"> | <img src="design/screenshot-themes.jpg" alt="六款主题配色重叠拼图" width="100%"> | <img src="design/screenshot-helper.jpg" alt="系统小帮手：在当前屏幕上浮层识屏并回答" width="100%"> |

<p align="center">
  <img src="design/demo-left.gif" alt="演示 GIF" width="45%">
  <img src="design/demo-chat.gif" alt="文本聊天演示：发送你好、思考并回复" width="45%">
</p>

## 构建与测试

环境：JDK 21、Android SDK（`compileSdk = 37`）。

```powershell
# 构建 Debug APK → app/build/outputs/apk/debug/Vapor-debug.apk
.\gradlew.bat :app:assembleDebug --console=plain

# 运行全部单元测试
.\gradlew.bat :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test :vapor-knowledge:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain
```

当前版本：`0.1.0`（`2026122801`），Beta。

## Contributing

贡献流程、AI 使用披露与提交规范见 [CONTRIBUTING.md](CONTRIBUTING.md)。使用 AI 编码代理开发时可参考 [CLAUDE.md](CLAUDE.md) 与 [AGENTS.md](AGENTS.md)。项目许可证为 [GPL-3.0](LICENSE)。

## Contributors

<p align="center">
  <a href="https://github.com/PencilCore/vapor-agent/graphs/contributors">
    <img src="https://contrib.rocks/image?repo=PencilCore/vapor-agent" alt="Contributors">
  </a>
</p>

## 鸣谢

以上项目仅作思路参考或作为已注明许可的代码 / 资源来源；除 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 中列明的内容外，其余均为独立实现。

[Pi](https://github.com/earendil-works/pi)、[Eta](https://github.com/Mangi-11/Eta)、[Mika](https://github.com/wangzan101/Mika)、[Open Minis](https://github.com/OpenMinis/OpenMinis)、[Orca](https://github.com/stablyai/orca)、[Cherry Studio](https://github.com/CherryHQ/cherry-studio)、[Twallpaper](https://github.com/crashmax-dev/twallpaper)、[Style-Bert-VITS2](https://github.com/litagin02/Style-Bert-VITS2)、[说吧 say-it](https://github.com/henjicc/say-it)、[Termux proot](https://github.com/termux/proot)，以及 DSH Go、Freefall / Opensky。许可证信息见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。