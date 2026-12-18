#!/usr/bin/env python3
"""Verify the assembled APK, including its identity, contents and bundled sounds."""

import os
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from array import array
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "app/src/main"
DEFAULT_APK = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
DATA_HOME = Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local/share"))
SDK = Path(os.environ.get("ANDROID_HOME", DATA_HOME / "risemath/sdk"))
TOOLS = SDK / "build-tools/35.0.0"
ANDROID = "{http://schemas.android.com/apk/res/android}"

PERMISSIONS = {
    "SCHEDULE_EXACT_ALARM",
    "USE_EXACT_ALARM",
    "POST_NOTIFICATIONS",
    "USE_FULL_SCREEN_INTENT",
    "FOREGROUND_SERVICE",
    "FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "RECEIVE_BOOT_COMPLETED",
    "WAKE_LOCK",
    "VIBRATE",
}
BROADCASTS = {
    "android.intent.action.LOCKED_BOOT_COMPLETED",
    "android.intent.action.BOOT_COMPLETED",
    "android.intent.action.MY_PACKAGE_REPLACED",
    "android.intent.action.TIMEZONE_CHANGED",
    "android.intent.action.TIME_SET",
    "android.appwidget.action.APPWIDGET_UPDATE",
}

# The standalone R8 build preserves these class names.
APP_CLASSES = {
    "": ("MainActivity", "RingService", "Restore", "AlarmWidget", "Transfer"),
    "audio/": ("Playback", "TrackImport", "SoundProbe"),
    "data/": ("TrackFiles", "PortableAlarms"),
    "domain/": ("Book", "Session", "Alarm", "WakeCheck", "Task", "RingEntry", "Journal"),
    "ui/": ("Music", "Challenge", "TimeWheel", "Skin", "AlarmList"),
}


def check(condition, message):
    if not condition:
        raise ValueError(message)


def signer(apk):
    output = subprocess.check_output(
        [TOOLS / "apksigner", "verify", "--min-sdk-version", "27", "--print-certs", apk],
        text=True,
    )
    digests = re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", output)
    check(len(digests) == 1, f"Could not identify signer of {apk}")
    return digests[0]


def check_manifest(apk):
    analyzer = SDK / "cmdline-tools/latest/bin/apkanalyzer"
    manifest = ET.fromstring(subprocess.check_output([analyzer, "manifest", "print", apk]))
    sdk = manifest.find("uses-sdk")
    app = manifest.find("application")
    check(app is not None and sdk is not None, "Incomplete Android manifest")

    gradle = (ROOT / "app/build.gradle").read_text(encoding="utf-8")
    for tag, name in (
        (manifest, "versionCode"),
        (manifest, "versionName"),
        (sdk, "minSdkVersion"),
        (sdk, "targetSdkVersion"),
    ):
        key = name.replace("SdkVersion", "Sdk")
        setting = re.search(rf"""(?m)^\s*{key}\s+["']?([0-9.]+)""", gradle)
        check(setting and setting[1] == tag.get(ANDROID + name), f"{key} differs from app/build.gradle")

    check(manifest.get("package") == "dev.risemath", "Unexpected package")
    check(manifest.find("instrumentation") is None, "Instrumentation in regular APK")
    if os.environ.get("VARIANT") == "release":
        check(app.get(ANDROID + "debuggable") != "true", "Unexpected debug mode")
    check(app.get(ANDROID + "directBootAware") == "true", "Direct boot unavailable")
    check(app.get(ANDROID + "allowBackup") == "false", "Backup should be disabled")
    for entry in app:
        if entry.tag in ("service", "provider", "receiver"):
            check(entry.get(ANDROID + "exported") == "false", "Unexpected exported component")

    permissions = {tag.get(ANDROID + "name") for tag in manifest if tag.tag.startswith("uses-permission")}
    check(permissions == {"android.permission." + p for p in PERMISSIONS}, f"Unexpected permissions {permissions}")

    actions = {tag.get(ANDROID + "name") for tag in app.findall("receiver/intent-filter/action")}
    check(BROADCASTS <= actions, f"Missing broadcasts {BROADCASTS - actions}")
    return manifest.get(ANDROID + "versionName")


def check_code(archive):
    dex = b"".join(archive.read(name) for name in archive.namelist() if re.fullmatch(r"classes\d*\.dex", name))
    for package, names in APP_CLASSES.items():
        for name in names:
            descriptor = f"Ldev/risemath/{package}{name};".encode()
            check(descriptor in dex, f"Missing code for {package}{name}")

    # Include future test files without keeping a second list of their names.
    for source_set in ("test", "deviceCheck"):
        for source in (ROOT / "app/src" / source_set / "java").rglob("*.kt"):
            relative = source.relative_to(ROOT / "app/src" / source_set / "java").with_suffix("")
            for suffix in ("", "Kt"):
                descriptor = f"L{relative.as_posix()}{suffix};".encode()
                check(descriptor not in dex, f"Test code bundled in app from {source.name}")


def decode_alarm(path, data):
    command = [
        "ffmpeg", "-v", "error", "-nostdin", "-xerror", "-i", "pipe:0",
        "-ar", "32000", "-ac", "1", "-f", "f32le", "pipe:1",
    ]
    samples = array("f", subprocess.check_output(command, input=data))
    if sys.byteorder != "little":
        samples.byteswap()

    check(len(samples) >= 64_000, f"Track shorter than two seconds: {path}")
    check(all(-1.0 < n < 1.0 for n in samples), f"Invalid or clipped audio: {path}")
    # Average power over the first 100 ms at 32 kHz.
    check(sum(v * v for v in samples[:3200]) / 3200 > 0.0004, f"Silent intro: {path}")
    check(abs(samples[-1] - samples[0]) < 0.04, f"Discontinuity at loop boundary: {path}")


def check_sounds(archive):
    raw = sorted((SRC / "res/raw").glob("*"))
    tones = (SRC / "java/dev/risemath/audio/Tones.kt").read_text(encoding="utf-8")
    expected = set(re.findall(r"R\.raw\.(\w+)", tones))
    check(expected == {song.stem for song in raw} and "chime" in expected, "Sound resource mismatch")

    ffmpeg = shutil.which("ffmpeg")
    for song in raw:
        path = "res/raw/" + song.name
        check(archive.getinfo(path).compress_type == ZIP_STORED, f"Compressed track {path}")
        data = archive.read(path)
        check(data == song.read_bytes(), f"Corrupted track {path}")
        if ffmpeg:
            decode_alarm(path, data)

    if ffmpeg:
        print(f"OK — decoded {len(raw)} bundled tracks, levels, onset and loop boundaries")
    else:
        print("FFmpeg unavailable, skipping optional audio decoding checks")


def main():
    args = list(map(Path, sys.argv[1:]))
    apk = args[0] if args else DEFAULT_APK
    key = signer(apk)
    for earlier in args[1:]:
        check(signer(earlier) == key, f"Different signing key for {earlier}")
    subprocess.run([TOOLS / "zipalign", "-c", "-P", "16", "4", apk], check=True)

    version = check_manifest(apk)
    with ZipFile(apk) as archive:
        check(archive.testzip() is None, "Bad archive")
        check(archive.getinfo("resources.arsc").compress_type == ZIP_STORED, "Compressed resource table")
        check_code(archive)
        check_sounds(archive)
    print(f"OK — {apk.name} v{version}, signing, alignment, manifest, permissions, DEX, audio")


if __name__ == "__main__":
    main()
