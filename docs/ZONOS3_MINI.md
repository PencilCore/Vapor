# ZONOS3-Mini 本地语音合成

设置 → 离线语音 → 合成引擎里新增 **ZONOS3-Mini 二次元语音合成**，用于本地生成中文、英文、日文的二次元女声，不走远端服务器。

## 它是什么

- 模型：Zyphra [ZONOS3-Mini](https://github.com/Zyphra/ZONOS3-Mini)，约 800M 参数稀疏 MoE（约 100M 活跃），支持 43 种语言，含中文、英文、日文。
- 运行时：官方 **WebGPU** 构建的 `web-engine/{engine,worker,codec-worker}.js`，MIT License，打包在 APK 的 `assets/zonos3/` 下。
- 权重：Hugging Face `Zyphra/ZONOS3-Mini` 的 `web/` 核心子集，**Apache-2.0**，约 899 MB，用户点下载时由 `ResourceManager` 按需下载并做 SHA-256 校验，不随 APK 分发。
- 默认下载核心子集：`backbone/`、`zac/`、`companions/`、`laci/`、`voices/`。不包含可选的语音编辑 / 参考音编码器（`encoder/`、`teacher/`、`spk/`、`edit/`、`aligner/`、`zac-full_mr/`）。

## 怎么工作

1. 设置 → 离线语音 → 合成引擎里选择 **ZONOS3-Mini 二次元语音合成**，点下载（约 899 MB）。
2. 模型落地到 `filesDir/voice-models/tts-zonos3-mini-web/`。
3. 首次试听或朗读时，`Zonos3WebTtsEngine` 在应用内创建一个 1×1 透明 WebView，通过 `WebViewAssetLoader` 以 `https://appassets.androidplatform.net/` 提供页面、运行时和本地权重；WebGPU 在 WebView 渲染进程内完成全部推理。
4. 合成结果以 WAV 返回，Kotlin 侧用 `WavDecoder` 解码后交给现有 AudioTrack 播放链路。

## 音色与语言

- 内置 27 个默认音色，默认选中索引 5 的 **Sakura en anime F 1（动漫女声）**；另有 **Meilin zh energetic F 1（中文女声）**、Seoyeon（韩语女声）等可在音色卡片里切换。
- 语言按文本自动判断：含假名 → `ja`；含汉字但无假名 → `cmn`；其余 → `en_us`。
- 语速预设对 ZONOS3-Mini 不生效（模型接口不提供 speed 参数）。
- 当前只带默认音色，不支持应用内参考音频克隆（需要额外下载约 2.6 GB 的 `spk` + `encoder` + `teacher` 模型，后续可扩展）。

## 设备要求

- Android System WebView 需支持 WebGPU（Chromium / WebView 121+；旧设备或关闭了 WebView 更新的设备会初始化失败并提示）。
- 需要 GPU 支持 Vulkan 或较新的 GPU 驱动；设备存储至少预留约 1 GB，运行时还需要足够内存加载 backbone 权重。
- 首次加载要从本地读取约 899 MB 权重并预热 WebGPU，耗时较长；之后同一进程内复用引擎。

## 许可证

- ZONOS3-Mini 代码与 Web 运行时：MIT（见 `app/src/main/assets/zonos3/LICENSE-MIT.txt`）。
- ZONOS3-Mini 权重：Apache-2.0；由用户按需从 Hugging Face 下载，不随 APK 分发。
- Vapor：GPL-3.0。MIT 与 Apache-2.0 均与 GPL-3.0 兼容，完整声明见 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)。