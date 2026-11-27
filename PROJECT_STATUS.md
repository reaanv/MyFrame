# MyFrame: project status

Last updated 2026-11-27. "Tested" means observed on the Android TV emulator (API 31, x86, 1080p, 2 GB RAM), in
JVM unit tests, or (from 1.3.0) on the real TV box: an Allwinner H313 box, model H_BOX_TS, Android 10 (API 29),
2 GB RAM, about 10 GB free.

## MyFrame 1.4.0: full-screen art, reviewed art list, no frames

- Paintings are scaled to cover the TV and the overflow is cropped; only pictures needing at most 22% crop play (35% if
  fewer than 40 qualify). No frame or mat anywhere by default (one-time migration `noFrames14`); a frame is an editor option.
- Photos: aspect >= 1.25 covers the screen, keeping detected faces in view (android.media.FaceDetector, 300 ms budget);
  portraits and squares show whole over a blurred copy. Never filtered out.
- Setting "Show painting titles" (default off).
- New art comes only from `art-manifest.json` on the project site (27 reviewed pictures at release: 17 pattern,
  6 landscape, 4 abstract; Smithsonian, Europeana, Wikimedia Commons). The open museum queries were removed. Earlier unreviewed
  downloads are removed once (`wipeUnreviewed14`); favourites and collection members stay. First sync after an update takes up to 150.
- Updater hardening from Codex review: nothing is retired before its replacement is stored; malformed art list is a visible
  failure; throttling deadlines survive an inbox fallback; oversized images are skipped.
- Release flow: `tools/ship.sh check|deploy`, on-device proof `tools/device-proof.sh`, module reviews `tools/review-modules.sh`.
- Not verified at the time of writing: on-device proof of this exact build, agy2 bug testing (quota), Sala Sound playback.

## MyFrame 1.3.0: three museums, visible errors, Apple Music

- New paintings now come from The Met, the Art Institute of Chicago and the Cleveland Museum of Art (all CC0, no
  API key). Up to 30 a day, keeping up to 1000 downloaded; "classic" means a listed painter or finished by 1890.
  On the real box one run added 30 paintings in about 2.5 minutes (163 works in Art Mode afterwards).
- Every update records its result. A failure names the cause (no Wi-Fi, no internet, museums down, storage full,
  everything protected) and shows on Home as a small notice; OK opens a dialog with the fix (Open Wi-Fi settings,
  Manage photos or artwork) and **Retry**. Failures retry by themselves after 30 minutes and as soon as the box
  reconnects. A museum that answers 429/503 is left alone for its Retry-After (at least 30 minutes).
- Retirement fixes (Codex review): favourites and works in any collection, My Selection included, are protected
  inside the DELETE itself; imports, deletions and retirement share one lock so a same-hash upload is never lost;
  under low space, old downloads are retired byte by byte before a new one is fetched.
- The Spotify tile is now **Apple Music**, opening AMTV (`com.megarohas.amtv`, see docs/MUSIC_APPS.md).
- 55 JVM tests pass. Installed and run on the real box; Home key and reboot verified with appliance mode.

## MyFrame 1.2.0: 128 paintings that keep changing

- Bundled art grew from 22 to 128 public-domain works: the 22 curated pieces plus the Met's own highlighted
  paintings (European Paintings and American Wing), dated 1925 or earlier, at most 6 per artist, cubist and abstract
  painters excluded, a reclining nude removed for a family TV. Images are resized to fit 1920x1080 (the app decodes at
  Full HD anyway). APK grew from about 15 MB to about 29 MB. `tools/fetch_art.py` regenerates the set.
- Rotation: the daily updater now adds up to 8 paintings and keeps at most 150 downloaded ones by retiring the oldest
  non-favourites after each successful download, instead of stopping at a cap. Favourites and bundled works stay.
- Emulator: 133 works shown in the gallery, memory about 43 MB through paging, no crash. 47 JVM tests pass (5 new for
  retirement). Rotation was unit-tested, not run end to end against the museum over a real cap.

## MyFrame 1.1.2: missing music apps

- Spotify, YouTube and YT Music tiles check whether the app is installed (rechecked when MyFrame returns to the front).
  A missing app's tile reads "Not installed. Press OK to get it from the Play Store." OK opens a dialog whose
  **Open Play Store** button opens the app's Google Play page (`market://`, then `https://` as a fallback).
  If no store opens, the home screen says to open the Play Store and search for the app.
- MyFrame does not bundle or install these apps: they are other companies' proprietary software, and Android does not
  let one app silently install another. The Play Store handles download, signing and updates.
- Verified on the emulator (release build, library preserved by `install -r`): the Spotify tile shows the message,
  the dialog appears with focus on Cancel, and **Open Play Store** brought Google Play to the front. The emulator's
  Play Store is not signed in, so the Spotify listing itself and an actual install were not shown.
- 1.1.2 checks installed apps with the same Leanback-first lookup used to open them, so a TV-only app is never
  shown as missing. Rechecked on the emulator: YouTube installed, Spotify missing, YT Music via YouTube.
- 42 JVM unit tests pass. Version code 4, same release key.

## Published (2026-11-16)

- Source: <https://github.com/reaanv/MyFrame> (public, branch `main`). The repository holds no keystore,
  no `keystore.properties`, no APK and no personal photos; `.gitignore` excludes them.
- Release: <https://github.com/reaanv/MyFrame/releases/tag/v1.1.0> with the signed `MyFrame.apk` and its SHA-256.
  The public download was fetched back and its SHA-256 matched the local file. Signature verified with `apksigner`
  (APK Signature Scheme v2).
- Site: <https://myframe-seven.vercel.app> (Vercel project `myframe`, root directory `site/`, deploys on every push
  to `main`). Next.js 16 static export with shadcn/ui (Base UI), Motion and Lucide; see `site/`. Checked in a browser at 390 px and 1440 px. It is a download and setup page only: it cannot reach
  a stick on a private network, and it says so.
- CI: `.github/workflows/ci.yml` runs the unit tests and builds a debug APK on push and pull request.
- Local history before publication is kept on the unpublished branch `legacy-local`.

## Blocked: needs the physical stick

No Xiaomi stick was connected (only the emulator), so these remain unverified: exact model and firmware,
install on hardware, Home / boot / undo on hardware, and Spotify or YouTube Music playing while art is shown.
Use `docs/HARDWARE_CHECKLIST.md` when the stick is available.

## MyFrame 1.1.0: Xiaomi 2 GB / 8 GB changes

- Release/debug builds and 42 JVM unit tests pass. Version code 2; original release signing key retained.
- Full-picture cache capped at 24 MB, thumbnail memory at 8 MB. Display decodes use a Full HD pixel budget,
  including cover crops and 4K output. Existing photos are preserved; new optimised imports use a 1920-pixel long edge.
- Imports are serialised and leave 1 GB free for Android/music/update storage, including while receiving bytes.
- Viewer releases current/transition pictures and cached images while another app is in front, then reloads on return.
- Home uses two readable rows, verified at 1080p with the emulator's D-pad.
- YouTube Music fallback opens the installed YouTube TV app; the separate Music launcher is optional.
  This checks launch/navigation, not authenticated playback or simultaneous YouTube Music and art.
- Appliance mode now selects a single adb device, stores undo state per serial, limits disabled packages to known
  launchers/recommendations, checks direct Home launch, verifies handover and rolls back if handover fails.
  Apply, repeat apply, Home → MyFrame and undo verified on emulator. Original Home and disabled-package state restored.
- PowerShell installer syntax checked. It installs an update without deleting an existing photo library.
- Upload smoke collection added for pairing/access control, storage limits, image optimisation, duplicates and logout.
  It caught unread POST bodies corrupting reused HTTP connections. POST responses now close the connection safely.
- Final release installed through `install-stick.ps1` on the emulator, preserving the existing library. The local
  Postman collection passed 12 requests / 21 assertions with zero failures against this release. All 42 JVM tests pass.

## Earlier tested baseline (1.0; historical measurements)

- **Builds.** Debug and release APKs build (AGP 9.5.1, Kotlin 2.4.21, Gradle 9.6.1). 37 JVM unit tests pass.
  The release APK (R8-minified, resources shrunk, signed with the local key) is 15.1 MB; debug is 24.5 MB.
- **Release build, fresh install:** first-run setup, home, Art Mode slideshow, My Photos, phone-upload API
  (pairing, wrong PIN, JPEG/PNG/WebP upload, fake-file rejection, duplicate detection, thumbnails, 500-id guard).
- **Phone upload web page**, driven in a real browser against the debug build: pair, wrong PIN, create album,
  upload four files, select, add to album, delete with confirmation, rename, "Show on TV", log out, duplicate
  and oversize handling. Two rounds of Codex bug review; all thirteen findings fixed and five rechecked as fixed.
- **Memory** (`dumpsys meminfo`, total PSS): release build 50 MB on the home screen and 62 MB in a slideshow.
  The debug build was 133 MB in a slideshow before pictures were decoded at their drawn size.
- **New paintings over Wi-Fi:** five public-domain paintings downloaded from the Met's paged v1.1 search and shown
  in Art Mode. Painter allow-list keeps abstract and cubist work out. Capped at 300 downloads.
- **Evening softening, burn-in shift, black screen at night** (night screen measured: fully black, any key wakes it).
- **Home tiles:** YouTube opens the real app; Spotify and YT Music show a clear message when not installed.
- **Appliance mode** (`tools/appliance.sh`): apply, apply again, undo. Home button opens MyFrame; undo restores the
  stock launcher as the preferred Home app, the three disabled packages and the overlay permission exactly.
- **Screensaver** (MyFrame as the system screensaver) and **open on boot** on the release build. Boot start needs
  `appops write-settings` after the permission grant, or a quick restart loses it.
- **Stability:** five minutes of a 5-second slideshow (about 60 pictures): picture memory flat at 38 to 40 MB, no crash.
- Earlier work: Art Mode, My Photos, Collections, Mixed presets, frame editor, All Apps, focus memory.

## Implemented, not tested

- Standalone Spotify and YouTube Music apps opening/playing (neither is installed on the emulator).
- Settings → Devices → Bluetooth: on the emulator Android refuses the direct pairing screen to third-party apps,
  so the row opens the TV's main Settings instead. May differ on the stick.
- Boot start and screensaver on real hardware; Ken Burns drift; long-run stability (hours).
- Everything on the Xiaomi stick itself, including which packages `appliance.sh list` finds there.

## Device constraints

- No compatible replacement OS or unlock procedure has been verified for the user's exact Xiaomi model. This
  project ships an Android APK, with reversible Home/screensaver configuration; it does not flash firmware.
- Background music depends on the media app, account and device. Spotify should be tested alongside art on real
  hardware; YouTube Music may stop when leaving YouTube. MyFrame cannot force third-party background playback.
- Disabling factory apps does not reclaim their read-only ROM partition. Usable storage is less than the 8 GB label.
- Changing the TV's backlight, switching the TV panel off over HDMI-CEC, or reading room brightness (no sensor).

## Not implemented

- Google Photos import (docs/GOOGLE_PHOTOS_SETUP.md), now-playing overlay for music, weather, extra museums.

## Commands

```bash
export JAVA_HOME="C:/Program Files/Android/Android Studio/jbr" ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
mkdir -p dist && cp app/build/outputs/apk/release/app-release.apk dist/MyFrame.apk   # dist/ is git-ignored
bash tools/tv.sh key right ok back     # drive the emulator remote
bash tools/tv.sh texts                 # visible text + focus
bash tools/appliance.sh list|apply|undo
```

Release signing uses `myframe-release.keystore` and `keystore.properties` in the project root. Both are git-ignored.
Keep a copy of both: an update can only be installed over an existing copy if it is signed with the same key.

Emulator: AVD `MyFrame_TV` (`system-images;android-31;android-tv;x86`); start with
`emulator -avd MyFrame_TV -no-snapshot -gpu swiftshader_indirect -memory 2048`.
