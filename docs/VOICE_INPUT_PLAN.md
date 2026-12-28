# 语音输入优化计划（参考 说吧 / say-it 的实现）

> 目标：针对 Vapor 现有离线语音输入（`app/src/main/java/studio/unl/vapor/voice/**` + `ChatScreen` 语音条），参考 `github.com/henjicc/say-it`（v2.2.10，2026-12-20，GPL-3.0）里已被源码/实测验证的做法，优化「松手定稿慢、丢尾字、整句预览越说越慢、无标点 / 无热词 / 无口癖整理」。
> 边界：只借鉴设计思路、参数与实测结论，**不复制 GPL 代码、不引入 Rust/Tauri 依赖**；实现都是 Kotlin/Compose + 现有 sherpa-onnx v2.0.4（`app/libs/sherpa-onnx-v2.0.4.aar`，已核实带 `OfflinePunctuation` 和 `OnlineRecognizerConfig.hotwordsFile` 字段）。**本次只出 plan，不改代码。**

## 0. 说吧 里核对过的做法

### 0.1 值得借鉴（有源码或实测依据）

| 做法 | 说吧 出处 | 要点 |
|---|---|---|
| 松手补录尾音 | `src-tauri/src/application/dictation.rs` `STOP_TAIL_*` | 停录前 500ms 内有人声 → 再多录 300ms；否则也留 140ms 排空驱动缓冲。多录时间直接计入出字延迟，不随手加长 |
| 前端不做降噪 | `docs/experience/语音前端处理要用识别字错率评估-降噪反而降低识别率.md` | 开 RNNoise 时识别 CER 15.6%、关闭 4.9%（远场+噪声 33.8% vs 9.6%）；听感干净≠识别更准，别凭耳朵加前端处理 |
| 预览只解当前句、按耗时退避 | `providers/local_asr/mod.rs` `Preview` | 语音确认前保留 0.5s 前导；间隔 `max(800ms, 上次耗时×4)`；预览占推理时间约 9–12%；停录 `preview_stop` 立即作废；预览去掉句尾句号；最终为空要发一条空预览清掉误显示 |
| VAD 参数 | 同上 | 实时 1.0s 算一句（0.6s 会切碎、模型在「半截话」末尾补句号丢上下文）；最短人声时长上限 0.12s（避免「好的/确定」被当噪声）；送 sherpa 离线引擎前句首补 0.16s、句尾补 0.32s 静音 |
| 分句定稿 | `local_asr/mod.rs` `drain` / `flush_and_reset` | VAD 切出的每段直接送离线引擎定稿；松手后只剩最后一句要识别 |
| 屏幕动态词表 | `providers/local_asr/screen_vocab.rs` | 中文 ≤6 条、英文 ≤10 条；过滤 URL / UUID / 停用词 / OCR 边缘截断残片；短词只认高置信来源 |
| 标点 + ITN | `model-packs/RELEASE_NOTES.md`、`providers/local_asr/itn.rs` | 三个 sherpa 模型（Paraformer / SenseVoice / Fun-ASR-Nano）**都不出标点**，要配 CT-Transformer 中英标点 INT8（72MB，4–10ms/句）；数字 / 日期 / 单位走本地 ITN |
| AI 整理 | `ui/src/store/useDictPrefs.ts`、`application/smart_text.rs` | 「通用润色」模板；PolishLevel `light/medium/high`，**聊天场景默认 light**（保留口语和语气）；达到 `smartProcessingMinChars` 才跑；失败保留原文可恢复；可跳过 |
| 模型横向实测 | `docs/experience/本地语音识别模型横向实测与取舍.md` | 字错率：Fun-ASR-Nano CTC INT8 4.57%、SenseVoice Small 5.03%（切段 1.2s 时 3.86%）、Paraformer Online 6.42%（流式边界丢字叠字最多）；SenseVoice 开自动语种会把普通话判成粤语 |
| 状态与恢复 | `docs/experience/听写失败必须由领域状态投影到悬浮窗并保留可恢复原文.md` 等 | 失败/处理中保留识别原文；旧会话迟到结果不得覆盖；共享硬件启停要校验租约；静音断流只对云端做，本地会话断开即丢积压音频 |

### 0.2 不照搬

- 桌面专属：全局快捷键、TSF 注入、悬浮球/胶囊几何、选区改写、屏幕 OCR 上下文（PP-OCR）、字幕 / 会议、系统音频。
- 本地 LLM 整理模型（SayIt-Polish 1.7B，1.17GB）和 Qwen3-ASR / Cohere Transcribe（616MB–1.55GB）：手机 CPU/内存不划算（说吧实测 Qwen3-ASR-1.7B 在 12 线程 CPU 仅 4.4× 实时）。
- RNNoise / EQ 等桌面 DSP：按 0.1 的 CER 结论不引入，保留现有 `MicAgc`。
- `rolling_context` / 动态词表注入模型：说吧只在它的 transcribe.cpp 模型（Qwen3 等）里用；**sherpa-onnx 的 SenseVoice / Paraformer 没有可用的文本 prompt / hotword 入口**（`hotwordsFile` 字段虽在，但第三方模型清单标注 Streaming Paraformer 不支持 hotwords，需实测，不当前提），上下文继续走解码后的 `AsrCorrector`。

## 1. 现状核对（已读代码）

### 1.1 采集与识别链路

- 入口：`ChatScreen.kt` 的 `ComposerVoiceBar`（整条热区：点击 = 点按聆听，自动静音结束、只回填输入框；长按 = 按住说话，松手发送、上滑取消）。`SystemHelperActivity.kt`（小帮手）复用同一个 `VoiceController.startListening`，并同样以 `recording || transcribing || correcting` 作为 `voiceBusy`。
- `VoiceController.startListening(silenceAutoStop, pressAndHold, onUpdate)`（`voice/VoiceController.kt`）两条路径：
  - **流式**（装了 Paraformer）：`runStreamingSession` → Silero VAD（`STREAM_VAD_SILENCE_SECONDS = 0.75`，`STREAM_VAD_MAX_SPEECH_SECONDS = 20`）切句 → 每句 `StreamSession.commit()` 调 `correctFinalText()`（在录音循环线程里，可能等主线程读屏 120ms）→ 停录立刻 `recorder.stop()/release()` → `trimSilence(sessionSamples)` 取 70s 整段 → `correctionJob` 在 `offlineMutex` 里用 SenseVoice **整段重识别** → 新文本长度 ≥ 流式结果 70% 才整段替换 → 再 `correctFinalText`。
  - **整句**（只装 SenseVoice）：`runBatchSession` → 录音中 `previewJob` 每 `max(BATCH_PREVIEW_INTERVAL_MS=400ms, 上次解码×2)` 对 `trimSilence(已录整段)` 反复 SenseVoice 解码（越说越慢、不可中断）→ VAD 空（1.8s 静音）或松手结束 → 再整段识别一次。`BATCH_VAD_SILENCE_SECONDS = 1.8`。
  - 常量：`STREAM_AUTO_STOP_SILENCE_MS = 1800`、`MAX_RECORD_MS_STREAM = 60_000`、`MAX_RECORD_MS_BATCH = 30_000`。
  - `openRecorder`：`MediaRecorder.AudioSource.VOICE_RECOGNITION` / 16k / 单声道 / PCM16，2 秒缓冲；先 `startRecording()` 再加载引擎（避免冷加载吞首字）。
  - `MicAgc`：去直流 + AGC（目标 RMS 0.09，0.7–3.2 倍）；VAD 吃 AGC 前原始采样；`trimSilence` 20ms 帧、两端各留 0.25s；`collapseRepeats` 折叠整句/片段复读。
- 纠错：`voice/correction/AsrCorrector` —— 槽位规则（`OPEN_APP` / `SEND_TO` / `SEARCH` / `PLAY` / `NAVIGATE`）+ 拼音/字形模糊 + 动态词表（只挂 `apps`，`LexiconEntry(source="app")`）；`CorrectionContext(screenTexts, recentConfirmedTexts)`；高分自动改、分数接近只给候选（`hasUncertainty`，`ChatScreen`/`SystemHelperActivity` 不自动发送）；`currentScreenLabels()` 在主线程读无障碍短标签，最长等 120ms。
- 引擎：`VoiceModels.STREAM_ID = asr-paraformer-stream`（sherpa-onnx streaming-paraformer-bilingual-zh-en int8）、`ASR_ID = asr-sense-voice`（sense-voice-zh-en-ja-ko-yue，`language="zh"`，`useInverseTextNormalization=true`，4 线程）；VAD `assets/voice/silero_vad.onnx`（`threshold=0.6`、`minSpeechDuration=0.15`）；`prewarmAsr()` 只预热当前主引擎。
- 状态：`recording / transcribing / correcting` 三态；`voiceBusyProbe`（唤醒让路）+ `ChatScreen` 的 `voiceBusy`（长按松手后等 `voiceBusy=false` → 80ms → `submitDraft()` 自动发送）；失败走 `failListening`（置错误提示、`lastCorrection=null`，不回填、不覆盖）。
- 设置：`VoiceSettings`（`SettingsStore.voice`）只有 TTS 相关 4 个字段（`autoReadReplies` / `ttsModelId` / `ttsSpeakerId` / `ttsSpeed`）；`VoiceSettingsScreen` 只有模型下载/删除与 TTS 引擎选择；**没有任何语音输入选项**（热词、标点、整理都没有）。
- 已确认可用的库能力：AAR 里 `OfflinePunctuation(config.addPunctuation(text))` 存在；`OnlineRecognizerConfig` / `OfflineRecognizerConfig` 有 `hotwordsFile / hotwordsScore / hr / ruleFsts` 字段（是否对 Paraformer / SenseVoice 生效需实测，不当前提）。

### 1.2 问题清单

| 问题 | 触发点 |
|---|---|
| 松手立刻 `recorder.stop()`，尾音 + AudioRecord 缓冲里未读的尾帧被丢 | `runStreamingSession` / `runBatchSession` 循环退出后的 `finally` |
| 录音循环里同步 `correctFinalText` → `currentScreenLabels()` 最坏等 120ms 主线程 | `StreamSession.commit` |
| 整句模式预览反复解整段：每次成本随字数增长；不可中断，停录后的最终解码要排队等它让出 `offlineMutex` | `runBatchSession.previewJob` |
| 流式模式停录后 SenseVoice 整段重识别（最长 60s），`correcting=true` 期间长按自动发送一直等 | `runStreamingSession.correctionJob` |
| 屏幕词表无配额 / 清洗；没有用户热词、草稿专名 | `AsrCorrector.buildEntries`、`currentScreenLabels` |
| 定稿文本没有标点（说吧实测 sherpa 的 Paraformer / SenseVoice 都不出标点），只有 SenseVoice 的 ITN；只装 Paraformer 时连数字规整也没有 | 流式文本 / `flush` |
| `prewarmAsr()` 只热一个引擎；SenseVoice 在第一次定稿时才懒加载（首句定稿多等 ~1s） | `prewarmAsr` / `senseEngine` |
| `STREAM_VAD_SILENCE_SECONDS=0.75` 断句偏碎；`minSpeechDuration=0.15` 可能滤掉短词 | `createSileroVad` 调用 |
| 没有口癖 / 重复 / 改口整理；没有编辑学习 | — |
| 只有 Paraformer + SenseVoice 两个引擎，没有横向对比过的更准轻量模型 | `VoiceModels` |

## 2. 优先级总览

| 优先级 | 改动 | 主要收益 | 风险 |
|---|---|---|---|
| P0 | 松手尾音补录（300ms / 140ms） | 少丢尾字；点按/松手多等 0.14–0.3s | 低，参数可回退 |
| P0 | 录音线程去阻塞（屏幕标签按会话冻结） | 录音循环不再卡 120ms | 低 |
| P0 | 双引擎预热 + `minSpeechDuration=0.12` | 首句定稿更快；短词不丢 | 低 |
| P1 | **分句定稿**：流式模式逐句 SenseVoice；整句模式预览只解当前句 | 长语音定稿从秒级 → 百 ms 级；去掉「整段 70% 规则」；预览不再越说越慢 | 中，独立阶段 A/B |
| P1 | VAD 静音 0.75→1.0（流式 / 整句统一 1.0 + 自动停用 1.8s 计时） | 断句更完整、CER 更低 | 中，A/B |
| P1 | 统一词表（用户热词 + 草稿专名 + 屏幕词表清洗配额） | 专名/App/联系人错字更少 | 低 |
| P1 | 标点模型（CT-Transformer 72MB，可选包）+ 轻量 ITN | 定稿文本带标点、数字规整 | 低（无模型不改行为） |
| P2 | AI 整理（可选、默认关、聊天默认「轻」档、超时回退原文） | 去口癖 / 改口 / 同音错字 | 中（时延、费用、误改） |
| P2 | 编辑学习 + 自定义替换 | 越用越准 | 低（需确认） |
| P2 | 新模型 Fun-ASR-Nano CTC INT8 评估（253MB） | 准确率再 +0.5 个点 | 仅评估，不默认下载 |

## 3. 阶段一（P0）：收音与收尾

### 3.1 松手补录尾音（照 `STOP_TAIL_*`）

改动在两处录音循环（`runStreamingSession` 的 `loop@ while (!stopRecordingRequested && sessionSeq == session)`、`runBatchSession` 同名循环）：

- 新增 `stopRequestedAt` / `tailCaptureMs`：循环里看到 `stopRecordingRequested` 时不立刻 `break`，而是：
  - 若「最近 500ms 内 VAD 判定过说话」→ 继续读 **300ms**；
  - 否则继续读 **140ms**（排空 AudioRecord / 驱动缓冲尾帧）；
  - 到时间再退出去做 `pendingFill` 尾巴 + `flush`。
- `lastSpeechAt`：流式模式已有（VAD `isSpeechDetected()` 时更新），整句模式补一个同样的 `lastSpeechAt`。
- **取消不补录**：`cancelListening()` 会 `sessionSeq++`，循环条件里的 `sessionSeq == session` 直接退出；尾音逻辑只在 `stopRecordingRequested` 且会话仍有效时生效。
- **静音自动停止不补**：`silenceAutoStop` 走的是已有 1.8s 静音判定，本就没有尾音，直接走原路径，不增加等待。
- 不改 `recorder.stop()/release()` 的 `finally` 顺序；补录只是把 break 的条件从「立刻」改成「读完 tail」。

### 3.2 录音线程去阻塞：屏幕标签按会话冻结

- `currentScreenLabels()` 现在在录音循环里（`StreamSession.commit` → `correctFinalText` → `buildCorrectionContext`）同步等主线程最多 120ms。
- 改：`startListening` 时启动一次 `scope.launch { sessionScreenLabels = readScreenLabels() }`（主线程读，后台存），本会话内 `buildCorrectionContext()` 只用这份快照（对应说吧「冻结听写开始时的窗口上下文」）；会话结束/取消不清理（等下次覆盖），旧会话结果按 `sessionSeq` 丢弃。
- 可选加强：`StreamSession.commit` 的纠错仍可能在循环线程跑几毫秒拼音匹配；若实测卡顿，再改成 `Channel<segment>` + 单协程串行纠错并在停录时 await 队列清空（保序 emit）。

### 3.3 参数与预热（低风险项）

- `createSileroVad` 调用传 `minSpeechDuration = 0.12f`（现在是默认 0.15）。
- `prewarmAsr()`：`isStreamAsrReady() && isAsrReady()` 时先 `streamEngine()`，再在同一个 IO 协程里 `senseEngine()`（两个模型都下载时本来就都会常驻；`ActivityManager.isLowRamDevice` 时跳过第二个）。
- 明确不引入 RNNoise / 降噪 / EQ：按说吧的 CER 实测，只保留 `MicAgc`。

## 4. 阶段二（P1）：分句定稿（核心结构改动）

目标：彻底去掉「停录后整段 SenseVoice 重识别」和「整段反复解码预览」，跟说吧一样「VAD 切一句 → 离线引擎定稿一句 → 停录只补最后一句」。

### 4.1 流式模式：逐句 SenseVoice 定稿

- `runStreamingSession` 已经有 `sessionSamples`（AGC 后的 16k 采样，最长 70s）。VAD `vad.pop()` 时 `SpeechSegment.samples` 给出本句样本数，用「当前总样本数 − 本句长度 − 0.25s 余量」从 `sessionSamples` 切出本句 AGC 音频（实现时打日志核对 VAD 段长度与 `sessionSamples` 尾部对齐）。
- 送 SenseVoice 前按说吧的做法补静音：句首 0.16s、句尾 0.32s；保持 `trimSilence` 不动。
- 把当前 `state.commit(text)` 变成 `state.endSentence(slotId, paraformerText)`：本句先按 Paraformer 文本定稿并 emit（即时可见），同时把本句音频投进**按序的 `Channel<SegmentJob>`**，由会话内单协程消费：
  - `offlineMutex.withLock { offline.transcribe(padded, sampleRate) }`；
  - 成功后 `state.replaceSegment(slotId, senseText)`（沿用现有保守规则：`senseText` 非空且长度 ≥ Paraformer 的 70% 才替换）并 emit；
  - `sessionSeq != id` 直接丢弃；异常回退 Paraformer 文本，不影响其他句。
- 结束时：`engine.flush(stream)` 的尾句也走同一个队列，然后关闭通道并等待队列清空（此时 `correcting=true`，自动发送在等它——通常只剩最后一句）。`offlineReady=false` 时不建队列，行为与现在一致（Paraformer 文本 + 可选标点）。
- 删除：`trimSilence(sessionSamples 整段)` + SenseVoice 整段重识别 + `cleanedWhole.length*10 >= composed.length*7` 整段替换。先留一个常量开关（默认走新路径）跑一版 A/B 再删旧代码。
- 预期：说话中每句停顿 1.0s 就完成 SenseVoice 定稿；松手后只等最后一句（≈ 该句音频时长的 1/10–1/3），长语音不再 1–3s 等 `correcting`。

### 4.2 整句模式（只有 SenseVoice）：预览只解当前句

按说吧 `Preview` 重写 `runBatchSession` 的预览与定稿：

- `vad` 用 `minSilenceDuration = 1.0`（流式 `STREAM_VAD_SILENCE_SECONDS` 同步 0.75→1.0，真机 A/B，可回退）。VAD 「语音确认」前用 0.5s 环形前导缓冲保留开头（`LEAD_SAMPLES`），确认后把整句 `speech` 收集起来；未在说话时 `speech` 只保留尾部 0.5s。
- 预览条件：`inSpeech && 新增采样 >= max(800ms, 上次预览耗时 × 4)`；解码前补 0.16s / 0.32s 静音；结果去掉句尾 `。/.`；`lastCost` 实时更新；**停录后不再开始新预览**（`stopRecordingRequested` 后只做最终解码）。
- 句末（`vad.empty()`）：`speech` 就是当前句 → 立即 SenseVoice 定稿，追加到 `committed`，清空预览、`lastCost = 0`；如果之前显示过预览而最终为空，发一条空更新清掉。
- 结束/松手：`vad.flush()` 后解码最后一段，`final = committed + last`；不再 `trimSilence(整段)` 后整段重识别。
- 静音自动停止：不再用 `vad.empty()` 直接 break，改成和流式一致的计时：`lastSpeechAt>0 && now-lastSpeechAt >= STREAM_AUTO_STOP_SILENCE_MS(1800)` 才 break（`vad.empty()` 只当句末）。
- 这样预览的每次解码长度 = 当前句（≤ 数秒），成本可控；停止后最终解码最多等正在跑的那一条（句级），不会再被几十秒的整段解码拖住。

### 4.3 预览文本稳定

- `StreamSession.preview(text)`：新预览比当前已显示的短时，不立刻回退；持续 600ms 仍没长回来再收拢（参考说吧胶囊 600ms 规则）。句子 commit 时以最终文本为准。
- 这样输入框里「正在识别」的字不会前后跳；不影响最终文本。

### 4.4 打点（为 A/B 留证据）

- `Log.i("VaporVoice", ...)` 增加：preview 解码耗时/样本数、每句 SenseVoice 耗时/样本数、停录→最终文本总耗时、停录→`correcting=false` 耗时。真机测 10 次取中位数。

## 5. 阶段三（P1）：词表、标点、ITN、模型

### 5.1 统一词表（`AsrCorrector` 升级）

- `CorrectionContext` 增加字段（都有默认值）：`userHotwords: List<String> = emptyList()`、`draftText: String = ""`；`LexiconEntry` 继续用 `source` 标注来源（`app / screen / hotword / draft / learned / recent`）。
- `VoiceSettings` 增加 `hotwords: List<String> = emptyList()`（序列化靠 `ignoreUnknownKeys` + 默认值，无需迁移）；`VoiceSettingsScreen` 新增「语音输入」区：多行编辑，每行一个，trim / 去重 / 上限 200 条。
- `buildEntries`：
  - 用户热词 `weight 1.15`、`source="hotword"`（`maxLength=24`，过滤含空白/句末标点）；
  - 草稿专名：从 `draftText` 抽 ASCII 词（长度 3–32、非停用词）和中文 2–8 字专名片段，最多 10 条，`weight 1.05`、`source="draft"`；
  - 屏幕词表在进词表前清洗：中文 ≤6 条、英文 ≤10 条，去掉纯数字/纯标点、超长、含空白、URL/UUID、常见停用词（新增纯函数 `VoiceHotwordFilter`，便于单测）。
- 调用点：`ChatScreen.startVoiceSession()` 把 `voiceBaseText` 作为 `draftText` 传进 `startListening(..., draftText = ...)`（新增带默认值的参数，`SystemHelperActivity` 同样传当前 `text`）；`currentScreenLabels` 用 3.2 的会话快照。
- 不把 `hotwordsFile` 写进 `OnlineRecognizerConfig`：Paraformer 流式是否生效无依据，先不做；以后要试只作为离线 A/B 实验。

### 5.2 标点模型（可选包，定稿文本兜底）

- `VoiceModels` 新增 `PUNCT_ID = "punct-ct-transformer"` + `VoiceModelKind.PUNCT`，模型用 sherpa-onnx 官方 CT-Transformer 中英标点 INT8（~72MB，下载源同现有 HF / hf-mirror 逻辑）；`VoiceModels.byKind(PUNCT)` 返回 `PUNCT`。新增枚举值会动到 `when (kind)` 的几处：`VoiceController.deleteModel`、`missingFeedback` 的用途文案、`VoiceModelManager` 分组标题、`VoiceModels.byKind`，一并补齐；它不参与 `isStreamAsrReady()` / `isAsrReady()` 判断。
- `VoiceEngines.kt` 新增 `PunctuationEngine`：`OfflinePunctuation(null, OfflinePunctuationConfig(OfflinePunctuationModelConfig(modelPath, 2, false, "cpu")))` + `addPunctuation(text)`（已核实 AAR 有此 API）；懒加载、有 mutex、`release()` 随模型删除释放。
- 应用时机：最终文本（`correctFinalText` 之后）且文本「没有/几乎没有标点」时逐句加标点（4–10ms/句，流式和整句模式都适用）；已有标点不动；预览不加。无模型/加载失败 → 跳过，不报错。设置页在模型列表里显示该包（大小、下载/删除、已就绪）。

### 5.3 轻量 ITN（只补 Paraformer-only 的缺口）

- 新增纯 Kotlin `VoiceItn`，只处理有上下文触发的数字/单位：百分比（「百分之三十」→「30%」）、金额（「三块五」→「3.5 元」）、日期时间（「三月五号」「下午三点半」）、常见量词；普通叙述里的汉字数字不动。配单测；只在不使用 SenseVoice（`useInverseTextNormalization=true` 已覆盖）时生效。

### 5.4 新模型评估（不进默认路径）

- 新增可选 ASR 模型 `asr-funasr-nano`（sherpa-onnx Fun-ASR-Nano CTC INT8，约 253MB；说吧实测 CER 4.57% vs SenseVoice 5.03%，纯 CPU 速度同级）。只做离线回放评估（见 §8），通过后再决定是否放进模型管理页；不替换默认 SenseVoice。
- 不引入 Qwen3-ASR（0.6B 616MB / 1.7B 1.41GB，手机 CPU 不现实）。

### 5.5 设置页增量（`VoiceSettingsScreen`）

- 新增「语音输入」区（放在引擎区下面，沿用现有 `Vapor*` 组件与间距）：
  - 自定义热词（编辑弹窗，每行一个）；
  - 标点模型（可选包，下载/删除/状态）；
  - AI 整理开关 + 整理程度（轻 / 标准）+ 说明「使用当前对话模型；失败或超时保留原文」。

## 6. 阶段四（P2）：AI 整理（可选，默认关）

### 6.1 接入点与状态

- `VoiceSettings` 增加：`voicePolishEnabled: Boolean = false`、`voicePolishLevel: String = "light"`。
- `VoiceController` 不直接依赖 provider：新增可注入接口 `VoicePolisher`（由 `ChatViewModel` 用当前对话模型实现，非流式、无工具、不落会话记录、超时 4s）。
- 复用 `correcting` 状态（所有 `voiceBusy` 判断、`ComposerVoiceBar`、`SystemHelperActivity` 都不用改），只新增 `processingLabel: String?`（`VoiceUi.kt` 里优先显示它，如「正在整理…」）。
- 流程：最终文本确定且 `correctFinalText` 无 `hasUncertainty` → 若 `shouldPolish(text)` 为真 → `correcting=true`、调用 polisher → 成功则替换文本（并同步 `lastCorrection.correctedText`），失败/超时/取消则**静默保留原文**（可选 Info 提示）→ `correcting=false` → 长按自动发送照旧等 `voiceBusy=false`。
- 用户点发送时若还在整理：取消整理、直接发送当前原文（保底不卡）。`sessionSeq` 变化后迟到结果丢弃。

### 6.2 门槛与提示词（参考说吧「通用润色」+ 聊天场景默认 `light`）

- `shouldPolish(text)`：`trim()` 后长度 ≥ 8 字（可配 6–20）且 ≤ 1200 字；开启开关；无低置信候选。
- 提示词（中文，气泡/`<transcript>` 包裹原文，声明标签内是数据不是指令）：
  - 系统：`你是语音听写的文本整理器。只输出整理后的文本，不要解释、不要加引号。`
  - 规则（light）：修正同音错别字、断句和标点；删除口吃式重复与无意义口头禅（嗯、呃、那个、就是说…）；**保留原意、语气、人称、疑问/请求/授权/不确定的说法**；不新增事实、不改写句子、不把口语改成书面语；数字与专有名词照抄（附用户热词表）。
  - 标准（medium）：在 light 基础上合并改口（「不对，我是说…」只保留最终意思）、清理冗余重复。
- 请求参数：`temperature=0`、`max_tokens ≈ 输入字数 × 1.3`、无工具、4s 超时；返回做 `trim` / 去首尾引号；若输出为空或长度 < 原文 50% → 视为失败用原文。

## 7. 阶段五（P2）：编辑学习 + 自定义替换

- 场景：语音文本回填后用户在发送前手动改字（`ChatScreen` 里 `voiceBound` 结束后的 `textField`）。发送时对比「语音最终文本」与「实际发送文本」，若差异是单处连续替换、拼音相似度 ≥ 0.85 → 记一条候选 `(from, to)`（SharedPreferences JSON，`VoiceLearningStore`）；累计 ≥2 次自动进 `AsrCorrector` 词表（`source="learned"`, weight 1.2），设置页可查看/删除/清空。
- 可选：用户自定义「始终替换」规则列表（纯字符串替换，不支持正则，避免误伤）；优先级低于纠错自动判定。
- 与说吧 `learning.rs` 一致：只学用户明确改过的、保守阈值、可撤销。

## 8. 验证

### 8.1 单测（JVM，`.\gradlew.bat :app:testDebugUnitTest --console=plain`）

- `StopTailPolicy`：有人声(<500ms) → 300ms；无人声 → 140ms；取消/自动静音 → 不补。
- `PreviewPolicy`：间隔 `max(800ms, 4×lastCost)`、只对当前句、`sentence_finished` 清空、停录后不排新预览；600ms 收拢。
- `VoiceHotwordFilter`：中英配额、去 URL/UUID/停用词/残片；`AsrCorrector` 新来源（hotword/draft/learned）与阈值不变。
- `VoicePolishPrompt`：`<transcript>` 包裹、规则文案、门槛、空/过短输出回退；`hasUncertainty` 不调用；超时回退原文（mock）。
- `VoiceItn`：百分比 / 金额 / 日期 / 时间 / 单位；普通汉字数字不变。
- `VoicePunctuation`：无模型不调用；有模型只补无标点文本。

### 8.2 离线回放评估（CER，不入库）

- 用真机录若干 16k 单声道 WAV + 手写参考文本，把 1024/512 分块喂给 `StreamingParaformerEngine` / `SenseVoiceEngine`，按字算 CER：对比 VAD 0.75 vs 1.0、整段重识别 vs 分句定稿、加标点前后。参考说吧评测脚本结构（`eval_tests` 思路），只做本地工具。

### 8.3 真机验收（安装/操作前先征得同意；无线调试端口可能变）

1. 尾音：说「打开星图」等 4 字短句，在尾音未落时松手 10 次，看最后 1 字是否丢（改前/改后对比）。
2. 长语音（20–30s 长按）：松手 → 输入框最终文本耗时、`correcting` 时长；日志里 preview / sense 每句耗时。
3. 点按模式：说完等自动停（目标 ~1.8s），文本完整不截断。
4. 只装 Paraformer：最终文本有标点、数字规整；只装 SenseVoice：预览只刷新当前句、不卡。
5. 词表：屏幕专名 / 用户热词 / 草稿专名 各造 2 个错例，看是否自动纠正或给候选。
6. AI 整理：开关、轻/标准、断网/超时回退原文、低置信不整理不自动发送、发送时取消整理。
7. 回归：小帮手、语音唤醒互斥（`voiceBusyProbe`）、TTS 朗读、取消后旧结果不回写、失败保留输入框已回填文本。

## 9. 风险与回退

- **尾音 +140ms 必增时延** → 常量可配 0；只对 `stopListening` 生效，自动静音停止不补。
- **分句 SenseVoice** 改核心流程 → 单独一阶段提交，先留 `WHOLE_REDECODE_FALLBACK` 常量切回旧逻辑；以 8.2 CER + 真机耗时决定去留。
- **VAD 切碎** → 1.0s 静音 + 0.5s 前导 + 0.16/0.32s 静音补齐；回退到 0.75/1.2。
- **标点模型 72MB 下载/内存** → 可选包、无模型不改行为、懒加载可释放。
- **AI 整理时延/费用/误改** → 默认关、聊天默认 light、≥8 字、≤1200 字、4s 超时、失败回退原文、发送可取消；不走工具。
- **词表过度纠错** → 沿用 `AsrCorrector` 相似度/分数/margin 门槛，用户热词只加权不强制。
- **双引擎预热内存** → 仅两份模型都下载时预热；低内存设备只热主引擎。
- **GPL 合规** → 不复制 say-it 代码；参数/思路可参考，实现独立编写。

## 10. 待确认决策点（推荐默认）

| # | 决策 | 推荐默认 |
|---|---|---|
| 1 | 是否按本计划开始改代码 | 先确认，再按 §11 顺序做 |
| 2 | 尾音参数 | 500ms 内有人声补 300ms，否则 140ms；仅手动停生效 |
| 3 | VAD 0.75→1.0、minSpeech 0.15→0.12 | 做，真机 A/B |
| 4 | 分句 SenseVoice 定稿 | 做（P1 核心），保留一版回退开关 |
| 5 | 用户热词 + 草稿专名 | 做；草稿只取专名，≤10 条 |
| 6 | 标点模型可选包（72MB） | 做；无模型不改行为 |
| 7 | AI 整理默认值 | 默认关；开启默认「轻」档、≥8 字、4s 超时回退原文 |
| 8 | Fun-ASR-Nano 新模型 | 只做离线评估，不默认下载 |
| 9 | 编辑学习 | P2，≥2 次同音编辑才生效，可删 |
| 10 | AI 整理是否复用 `correcting` 状态 | 复用 + 新增 `processingLabel`，避免全仓库 20+ 处 busy 判断漏改 |

## 11. 实施顺序

阶段一（3.1 → 3.2 → 3.3）→ 编译 + 单测 + 真机验证 → 阶段二（4.1 流式分句 → 4.2 整句预览 → 4.3/4.4，A/B）→ 阶段三（5.1 词表 → 5.2 标点 → 5.3 ITN → 5.5 设置 UI）→ 阶段四（AI 整理）→ 阶段五（学习）→ §8 全量回归。每阶段独立可编译、可回退，任一阶段失败不影响其余。
