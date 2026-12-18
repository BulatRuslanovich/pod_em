#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
base="${XDG_DATA_HOME:-$HOME/.local/share}/risemath"
mkdir -p "$base"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
if [[ -x /usr/lib/jvm/java-17-openjdk/bin/javac ]]; then
    export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
else
    export JAVA_HOME="$base/jdk"
fi
export ANDROID_HOME="${ANDROID_HOME:-$base/sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
if [[ ! -x "$JAVA_HOME/bin/java" ]]; then
    curl -fL --retry 2 https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse -o "$tmp/jdk.tar.gz"
    mkdir -p "$JAVA_HOME"
    tar -xzf "$tmp/jdk.tar.gz" -C "$JAVA_HOME" --strip-components=1
fi
if [[ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]]; then
    curl -fL --retry 2 https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -o "$tmp/sdk.zip"
    unzip -q "$tmp/sdk.zip" -d "$tmp"
    mkdir -p "$ANDROID_HOME/cmdline-tools"
    mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi
packages=()
[[ -f "$ANDROID_HOME/platforms/android-35/android.jar" ]] || packages+=('platforms;android-35')
[[ -x "$ANDROID_HOME/build-tools/35.0.0/d8" ]] || packages+=('build-tools;35.0.0')
if [[ ${1:-} == --gradle || ${1:-} == --setup-only ]]; then
    [[ -x "$ANDROID_HOME/build-tools/34.0.0/d8" ]] || packages+=('build-tools;34.0.0')
fi
if [[ ${1:-} == --setup-only && ! -x "$ANDROID_HOME/platform-tools/adb" ]]; then
    packages+=('platform-tools')
fi
if (( ${#packages[@]} > 0 )); then
    sdkmanager --sdk_root="$ANDROID_HOME" "${packages[@]}"
fi
if [[ ${1:-} == --setup-only ]]; then exit 0; fi
if [[ ${1:-} != --gradle ]]; then
    if command -v kotlinc >/dev/null; then
        ./scripts/build-offline.sh "$@"
        exit 0
    elif (( $# )); then
        echo "Для выбранной сборки нужен kotlinc." >&2
        exit 1
    fi
fi
./gradlew testDebugUnitTest assembleDebug
echo "$PWD/app/build/outputs/apk/debug/app-debug.apk"
