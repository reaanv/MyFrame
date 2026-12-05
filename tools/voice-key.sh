#!/usr/bin/env bash
# Makes the remote's voice button open MyFrame's voice pill instead of Google's search screen.
#
# On this box the window manager catches KEYCODE_VOICE_ASSIST before any app sees it and starts
# android.speech.action.WEB_SEARCH. MyFrame now answers that start, but while Google's search screen
# (com.google.android.katniss/.search.SearchActivity) also answers it, Android shows an "Open with" chooser.
# "on" switches off only that one search screen. Google's speech recognizer, which MyFrame uses to hear the
# question, is a separate part of the same app and keeps working. "off" switches the search screen back on.
#
# Usage: tools/voice-key.sh [on|off]      STICK defaults to the box's Tailscale address.
set -euo pipefail
export MSYS_NO_PATHCONV=1
STICK="${STICK:-100.113.28.82:5555}"
SEARCH="com.google.android.katniss/com.google.android.katniss.search.SearchActivity"
adb connect "$STICK" </dev/null >/dev/null 2>&1 || true
case "${1:-on}" in
  on)  adb -s "$STICK" shell pm disable "$SEARCH" </dev/null ;;
  off) adb -s "$STICK" shell pm enable "$SEARCH" </dev/null ;;
  *) echo "usage: $0 [on|off]" >&2; exit 2 ;;
esac
echo "WEB_SEARCH handlers now:"
adb -s "$STICK" shell cmd package query-activities --brief -a android.speech.action.WEB_SEARCH </dev/null | tr -d '\r' | grep -E "/" || true
