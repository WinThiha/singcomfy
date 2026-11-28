# SingComfy Desktop — Requirements & Technical Specification

> **Tagline:** *Every song, in your key — now built for the desktop karaoke stage.*
> **Target Platform (v1):** Windows 10 (2004+) & Windows 11 (x64; ARM64 optional)
> **Stack:** Electron + TypeScript + React + Signalsmith Stretch (WASM & Native) + Rust (`napi-rs`) Windows WASAPI Engine
> **Location:** Monorepo subdirectory `desktop/` alongside the Android app (`app/`)
> **License:** GPL-3.0 (matching the existing SingComfy repository)

---

## 1. Locked-In Architectural Decisions

| Area | Decision | Rationale |
|---|---|---|
| **Pitch Shifter Engine** | **Signalsmith Stretch** from Phase 1 — official WASM `AudioWorklet` (`signalsmith-stretch`) in Sing Browser & Local Player, and native `signalsmith-stretch` crate in Rust Live FX | Best polyphonic clarity-to-latency ratio (handles `±5` to `±12` semitones cleanly with minimal transient smearing, optional formant preservation, `splitComputation` for glitch-free audio callbacks, MIT-licensed, zero custom Emscripten/FFI glue). WSOLA remains only as an emergency fallback if a site blocks WASM/AudioWorklet. |
| **Windows Live FX Routing** | **Guided Virtual Cable (e.g. VB-Cable)** auto-detection & crash-safe default-device switching + **Driverless Fallback** (Dual-Output / Win 10 2004+ Per-App Process Loopback) | Solves Windows WASAPI's post-session-mute loopback constraint with true zero-echo routing and zero EV/WHQL kernel driver overhead. |
| **Native Windows Audio Module** | **Rust (`napi-rs` + `windows-rs` / `wasapi` + `signalsmith-stretch`)** in `desktop/native-audio/` | Memory-safe real-time WASAPI audio threads, seamless TypeScript `.d.ts` generation & Electron ABI packaging, native `signalsmith-stretch` crate reuse. |
| **Shared JS DSP Assets** | Keep `desktop/` **self-contained in Phase 1**; extract shared presets/assets into `shared/` later | Keeps the existing Android Gradle build (`play` + `github` flavors) 100% untouched while iterating quickly on Electron-specific IPC, WASM worklets, and desktop YouTube behavior. |

---

## 2. Product Vision & Goals

SingComfy Desktop brings full feature parity with the Android app and expands it into a dedicated **Windows desktop karaoke studio** designed for living-room TVs, home singing setups, and practicing musicians.

### Core Goals
1. **Studio-grade, low-latency key shifting from day one** across web karaoke (YouTube, YouTube Music, SoundCloud, etc.), local audio/video libraries, and external Windows apps.
2. **Audio parity with Android** — identical pitch steps, 160 Hz bass-preserving vocal-removal curve, 10-band EQ frequencies/presets, limiter behavior, and per-song key memory format.
3. **Desktop-native ergonomics** — persistent side FX dock (never covering lyrics), keyboard & global hotkeys, drag-and-drop, watched folders, and multi-monitor TV stage output.
4. **Live singing readiness** — `< 15 ms` native WASAPI microphone monitoring with reverb/echo/EQ and clean bus isolation so backing-track pitch shift and vocal removal never touch the singer's voice.
5. **Privacy & security by default** — 100% local processing, no telemetry, HTTPS-only web/stream loading, strict Electron process isolation, and crash-safe Windows audio state restoration.

---

## 3. System Architecture

```mermaid
flowchart TB
    subgraph Main["Electron Main Process (Node.js / TypeScript)"]
        WM["Window Manager<br/>(Main Studio · TV Stage · Mini Overlay)"]
        WCV["Sing Browser Controller<br/>(WebContentsView + persist:sing-browser)"]
        LIB["Library Indexer & Watcher<br/>(Local Folders + Metadata + Queue)"]
        STORE["Persistence Store<br/>(FxState · SongMemory · Bookmarks · Hotkeys)"]
        HK["Global Hotkey Manager<br/>(electron.globalShortcut)"]
        IPC["Typed IPC Router"]
    end

    subgraph Renderer["Studio Renderer (React + TypeScript)"]
        UI["Studio UI<br/>(Sidebar · Stage · FX Studio Dock · Mic Mixer)"]
        LP["Local Media Player<br/>(HTML5 Audio/Video + Signalsmith WASM DSP)"]
    end

    subgraph BrowserContent["Sing Browser WebContentsView"]
        SITE["YouTube / Music / HTTPS Sites"]
        BRIDGE["Injected web_dsp_bridge.js<br/>+ Signalsmith Stretch WASM AudioWorklet<br/>(WSOLA emergency fallback)"]
    end

    subgraph Native["Native Windows Audio Addon (Rust / napi-rs)"]
        WASAPI_CAP["WASAPI Capture<br/>(Virtual Sink / App Loopback)"]
        WASAPI_MIC["WASAPI Mic Input<br/>(Low-Latency Shared/Exclusive)"]
        NDSP["Native DSP Engine<br/>(Signalsmith Stretch · Mid/Side Vocal · 10-Band EQ · Mic Reverb · Limiter)"]
        WASAPI_OUT["WASAPI Output<br/>(Speakers / Headphones / HDMI TV)"]
    end

    UI <--> IPC
    LP <--> IPC
    IPC <--> WM
    IPC <--> WCV
    IPC <--> LIB
    IPC <--> STORE
    HK --> IPC
    WCV <--> BRIDGE
    BRIDGE --> SITE
    IPC <--> Native
    WASAPI_CAP --> NDSP
    WASAPI_MIC --> NDSP
    NDSP --> WASAPI_OUT
```

### Key Architectural Principles
- **Single Source of Truth for `FxState`**: The Main process owns the authoritative `FxParams`, `liveRunning`, `micParams`, `abLoop`, and `SongMemoryStore` state, broadcasting immutable snapshots to all windows (Main Studio, TV Stage, Mini Overlay), the Sing Browser bridge, and the Native Audio Addon.
- **Double-Processing Guard**: When **Live FX** is active, both the Sing Browser Web Audio graph and Local Player DSP automatically enter `bypass: true` so audio is never shifted twice.
- **Zero-Latency Pitch Bypass**: When `pitchSemitones === 0`, the pitch shifter node is cleanly cross-faded out (`pitchDryGain = 1`, `pitchWetGain = 0`) so unshifted audio incurs **0 ms** spectral latency.

---

## 4. Functional Requirements

### 4.1 Unified DSP Engine & Controls (Parity with Android + Studio Pitch)

All backing-track modes share the exact `FxParams` model from Android (`FxState.kt`) and signal math from `DspChain.kt`, upgraded with **Signalsmith Stretch**:

| Control | Range / Steps | Default | Notes |
|---|---|---|---|
| **Key / Pitch** | `-12` to `+12` semitones (`0.5` steps) | `0` | Quick buttons: `Male −5`, `−½`, `−1`, `Orig`, `+1`, `+½`, `Female +5`. Powered by **Signalsmith Stretch** (WASM `AudioWorklet` in browser/local; native Rust crate in Live FX). |
| **Pitch Profile (Latency vs. Clarity)** | `Low-Latency Studio` / `Max Clarity` | `Low-Latency Studio` | `Low-Latency Studio`: custom Signalsmith STFT (`~64–80 ms` block, `16–20 ms` hop, `splitComputation = true`) → **~35–45 ms** algorithmic latency with strong polyphonic clarity. `Max Clarity`: `presetDefault` (`120 ms` block, `30 ms` hop) for deepest bass resolution on big shifts (`±5`+). |
| **Formant Preservation** | On / Off (or `0–100%` compensation) | Off (On optional) | Desktop upgrade from Signalsmith Stretch (`setFormantSemitones`): prevents "chipmunk" or "monster" vocal timbre when pitch-shifting songs that still contain backing/lead vocals. |
| **Speed / Tempo** | `0.50x` to `1.50x` (`0.05` steps) | `1.00x` | Pitch-preserving (`preservesPitch = true`). Available in Sing Browser & Local Player; hidden in Live FX. |
| **Vocal Remover** | `0%` to `100%` (continuous) | `0%` | 160 Hz bass-preserving Mid/Side attenuation (`Q = 0.7071`, `sideGain = 1 + 0.6 * vocal`). Quick toggle button toggles `0% ↔ 85%`. |
| **10-Band EQ** | `31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz`; `-12` to `+12 dB` (`0.5 dB` steps) | Flat (`0 dB`), Enabled | Band 0: Low Shelf @ 45 Hz; Bands 1–8: Peaking (`Q = 1.2`); Band 9: High Shelf @ 12 kHz. Double-click band resets to `0 dB`. Includes all 9 Android presets (`Flat`, `Bass boost`, `Karaoke`, `Vocal boost`, `Treble boost`, `Loudness`, `Pop`, `Rock`, `Small speaker`) + custom user presets. |
| **Output Boost** | `-6` to `+12 dB` (`1 dB` steps) | `0 dB` | Protected by linked peak limiter (`-1 dB` / `0.97` threshold, ~150 ms release). |
| **Stereo Balance** | `-1.0` (Left) to `+1.0` (Right) | `0.0` (Center) | Useful for split-channel karaoke tracks (vocals on one channel, instrumental on the other). |
| **Master Bypass (A/B Compare)** | On / Off | Off | Instant dry/wet comparison toggle without losing current settings. |
| **Reset All FX** | Action | — | Resets all backing-track FX to defaults. |

---

### 4.2 Mode 1: Built-in Sing Browser

An embedded Chromium browser (`WebContentsView`) optimized for karaoke websites.

#### Core Requirements
- **Default Home & Quick Chips**: Opens `https://www.youtube.com` (full desktop player) with quick-jump chips: **YouTube**, **Karaoke Picks**, **YouTube Music**, **SoundCloud**, plus user-pinned sites.
- **Unified Address / Search Bar**:
  - Entering an `https://` URL or domain navigates directly (non-HTTPS `http://` links rejected with a toast; non-HTTP schemes like `intent://` or `mailto:` blocked).
  - Entering search terms queries YouTube; includes a one-click **`+ Karaoke`** search button (appends `"karaoke"` if absent).
  - Direct media URLs (`.mp3`, `.m4a`, `.flac`, `.wav`, `.ogg`, `.opus`, `.mp4`, `.mkv`, `.webm`, `.m3u8`, `.mpd`) route directly to the **Local/Stream Player**.
- **Navigation & Session**: Back, Forward, Reload, Home, Bookmark star, Copy/Share link, Zoom controls, and persistent Chromium partition (`persist:sing-browser`) so users stay logged into YouTube Premium / playlists.
- **DSP Injection & CSP-Safe WASM Worklet Loading**:
  - Injected into main frame via `WebContentsView` preload / `did-frame-finish-load` + SPA hooks (`yt-navigate-finish`, `popstate`, `MutationObserver`).
  - **CSP / Trusted Types Strategy**: YouTube enforces strict CSP & Trusted Types. On the isolated `persist:sing-browser` session, Electron serves the local Signalsmith Stretch AudioWorklet bundle (`/__singcomfy_worklet_v1.js` + `/__singcomfy_stretch_v1.wasm`) on same-origin interception and ensures `wasm-unsafe-eval` / worklet script execution is permitted strictly for SingComfy's injected DSP module.
  - **Emergency Fallback**: If any exotic site still prevents WASM/Worklet instantiation, automatically fall back to the inline zero-dep WSOLA `ScriptProcessorNode` so pitch shifting never silently dies, and show the active engine in the status pill.
  - **CORS Handling**: Detect cross-origin untappable media elements and surface `"This stream blocks browser audio FX"` with a one-click link to Live FX.
  - **Output Device Selection**: Route browser audio to a chosen Windows output device (e.g., HDMI TV vs headphones) via `audioCtx.setSinkId(deviceId)`.
- **A–B Loop**: Set A, Set B (requires `B > A + 0.25s`, jumps to A immediately), Clear Loop; cleared automatically on video/URL change.
- **Per-Video Key Memory**: Extracts canonical keys (`yt:<videoId>`, `web:<host><path>`) matching Android's `SongMemoryStore`, restores `pitchSemitones`, `tempo`, and `vocalRemoval`, and shows a transient `"Restored key -3 · vocal 85% [Reset]"` pill.
- **Fullscreen Karaoke Controls & Sleep Prevention**:
  - HTML5 fullscreen shows a compact, auto-hiding corner key/vocal/A–B bar (expandable to full FX drawer without exiting fullscreen).
  - Prevents display sleep (`powerSaveBlocker.start('prevent-display-sleep')`) while media is playing or fullscreen.
- **Crash & Popup Resilience**: `window.open` / `target="_blank"` navigates within the Sing Browser if HTTPS; `render-process-gone` shows a clean **Reload** recovery overlay.

---

### 4.3 Mode 2: Local Library, Queue & Media Player

A desktop media library and karaoke player for local files and direct HTTPS streams.

#### Core Requirements
- **Library Sources**:
  - **Watched Folders**: Add one or more local directories (default suggestions: Windows `Music` and `Videos`). Background indexer scans recursively and watches for changes.
  - **Drag & Drop**: Drop audio/video files or folders anywhere onto the app window to play immediately or append to the queue.
  - **Open File / Open Link**: Native Windows file dialog + HTTPS direct-stream URL dialog.
  - **Windows File Associations (Optional installer option)**: Right-click → *Open with SingComfy*.
- **Supported Formats**:
  - Native Chromium audio/video: `.mp3`, `.m4a`, `.aac`, `.wav`, `.flac`, `.ogg`, `.opus`, `.mp4`, `.webm`, `.mov`.
  - Direct streams: `.m3u8` (HLS via `hls.js`), `.mpd`.
  - *Stretch (Phase 2/3)*: `.mkv` with AC3/DTS audio (via `ffmpeg` stream), `.mp3 + .cdg` (CD+G karaoke graphics), `.lrc` synced lyrics display, and offline key-shifted audio export (`.wav`/`.mp3`).
- **Library Browsing**: Segmented tabs (`All`, `Audio`, `Video`, `Folders`, `Playlists`), instant search, sortable columns (Title, Artist, Duration, Saved Key, Date Added), and metadata/artwork extraction (`music-metadata`).
- **Playback & DSP**:
  - Shared **Signalsmith Stretch WASM** + Vocal Remover + 10-band EQ + Balance + Boost/Limiter graph + multi-channel (>2ch) stereo downmix.
  - A–B Loop with visual markers on the seek bar.
  - Per-file key memory (`local:<content-hash>` with path fallback).
  - Persistent Mini Player bar when navigating away from the player view.

---

### 4.4 Mode 3: System-Wide Live FX (Windows)

Applies real-time SingComfy DSP (Signalsmith Stretch pitch + Mid/Side vocal remover + 10-band EQ + balance + boost/limiter) to external Windows applications (Spotify, Chrome, Tidal, Apple Music, Discord, YouTube PWA, etc.).

#### Routing Architecture (Two Tiers)
1. **Tier 1 (Default — Zero Echo): Guided Virtual Cable Routing**
   - Detects any installed virtual audio cable (e.g., **VB-Cable**). If missing, displays a concise guided setup card with a direct link to install VB-Cable and a 1-click "Verify & Test" check.
   - When Live FX starts:
     1. Atomically writes the user's current Windows default output device & volume to `%APPDATA%\SingComfy\live_recovery.json`.
     2. Switches Windows default playback device (or guides per-app assignment) to the virtual playback endpoint.
     3. Rust WASAPI engine captures from the virtual endpoint in event-driven low-latency mode → runs native **Signalsmith Stretch** + `DspChain` → renders to the user's physical Speakers / Headphones / HDMI TV.
   - When Live FX stops (or on app crash / next startup): automatically restores the original Windows default playback device from `live_recovery.json`.
2. **Tier 2 (Advanced Driverless Fallback): Dual-Output & Per-App Process Loopback**
   - **Dual-Output**: Capture WASAPI loopback from a secondary silent output (e.g., muted HDMI monitor) and render processed audio to headphones/speakers.
   - **Per-App Process Loopback (Win 10 2004+ / Win 11)**: Pick a running Windows app from a live app-icon shelf (mirroring Android's `SING WITH` row), capture via `VIRTUAL_AUDIO_DEVICE_PROCESS_LOOPBACK`, with a clear warning if source & destination share the same physical speakers.

#### Live FX Resilience & Controls
- **Device Hot-Plug**: Handles Bluetooth disconnects / USB DAC unplugs gracefully via WASAPI `IMMNotificationClient`.
- **Floating Always-on-Top Mini Overlay**: Translucent draggable pill showing `KEY ±X`, `− / +`, `Vocal`, `Mic` mute, and expand-to-studio toggle.
- **System Tray**: Minimize to tray while Live FX runs, Pink active indicator, and right-click quick controls (`Key +1`, `Key -1`, `Reset Key`, `Toggle Overlay`, `Stop Live FX`, `Quit`).

---

### 4.5 Mode 4: Desktop-First Karaoke Extras

#### A. Microphone Input & Live Vocal Mixer
- **Device Selection & Metering**: Select Windows mic input (USB/XLR/headset) with live VU meter and clip indicator.
- **Strict Bus Isolation**: Mic audio **never** enters the backing-track pitch shifter or vocal remover. Music bus + Mic bus sum cleanly into the master peak limiter.
- **Mic Vocal FX Chain**:
  - Mic Gain (`0–200%`) + instant Mute
  - Noise Gate (cuts room hum & speaker bleed)
  - 3-Band Vocal EQ (Low Cut / Warmth / Presence + presets: *Natural*, *Warm*, *Bright*, *Stage*)
  - Stereo Reverb (Wet/Dry `0–100%` + Room Size: *Small Room*, *Karaoke Hall*, *Arena*)
  - Echo / Delay (Wet/Dry `0–100%`, `80–350 ms`, feedback)
  - Gentle Vocal Compressor (auto-levels quiet vs. loud singing)
- **Low-Latency Delivery**:
  - Routed through the **Rust Native WASAPI Engine** (`< 15–20 ms` shared event-driven, `~10–12 ms` optional WASAPI exclusive) so singers hear zero distracting echo in headphones.
  - Shows a feedback prevention tip when open speakers + high mic monitoring gain are active.

#### B. TV / Second-Screen Karaoke Mode ("Stage Mode")
- **Multi-Monitor Detection**: Lists connected displays via `screen.getAllDisplays()` (e.g., *Laptop (Host)* + *Living Room TV 4K (Stage)*).
- **Host vs. Stage Split**:
  - **Stage Window (TV)**: Borderless fullscreen video/lyrics view with zero UI clutter, optional auto-fading toast on key/song change (*"Key: −2 · Up Next: …"*), and a clean idle/queue screen between songs.
  - **Host Window (Primary Screen)**: Full control deck for searching YouTube, managing the karaoke queue, and adjusting Key/Vocal/EQ/Mic without interrupting the TV.
- **Zero-Copy Handoff**: Reparents the Sing Browser `WebContentsView` directly into the Stage Window in fullscreen (native 4K/60fps, zero frame copying) and safely returns it if HDMI disconnects (`display-removed`).
- **One-Click Toggle**: Toolbar **"Send to TV"** button (`Ctrl+Shift+T`).

#### C. Global Keyboard Shortcuts
Customizable hotkeys (`electron.globalShortcut`) with a master toggle and conflict detection:

| Action | Default Global Shortcut | Default In-App Shortcut |
|---|---|---|
| Key Up (+1 semitone) | `Ctrl+Alt+Up` | `Up` / `]` |
| Key Down (−1 semitone) | `Ctrl+Alt+Down` | `Down` / `[` |
| Key Up (+½ semitone) | `Ctrl+Alt+Shift+Up` | `Shift+]` |
| Key Down (−½ semitone) | `Ctrl+Alt+Shift+Down` | `Shift+[` |
| Reset Key to Original | `Ctrl+Alt+0` | `0` |
| Toggle Vocal Remover | `Ctrl+Alt+V` | `V` |
| Play / Pause | `Ctrl+Alt+Space` | `Space` |
| Toggle Mic Mute | `Ctrl+Alt+M` | `M` |
| Set A / Set B / Clear Loop | `Ctrl+Alt+A` / `B` / `X` | `A` / `B` / `X` |
| Toggle Floating Mini-Overlay | `Ctrl+Alt+K` | `Ctrl+K` |
| Toggle TV Stage Mode | — | `Ctrl+Shift+T` |

*(In-app shortcuts automatically pause when typing in search boxes or web page inputs.)*

---

### 4.6 Songbook, Queue & Per-Song Memory

- **Unified Songbook**: Combines bookmarked web songs (up to 500) and favorite local tracks, showing saved key/vocal badges.
- **Unified Karaoke Queue ("Up Next")**: Mix Sing Browser URLs and local tracks into one ordered party queue with optional singer-name tags.
- **Per-Song Key Memory**: Auto-saves `pitchSemitones`, `tempo`, and `vocalRemoval` per song (up to 1,000 entries LRU).
- **JSON Backup & Android Compatibility**: Export/Import Songbook, Key Memory (`yt:<id>`, `web:<host><path>`, `local:<hash>`), and custom EQ presets as portable JSON.

---

## 5. Desktop UI/UX Specification

### Visual Theme (Matching Android `FxControls.kt`)
- Always-dark studio palette: `Bg #0E0B16`, `Surface1 #1A1526`, `Surface2 #241D35`, `SurfaceHighest #2E2642`, `Pink #FF3D8B`, `Violet #8B5CF6`, `Gold #FFD23F`, `OnSurface #F2EEF8`, `OnSurfaceVariant #B7AECB`, `Outline #4A4060`.
- Frameless dark Windows title bar (`titleBarOverlay`) seamlessly integrated into `#1A1526`.

### Main Studio Layout (3-Region Grid)
- **Top Bar**: Back/Forward/Reload, unified Search / HTTPS URL bar (`+ Karaoke` quick action), Bookmark star, **Send to TV** toggle, **Mini Overlay** toggle, window controls.
- **Left Navigation Rail** (collapsible 64px / 200px): `Sing`, `Library`, `Live FX`, `Songbook`, `Queue`, `Settings`.
- **Center Stage**: Sing Browser `WebContentsView`, Local Player (video/artwork + waveform/seek bar + A–B markers), or Live FX routing console.
- **Right FX Studio Dock** (collapsible, resizable 320–400px): Persistent side-by-side Key/Pitch (with Pitch Profile & Formant toggle), Speed, Vocal Remover, A–B Loop, 10-Band EQ + presets, Boost/Balance, and Mic Mixer drawer. When collapsed or on narrow windows (`< 1100px`), folds into a slim **Bottom Karaoke Bar**.
- **Status Footer**: Active DSP engine badge (`Signalsmith WASM` / `Native WASAPI` / `Bypass`), Now Playing title, Key badge, Mic state, and selected Output Device.
- **Minimum Window Size**: `900 × 620 px`; remembers window bounds, maximized state, and dock state across launches.

---

## 6. Non-Functional Requirements

### Performance & Latency Budgets
| Metric | Target |
|---|---|
| **Unshifted Playback (`0` semitones)** | `0 ms` pitch latency (clean dry bypass) |
| **Sing Browser / Local Shifted Latency (Low-Latency Studio)** | `≤ 45 ms` algorithmic (Signalsmith tuned STFT + `splitComputation`) |
| **Sing Browser / Local Shifted Latency (Max Clarity)** | `~75–90 ms` algorithmic (Signalsmith `presetDefault`) |
| **Live FX Round-Trip Latency** | `≤ 50 ms` (WASAPI event-driven 10 ms buffer + native Signalsmith Low-Latency) |
| **Microphone Monitoring Latency** | `≤ 20 ms` (WASAPI Shared) / `≤ 12 ms` (WASAPI Exclusive; bypasses pitch shifter) |
| **DSP CPU Usage** | `< 6%` single-core on modern mid-range CPU with pitch + vocal + EQ + mic active |
| **Idle Memory Footprint** | `< 220 MB` RAM (excluding active YouTube renderer content) |
| **Audio Thread Stability** | Zero dropouts during UI animations/resizing; native WASAPI audio thread runs with Windows MMCSS `"Pro Audio"` priority |

### Security, Privacy & Packaging
- **Electron Hardening**: `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`, minimal typed `contextBridge` APIs, HTTPS-only navigation & `setWindowOpenHandler` enforcement, isolated `persist:sing-browser` partition.
- **Zero Telemetry**: 100% local processing; only network calls are user web navigation and optional GitHub Releases update check (`WinThiha/singcomfy`).
- **Windows Packaging**: NSIS Installer (`SingComfy-Setup-<version>.exe`) + Portable `.zip` via `electron-builder`, with optional `electron-updater` GitHub Releases check.

---

## 7. Monorepo Layout (`desktop/`)

```text
karaokeApp/
├── app/                     # Existing Android app (untouched in Phase 1)
├── desktop/                 # New SingComfy Desktop app
│   ├── SPEC.md              # This requirements & technical specification
│   ├── package.json
│   ├── electron.vite.config.ts
│   ├── electron-builder.yml
│   ├── src/
│   │   ├── main/            # Electron main process (windows, WebContentsView, IPC, hotkeys, library, store)
│   │   ├── preload/         # Strict contextBridge preloads (studio + sing-browser)
│   │   ├── renderer/        # React + TypeScript Studio UI, Local Player, Stage Window, Mini Overlay
│   │   ├── dsp/             # Signalsmith Stretch WASM AudioWorklet + web_dsp_bridge.js + WSOLA fallback
│   │   └── shared/          # Shared TS types (FxParams, MicParams, SongMemory, IPC contracts, EQ presets)
│   └── native-audio/        # Rust napi-rs Windows WASAPI + Signalsmith Stretch + Mic FX engine (Phase 2/3)
│       ├── Cargo.toml
│       └── src/
├── docs/
└── guides/
```

---

## 8. Phased Delivery Roadmap

### Phase 1 — Core Studio (MVP)
- Scaffold `desktop/` (Electron + `electron-vite` + React + TypeScript) with SingComfy dark theme and 3-region Studio layout.
- Integrate **Signalsmith Stretch WASM AudioWorklet** (`Low-Latency Studio` + `Max Clarity` + `Formant Preservation` + `0`-semitone zero-latency bypass + WSOLA emergency fallback).
- Implement **Sing Browser** (`WebContentsView`, CSP-safe WASM worklet injection, A–B loop, fullscreen key bar, per-video key memory, Songbook bookmarks, output device picker).
- Implement **Local Library & Player** (watched folders, drag-and-drop, file/HTTPS link picker, metadata indexing, queue, Signalsmith DSP + A–B loop + per-file key memory).
- Implement **In-app & Global Hotkeys**, JSON Songbook/Memory export-import, and Windows NSIS installer packaging.

### Phase 2 — Karaoke Stage & Native Low-Latency Mic
- **TV / Second-Screen Stage Mode** (multi-monitor picker, clutter-free Stage Window with zero-copy `WebContentsView`/video reparenting, auto-fading key/queue toasts, HDMI disconnect recovery).
- **Unified Karaoke Queue** (mixing YouTube links + local tracks + singer tags).
- **Floating Always-on-Top Mini Overlay** + System Tray quick controls.
- Bootstrap **Rust `napi-rs` (`desktop/native-audio/`)** for **< 15 ms Microphone Monitoring & Vocal FX** (gain, noise gate, 3-band EQ, reverb, echo, compressor, VU meter — completely isolated from backing-track pitch shift).

### Phase 3 — Windows System-Wide Live FX & Polish
- Extend Rust WASAPI engine with **Live FX Tier 1** (VB-Cable / Virtual Cable detection, guided setup wizard, native Signalsmith Stretch + `DspChain`, automatic default-device switching, crash-safe `live_recovery.json`).
- Add **Live FX Tier 2** (Dual-Output + Windows 10/11 Per-App Process Loopback fallback) and hardware device hot-plug recovery.
- GitHub Releases update checker + stretch features (`.lrc` / `.cdg` lyrics, `.mkv` FFmpeg audio support, offline key-shifted audio export).
