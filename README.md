<p>
  <img src="docs/icon.png" width="84" height="84" alt="SingComfy icon">
</p>

# SingComfy: every song, in your key

Too high? Too low? SingComfy is a free, open-source **karaoke player & key changer** for **Android, Windows, and Linux**. Sing from YouTube, music websites, or your own local library—shift pitch (`±12` semitones) and tempo independently, reduce lead vocals, loop sections (A–B), save per-song keys in your Songbook, and tune with a 10-band EQ.

**[⬇ Download for Android (APK)](https://github.com/WinThiha/singcomfy/releases/latest/download/SingComfy.apk)** · **[⬇ Download for Windows & Linux](https://winthiha.github.io/singcomfy/#desktop)** · [Website](https://winthiha.github.io/singcomfy/) · [Privacy policy](https://winthiha.github.io/singcomfy/privacy.html)

<p>
  <img src="docs/screenshots/home.png" width="220" alt="Home screen">
  <img src="docs/screenshots/live.png" width="220" alt="Live FX running">
  <img src="docs/screenshots/panel.png" width="220" alt="Floating control panel">
</p>

## Features
- **Desktop app (Windows 10/11 & Linux):** Electron + React Studio in [`desktop/`](desktop/) powered by **Signalsmith Stretch** WASM AudioWorklet (`±12` semitones, Low-Latency & Max Clarity modes, optional formant preservation, `0.5×–1.5×` tempo), embedded Sing Browser with closed Shadow DOM fullscreen controls, local watched-folder & drag-and-drop media player (including HLS `.m3u8`), 10-band EQ with custom presets, Songbook key memory + JSON export/import, Up Next queue, audio output device routing, and global keyboard shortcuts.
- **Android Sing browser:** Opens `m.youtube.com` and other HTTPS music/karaoke sites with real-time Web Audio DSP — pitch shift (`AudioWorklet` WSOLA with automatic fallback), 160 Hz bass-preserving vocal remover, 10-band EQ, gain limiter, speed control, A–B loop, fullscreen key controls, song bookmarks, and per-video saved key memory. Plays directly on the normal media stream for clean Bluetooth A2DP stereo output with standard volume buttons.
- **Android Library player:** Local audio and video playback backed by ExoPlayer + custom PCM `DspChain` (`±12` semitones, `Male −5` / `Female +5` quick presets, tempo control, vocal remover, EQ, and A–B loop), plus direct HTTPS media links.
- **Android Live FX (`github` flavor only):** System-wide `AudioPlaybackCapture` + optional Accessibility channel & floating bubble to process external apps (official YouTube app, YouTube Music, Chrome…) when sideloaded.
- **Self-update check (`github` flavor only):** Checks GitHub Releases for newer APK versions.

## Build flavors
SingComfy builds from two product flavors:
- **`play` (Google Play–safe):** Includes the Sing Web Audio browser and local Library (`READ_MEDIA_AUDIO` + system file picker for videos). Excludes Live FX (`AccessibilityService` / `MediaProjection` / `RECORD_AUDIO`), broad `READ_MEDIA_VIDEO`, and GitHub self-update checks.
- **`github` (Full sideload edition):** Adds the **Live FX** tab (with `AccessibilityService` audio routing and floating overlay), broad local video library access, and GitHub release update checks.

## Install (`github` APK)
1. Download [`SingComfy.apk`](https://github.com/WinThiha/singcomfy/releases/latest/download/SingComfy.apk) on your Android phone (Android 10+).
2. Open it and allow "install unknown apps" if asked.
3. For **Sing** and **Library**, no special permissions beyond media access are needed — Bluetooth speakers work out of the box.
4. For **Live FX** over external apps: finish the setup card to allow the floating bubble and enable **Accessibility → SingComfy audio output** (never reads your screen; only creates an independent audio channel and captures volume buttons).
   - If the switch is greyed out ("Restricted setting"), open **Settings → Apps → SingComfy → ⋮ → Allow restricted settings** first.

## Build
Requires JDK 17+ and the Android SDK (`compileSdk 36`, `targetSdk 36`).
```
./gradlew assemblePlayDebug assembleGithubDebug     # debug APKs for both flavors
./gradlew assemblePlayRelease assembleGithubRelease # signed release APKs (requires keystore.properties)
./gradlew bundlePlayRelease                         # signed Play Store AAB (requires keystore.properties)
./gradlew assemblePlayRelease -PsignWithDebug       # local debug-signed release APK (-release-debugsigned.apk)
```
Release signing reads `keystore.properties` (git-ignored) with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Release builds fail if `keystore.properties` is missing unless `-PsignWithDebug` is passed for local testing.

### Code map
| Folder / File | What's in it |
|---|---|
| `main/.../dsp/` | `FxState` (global persisted settings), `DspChain` (PCM vocal remover, biquad EQ, limiter), `SongMemoryStore` (per-song saved key + bookmarks) |
| `main/.../assets/` | `web_dsp_worklet.js` (`AudioWorkletProcessor` WSOLA pitch shifter), `web_dsp_bridge.js` (Web Audio DSP graph, A–B loop, SPA telemetry) |
| `main/.../player/` | ExoPlayer setup, `FxAudioProcessor`, background `PlaybackService` |
| `main/.../ui/` | Jetpack Compose screens (`WebScreen`, `LibraryScreen`, `PlayerScreen`, `FxControls`) |
| `main/.../net/` | Shared HTTPS-only `OkHttpClient` |
| `play/` | `FlavorFeature.kt` (Play-safe no-op stubs for Live FX & self-updates) |
| `github/.../live/` | `LiveFxService`, `OverlayController`, `VolumeA11yService`, `LiveTileService` (`github` flavor only) |

## Maintaining
Step-by-step guides for building, releasing, the signing key, Play Store submission, and troubleshooting: see [`guides/`](guides/README.md).

## Support
SingComfy is 100% free and open source with no ads. If you'd like to support development from Myanmar via **KBZPay** or **AYA Pay**, see the QR codes on the [Support section](https://winthiha.github.io/singcomfy/#donate).

## License
[GPL-3.0](LICENSE).
