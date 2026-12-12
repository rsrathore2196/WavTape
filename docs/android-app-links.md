# WavTape verified track links

The default build continues to share provider links. The repository lists a Telegram homepage and has no configured GitHub Pages site. It does not currently provision an HTTPS host for App Links.

1. Provision a project-controlled HTTPS host and build with `-PwavtapeAppLinkHost=<owned-host>` using its lowercase DNS name. This enables an Android auto-verification filter for `/track/` and uses the same host in newly shared track links.
2. Serve [the Digital Asset Links file](android-app-links-assetlinks.json) at `/.well-known/assetlinks.json` with HTTP 200 and `Content-Type: application/json`, without redirects. The package ID is `com.aistudio.xtremeplayer.vkmz`. The fingerprint was extracted with `apksigner verify --print-certs` from the official `WavTape2.3-universal-release.apk`. Confirm it is the exclusive distribution key for the APK being shipped. Update the file if the authorized release key changes, including when Play App Signing uses a different certificate.
3. Provide browser pages for `/track/youtube/<video-id>` and `/track/jiosaavn/<public-song-token>`. Validate the exact path and identifier. Link to the corresponding public provider page and the official WavTape download. These routes carry no private stream addresses. The JioSaavn browser page can resolve the public token through its own allowed catalogue route if the public slug is needed.
4. On Android 12 or newer, run `adb shell pm verify-app-links --re-verify com.aistudio.xtremeplayer.vkmz` and inspect `adb shell pm get-app-links com.aistudio.xtremeplayer.vkmz`. Verify both installed and browser-only paths using the signed build before distributing branded links.

Google Cast and the audio service do not use the App Links host.
