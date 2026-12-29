import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

android {
    namespace = "studio.unl.vapor"
    compileSdk = 37

    defaultConfig {
        applicationId = "studio.unl.vapor"
        minSdk = 26
        targetSdk = 37
        versionCode = 2026122901
        versionName = "0.1.1"

        // 离线语音运行时 sherpa-onnx 的 AAR 带 4 个 ABI（arm64/armv7/x86/x86_64，解压约 148MB）；
        // 只保留 arm64-v8a 与 x86_64，并按 ABI 拆包另出一个 universal 包。
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    buildTypes {
        debug {
            // R8 代码裁剪 + 资源压缩：去掉未用代码与未用资源（keep 规则见 app/proguard-rules.pro）。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // 日常装机也用非调试包：debuggable=true 时系统只做解释执行/JIT，长会话滚动在省电模式下降频后明显掉帧。
            // 关闭后 APK 仍是 debug 签名（可直接覆盖安装、不丢数据），但 ART 会按正常方式编译执行，流畅度好很多。
            isDebuggable = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // 用 debug 签名密钥给 release 包签名：可以直接覆盖安装现有 debug 包（不丢数据、无需卸载），
            // 而非 debuggable 的 release 变体没有调试检查、Compose 也是 release 运行时，真机流畅度明显更好。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            // 构建时由 generateLicenseAssets 生成的第三方声明与许可全文（assets/licenses/）。
            assets.srcDir(layout.buildDirectory.dir("generated/licenses-assets").get().asFile)
        }
    }
    packaging {
        jniLibs {
            // 终端 PTY 组件与 proot 都是可执行的 PIE 文件（以 .so 名义随包），必须解压到 nativeLibraryDir 才能 exec；
            // 保持原样不裁剪符号，避免 strip 破坏 proot loader。
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libvapor_pty.so", "**/libproot_exec.so", "**/libproot_loader.so")
        }
        resources {
            excludes += "META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
        }
    }
}

// 把第三方声明与许可全文同步进 APK 的 assets/licenses（仓库内 docs/licenses 为唯一真源）。
val generateLicenseAssets by tasks.registering(Sync::class) {
    from(rootProject.file("THIRD_PARTY_NOTICES.md")) {
        into("licenses")
    }
    from(rootProject.file("docs/licenses")) {
        into("licenses/docs/licenses")
    }
    from(rootProject.file("LICENSE")) {
        rename { "LICENSE.txt" }
        into("licenses")
    }
    into(layout.buildDirectory.dir("generated/licenses-assets"))
}

tasks.configureEach {
    if (name == "mergeDebugAssets" || name == "mergeReleaseAssets" || name == "preBuild") {
        dependsOn(generateLicenseAssets)
    }
}

dependencies {
    implementation(project(":vapor-core"))
    implementation(project(":vapor-provider"))
    implementation(project(":vapor-orchestrator"))
    implementation(project(":vapor-web"))
    implementation(project(":vapor-knowledge"))
    implementation(project(":vapor-browser-bridge"))
    implementation(project(":vapor-mcp"))
    implementation(project(":vapor-data"))
    implementation(project(":vapor-android"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.runtime)
    implementation(libs.compose.material3)
    implementation(libs.compose.animation)
    implementation(libs.material.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // 原生 LaTeX 公式排版（自带 KaTeX 字体与 JNI 库）。
    implementation(libs.ratex.android)
    // 离线语音：sherpa-onnx 运行时（JitPack v2.0.4 离线 AAR，含 arm64-v8a JNI）+ bz2/tar 模型包解压。
    implementation(files("libs/sherpa-onnx-v2.0.4.aar"))
    // 本地 OCR（图片 / 截图脱敏）：ONNX Runtime 1.28.0。与 sherpa-onnx 各自带一份 libonnxruntime.so，
    // 符号版本不一致，所以重新打包了 AAR：JNI 依赖改指向 libonnxrt_java.so，运行时库放在 jniLibs 里单独加载。
    // 模型不在包里，由 设置 → 资源管理 按需下载（见 ResourceCatalog.OCR）。
    implementation(files("libs/onnxruntime-android-1.28.0.aar"))
    // 语音识别槽位纠错：TinyPinyin（汉字转拼音）+ java-string-similarity（归一化编辑距离）。
    implementation(files("libs/tinypinyin-3.0.0.jar", "libs/java-string-similarity-2.0.0.jar"))
    implementation(libs.commons.compress)
    // 服务商品牌 SVG 图标渲染（图标素材来源见 THIRD_PARTY_NOTICES.md）。
    implementation(files("libs/androidsvg-1.4.aar"))

    testImplementation(libs.junit)
}