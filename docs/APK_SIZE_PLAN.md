# Vapor 包体（APK）精简计划

> 状态：**P0 已实施**（2026-12-24 18:07 实测 32.69 MB，待真机回归）；P1~P4 待定｜更新：2026-12-24（上一版 2026-12-20 针对 33.9 MiB，本轮按 49.2 MB 重测重排）
> 基准：`app/build/outputs/apk/debug/Vapor-debug.apk`（49,234,201 bytes = **49.23 MB / 46.95 MiB**，2026-12-24 17:39，MD5 `4EBF8A3F97378993C991E6FE5290DC48`）
> 范围：`app/build.gradle.kts`、新增 `app/proguard-rules.pro`、`app/src/main/jniLibs/`、`app/libs/`、依赖清理。不改功能、不删离线语音与本地 OCR。
> 目标：**P0 → 约 37~39 MB**（-10~12 MB）；**P0 + P1 → 约 27~28 MB**（-43%）。

> 单位说明：本版大小一律按 **MB = 10^6 bytes**（括号内注明 MiB）。上一版的 33.9 是 MiB 口径（= 35.55 MB）。

---

## 0. 一页结论

| 项 | 现状（实测） | 占比 | 病根 / 机会 |
|---|---:|---:|---|
| APK 总大小 | **49.23 MB**（46.95 MiB） | 100% | 比 12-20 的 33.9 MiB 多 13.7 MB（13.1 MiB），全是新增的：OCR 的第二份 ONNX Runtime、业务代码变多、assets 变多 |
| dex（4 个） | **21.21 MB** | 43.1% | **debug / release 仍然都没开 R8**（两处 `isMinifyEnabled = false`，也没有 `proguard-rules.pro`）；`material-icons-extended` 还在，23,529 个 class / 11.38 MB 字节码，实际只用了 161 个图标 |
| native lib（11 个） | **25.91 MB** | 52.6% | 里面躺着**两份完整的 ONNX Runtime**：`libonnxrt_java.so` 10.57 MB（OCR，1.28.0）+ `libonnxruntime.so` 7.96 MB（sherpa 语音，1.28.2）= **18.53 MB，占 APK 37.6%** |
| assets（130 个） | 1.37 MB | 2.8% | silero_vad 0.50 / zonos3 worker.js 0.25 / KaTeX 字体 0.30 / model_logos 0.13 … |
| resources.arsc + res | 0.53 MB | 1.1% | 开资源压缩后小幅下降 |
| 其他（META-INF 等） | 0.14 MB | 0.3% | — |

**可直接执行的结论（按性价比排序）：**

1. **P0（先做，10 分钟，-10~12 MB）**：`debug` 和 `release` 都打开 `isMinifyEnabled = true` + `isShrinkResources = true`，新增 `app/proguard-rules.pro`（4 条 keep），日常仍然 `.\gradlew.bat :app:assembleDebug`。dex 21.21 MB → 约 9~11 MB，**APK 49.2 → 约 37~39 MB**。
2. **P1（最大单笔，-10.57 MB）**：两份 ONNX Runtime 同为 1.28.x，C API 兼容，只差 ELF 符号版本标签（`VERS_1.28.0` vs `VERS_1.28.2`）与 `DT_NEEDED` 文件名。patch 111 KB 的 `libonnxruntime4j_jni.so`（2 个等长字符串 + 1 个 32 位 hash）让它直接连 sherpa 的 `libonnxruntime.so`，删掉 `libonnxrt_java.so`。**P0+P1 后约 27~29 MB**。
3. **P2（可选，-3~4 MB 仅当 debug 不开 R8）**：移除 `material-icons-extended`，161 个图标本地化。若 P0 已给 debug 开 R8，它不再省包体，只省 23.5k class 的构建/dexopt 开销。
4. **P3（顺手，合计 <0.2 MB）**：`zonos3/web-engine/worker.js` 没有 minify（1.07 MB / 43,045 行）；`model_logos` 两张 PNG 转 WebP。
5. **P4（深水区，非必要）**：P1 走不通才做 OCR 专用 ORT minimal build；想把包压到 <20 MB 才需要动 sherpa 自己的 ORT。

---

## 1. 现状测量（2026-12-24）

### 1.1 APK 分类构成

| 类别 | 条目数 | 原始大小 | 压缩后（占 APK） |
|---|---:|---:|---:|
| `lib/arm64-v8a/*.so` | 11 | 69.50 MB | **25.91 MB（52.6%）** |
| `classes*.dex` ×4 | 4 | 69.32 MB | **21.21 MB（43.1%）** |
| `assets/` | 130 | 3.08 MB | 1.37 MB（2.8%） |
| `resources.arsc` | 1 | 0.51 MB | 0.51 MB（1.0%） |
| `res/` | 56 | 0.04 MB | 0.02 MB（0.04%） |
| 其他（META-INF / kotlin 等） | 208 | 0.38 MB | 0.14 MB（0.3%） |
| ZIP 中央目录 | — | — | 0.07 MB（0.15%） |
| **合计** | 562 | — | **49.23 MB** |

**相比 12-20（33.9 MiB = 35.55 MB）涨的 13.7 MB 在哪：**

| 类别 | 12-20 | 现在 | 增量 | 原因 |
|---|---:|---:|---:|---|
| native | 15.31 MB（14.60 MiB） | 25.91 MB | **+10.60 MB** | 本地 OCR 引入第二份 ONNX Runtime：`libonnxrt_java.so` 10.57 MB + `libonnxruntime4j_jni.so` 0.03 MB；其余 native 分毫未变 |
| dex | 18.47 MB（17.61 MiB） | 21.21 MB | +2.74 MB | `studio.unl.vapor` 字节码 3.96 → 7.30 MB（43,459 class，这三天新功能），正常 |
| assets | 1.05 MB（1.00 MiB） | 1.37 MB | +0.32 MB | 新增 `zonos3/web-engine/worker.js` 等 |
| arsc + res + 其他 | ~0.65 MB | ~0.67 MB | ~0 | — |

### 1.2 native 库明细（按压缩后大小，11 个共 25.91 MB）

| 库 | 原始 | 压缩后 | 备注 |
|---|---:|---:|---|
| `libonnxrt_java.so` | 28.64 MB | **10.57 MB** | 本地 OCR 用的 ONNX Runtime **1.28.0** 官方 arm64 全量库；被改名以免与 sherpa 撞名；位置 `app/src/main/jniLibs/arm64-v8a/` |
| `libonnxruntime.so` | 22.25 MB | **7.96 MB** | `libs/sherpa-onnx-v2.0.4.aar` 自带，ONNX Runtime **1.28.2** |
| `libsherpa-onnx-jni.so` | 6.96 MB | 2.78 MB | 语音 JNI（已 strip） |
| `libsherpa-onnx-c-api.so` | 6.54 MB | 2.67 MB | 语音 C API（已 strip） |
| `libratex_ffi.so` | 3.22 MB | 1.27 MB | LaTeX 排版 |
| `libsherpa-onnx-cxx-api.so` | 1.49 MB | 0.49 MB | 语音 |
| `libproot_exec.so` | 0.26 MB | 0.12 MB | 可执行 PIE，别 strip |
| `libonnxruntime4j_jni.so` | 0.11 MB | 0.03 MB | ORT Java 的 JNI 桥；`DT_NEEDED = libonnxrt_java.so` |
| `libvapor_pty.so` / `libproot_loader.so` / `libandroidx.graphics.path.so` | 0.04 MB | 0.01 MB | — |

**两份 ONNX Runtime 的细节（P1 的依据）：**

| | OCR 这份 | sherpa 这份 |
|---|---|---|
| 文件 | `libonnxrt_java.so` 10.57 MB（raw 28.64 MB） | `libonnxruntime.so` 7.96 MB（raw 22.25 MB） |
| 版本 | 1.28.0 | 1.28.2 |
| 导出符号 | `OrtGetApiBase@@VERS_1.28.0`、`..._CPU`、`..._Nnapi` | `OrtGetApiBase@@VERS_1.28.2`、`..._CPU`、`..._Nnapi` |
| SONAME | `libonnxrt_java.so` | `libonnxruntime.so` |

- `libonnxruntime4j_jni.so`（111 KB）的未定义 ORT 符号**只有 3 个**：`OrtGetApiBase@VERS_1.28.0`、`OrtSessionOptionsAppendExecutionProvider_CPU@VERS_1.28.0`、`..._Nnapi@VERS_1.28.0`；sherpa 的库全部导出（只是版本标签是 `VERS_1.28.2`）。
- 也就是说两边**只差链接期的符号版本标签和 DT_NEEDED 写的文件名**，C API 同属 1.28.x。
- 重新打包的 `libs/onnxruntime-android-1.28.0.aar` 只有 `classes.jar`（69 个 class）+ 4 个 ABI 的 `libonnxruntime4j_jni.so`，**没有 consumer `proguard.txt`**（P0 要自己补 keep，见 §1.4）。

### 1.3 dex 里都是什么（`apkanalyzer dex packages --defined-only`，字节码量 34.60 MB / 219,898 class）

| 包 | 字节码 | class 数 | 说明 |
|---|---:|---:|---|
| `androidx` | 21.06 MB | 117,637 | 其中 **`androidx.compose.material.icons` 11.38 MB / 23,529 class**（`material-icons-extended` 整包） |
| └ 其余 Compose | ~7.65 MB | — | material3 / foundation / ui / runtime / animation |
| `studio.unl.vapor` | 7.30 MB | 43,459 | 业务代码（12-20 时 3.96 MB / 26,332 class） |
| `com.pencilcore.*` | 1.91 MB | 13,300 | 底层模块 |
| `org.apache.*`（commons-compress） | 1.47 MB | 16,600 | 解 bz2/tar 模型包用 |
| `kotlin` / `kotlinx` | 0.99 / 0.74 MB | 18,524 | 正常 |
| `com.k2fsa.sherpa.onnx` / `com.caverock` | 0.29 MB | — | 正常 |
| okhttp3 + okio + androidx.core + 其余 | ~0.9 MB | — | 正常 |

- 源码实际引用的 Material 图标：**161 个**（58 个文件，`Icons.Outlined.*` 为主，少量 `Filled.*` / `AutoMirrored.*`）。
- **R8 仍是关的**：`app/build.gradle.kts` 的 `debug {}`（L48-53）与 `release {}`（L54-59）都是 `isMinifyEnabled = false`；`app/` 下没有 `proguard-rules.pro`。12-20 那版计划的 P0 还没落地，dex 没有做过任何裁剪。

### 1.4 R8 敏感点（12-24 复扫，keep 按这个来）

| 位置 | 机制 | 需要 keep |
|---|---|---|
| `vapor-android/.../display/host/DisplayHostMain.kt`（`object DisplayHostMain`） | root 用 `CLASSPATH=<apk> app_process ... com.pencilcore.vapor.android.display.host.DisplayHostMain` 按类名启动，代码里只有字符串 | **必须** keep 类名 + `main` |
| `TerminalConsoleUi.kt` 的 `TerminalJsBridge`、`Zonos3WebTtsEngine.kt` 的 JS 桥 | `addJavascriptInterface` 通过反射调 `@JavascriptInterface` 方法（现在是两处） | **必须** keep 带注解的方法 |
| **`ai.onnxruntime.**`（本次新增）** | ORT Java 的 JNI 导出符号是 `Java_ai_onnxruntime_*`，类名/方法名被 R8 改掉会 `UnsatisfiedLinkError`；重打的 AAR 无 consumer rules | `-keep class ai.onnxruntime.** { *; }`（69 class，约 0.12 MB） |
| **`com.k2fsa.sherpa.onnx.**`（本次新增保险）** | sherpa AAR 的 `proguard.txt` 是空的；JNI 按 `Java_com_k2fsa_sherpa_onnx_*` 绑定 | `-keep class com.k2fsa.sherpa.onnx.** { *; }`（约 0.16 MB 字节码） |
| Manifest 里所有组件（VaporApplication / MainActivity / VirtualTakeoverActivity / SystemHelperActivity / AgentRunService / PlannedTaskReceiver / WakeWordService 等） | 按类名实例化 | AGP 自动生成，无需手写 |
| kotlinx.serialization（35+ `@Serializable`）、Room、OkHttp、Compose | 自带 consumer rules | 默认即可，出问题再补 |
| `Class.forName("android.*")`（DisplayHostMain / HostTree / DisplayFlags） | 反射的全是系统框架类，不在 APK 内 | 不需要 |

> 失败处理：用 `app/build/outputs/mapping/<variant>/mapping.txt` + `retrace` 定位，只补对应类的 keep；**不要**用 `-dontobfuscate`、`-keep class ** { *; }` 一把梭。

---

## 2. P0：开 R8 + 资源压缩（先做，-10~12 MB）

### 2.1 改动 1：`app/build.gradle.kts`

```kotlin
debug {
    isMinifyEnabled = true
    isShrinkResources = true
    proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
    )
    isDebuggable = false   // 保持不变
}
release {
    isMinifyEnabled = true
    isShrinkResources = true
    proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
    )
    signingConfig = signingConfigs.getByName("debug") // 保持不变
}
```

- **debug 也开 R8**：你日常 `.\gradlew.bat :app:assembleDebug` 的流程不变，出来的 `Vapor-debug.apk` 就是精简后的；debug 本来就 `isDebuggable = false`，不依赖调试器。
- 首次 R8 构建多花 ~10~40 秒。

### 2.2 改动 2：新增 `app/proguard-rules.pro`

```proguard
# 虚拟屏特权 helper：root 通过 app_process 按全限定类名启动，R8 看不到静态引用。
-keep class com.pencilcore.vapor.android.display.host.DisplayHostMain { *; }

# WebView JS 桥：终端与 Zonos3 的 @JavascriptInterface 方法由 WebView 反射调用。
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 本地 OCR：ONNX Runtime Java 的 JNI 导出符号是 Java_ai_onnxruntime_*，按类名/方法名绑定。
# （onnxruntime-android-1.28.0.aar 里没有 consumer proguard.txt）
-keep class ai.onnxruntime.** { *; }

# 离线语音：sherpa-onnx 的 JNI 按 Java_com_k2fsa_sherpa_onnx_* 绑定；AAR 的 proguard.txt 为空。
-keep class com.k2fsa.sherpa.onnx.** { *; }
```

只加这 4 条；不要把整个 app 包 keep 住。

### 2.3 改动 3：构建与体积核对

```powershell
.\gradlew.bat :app:assembleDebug --console=plain
& "$env:LOCALAPPDATA\Android\Sdk\cmdline-tools\latest\bin\apkanalyzer.bat" apk file-size app\build\outputs\apk\debug\Vapor-debug.apk
& "$env:LOCALAPPDATA\Android\Sdk\cmdline-tools\latest\bin\apkanalyzer.bat" dex packages --defined-only app\build\outputs\apk\debug\Vapor-debug.apk
```

**预期**：dex 21.21 MB → **~9~11 MB**（23,529 个未用图标 class 基本全删 + 其余未用代码 / 名称压缩 / 内联），**APK 49.23 MB → 约 37~39 MB**。`res` 本来就 19 KB，`isShrinkResources` 本轮几乎不省体积，主要防以后膨胀；`resources.arsc` 0.51 MB 会小幅下降。
**留存** `app/build/outputs/mapping/debug/mapping.txt`（崩溃栈用 retrace 还原）。

**实施结果（2026-12-24 18:07，`:app:assembleDebug`）**：APK **49,234,201 → 32,686,495 bytes（49.23 → 32.69 MB / 31.17 MiB，-16.55 MB / -33.6%）**，比预估 37~39 MB 多省 5~6 MB。dex 21.21 → **5.09 MB**（定义 class 219,898 → **6,816**）；`resources.arsc` 0.51 → 0.10 MB；lib 25.91 / assets 1.37 不变。`proguard-rules.pro` 在 4 条 keep 之外补了 2 条 `-dontwarn`（`net.jcip.annotations.Immutable`、`org.ahocorasick.trie.Trie`，均来自编译期可选依赖，运行时不用）。已静态核对：`DisplayHostMain` 134 个方法全保留；`ai.onnxruntime.*` 67 个、`com.k2fsa.sherpa.onnx.*` 135 个 class 保留；`TerminalJsBridge`（→`Ldp4;`）4 个、`Zonos3WebTtsEngine`（→`Lwv5;`）8 个 `@JavascriptInterface` 方法及其注解全部在 dex 中；清单里所有 Activity/Service/Receiver/Provider 与 `VaporDatabase_Impl` 保持原名；APK V2 签名有效（debug 证书）。**未做**：真机回归（§2.4）、`:app:assembleRelease` 单独构建。

### 2.4 真机回归清单（P0 必过，不能只看编译过）

- [ ] 覆盖安装现有 debug 包，数据不丢；冷启动正常。
- [ ] **虚拟屏 / helper**（风险最高）：root 或 Shizuku 通道下拉起 `DisplayHostMain`，建屏、触控、读屏、关闭、空闲退出。
- [ ] **终端**：工作台终端 WebView 键盘输入、按键条、resize、输出回显（JS bridge）。
- [ ] **Zonos3 Web TTS**：`@JavascriptInterface` 桥（这次新纳入的，重点过）。
- [ ] **本地 OCR / 图片脱敏**（新增 keep `ai.onnxruntime.**`）：设置 → 资源管理 → 下载 PP-OCRv5 模型 → 图片脱敏能出字。
- [ ] **离线语音**（新增 keep `com.k2fsa.sherpa.onnx.**`）：VAD（silero）/ ASR / TTS 正常。
- [ ] **数据恢复**：会话 / 设置 / 技能标签（Room + kotlinx.serialization）杀进程重开正常。
- [ ] **后台组件**：`PlannedTaskReceiver`、`WakeWordService`、`AgentRunService` 能正常拉起。
- [ ] **设备能力**：无障碍服务、三指闪记、悬浮球、虚拟屏接管、root 状态检测。
- [ ] 模型图标（SVG，androidsvg 反射）显示正常。

---

## 3. P1：合并两份 ONNX Runtime，删掉 `libonnxrt_java.so`（-10.57 MB）

### 3.1 原理

- 两个库同属 ONNX Runtime 1.28.x；`libonnxruntime4j_jni.so` 只需要 3 个符号，sherpa 的 `libonnxruntime.so` 全都导出，且 1.28.2 仍提供 1.28.0 所用的 C API version。
- 唯一拦路的是 ELF 动态链接器会校验的版本标签：JNI 桥要 `@VERS_1.28.0`，sherpa 导出的是 `@VERS_1.28.2`；外加 `DT_NEEDED` 里写的是 `libonnxrt_java.so`。
- **只 patch 111 KB 的 JNI 桥即可**（不用动两个大库）。

（12-24 实测确认：`libonnxruntime4j_jni.so` 里 `libonnxrt_java.so`、`VERS_1.28.0`、小端 `0x027bfe80` 都各只出现 1 次；`VERS_1.28.2` 的 SysV ELF hash 是 `0x027bfe82`。）

### 3.2 步骤（一次性脚本）

1. 从 `libs/onnxruntime-android-1.28.0.aar` 取出 `jni/arm64-v8a/libonnxruntime4j_jni.so`，原地改 3 处（两个字符串等长，hash 4 字节）：
   - `libonnxrt_java.so`（17 字节）→ `libonnxruntime.so`（17 字节）
   - `VERS_1.28.0`（11 字节）→ `VERS_1.28.2`（11 字节）
   - `.gnu.version_r` 里该 version-need 的 `vna_hash`：`0x027bfe80` → `0x027bfe82`（**只改字符串不够，linker 会按 hash 找不到**）
2. 产物放到 `app/src/main/jniLibs/arm64-v8a/libonnxruntime4j_jni.so`（覆盖 AAR 带来的那份）；**删掉** `app/src/main/jniLibs/arm64-v8a/libonnxrt_java.so`。
3. `libs/onnxruntime-android-1.28.0.aar` 改成只留 `classes.jar` 的 jar（如 `libs/onnxruntime-java-1.28.0.jar`），依赖行改成 `implementation(files("libs/onnxruntime-java-1.28.0.jar"))`；或重打一个只替换 arm64 JNI 的 AAR，二选一。
4. 在 `app/src/main/jniLibs/` 留一行注释/README：写明此 JNI 桥已被 patch 到 sherpa 的 `libonnxruntime.so 1.28.2`，**以后升级 sherpa-onnx 或 ORT 时要重新核对**（目标版本标签 + hash）。

示意脚本（未执行，实施时用）：

```python
import struct, pathlib
p = pathlib.Path("libonnxruntime4j_jni.so")
b = bytearray(p.read_bytes())
i = b.index(b"libonnxrt_java.so"); b[i:i+17] = b"libonnxruntime.so"
i = b.index(b"VERS_1.28.0");      b[i:i+11] = b"VERS_1.28.2"
old, new = struct.pack("<I", 0x027bfe80), struct.pack("<I", 0x027bfe82)
assert b.count(old) == 1
j = b.index(old); b[j:j+4] = new
p.write_bytes(b)
```

5. 核对：`unzip -l Vapor-debug.apk | findstr onnxrt` 为空；`lib/arm64-v8a/libonnxruntime.so` 只剩一份；APK 再 -10.57 MB。

### 3.3 验证与回退

- 必须真机回归：**OCR**（设置 → 资源管理下载 PP-OCRv5 模型 → det + rec 都要出字）与**离线语音**（VAD / ASR / TTS，确认共用同一库后 sherpa 仍正常）。安全起见两种功能都冷启动跑一遍。
- 若 OCR 报 `NOT_IMPLEMENTED` / 创建 session 失败（sherpa 的 ORT 可能裁了某个算子）：回退 P1（恢复 `libonnxrt_java.so` 与原 AAR 依赖），转 P4-A。
- 若加载报 `dlopen failed` / `cannot locate symbol "OrtGetApiBase"`：检查 hash 是否改对（`llvm-readelf --version-info` 应显示 `VERS_1.28.2`）。

### 3.4 外部佐证

同样的版本组合（`onnxruntime-android 1.28.0` + `sherpa-onnx` 自带的 `libonnxruntime.so 1.28.2`）已有开源项目踩过并采用同一做法（改 JNI 桥的 `VERS_1.28.0 → VERS_1.28.2` 并重算 ELF hash）：
<https://dev.to/ahmed_ibrahim_1994/two-speech-models-one-apk-no-network-what-broke-running-granite-and-nemotron-offline-on-android-249o>

---

## 4. P2：移除 `material-icons-extended`，161 个图标本地化（可选）

- 现状：依赖还在（`app/build.gradle.kts:103`）；源码用了 161 个（58 个文件）。
- **如果 P0 已给 debug 开 R8**：不再省包体（未用图标已被 R8 删），收益只剩 class 数 -23,529、构建/dexopt 快一点 → 可以不做。
- **如果不想让 debug 跑 R8**（或 R8 只开在 release）：做这个可以省 **~3~4 MB**（未压缩 debug 包）。
- 做法：正则 `Icons\.(Filled|Outlined|AutoMirrored\.Outlined)\.([A-Za-z0-9_]+)` 扫 `app/src/main` 得清单 → 从 Gradle 缓存的 `material-icons-extended` 产物 / SVG pathData 生成 `app/src/main/java/studio/unl/vapor/ui/VaporIcons.kt`（`ImageVector.Builder` / `materialPath`，161 个，约 0.3 MB 字节码量级）→ 全局替换 `Icons.Outlined.X → VaporIcons.X` → 删 `implementation(libs.material.icons.extended)`（`material-icons-core` 里少数的可保留）→ 关键页面逐图标比对。

---

## 5. P3：小项清理（合计 <0.2 MB，顺手）

- `assets/zonos3/web-engine/worker.js`：1.07 MB 原始 / 0.25 MB zip，**43,045 行，没 minify**。terser/esbuild 压一遍，raw 预计减半，zip 约 **-50~70 KB**。
- `assets/model_logos/IFLOW-IFLOW.png`（34 KB）+ `INFINIAI-infiniai.png`（8.7 KB）：转 WebP → 约 **-35 KB**。其余 92 个 SVG 约 90 KB 原始 / 50 KB zip，不动。
- `assets/terminal/xterm.js`、`addon-webgl.js`：已是 minify 版本，不动。
- `assets/PublicSuffixDatabase.list` 41 KB（okhttp 自带）：域名校验要用，不动。
- `assets/fonts`（KaTeX 20 个 ttf，0.30 MB）：LaTeX 排版要用，不动。
- `assets/voice/silero_vad.onnx` 0.50 MB：语音要用，不动。
- 不要做的事：`useLegacyPackaging = false`（APK 会 +24 MB）、新增 ABI、对已 strip 的 `.so` 再 strip、`-dontobfuscate`、全量 keep。

---

## 6. P4：深水区（P1 失败才考虑；想把包压到 <20 MB 才动 sherpa）

- **P4-A OCR 专用 ORT minimal build**（P1 回退方案）：ORT 官方 `build.sh --android_abi arm64-v8a --android_api 26 --minimal_build --disable_rtti --disable_exceptions --include_ops_by_config <PP-OCRv5 det+rec 算子清单>`，只留 OCR 模型用到的算子，替换 `libonnxrt_java.so`。预期 28.64 MB raw / 10.57 MB zip → **约 3~5 MB zip（-6~8 MB）**。备选：官方 `onnxruntime-mobile`（体积更小，但要转 ORT 格式模型、算子覆盖有限，同样要全量回归）。需 NDK/CMake，单独开分支实验。
- **P4-B sherpa 的 ORT 也做 minimal build**（不建议）：sherpa 的 `libonnxruntime.so` 7.96 MB 是语音的地板；sherpa 三个 JNI 5.94 MB、`libratex_ffi.so` 1.27 MB 没有官方瘦身开关，要削只能砍功能（如离线语音改按需下载/独立安装包）。

---

## 7. 实施顺序与验收

| 步骤 | 内容 | 产出 | 预计 |
|---|---|---|---|
| 1 | 改 `app/build.gradle.kts`（debug + release 开 R8 + shrinkResources） | 构建配置 | 5 分钟 |
| 2 | 新增 `app/proguard-rules.pro`（4 条规则） | keep 规则 | 5 分钟 |
| 3 | `:app:assembleDebug`，记录 APK 大小、dex 构成 | `Vapor-debug.apk`、`mapping.txt` | 1 次构建 + 10~40 秒 |
| 4 | 真机过 §2.4 回归清单 | 验收记录 | 30~45 分钟 |
| 5 | P1：patch JNI 桥、删 `libonnxrt_java.so`、改依赖，构建 → OCR/语音回归 | 合并后的包 | 1~2 小时 |
| 6 | （可选）P2 图标本地化 / P3 小项 | — | 1~2 小时 |
| 7 | （可选）P4-A ORT minimal build 分支实验 | — | 另议 |

**验收标准**

- P0 后：APK ≤ 40 MB（目标 37~39 MB）；§2.4 清单全 PASS；`mapping.txt` 留存。
- P0+P1 后：APK ≤ 29 MB（目标 27~28 MB）；OCR 与离线语音真机回归通过。
- 无 `-dontobfuscate` / 全量 keep；`useLegacyPackaging = true` 与 `abiFilters = arm64-v8a` 保持不动。