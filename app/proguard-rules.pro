# Vapor R8 / 资源压缩 keep 规则（app/build.gradle.kts 的 debug + release 共用）

# 虚拟屏特权 helper：root 通过 app_process 按全限定类名启动，R8 看不到静态引用。
-keep class com.pencilcore.vapor.android.display.host.DisplayHostMain { *; }

# WebView JS 桥：终端（TerminalConsoleUi.TerminalJsBridge）与 Zonos3 Web TTS 的
# @JavascriptInterface 方法由 WebView 反射调用。
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 本地 OCR：ONNX Runtime Java 的 JNI 导出符号是 Java_ai_onnxruntime_*，按类名/方法名绑定。
# （重新打包的 onnxruntime-android-1.28.0.aar 里没有 consumer proguard.txt）
-keep class ai.onnxruntime.** { *; }

# 离线语音：sherpa-onnx 的 JNI 按 Java_com_k2fsa_sherpa_onnx_* 绑定；该 AAR 的 proguard.txt 为空。
-keep class com.k2fsa.sherpa.onnx.** { *; }

# 第三方 jar 的编译期可选依赖（运行时没用到），只屏蔽 R8 缺类警告：
# - java-string-similarity 引用 JSR-305 注解；- tinypinyin 引用 ahocorasick 的可选词典匹配。
-dontwarn net.jcip.annotations.Immutable
-dontwarn org.ahocorasick.trie.Trie

# ChatScreenKt 里的 Composer(@Composable，输入框整块 UI) 参数多、体量大，R8 继续内联优化后会
# 生成 ART 校验器拒绝的巨型方法（java.lang.VerifyError: Verifier rejected class ... Composer ... type Conflict），
# 应用一启动就闪退。整类保持不优化 / 不混淆，交给 Kotlin 编译器原始形态即可通过校验。
-keep class studio.unl.vapor.ChatScreenKt { *; }

# 系统小帮手无障碍悬浮窗宿主：Compose Dialog 的 Window.setWindowManager 通过 WindowManager 的 @hide 默认方法
# createLocalWindowManager(parentWindow) 取本地窗口管理器（SDK 桩里没有该成员，OverlayRoutedWindowManager 用同名
# public 方法覆写它、返回代理自身）。R8 看不到静态调用，不能改名 / 裁剪，否则 Dialog 弹出时会 UnsupportedOperationException。
-keepclassmembers class studio.unl.vapor.assistant.OverlayRoutedWindowManager {
    public android.view.WindowManager createLocalWindowManager(android.view.Window);
}
