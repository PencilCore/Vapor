# 自定义二次元 TTS（GPL 系引擎 + 用户导入模型）

Vapor 本体以 GPL-3.0 发布。语音合成除了内置的 Kokoro（中英双语）与 VITS（中文）之外，还提供两条**面向二次元女声、中/英/日朗读**的扩展路径：

| 路径 | 推理位置 | 引擎许可证 | 适用场景 |
|---|---|---|---|
| A. Style-Bert-VITS2 远端服务 | PC / 服务器 | AGPL-3.0（`text/user_dict` 为 LGPL-3.0） | 二次元女声、情绪风格、日语音色、中文/中英混读；手机只发文本、播 WAV |
| B. 用户导入模型包 | 手机本地（sherpa-onnx） | 由模型包自身标注；App 本体 GPL-3.0 | 导入 Sherpa-ONNX VITS / Piper / Kokoro 布局的 `.onnx` 模型，离线可用 |

> 许可证边界：应用代码许可证、推理引擎许可证、模型权重许可证、角色声音 / 形象 / 数据集授权要**分别核对**。即使模型卡标 MIT，也不代表其中的游戏 / 动画 / VTuber 语音集可以随 App 分发或商用。Vapor 不内置、不分发任何二次元角色权重，全部由用户在设置里自行配置或导入。本文不构成法律意见，分发或商用前请单独做许可证审查。

---

## A. Style-Bert-VITS2 远端服务（二次元女声主路线）

Vapor 不对接固定模型，而是对接 [Style-Bert-VITS2](https://github.com/litagin02/Style-Bert-VITS2) 官方 FastAPI 服务（`server_fastapi.py`，主仓库 AGPL-3.0）。模型权重留在电脑上，手机上只保存连接配置。

### 1. 在 PC 上启动服务

```bash
git clone https://github.com/litagin02/Style-Bert-VITS2.git
cd Style-Bert-VITS2
python -m venv venv
# Windows: venv\Scripts\activate    Linux/macOS: source venv/bin/activate
pip install -r requirements.txt
python webui.py            # 首次运行会下载所需模型与依赖，可在「モデル」页下载或放置自己的模型
python server_fastapi.py   # 启动 API 服务，端口见 config.yml 的 server_config.port
```

- 模型放在 `model_assets/<模型名>/`，至少包含 `config.json`、`*.safetensors`、`style_vectors.npy`。
- 启动后浏览 `http://<PC-IP>:<端口>/docs` 可看到接口文档；`GET /models/info` 返回模型、音色（`id2spk`）与风格列表。
- 默认只在本机监听时，需要把监听地址改为 `0.0.0.0`（在 `config.yml` / 启动参数中调整，具体以所用版本为准），手机与 PC 处于同一局域网即可访问。
- **安全**：不要把服务直接暴露到公网；需要远程访问时用内网穿透 + 鉴权反向代理。官方 README 也提醒默认 CORS 全允许，生产环境应限制 `config.yml` 的 `server.origins`。

### 2. 在 Vapor 里配置

打开 **设置 → 离线语音 → 二次元远端引擎 · Style-Bert-VITS2**：

1. 打开「启用远端合成」。
2. 填写 **服务地址**，例如 `http://192.168.1.10:5000`。
3. 点 **测试连接**：Vapor 请求 `GET /models/info`，成功后会自动填入模型名（仅一个模型时）与第一个音色名；也可以在回复里手动填写 `model_name`、`speaker_name`、`style`（如 `Happy`、`甘々`）。
4. 选择朗读语言：`自动 / 中文 / 英文 / 日文`。`自动` 按文本判断：
   - 含假名（平假名 / 片假名）→ `JP`；
   - 否则含汉字 → `ZH`（中文模型直接读中英混排，不翻译、不拆句）；
   - 纯拉丁字母 → `EN`。
5. 需要更慢或更快的声音时调「长度倍率」（越大越慢）；日常语速仍由「语速与听感」控制。
6. 回到上方「合成引擎与音色」，选中 **Style-Bert-VITS2 二次元远端**，点「试听当前音色」。

### 3. 接口约定

Vapor 的 `RemoteTtsEngine` 调用：

```
GET {baseUrl}/voice?text=...&model_name=...&speaker_name=...&style=...&style_weight=...&language=ZH|EN|JP&length=...&encoding=utf-8
```

- 响应：`audio/wav`（PCM 16-bit / float32、单声道或立体声都可解码为单声道浮点采样）。
- 超时：连接 8 秒、读取 120 秒（CPU 推理较慢，首包可能数秒）。
- 朗读按 `TtsText.splitForSpeech` 分句逐句请求；点击停止会取消进行中的 HTTP 请求。
- 读超时 / 返回非 2xx / 非 WAV 数据时，Vapor 会在输入框上方显示错误提示，不影响文字对话。

---

## B. 用户导入模型包（手机本地离线）

入口：**设置 → 离线语音 → 用户导入模型**，支持「导入 ZIP 模型包」与「导入模型文件夹」。模型保存到应用私有目录 `filesDir/tts/models/user-tts-<id>/`，索引写在 `filesDir/tts/models/index.json`，卸载 App 或点「删除」即清除。

### 1. 支持的模型布局

| engine | 所需文件 | 说明 |
|---|---|---|
| `sherpa-vits`（默认） | 任一 `*.onnx`（默认找 `model.onnx` 或唯一 ONNX）+ `tokens.txt` + 可选 `lexicon.txt`、`number.fst`、`phone.fst`、`dict/` | Sherpa-ONNX VITS 模型；中文建议带 `lexicon.txt`（不要求 jieba 词典时可不带 `dict/`） |
| `piper` | 单个 `.onnx` + `tokens.txt` | Piper 导出的 ONNX 模型，与 `sherpa-vits` 共用推理路径；中文、日文支持取决于模型自带 phonemizer / 词典，并非所有 Piper 模型都能读中日文 |
| `sherpa-kokoro` | `model.onnx` + `voices.bin` + `tokens.txt` + `lexicon-us-en.txt` + `lexicon-zh.txt` + 可选 `dict/`、规则 FST | 与内置 Kokoro 相同布局 |
| `style-bert-vits2` / `bert-vits2` | `.safetensors`（或 `.pth`）+ 可选 `config.json`、`style_vectors.npy` | **仅保存清单，手机端不能推理**；导入后标记「仅服务端权重」，朗读请用路径 A |

> 导入的模型必须与 sherpa-onnx v2.0.4 的 VITS / Kokoro 推理接口兼容。社区里的 Bert-VITS2 ONNX 导出并不一定直接兼容，导入后如加载失败，请用 `export_onnx.py` / sherpa-onnx 官方转换脚本重新导出，或改用路径 A 的远端服务。

### 2. 可选 `model.json`

放在模型包根目录（ZIP 内可位于根或唯一顶层目录），用于补充元数据；不提供时会按文件自动探测。示例：

```json
{
  "id": "my-anime-girl-zh",
  "name": "我的二次元女声（中英混读）",
  "engine": "sherpa-vits",
  "format": "onnx",
  "languages": ["zh", "en", "ja"],
  "mixedLanguage": true,
  "speakers": [
    { "id": 0, "name": "小桃", "gender": "female" }
  ],
  "sampleRate": 22050,
  "license": "GPL-3.0",
  "sourceUrl": "https://example.com/my-model",
  "author": "your-name",
  "notes": "自行转换的测试模型",
  "modelFile": "model.onnx",
  "tokensFile": "tokens.txt",
  "lexiconFile": "lexicon.txt",
  "dictDir": "",
  "ruleFsts": ["number.fst", "phone.fst"],
  "speakerCount": 1
}
```

字段说明：

- `id` / `name`：必填建议；实际安装目录为 `user-tts-` + 安全化后的 `id`。
- `engine`：见上表；留空或 `custom` 时自动探测（有 `voices.bin` → Kokoro；`.safetensors` → Style-Bert-VITS2；`.onnx` + `tokens.txt` → sherpa-vits）。
- `languages` / `mixedLanguage`：用于界面标签与文本预处理；`mixedLanguage: true` 或语言含 `en` 时保留原文（不把英文转成中文近似读音）。
- `modelFile` / `tokensFile` / `lexiconFile` / `dictDir` / `ruleFsts`：模型目录内的相对路径；`ruleFsts` 可为空列表。
- `speakers` / `speakerCount`：用于音色滑杆上限；不在清单里时按已加载引擎的实际音色数。
- `license` / `sourceUrl` / `author`：只保存展示，**不校验**；缺失时导入会给出提醒。

### 3. 导入校验

- 拒绝：ZIP 路径穿越 / 绝对路径、文件数超过 20,000、解压后超过 2 GB、重复模型 id、缺少模型文件或 `tokens.txt`。
- 提醒但不阻断：缺少 `lexicon.txt`、清单未填许可证。
- `style-bert-vits2` / `bert-vits2` 权重包可导入并查看，但不会出现在可选用引擎的试听路径中。

### 4. 语言与音色路由小结

| 输入 | 走向 |
|---|---|
| 中文、中英混排 | 优先内置 Kokoro（离线）或远端 Style-Bert-VITS2 中文模型 / 声明 `mixedLanguage` 的导入模型，原文直接合成 |
| 纯英文 | 远端 `language=EN`；或声明含 `en` 的导入模型；纯中文内置 VITS 仍用 `TtsLatin` 中文近似读音兜底 |
| 日文 | 远端 `language=JP`（需服务端加载日语模型）；或声明含 `ja` 的导入模型 |

中文、日文、英文混排的句子目前按整句交给所选引擎，不自动按语种拆段路由到多个模型。