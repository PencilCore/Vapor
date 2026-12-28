# Third-Party Notices

Vapor 以 GNU General Public License v3.0 发布（见仓库根目录 `LICENSE`）。本文件列出随 APK
分发的第三方组件、随包素材，以及应用在运行期按需下载的模型与系统组件。

许可全文位置（仓库路径 / APK 内路径）：

- 仓库 `docs/licenses/` → APK `assets/licenses/docs/licenses/`
- 本文件 → APK `assets/licenses/THIRD_PARTY_NOTICES.md`
- 应用内入口：设置 → 开源许可
- proot 的 GPL-2.0 全文：`app/src/main/assets/licenses/proot-5.1.107.92.txt`（APK 同路径）

## Pi (`@earendil-works/pi-agent-core`, `@earendil-works/pi-ai`)

Vapor ports the TypeScript sources of Pi (https://github.com/earendil-works/pi, commit f19bfcc):

- `packages/agent/src/agent-loop.ts` → `vapor-core/.../AgentLoop.kt`
- `packages/agent/src/agent.ts` → `vapor-core/.../Agent.kt`
- `packages/agent/src/types.ts` → `vapor-core/.../Messages.kt`, `Tools.kt`
- `packages/agent/src/stream-fn.ts` → `vapor-core/.../Config.kt`
- `packages/agent/src/types.ts` (`AgentEvent`) → `vapor-core/.../Events.kt`
- `pi-ai` `AssistantMessageEvent` → `vapor-core/.../Events.kt`
- `pi-ai/src/utils/transcript.ts` → `vapor-core/.../Transcript.kt`
- `pi-ai/src/providers/openai-completions.ts` (request/response conversion) →
  `vapor-provider/.../openai/OpenAiCompatibleProvider.kt`

```
MIT License

Copyright (c) 2025 Mario Zechner

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## RaTeX (`io.github.erweixin:ratex-android` 0.1.16)

Chat math typesetting uses RaTeX (https://github.com/erweixin/RaTeX) to lay out LaTeX formulas
into a display list, rendered on Android Canvas. RaTeX bundles its own JNI library and the KaTeX
web fonts; both are distributed under their original licenses:

- RaTeX: MIT — full text in `docs/licenses/MIT-RaTeX.txt`
- KaTeX fonts: SIL Open Font License 1.1 — full text in `docs/licenses/OFL-KaTeXFonts.txt`

## TWallpaper (`crashmax-dev/twallpaper`)

`Twallpaper.kt` is a Kotlin port of the gradient rendering and tail/phase animation core of
TWallpaper (https://github.com/crashmax-dev/twallpaper):

- `packages/twallpaper/src/twallpaper.ts`
- `packages/twallpaper/src/constants.ts`
- `packages/twallpaper/src/colors.ts`

```
MIT License

Copyright (c) 2022 Vitalij Ryndin

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## models.dev (`anomalyco/models.dev`)

The provider preset catalog in `BrandLogos.kt` follows the open provider directory of
[models.dev](https://github.com/anomalyco/models.dev), licensed under the **MIT License**
(SPDX: `MIT`):

- Provider metadata (names and OpenAI-compatible API endpoints) was referenced from the public
  directory at `https://models.dev`; the base URLs in `BrandLogos.kt` were checked against each
  provider's official documentation.
- Provider logo assets fetched from models.dev (`providers/<id>/logo.svg`) are placed under
  `app/src/main/assets/model_logos/` (files named `<KEY>-<id>.svg`; `ZENMUX-zenmux.svg` was edited
  to remove the full-bleed background rectangle so dark-surface tinting keeps working).
- Additional icons come from [Simple Icons](https://github.com/simple-icons/simple-icons)
  (CC0-1.0): `ALIPAY_BAILING-alipay.svg`, `ANTHROPIC-claude.svg`,
  `ANTHROPIC_GENERIC-claude.svg`, `ALIYUN-qwen.svg`, `BAIDU-baidu.svg`,
  `DOUBAO-bytedance.svg`, `DOCKER_MODEL_RUNNER-docker.svg`, `GEMINI_GENERIC-googlegemini.svg`,
  `GITHUB_MODELS-github.svg`, `MNN-vllm.svg`, `OLLAMA-ollama.svg` and `VLLM-vllm.svg`.
- Presets without a bundled icon (`BAICHUAN`, `FOUR_ROUTER`, `IFLOW`, `INFINIAI`, `NOUS_PORTAL`,
  `PPINFRA`, `XUNFEI`) fall back to Vapor's text avatar.

All provider names and logos are trademarks of their respective owners and are used only to
identify the corresponding services.

```
MIT License

Copyright (c) 2025 models.dev

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## xterm.js (`@xterm/xterm` 5.5.0, `@xterm/addon-fit` 0.10.0, `@xterm/addon-webgl` 0.18.0)

Vapor's interactive terminal workspace renders PTY output with xterm.js inside
an Android WebView. The following unmodified files are bundled under
`app/src/main/assets/terminal/`:

- `xterm.js`, `xterm.css` — from `@xterm/xterm@5.5.0`
- `addon-fit.js` — from `@xterm/addon-fit@0.10.0`
- `addon-webgl.js` — from `@xterm/addon-webgl@0.18.0`

`terminal.html`, `TerminalConsoleUi.kt`, `TerminalSession.kt`, `PtyWire.kt`
and `app/src/main/cpp/vapor_pty.c` are Vapor's own code and are not derived
from xterm.js.

```
Copyright (c) 2017-2019, The xterm.js authors (https://github.com/xtermjs/xterm.js)
Copyright (c) 2014-2016, SourceLair Private Company (https://www.sourcelair.com)
Copyright (c) 2012-2013, Christopher Jeffrey (https://github.com/chjj/)

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```

## Orca (`stablyai/orca`)

Vapor's terminal architecture (WebView + xterm.js engine, a native PTY host
process speaking a framed binary protocol, and transcript replay across
releases) follows the mobile terminal design of
[Orca](https://github.com/stablyai/orca), which is distributed under the MIT
License. No Orca source files are copied into Vapor; the Kotlin / C
implementation under `studio.unl.vapor.workspace.terminal`, `TerminalConsoleUi.kt`
and `app/src/main/cpp/vapor_pty.c` was written for Vapor.

```
MIT License

Copyright (c) 2026 Lovecast Inc.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## 随 APK 分发的第三方库（JVM / Android）

以下依赖随 APK 分发，按 Apache License 2.0 授权，许可全文见
`docs/licenses/Apache-2.0.txt`：

- **Kotlin Standard Library**、**kotlinx.coroutines**、**kotlinx.serialization** —
  Copyright JetBrains s.r.o. and contributors —
  https://github.com/JetBrains/kotlin , https://github.com/Kotlin/kotlinx.coroutines ,
  https://github.com/Kotlin/kotlinx.serialization
- **AndroidX**: Compose (UI / Foundation / Material 3 / Animation / Runtime, BOM
  `2026.08.01`)、Material Icons Extended、Activity Compose、Lifecycle、WebKit、Room —
  Copyright The Android Open Source Project — https://cs.android.com/androidx/platform/frameworks/support
- **OkHttp** 5.5.1 / **Okio** — Copyright Square, Inc. — https://github.com/square/okhttp
- **Apache Commons Compress** 1.28.0 — Copyright The Apache Software Foundation —
  https://commons.apache.org/proper/commons-compress/
- **TinyPinyin** 3.0.0 (`app/libs/tinypinyin-3.0.0.jar`) — Copyright promeG —
  https://github.com/promeG/TinyPinyin
- **HiddenApiBypass** 6.2 (`org.lsposed.hiddenapibypass:hiddenapibypass:6.2`) — Copyright LSPosed —
  https://github.com/LSPosed/AndroidHiddenApiBypass
- **AndroidSVG** 1.4 (`app/libs/androidsvg-1.4.aar`) — Copyright BigBadaboom and contributors —
  used to render SVG provider logos to bitmaps — https://github.com/BigBadaboom/androidsvg

## 随 APK 分发的原生依赖与模型

- **sherpa-onnx** v2.0.4 (`app/libs/sherpa-onnx-v2.0.4.aar`) — Copyright k2-fsa and contributors —
  Apache License 2.0 (`docs/licenses/Apache-2.0.txt`) — https://github.com/k2-fsa/sherpa-onnx 。
  该 AAR 内含其 JNI 库与自带的 ONNX Runtime 原生库。
- **ONNX Runtime** 1.28.0 (`app/libs/onnxruntime-android-1.28.0.aar` 以及
  `app/src/main/jniLibs/arm64-v8a/libonnxrt_java.so`) — Copyright (c) Microsoft Corporation —
  **MIT License**，全文见 `docs/licenses/MIT-ONNXRuntime.txt` —
  https://github.com/microsoft/onnxruntime 。Vapor 仅对该构件做了重打包并将 JNI 库改名，
  ONNX Runtime 源码未作修改。
- **Shizuku API / Provider** 13.1.5 (`dev.rikka.shizuku:api`, `dev.rikka.shizuku:provider`) —
  Copyright (c) 2021 RikkaW — **MIT License**，全文见 `docs/licenses/MIT-Shizuku.txt` —
  https://github.com/RikkaApps/Shizuku-API
- **Silero VAD** (`app/src/main/assets/voice/silero_vad.onnx`) — Copyright (c) 2020-present
  Silero Team — **MIT License**，全文见 `docs/licenses/MIT-SileroVAD.txt` —
  https://github.com/snakers4/silero-vad
- **java-string-similarity** 2.0.0 (`app/libs/java-string-similarity-2.0.0.jar`) —
  Copyright 2015 Thibault Debatty — **MIT License**，全文见
  `docs/licenses/MIT-java-string-similarity.txt` — https://github.com/tdebatty/java-string-similarity

## proot (Termux build 5.1.107.92) — Linux sandbox runtime

The Linux sandbox runs an Ubuntu Base root filesystem inside the app without
root through proot (https://github.com/termux/proot, based on
https://proot-me.github.io/), packaged as executable PIE binaries
`libproot_exec.so` and `libproot_loader.so` under `jniLibs/arm64-v8a/`.
proot is a separate program invoked via `exec` (not linked into Vapor) and is
licensed under GPL-2.0; the full license text that ships with the Termux package
is included at `app/src/main/assets/licenses/proot-5.1.107.92.txt`.

The binaries are the unmodified Termux 5.1.107.92 build. Corresponding source is
available from https://github.com/termux/proot and the Termux package recipes at
https://github.com/termux/termux-packages (package `proot`).

The Ubuntu Base root filesystem image is downloaded at runtime from an
Ubuntu mirror selected by the user; it is distributed by Canonical under
the licenses of its constituent packages (see `/usr/share/doc/*/copyright`
inside the root filesystem).

## ZONOS3-Mini (`Zyphra/ZONOS3-Mini`) — 二次元离线语音合成

Vapor 的 `ZONOS3-Mini 二次元语音合成` 引擎使用 Zyphra 开源的
[ZONOS3-Mini](https://github.com/Zyphra/ZONOS3-Mini) 的官方 WebGPU 运行时：

- 推理运行时文件：`app/src/main/assets/zonos3/web-engine/{engine,worker,codec-worker}.js`
  与封装页面 `app/src/main/assets/zonos3/index.html`，原项目以 **MIT License** 发布，
  许可全文见 `app/src/main/assets/zonos3/LICENSE-MIT.txt`，上游说明见同目录 `NOTICE.txt`
  （该上游 NOTICE 引用的 `third_party/licenses/` 对应服务端组件，未随 APK 分发）。
- 模型权重与音色文件：由用户在应用内按需从 Hugging Face `Zyphra/ZONOS3-Mini` 的 `web/`
  子集下载（pinned revision `8843977b1f3340c2bd8d7082692809ad5189e33c`，约 899 MB，含
  backbone / zac / companions / laci / voices），**Apache License 2.0**。模型文件不随 APK 分发。
- Vapor 以 GPL-3.0 发布，MIT 运行时与 Apache-2.0 权重均与 GPL-3.0 兼容；模型权重作为独立数据文件
  由应用读取，不改变 Vapor 源码的 GPL-3.0 许可。
- 默认音色中的 `Sakura en anime F 1` 等音色由 Zyphra 随模型提供；用户若使用参考音频克隆音色，
  需自行确认声音授权与当地法律要求。

## 运行期按需下载的模型与词典（不随 APK 分发）

下列模型/词典由用户在应用内从 Hugging Face、ModelScope 或发布镜像按需下载，不随 APK 分发，
其许可由各自上游提供。`https://www.modelscope.cn/models/Cyletix/cyime-model` 是项目在
ModelScope 上维护的下载镜像，文件为上游发布物的字节级副本（应用下载后按 SHA-256 校验），
不改变上游许可与署名。

- **FireRedASR2-CTC**（整句识别，约 740 MB）— 小红书 FireRedASR2，**Apache License 2.0** —
  `csukuangfj2/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25`，revision
  `423be1acfdc5d8aaa5a485fb6263fe4ea8570b06` —
  https://github.com/FireRedTeam/FireRedASR2S
- **SenseVoice-Small**（整句识别）— Copyright Alibaba Group / FunAudioLLM — **FunASR Model
  License v1.1**（非 Apache-2.0；允许商用，须署名并保留模型名称）—
  https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE ；官方许可澄清：
  https://github.com/QwenAudio/SenseVoice/blob/main/MODEL_LICENSE.md ；使用
  `csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17` 导出件，revision
  `2365baeacb507f821a0c8120fcee3d484dba7a07`
- **Paraformer streaming zh-en**（流式识别）— 阿里达摩院 FunASR Paraformer，**Apache License
  2.0** — 转自 `damo/speech_paraformer_asr_nat-zh-cn-16k-common-vocab8404-online`，导出件
  `csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en`，revision
  `8e40c43232a1c5c66c82111efc5820d3accca11b`
- **Kokoro v1.1-zh / multi-lang v1.1**（中英双语合成）— 基座模型
  [hexgrad/Kokoro-82M-v1.1-zh](https://huggingface.co/hexgrad/Kokoro-82M-v1.1-zh)，
  **Apache License 2.0**；导出件 `csukuangfj/kokoro-multi-lang-v1_1`，revision
  `ab6064781289267ddf04cba00aeb701911449da0`。随包下载的词典（`dict/`）来自结巴分词
  jieba（**MIT License**，Copyright (c) 2012 fxsjy）。
- **KWS zipformer zh-en 3M 2025-12-20**（语音唤醒）— k2-fsa/icefall，**Apache License 2.0** —
  https://www.modelscope.cn/models/pkufool/icefall-kws-zipformer-zh-en-3M-2025-12-20
- **PP-OCRv5 mobile**（det / rec / 字典，约 21.5 MB，图片脱敏 OCR）— 百度 PaddleOCR，
  **Apache License 2.0** — https://github.com/PaddlePaddle/PaddleOCR （ONNX 转换件）
- **VITS 中文 fanchen-C**（离线合成，约 124 MB）— 上游模型卡
  `csukuangfj/vits-zh-hf-fanchen-C` 未声明许可证，revision
  `a2beb33fb9dd3f20861a7ee09823b2fe0cee7a6d`；由用户直接从 Hugging Face 下载，Vapor 不转发或改装。
- **Linux 沙箱系统组件**：Ubuntu Base 24.04 rootfs 来自 Ubuntu / 国内高校与企业镜像
  （清华、阿里云、南京大学、华为云、Canonical 官方）；apt / pip / npm 包来自 Ubuntu 仓库及
  清华 PyPI、npmmirror 等镜像，均在运行期由用户下载，适用各发行版与软件包自身许可。

## 设计参考（未包含对应项目源码）

The following projects are acknowledged as design or concept references only;
no source code from them is included in Vapor:

- Eta (https://github.com/Mangi-11/Eta) — orchestration / device-tool design and virtual-screen testing experience
- Mika (https://github.com/wangzan101/Mika)
- Open Minis (https://github.com/OpenMinis/OpenMinis)
- Agent-VScreen — background virtual-screen helper design
- DSH Go (AGPL-3.0) — Linux sandbox / terminal / virtual-display design discussion only
- Cherry Studio (https://github.com/CherryHQ/cherry-studio) — chat UI and orchestration ideas
- DeskDive — observation + OS verification and screen-change coalescing ideas
- AutoGLM — phone-operation prompt structure reference
- miu-bridge — single-endpoint MCP HTTP server shape reference
- OpenHands — stuck-detection / path-trigger loop-breaker ideas
- Freefall / Opensky — local fast-command ideas
- pi-goal — durable goal + hidden continuation ideas

## 仅构建 / 测试使用（不随 APK 分发）

- Gradle wrapper 与 Gradle（Apache-2.0）、Android Gradle Plugin（Apache-2.0）、
  Kotlin / Compose / Serialization 编译器插件（Apache-2.0）、KSP（Apache-2.0）
- JUnit 4.13.2（Eclipse Public License 1.0）与 Hamcrest（BSD-3-Clause）、
  kotlinx-coroutines-test（Apache-2.0）