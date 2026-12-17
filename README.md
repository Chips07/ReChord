<div align="center">
  <img src="docs/screenshots/rechord-banner.svg" alt="ReChord — one open-source music player for Android, Windows, macOS and iOS" width="880" />
  <p>
    <a href="https://github.com/Chips07/ReChord/releases/latest"><img src="https://img.shields.io/github/v/release/Chips07/ReChord?style=flat-square&color=FF5A1A&label=release" alt="Latest release" /></a>
    <a href="https://github.com/Chips07/ReChord/releases"><img src="https://img.shields.io/github/downloads/Chips07/ReChord/total?style=flat-square&color=1C1817" alt="Downloads" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-1C1817?style=flat-square" alt="License GPL-3.0" /></a>
    <img src="https://img.shields.io/badge/platforms-Android%20%C2%B7%20Windows%20%C2%B7%20macOS%20%C2%B7%20iOS-1C1817?style=flat-square" alt="Android, Windows, macOS, iOS" />
  </p>
  <p><b>Stream YouTube Music, play your hi-res library, and take the same player everywhere.</b><br/>
  Free, open source, no ads, no account required.</p>
  <p>
    <a href="#download">Download</a> · <a href="#screenshots">Screenshots</a> · <a href="#features">Features</a> · <a href="#build-from-source">Build</a> · <a href="#support">Support</a> · <a href="#credits">Credits</a>
  </p>
</div>

## Download

Every release is built by GitHub Actions from this repository and ships all four platforms together.

| Platform | Get it | Requirements |
| --- | --- | --- |
| **Android** | [`ReChord-v<version>.apk`](https://github.com/Chips07/ReChord/releases/latest) (or the build for your ABI) | Android 8.0+ |
| **Windows** | [`ReChord-<version>-windows-x64-setup.exe`](https://github.com/Chips07/ReChord/releases/latest) | Windows 10/11 x64 · no admin rights |
| **macOS** | [`ReChord-<version>-macos-arm64.dmg`](https://github.com/Chips07/ReChord/releases/latest) | Apple silicon · signed & notarised |
| **iOS** | [`ReChord-<version>-ios-unsigned.ipa`](https://github.com/Chips07/ReChord/releases/latest) | iOS 17.2+ · sideload with AltStore, SideStore or Sideloadly |

> [!NOTE]
> Android is the most complete app. Windows and macOS share one desktop app, and iOS is an early preview. The Windows installer is not code-signed yet, so SmartScreen may ask before it runs; see the [code signing policy](CODE_SIGNING_POLICY.md).

> [!IMPORTANT]
> **Coming from another ReChord build?** These releases are signed with their own key, so Android refuses to install them over a ReChord from another source. Back up from Settings if you need to, uninstall the old app, then install this one.

### Install

<details>
<summary><b>Android</b></summary>

1. Download `ReChord-v<version>.apk` on your phone. If you know your device's ABI, the smaller `_arm64-v8a`, `_armeabi-v7a` or `_x86_64` build works too.
2. Open the file. If Android asks, allow your browser or file manager to **install unknown apps**.
3. Tap **Install**. Updates install the same way, over the top, and keep your data.

</details>

<details>
<summary><b>Windows</b></summary>

1. Download `ReChord-<version>-windows-x64-setup.exe` and run it.
2. If SmartScreen shows *Windows protected your PC*, click **More info → Run anyway**. The installer is not code-signed yet.
3. Follow the installer. It installs for your user only, so no admin rights are needed, and adds ReChord to the Start menu.

</details>

<details>
<summary><b>macOS</b></summary>

1. Download `ReChord-<version>-macos-arm64.dmg` (Apple silicon: M1 or newer).
2. Open the disk image and drag **ReChord** into **Applications**.
3. Launch it from Applications. The app is signed and notarised, so it opens without warnings.

</details>

<details>
<summary><b>iOS (sideload)</b></summary>

The iOS build is unsigned, so it cannot be installed directly. Sign it with your own Apple ID through a sideloading tool:

1. Install [AltStore](https://altstore.io), [SideStore](https://sidestore.io) or [Sideloadly](https://sideloadly.io) and set it up with your Apple ID.
2. Download `ReChord-<version>-ios-unsigned.ipa` and open it with that tool to install it on your iPhone or iPad.
3. On the device, trust your Apple ID under **Settings → General → VPN & Device Management**, and turn on **Developer Mode** if iOS asks.

With a free Apple ID the app expires after 7 days. Refresh it in the same tool to keep using it.

</details>

To verify a download, compare its SHA-256 hash with `SHA256SUMS.txt` on the release page.

## Screenshots

<table width="100%">
  <tr><th align="center">Android</th><th align="center">iOS</th><th align="center" colspan="2">Windows · macOS</th></tr>
  <tr>
    <td align="center" width="20%"><img src="docs/screenshots/android-now-playing.jpg" alt="ReChord for Android, Now Playing with the Vinyl skin" /></td>
    <td align="center" width="20%"><img src="docs/screenshots/ios-now-playing.jpg" alt="ReChord for iOS, Now Playing" /></td>
    <td align="center" width="30%"><img src="docs/screenshots/windows-now-playing.jpg" alt="ReChord for Windows, Now Playing" /></td>
    <td align="center" width="30%"><img src="docs/screenshots/macos-now-playing.jpg" alt="ReChord for macOS, Now Playing with the queue" /></td>
  </tr>
</table>

<details>
<summary>More screenshots — Home and Settings on every platform</summary>

| | Home | Settings |
| --- | --- | --- |
| **Android** | <img src="docs/screenshots/android-home.jpg" alt="Android Home" width="220" /> | <img src="docs/screenshots/android-settings.jpg" alt="Android Settings" width="220" /> |
| **iOS** | <img src="docs/screenshots/ios-home.jpg" alt="iOS Home" width="220" /> | <img src="docs/screenshots/ios-settings.jpg" alt="iOS Settings" width="220" /> |
| **Windows** | <img src="docs/screenshots/windows-home.jpg" alt="Windows Home" width="380" /> | <img src="docs/screenshots/windows-settings.jpg" alt="Windows Settings" width="380" /> |
| **macOS** | <img src="docs/screenshots/macos-home.jpg" alt="macOS Home" width="380" /> | <img src="docs/screenshots/macos-settings.jpg" alt="macOS Settings" width="380" /> |

</details>

## Features

**Listen**
- YouTube Music's full catalogue, radio and mixes, with or without signing in, plus JioSaavn as a 320 kbps source.
- Synced, word-by-word lyrics with translation and romanization.
- Listen Together: share a code and play the same music in sync.
- Discord status, Last.fm and ListenBrainz scrobbling.

**Sound**
- Bit-perfect output to USB DACs on Android (up to 32-bit / 384 kHz) and exclusive, bit-perfect output on macOS.
- Lossless where the source allows it, a live Fidelity Score, equalizer, ReplayGain, crossfade and Automix.

**Your library**
- Local music from internal storage, SD cards and USB drives: `.cue` splitting, `.m3u8`/`.pls` playlists and tag editing.
- Downloads for offline listening, with quality you choose.

**Look**
- Now Playing skins on Android and iOS: Default, Vinyl and Poster.
- Liquid Glass surfaces, artwork-tinted colours, and layouts for phones, tablets, DAPs and car screens.

## Build from Source

```bash
# Android (Android SDK, NDK 27, JDK 17)
./gradlew :app:assembleDevDebug

# Desktop (JDK 21; cmake, Ninja and a C++ compiler enable Automix)
./gradlew :desktopApp:run
./gradlew :desktopApp:packageExe     # Windows installer
./gradlew :desktopApp:packageDmg     # macOS disk image

# iOS (Xcode, JDK 21)
xcodebuild -project iosApp/iosApp.xcodeproj -target iosApp -sdk iphoneos CODE_SIGNING_ALLOWED=NO build
```

More detail: [DESKTOP.md](DESKTOP.md) · [CONTRIBUTING.md](CONTRIBUTING.md).

## Support

ReChord is free and stays free. If it earns a place on your devices, you can support its development on **[Sawerin](https://sawerin.id/chipsstudio)**.

## Credits

ReChord stands on the work of others, and keeps their credit intact:

- **[BitChord](https://github.com/kushagrasinghx/BitChord)** by [Kushagra Singh](https://github.com/kushagrasinghx) and [contributors](MAINTAINERS.md) — the code foundation: architecture, playback, lyrics, Automix and Listen Together.
- **[ReChord](https://github.com/dabestakoh/ReChord)** by [@dabestakoh](https://github.com/dabestakoh) — the original ReChord fork: hi-res audio, Now Playing skins and DAP/car layouts.
- **[Mochy Music](https://github.com/realidkroo/Mochy-Music)** by [@realidkroo](https://github.com/realidkroo) — design inspiration for the Vinyl and Poster skins.
- **[Auris](https://github.com/OreoMuncher45/Auris)** by [@OreoMuncher45](https://github.com/OreoMuncher45) — inspiration and adapted components for the Fidelity Score, skeleton loading and startup.
- Third-party components and their licenses are listed in [NOTICE](NOTICE).

## License

ReChord is free software under the **[GNU GPL-3.0](LICENSE)**. It is a modified version of BitChord (© Kushagra Singh & contributors), with changes © 2026 [@dabestakoh](https://github.com/dabestakoh), [@Chips07](https://github.com/Chips07) and contributors. You may use, study, share and modify it under the same license, keeping these credits.

ReChord is not affiliated with YouTube, Google, JioSaavn, Apple or any music service, and hosts no media. Provided as is, without warranty.

<div align="center"><sub>Maintained by <a href="https://github.com/Chips07">@Chips07</a></sub></div>
