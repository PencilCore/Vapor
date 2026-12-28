#!/usr/bin/env bash
set -euo pipefail

# Vapor — First-time setup
# Usage: ./setup.sh

echo "=== Vapor Setup ==="
cd "$(dirname "$0")"

# Check JDK 21
if ! command -v java >/dev/null 2>&1; then
  echo "Error: JDK 21 is required, but 'java' was not found." >&2
  exit 1
fi

JAVA_VERSION="$(java -version 2>&1 | awk -F '"' '/version/ {print $2; exit}')"
case "$JAVA_VERSION" in
  21|21.*) ;;
  *)
    echo "Error: JDK 21 is required (found ${JAVA_VERSION:-unknown})." >&2
    exit 1
    ;;
esac

# Locate the Android SDK: env vars, local.properties, then common install paths
if [ -z "${ANDROID_HOME:-}" ] && [ -n "${ANDROID_SDK_ROOT:-}" ]; then
  ANDROID_HOME="$ANDROID_SDK_ROOT"
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -f local.properties ]; then
  SDK_LINE="$(grep -E '^sdk\.dir=' local.properties | head -n 1 || true)"
  ANDROID_HOME="${SDK_LINE#sdk.dir=}"
fi
if [ -z "${ANDROID_HOME:-}" ]; then
  for candidate in "$HOME/Android/Sdk" "/usr/local/lib/android/sdk" "${LOCALAPPDATA:-}/Android/Sdk"; do
    if [ -d "$candidate/platforms" ]; then
      ANDROID_HOME="$candidate"
      break
    fi
  done
fi
if [ -z "${ANDROID_HOME:-}" ] || [ ! -d "$ANDROID_HOME" ]; then
  echo "Error: Android SDK not found. Set ANDROID_HOME or add sdk.dir=<path> to local.properties." >&2
  exit 1
fi
export ANDROID_HOME

if [ ! -f local.properties ]; then
  SDK_DIR="$ANDROID_HOME"
  if command -v cygpath >/dev/null 2>&1; then
    SDK_DIR="$(cygpath -m "$SDK_DIR")"
  fi
  printf 'sdk.dir=%s\n' "$SDK_DIR" > local.properties
  echo "Wrote local.properties (sdk.dir=$SDK_DIR)"
fi

if [ ! -d "$ANDROID_HOME/platforms/android-37" ]; then
  echo "Error: Android SDK platform 37 is missing under $ANDROID_HOME/platforms." >&2
  echo "Install it with sdkmanager \"platforms;android-37\" and re-run ./setup.sh." >&2
  exit 1
fi

chmod +x gradlew

echo "Resolving dependencies and building the Debug APK..."
./gradlew :app:assembleDebug --console=plain

echo ""
echo "=== Setup complete! ==="
APK="app/build/outputs/apk/debug/Vapor-debug.apk"
if [ -f "$APK" ]; then
  echo "Debug APK: $APK"
fi
echo ""
echo "Next steps:"
echo "  1. Run unit tests: ./gradlew :vapor-core:test :vapor-provider:test :vapor-orchestrator:test :vapor-web:test :vapor-knowledge:test :vapor-browser-bridge:test :vapor-data:testDebugUnitTest :vapor-android:testDebugUnitTest :app:testDebugUnitTest --console=plain"
echo "  2. Read docs/DEVELOPMENT.md for architecture and extension guides."
echo "  3. Using Claude Code? CLAUDE.md has the quick start and module layout; AGENTS.md has the repo rules."