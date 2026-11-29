#!/usr/bin/env bash
# One-command release for MyFrame. Fails closed: the first failed gate stops everything and nothing is pushed.
#
#   bash tools/ship.sh check      gates only (tests, signed build, cert, secret scan, manifest, device proof). Safe to repeat.
#   bash tools/ship.sh deploy     gates, then push, GitHub release, hash round-trip, site deploy, live checks.
#
# Needs once: `gh auth login` (done) and `vercel login` (the CLI is logged out; run it in the terminal with: ! vercel login).
# Device gate: tools/device-proof.sh must have passed for this exact APK (marker file), because the stick is only
# reachable on the home Wi-Fi. Pass SKIP_DEVICE=1 to ship without it; the release notes then say so.
set -euo pipefail
export MSYS_NO_PATHCONV=1
export JAVA_HOME="${JAVA_HOME:-C:/Program Files/Android/Android Studio/jbr}"
# pwd -W gives a C:/ path: with path conversion off, Windows tools cannot open /c/... paths.
REPO="$(cd "$(dirname "$0")/.." && pwd -W)"
DESK="C:/Users/reaan/OneDrive/Desktop/SAMSUNG - THE FRAME"
LOG="$DESK/handoff/ship-last.log"
APK="$REPO/app/build/outputs/apk/release/app-release.apk"
SITE="https://myframe-seven.vercel.app"
MODE="${1:-check}"
cd "$REPO"
: > "$LOG"
say() { echo "$*" | tee -a "$LOG"; }
fail() { say "GATE FAILED: $*"; exit 1; }
trap 'say "GATE FAILED: unexpected error at line $LINENO of ship.sh"' ERR

VERSION=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)
CODE=$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts)
say "== MyFrame $VERSION (code $CODE), mode $MODE =="

# 1. tree and branch
[ "$(git rev-parse --abbrev-ref HEAD)" = "main" ] || fail "not on main"
[ -z "$(git status --porcelain)" ] || { git status --short | tee -a "$LOG"; fail "working tree not clean; commit or remove changes first"; }

# 2. versions agree everywhere the user sees them
grep -q "VERSION = \"$VERSION\"" site/src/lib/site.ts || fail "site/src/lib/site.ts VERSION is not $VERSION"
[ "$VERSION" = "1.4.0" ] || true

# 3. unit tests and signed release build
say "-- tests and release build"
./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx1200m :app:testDebugUnitTest :app:assembleRelease > "$DESK/handoff/ship-gradle.log" 2>&1 || { tail -25 "$DESK/handoff/ship-gradle.log" | tee -a "$LOG"; fail "tests or build failed"; }
TESTS=$(grep -h -o 'tests="[0-9]*" skipped="[0-9]*" failures="[0-9]*" errors="[0-9]*"' app/build/test-results/testDebugUnitTest/*.xml | awk -F'"' '{t+=$2;f+=$6;e+=$8} END {print t" "f" "e}')
set -- $TESTS
[ "$2" = "0" ] && [ "$3" = "0" ] && [ "$1" -ge 78 ] || fail "tests: $1 run, $2 failures, $3 errors"
say "tests green: $1 run"

# 4. signature must match the installed app (earlier SHA-256 began edb026fd)
AS=$(ls -d "$LOCALAPPDATA"/Android/Sdk/build-tools/*/apksigner.bat | tail -1)
CERT=$("$AS" verify --print-certs "$APK" 2>/dev/null | grep -i "certificate SHA-256" | head -1 | sed 's/.*: //')
# The project's release key, as on every earlier release (checked against dist/MyFrame.apk).
case "$CERT" in 0fd3a83dd66744be*) say "cert ok: ${CERT:0:16}...";; *) fail "signing cert is ${CERT:0:16}, not the project's release key (0fd3a83d)";; esac
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
say "apk sha256: $SHA"

# 5. manifest sanity: valid, unique ids, PD/CC0, https, no key parameters, every url answers with an image
say "-- manifest"
python - <<'EOF' | tee -a "$LOG"
import json, re, sys, random, urllib.request
m = json.load(open("site/public/art-manifest.json", encoding="utf-8"))["items"]
assert m, "manifest is empty"
ids = [(i["source"], i["id"]) for i in m]
assert len(ids) == len(set(ids)), "duplicate ids"
bad = [i["id"] for i in m if not i["url"].startswith("https://") or re.search(r"[?&](key|apikey|api_key|wskey|token|secret)=", i["url"], re.I)
       or not re.match(r"(cc0|public domain|pd)", i["licence"], re.I) or i["kind"] not in ("abstract", "pattern", "landscape")]
assert not bad, f"unsafe entries: {bad}"
import time
fails = []
for i in m:
    for attempt in range(4):
        try:
            r = urllib.request.urlopen(urllib.request.Request(i["url"], headers={"User-Agent": "MyFrame/1.4 (Android TV art frame; github.com/reaanv/MyFrame)"}), timeout=40)
            if r.status != 200 or "image" not in r.headers.get("Content-Type", ""): fails.append(i["id"])
            break
        except Exception:
            if attempt == 3: fails.append(i["id"])
            else: time.sleep(15)   # picture servers ask clients to slow down now and then
    time.sleep(1)
assert not fails, f"image urls failing: {fails}"
print(f"manifest ok: {len(m)} items, all urls return images")
EOF

# 6. secret scan: everything that would be published, plus every .env value
say "-- secret scan"
python - <<'EOF' | tee -a "$LOG"
import re, subprocess, sys, zipfile, pathlib
env = pathlib.Path(r"C:/Users/reaan/OneDrive/Desktop/SAMSUNG - THE FRAME/.env")
vals = [l.split("=", 1)[1].strip().strip("'\"") for l in env.read_text(encoding="utf-8").splitlines() if "=" in l and not l.startswith("#")]
vals = [v for v in vals if len(v) >= 6]
props = pathlib.Path("keystore.properties")
if props.exists():
    # Only the passwords are secret; the key alias and keystore file name are ordinary words (the alias is the app's name).
    vals += [l.split("=", 1)[1].strip() for l in props.read_text().splitlines() if l.split("=", 1)[0].strip() in ("storePassword", "keyPassword")]
    vals = [v for v in vals if v]
blobs = {"git diff origin/main": subprocess.run(["git", "diff", "origin/main...HEAD"], capture_output=True).stdout}
blobs["site/public"] = b"".join(p.read_bytes() for p in pathlib.Path("site/public").rglob("*") if p.is_file() and p.suffix in (".json", ".txt", ".html"))
apk = pathlib.Path("app/build/outputs/apk/release/app-release.apk")
blobs["apk"] = b"".join(zipfile.ZipFile(apk).read(n) for n in zipfile.ZipFile(apk).namelist() if not n.endswith((".png", ".webp", ".jpg", ".ttf")))
pat = re.compile(rb"(AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{30,}|gho_[A-Za-z0-9]{30,}|sk-[A-Za-z0-9]{30,}|-----BEGIN [A-Z ]*PRIVATE KEY-----|vcp_[A-Za-z0-9]{20,}|[?&](?:wskey|api_key|apikey)=(?!SECRET[^A-Za-z0-9])[A-Za-z0-9]{6,})")
bad = []
for name, data in blobs.items():
    for v in vals:
        if v.encode() in data: bad.append((name, "an .env/keystore value"))
    if pat.search(data): bad.append((name, "secret-shaped string " + pat.search(data).group(0)[:8].decode("latin1") + "..."))
if bad:
    print("SECRET SCAN FAILED:", bad); sys.exit(1)
print(f"secret scan clean: {len(vals)} secret values checked against diff, site files and apk")
EOF

# 7. device proof for this exact apk
if [ "${SKIP_DEVICE:-0}" != "1" ]; then
  MARK="$DESK/handoff/device-proof.ok"
  [ -f "$MARK" ] && grep -q "app-tree $(git rev-parse HEAD:app)" "$MARK" || fail "no on-device proof for this app source. At home run: bash tools/device-proof.sh   (or SKIP_DEVICE=1 to ship without it)"
  say "device proof present for this app source"
else
  say "WARNING: SKIP_DEVICE=1, release notes will say on-device proof was not run for this build"
fi

# 8. every Codex module must be APPROVE, or have ALL of its findings confirmed FIXED by a later recheck (checked from the files).
#    A module with no verdict at all (bridge error, empty file) is NOT VERIFIED and blocks, unless the owner wrote an explicit line
#    "<module>: <reason>" in handoff/codex-overrides.txt; overrides are printed and published in the release notes.
OV="$DESK/handoff/codex-overrides.txt"; : > "$DESK/handoff/ship-overrides.used"
resolved() {   # $1 = review file: succeeds if it lists findings and every one is FIXED in some recheck file
  python - "$1" "$DESK/handoff" <<'PYEOF'
import re, sys, glob, json
rev = open(sys.argv[1], encoding="utf-8", errors="replace").read()
i = rev.find("```json"); j = rev.find("```", i + 7)
try: ids = [f["id"] for f in json.loads(rev[i + 7:j])]
except Exception: sys.exit(1)
if not ids: sys.exit(1)
fixed = set()
for f in glob.glob(sys.argv[2] + "/codex-recheck*.txt"):
    t = open(f, encoding="utf-8", errors="replace").read()
    fixed |= set(re.findall(r"`(F-[0-9a-f]+)`\*?\*?: `FIXED`", t))
sys.exit(0 if all(x in fixed for x in ids) else 1)
PYEOF
}
for m in updater storage rendering migrations uinav-a uinav-b assistant; do
  f="$DESK/handoff/codex-module-$m.txt"; e="$DESK/handoff/codex-module-$m.exit"
  if { [ -f "$e" ] && grep -q "exit=0" "$e" && grep -aq "APPROVE" "$f" && ! grep -aq "CHANGES_REQUESTED" "$f"; }; then
    say "codex $m: APPROVE"
  elif [ -f "$f" ] && grep -aq "CHANGES_REQUESTED" "$f" && resolved "$f"; then
    say "codex $m: every finding confirmed FIXED by recheck"
  elif [ -f "$OV" ] && grep -q "^$m:" "$OV"; then
    say "codex $m: OVERRIDDEN by owner: $(grep "^$m:" "$OV" | head -1)"; grep "^$m:" "$OV" | head -1 >> "$DESK/handoff/ship-overrides.used"
  else
    fail "Codex module '$m' has no APPROVE and open or missing findings; add '$m: <reason>' to handoff/codex-overrides.txt only if you accept that"
  fi
done

say "ALL GATES PASSED for $VERSION"
[ "$MODE" = "deploy" ] || { say "check mode: nothing pushed"; exit 0; }

# ---- deploy ----
say "-- vercel login check"
vercel whoami > /dev/null 2>&1 || fail "vercel is logged out. Run: ! vercel login   then repeat"

say "-- helper key on the stick (never in the code, APK or site)"
bash "$REPO/tools/set-ai-key.sh" 2>&1 | tee -a "$LOG" || say "WARNING: helper key not placed; everyday voice requests still work, AI answers need it"

say "-- push"
git push origin main 2>&1 | tee -a "$LOG"
git tag -f "v$VERSION" && git push -f origin "v$VERSION" 2>&1 | tee -a "$LOG"

say "-- release"
NOTES="$DESK/handoff/release-notes.md"
{
  cat "$REPO/tools/release-notes-$VERSION.md"
  echo; echo "SHA-256 of MyFrame.apk: \`$SHA\`"
  [ "${SKIP_DEVICE:-0}" = "1" ] && echo "On-device proof for this exact build was not run before release."
  [ -s "$DESK/handoff/ship-overrides.used" ] && { echo; echo "Review overrides accepted by the owner:"; sed 's/^/- /' "$DESK/handoff/ship-overrides.used"; }
} > "$NOTES"
cp "$APK" "$DESK/handoff/MyFrame.apk"
gh release create "v$VERSION" "$DESK/handoff/MyFrame.apk" --title "MyFrame $VERSION" --notes-file "$NOTES" 2>&1 | tee -a "$LOG"
gh release download "v$VERSION" --pattern MyFrame.apk --dir "$DESK/handoff/verify" --clobber
BACK=$(sha256sum "$DESK/handoff/verify/MyFrame.apk" | cut -d' ' -f1)
[ "$BACK" = "$SHA" ] || fail "downloaded release asset hash $BACK differs from $SHA"
say "release asset hash verified: $SHA"

say "-- site deploy"
# The Vercel project's Root Directory is "site", so deploy from the repository root (running inside site/ doubles the path).
mkdir -p .vercel
echo '{"projectId":"prj_My58kySAbxNDvPPqEsfHowFPfpnO","orgId":"team_NAIMXHJHWreWidGklu6brcqS"}' > .vercel/project.json
vercel deploy --prod --yes 2>&1 | tee -a "$LOG"

say "-- live checks"
# The new deployment can take a few minutes to become the live one.
for i in $(seq 1 18); do curl -s "$SITE/" | grep -q "$VERSION" && break; sleep 10; done
curl -s "$SITE/" | grep -q "$VERSION" || fail "live site does not show $VERSION"
[ "$(curl -s -o /dev/null -w '%{http_code}' "$SITE/art-manifest.json")" = "200" ] || fail "live manifest is not 200"
python - <<'EOF' | tee -a "$LOG"
import json, random, urllib.request
m = json.load(urllib.request.urlopen("https://myframe-seven.vercel.app/art-manifest.json", timeout=30))["items"]
pick = random.sample(m, min(20, len(m)))
bad = []
for i in pick:
    try:
        r = urllib.request.urlopen(urllib.request.Request(i["url"], headers={"User-Agent": "MyFrame/1.4"}), timeout=40)
        if r.status != 200: bad.append(i["id"])
    except Exception: bad.append(i["id"])
assert not bad, f"live manifest urls failing: {bad}"
print(f"live manifest ok: {len(m)} items, {len(pick)} sampled urls return 200")
EOF
say "DEPLOYED $VERSION  release: https://github.com/reaanv/MyFrame/releases/tag/v$VERSION  sha256: $SHA"
