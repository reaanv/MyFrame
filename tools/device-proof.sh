#!/usr/bin/env bash
# On-device proof for the release APK. Run at home, on the same Wi-Fi as the stick:  bash tools/device-proof.sh
# Installs with -r (never uninstalls), checks migrations, the manifest sync, photo placement for seven shapes,
# a reboot, and writes handoff/device-proof.ok containing the APK's SHA-256 only if everything passed.
set -uo pipefail
export MSYS_NO_PATHCONV=1
REPO="$(cd "$(dirname "$0")/.." && pwd -W)"
TMPD="$(cygpath -m "${TEMP:-/tmp}")"
DESK="C:/Users/reaan/OneDrive/Desktop/SAMSUNG - THE FRAME"
OUT="$DESK/stick-backup/final"
APK="$REPO/app/build/outputs/apk/release/app-release.apk"
# The box gets its address from the router, so it can move. Override with:  STICK=<ip>:5555 bash tools/device-proof.sh
IP="${STICK:-192.168.68.100:5555}"
export ANDROID_SERIAL="$IP"
DB=/data/data/com.myframe.tv/databases/myframe.db
mkdir -p "$OUT"; rm -f "$OUT"/*.png "$DESK/handoff/device-proof.ok"
R="$OUT/proof-report.txt"; : > "$R"
say() { echo "$*" | tee -a "$R"; }
bad() { say "PROOF FAILED: $*"; exit 1; }
q() { adb shell "sqlite3 $DB \"$1\"" </dev/null | tr -d '\r'; }

adb connect $IP | tail -1; adb root >/dev/null 2>&1; sleep 3; adb connect $IP >/dev/null
adb devices | grep -q "$IP.*device" || bad "stick not reachable at $IP (are you on the home Wi-Fi?)"

say "-- install -r"
adb install -r "$APK" 2>&1 | tail -1 | grep -q Success || bad "install -r failed (a signature mismatch means STOP; never uninstall)"
WANT="$(grep -oP 'versionName = "\K[^"]+' "$REPO/app/build.gradle.kts")"
adb shell dumpsys package com.myframe.tv </dev/null | grep -q "versionName=$WANT" || bad "installed version is not $WANT"
adb shell mkdir -p /sdcard/Android/data/com.myframe.tv/files/inbox </dev/null
adb push "$REPO/site/public/art-manifest.json" /sdcard/Android/data/com.myframe.tv/files/inbox/art-manifest.json >/dev/null
adb logcat -c </dev/null; adb shell am force-stop com.myframe.tv </dev/null; adb shell am start -n com.myframe.tv/.MainActivity </dev/null >/dev/null
for i in $(seq 1 24); do sleep 10; [ "$(q "select count(*) from media where kind='ART'")" -ge 40 ] && break; done

say "-- migrations and first sync"
adb shell cat /data/data/com.myframe.tv/shared_prefs/seed.xml </dev/null | tr -d '\r' | grep -E "noFrames14|wipeUnreviewed14|artFullScreen14" | grep -q true || bad "migrations not recorded"
ART=$(q "select count(*) from media where kind='ART'"); say "art on stick: $ART"
[ "${ART:-0}" -ge 40 ] || bad "only $ART paintings after first sync (expected bundled + manifest, >= 40)"
adb exec-out screencap -p > "$OUT/home.png"
adb logcat -d </dev/null | tr -d '\r' | grep -E "FATAL EXCEPTION|ANR in com.myframe" && bad "crash in logcat"

say "-- photo placement, seven shapes (test photos are removed afterwards)"
python - <<'EOF'
from PIL import Image, ImageDraw
import os
d = os.path.join(os.environ["TEMP"], "myframe-testphotos"); os.makedirs(d, exist_ok=True)
for n, (w, h) in {"4x3": (1600, 1200), "3x2": (1800, 1200), "16x9": (1920, 1080), "5x4": (1500, 1200), "1x1": (1200, 1200), "3x4": (1200, 1600), "9x16": (1080, 1920)}.items():
    im = Image.new("RGB", (w, h)); px = im.load()
    for y in range(h):
        for x in range(w): px[x, y] = (int(60 + 150 * x / w), int(80 + 120 * y / h), int(200 - 120 * x / w))
    dr = ImageDraw.Draw(im); dr.rectangle([0, 0, w - 1, h - 1], outline=(255, 0, 255), width=14); dr.text((w * .08, h * .08), n, fill=(255, 255, 255))
    im.save(os.path.join(d, f"zz-proof-{n}.jpg"), quality=88)
EOF
adb shell mkdir -p /sdcard/Android/data/com.myframe.tv/files/inbox </dev/null
for f in "$TMPD"/myframe-testphotos/zz-proof-*.jpg; do adb push "$f" /sdcard/Android/data/com.myframe.tv/files/inbox/ >/dev/null; done
adb shell am force-stop com.myframe.tv </dev/null; adb shell am start -n com.myframe.tv/.MainActivity </dev/null >/dev/null; sleep 20
[ "$(q "select count(*) from media where fileName like 'zz-proof-%'")" = "7" ] || bad "test photos not imported"
adb shell input keyevent KEYCODE_HOME </dev/null; sleep 2
# Home remembers the last focused tile, so first move to the top-left tile (Art Mode), then one right to Photos.
for i in 1 2; do adb shell input keyevent KEYCODE_DPAD_UP </dev/null; sleep 0.5; done
for i in 1 2 3 4 5; do adb shell input keyevent KEYCODE_DPAD_LEFT </dev/null; sleep 0.5; done
adb shell input keyevent KEYCODE_DPAD_RIGHT </dev/null; sleep 1; adb shell input keyevent KEYCODE_DPAD_CENTER </dev/null; sleep 4
adb shell input keyevent KEYCODE_DPAD_CENTER </dev/null; sleep 8   # Start slideshow
for i in $(seq 1 9); do adb exec-out screencap -p > "$OUT/photo-$i.png"; adb shell input keyevent KEYCODE_DPAD_RIGHT </dev/null; sleep 3.5; done
python - <<'EOF' || bad "photo slideshow not proven: test slides missing, or a flat white/grey edge band"
from PIL import Image, ImageStat
import glob, sys, os
D = "C:/Users/reaan/OneDrive/Desktop/SAMSUNG - THE FRAME/stick-backup/final/"
bad = []
shown = 0
for p in sorted(glob.glob(D + "photo-*.png")):
    im = Image.open(p).convert("RGB"); w, h = im.size; b = max(4, int(0.02 * min(w, h)))
    # A frame counts as a test slide only if the test pictures' magenta outline is really on screen (a menu or another
    # app would otherwise pass the edge check by accident). Thumbnails in a grid stay well under this share.
    px = im.resize((640, 360), Image.NEAREST).getdata()
    magenta = sum(1 for r, g, bl in px if r > 90 and bl > 90 and g < 60 and abs(r - bl) < 60) / (640 * 360)
    if magenta > 0.008: shown += 1
    for k, r in {"top": (0, 0, w, b), "bottom": (0, h - b, w, h), "left": (0, 0, b, h), "right": (w - b, 0, w, h)}.items():
        c = im.crop(r); L = ImageStat.Stat(c.convert("L")); rgb = ImageStat.Stat(c)
        if L.stddev[0] < 4 and L.mean[0] >= 90 and max(rgb.mean) - min(rgb.mean) < 25: bad.append((os.path.basename(p), k))
print("test slides seen:", shown, "of 9 frames (need 6)")
print("edge check:", bad or "no flat white/grey band in 9 frames")
sys.exit(1 if bad or shown < 6 else 0)
EOF
say "photo frames saved to $OUT (open photo-*.png and look at them)"

say "-- remove test photos"
adb shell am force-stop com.myframe.tv </dev/null
for u in $(q "select uri from media where fileName like 'zz-proof-%'"); do adb shell "rm -f '$u'" </dev/null; done
q "delete from media where fileName like 'zz-proof-%'" >/dev/null
adb shell "rm -f /sdcard/Android/data/com.myframe.tv/files/inbox/zz-proof-*.jpg /sdcard/Android/data/com.myframe.tv/files/inbox/art-manifest.json" </dev/null

say "-- reboot test"
adb reboot </dev/null; sleep 70
for i in 1 2 3 4 5 6 7 8; do adb connect $IP >/dev/null 2>&1; adb shell getprop sys.boot_completed </dev/null 2>/dev/null | tr -d '\r' | grep -q 1 && break; sleep 15; done
adb root >/dev/null 2>&1; sleep 4; adb connect $IP >/dev/null
sleep 20; adb exec-out screencap -p > "$OUT/after-reboot.png"
adb shell dumpsys window </dev/null | grep mCurrentFocus | tr -d '\r' | tee -a "$R" | grep -q "com.myframe.tv" || bad "MyFrame is not the Home screen after reboot"
adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME </dev/null | tr -d '\r' | tail -1 | grep -q "com.myframe.tv" || bad "Home does not resolve to MyFrame"

# Records the app source that was proven (a rebuild changes the APK hash only because it embeds the commit id).
{ echo "app-tree $(git -C "$REPO" rev-parse HEAD:app)"; echo "apk $(sha256sum "$APK" | cut -d' ' -f1)"; } > "$DESK/handoff/device-proof.ok"
say "DEVICE PROOF PASSED for $(cat "$DESK/handoff/device-proof.ok")"
