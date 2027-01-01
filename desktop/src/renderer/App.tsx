import React, { useCallback, useEffect, useRef, useState } from 'react'
import { DEFAULT_FX } from '@shared/constants'
import { extractBookmarkIdentity } from '@shared/songKey'
import type {
  AbLoop,
  AppStateSnapshot,
  AppTab,
  LocalTrack,
  QueueItem,
  SavedStem,
  StemModelStatus,
  UpdateState,
} from '@shared/types'
import { separateInstrumentalOnDevice } from './audio/aiSeparator'
import { LocalAudioEngine, type LocalDspMode } from './audio/localAudioEngine'
import { LibraryView } from './components/LibraryView'
import { QueueView } from './components/QueueView'
import { RecorderDockPanel, type ProfileHeaderSummary } from './components/RecorderDockPanel'
import { RecorderReviewModal } from './components/RecorderReviewModal'
import { SettingsView } from './components/SettingsView'
import { SingStageHost } from './components/SingStageHost'
import { SongbookView } from './components/SongbookView'
import { SoundStudioDock } from './components/SoundStudioDock'
import { TopChrome } from './components/TopChrome'
import { UpdateBanner } from './components/UpdateBanner'
import type { RecordedTake } from './recorder/recorderEngine'

const INITIAL_STATE: AppStateSnapshot = {
  fx: { ...DEFAULT_FX, eqGains: [...DEFAULT_FX.eqGains] },
  activeTarget: { kind: 'web', key: null },
  bookmarks: [],
  localBookmarks: [],
  savedRecordings: [],
  memories: {},
  queue: [],
  settings: {
    outputDeviceId: '',
    outputDeviceLabel: 'System Default Output',
    globalHotkeysEnabled: true,
    watchedFolders: [],
    customEqPresets: [],
  },
  browser: {
    url: 'https://www.youtube.com',
    title: 'YouTube',
    canGoBack: false,
    canGoForward: false,
    isLoading: false,
    hasMedia: false,
    playing: false,
    currentTime: 0,
    duration: 0,
    dspMode: 'idle',
    isFullscreen: false,
    videoKey: null,
    restoredHint: null,
    crashed: false,
  },
  loop: { a: null, b: null },
  localTracks: [],
  localPlayRequest: null,
  webOpenRequest: null,
  lastToast: null,
}

export function App(): React.ReactElement {
  const [appState, setAppState] = useState<AppStateSnapshot>(INITIAL_STATE)
  const [updateState, setUpdateState] = useState<UpdateState | null>(null)
  const [activeTab, setActiveTab] = useState<AppTab>('sing')
  const [recordStudioOpen, setRecordStudioOpen] = useState(false)
  const [eqOpen, setEqOpen] = useState(false)
  const [profileModalOpen, setProfileModalOpen] = useState(false)
  const [recordingElapsed, setRecordingElapsed] = useState('00:00')
  const [profileSummary, setProfileSummary] = useState<ProfileHeaderSummary>({
    label: 'Device setup',
    ready: false,
    needsSetup: false,
  })

  // Local player state (owned by permanently-mounted LibraryView video host + LocalAudioEngine)
  const [activeLocalTrack, setActiveLocalTrack] = useState<LocalTrack | null>(null)
  const [directStreamTitle, setDirectStreamTitle] = useState<string | null>(null)
  const [localPlaying, setLocalPlaying] = useState(false)
  const [localHasVideo, setLocalHasVideo] = useState(false)
  const [localTime, setLocalTime] = useState(0)
  const [localDuration, setLocalDuration] = useState(0)
  const [localLoop, setLocalLoop] = useState<AbLoop>({ a: null, b: null })
  const [localDspMode, setLocalDspMode] = useState<LocalDspMode>('idle')
  const [savedStems, setSavedStems] = useState<Record<string, SavedStem>>({})
  const [stemModelStatus, setStemModelStatus] = useState<StemModelStatus | null>(null)
  const [separatingTrackId, setSeparatingTrackId] = useState<string | null>(null)
  const [separationProgress, setSeparationProgress] = useState<{ progress: number; message: string } | null>(null)
  const separateAbortRef = useRef<AbortController | null>(null)
  const [isRecording, setIsRecording] = useState(false)
  const [recordedTake, setRecordedTake] = useState<RecordedTake | null>(null)
  const [modalOpen, setModalOpen] = useState(false)

  useEffect(() => {
    const onModal = (ev: Event) => setModalOpen(Boolean((ev as CustomEvent<boolean>).detail))
    window.addEventListener('singcomfy:modal-open', onModal)
    return () => window.removeEventListener('singcomfy:modal-open', onModal)
  }, [])
  const [statusToast, setStatusToast] = useState<{
    message: string
    tone?: 'info' | 'warning' | 'error'
    savedPath?: string
  } | null>(null)

  const mediaElRef = useRef<HTMLVideoElement | null>(null)
  const videoHostRef = useRef<HTMLDivElement | null>(null)
  const localEngineRef = useRef<LocalAudioEngine | null>(null)
  const lastPlaySeqRef = useRef<number>(0)
  const lastWebOpenSeqRef = useRef<number>(0)
  const playGenRef = useRef<number>(0)
  const lastToastIdRef = useRef<number>(0)
  const toastTimerRef = useRef<number | null>(null)
  const localLoopRef = useRef<AbLoop>({ a: null, b: null })
  const activeLocalTrackRef = useRef<LocalTrack | null>(null)
  const localPlayingRef = useRef<boolean>(false)
  const prevTargetKindRef = useRef<'web' | 'local'>('web')

  localLoopRef.current = localLoop
  activeLocalTrackRef.current = activeLocalTrack
  localPlayingRef.current = localPlaying

  const showInlineToast = useCallback(
    (message: string, tone: 'info' | 'warning' | 'error' = 'info', savedPath?: string): void => {
      if (toastTimerRef.current !== null) {
        window.clearTimeout(toastTimerRef.current)
      }
      setStatusToast({ message, tone, savedPath })
      toastTimerRef.current = window.setTimeout(() => {
        setStatusToast(null)
        toastTimerRef.current = null
      }, 4200)
    },
    []
  )

  useEffect(() => {
    return () => {
      if (toastTimerRef.current !== null) window.clearTimeout(toastTimerRef.current)
    }
  }, [])

  // Hydrate and subscribe to main process state + lightweight telemetry-only ticks
  useEffect(() => {
    let mounted = true
    void window.singcomfy.getState().then((snapshot) => {
      if (mounted) setAppState(snapshot)
    })
    const unsubState = window.singcomfy.onStateChanged((snapshot) => {
      if (mounted) setAppState(snapshot)
    })
    const unsubTelemetry = window.singcomfy.onTelemetryChanged((update) => {
      if (!mounted) return
      setAppState((prev) => ({
        ...prev,
        browser: update.browser,
        loop: update.loop,
      }))
    })
    return () => {
      mounted = false
      unsubState()
      unsubTelemetry()
    }
  }, [])

  useEffect(() => {
    let mounted = true
    let receivedPush = false
    const updater = window.singcomfy.updater
    const unsubscribe = updater.onStateChanged((state) => {
      receivedPush = true
      setUpdateState(state)
    })
    void updater.getState().then((state) => {
      if (mounted && !receivedPush) setUpdateState(state)
    }).catch((error) => console.error('Could not load update status', error))
    return () => {
      mounted = false
      unsubscribe()
    }
  }, [])

  // Hydrate saved AI stems + model status
  useEffect(() => {
    let mounted = true
    void window.singcomfy.stems.list().then((map) => {
      if (mounted) setSavedStems(map)
    }).catch(() => {})
    void window.singcomfy.stems.getModelStatus().then((status) => {
      if (mounted) setStemModelStatus(status)
    }).catch(() => {})
    const unsub = window.singcomfy.stems.onModelProgress((status) => {
      if (mounted) setStemModelStatus(status)
    })
    return () => {
      mounted = false
      unsub()
    }
  }, [])

  // Sync saved AI instrumental stem into LocalAudioEngine when active track or stems change
  useEffect(() => {
    const engine = localEngineRef.current
    if (!engine) return
    const stem = activeLocalTrack ? savedStems[activeLocalTrack.id] : undefined
    if (stem) {
      engine.setInstrumentalStem(stem.stemUrl, stem.primingSamples, stem.sampleRate)
    } else {
      engine.setInstrumentalStem(null)
    }
  }, [activeLocalTrack, savedStems])

  const handleSeparateTrack = useCallback(async (track: LocalTrack): Promise<void> => {
    if (separatingTrackId) return
    let status = await window.singcomfy.stems.getModelStatus()
    setStemModelStatus(status)
    if (!status.downloaded) {
      showInlineToast('Downloading offline AI vocal separation model (~67 MB)...', 'info')
      status = await window.singcomfy.stems.downloadModel()
      setStemModelStatus(status)
      if (!status.downloaded) {
        if (status.error) showInlineToast(status.error, 'error')
        return
      }
    }
    const controller = new AbortController()
    separateAbortRef.current = controller
    setSeparatingTrackId(track.id)
    setSeparationProgress({ progress: 0, message: 'Starting AI separation...' })
    try {
      const result = await separateInstrumentalOnDevice(
        track.mediaUrl,
        status.modelUrl,
        (p) => setSeparationProgress({ progress: p.progress, message: p.message }),
        controller.signal,
      )
      const saved = await window.singcomfy.stems.saveStem(track.id, result.bytes, {
        codec: result.codec,
        sampleRate: result.sampleRate,
        primingSamples: result.primingSamples,
        durationSec: result.durationSec,
      })
      setSavedStems((prev) => ({ ...prev, [track.id]: saved }))
      showInlineToast('AI instrumental saved! Vocal slider now blends guide vocals 0-100%.', 'info')
    } catch (err) {
      if (!controller.signal.aborted) {
        showInlineToast(err instanceof Error ? err.message : 'AI separation failed', 'error')
      }
    } finally {
      separateAbortRef.current = null
      setSeparatingTrackId(null)
      setSeparationProgress(null)
    }
  }, [separatingTrackId, showInlineToast])

  const handleCancelSeparate = useCallback((): void => {
    void window.singcomfy.stems.cancelModelDownload()
    separateAbortRef.current?.abort()
  }, [])

  const handleExportStem = useCallback(async (track: LocalTrack): Promise<void> => {
    const res = await window.singcomfy.stems.exportStem(track.id, track.title)
    if (res.error) showInlineToast(res.error, 'error')
    else if (!res.canceled && res.filePath) showInlineToast('Exported instrumental track.', 'info', res.filePath)
  }, [showInlineToast])

  const handleDeleteStem = useCallback(async (track: LocalTrack): Promise<void> => {
    const ok = await window.singcomfy.stems.deleteStem(track.id)
    if (ok) {
      setSavedStems((prev) => {
        const next = { ...prev }
        delete next[track.id]
        return next
      })
      showInlineToast('Deleted saved instrumental stem.', 'info')
    }
  }, [showInlineToast])

  // Key toast timer strictly by lastToast.id
  const incomingToastId = appState.lastToast?.id ?? 0
  useEffect(() => {
    const t = appState.lastToast
    if (!t || t.id <= lastToastIdRef.current) return
    lastToastIdRef.current = t.id
    showInlineToast(t.message, t.tone ?? 'info')
  }, [incomingToastId, showInlineToast])

  // Mount one permanent <video> inside the always-mounted LibraryView host (never detached!)
  useEffect(() => {
    const host = videoHostRef.current
    if (!host) return

    const el = document.createElement('video')
    el.playsInline = true
    el.style.width = '100%'
    el.style.aspectRatio = '16 / 9'
    el.style.maxHeight = 'min(62dvh, 640px)'
    el.style.objectFit = 'contain'
    el.style.display = 'block'
    el.style.background = '#000'
    host.appendChild(el)
    mediaElRef.current = el

    const engine = new LocalAudioEngine(
      el,
      (mode) => setLocalDspMode(mode),
      (errMessage) => {
        setLocalPlaying(false)
        void window.singcomfy.window.setKeepAwake(false)
        showInlineToast(errMessage, 'error')
      },
      (warningMessage) => {
        showInlineToast(warningMessage, 'warning')
      }
    )
    localEngineRef.current = engine

    const syncVideoFlag = (): void => {
      setLocalHasVideo(el.videoWidth > 0 && el.videoHeight > 0)
    }
    const onPlay = (): void => {
      setLocalPlaying(true)
      void engine.resume()
      void window.singcomfy.window.setKeepAwake(true)
    }
    const onStop = (): void => {
      if (engine.isRecovering()) return
      setLocalPlaying(false)
      void window.singcomfy.window.setKeepAwake(false)
    }
    const onTime = (): void => setLocalTime(el.currentTime || 0)
    const onMeta = (): void => {
      setLocalDuration(Number.isFinite(el.duration) ? el.duration : 0)
      syncVideoFlag()
    }
    const onEmptied = (): void => {
      if (engine.isRecovering()) return
      setLocalHasVideo(false)
      setLocalPlaying(false)
      void window.singcomfy.window.setKeepAwake(false)
    }

    el.addEventListener('play', onPlay)
    el.addEventListener('playing', onPlay)
    el.addEventListener('pause', onStop)
    el.addEventListener('ended', onStop)
    el.addEventListener('emptied', onEmptied)
    el.addEventListener('timeupdate', onTime)
    el.addEventListener('loadedmetadata', onMeta)
    el.addEventListener('durationchange', onMeta)
    el.addEventListener('resize', syncVideoFlag)

    const onBeforeUnload = (): void => {
      void window.singcomfy.window.setKeepAwake(false)
    }
    window.addEventListener('beforeunload', onBeforeUnload)

    return () => {
      window.removeEventListener('beforeunload', onBeforeUnload)
      el.removeEventListener('play', onPlay)
      el.removeEventListener('playing', onPlay)
      el.removeEventListener('pause', onStop)
      el.removeEventListener('ended', onStop)
      el.removeEventListener('emptied', onEmptied)
      el.removeEventListener('timeupdate', onTime)
      el.removeEventListener('loadedmetadata', onMeta)
      el.removeEventListener('durationchange', onMeta)
      el.removeEventListener('resize', syncVideoFlag)
      engine.destroy()
      el.pause()
      el.removeAttribute('src')
      el.load()
      el.remove()
      mediaElRef.current = null
      localEngineRef.current = null
      void window.singcomfy.window.setKeepAwake(false)
    }
  }, [showInlineToast])

  // Sync FxParams into LocalAudioEngine
  useEffect(() => {
    localEngineRef.current?.applyFx(appState.fx)
  }, [appState.fx])

  // Apply selected audio output device to LocalAudioEngine safely
  useEffect(() => {
    let cancelled = false
    const deviceId = appState.settings.outputDeviceId
    void localEngineRef.current
      ?.setOutputDevice(deviceId)
      .then((ok) => {
        if (!cancelled && ok === false) {
          showInlineToast(
            deviceId
              ? 'Audio output device unavailable; using system default'
              : 'Could not switch back to system default output',
            'warning'
          )
        }
      })
      .catch(() => {
        if (!cancelled) {
          showInlineToast('Could not switch audio output device', 'warning')
        }
      })
    return () => {
      cancelled = true
    }
  }, [appState.settings.outputDeviceId, showInlineToast])

  useEffect(() => {
    localEngineRef.current?.setLoop(localLoop.a, localLoop.b)
  }, [localLoop])

  const pauseLocalPlayback = useCallback((): void => {
    playGenRef.current += 1
    localEngineRef.current?.pause()
    setLocalPlaying(false)
    void window.singcomfy.window.setKeepAwake(false)
  }, [])

  // If main hands active playback target back to web (e.g. user pressed Play inside Sing Browser),
  // immediately cancel any pending slow local stream load or recovery resume.
  useEffect(() => {
    const prev = prevTargetKindRef.current
    prevTargetKindRef.current = appState.activeTarget.kind
    if (prev === 'local' && appState.activeTarget.kind === 'web') {
      pauseLocalPlayback()
    }
  }, [appState.activeTarget.kind, pauseLocalPlayback])

  const startLocalTrack = useCallback(
    async (track: LocalTrack): Promise<void> => {
      const gen = ++playGenRef.current
      await window.singcomfy.songbook.activateLocalTrack(track.id)
      if (gen !== playGenRef.current) return

      setActiveLocalTrack(track)
      setDirectStreamTitle(null)
      setLocalHasVideo(track.isVideo)
      setLocalLoop({ a: null, b: null })
      setActiveTab('library')

      const engine = localEngineRef.current
      if (!engine) return
      engine.loadSource(track.mediaUrl, false)
      void engine.play().catch((err: unknown) => {
        if (gen !== playGenRef.current) return
        const msg = err instanceof Error ? err.message : 'Unable to start local playback'
        showInlineToast(msg, 'error')
      })
    },
    [showInlineToast]
  )

  const startDirectStream = useCallback(
    async (url: string, title?: string): Promise<void> => {
      const gen = ++playGenRef.current
      await window.singcomfy.songbook.activateLocalTrack(null)
      if (gen !== playGenRef.current) return

      setActiveLocalTrack(null)
      setDirectStreamTitle(title ?? url)
      setLocalHasVideo(false)
      setLocalLoop({ a: null, b: null })
      setActiveTab('library')

      const engine = localEngineRef.current
      if (!engine) return
      const isHls = /\.m3u8(\?|$)/i.test(url)
      engine.loadSource(url, isHls)
      void engine.play().catch((err: unknown) => {
        if (gen !== playGenRef.current) return
        const msg = err instanceof Error ? err.message : 'Unable to start stream playback'
        showInlineToast(msg, 'error')
      })
    },
    [showInlineToast]
  )

  // Consume local play requests from main process
  useEffect(() => {
    const req = appState.localPlayRequest
    if (!req || req.seq <= lastPlaySeqRef.current) return
    lastPlaySeqRef.current = req.seq
    void window.singcomfy.library.consumePlayRequest(req.seq)
    if (req.track) {
      void startLocalTrack(req.track)
    } else if (req.directUrl) {
      void startDirectStream(req.directUrl, req.title)
    }
  }, [appState.localPlayRequest, startLocalTrack, startDirectStream])

  // Explicit web-open request from main (Queue playItem/playNext or Library non-direct HTTPS link)
  useEffect(() => {
    const req = appState.webOpenRequest
    if (!req || req.seq <= lastWebOpenSeqRef.current) return
    lastWebOpenSeqRef.current = req.seq
    pauseLocalPlayback()
    setActiveTab('sing')
  }, [appState.webOpenRequest, pauseLocalPlayback])

  // In-app keyboard shortcuts (when Studio DOM has focus)
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent): void => {
      const target = e.target as HTMLElement | null
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable)
      ) {
        return
      }
      if (e.ctrlKey || e.metaKey || e.altKey) return

      if (e.code === 'BracketRight') {
        e.preventDefault()
        void window.singcomfy.fx.stepPitch(e.shiftKey ? 0.5 : 1)
      } else if (e.code === 'BracketLeft') {
        e.preventDefault()
        void window.singcomfy.fx.stepPitch(e.shiftKey ? -0.5 : -1)
      } else if (e.key === '0') {
        e.preventDefault()
        void window.singcomfy.fx.update({ pitchSemitones: 0 })
      } else if (e.key.toLowerCase() === 'v') {
        e.preventDefault()
        void window.singcomfy.fx.update({ vocalRemoval: appState.fx.vocalRemoval > 0.05 ? 0 : 0.85 })
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [appState.fx.vocalRemoval])

  // Always derive active transport & FX target from main's authoritative activeTarget!
  const isLocalContext = appState.activeTarget.kind === 'local'
  const activeLoop = isLocalContext ? localLoop : appState.loop
  const activeHasMedia = isLocalContext
    ? activeLocalTrack !== null || directStreamTitle !== null
    : appState.browser.hasMedia

  const handleSetLoopA = useCallback((): void => {
    if (isLocalContext) {
      const cur = mediaElRef.current?.currentTime ?? 0
      setLocalLoop({ a: cur, b: null })
    } else {
      void window.singcomfy.browser.setLoopA()
    }
  }, [isLocalContext])

  const handleSetLoopB = useCallback((): void => {
    if (isLocalContext) {
      const cur = mediaElRef.current?.currentTime ?? 0
      const a = localLoopRef.current.a
      if (a !== null && cur > a + 0.25) {
        setLocalLoop({ a, b: cur })
        if (mediaElRef.current) mediaElRef.current.currentTime = a
      }
    } else {
      void window.singcomfy.browser.setLoopB()
    }
  }, [isLocalContext])

  const handleClearLoop = useCallback((): void => {
    if (isLocalContext) {
      setLocalLoop({ a: null, b: null })
    } else {
      void window.singcomfy.browser.clearLoop()
    }
  }, [isLocalContext])

  const handleToggleLocalPlay = useCallback(async (): Promise<void> => {
    const el = mediaElRef.current
    const engine = localEngineRef.current
    if (!el || !engine) return
    if (!localPlayingRef.current && el.paused && !engine.hasPlayIntent()) {
      const gen = ++playGenRef.current
      // Explicitly reactivate local target & pause Sing Browser before resuming
      await window.singcomfy.songbook.activateLocalTrack(activeLocalTrackRef.current?.id ?? null)
      if (gen !== playGenRef.current) return
      if (engine.isRecovering()) {
        setLocalPlaying(true)
        void window.singcomfy.window.setKeepAwake(true)
      }
      void engine.play().catch((err: unknown) => {
        if (gen !== playGenRef.current) return
        setLocalPlaying(false)
        void window.singcomfy.window.setKeepAwake(false)
        const msg = err instanceof Error ? err.message : 'Unable to resume local playback'
        showInlineToast(msg, 'error')
      })
    } else {
      pauseLocalPlayback()
    }
  }, [pauseLocalPlayback, showInlineToast])

  // Handle global Windows hotkey & main handoff events for local playback transport
  useEffect(() => {
    const onLocalTransport = (e: Event): void => {
      const action = (e as CustomEvent<string>).detail
      const el = mediaElRef.current
      if (action === 'pause') {
        pauseLocalPlayback()
      } else if (action === 'togglePlay') {
        void handleToggleLocalPlay()
      } else if (action === 'setLoopA') {
        setLocalLoop({ a: el?.currentTime ?? 0, b: null })
      } else if (action === 'setLoopB') {
        const cur = el?.currentTime ?? 0
        const a = localLoopRef.current.a
        if (a !== null && cur > a + 0.25) {
          setLocalLoop({ a, b: cur })
          if (el) el.currentTime = a
        }
      } else if (action === 'clearLoop') {
        setLocalLoop({ a: null, b: null })
      }
    }
    window.addEventListener('singcomfy:local-transport', onLocalTransport)
    return () => window.removeEventListener('singcomfy:local-transport', onLocalTransport)
  }, [handleToggleLocalPlay, pauseLocalPlayback])

  const handlePlayQueueItem = (item: QueueItem): void => {
    void window.singcomfy.queue.playItem(item.uid)
  }

  const currentBookmarkId = extractBookmarkIdentity(appState.browser.url)
  const isCurrentBookmarked = appState.bookmarks.some((b) => {
    const bid = extractBookmarkIdentity(b.url)
    return b.url === appState.browser.url || (currentBookmarkId !== null && bid === currentBookmarkId)
  })

  const activeDspMode = isLocalContext ? localDspMode : appState.browser.dspMode
  const engineStatusText = (() => {
    if (appState.fx.masterBypass) return 'Master Bypass'
    if (activeDspMode === 'cors_unsupported') return 'Stream blocks Web Audio'
    if (activeDspMode === 'unsupported') return 'Web Audio unsupported'
    if (activeDspMode === 'wsola_fallback') return 'WSOLA Fallback Active'
    if (activeDspMode === 'signalsmith') {
      if (Math.abs(appState.fx.pitchSemitones) < 0.01) return 'Zero-Latency Bypass (0 st)'
      return appState.fx.pitchProfile === 'low'
        ? 'Signalsmith WASM · Low-Latency'
        : 'Signalsmith WASM · Max Clarity'
    }
    return activeDspMode === 'loading' ? 'Loading Signalsmith…' : 'Signalsmith Ready'
  })()

  const engineDotTone: 'ok' | 'warn' | 'idle' =
    activeDspMode === 'cors_unsupported'
      ? 'warn'
      : activeDspMode === 'idle'
        ? 'idle'
        : 'ok'

  const handleToggleRecordStudio = useCallback((): void => {
    if (isRecording) {
      showInlineToast('Stop recording before leaving Record Studio.', 'info')
      return
    }
    setRecordStudioOpen((prev) => {
      const next = !prev
      if (next) setEqOpen(false)
      return next
    })
  }, [isRecording, showInlineToast])

  return (
    <div className="app-shell">
      <TopChrome
        activeTab={activeTab}
        queueCount={appState.queue.length}
        profileLabel={profileSummary.label}
        profileReady={profileSummary.ready}
        profileNeedsSetup={profileSummary.needsSetup}
        recordStudioOpen={recordStudioOpen}
        isRecording={isRecording}
        recordingElapsed={recordingElapsed}
        onSelectTab={(tab) => setActiveTab(tab)}
        onOpenProfileModal={() => setProfileModalOpen(true)}
        onToggleRecordStudio={handleToggleRecordStudio}
        onMinimize={() => void window.singcomfy.window.minimize()}
        onMaximize={() => void window.singcomfy.window.maximize()}
        onClose={() => void window.singcomfy.window.close()}
      />
      {updateState && <UpdateBanner state={updateState} />}

      <RecorderDockPanel
        visible={recordStudioOpen && !recordedTake}
        profileModalOpen={profileModalOpen && !recordedTake}
        onOpenProfileModal={() => setProfileModalOpen(true)}
        onCloseProfileModal={() => setProfileModalOpen(false)}
        onProfileSummaryChange={setProfileSummary}
        onElapsedChange={setRecordingElapsed}
        fx={appState.fx}
        onUpdateFx={(partial) => void window.singcomfy.fx.update(partial)}
        onStepPitch={(delta) => void window.singcomfy.fx.stepPitch(delta)}
        activeTargetKind={appState.activeTarget.kind}
        outputDeviceId={appState.settings.outputDeviceId}
        outputDeviceLabel={appState.settings.outputDeviceLabel}
        songTitle={
          appState.activeTarget.kind === 'local'
            ? activeLocalTrack?.title || directStreamTitle || 'Local Track'
            : appState.browser.title || 'Sing Browser'
        }
        localVideoEl={mediaElRef.current}
        localEngine={localEngineRef.current}
        isSourcePlaying={
          appState.activeTarget.kind === 'local' ? localPlaying : appState.browser.playing
        }
        onStartPlayback={() => {
          if (appState.activeTarget.kind === 'local') {
            void localEngineRef.current?.play().catch(() => {})
          } else if (!appState.browser.playing) {
            void window.singcomfy.browser.togglePlay()
          }
        }}
        onPausePlayback={() => {
          if (appState.activeTarget.kind === 'local') {
            pauseLocalPlayback()
          } else {
            void window.singcomfy.browser.pauseAll()
          }
        }}
        onRecordingStateChange={setIsRecording}
        onTakeCompleted={(take) => setRecordedTake(take)}
        onToast={showInlineToast}
        bottomConsole={
          <SoundStudioDock
            fx={appState.fx}
            loop={activeLoop}
            hasMedia={activeHasMedia}
            wsolaFallbackActive={activeDspMode === 'wsola_fallback'}
            eqOpen={eqOpen}
            customEqPresets={appState.settings.customEqPresets}
            engineStatusText={engineStatusText}
            engineDotTone={engineDotTone}
            statusToast={statusToast}
            onToggleEq={() => setEqOpen((v) => !v)}
            onUpdateFx={(partial) => void window.singcomfy.fx.update(partial)}
            onStepPitch={(delta) => void window.singcomfy.fx.stepPitch(delta)}
            onResetAll={() => void window.singcomfy.fx.resetAll()}
            onSaveCustomEq={(name, gains) => void window.singcomfy.fx.saveCustomEq(name, gains)}
            onDeleteCustomEq={(name) => void window.singcomfy.fx.deleteCustomEq(name)}
            onSetLoopA={handleSetLoopA}
            onSetLoopB={handleSetLoopB}
            onClearLoop={handleClearLoop}
            onRevealFile={(path) => void window.singcomfy.recorder.revealFile(path)}
          />
        }
      >
        <main className="main-pane" aria-label={`${activeTab} view`}>
          {activeTab === 'sing' ? (
            <SingStageHost
              visible={activeTab === 'sing' && !recordedTake && !modalOpen}
              compact={recordStudioOpen || isRecording}
              browser={appState.browser}
              isBookmarked={isCurrentBookmarked}
              onNavigate={(q, karaoke) => {
                pauseLocalPlayback()
                void window.singcomfy.browser.navigate(q, karaoke)
              }}
              onBack={() => void window.singcomfy.browser.goBack()}
              onForward={() => void window.singcomfy.browser.goForward()}
              onReload={() => void window.singcomfy.browser.reload()}
              onToggleBookmark={() =>
                void window.singcomfy.songbook.toggleBookmark(appState.browser.url, appState.browser.title)
              }
              onResetRestored={() => {
                void window.singcomfy.fx.update({ pitchSemitones: 0, tempo: 1, vocalRemoval: 0 })
                void window.singcomfy.browser.dismissRestoredHint()
              }}
              onDismissHint={() => void window.singcomfy.browser.dismissRestoredHint()}
              onReloadAfterCrash={() => void window.singcomfy.browser.reloadAfterCrash()}
              onAddCurrentToQueue={() =>
                void window.singcomfy.queue.add({
                  kind: 'web',
                  title: appState.browser.title || 'Web Song',
                  subtitle: appState.browser.url,
                  url: appState.browser.url,
                  videoKey: appState.browser.videoKey,
                })
              }
            />
          ) : null}

          {/* Always kept mounted (toggled with hidden) so local <video> NEVER detaches or auto-pauses on tab switches */}
          <div hidden={activeTab !== 'library'}>
            <LibraryView
              tracks={appState.localTracks}
              watchedFolders={appState.settings.watchedFolders}
              memories={appState.memories}
              localBookmarks={appState.localBookmarks}
              savedStems={savedStems}
              stemModelStatus={stemModelStatus}
              separatingTrackId={separatingTrackId}
              separationProgress={separationProgress}
              activeTrack={activeLocalTrack}
              directStreamTitle={directStreamTitle}
              playing={localPlaying}
              currentTime={localTime}
              duration={localDuration}
              loop={localLoop}
              videoHostRef={videoHostRef}
              isVideoActive={localHasVideo}
              onSelectTrack={(track) => void startLocalTrack(track)}
              onSeparateTrack={(track) => void handleSeparateTrack(track)}
              onCancelSeparate={handleCancelSeparate}
              onExportStem={(track) => void handleExportStem(track)}
              onDeleteStem={(track) => void handleDeleteStem(track)}
              isLocalActive={isLocalContext}
              vocalRemoval={appState.fx.vocalRemoval}
              onSetVocalRemoval={(value) => {
                if (!isLocalContext || !activeLocalTrack) return
                void window.singcomfy.fx.update({ vocalRemoval: value })
              }}
              onToast={showInlineToast}
              onTogglePlay={() => void handleToggleLocalPlay()}
              onSeek={(sec) => {
                if (mediaElRef.current) mediaElRef.current.currentTime = sec
                setLocalTime(sec)
              }}
              onAddToQueue={(track) =>
                void window.singcomfy.queue.add({
                  kind: 'local',
                  title: track.title,
                  subtitle: track.artist || track.format,
                  trackId: track.id,
                })
              }
              onToggleBookmark={(track) =>
                void window.singcomfy.songbook.toggleLocalBookmark(
                  track.id,
                  track.title,
                  track.artist,
                  track.isVideo,
                )
              }
              onOpenFiles={() => void window.singcomfy.library.openFilesDialog()}
              onOpenDirectLink={(url) => void window.singcomfy.library.openDirectLink(url)}
              onAddFolder={() => void window.singcomfy.library.addWatchedFolder()}
              onRescan={() => void window.singcomfy.library.rescan()}
              onDropFiles={(paths) => void window.singcomfy.library.ingestPaths(paths)}
            />
          </div>

          {activeTab === 'songbook' ? (
            <SongbookView
              bookmarks={appState.bookmarks}
              localBookmarks={appState.localBookmarks}
              localTracks={appState.localTracks}
              savedRecordings={appState.savedRecordings}
              memories={appState.memories}
              onOpenBookmark={(url) => {
                pauseLocalPlayback()
                setActiveTab('sing')
                void window.singcomfy.browser.navigate(url, false)
              }}
              onRemoveBookmark={(url) => void window.singcomfy.songbook.removeBookmark(url)}
              onOpenLocalTrack={(track) => void startLocalTrack(track)}
              onRemoveLocalBookmark={(trackId) => void window.singcomfy.songbook.removeLocalBookmark(trackId)}
              onAddToQueue={(b) =>
                void window.singcomfy.queue.add({
                  kind: 'web',
                  title: b.title,
                  subtitle: b.url,
                  url: b.url,
                  videoKey: b.videoKey,
                })
              }
              onAddLocalToQueue={(track) =>
                void window.singcomfy.queue.add({
                  kind: 'local',
                  title: track.title,
                  subtitle: track.artist || track.format,
                  trackId: track.id,
                })
              }
              onPlayRecording={(filePath) => void window.singcomfy.recorder.playRecording(filePath)}
              onRevealRecording={(filePath) => void window.singcomfy.recorder.revealFile(filePath)}
              onDeleteRecording={(filePath) => void window.singcomfy.recorder.deleteRecording(filePath)}
              onExportJson={() => void window.singcomfy.songbook.exportJson()}
              onImportJson={() => void window.singcomfy.songbook.importJson()}
            />
          ) : null}

          {activeTab === 'queue' ? (
            <QueueView
              queue={appState.queue}
              onPlayItem={handlePlayQueueItem}
              onPlayNext={() => void window.singcomfy.queue.playNext()}
              onMove={(uid, dir) => void window.singcomfy.queue.move(uid, dir)}
              onRemove={(uid) => void window.singcomfy.queue.remove(uid)}
              onClear={() => void window.singcomfy.queue.clear()}
            />
          ) : null}

          {activeTab === 'settings' ? (
            <SettingsView
              settings={appState.settings}
              updateState={updateState}
              onUpdateSettings={(partial) => void window.singcomfy.settings.update(partial)}
              onSelectOutputDevice={(deviceId, label) => {
                void window.singcomfy.settings.update({
                  outputDeviceId: deviceId,
                  outputDeviceLabel: label,
                })
                void window.singcomfy.browser.setOutputDevice(deviceId, label)
              }}
              onAddWatchedFolder={() => void window.singcomfy.library.addWatchedFolder()}
              onRemoveWatchedFolder={(dir) => void window.singcomfy.library.removeWatchedFolder(dir)}
              onExportJson={() => void window.singcomfy.songbook.exportJson()}
              onImportJson={() => void window.singcomfy.songbook.importJson()}
            />
          ) : null}
        </main>
      </RecorderDockPanel>

      {recordedTake ? (
        <RecorderReviewModal
          take={recordedTake}
          onClose={() => {
            if (recordedTake.previewVideoUrl) URL.revokeObjectURL(recordedTake.previewVideoUrl)
            if (recordedTake.cameraPreviewUrl) URL.revokeObjectURL(recordedTake.cameraPreviewUrl)
            if (recordedTake.karaokePreviewUrl) URL.revokeObjectURL(recordedTake.karaokePreviewUrl)
            if (recordedTake.backdropSnapshotUrl) URL.revokeObjectURL(recordedTake.backdropSnapshotUrl)
            setRecordedTake(null)
          }}
          onToast={showInlineToast}
        />
      ) : null}
    </div>
  )
}
