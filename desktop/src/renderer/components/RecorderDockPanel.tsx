import { ProfileSetup } from './ProfileSetup'
import { cameraTiming, profiles, newProfile, type CaptureSetup } from '../recorder/profiles'
import React, { useCallback, useEffect, useRef, useState } from 'react'
import brandIconUrl from '../../../build/icons/64x64.png'
import type {
  ExportAspectRatio,
  FxParams,
  PipCorner,
  RecorderLayout,
  RecorderVideoRect,
  VinylStyle,
  VisualizerPalette,
} from '@shared/types'
import type { LocalAudioEngine } from '../audio/localAudioEngine'
import { formatVoiceGain, startMixPlayback, styles, type ListeningMode, type StyleSelection } from '../recorder/mixEngine'
import { MIX_PRESETS_EVENT, isCustomStyle, loadCustomPresets, presetFromSelection, customPresetId } from '../recorder/mixPresets'
import { applyLutToThumbnail, CameraBackground, defaultCamera, looks, type CameraEffects } from '../recorder/cameraEffects'
import { RangeSlider } from './RangeSlider'
import { FocalCropPicker } from './FocalCropPicker'
import { ActiveStyleRow, StylePickerModal } from './StylePickerModal'
import {
  ASPECT_RATIO_OPTIONS,
  PIP_CORNER_OPTIONS,
  RECORDING_STYLE_OPTIONS,
  VINYL_STYLE_OPTIONS,
  getAspectDimensions,
  getCornerPipCircle,
  getFloatingCardRect,
  renderCompositorFrame,
  RecorderSession,
  type CompositorFrameState,
  type NormalizedPoint,
  type RecordedTake,
} from '../recorder/recorderEngine'
import {
  VISUALIZER_OPTIONS,
  VISUALIZER_PALETTES,
  type VisualizerStyle,
} from '../recorder/visualizers'
import {
  buildLogBandEdges,
  createSpectrumBallistics,
  mapAnalyserToLogBands,
  resetSpectrumBallistics,
  updateSpectrumBallistics,
} from '../recorder/fft'
import { Icon } from './Icons'
import { fmtSemis } from './SoundStudioDock'

export interface ProfileHeaderSummary {
  label: string
  ready: boolean
  needsSetup: boolean
}

interface RecorderDockPanelProps {
  visible: boolean
  profileModalOpen: boolean
  onOpenProfileModal: () => void
  onCloseProfileModal: () => void
  onProfileSummaryChange: (summary: ProfileHeaderSummary) => void
  onElapsedChange: (formatted: string) => void
  fx: FxParams
  onUpdateFx: (partial: Partial<FxParams>) => void
  onStepPitch: (delta: number) => void
  activeTargetKind: 'web' | 'local'
  outputDeviceId: string
  outputDeviceLabel: string
  songTitle: string
  localVideoEl: HTMLVideoElement | null
  localEngine: LocalAudioEngine | null
  isSourcePlaying: boolean
  onStartPlayback: () => void
  onPausePlayback: () => void
  onRecordingStateChange: (recording: boolean) => void
  onTakeCompleted: (take: RecordedTake) => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error') => void
  bottomConsole: React.ReactNode
  children: React.ReactNode
}

function fmtElapsed(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  return `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`
}

export function RecorderDockPanel({
  visible,
  profileModalOpen,
  onOpenProfileModal,
  onCloseProfileModal,
  onProfileSummaryChange,
  onElapsedChange,
  fx,
  onUpdateFx,
  onStepPitch,
  activeTargetKind,
  outputDeviceId,
  outputDeviceLabel,
  songTitle,
  localVideoEl,
  localEngine,
  isSourcePlaying,
  onStartPlayback,
  onPausePlayback,
  onRecordingStateChange,
  onTakeCompleted,
  onToast,
  bottomConsole,
  children,
}: RecorderDockPanelProps): React.ReactElement {
  const [layout, setLayout] = useState<RecorderLayout>('split')
  const [aspectRatio, setAspectRatio] = useState<ExportAspectRatio>('9:16')
  const [pipCorner, setPipCorner] = useState<PipCorner>('bottom-right')
  const [fallbackMode, setListeningMode] = useState<ListeningMode>('headphones')
  const [style, setStyle] = useState<StyleSelection>('Studio Pop')
  const [customPresets, setCustomPresets] = useState(loadCustomPresets)
  const [effects, setEffects] = useState(defaultCamera)
  const [fineTuneOpen, setFineTuneOpen] = useState(false)
  const [personStatus, setPersonStatus] = useState('')
  const [monitor, setMonitor] = useState(false)
  const [checking, setChecking] = useState(false)
  const [level, setLevel] = useState<number>()
  const [feedback, setFeedback] = useState('')
  const [background] = useState(() => new CameraBackground())
  const thumbnailStrip = useRef<HTMLDivElement>(null)
  const effectsRef = useRef(effects)
  effectsRef.current = effects
  const [visualizerStyle, setVisualizerStyle] = useState<VisualizerStyle>('bars')
  const [vinylStyle, setVinylStyle] = useState<VinylStyle>('classic')
  const [visualizerPalette, setVisualizerPalette] = useState<VisualizerPalette>('neon')
  const [cardPos, setCardPos] = useState<NormalizedPoint | undefined>(undefined)
  const [pipPos, setPipPos] = useState<NormalizedPoint | undefined>(undefined)
  const [backdropFocus, setBackdropFocus] = useState<NormalizedPoint>({ x: 0.5, y: 0.5 })
  const [backdropPreview, setBackdropPreview] = useState<{ url: string; type: 'image' | 'video' } | null>(null)
  const [draggingOverlay, setDraggingOverlay] = useState(false)
  const [stylePickerOpen, setStylePickerOpen] = useState(false)
  const dragOffsetRef = useRef<{ dx: number; dy: number } | null>(null)
  const [showTitle, setShowTitle] = useState(false)
  const [customTitle, setCustomTitle] = useState('')
  const [showWatermark, setShowWatermark] = useState(true)
  const [useCountdown, setUseCountdown] = useState(true)
  const [cameras, setCameras] = useState<MediaDeviceInfo[]>([])
  const [mics, setMics] = useState<MediaDeviceInfo[]>([])
  const [selectedCameraId, setSelectedCameraId] = useState('')
  const [selectedMicId, setSelectedMicId] = useState('')
  const [musicLevel, setMusicLevel] = useState(0)
  const [peaking, setPeaking] = useState(false)
  const [micLevel, setMicLevel] = useState(0)
  const [countdown, setCountdown] = useState<number | null>(null)
  const [isRecording, setIsRecording] = useState(false)
  const [isFinishing, setIsFinishing] = useState(false)
  const [elapsedSec, setElapsedSec] = useState(0)
  const [deviceError, setDeviceError] = useState<string | null>(null)
  const [backdropName, setBackdropName] = useState<string | null>(null)

  const [output, setOutput] = useState<MediaDeviceInfo>()
  const [saved, setSaved] = useState(profiles)
  const [settingUp, setSettingUp] = useState(false)
  const snapshot = useRef<CaptureSetup | undefined>(undefined)
  const previewCanvasRef = useRef<HTMLCanvasElement | null>(null)
  const backdropInputRef = useRef<HTMLInputElement | null>(null)
  const backdropMediaRef = useRef<HTMLImageElement | HTMLVideoElement | null>(null)
  const backdropFileRef = useRef<File | null>(null)
  const backdropUrlRef = useRef<string | null>(null)
  const cameraVideoRef = useRef<HTMLVideoElement | null>(null)
  const browserVideoRef = useRef<HTMLVideoElement | null>(null)
  const cameraStreamRef = useRef<MediaStream | null>(null)
  const micStreamRef = useRef<MediaStream | null>(null)
  const browserStreamRef = useRef<MediaStream | null>(null)
  const browserRectRef = useRef<RecorderVideoRect | null>(null)
  const meterCtxRef = useRef<AudioContext | null>(null)
  const analyserRef = useRef<AnalyserNode | null>(null)
  const spectrumRef = useRef(createSpectrumBallistics(28))
  const bandEdgesRef = useRef<Int32Array | null>(null)
  const brandImgRef = useRef<HTMLImageElement | null>(null)
  const sessionRef = useRef<RecorderSession | null>(null)
  const countdownTimerRef = useRef<number | null>(null)
  const elapsedTimerRef = useRef<number | null>(null)
  const recordStartMsRef = useRef<number>(0)

  const layoutRef = useRef(layout)
  const aspectRatioRef = useRef(aspectRatio)
  const pipCornerRef = useRef(pipCorner)
  const mic = micStreamRef.current?.getAudioTracks()[0]
  const cam = cameraStreamRef.current?.getVideoTracks()[0]
  const outputLabel = output?.label || (outputDeviceId ? outputDeviceLabel : 'System output')
  const route = {
    key: JSON.stringify([outputLabel, mic?.label || 'Default microphone']),
    output: outputLabel,
    mic: mic?.label || 'Default microphone',
  }
  const cameraLabel = cam?.label || cameras.find((c) => c.deviceId === selectedCameraId)?.label || selectedCameraId || 'Default camera'
  const camera = layout === 'visualizer' ? undefined : cameraLabel
  const profile = saved.rows.find(p => p.id === saved.selected)
  const listeningMode = profile?.mode ?? fallbackMode
  const setupRef = useRef({ profile, route, camera })
  setupRef.current = { profile, route, camera }
  const headphones = /headphones?|headset|earbuds?|earphones?/i.test(route.output)

  useEffect(() => {
    const reload = () => setSaved(profiles())
    window.addEventListener('recorder-profiles', reload)
    return () => window.removeEventListener('recorder-profiles', reload)
  }, [])

  useEffect(() => {
    const reloadPresets = () => {
      const next = loadCustomPresets()
      setCustomPresets(next)
      setStyle((curr) => (isCustomStyle(curr) && !next.some((p) => p.id === customPresetId(curr)) ? 'Studio Pop' : curr))
    }
    window.addEventListener(MIX_PRESETS_EVENT, reloadPresets)
    return () => window.removeEventListener(MIX_PRESETS_EVENT, reloadPresets)
  }, [])

  // Sync top-bar hardware profile pill
  useEffect(() => {
    const first = !saved.rows.length
    const ready = Boolean(profile && (profile.vocal || cameraTiming(profile, camera)))
    const label = profile
      ? `${profile.name}${profile.vocal ? ` · ${profile.vocal.ms > 0 ? '+' : ''}${Math.round(profile.vocal.ms)}ms` : ''}`
      : first
        ? 'Set up device'
        : listeningMode === 'headphones'
          ? 'Headphones'
          : 'Speakers'
    onProfileSummaryChange({ label, ready, needsSetup: first && !saved.dismissed })
  }, [saved, profile, camera, listeningMode, onProfileSummaryChange])

  useEffect(() => {
    onElapsedChange(fmtElapsed(elapsedSec))
  }, [elapsedSec, onElapsedChange])

  // Hide Chromium when fine-tune camera modal is open
  useEffect(() => {
    if (!fineTuneOpen) return
    window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: true }))
    return () => {
      window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: false }))
    }
  }, [fineTuneOpen])

  useEffect(() => {
    setMonitor(false)
    if (countdownTimerRef.current !== null) {
      window.clearInterval(countdownTimerRef.current)
      countdownTimerRef.current = null
      setCountdown(null)
    }
    if (snapshot.current && snapshot.current.profile.route.key !== route.key) snapshot.current.changed = true
  }, [route.key])

  const listeningModeRef = useRef(listeningMode)
  const visualizerStyleRef = useRef(visualizerStyle)
  const vinylStyleRef = useRef(vinylStyle)
  const visualizerPaletteRef = useRef(visualizerPalette)
  const cardPosRef = useRef(cardPos)
  const pipPosRef = useRef(pipPos)
  const backdropFocusRef = useRef(backdropFocus)
  const showTitleRef = useRef(showTitle)
  const customTitleRef = useRef(customTitle)
  const watermarkRef = useRef(showWatermark)
  const songTitleRef = useRef(songTitle)
  const targetKindRef = useRef(activeTargetKind)
  const localVideoRef = useRef(localVideoEl)
  layoutRef.current = layout
  aspectRatioRef.current = aspectRatio
  pipCornerRef.current = pipCorner
  listeningModeRef.current = listeningMode
  visualizerStyleRef.current = visualizerStyle
  vinylStyleRef.current = vinylStyle
  visualizerPaletteRef.current = visualizerPalette
  cardPosRef.current = cardPos
  pipPosRef.current = pipPos
  backdropFocusRef.current = backdropFocus
  showTitleRef.current = showTitle
  customTitleRef.current = customTitle
  watermarkRef.current = showWatermark
  songTitleRef.current = songTitle
  targetKindRef.current = activeTargetKind
  localVideoRef.current = localVideoEl

  // Preload SingComfy icon once for canvas watermark
  useEffect(() => {
    const img = new Image()
    img.src = brandIconUrl
    brandImgRef.current = img
  }, [])

  useEffect(() => {
    if (!isRecording) return
    void window.singcomfy.recorder.setRecording(true)
    return () => { void window.singcomfy.recorder.setRecording(false) }
  }, [isRecording])

  const isAudioOnlyLayout = layout === 'visualizer' || layout === 'vinyl_card'
  const needsKaraokeLayout = layout === 'split' || layout === 'floating_card' || layout === 'corner_pip'
  const studioActive = visible || isRecording || countdown !== null
  const needsDevices = studioActive || profileModalOpen
  const needsCamera = needsDevices && !isAudioOnlyLayout
  const needsBrowserVideo = studioActive && activeTargetKind === 'web' && needsKaraokeLayout

  // Enumerate cameras & microphones when panel or profile modal is active
  const refreshDevices = useCallback(async () => {
    if (!navigator.mediaDevices?.enumerateDevices) return
    try {
      const list = await navigator.mediaDevices.enumerateDevices()
      const cams = list.filter((d) => d.kind === 'videoinput')
      const audioIns = list.filter((d) => d.kind === 'audioinput')
      const audioOuts = list.filter((d) => d.kind === 'audiooutput')
      const activeOutput = (outputDeviceId ? audioOuts.find((d) => d.deviceId === outputDeviceId) : undefined)
        ?? audioOuts.find((d) => d.deviceId === 'default')
      setOutput(activeOutput)
      setCameras(cams)
      setMics(audioIns)
    } catch {
      // ignore enumeration errors
    }
  }, [outputDeviceId])

  useEffect(() => {
    if (!needsDevices) return
    void refreshDevices()
    const handler = (): void => { void refreshDevices() }
    navigator.mediaDevices?.addEventListener('devicechange', handler)
    return () => navigator.mediaDevices?.removeEventListener('devicechange', handler)
  }, [needsDevices, refreshDevices])

  // Acquire microphone + live meter analyser
  useEffect(() => {
    if (!needsDevices) return
    let cancelled = false

    const setupMic = async (): Promise<void> => {
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          audio: selectedMicId
            ? { deviceId: { ideal: selectedMicId }, echoCancellation: false, noiseSuppression: false, autoGainControl: false }
            : { echoCancellation: false, noiseSuppression: false, autoGainControl: false },
          video: false,
        })
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop())
          return
        }
        micStreamRef.current = stream
        setDeviceError(null)
        void refreshDevices()

        const ctx = new AudioContext()
        meterCtxRef.current = ctx
        const src = ctx.createMediaStreamSource(stream)
        const analyser = ctx.createAnalyser()
        analyser.fftSize = 2048
        analyser.smoothingTimeConstant = 0.25
        analyser.minDecibels = -82
        analyser.maxDecibels = -18
        src.connect(analyser)
        analyserRef.current = analyser
        bandEdgesRef.current = buildLogBandEdges(analyser.fftSize, ctx.sampleRate, 28)
      } catch {
        if (!cancelled) setDeviceError('Microphone unavailable. Check OS mic permissions.')
      }
    }

    void setupMic()
    return () => {
      cancelled = true
      analyserRef.current = null
      if (meterCtxRef.current) {
        void meterCtxRef.current.close().catch(() => {})
        meterCtxRef.current = null
      }
      if (micStreamRef.current) {
        micStreamRef.current.getTracks().forEach((t) => t.stop())
        micStreamRef.current = null
      }
      setPeaking(false)
      setMicLevel(0)
    }
  }, [needsDevices, selectedMicId, refreshDevices])

  useEffect(() => {
    setMonitor(false)
    setLevel(undefined)
    setFeedback('')
    setChecking(false)
  }, [selectedMicId, listeningMode, visible])

  useEffect(() => {
    if (!headphones || settingUp || !monitor || listeningMode !== 'headphones' || !visible) return
    const ctx = meterCtxRef.current
    const micNode = analyserRef.current
    if (!ctx || !micNode) {
      setMonitor(false)
      setFeedback('Wait for a microphone signal before monitoring.')
      return
    }
    const settings = presetFromSelection(style, listeningMode)
    settings.vocalVolume = (level ?? 1) * 0.6
    const handle = startMixPlayback(ctx, null, null, settings, ctx.destination, 0, undefined, micNode)
    return () => handle.stop()
  }, [monitor, headphones, settingUp, listeningMode, visible, style, level, selectedMicId])

  useEffect(() => {
    if (!checking || !visible) return
    const analyser = analyserRef.current
    if (!analyser) {
      setChecking(false)
      setFeedback('Select an available microphone first.')
      return
    }
    const samples = new Float32Array(analyser.fftSize)
    const start = performance.now()
    let peak = 0
    const timer = window.setInterval(() => {
      analyser.getFloatTimeDomainData(samples)
      for (const v of samples) peak = Math.max(peak, Math.abs(v))
      const remaining = 5 - Math.floor((performance.now() - start) / 1000)
      if (remaining > 0) {
        setFeedback('Sing your loudest line · ' + remaining + 's')
        return
      }
      window.clearInterval(timer)
      setChecking(false)
      if (peak < 0.025 || peak > 0.96) {
        setLevel(undefined)
        setFeedback(peak < 0.025 ? 'Very quiet. Move closer and retry.' : 'Peaking. Lower the mic input and retry.')
        return
      }
      const gain = Math.round(Math.min(1.8, 0.65 / peak) * 100)
      setLevel(gain / 100)
      setFeedback('Starting voice gain ' + formatVoiceGain(gain / 100) + '. Your original stays unchanged.')
    }, 40)
    return () => window.clearInterval(timer)
  }, [checking, visible, selectedMicId, listeningMode])

  useEffect(() => {
    thumbnailStrip.current?.querySelectorAll('canvas').forEach(c => c.getContext('2d')?.clearRect(0, 0, c.width, c.height))
  }, [selectedCameraId, needsCamera])

  const trackPerson = needsCamera && effects.background !== 'None'
  useEffect(() => {
    if (trackPerson) return background.track('person', setPersonStatus)
  }, [background, trackPerson, selectedCameraId])
  useEffect(() => () => background.dispose(), [background])

  // Acquire webcam when needed
  useEffect(() => {
    if (!needsCamera) return
    let cancelled = false
    const video = document.createElement('video')
    video.muted = true
    video.playsInline = true
    cameraVideoRef.current = video

    const setupCamera = async (): Promise<void> => {
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          video: selectedCameraId
            ? { deviceId: { ideal: selectedCameraId }, width: { ideal: 1280 }, height: { ideal: 720 } }
            : { width: { ideal: 1280 }, height: { ideal: 720 } },
          audio: false,
        })
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop())
          return
        }
        cameraStreamRef.current = stream
        video.srcObject = stream
        await video.play().catch(() => {})
        void refreshDevices()
      } catch {
        if (!cancelled) setDeviceError((prev) => prev ?? 'Camera unavailable. You can still use Audio + Visualizer mode.')
      }
    }

    void setupCamera()
    return () => {
      cancelled = true
      video.pause()
      video.srcObject = null
      if (cameraVideoRef.current === video) cameraVideoRef.current = null
      if (cameraStreamRef.current) {
        cameraStreamRef.current.getTracks().forEach((t) => t.stop())
        cameraStreamRef.current = null
      }
    }
  }, [needsCamera, selectedCameraId, refreshDevices])

  // Acquire Sing Browser video capture + normalized <video> rect when on Sing tab
  useEffect(() => {
    if (!needsBrowserVideo) return
    let cancelled = false
    const video = document.createElement('video')
    video.muted = true
    video.playsInline = true
    browserVideoRef.current = video

    const unsubRect = window.singcomfy.recorder.onBrowserVideoRect((rect) => {
      browserRectRef.current = rect
    })

    const setupBrowserCapture = async (): Promise<void> => {
      try {
        const stream = await navigator.mediaDevices.getDisplayMedia({
          video: { width: { max: 1920 }, height: { max: 1080 }, frameRate: { ideal: 30, max: 30 } },
          audio: false,
        })
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop())
          return
        }
        browserStreamRef.current = stream
        video.srcObject = stream
        await video.play().catch(() => {})
      } catch {
        // Browser capture may be unavailable if Sing view hasn't loaded yet
      }
    }

    void setupBrowserCapture()
    return () => {
      cancelled = true
      unsubRect()
      browserRectRef.current = null
      video.pause()
      video.srcObject = null
      if (browserVideoRef.current === video) browserVideoRef.current = null
      if (browserStreamRef.current) {
        browserStreamRef.current.getTracks().forEach((t) => t.stop())
        browserStreamRef.current = null
      }
    }
  }, [needsBrowserVideo])

  // Route backing audio PCM chunks whenever the Recorder panel is active so the tap is warm before t=0
  useEffect(() => {
    if (!studioActive || settingUp) return
    if (activeTargetKind === 'local') {
      localEngine?.setAudioTap((sampleRate, left, right, sourceTime, capturedAt) => {
        sessionRef.current?.pushBackingChunk(sampleRate, left, right, sourceTime, capturedAt)
      })
      return () => {
        localEngine?.setAudioTap(null)
      }
    }
    void window.singcomfy.recorder.startBrowserTap()
    const unsubAudio = window.singcomfy.recorder.onBrowserAudioChunk((chunk) => {
      sessionRef.current?.pushBrowserBackingChunk(chunk)
    })
    return () => {
      unsubAudio()
      void window.singcomfy.recorder.stopBrowserTap()
    }
  }, [studioActive, settingUp, activeTargetKind, localEngine])

  const getFrameState = useCallback((): CompositorFrameState => {
    const isWeb = targetKindRef.current === 'web'
    const currentLayout = layoutRef.current
    const isAudioOnly = currentLayout === 'visualizer' || currentLayout === 'vinyl_card'
    const wantsKaraoke = currentLayout === 'split' || currentLayout === 'floating_card' || currentLayout === 'corner_pip'
    const karaokeVideo = isWeb ? browserVideoRef.current : localVideoRef.current
    const karaokeCrop = isWeb ? browserRectRef.current : null
    const rawTitle = customTitleRef.current.trim() || songTitleRef.current.trim()
    const displayTitle = currentLayout === 'visualizer'
      ? (showTitleRef.current ? rawTitle : '')
      : rawTitle
    const spec = spectrumRef.current
    return {
      layout: currentLayout,
      aspectRatio: aspectRatioRef.current,
      pipCorner: pipCornerRef.current,
      cardPos: cardPosRef.current,
      pipPos: pipPosRef.current,
      backdropFocus: backdropFocusRef.current,
      showWatermark: watermarkRef.current,
      showTitle: currentLayout === 'visualizer' || currentLayout === 'floating_card' ? showTitleRef.current || currentLayout === 'floating_card' : true,
      songTitle: displayTitle,
      effects: effectsRef.current,
      background,
      cameraVideo: isAudioOnly ? null : cameraVideoRef.current,
      karaokeVideo: wantsKaraoke ? karaokeVideo : null,
      karaokeCrop,
      backdropMedia: backdropMediaRef.current,
      visualizerStyle: visualizerStyleRef.current,
      vinylStyle: vinylStyleRef.current,
      visualizerPalette: visualizerPaletteRef.current,
      visualizerBins: spec.bins,
      visualizerPeaks: spec.peaks,
      bassEnergy: spec.bass,
      timeSec: performance.now() / 1000,
      brandIcon: brandImgRef.current,
    }
  }, [background])

  const clearBackdrop = useCallback(() => {
    if (backdropMediaRef.current instanceof HTMLVideoElement) {
      backdropMediaRef.current.pause()
      backdropMediaRef.current.removeAttribute('src')
      backdropMediaRef.current.load()
    }
    backdropMediaRef.current = null
    backdropFileRef.current = null
    if (backdropUrlRef.current) {
      URL.revokeObjectURL(backdropUrlRef.current)
      backdropUrlRef.current = null
    }
    setBackdropName(null)
    setBackdropPreview(null)
    setBackdropFocus({ x: 0.5, y: 0.5 })
  }, [])

  const handleBackdropFile = useCallback((file: File | null) => {
    clearBackdrop()
    if (!file) return
    const url = URL.createObjectURL(file)
    backdropUrlRef.current = url
    backdropFileRef.current = file
    setBackdropName(file.name)
    const isVid = file.type.startsWith('video/')
    setBackdropPreview({ url, type: isVid ? 'video' : 'image' })
    setBackdropFocus({ x: 0.5, y: 0.5 })
    if (isVid) {
      const video = document.createElement('video')
      video.src = url
      video.muted = true
      video.loop = true
      video.playsInline = true
      void video.play().catch(() => {})
      backdropMediaRef.current = video
    } else {
      const img = new Image()
      img.src = url
      backdropMediaRef.current = img
    }
  }, [clearBackdrop])

  useEffect(() => clearBackdrop, [clearBackdrop])

  // Preview animation loop + mic meter + real 28-band log-spaced FFT spectrum with peak-hold
  useEffect(() => {
    if (!needsDevices) return
    let rafId = 0
    let freqData = new Uint8Array(1024)
    let timeData = new Uint8Array(2048)
    const rawBands = new Float32Array(28)
    let lastMeterUpdate = 0
    let lastFrameTime = performance.now()
    let lastThumbnail = 0

    const renderLoop = (now: number): void => {
      const dtSec = Math.max(0.008, Math.min(0.1, (now - lastFrameTime) / 1000))
      lastFrameTime = now
      const analyser = analyserRef.current
      const spec = spectrumRef.current
      if (analyser) {
        if (freqData.length !== analyser.frequencyBinCount) {
          freqData = new Uint8Array(analyser.frequencyBinCount)
        }
        if (timeData.length !== analyser.fftSize) {
          timeData = new Uint8Array(analyser.fftSize)
        }
        analyser.getByteFrequencyData(freqData)
        analyser.getByteTimeDomainData(timeData)
        const edges = bandEdgesRef.current ?? buildLogBandEdges(analyser.fftSize, analyser.context.sampleRate, 28)
        bandEdgesRef.current = edges
        mapAnalyserToLogBands(freqData, edges, rawBands)
        updateSpectrumBallistics(spec, rawBands, dtSec)
        if (now - lastMeterUpdate > (sessionRef.current ? 180 : 80)) {
          lastMeterUpdate = now
          let sumSq = 0
          for (let i = 0; i < timeData.length; i++) {
            const v = (timeData[i] - 128) / 128
            sumSq += v * v
          }
          const rms = Math.sqrt(sumSq / timeData.length)
          const isPeaking = timeData.some(v => v < 3 || v > 252)
          setPeaking(prev => (prev === isPeaking ? prev : isPeaking))
          setMicLevel(Math.round(Math.min(1, rms * 3.4) * 50) / 50)
        }
      } else {
        resetSpectrumBallistics(spec)
      }

      const cameraEl = cameraVideoRef.current
      const strip = thumbnailStrip.current
      if (!sessionRef.current && strip?.offsetWidth && cameraEl && cameraEl.readyState >= 2 && now - lastThumbnail > 350) {
        lastThumbnail = now
        const side = Math.min(cameraEl.videoWidth, cameraEl.videoHeight)
        const x = (cameraEl.videoWidth - side) / 2, y = (cameraEl.videoHeight - side) / 2
        const canvases = strip.querySelectorAll('canvas')
        canvases.forEach((preview, idx) => {
          const pctx = preview.getContext('2d', { willReadFrequently: true })
          if (!pctx) return
          pctx.drawImage(cameraEl, x, y, side, side, 0, 0, preview.width, preview.height)
          const look = looks[idx]
          if (look) applyLutToThumbnail(pctx, look, 0.85)
        })
      }
      const canvas = previewCanvasRef.current
      if (canvas && studioActive && !sessionRef.current) {
        const ctx = canvas.getContext('2d')
        if (ctx) renderCompositorFrame(ctx, getFrameState())
      }
      rafId = requestAnimationFrame(renderLoop)
    }

    rafId = requestAnimationFrame(renderLoop)
    return () => cancelAnimationFrame(rafId)
  }, [needsDevices, studioActive, getFrameState])

  const beginCapture = useCallback(async () => {
    if (sessionRef.current) return
    let session: RecorderSession | undefined
    try {
      const setup = setupRef.current
      snapshot.current = { profile: setup.profile ?? newProfile(setup.route, listeningModeRef.current), camera: setup.camera, changed: false }
      session = new RecorderSession(
        layoutRef.current,
        listeningModeRef.current,
        customTitleRef.current.trim() || songTitleRef.current,
        getFrameState,
        micStreamRef.current,
        previewCanvasRef.current,
        outputDeviceId,
        aspectRatioRef.current,
      )
      sessionRef.current = session
      await session.start()
      if (sessionRef.current !== session) return
      recordStartMsRef.current = performance.now()
      setMusicLevel(0)
      setElapsedSec(0)
      setIsRecording(true)
      onRecordingStateChange(true)
      if (!isSourcePlaying) {
        onStartPlayback()
      }
      elapsedTimerRef.current = window.setInterval(() => {
        setMusicLevel(sessionRef.current?.readBackingLevel() ?? 0)
        setElapsedSec((performance.now() - recordStartMsRef.current) / 1000)
      }, 250)
    } catch (err) {
      if (session && sessionRef.current !== session) return
      sessionRef.current = null
      onToast(err instanceof Error ? err.message : 'Could not start recording.', 'error')
    }
  }, [getFrameState, isSourcePlaying, onRecordingStateChange, onStartPlayback, onToast])

  const handleStartClick = useCallback(() => {
    if (isRecording || isFinishing) return
    if (countdown !== null) {
      if (countdownTimerRef.current !== null) window.clearInterval(countdownTimerRef.current)
      countdownTimerRef.current = null
      setCountdown(null)
      return
    }
    if (!useCountdown) {
      void beginCapture()
      return
    }
    let remaining = 3
    setCountdown(remaining)
    countdownTimerRef.current = window.setInterval(() => {
      remaining -= 1
      if (remaining <= 0) {
        if (countdownTimerRef.current !== null) window.clearInterval(countdownTimerRef.current)
        countdownTimerRef.current = null
        setCountdown(null)
        void beginCapture()
      } else {
        setCountdown(remaining)
      }
    }, 1000)
  }, [isRecording, isFinishing, countdown, useCountdown, beginCapture])

  const handleStopClick = useCallback(async () => {
    if (!sessionRef.current || isFinishing) return
    setIsFinishing(true)
    if (elapsedTimerRef.current !== null) {
      window.clearInterval(elapsedTimerRef.current)
      elapsedTimerRef.current = null
    }
    onPausePlayback()
    const session = sessionRef.current
    sessionRef.current = null
    try {
      const take = await session.stop()
      setIsRecording(false)
      onRecordingStateChange(false)
      const bFile = backdropFileRef.current
      const backdropSnapshotUrl = bFile ? URL.createObjectURL(bFile) : undefined
      const backdropSnapshotType = bFile ? (bFile.type.startsWith('video/') ? 'video' as const : 'image' as const) : undefined
      onTakeCompleted({
        ...take,
        backdropSnapshotUrl,
        backdropSnapshotType,
        setup: snapshot.current && { ...snapshot.current },
        style,
        checkedLevel: style === 'Raw' ? undefined : level,
      })
    } catch (err) {
      setIsRecording(false)
      onRecordingStateChange(false)
      onToast(err instanceof Error ? err.message : 'Failed to finish recording.', 'error')
    } finally {
      setIsFinishing(false)
    }
  }, [isFinishing, onPausePlayback, onRecordingStateChange, onTakeCompleted, onToast, style, level])

  useEffect(() => {
    return () => {
      if (countdownTimerRef.current !== null) window.clearInterval(countdownTimerRef.current)
      if (elapsedTimerRef.current !== null) window.clearInterval(elapsedTimerRef.current)
      if (sessionRef.current) {
        sessionRef.current.cancel()
        sessionRef.current = null
        onRecordingStateChange(false)
      }
    }
  }, [onRecordingStateChange])

  const meterPct = Math.round(micLevel * 100)
  const musicPct = Math.min(100, Math.round(musicLevel * 100))
  const vocalPct = Math.round(fx.vocalRemoval * 100)
  const isLiveOrCounting = isRecording || countdown !== null
  const canDragOverlay = layout === 'floating_card' || layout === 'corner_pip'

  const handlePreviewPointerDown = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!canDragOverlay) return
    const rect = e.currentTarget.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return
    const dims = getAspectDimensions(aspectRatio)
    const px = ((e.clientX - rect.left) / rect.width) * dims.width
    const py = ((e.clientY - rect.top) / rect.height) * dims.height
    if (layout === 'floating_card') {
      const card = getFloatingCardRect(dims.width, dims.height, showWatermark, cardPos)
      if (px < card.x || px > card.x + card.w || py < card.y || py > card.y + card.h) return
      dragOffsetRef.current = { dx: px - (card.x + card.w / 2), dy: py - (card.y + card.h / 2) }
    } else {
      const pip = getCornerPipCircle(dims.width, dims.height, showWatermark, pipCorner, pipPos)
      if (Math.hypot(px - pip.cx, py - pip.cy) > pip.r * 1.15) return
      dragOffsetRef.current = { dx: px - pip.cx, dy: py - pip.cy }
    }
    e.currentTarget.setPointerCapture(e.pointerId)
    setDraggingOverlay(true)
  }

  const handlePreviewPointerMove = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (!draggingOverlay || !dragOffsetRef.current) return
    const rect = e.currentTarget.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return
    const dims = getAspectDimensions(aspectRatio)
    const px = ((e.clientX - rect.left) / rect.width) * dims.width - dragOffsetRef.current.dx
    const py = ((e.clientY - rect.top) / rect.height) * dims.height - dragOffsetRef.current.dy
    const next = {
      x: Math.max(0.05, Math.min(0.95, px / dims.width)),
      y: Math.max(0.05, Math.min(0.95, py / dims.height)),
    }
    if (layout === 'floating_card') setCardPos(next)
    else setPipPos(next)
  }

  const handlePreviewPointerUp = (e: React.PointerEvent<HTMLCanvasElement>) => {
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId)
    }
    dragOffsetRef.current = null
    setDraggingOverlay(false)
  }

  return (
    <div className="studio-workspace">
      <div className="studio-stage-row">
        {children}

        {studioActive ? (() => {
          const aspectDims = ASPECT_RATIO_OPTIONS.find((a) => a.id === aspectRatio) ?? ASPECT_RATIO_OPTIONS[0]
          const previewScale = Math.min(360 / aspectDims.width, 480 / aspectDims.height)
          const previewW = Math.round(aspectDims.width * previewScale)
          const previewH = Math.round(aspectDims.height * previewScale)
          return (
          <aside className="rec-preview-pane" aria-label="Live recording preview">
            <div className="rec-preview-header stacked">
              <div className="rec-style-strip" role="group" aria-label="Recording style">
                {RECORDING_STYLE_OPTIONS.map((opt) => (
                  <button
                    key={opt.id}
                    type="button"
                    className="rec-style-chip"
                    aria-pressed={layout === opt.id}
                    disabled={isLiveOrCounting}
                    title={opt.label}
                    onClick={() => setLayout(opt.id)}
                  >
                    {opt.short}
                  </button>
                ))}
              </div>
              <div className="rec-aspect-row">
                <div className="rec-aspect-strip" role="group" aria-label="Export aspect ratio">
                  {ASPECT_RATIO_OPTIONS.map((opt) => (
                    <button
                      key={opt.id}
                      type="button"
                      className="rec-mini-seg"
                      aria-pressed={aspectRatio === opt.id}
                      disabled={isLiveOrCounting}
                      onClick={() => setAspectRatio(opt.id)}
                    >
                      {opt.label}
                    </button>
                  ))}
                </div>
                {layout === 'corner_pip' ? (
                  <div className="rec-corner-strip" role="group" aria-label="PiP corner">
                    {PIP_CORNER_OPTIONS.map((opt) => (
                      <button
                        key={opt.id}
                        type="button"
                        className="rec-mini-seg"
                        aria-pressed={!pipPos && pipCorner === opt.id}
                        disabled={isLiveOrCounting}
                        onClick={() => { setPipPos(undefined); setPipCorner(opt.id) }}
                      >
                        {opt.label}
                      </button>
                    ))}
                    {pipPos ? (
                      <button
                        type="button"
                        className="rec-mini-seg"
                        onClick={() => setPipPos(undefined)}
                        title="Snap PiP back to corner"
                      >
                        Reset
                      </button>
                    ) : null}
                  </div>
                ) : layout === 'floating_card' && cardPos ? (
                  <button
                    type="button"
                    className="rec-mini-seg"
                    onClick={() => setCardPos(undefined)}
                    title="Reset Floating Card position"
                  >
                    Reset card
                  </button>
                ) : (
                  <span className="rec-preview-status mono">
                    {isRecording ? `REC ${fmtElapsed(elapsedSec)}` : `${aspectDims.width}×${aspectDims.height}`}
                  </span>
                )}
              </div>
            </div>

            <div className="rec-preview-stage">
              <div
                className="rec-preview-wrap"
                style={{ aspectRatio: `${aspectDims.width} / ${aspectDims.height}` }}
              >
                <canvas
                  ref={previewCanvasRef}
                  width={previewW}
                  height={previewH}
                  className={`rec-preview-canvas${canDragOverlay ? ' draggable' : ''}${draggingOverlay ? ' dragging' : ''}`}
                  aria-label={`${aspectRatio} live recording preview`}
                  title={canDragOverlay ? `Drag to reposition ${layout === 'floating_card' ? 'card' : 'PiP circle'}` : undefined}
                  onPointerDown={handlePreviewPointerDown}
                  onPointerMove={handlePreviewPointerMove}
                  onPointerUp={handlePreviewPointerUp}
                  onPointerCancel={handlePreviewPointerUp}
                />
                {isRecording ? (
                  <span className="rec-live-pill">
                    <span className="rec-dot" />
                    REC {fmtElapsed(elapsedSec)}
                  </span>
                ) : null}
                {countdown !== null ? (
                  <div className="rec-countdown-overlay" aria-live="assertive">
                    <span>{countdown}</span>
                  </div>
                ) : null}
              </div>

              <div className="rec-vmeters" aria-label="Audio input and backing meters">
                <div className="rec-vmeter" title="Microphone input level">
                  <div className="rec-vtrack">
                    <div
                      className={`rec-vfill${meterPct > 82 ? ' hot' : meterPct > 55 ? ' warm' : ''}`}
                      style={{ height: `${meterPct}%` }}
                    />
                  </div>
                  <span className="mono">MIC</span>
                </div>
                <div className="rec-vmeter" title="Backing track level">
                  <div className="rec-vtrack">
                    <div
                      className="rec-vfill music"
                      style={{ height: `${isRecording && listeningMode === 'headphones' ? musicPct : 0}%` }}
                    />
                  </div>
                  <span className="mono">MUS</span>
                </div>
              </div>
            </div>

            {(deviceError || personStatus) ? (
              <div className="rec-preview-notices">
                {deviceError ? <div className="rec-warn">{deviceError}</div> : null}
                {personStatus ? <small role="status">{personStatus}</small> : null}
              </div>
            ) : null}
          </aside>
          )
        })() : null}
      </div>

      {studioActive ? (
        isLiveOrCounting ? (
          <section className="rec-live-bar" aria-label="Live recording controls">
            <div className="rec-live-left">
              <span className="rec-live-badge mono">
                <span className="rec-dot" />
                {countdown !== null ? `STARTING IN ${countdown}` : `REC ${fmtElapsed(elapsedSec)}`}
              </span>

              <div className="rec-live-meters">
                <div className="rec-meter-row compact" title="Microphone input level">
                  <span className="mono rec-meter-tag">MIC</span>
                  <div className="rec-meter-track">
                    <div
                      className={`rec-meter-fill${meterPct > 82 ? ' hot' : meterPct > 55 ? ' warm' : ''}`}
                      style={{ width: `${meterPct}%` }}
                    />
                  </div>
                </div>
                {listeningMode === 'headphones' ? (
                  <div className="rec-meter-row compact studio-music-meter" title="Backing track level">
                    <span className="mono rec-meter-tag">MUS</span>
                    <div className="rec-meter-track">
                      <div className="rec-meter-fill" style={{ width: `${musicPct}%` }} />
                    </div>
                  </div>
                ) : null}
              </div>

              <div className="rec-live-key" role="group" aria-label="Live key transpose" style={{ display: 'inline-flex', alignItems: 'center', gap: 2 }}>
                <button
                  type="button"
                  className="mini-chip mono"
                  title="Lower key by 1 semitone"
                  onClick={() => onStepPitch(-1)}
                >
                  −
                </button>
                <button
                  type="button"
                  className="badge key mono"
                  title="Reset key to 0"
                  onClick={() => onUpdateFx({ pitchSemitones: 0 })}
                >
                  KEY {fmtSemis(fx.pitchSemitones)}
                </button>
                <button
                  type="button"
                  className="mini-chip mono"
                  title="Raise key by 1 semitone"
                  onClick={() => onStepPitch(1)}
                >
                  +
                </button>
              </div>
              <button
                type="button"
                className="mini-chip mono"
                aria-pressed={vocalPct > 5}
                title="Toggle vocal removal"
                onClick={() => onUpdateFx({ vocalRemoval: fx.vocalRemoval > 0.05 ? 0 : 0.85 })}
              >
                Vocal {vocalPct === 0 ? 'Off' : `${vocalPct}%`}
              </button>
              {isRecording && peaking ? (
                <span className="rec-warn compact">High input · move back</span>
              ) : null}
            </div>

            <div className="rec-live-right">
              {isRecording && listeningMode === 'headphones' && headphones ? (
                <button
                  type="button"
                  className="btn-soft"
                  aria-pressed={monitor}
                  onClick={() => setMonitor((v) => !v)}
                >
                  {monitor ? 'Mute monitor' : 'Monitor off'}
                </button>
              ) : null}
              {countdown !== null ? (
                <button type="button" className="btn-soft" onClick={handleStartClick}>
                  Cancel ({countdown})
                </button>
              ) : (
                <button
                  type="button"
                  className="btn danger rec-stop-btn"
                  disabled={isFinishing}
                  onClick={() => void handleStopClick()}
                >
                  <Icon name="stop" />
                  {isFinishing ? 'Finishing…' : `Stop (${fmtElapsed(elapsedSec)})`}
                </button>
              )}
            </div>
          </section>
        ) : (
          <section className="rec-rack" aria-label="Record Studio setup">
            {/* Card 1: Audio & Device Profile */}
            <div className="rack-card">
              <div className="rack-card-head">
                <span className="rack-label">1 · Audio &amp; Profile</span>
                <button type="button" className="mini-chip profile-cal-btn" onClick={onOpenProfileModal}>
                  {profile ? 'Calibrate' : 'Set up'}
                </button>
              </div>

              <button
                type="button"
                className={`rack-profile-banner${profile ? ' active' : ''}`}
                onClick={onOpenProfileModal}
                title="Switch or calibrate device profile"
              >
                <span className="rack-profile-name">
                  {profile ? `${profile.name} · ${profile.mode}` : `No profile · ${listeningMode}`}
                </span>
                <span className="rack-profile-meta mono">
                  {profile?.vocal
                    ? `${profile.vocal.ms > 0 ? '+' : ''}${Math.round(profile.vocal.ms)} ms`
                    : 'Unchecked'}
                </span>
              </button>

              <div className="rack-two-col">
                <select
                  className="rec-select"
                  aria-label="Microphone"
                  value={selectedMicId}
                  onChange={(e) => setSelectedMicId(e.target.value)}
                >
                  <option value="">Default mic</option>
                  {mics.map((m, i) => (
                    <option key={m.deviceId} value={m.deviceId}>
                      {m.label || `Mic ${i + 1}`}
                    </option>
                  ))}
                </select>
                <select
                  className="rec-select"
                  aria-label="Vocal style"
                  value={style}
                  disabled={checking}
                  onChange={(e) => setStyle(e.target.value as StyleSelection)}
                >
                  {customPresets.length > 0 ? (
                    <>
                      <optgroup label="My Presets">
                        {customPresets.map((p) => (
                          <option key={p.id} value={`custom:${p.id}`}>
                            ★ {p.name}
                          </option>
                        ))}
                      </optgroup>
                      <optgroup label="Built-in">
                        {styles.map((name) => <option key={name} value={name}>{name}</option>)}
                      </optgroup>
                    </>
                  ) : (
                    styles.map((name) => <option key={name} value={name}>{name}</option>)
                  )}
                </select>
              </div>

              <div className="rack-footer-row">
                {style !== 'Raw' ? (
                  <button
                    type="button"
                    className={`mini-chip${checking ? ' active' : ''}`}
                    onClick={() => { setFeedback(''); setChecking(!checking) }}
                  >
                    {checking ? 'Cancel check' : '✦ Sound Check · 5s'}
                  </button>
                ) : (
                  <span className="rack-subtle">Raw vocal stem</span>
                )}
                {listeningMode === 'headphones' ? (
                  <label className="studio-monitor compact">
                    <input
                      type="checkbox"
                      disabled={!headphones || settingUp}
                      checked={monitor}
                      onChange={e => setMonitor(e.target.checked)}
                    />
                    Monitor
                  </label>
                ) : (
                  <span className="rack-subtle">Room mode</span>
                )}
              </div>
              {feedback && style !== 'Raw' ? (
                <small className="rack-feedback" role="status">{feedback}</small>
              ) : null}
            </div>

            {/* Card 2: Camera & Look (or Audio Visualizer / Vinyl when in Audio layout) */}
            <div className="rack-card">
              {!isAudioOnlyLayout ? (
                <>
                  <div className="rack-card-head">
                    <span className="rack-label">2 · Camera &amp; Look</span>
                    <select
                      className="rec-select compact"
                      aria-label="Camera"
                      value={selectedCameraId}
                      onChange={(e) => setSelectedCameraId(e.target.value)}
                    >
                      <option value="">Default camera</option>
                      {cameras.map((c, i) => (
                        <option key={c.deviceId} value={c.deviceId}>
                          {c.label || `Camera ${i + 1}`}
                        </option>
                      ))}
                    </select>
                  </div>

                  <div className="studio-looks compact" ref={thumbnailStrip}>
                    {looks.map(look => (
                      <button
                        type="button"
                        key={look}
                        aria-pressed={effects.look === look}
                        onClick={() => setEffects({ ...effects, look })}
                      >
                        <canvas
                          width={64}
                          height={64}
                          aria-hidden="true"
                        />
                        <span>{look}</span>
                      </button>
                    ))}
                  </div>

                  <div className="rack-cam-controls">
                    <div className="rack-slider-pair">
                      <label className="rack-mini-slider">
                        <span>Light <strong className="mono">{effects.light}%</strong></span>
                        <RangeSlider
                          ariaLabel="Fill light"
                          min={0}
                          max={100}
                          value={effects.light}
                          onChange={value => setEffects({ ...effects, light: value })}
                        />
                      </label>
                      {effects.look !== 'Original' ? (
                        <label className="rack-mini-slider">
                          <span>Filter <strong className="mono">{effects.strength}%</strong></span>
                          <RangeSlider
                            ariaLabel="Filter strength"
                            min={0}
                            max={100}
                            value={effects.strength}
                            onChange={value => setEffects({ ...effects, strength: value })}
                          />
                        </label>
                      ) : null}
                    </div>

                    <div className="rack-footer-row">
                      <select
                        className="rec-select compact"
                        aria-label="Background effect"
                        value={effects.background}
                        onChange={e => setEffects({ ...effects, background: e.target.value as CameraEffects['background'] })}
                      >
                        <option value="None">BG: None</option>
                        <option value="Blur">BG: Blur</option>
                        <option value="Replace">BG: Replace</option>
                      </select>

                      {effects.background === 'Replace' ? (
                        <button
                          type="button"
                          className="mini-chip"
                          onClick={() => backdropInputRef.current?.click()}
                          title={backdropName ?? 'Choose background image or video'}
                        >
                          <Icon name="upload" />
                          {backdropName ? 'Change BG' : 'Pick BG'}
                        </button>
                      ) : null}

                      {effects.look !== 'Original' ? (
                        <button
                          type="button"
                          className="mini-chip"
                          onClick={() => setFineTuneOpen(true)}
                        >
                          Fine-tune…
                        </button>
                      ) : null}
                    </div>
                    <div className="rec-palette-row" role="group" aria-label="Accent color palette">
                      <span className="rack-subtle">Accent</span>
                      <div className="rec-palette-swatches">
                        {VISUALIZER_PALETTES.map((pal) => (
                          <button
                            key={pal.id}
                            type="button"
                            className="rec-palette-dot"
                            aria-label={`${pal.label} palette`}
                            aria-pressed={visualizerPalette === pal.id}
                            title={pal.label}
                            style={{ background: pal.swatch }}
                            onClick={() => setVisualizerPalette(pal.id)}
                          />
                        ))}
                      </div>
                    </div>
                  </div>
                </>
              ) : (
                <>
                  <div className="rack-card-head">
                    <span className="rack-label">
                      {layout === 'vinyl_card' ? '2 · Vinyl Card & Cover' : '2 · Audio Visualizer'}
                    </span>
                    <div className="rec-palette-swatches" role="group" aria-label="Visualizer palette">
                      {VISUALIZER_PALETTES.map((pal) => (
                        <button
                          key={pal.id}
                          type="button"
                          className="rec-palette-dot"
                          aria-label={`${pal.label} palette`}
                          aria-pressed={visualizerPalette === pal.id}
                          title={pal.label}
                          style={{ background: pal.swatch }}
                          onClick={() => setVisualizerPalette(pal.id)}
                        />
                      ))}
                    </div>
                  </div>

                  {layout === 'visualizer' ? (
                    <ActiveStyleRow
                      kind="viz"
                      value={visualizerStyle}
                      palette={visualizerPalette}
                      onOpen={() => setStylePickerOpen(true)}
                    />
                  ) : layout === 'vinyl_card' ? (
                    <ActiveStyleRow
                      kind="vinyl"
                      value={vinylStyle}
                      palette={visualizerPalette}
                      onOpen={() => setStylePickerOpen(true)}
                    />
                  ) : null}

                  <div className="rack-upload-inline">
                    <button
                      type="button"
                      className="btn-soft"
                      style={{ flex: 1, minInlineSize: 0, justifyContent: 'center' }}
                      onClick={() => backdropInputRef.current?.click()}
                    >
                      <Icon name="upload" />
                      <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {backdropName ?? (layout === 'vinyl_card' ? 'Cover art / loop' : 'Backdrop')}
                      </span>
                    </button>
                    {backdropName ? (
                      <button
                        type="button"
                        className="icon-btn"
                        aria-label="Clear background"
                        onClick={clearBackdrop}
                      >
                        <Icon name="close" />
                      </button>
                    ) : null}
                  </div>
                  {backdropPreview ? (
                    <FocalCropPicker
                      mediaUrl={backdropPreview.url}
                      mediaType={backdropPreview.type}
                      focus={backdropFocus}
                      onChange={setBackdropFocus}
                      label={layout === 'vinyl_card' ? 'Cover Focal Point' : 'Backdrop Focal Point'}
                    />
                  ) : null}

                  <div className="rack-footer-row">
                    <div className="switch-row compact">
                      <span>{layout === 'vinyl_card' ? 'Title' : 'Show title'}</span>
                      <button
                        type="button"
                        className="switch"
                        aria-label="Show song title overlay"
                        aria-pressed={layout === 'vinyl_card' ? true : showTitle}
                        disabled={layout === 'vinyl_card'}
                        onClick={() => setShowTitle((v) => !v)}
                      />
                    </div>
                    {(showTitle || layout === 'vinyl_card') ? (
                      <input
                        type="text"
                        className="rec-select compact"
                        value={customTitle}
                        placeholder={/^(youtube|sing browser|local track)$/i.test(songTitle) ? 'Song title…' : songTitle}
                        aria-label="Custom song title"
                        onChange={(e) => setCustomTitle(e.target.value)}
                      />
                    ) : null}
                  </div>
                </>
              )}

              <input
                ref={backdropInputRef}
                type="file"
                accept="image/*,video/*"
                hidden
                onChange={(e) => {
                  handleBackdropFile(e.target.files?.[0] ?? null)
                  e.currentTarget.value = ''
                }}
              />
            </div>

            {/* Card 3: Capture & Quick Performance */}
            <div className="rack-card rack-card-capture">
              <div className="rack-card-head">
                <span className="rack-label">3 · Capture &amp; Key</span>
                <span className="rack-subtle mono">
                  {activeTargetKind === 'local' ? 'Local' : 'Web'}
                </span>
              </div>

              <div className="rack-fx-quick">
                <div className="rack-key-stepper">
                  <button
                    type="button"
                    className="console-step"
                    aria-label="Lower key"
                    onClick={() => onStepPitch(-1)}
                  >
                    <Icon name="minus" />
                  </button>
                  <button
                    type="button"
                    className={`console-key-val mono${Math.abs(fx.pitchSemitones) > 0.01 ? ' shifted' : ''}`}
                    title="Click to reset key"
                    onClick={() => onUpdateFx({ pitchSemitones: 0 })}
                  >
                    {fmtSemis(fx.pitchSemitones)} st
                  </button>
                  <button
                    type="button"
                    className="console-step"
                    aria-label="Raise key"
                    onClick={() => onStepPitch(1)}
                  >
                    <Icon name="plus" />
                  </button>
                </div>

                <button
                  type="button"
                  className="mini-chip mono"
                  aria-pressed={vocalPct > 5}
                  onClick={() => onUpdateFx({ vocalRemoval: fx.vocalRemoval > 0.05 ? 0 : 0.85 })}
                >
                  Vocal {vocalPct === 0 ? 'Off' : `${vocalPct}%`}
                </button>
              </div>

              <div className="rack-toggles-inline">
                <div className="switch-row compact">
                  <span>3s countdown</span>
                  <button
                    type="button"
                    className="switch"
                    aria-label="Toggle 3 second countdown"
                    aria-pressed={useCountdown}
                    onClick={() => setUseCountdown((v) => !v)}
                  />
                </div>
                <div className="switch-row compact">
                  <span>Badge</span>
                  <button
                    type="button"
                    className="switch"
                    aria-label="Toggle SingComfy badge"
                    aria-pressed={showWatermark}
                    onClick={() => setShowWatermark((v) => !v)}
                  />
                </div>
              </div>

              <button
                type="button"
                className="btn primary rec-start-btn"
                disabled={settingUp || isFinishing || checking || !!personStatus}
                onClick={handleStartClick}
              >
                <Icon name="record" />
                Start Recording
              </button>
            </div>
          </section>
        )
      ) : (
        bottomConsole
      )}

      {/* Centered Device Profile & Calibration Modal */}
      <ProfileSetup
        open={profileModalOpen && !isLiveOrCounting}
        onClose={onCloseProfileModal}
        route={route}
        camera={camera}
        mode={listeningMode}
        setMode={setListeningMode}
        begin={() => { setMonitor(false); onPausePlayback(); setSettingUp(true) }}
        end={() => setSettingUp(false)}
        session={(video, mode) => {
          const format = video ? 'camera' : 'visualizer'
          return new RecorderSession(format, mode, 'Timing check', () => ({
            ...getFrameState(), layout: format, karaokeVideo: null, cameraVideo: video ? cameraVideoRef.current : null,
          }), micStreamRef.current, previewCanvasRef.current, outputDeviceId)
        }}
      />

      {/* Centered Camera Fine-Tune Modal */}
      {fineTuneOpen ? (
        <div
          className="rec-review-backdrop"
          role="dialog"
          aria-modal="true"
          aria-label="Fine-tune camera effects"
          onMouseDown={(e) => {
            if (e.target === e.currentTarget) setFineTuneOpen(false)
          }}
        >
          <div className="camera-finetune-modal">
            <div className="profile-modal-head">
              <div>
                <h3>Camera Effects · {effects.look}</h3>
                <p className="profile-modal-route">Camera effects are baked directly into recorded video.</p>
              </div>
              <button
                type="button"
                className="icon-btn bordered"
                onClick={() => setFineTuneOpen(false)}
                aria-label="Close camera fine-tune"
              >
                <Icon name="close" />
              </button>
            </div>
            <div className="camera-finetune-body">
              {effects.look !== 'Original' ? (
                <div className="rec-field">
                  <span>Filter strength · {effects.strength}%</span>
                  <RangeSlider
                    ariaLabel="Filter strength"
                    min={0}
                    max={100}
                    value={effects.strength}
                    onChange={value => setEffects({ ...effects, strength: value })}
                  />
                </div>
              ) : null}
              <div className="profile-wizard-actions" style={{ justifyContent: 'flex-end' }}>
                <button
                  type="button"
                  className="btn-soft"
                  onClick={() => setEffects({ ...defaultCamera })}
                >
                  Reset camera
                </button>
                <button
                  type="button"
                  className="btn-primary"
                  onClick={() => setFineTuneOpen(false)}
                >
                  Done
                </button>
              </div>
            </div>
          </div>
        </div>
      ) : null}

      <StylePickerModal
        open={stylePickerOpen && (layout === 'vinyl_card' || layout === 'visualizer')}
        kind={layout === 'vinyl_card' ? 'vinyl' : 'viz'}
        value={layout === 'vinyl_card' ? vinylStyle : visualizerStyle}
        palette={visualizerPalette}
        songTitle={customTitle.trim() || songTitle}
        backdropMedia={backdropMediaRef.current}
        backdropFocus={backdropFocus}
        onChange={(id) => {
          if (layout === 'vinyl_card') setVinylStyle(id)
          else setVisualizerStyle(id)
        }}
        onPaletteChange={setVisualizerPalette}
        onClose={() => setStylePickerOpen(false)}
      />
    </div>
  )
}
