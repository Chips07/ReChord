<div align="center">
  <img src="docs/screenshots/rechord-banner.jpg" alt="ReChord" width="880" />
  <p>
    <a href="https://github.com/Chips07/ReChord/releases"><img src="https://img.shields.io/github/v/release/Chips07/ReChord?style=flat-square&color=8B5CF6" alt="Latest Release" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-F43F5E?style=flat-square" alt="License GPL-3.0" /></a>
    <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-1F2937?style=flat-square" alt="Android 8.0+" />
  </p>
  <p>
    <a href="#highlights">Highlights</a> · <a href="#download">Download</a> · <a href="#credits">Credits</a> · <a href="#license">License</a> · <a href="#build-from-source">Build</a>
  </p>
</div>

> [!IMPORTANT]
> **Built on [BitChord](https://github.com/kushagrasinghx/BitChord).** ReChord is a free, open-source fork of **BitChord** by [**Kushagra Singh (`@kushagrasinghx`)**](https://github.com/kushagrasinghx) and [contributors](MAINTAINERS.md). BitChord is the foundation of everything in ReChord; all core architecture and original credit belong to the upstream creator and contributors. Maintained in 2026 by [@dabestakoh](https://github.com/dabestakoh) with audiophile audio, local Hi-Res tools, Now Playing skins, and DAP/car layouts.

## Screenshots

### Android

<table width="100%">
  <tr><th align="center" width="33%">Default</th><th align="center" width="33%">Vinyl</th><th align="center" width="33%">Poster</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/now-playing-default.jpg" alt="Now Playing Default skin" width="220" /></td>
    <td align="center"><img src="docs/screenshots/now-playing-vinyl.jpg" alt="Now Playing Vinyl skin" width="220" /></td>
    <td align="center"><img src="docs/screenshots/now-playing-poster.jpg" alt="Now Playing Poster skin" width="220" /></td>
  </tr>
</table>

<sub>Vinyl (black) and Poster skin concepts inspired by <a href="https://github.com/realidkroo/Mochy-Music">Mochy Music</a> by <a href="https://github.com/realidkroo">@realidkroo</a>.</sub>

<details>
<summary>More screenshots — Landscape, Home, Vinyl Studio &amp; Audio Pipeline</summary>

<table width="100%">
  <tr><th align="center" width="33%">Landscape Default</th><th align="center" width="33%">Landscape Vinyl</th><th align="center" width="33%">Landscape Poster</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/landscape-default.jpg" alt="Now Playing Default Landscape" width="260" /></td>
    <td align="center"><img src="docs/screenshots/landscape-vinyl.jpg" alt="Now Playing Vinyl Landscape" width="260" /></td>
    <td align="center"><img src="docs/screenshots/landscape-poster.jpg" alt="Now Playing Poster Landscape" width="260" /></td>
  </tr>
  <tr><th align="center">Home</th><th align="center">Queue (Familiar / Discovery)</th><th align="center">Vinyl Studio</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/home.jpg" alt="ReChord Home screen" width="220" /></td>
    <td align="center"><img src="docs/screenshots/queue-autoplay.jpg" alt="Queue with Familiar and Discovery Autoplay" width="220" /></td>
    <td align="center"><img src="docs/screenshots/vinyl-studio.jpg" alt="Vinyl Studio 16 finishes" width="220" /></td>
  </tr>
  <tr><th align="center">Fidelity Score</th><th align="center">USB DAC Pipeline</th><th align="center">Local Music</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/audio-pipeline-fidelity.jpg" alt="Audio Pipeline Fidelity Score" width="220" /></td>
    <td align="center"><img src="docs/screenshots/audio-pipeline-dac.jpg" alt="Audio Pipeline USB DAC Output" width="220" /></td>
    <td align="center"><img src="docs/screenshots/local-music.jpg" alt="Local Music Hi-Res library" width="220" /></td>
  </tr>
</table>

<sub>Audio Fidelity UI &amp; score inspired by <a href="https://github.com/OreoMuncher45/Auris">Auris</a> by <a href="https://github.com/OreoMuncher45">@OreoMuncher45</a>.</sub>

</details>

### Windows

<table width="100%">
  <tr><th align="center" width="33%">Home</th><th align="center" width="33%">Now Playing</th><th align="center" width="33%">Settings</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/windows-home.jpg" alt="ReChord for Windows Home" width="300" /></td>
    <td align="center"><img src="docs/screenshots/windows-now-playing.jpg" alt="ReChord for Windows Now Playing" width="300" /></td>
    <td align="center"><img src="docs/screenshots/windows-settings.jpg" alt="ReChord for Windows Settings" width="300" /></td>
  </tr>
</table>

### macOS

<table width="100%">
  <tr><th align="center" width="33%">Home</th><th align="center" width="33%">Now Playing</th><th align="center" width="33%">Settings</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/macos-home.jpg" alt="ReChord for macOS Home" width="300" /></td>
    <td align="center"><img src="docs/screenshots/macos-now-playing.jpg" alt="ReChord for macOS Now Playing" width="300" /></td>
    <td align="center"><img src="docs/screenshots/macos-settings.jpg" alt="ReChord for macOS Settings" width="300" /></td>
  </tr>
</table>

### iOS

<table width="100%">
  <tr><th align="center" width="33%">Home</th><th align="center" width="33%">Now Playing</th><th align="center" width="33%">Settings</th></tr>
  <tr>
    <td align="center"><img src="docs/screenshots/ios-home.jpg" alt="ReChord for iOS Home" width="220" /></td>
    <td align="center"><img src="docs/screenshots/ios-now-playing.jpg" alt="ReChord for iOS Now Playing" width="220" /></td>
    <td align="center"><img src="docs/screenshots/ios-settings.jpg" alt="ReChord for iOS Settings" width="220" /></td>
  </tr>
</table>

## Highlights

Built on upstream **[BitChord](docs/UPSTREAM-SYNC-POLICY.md)** (YouTube Music, synced lyrics, AutoMix, Listen Together, open add-ons), ReChord adds:

- **Bit-Perfect & USB DAC Audio** — Direct USB (`libusb`) up to 32-bit/384 kHz, DAP hi-res PCM, gapless rate switching, 12-band EQ, ReplayGain, and live Fidelity Score.
- **Now Playing Skins** — **Default**, **Vinyl** (16 finishes + tonearm), and **Poster** (word-by-word lyrics + rim visualizer), plus audio-first music videos.
- **Local Hi-Res & Downloads** — Multi-folder indexing (internal/SD/USB), `.cue` splitting, `.m3u8`/`.pls` playlists, tag editing, and custom download templates.
- **Lyrics & Discovery** — Auto-romanization, unlocked lyrics share cards & videos, per-song offset & Auto-Sync, and Familiar / Discovery Autoplay.
- **Smooth Everywhere** — Adaptive phone, tablet, DAP, and car layouts with fast cold startup and shared shimmer skeletons.
- **Free & Open** — No ads, no paywalls, and local cross-fork backups.

## Download

Get signed APKs from [Releases](https://github.com/Chips07/ReChord/releases).

| Build | Package | Notes |
| --- | --- | --- |
| **Release** (`prodRelease`) | `com.music.rechord` | Signed production builds for daily listening |

Each [release](https://github.com/Chips07/ReChord/releases/latest) also carries the other platforms:

| Platform | File | Notes |
| --- | --- | --- |
| **Windows** (x64) | `ReChord-<version>-windows-x64-setup.exe` | Per-user installer, no admin rights; uninstall from Settings → Apps |
| **macOS** (Apple silicon) | `ReChord-<version>-macos-arm64.dmg` | Developer ID signed and notarised; see [DESKTOP.md](DESKTOP.md) |
| **iOS** | `ReChord-<version>-ios-unsigned.ipa` | Unsigned, for sideloading with AltStore, SideStore or Sideloadly |

Every build is made by GitHub Actions from this repository, where complete **Corresponding Source** is freely available under **GNU GPL-3.0**.

**Code signing policy:** see [CODE_SIGNING_POLICY.md](CODE_SIGNING_POLICY.md). The Windows installer is unsigned for now, so SmartScreen may warn before it runs.

## Build from Source

Requires Android Studio, Android SDK, NDK 27, and JDK 17 ([CONTRIBUTING.md](CONTRIBUTING.md) · [RECHORD-STANDARDS.md](docs/RECHORD-STANDARDS.md)).

```bash
./gradlew :app:assembleDevDebug      # Preview debug build
./gradlew :app:assembleProdRelease   # Signed release build (needs keystore.properties)
```

## Credits

- **[BitChord](https://github.com/kushagrasinghx/BitChord)** by **[Kushagra Singh (`@kushagrasinghx`)](https://github.com/kushagrasinghx)** and [contributors](MAINTAINERS.md) *(GPL-3.0)* — **Code foundation of ReChord** (core architecture, playback, lyrics, AutoMix, Listen Together, and upstream releases).
- **[Mochy Music](https://github.com/realidkroo/Mochy-Music)** by **[@realidkroo](https://github.com/realidkroo)** *(GPL-3.0)* — **Original design inspiration** for the **Vinyl (black)** and **Poster** skin concepts. ReChord keeps full credit intact and stays free with no paywalls.
- **[Auris](https://github.com/OreoMuncher45/Auris)** by **[@OreoMuncher45](https://github.com/OreoMuncher45)** *(GPL-3.0)* — **Behavioral inspiration & adapted components** for the **Audio Fidelity UI & score**, **skeleton loading**, and **startup optimization**.
- **Third-Party Components** — Full third-party copyrights and licenses live in **[NOTICE](NOTICE)**.

## License

Licensed as a whole under **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

- **Derivative Work:** Modified from [BitChord](https://github.com/kushagrasinghx/BitChord) (© BitChord / Kushagra Singh & contributors); ReChord changes © 2026 [@dabestakoh](https://github.com/dabestakoh) & contributors.
- **Copyleft:** Free to use, study, share, and modify under GPL-3.0 while preserving credits, marking changes, and sharing Corresponding Source under GPL-3.0.
- **No Warranty:** Provided **"as is"**, without warranty of any kind.
- **Independence:** Not affiliated with YouTube, Google, Spotify, Apple, Qobuz, or any music service. Hosts no copyrighted media; users are responsible for local laws and service terms.
