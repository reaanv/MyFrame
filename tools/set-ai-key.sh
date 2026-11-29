#!/usr/bin/env bash
# Puts the "Ask MyFrame" helper key on the stick, and only there. The key is read from the private .env on the PC
# (NVIDIA_NIM_API_KEY), copied to the app's inbox, taken into the app's private storage on the next start, and the
# inbox copy is deleted by the app. The key is never printed, committed, built into the APK or put on the site.
#   bash tools/set-ai-key.sh            (STICK=<ip>:5555 to override the address)
set -uo pipefail
export MSYS_NO_PATHCONV=1
IP="${STICK:-192.168.68.104:5555}"
ENV_FILE="C:/Users/reaan/OneDrive/Desktop/SAMSUNG - THE FRAME/.env"
INBOX=/sdcard/Android/data/com.myframe.tv/files/inbox
PREFS=/data/data/com.myframe.tv/shared_prefs/assistant.xml

KEY="$(grep -m1 '^NVIDIA_NIM_API_KEY=' "$ENV_FILE" | cut -d= -f2- | tr -d '\r\n ')"
[ -n "$KEY" ] || { echo "No NVIDIA_NIM_API_KEY in .env"; exit 1; }
adb connect "$IP" >/dev/null 2>&1
adb -s "$IP" get-state >/dev/null 2>&1 || { echo "Stick not reachable at $IP"; exit 1; }

TMP="$(cygpath -m "${TEMP:-/tmp}")/myframe-ai-key.$$"; trap 'rm -f "$TMP"' EXIT
printf '%s' "$KEY" > "$TMP"
adb -s "$IP" shell mkdir -p "$INBOX" </dev/null
adb -s "$IP" push "$TMP" "$INBOX/ai-key.txt" >/dev/null || { echo "Could not copy the key to the box"; exit 1; }
adb -s "$IP" shell 'am force-stop com.myframe.tv; am start -n com.myframe.tv/.MainActivity' </dev/null >/dev/null 2>&1
for i in $(seq 1 15); do
  sleep 2
  left=$(adb -s "$IP" shell "ls $INBOX/ai-key.txt 2>/dev/null" </dev/null | tr -d '\r')
  [ -z "$left" ] && break
done
[ -z "$left" ] || { echo "The app did not take the key (inbox file still there)"; exit 1; }
adb -s "$IP" root >/dev/null 2>&1; sleep 2; adb connect "$IP" >/dev/null 2>&1
if adb -s "$IP" shell "grep -q nimKey $PREFS" </dev/null; then echo "Helper key stored on the stick (not printed)."; else echo "Key file was consumed but no key is stored"; exit 1; fi
