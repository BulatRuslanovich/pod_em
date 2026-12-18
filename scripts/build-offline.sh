#!/usr/bin/env bash
# Build the app from a local Kotlin distribution and Android SDK, with no Maven downloads.
set -euo pipefail
cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:-${XDG_DATA_HOME:-$HOME/.local/share}/risemath/sdk}
tools="$sdk/build-tools/35.0.0"
android="$sdk/platforms/android-35/android.jar"
# Build Tools 35 understands Kotlin metadata through 2.0. Use the SDK's matching
# runtime rather than the rolling Arch runtime, which can be several versions newer.
stdlib=$(find "$sdk/cmdline-tools/latest/lib" -name 'kotlin-stdlib-[0-9]*.jar' -print -quit)
options=(-jvm-target 1.8 -language-version 2.0 -Xsuppress-version-warnings -no-stdlib)
[[ -f "$stdlib" && -f "$android" && -x "$tools/aapt2" ]] || {
    echo 'Нужны kotlinc, Android SDK 35 и Build Tools 35.0.0.' >&2
    exit 1
}
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
variant=debug
link_options=(--debug-mode)
extra_sources=()
if [[ ${1:-} == --release ]]; then
    variant=release
    link_options=()
    shift
elif [[ ${1:-} == --device-check ]]; then
    variant=device-check
    extra_sources=(app/src/deviceCheck/java)
    link_options=(--debug-mode --custom-package dev.risemath)
    shift
fi
if (( $# )) && [[ $1 != --check || $variant == device-check ]]; then
    echo "Использование: ./build-apk.sh [--release] [--check [старый.apk ...]] или ./build-apk.sh --device-check" >&2
    exit 2
fi
out=app/build/outputs/apk/$variant
mkdir -p "$dir"/{r,classes,dex} "$out"
src=app/src/main
# Keep the command-line build and the Android Studio variant on the same version.
version_code=$(awk '$1 == "versionCode" {print $2}' app/build.gradle)
version_name=$(awk '$1 == "versionName" {gsub(/"/,"",$2); print $2}' app/build.gradle)
min_api=$(awk '$1 == "minSdk" {print $2}' app/build.gradle)
target_api=$(awk '$1 == "targetSdk" {print $2}' app/build.gradle)
[[ -n "$version_code" && -n "$version_name" && -n "$min_api" && -n "$target_api" ]]
if [[ "$variant" == device-check ]]; then
    cp app/src/deviceCheck/AndroidManifest.xml "$dir/AndroidManifest.xml"
else
    sed 's|<manifest |<manifest package="dev.risemath" |' "$src/AndroidManifest.xml" > "$dir/AndroidManifest.xml"
fi
"$tools/aapt2" compile --dir "$src/res" -o "$dir/res.zip"
"$tools/aapt2" link -I "$android" --manifest "$dir/AndroidManifest.xml" --min-sdk-version "$min_api" \
    --target-sdk-version "$target_api" --version-code "$version_code" --version-name "$version_name" "${link_options[@]}" \
    --java "$dir/r" -o "$dir/app.apk" "$dir/res.zip"
javac --release 8 -d "$dir/classes" "$dir/r/dev/risemath/R.java"
kotlinc "${options[@]}" "$src/java" "${extra_sources[@]}" -classpath "$android:$dir/classes:$stdlib" -d "$dir/app.jar"
checks=app/src/test/java/dev/risemath
kotlinc "${options[@]}" "$checks"/*Checks.kt -classpath "$dir/app.jar:$stdlib" -d "$dir/checks.jar"
check_inputs=()
if [[ ${1:-} == --check ]] && command -v ffmpeg >/dev/null; then
    mkdir "$dir/pcm"
    for music in "$src"/res/raw/*; do
        ffmpeg -v error -xerror -nostdin -i "$music" -vn -ac 1 -ar 32000 -f s16le "$dir/pcm/${music##*/}.pcm"
    done
    check_inputs+=("$dir/pcm")
fi
java -cp "$dir/checks.jar:$dir/app.jar:$stdlib" dev.risemath.ChecksKt "${check_inputs[@]}"
jar cf "$dir/r.jar" -C "$dir/classes" .
if [[ ${1:-} == --check ]]; then
    # The standalone SDK lint tool can inspect a classic (non-Gradle) layout.
    qa="$dir/lint"
    mkdir -p "$qa/bin/classes"
    cp -R "$src/res" "$qa/res"
    cp -R "$src/java" "$qa/src"
    cp -R "$dir/classes/." "$qa/bin/classes/"
    (cd "$qa/bin/classes" && jar xf "$dir/app.jar")
    sed -e "s|<manifest |<manifest android:versionCode=\"$version_code\" android:versionName=\"$version_name\" |" \
        -e "/<manifest/a\    <uses-sdk android:minSdkVersion=\"$min_api\" android:targetSdkVersion=\"$target_api\"/>" \
        "$dir/AndroidManifest.xml" > "$qa/AndroidManifest.xml"
    echo "target=android-$target_api" > "$qa/project.properties"
    "$sdk/cmdline-tools/latest/bin/lint" --quiet --exitcode --classpath "$qa/bin/classes" \
        --libraries "$stdlib:$android" --text stdout "$qa"
fi
if [[ "$variant" == release ]]; then
    annotations=$(find "$sdk/cmdline-tools/latest/lib" -path '*/org/jetbrains/annotations/*/annotations-*.jar' -print -quit)
    java -cp "$tools/lib/d8.jar" com.android.tools.r8.R8 --release --no-data-resources --no-minification \
        --min-api "$min_api" --lib "$android" --lib "$annotations" --pg-conf app/proguard-rules.pro \
        --output "$dir/dex" "$dir/app.jar" "$dir/r.jar" "$stdlib"
else
    "$tools/d8" --min-api "$min_api" --lib "$android" --output "$dir/dex" "$dir/app.jar" "$dir/r.jar" "$stdlib"
fi
# Append dex without recompressing the resource table in the APK.
python3 - "$dir" <<'PY'
from pathlib import Path
from sys import argv
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED
directory = Path(argv[1])
with ZipFile(directory / 'app.apk', 'a', ZIP_DEFLATED) as apk:
    for dex in sorted((directory / 'dex').glob('classes*.dex')):
        # Match aapt2's fixed ZIP time. Otherwise the compiler's output mtime
        # changes the archive and signing block even when the code is identical.
        info = ZipInfo(dex.name)
        info.external_attr = 0o100644 << 16
        apk.writestr(info, dex.read_bytes(), compress_type=ZIP_DEFLATED)
PY
"$tools/zipalign" -f -P 16 4 "$dir/app.apk" "$dir/aligned.apk"
key="$HOME/.android/debug.keystore"
if [[ ! -f "$key" ]]; then
    (umask 077
     mkdir -p "$HOME/.android"
     keytool -genkeypair -keystore "$key" -alias androiddebugkey -storepass android -keypass android \
         -dname 'CN=Android Debug,O=Android,C=US' -keyalg RSA -keysize 2048 -validity 10000)
fi
"$tools/apksigner" sign --ks "$key" --ks-key-alias androiddebugkey --ks-pass pass:android \
    --key-pass pass:android --out "$dir/signed.apk" "$dir/aligned.apk"
"$tools/apksigner" verify --verbose "$dir/signed.apk"
"$tools/zipalign" -c -P 16 4 "$dir/signed.apk"
if [[ ${1:-} == --check ]]; then
    shift
    VARIANT="$variant" ./scripts/check-apk.py "$dir/signed.apk" "$@"
fi
mv "$dir/signed.apk" "$out/app-$variant.apk"
echo "$PWD/$out/app-$variant.apk"
