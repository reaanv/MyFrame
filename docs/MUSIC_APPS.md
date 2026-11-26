# Music apps

MyFrame does not include any music app. Spotify and YouTube Music are other companies' proprietary software,
so MyFrame cannot copy them into its download, and Android does not let one app silently install another.
Install them from the TV's Google Play Store; if one is missing, its MyFrame tile offers to open its Play page.

## Apple Music (the Home-screen music tile, from 1.3.0)

Apple has no Android TV app. MyFrame's **Apple Music** tile opens **AMTV**
([github.com/megarohas/apple-music-android-tv](https://github.com/megarohas/apple-music-android-tv), MIT licence,
package `com.megarohas.amtv`). AMTV is not affiliated with Apple: it puts a remote-friendly interface on Apple's
official web player, so playback, DRM and the account stay with Apple. An Apple Music subscription is required.

AMTV is not in the Play Store. Install its release APK and check the SHA-256 shown on the release page:

```bash
curl -L -o amtv.apk https://github.com/megarohas/apple-music-android-tv/releases/latest/download/amtv.apk
sha256sum amtv.apk        # compare with the release page
adb install -r amtv.apk   # needs Android 10 or newer
```

Then open it once and sign in with your Apple ID. Release 1.0.9 (SHA-256 `fbd7bf3a…d29ccc`) asks only for
internet and network-state permissions and is signed with a generic debug key, so later updates must come from
the same project's releases. Spotify can stay installed; reach it through **All Apps**.

## Open-source option: VLC for Android

[VLC](https://www.videolan.org/vlc/download-android.html) is free software (GPL/LGPL) with a TV interface,
plays local files, network shares and internet-radio streams, and is published by VideoLAN on Google Play
and on its own site. It is a legitimate alternative when you want music without a streaming account.
Use **All Apps** in MyFrame to open it, then Home to return to the pictures.

Notes from a first research pass (not yet verified on a physical stick; check each one yourself):

- It must be allowed to keep playing audio in the background (VLC's audio settings).
- It is not bundled with MyFrame. Install it from Google Play, or from VideoLAN's own download page.
- Unofficial YouTube front-ends (SmartTube, LibreTube and similar) break YouTube's terms of service and depend
  on services that change often. MyFrame neither ships nor recommends them.
- Jellyfin's TV app is good for a media server you host, but it tends to pause audio when you leave it, which
  does not suit music behind art.

Whether any music keeps playing while art is shown has not been tested on real hardware.
