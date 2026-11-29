# 7. Play Store guide

SingComfy now separates the **Play Store (`play`)** and **GitHub (`github`)** builds using Gradle product flavors so Play policy requirements stay clean by construction.

## Account

1. Create a developer account at https://play.google.com/console ($25 one-time).
2. Verify your identity. New **personal** accounts must run a **closed test with at least 12 testers for 14 days** before going public. Organization accounts skip this, but need a D-U-N-S number.

## What the `play` flavor already handles

| Area | How `play` satisfies Google Play policy |
|---|---|
| **No YouTube extraction** | Removed `NewPipeExtractor` and the YouTube extractor tab completely. The **Sing** tab renders real mobile web (`m.youtube.com`, etc.) in `WebView` and processes audio cleanly in-page via Web Audio (`AudioWorklet` / WSOLA + EQ + vocal remover) directly on `STREAM_MUSIC`. |
| **Background WebView pause** | `MainActivity.onPause()` pauses all active WebView `<video>` / `<audio>` elements and `WebView.onPause()` so mobile YouTube never plays audio in the background or when the screen locks. |
| **No `AccessibilityService`** | `VolumeA11yService` and `BIND_ACCESSIBILITY_SERVICE` live exclusively in the `github` flavor source set (`app/src/github/`). |
| **No `MediaProjection` / `RECORD_AUDIO`** | System-wide capture (`LiveFxService`, `RECORD_AUDIO`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`) lives only in `github`. |
| **Photo & Video Permissions** | `play` omits `READ_MEDIA_VIDEO` and uses Android's system file picker (`OpenDocument`) when picking local video files, keeping only `READ_MEDIA_AUDIO` for scanning your music library. |
| **Updates & Target SDK** | `UpdateChecker` lives only in `github`, and `targetSdk` is set to `36` (Android 16). |

## Upload

- Build the signed Android App Bundle for Play Console:
  ```powershell
  .\gradlew.bat bundlePlayRelease
  ```
- Output: `app/build/outputs/bundle/playRelease/app-play-release.aab`
- Turn on **Play App Signing** in Play Console and upload signed with your existing release key ([guide 4](04-signing-key.md)).
- Both `play` and `github` keep `com.singcomfy.app`; if Google re-signs Play installs, Play and GitHub builds cannot upgrade over each other.

## Store listing checklist

- [ ] App name: `SingComfy`
- [ ] Short description (78/80 chars): `Sing any song in your key. Karaoke player, pitch shifter, vocal remover & EQ.`
- [ ] Full description (Play-safe — mentions real-time Web Audio karaoke browser + local player; no Spotify DRM claims, no YouTube downloading, no Live FX / system capture):
  > Too high? Too low? Make every song fit your voice with SingComfy — a free, ad-free karaoke player and key changer.
  >
  > **Built-in Sing browser:** Open YouTube or your favorite karaoke websites and adjust the key (`±12` semitones), playback speed, vocal remover, A–B section loops, and 10-band EQ in real time. Audio plays cleanly over Bluetooth karaoke speakers and headphones with standard volume buttons.
  >
  > **Local Library player:** Play audio and video files stored on your device (MP3, FLAC, WAV, M4A, MP4, WebM) or direct HTTPS media links with real-time pitch shifting (`Male −5` / `Female +5` quick presets), tempo control, vocal reduction, EQ presets, and A–B loops.
  >
  > **Songbook & key memory:** Bookmark your go-to karaoke tracks and SingComfy automatically remembers your preferred key and vocal level the next time you sing them.
  >
  > **Private & open source:** No accounts, no ads, no tracking. All audio processing happens locally on your device.
- [ ] Icon 512×512, feature graphic 1024×500, at least 2 phone screenshots (use `play` screenshots without the Live FX tab)
- [ ] Privacy policy URL: `https://winthiha.github.io/singcomfy/privacy.html`
- [ ] Data safety form: no data collected, no data shared (all settings, key memories, and bookmarks stay in private on-device storage with cloud backup disabled)
- [ ] Content rating questionnaire
- [ ] Foreground service declaration: declare `mediaPlayback` (`PlaybackService`) for local background music playback in **Library**
- [ ] Verify `playRelease` manually on an Android 16 device + Bluetooth speaker (confirm `m.youtube.com` audio pitch-shifts cleanly, pauses when pressing Home / locking the screen, and `Open file` loads local video cleanly)
