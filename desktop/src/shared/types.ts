export type PitchProfile = 'low' | 'clarity'
export type AppTab = 'sing' | 'library' | 'songbook' | 'queue' | 'settings'

export type RecorderLayout =
  | 'split'
  | 'floating_card'
  | 'corner_pip'
  | 'camera'
  | 'visualizer'
  | 'vinyl_card'

export type PipCorner = 'bottom-right' | 'bottom-left' | 'top-right' | 'top-left'

export type ExportAspectRatio = '9:16' | '4:5' | '1:1' | '16:9'

export type VisualizerPalette = 'neon' | 'cyan' | 'gold' | 'sunset' | 'mono'

export type VinylStyle =
  | 'classic'
  | 'turntable'
  | 'cassette'
  | 'jewel'
  | 'polaroid'
  | 'floating'
  | 'jukebox'
  | 'magazine'
  | 'glass'
  | 'reel'

export interface RecorderVideoRect {
  x: number
  y: number
  width: number
  height: number
}

export interface RecorderAudioChunk {
  streamId: number
  sourceTime: number
  capturedAt: number
  sampleRate: number
  left: Float32Array
  right: Float32Array
}

export interface RecorderSaveResult {
  canceled: boolean
  saveId?: number
  filePath?: string
  error?: string
}

export interface FxParams {
  /** −12 to +12 semitones in 0.5-semitone steps. */
  pitchSemitones: number
  /** 0.5 to 1.5 times the original speed. */
  tempo: number
  /** 0 to 1. */
  vocalRemoval: number
  eqEnabled: boolean
  /** Ten gains in EQ_FREQS order. */
  eqGains: number[]
  /** −6 to +12 dB. */
  gainDb: number
  /** −1 (left) to +1 (right). */
  balance: number
  pitchProfile: PitchProfile
  formantPreserve: boolean
  masterBypass: boolean
}

export interface EqPreset {
  name: string
  gains: number[]
  custom?: boolean
}

export interface SongFxMemory {
  pitchSemitones: number
  tempo: number
  vocalRemoval: number
  updatedAt: number
}

export interface WebBookmark {
  url: string
  title: string
  videoKey: string | null
  savedAt: number
}

export interface LocalBookmark {
  trackId: string
  title: string
  artist: string
  isVideo: boolean
  savedAt: number
}

export interface SavedRecording {
  id: string
  filePath: string
  title: string
  sizeBytes: number
  savedAt: number
}

export interface LocalTrack {
  id: string
  filePath: string
  mediaUrl: string
  title: string
  artist: string
  album?: string
  durationSec: number
  isVideo: boolean
  format: string
  folder: string
  sizeBytes: number
  addedAt: number
  coverDataUrl?: string
}

export interface QueueItem {
  uid: string
  kind: 'web' | 'local'
  title: string
  subtitle: string
  url?: string
  trackId?: string
  videoKey?: string | null
  singer?: string
  addedAt: number
}

export interface AbLoop {
  a: number | null
  b: number | null
}

export interface SingBrowserTelemetry {
  url: string
  title: string
  canGoBack: boolean
  canGoForward: boolean
  isLoading: boolean
  hasMedia: boolean
  playing: boolean
  currentTime: number
  duration: number
  dspMode:
    | 'idle'
    | 'loading'
    | 'signalsmith'
    | 'wsola_fallback'
    | 'bypass'
    | 'cors_unsupported'
    | 'unsupported'
  isFullscreen: boolean
  videoKey: string | null
  restoredHint: string | null
  crashed: boolean
}

export interface AppSettings {
  outputDeviceId: string
  outputDeviceLabel: string
  globalHotkeysEnabled: boolean
  watchedFolders: string[]
  customEqPresets: EqPreset[]
}

export interface LocalPlayRequest {
  seq: number
  track?: LocalTrack
  directUrl?: string
  title?: string
}

export interface ActivePlaybackTarget {
  kind: 'web' | 'local'
  key: string | null
}

export interface WebOpenRequest {
  seq: number
  url: string
}

export interface BrowserTelemetryUpdate {
  browser: SingBrowserTelemetry
  loop: AbLoop
}

export interface SavedStem {
  trackId: string
  stemUrl: string
  codec: 'aac' | 'opus'
  sampleRate: number
  primingSamples: number
  durationSec: number
  sizeBytes: number
  createdAt: number
}

export interface StemModelStatus {
  downloaded: boolean
  downloading: boolean
  bytesDownloaded: number
  totalBytes: number
  modelUrl: string
  sizeBytes: number
  error?: string
}

export interface LyricLine {
  timeSec: number
  text: string
}

export interface TrackLyrics {
  trackId: string
  source: 'saved' | 'sidecar' | 'embedded' | 'lrclib'
  synced: boolean
  lines: LyricLine[]
  rawText: string
  offsetSec: number
}

export interface AppStateSnapshot {
  fx: FxParams
  activeTarget: ActivePlaybackTarget
  bookmarks: WebBookmark[]
  localBookmarks: LocalBookmark[]
  savedRecordings: SavedRecording[]
  memories: Record<string, SongFxMemory>
  queue: QueueItem[]
  settings: AppSettings
  browser: SingBrowserTelemetry
  loop: AbLoop
  localTracks: LocalTrack[]
  localPlayRequest: LocalPlayRequest | null
  webOpenRequest: WebOpenRequest | null
  lastToast: { id: number; message: string; tone?: 'info' | 'warning' | 'error' } | null
}

export type UpdateInstallKind = 'installer' | 'portable-zip' | 'appimage' | 'package' | 'reveal' | 'external'
export type UpdateStatus = 'idle' | 'checking' | 'up-to-date' | 'available' | 'downloading' | 'downloaded' | 'installing' | 'error'

export interface UpdateState {
  currentVersion: string
  status: UpdateStatus
  version: string | null
  notes: string
  pageUrl: string | null
  assetName: string | null
  installKind: UpdateInstallKind
  bytesDownloaded: number
  totalBytes: number
  error: string | null
  bannerDismissed: boolean
}

export interface SingComfyApi {
  getState(): Promise<AppStateSnapshot>
  onStateChanged(cb: (state: AppStateSnapshot) => void): () => void
  onTelemetryChanged(cb: (update: BrowserTelemetryUpdate) => void): () => void
  updater: {
    getState(): Promise<UpdateState>
    onStateChanged(cb: (state: UpdateState) => void): () => void
    check(): Promise<UpdateState>
    download(): Promise<void>
    cancelDownload(): Promise<void>
    install(): Promise<void>
    skip(): Promise<void>
    dismissBanner(): Promise<void>
    openReleasePage(): Promise<void>
  }
  fx: {
    update(partial: Partial<FxParams>): Promise<void>
    stepPitch(delta: number): Promise<void>
    resetAll(): Promise<void>
    saveCustomEq(name: string, gains: number[]): Promise<void>
    deleteCustomEq(name: string): Promise<void>
  }
  browser: {
    setVisible(visible: boolean): Promise<void>
    setBounds(bounds: { x: number; y: number; width: number; height: number }): Promise<void>
    navigate(urlOrQuery: string, karaokeSuffix?: boolean): Promise<void>
    goBack(): Promise<void>
    goForward(): Promise<void>
    reload(): Promise<void>
    setLoopA(sec?: number): Promise<void>
    setLoopB(sec?: number): Promise<void>
    clearLoop(): Promise<void>
    seek(sec: number): Promise<void>
    togglePlay(): Promise<void>
    pauseAll(): Promise<void>
    dismissRestoredHint(): Promise<void>
    reloadAfterCrash(): Promise<void>
    setOutputDevice(deviceId: string, label?: string): Promise<void>
  }
  songbook: {
    toggleBookmark(url: string, title: string): Promise<void>
    removeBookmark(url: string): Promise<void>
    toggleLocalBookmark(trackId: string, title: string, artist: string, isVideo: boolean): Promise<void>
    removeLocalBookmark(trackId: string): Promise<void>
    activateLocalTrack(trackId: string | null): Promise<SongFxMemory | null>
    saveSongMemory(key: string, params: FxParams): Promise<void>
    restoreSongMemory(key: string): Promise<SongFxMemory | null>
    clearMemory(key: string): Promise<void>
    exportJson(): Promise<void>
    importJson(): Promise<void>
  }
  queue: {
    add(item: Omit<QueueItem, 'uid' | 'addedAt'>): Promise<void>
    remove(uid: string): Promise<void>
    move(uid: string, direction: 'up' | 'down'): Promise<void>
    playItem(uid: string): Promise<void>
    playNext(): Promise<void>
    clear(): Promise<void>
  }
  library: {
    addWatchedFolder(): Promise<void>
    removeWatchedFolder(folderPath: string): Promise<void>
    rescan(): Promise<void>
    openFilesDialog(): Promise<void>
    openDirectLink(url: string): Promise<void>
    ingestPaths(paths: string[]): Promise<void>
    consumePlayRequest(seq: number): Promise<void>
    getPathForFile(file: File): string
  }
  window: {
    minimize(): Promise<void>
    maximize(): Promise<void>
    close(): Promise<void>
    setKeepAwake(active: boolean): Promise<void>
  }
  settings: {
    update(partial: Partial<AppSettings>): Promise<void>
  }
  recorder: {
    startBrowserTap(): Promise<boolean>
    stopBrowserTap(): Promise<void>
    onBrowserAudioChunk(cb: (chunk: RecorderAudioChunk) => void): () => void
    onBrowserVideoRect(cb: (rect: RecorderVideoRect | null) => void): () => void
    setRecording(active: boolean): Promise<void>
    chooseDestination(suggestedName: string): Promise<RecorderSaveResult>
    finishSave(saveId: number, data: Uint8Array | null): Promise<RecorderSaveResult>
    revealFile(filePath: string): Promise<void>
    deleteRecording(filePath: string): Promise<boolean>
    playRecording(filePath: string): Promise<void>
  }
  stems: {
    list(): Promise<Record<string, SavedStem>>
    getModelStatus(): Promise<StemModelStatus>
    downloadModel(): Promise<StemModelStatus>
    cancelModelDownload(): Promise<void>
    onModelProgress(cb: (status: StemModelStatus) => void): () => void
    saveStem(
      trackId: string,
      data: Uint8Array,
      meta: { codec: 'aac' | 'opus'; sampleRate: number; primingSamples: number; durationSec: number },
    ): Promise<SavedStem>
    exportStem(trackId: string, suggestedName: string): Promise<{ canceled: boolean; filePath?: string; error?: string }>
    deleteStem(trackId: string): Promise<boolean>
  }
  lyrics: {
    load(trackId: string): Promise<TrackLyrics | null>
    save(trackId: string, rawText: string, offsetSec?: number): Promise<TrackLyrics>
    setOffset(trackId: string, offsetSec: number): Promise<void>
    importFile(trackId: string): Promise<TrackLyrics | null>
    fetchLrclib(trackId: string, title: string, artist: string, durationSec: number): Promise<TrackLyrics | null>
    clear(trackId: string): Promise<void>
  }
}

declare global {
  interface Window {
    singcomfy: SingComfyApi
  }
}
