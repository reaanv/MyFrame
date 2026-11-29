#!/usr/bin/env bash
# Prints the ideas the family saved with "Ask MyFrame" (say "build the ideas" to Claude Code to have them built).
#   bash tools/ideas.sh            (STICK=<ip>:5555 to override the address)
set -uo pipefail
export MSYS_NO_PATHCONV=1
IP="${STICK:-192.168.1.12:5555}"
HERE="$(cd "$(dirname "$0")" && pwd -W)"
adb connect "$IP" >/dev/null 2>&1; adb -s "$IP" root >/dev/null 2>&1; sleep 2; adb connect "$IP" >/dev/null 2>&1
adb -s "$IP" shell cat /data/data/com.myframe.tv/shared_prefs/assistant.xml </dev/null 2>/dev/null | python -I "$HERE/ideas_print.py"
