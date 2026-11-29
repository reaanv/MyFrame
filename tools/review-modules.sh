#!/usr/bin/env bash
# Runs the Codex module reviews one after another (never in parallel: the PC runs low on memory).
# usage: bash tools/review-modules.sh storage rendering migrations uinav
PY="C:/Users/reaan/Projects/ai-orchestrator/.venv/Scripts/python.exe"
BR="C:/Users/reaan/Projects/ai-orchestrator/scripts/bridge_codex.py"
OUT="C:/Users/reaan/OneDrive/Desktop/SAMSUNG - THE FRAME/handoff"
TAIL=" At most 10 findings: ID, file:line, one-line reason, severity. Reproduce before reporting; say plainly what you could not verify."
focus_for() {
  case "$1" in
    updater) echo "ONLY app/src/main/java/com/myframe/tv/data/ArtUpdater.kt: manifest source, parser, ContentGuard, scheduling, first sync, error classification, throttling, staged download.";;
    storage) echo "ONLY storage paths: data/MediaRepository.kt (MediaImporter.store, retireDownloaded, deleteMedia, storageGate), data/ImageStore.kt (trimBorders, caches), and the 1 GB free-space reserve. Existing art must never be lost on a failed write.";;
    rendering) echo "ONLY rendering and layout: core/FrameGeometry.kt, core/CoverPolicy.kt, core/PicturePolicy.kt, ui/viewer/Viewer.kt, data/FaceFinder.kt. Paintings cover 16:9 with no bars; photos cover too, portraits included, from a little above centre keeping detected faces, and show whole over a blurred backdrop only if faces cannot fit or aspect < 0.5; no frame or mat by default. Also check the uncommitted diff (wrapping playback buttons, removed Picture fit setting, Home count and scrim), MediaRepository.seedArt refreshing sizes of re-cropped bundled rows, and ArtUpdater DOWNLOAD_PAUSE_MS.";;
    migrations) echo "ONLY data and migrations: data/Db.kt (Room DAOs) and MediaRepository.seedDefaults one-time migrations artFullScreen14, noFrames14, wipeUnreviewed14, plus core/Models.kt serialization defaults. Old saved presets must still load; migrations run once and never delete favourites, collection members or bundled art.";;
    assistant) echo "ONLY the Ask MyFrame voice helper: core/Assistant.kt (router, prompt, reply parsing), data/AskClient.kt (key storage, inbox key adoption, NVIDIA call, timeouts, fallbacks), ui/AskScreen.kt (SpeechRecognizer lifecycle, permission, navigation), MainActivity.kt key handling (search/voice keys), tools/set-ai-key.sh. The key must never be logged, shown, committed or bundled; the AI may only choose listed targets; no crash or leak when voice or network is missing.";;
    uinav) echo "ONLY UI and navigation: ui/Browse.kt, ui/Manage.kt, ui/ArtStatus.kt, MainActivity.kt, MyFrameApp.kt (network callback and 30-minute loop). Remote-control focus traps, crashes, lifecycle leaks.";;
  esac
}
for m in "$@"; do
  rm -f "$OUT/codex-module-$m.exit"
  "$PY" "$BR" review --worktree "C:/Projects/MyFrame" --timeout 1800 --focus "$(focus_for "$m")$TAIL" > "$OUT/codex-module-$m.txt" 2>&1
  echo "exit=$?" > "$OUT/codex-module-$m.exit"
done
