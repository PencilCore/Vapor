# Vapor

**Version:** 0.1.0 (`versionCode 2026122801`) Beta | **Stack:** Kotlin 2.4.21, Jetpack Compose, AGP 9.5.1, Room 2.8.5, JDK 21 | **Android:** minSdk 26, targetSdk/compileSdk 37, applicationId `studio.unl.vapor`

## What

Vapor is an open-source Phone Use agent for Android: it reads the screen, taps and operates local apps,
runs local device tools, and bundles a virtual-display workbench, browser, terminal, and MCP support.

## Quick Start

```bash
./setup.sh                         # Check JDK 21 + Android SDK, then build the Debug APK
./gradlew :app:assembleDebug --console=plain   # APK: app/build/outputs/apk/debug/Vapor-debug.apk
```

Windows PowerShell: use `.\gradlew.bat` in place of `./gradlew`.

## Commands

```bash
# All unit tests (same set as CI)
./gradlew :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test \
  :vapor-knowledge:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest \
  :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain

# MCP module tests (not yet in CI)
./gradlew :vapor-mcp:test --console=plain

# Settings-field ledger check (run after changing settings)
python tools/check_settings_fields.py
```

## Architecture

```text
app/                   Compose Android client (ChatViewModel, screens, workbench UI)
vapor-core/            Agent loop, events, cancellation (pure JVM)
vapor-provider/        Anthropic Messages / Gemini / OpenAI-compatible streaming providers
vapor-orchestrator/    Prompts, tool registry, skills, approvals, compaction, retries, subagents
vapor-web/             Web search providers and URL safety
vapor-knowledge/       Knowledge base logic
vapor-browser-bridge/  CDP bridge for the built-in browser
vapor-mcp/             MCP client/server plumbing
vapor-data/            Room persistence, migrations, backup models
vapor-android/         Capabilities, accessibility, Root/Shizuku, virtual display, device tools
docs/ tools/ design/   Development docs, maintenance scripts, screenshots and banner
```

The Compose client in `app/` collects state through `ChatViewModel` and drives one agent loop in
`vapor-core` via `vapor-orchestrator`; `vapor-provider` streams model output, tools are implemented by
`vapor-android` / app tools, and results persist through `vapor-data`. The seven `vapor-*` JVM modules
(everything except `vapor-data`, `vapor-android`, and `app`) must never `import android.`.

## Key Files

```text
docs/DEVELOPMENT.md                         Full architecture, extension guide, testing, troubleshooting
AGENTS.md                                   Repository rules for AI coding agents (red lines, change map)
CONTRIBUTING.md                             Human contribution rules, AI disclosure, DCO, code conventions
docs/settings-fields.md                     Settings-field ledger (must match settings code)
gradle/libs.versions.toml                   Version catalog for all dependencies and plugins
app/build.gradle.kts                        Android app config, version, ABI splits, signing
app/src/main/java/studio/unl/vapor/MainActivity.kt    Top-level navigation and app shell
app/src/main/java/studio/unl/vapor/ChatViewModel.kt   Chat state, tool registration, orchestration glue
app/src/main/java/studio/unl/vapor/ChatScreen.kt      Chat UI
vapor-core/src/main/kotlin/.../AgentLoop.kt           Single agent loop implementation
.github/workflows/ci.yml                    CI: unit tests + Debug APK build
```

## Configuration

There is no `.env` file; the app reads no environment variables. Build prerequisites are JDK 21 and an
Android SDK with platform 37. Point Gradle at the SDK via `ANDROID_HOME` / `ANDROID_SDK_ROOT` or
`local.properties` (`sdk.dir=...`). API keys, providers, and MCP servers are configured at runtime in
the app's Settings screen and stored locally on the device.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) and [AGENTS.md](AGENTS.md) before making changes.