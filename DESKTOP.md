# ReChord Desktop

ReChord's desktop app is a Compose Multiplatform application on the JVM (`desktopApp/` with its UI in
`desktopUi/`), restored from upstream BitChord, which removed its own desktop app in `e4dd63d8`.
Every release ships a Windows installer (`ReChord-<version>-windows-x64-setup.exe`) and a signed,
notarised macOS disk image for Apple silicon, built by GitHub Actions. Linux still compiles from the
same module but is not packaged or tested yet.

It is not the phone app: the audio pipeline is the desktop's own (FFmpeg decode, Java Sound or CoreAudio output),
and `desktopUi` is a frozen copy of the old shared UI rather than today's `sharedUi`. ReChord's
Now Playing skins and Direct USB are phone-only for now.

## Run it

Needs a Java 21 JDK and `cmake` (for the Automix analyser and the macOS media-controls library). No
Android SDK is needed: without one, Gradle builds only the desktop and shared modules.

```bash
brew install openjdk@21 cmake
export JAVA_HOME="$(brew --prefix openjdk@21)/libexec/openjdk.jdk/Contents/Home"
./gradlew :desktopApp:run
```

The repository path must not contain a colon (`:`): Java reads it as a classpath separator and the
Gradle wrapper fails with `ClassNotFoundException: org.gradle.wrapper.GradleWrapperMain`.

## macOS integration

- **Now Playing and media keys:** `desktopApp/native/macmedia/mac_media_jni.m` publishes the track to
  `MPNowPlayingInfoCenter` (Control Center, the menu bar) and takes play, pause, next, previous and
  seek from `MPRemoteCommandCenter` (F7/F8/F9, headphones). It implements the same natives as the
  Windows SMTC library, so `DesktopWindowsMedia` drives both. If the library fails to load, the app
  runs without them and logs `System media controls unavailable`.
- **Audio output:** Java Sound in shared mode by default (16-bit or 32-bit float). Settings →
  Output precision adds **Bit-perfect** and **Exclusive** on macOS: `desktopApp/native/macaudio/mac_audio_jni.m`
  (`DesktopMacAudio`) puts the device at each track's own sample rate, sets the physical format
  that holds the source (`DesktopMacAudio.chooseFormat`), and with Exclusive holds the device in hog
  mode, released after a minute of pause. Samples are written as float32, which carries sources up to
  24 bits exactly; at 100 % volume nothing touches them. Any failure (rate not offered, device held by
  another app, device unplugged) falls back to Java Sound. Tracks at the same rate are gapless; a rate
  change drains the old track, retunes, and plays a 0.5 s lead-in on external DACs.
  The Audio pipeline dialog shows a Fidelity Score on Android's rules (shared `Fidelity`, with iOS): Bit-Perfect
  only on an exclusive external device; the built-in speakers top out at Original Quality.
  Not exact yet: mono and multichannel files (downmixed to stereo), 32-bit integer sources, crossfades
  (same-rate only in bit-perfect mode), and the app volume below 100 %.

## Build the app

```bash
./gradlew :desktopApp:createDistributable   # desktopApp/build/compose/binaries/main/app/ReChord.app
./gradlew :desktopApp:packageDmg            # desktopApp/build/compose/binaries/main/dmg/ReChord-<version>.dmg
```

The bundle is `com.music.rechord`, versioned from `bitchordVersionName` in the root
`build.gradle.kts`, for Apple silicon only (no Intel build yet).

### Signing and notarisation

Without a certificate the app is ad-hoc signed, and Gatekeeper refuses a downloaded copy. To sign
with a Developer ID and have Apple notarise it:

1. Have a **Developer ID Application** certificate in the login Keychain
   (`security find-identity -v -p codesigning` lists it).
2. Once, store notarisation credentials as a Keychain profile. It asks for an app-specific password
   (account.apple.com → Sign-In and Security → App-Specific Passwords), so the password never lands
   in a file:

   ```bash
   xcrun notarytool store-credentials "ReChord-notary" --apple-id <Apple ID email> --team-id <Team ID>
   ```

3. In `local.properties` (git-ignored), or as environment variables:

   ```properties
   MAC_SIGN_IDENTITY=<certificate name without "Developer ID Application: ">
   MAC_NOTARY_PROFILE=ReChord-notary
   # Only if signing reports several matching certificates (an absolute path):
   MAC_SIGN_KEYCHAIN=/Users/<you>/Library/Keychains/login.keychain-db
   ```

4. Build, notarise and staple the disk image:

   ```bash
   ./gradlew :desktopApp:notarizeMacDmg
   ```

With `MAC_SIGN_IDENTITY` set, `createDistributable` and `packageDmg` sign the app, the bundled
runtime and every native library inside the jars with the hardened runtime and Compose's JVM
entitlements (JIT, unsigned executable memory, library validation off). `notarizeMacDmg` submits the
image, fails with the `notarytool log` command if Apple does not accept it, and staples the ticket so
the image opens offline too. Check a result with:

```bash
spctl -a -vvv -t install desktopApp/build/compose/binaries/main/dmg/ReChord-*.dmg
```

### Release builds (CI)

`.github/workflows/desktop-macos-release.yml` builds the signed, notarised and stapled image on
`macos-latest` (Apple silicon), checks that Gatekeeper reports `Notarized Developer ID`, and attaches it
to the release as `ReChord-<version>-macos-arm64.dmg`, the name the in-app update check looks for. It
runs when a release is published by hand, and `android.yml` starts it after it creates a release (a
release made with the workflow token does not fire the `release` event). Repositories without the
secrets below skip it. To build one by hand (no tag: build and notarise only, the image is kept as a
run artifact):

```bash
gh workflow run desktop-macos-release.yml -f tag=v1.21.1
```

The job imports the certificate into a temporary keychain, stores the API key there as the
`notarytool` profile `notarizeMacDmg` uses, and deletes the keychain at the end. Repository secrets
(Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `MAC_CERT_P12_BASE64` | Keychain Access → My Certificates → the Developer ID Application certificate with its key → Export as `.p12` with a password; then `base64 -i <file>.p12 \| pbcopy`. Delete the `.p12` afterwards. |
| `MAC_CERT_P12_PASSWORD` | The export password. |
| `MAC_SIGN_IDENTITY` | As in `local.properties`. |
| `MAC_NOTARY_API_KEY` | App Store Connect → Users and Access → Integrations → App Store Connect API → Team Keys → new key (Developer role); the whole text of the downloaded `AuthKey_<id>.p8`. |
| `MAC_NOTARY_API_KEY_ID` | That key's Key ID. |
| `MAC_NOTARY_API_ISSUER` | The Issuer ID above the key list. |

`LASTFM_API_KEY`, `LASTFM_SECRET` and `LISTEN_TOGETHER_SERVER` are passed through when set.
`DesktopUpdateChecker` reads the releases of `Chips07/ReChord`, so an image attached to a release
elsewhere is not offered in the app.

## Upstream syncs

Upstream no longer builds this app. After every sync, the `Desktop · macOS` job in
`.github/workflows/check.yml` must pass; fix the desktop against the synced `:shared` there. See
[UPSTREAM-SYNC-POLICY.md](docs/UPSTREAM-SYNC-POLICY.md).
