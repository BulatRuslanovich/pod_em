#!/usr/bin/env python3
"""Check the signed file itself, including bundled music and the permission list."""
from array import array
import os
import re
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED

root = Path(__file__).resolve().parents[1]
src = root / 'app/src/main'
sdk = Path(os.environ.get('ANDROID_HOME', Path(os.environ.get('XDG_DATA_HOME', Path.home() / '.local/share')) / 'risemath/sdk'))
tools = sdk / 'build-tools/35.0.0'
args = list(map(Path, sys.argv[1:]))
apk = args[0] if args else root / 'app/build/outputs/apk/debug/app-debug.apk'
a = '{http://schemas.android.com/apk/res/android}'


def verify(file):
    proc = subprocess.check_output([tools / 'apksigner', 'verify', '--min-sdk-version', '27',
                                    '--print-certs', file], text=True)
    digests = re.findall(r'certificate SHA-256 digest: ([0-9a-f]{64})', proc)
    if len(digests) != 1:
        raise ValueError(f'Could not identify signer of {file}')
    return digests[0]


def check(condition, message):
    if not condition:
        raise ValueError(message)


def decode_alarm(path, data):
    samples = array('f', subprocess.check_output(
        ['ffmpeg', '-v', 'error', '-nostdin', '-xerror', '-i', 'pipe:0',
         '-ar', '32000', '-ac', '1', '-f', 'f32le', 'pipe:1'], input=data))
    if sys.byteorder != 'little':
        samples.byteswap()
    check(len(samples) >= 64000, 'Track shorter than two seconds: ' + path)
    check(all(-1.0 < n < 1.0 for n in samples), 'Invalid or clipped audio: ' + path)
    check(sum(v * v for v in samples[:3200]) / 3200 > 0.0004, 'Silent intro: ' + path)
    check(abs(samples[-1] - samples[0]) < 0.04, 'Discontinuity at loop boundary: ' + path)


signer = verify(apk)
for earlier in args[1:]:
    check(verify(earlier) == signer, f'Different signing key for {earlier}')
subprocess.run([tools / 'zipalign', '-c', '-P', '16', '4', apk], check=True)

manifest = ET.fromstring(subprocess.check_output([sdk / 'cmdline-tools/latest/bin/apkanalyzer',
                                                'manifest', 'print', apk]))
gradle = (root / 'app/build.gradle').read_text(encoding='utf-8')
for tag, name in [(manifest, 'versionCode'), (manifest, 'versionName'),
                  (manifest.find('uses-sdk'), 'minSdkVersion'), (manifest.find('uses-sdk'), 'targetSdkVersion')]:
    key = name.replace('SdkVersion', 'Sdk')
    setting = re.search(r'(?m)^\s*' + key + r"""\s+["']?([0-9.]+)""", gradle)
    check(setting and setting[1] == tag.get(a + name), f'{key} differs from app/build.gradle')
check(manifest.get('package') == 'dev.risemath', 'Unexpected package')
check(manifest.find('instrumentation') is None, 'Instrumentation in regular APK')
app = manifest.find('application')
if os.environ.get('VARIANT') == 'release':
    check(app.get(a + 'debuggable') != 'true', 'Unexpected debug mode')
check(app.get(a + 'directBootAware') == 'true', 'Direct boot unavailable')
check(app.get(a + 'allowBackup') == 'false', 'Backup should be disabled')
for entry in app:
    if entry.tag in ('service', 'provider', 'receiver'):
        check(entry.get(a + 'exported') == 'false', 'Unexpected exported component')
perms = {p.get(a + 'name') for p in manifest if p.tag.startswith('uses-permission')}
allowed = {'SCHEDULE_EXACT_ALARM', 'USE_EXACT_ALARM', 'POST_NOTIFICATIONS', 'USE_FULL_SCREEN_INTENT',
           'FOREGROUND_SERVICE', 'FOREGROUND_SERVICE_MEDIA_PLAYBACK', 'RECEIVE_BOOT_COMPLETED',
           'WAKE_LOCK', 'VIBRATE'}
check(perms == {'android.permission.' + p for p in allowed}, f'Unexpected permission list {perms}')
actions = {e.get(a + 'name') for e in app.findall('receiver/intent-filter/action')}
for action in ['android.intent.action.LOCKED_BOOT_COMPLETED', 'android.intent.action.BOOT_COMPLETED',
               'android.intent.action.MY_PACKAGE_REPLACED', 'android.intent.action.TIMEZONE_CHANGED',
               'android.appwidget.action.APPWIDGET_UPDATE']:
    check(action in actions, 'Missing broadcast ' + action)
with ZipFile(apk) as z:
    check(z.testzip() is None, 'Bad archive')
    dex = b''.join(z.read(n) for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n))
    for name in ['MainActivity', 'RingService', 'Restore', 'Book', 'Session', 'Alarm', 'WakeCheck',
                 'Music', 'Task', 'Challenge', 'TimeWheel', 'AlarmWidget', 'Skin',
                 'TrackFiles', 'Playback', 'AlarmList', 'TrackImport', 'RingEntry', 'Journal',
                 'PortableAlarms', 'Transfer', 'SoundProbe']:
        check(('Ldev/risemath/' + name + ';').encode() in dex, 'Missing code for ' + name)
    for test in ('ChecksKt', 'ArchiveChecksKt', 'WaveformChecksKt', 'WakeChecksKt', 'CalendarChecksKt', 'LogicTest', 'DeviceCheck', 'FixtureAudio'):
        check(('Ldev/risemath/' + test + ';').encode() not in dex, 'Tests bundled in app')
    raw = sorted((src / 'res/raw').glob('*'))
    player = (src / 'java/dev/risemath/AlarmPlayer.kt').read_text(encoding='utf-8')
    expected = set(re.findall(r'R\.raw\.(\w+)', player))
    check(expected == {song.stem for song in raw} and 'chime' in expected, 'Sound resource mismatch')
    ffmpeg = shutil.which('ffmpeg')
    for song in raw:
        path = 'res/raw/' + song.name
        check(z.getinfo(path).compress_type == ZIP_STORED, 'Compressed track ' + path)
        data = z.read(path)
        check(data == song.read_bytes(), 'Corrupted track ' + path)
        if ffmpeg:
            decode_alarm(path, data)
    if ffmpeg:
        print(f'OK — decoded {len(raw)} bundled tracks, levels, onset and loop boundaries')
    else:
        print('FFmpeg unavailable, skipping optional audio decoding checks')
    check(z.getinfo('resources.arsc').compress_type == ZIP_STORED, 'Compressed resource table')
print(f'OK — {apk.name} v{manifest.get(a + "versionName")}, signing, alignment, manifest, permissions, DEX, audio')
