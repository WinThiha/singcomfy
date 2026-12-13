import React, { useCallback, useEffect, useRef, useState } from 'react'
import brandIconUrl from '../../../build/icons/64x64.png'
import type { RecorderLayout, RecorderVideoRect } from '@shared/types'
import type { LocalAudioEngine } from '../audio/localAudioEngine'
import { formatVoiceGain, preset, startMixPlayback, styles, type ListeningMode, type StudioStyle } from '../recorder/mixEngine'
import { cameraFilter, CameraBackground, defaultCamera, looks, type CameraEffects } from '../recorder/cameraEffects'
import { RangeSlider } from './RangeSlider'
import {
  renderCompositorFrame,
  RecorderSession,
  type CompositorFrameState,
  type RecordedTake,
} from '../recorder/recorderEngine'
import { VISUALIZER_OPTIONS, type VisualizerStyle } from '../recorder/visualizers'
import { Icon } from './Icons'

interface RecorderDockPanelProps {
  visible: boolean
  activeTargetKind: 'web' | 'local'
  songTitle: string
  localVideoEl: HTMLVideoElement | null
  localEngine: LocalAudioEngine | null
  isSourcePlaying: boolean
  onStartPlayback: () => void
  onPausePlayback: () => void
  onRecordingStateChange: (recording: boolean) => void
  onTakeCompleted: (take: RecordedTake) => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error') => void
}

function fmtElapsed(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  return `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`
}

export function RecorderDockPanel({
  visible,
  activeTargetKind,
  songTitle,
  localVideoEl,
  localEngine,
  isSourcePlaying,
  onStartPlayback,
  onPausePlayback,
  onRecordingStateChange,
  onTakeCompleted,
  onToast,
}: RecorderDockPanelProps): React.ReactElement {
  const [layout, setLayout] = useState<RecorderLayout>('split')
  const [listeningMode, setListeningMode] = useState<ListeningMode>('headphones')
  const [style, setStyle] = useState<StudioStyle>('Natural')
  const [effects, setEffects] = useState(defaultCamera)
  const [personStatus, setPersonStatus] = useState('')
  const [faceStatus, setFaceStatus] = useState('')
  const [monitor, setMonitor] = useState(false)
  const [checking, setChecking] = useState(false)
  const [level, setLevel] = useState<number>()
  const [feedback, setFeedback] = useState('')
  const [background] = useState(() => new CameraBackground())
  const thumbnailStrip = useRef<HTMLDivElement>(null)
  const effectsRef = useRef(effects)
  effectsRef.current = effects
  const [visualizerStyle, setVisualizerStyle] = useState<VisualizerStyle>('bars')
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

  const previewCanvasRef = useRef<HTMLCanvasElement | null>(null)
  const backdropInputRef = useRef<HTMLInputElement | null>(null)
  const backdropMediaRef = useRef<HTMLImageElement | HTMLVideoElement | null>(null)
  const backdropUrlRef = useRef<string | null>(null)
  const cameraVideoRef = useRef<HTMLVideoElement | null>(null)
  const browserVideoRef = useRef<HTMLVideoElement | null>(null)
  const cameraStreamRef = useRef<MediaStream | null>(null)
  const micStreamRef = useRef<MediaStream | null>(null)
  const browserStreamRef = useRef<MediaStream | null>(null)
  const browserRectRef = useRef<RecorderVideoRect | null>(null)
  const meterCtxRef = useRef<AudioContext | null>(null)
  const analyserRef = useRef<AnalyserNode | null>(null)
  const visualizerBinsRef = useRef<Float32Array>(new Float32Array(28))
  const brandImgRef = useRef<HTMLImageElement | null>(null)
  const sessionRef = useRef<RecorderSession | null>(null)
  const countdownTimerRef = useRef<number | null>(null)
  const elapsedTimerRef = useRef<number | null>(null)
  const recordStartMsRef = useRef<number>(0)

  const layoutRef = useRef(layout)
  const listeningModeRef = useRef(listeningMode)
  const visualizerStyleRef = useRef(visualizerStyle)
  const showTitleRef = useRef(showTitle)
  const customTitleRef = useRef(customTitle)
  const watermarkRef = useRef(showWatermark)
  const songTitleRef = useRef(songTitle)
  const targetKindRef = useRef(activeTargetKind)
  const localVideoRef = useRef(localVideoEl)
  layoutRef.current = layout
  listeningModeRef.current = listeningMode
  visualizerStyleRef.current = visualizerStyle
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

  const needsDevices = visible || isRecording || countdown !== null
  const needsCamera = needsDevices && layout !== 'visualizer'
  const needsBrowserVideo = needsDevices && activeTargetKind === 'web' && layout === 'split'

  // Enumerate cameras & microphones when panel is active
  const refreshDevices = useCallback(async () => {
    if (!navigator.mediaDevices?.enumerateDevices) return
    try {
      const list = await navigator.mediaDevices.enumerateDevices()
      const cams = list.filter((d) => d.kind === 'videoinput')
      const audioIns = list.filter((d) => d.kind === 'audioinput')
      setCameras(cams)
      setMics(audioIns)
    } catch {
      // ignore enumeration errors
    }
  }, [])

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
        analyser.fftSize = 256
        analyser.smoothingTimeConstant = 0.72
        src.connect(analyser)
        analyserRef.current = analyser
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
    if (!monitor || listeningMode !== 'headphones' || !visible) return
    const ctx = meterCtxRef.current
    const mic = analyserRef.current
    if (!ctx || !mic) {
      setMonitor(false)
      setFeedback('Wait for a microphone signal before monitoring.')
      return
    }
    const settings = preset(style, listeningMode)
    settings.vocalVolume = (level ?? 1) * 0.6
    const handle = startMixPlayback(ctx, null, null, settings, ctx.destination, 0, undefined, mic)
    return () => handle.stop()
  }, [monitor, listeningMode, visible, style, level, selectedMicId])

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
  const trackFace = needsCamera && effects.beautify > 0
  useEffect(() => {
    if (trackPerson) return background.track('person', setPersonStatus)
  }, [background, trackPerson, selectedCameraId])
  useEffect(() => {
    if (trackFace) return background.track('face', setFaceStatus)
  }, [background, trackFace, selectedCameraId])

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
          // Bound the captured surface even when the browser fills a high-DPI monitor.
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
    if (!needsDevices) return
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
  }, [needsDevices, activeTargetKind, localEngine])

  const getFrameState = useCallback((): CompositorFrameState => {
    const isWeb = targetKindRef.current === 'web'
    const karaokeVideo = isWeb ? browserVideoRef.current : localVideoRef.current
    const karaokeCrop = isWeb ? browserRectRef.current : null
    const rawTitle = customTitleRef.current.trim() || songTitleRef.current.trim()
    const displayTitle = layoutRef.current === 'visualizer'
      ? (showTitleRef.current ? rawTitle : '')
      : rawTitle
    return {
      layout: layoutRef.current,
      showWatermark: watermarkRef.current,
      songTitle: displayTitle,
      effects: effectsRef.current,
      background,
      cameraVideo: layoutRef.current === 'visualizer' ? null : cameraVideoRef.current,
      karaokeVideo: layoutRef.current === 'split' ? karaokeVideo : null,
      karaokeCrop,
      backdropMedia: backdropMediaRef.current,
      visualizerStyle: visualizerStyleRef.current,
      visualizerBins: visualizerBinsRef.current,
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
    if (backdropUrlRef.current) {
      URL.revokeObjectURL(backdropUrlRef.current)
      backdropUrlRef.current = null
    }
    setBackdropName(null)
  }, [])

  const handleBackdropFile = useCallback((file: File | null) => {
    clearBackdrop()
    if (!file) return
    const url = URL.createObjectURL(file)
    backdropUrlRef.current = url
    setBackdropName(file.name)
    if (file.type.startsWith('video/')) {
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

  // Preview animation loop + mic meter + visualizer bins
  useEffect(() => {
    if (!needsDevices) return
    let rafId = 0
    const freqData = new Uint8Array(128)
    const timeData = new Uint8Array(128)
    let lastMeterUpdate = 0
    let lastThumbnail = 0

    const renderLoop = (now: number): void => {
      const analyser = analyserRef.current
      const bins = visualizerBinsRef.current
      if (analyser) {
        analyser.getByteFrequencyData(freqData)
        analyser.getByteTimeDomainData(timeData)
        const binCount = bins.length
        const step = Math.max(1, Math.floor(48 / binCount))
        for (let i = 0; i < binCount; i++) {
          const val = freqData[Math.min(freqData.length - 1, 2 + i * step)] / 255
          bins[i] = bins[i] * 0.65 + val * 0.35
        }
        if (now - lastMeterUpdate > 60) {
          lastMeterUpdate = now
          let sumSq = 0
          for (let i = 0; i < timeData.length; i++) {
            const v = (timeData[i] - 128) / 128
            sumSq += v * v
          }
          const rms = Math.sqrt(sumSq / timeData.length)
          setPeaking(timeData.some(v => v < 3 || v > 252))
          setMicLevel(Math.min(1, rms * 3.4))
        }
      } else {
        for (let i = 0; i < bins.length; i++) bins[i] *= 0.85
      }

      const camera = cameraVideoRef.current
      const strip = thumbnailStrip.current
      if (!sessionRef.current && strip?.offsetWidth && camera && camera.readyState >= 2 && now - lastThumbnail > 350) {
        lastThumbnail = now
        const side = Math.min(camera.videoWidth, camera.videoHeight)
        const x = (camera.videoWidth - side) / 2, y = (camera.videoHeight - side) / 2
        for (const preview of strip.querySelectorAll('canvas')) {
          preview.getContext('2d')?.drawImage(camera, x, y, side, side, 0, 0, preview.width, preview.height)
        }
      }
      const canvas = previewCanvasRef.current
      // While recording, RecorderSession blits its already-rendered frame directly to previewCanvas.
      if (canvas && visible && !sessionRef.current) {
        const ctx = canvas.getContext('2d')
        if (ctx) renderCompositorFrame(ctx, getFrameState())
      }
      rafId = requestAnimationFrame(renderLoop)
    }

    rafId = requestAnimationFrame(renderLoop)
    return () => cancelAnimationFrame(rafId)
  }, [needsDevices, visible, getFrameState])

  const beginCapture = useCallback(async () => {
    if (sessionRef.current) return
    let session: RecorderSession | undefined
    try {
      session = new RecorderSession(
        layoutRef.current,
        listeningModeRef.current,
        songTitleRef.current,
        getFrameState,
        micStreamRef.current,
        previewCanvasRef.current,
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
      onTakeCompleted({ ...take, style, checkedLevel: style === 'Raw' ? undefined : level })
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

  return (
    <div className="dock-body rec-dock" hidden={!visible}>
      <div className="seg" role="group" aria-label="Recording layout">
        <button
          type="button"
          aria-pressed={layout === 'split'}
          disabled={isRecording}
          onClick={() => setLayout('split')}
        >
          Split
        </button>
        <button
          type="button"
          aria-pressed={layout === 'camera'}
          disabled={isRecording}
          onClick={() => setLayout('camera')}
        >
          Selfie
        </button>
        <button
          type="button"
          aria-pressed={layout === 'visualizer'}
          disabled={isRecording}
          onClick={() => setLayout('visualizer')}
        >
          Audio
        </button>
      </div>

      <div className="rec-preview-wrap">
        <canvas
          ref={previewCanvasRef}
          width={270}
          height={480}
          className="rec-preview-canvas"
          aria-label="9:16 vertical recording preview"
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

      <div className="rec-meter-row" title="Microphone input level">
        <Icon name="mic" />
        <div className="rec-meter-track">
          <div
            className={`rec-meter-fill${meterPct > 82 ? ' hot' : meterPct > 55 ? ' warm' : ''}`}
            style={{ width: `${meterPct}%` }}
          />
        </div>
      </div>

      {isRecording && listeningMode === 'headphones' && (
        <div className="rec-meter-row studio-music-meter" aria-label="Backing track level">
          <span aria-hidden="true">♫</span>
          <div className="rec-meter-track">
            <div className="rec-meter-fill" style={{ width: Math.min(100, musicLevel * 100) + '%' }} />
          </div>
        </div>
      )}
      {deviceError ? <div className="rec-warn">{deviceError}</div> : null}
      {personStatus && <small role="status">{personStatus}</small>}
      {faceStatus && <small role="status">{faceStatus}</small>}

      {isRecording && monitor && <button className="btn-soft" onClick={() => setMonitor(false)}>Mute voice monitor</button>}
      <div className="rec-action-row">
        {!isRecording ? (
          <button
            type="button"
            className="btn primary rec-start-btn"
            disabled={isFinishing || checking || (countdown === null && !!(personStatus || faceStatus))}
            onClick={handleStartClick}
          >
            <Icon name="record" />
            {countdown !== null ? `Cancel (${countdown})` : 'Start Recording'}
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

      {isRecording && peaking && <div className="rec-warn">High input · move back from the mic</div>}
      <div className="rec-controls-card" hidden={isRecording}>
        <label className="rec-field">
          <span>Vocal style · editable after recording</span>
          <select className="rec-select" value={style} disabled={checking} onChange={e => setStyle(e.target.value as StudioStyle)}>
            {styles.map(name => <option key={name}>{name}</option>)}
          </select>
        </label>
        {style !== 'Raw' && <button className="btn-soft" disabled={countdown !== null}
          onClick={() => { setFeedback(''); setChecking(!checking) }}>
          {checking ? 'Cancel check' : '✦ Smart Sound Check · 5s'}
        </button>}
        {feedback && style !== 'Raw' && <small role="status">{feedback}</small>}
        {listeningMode === 'headphones' && <label className="studio-monitor">
          <input type="checkbox" checked={monitor} onChange={e => setMonitor(e.target.checked)} />
          Hear my voice · headphones only
        </label>}
        <div className="rec-field">
          <span>Listening on</span>
          <div className="seg seg-two" role="group" aria-label="Listening output mode">
            <button
              type="button"
              aria-pressed={listeningMode === 'headphones'}
              disabled={isRecording}
              onClick={() => setListeningMode('headphones')}
            >
              Headphones
            </button>
            <button
              type="button"
              aria-pressed={listeningMode === 'speakers'}
              disabled={isRecording}
              onClick={() => setListeningMode('speakers')}
            >
              Speakers
            </button>
          </div>
        </div>

        {layout !== 'visualizer' ? (
          <label className="rec-field">
            <span>Camera</span>
            <select
              className="rec-select"
              value={selectedCameraId}
              disabled={isRecording}
              onChange={(e) => setSelectedCameraId(e.target.value)}
            >
              <option value="">Default camera</option>
              {cameras.map((cam, i) => (
                <option key={cam.deviceId} value={cam.deviceId}>
                  {cam.label || `Camera ${i + 1}`}
                </option>
              ))}
            </select>
          </label>
        ) : null}

        {layout !== 'visualizer' && <details className="studio-camera">
          <summary>Camera effects · {effects.look}</summary>
          <div className="studio-looks" ref={thumbnailStrip}>
            {looks.map(look => <button type="button" key={look} aria-pressed={effects.look === look}
              onClick={() => setEffects({ ...effects, look })}>
              <canvas width={72} height={72} aria-hidden="true" style={{ filter: cameraFilter({ ...defaultCamera, look }) }} />
              {look}
            </button>)}
          </div>
          {(['strength', 'beautify', 'light'] as const).map(key => {
            const label = { strength: 'Filter strength', beautify: 'Beautify', light: 'Fill light' }[key]
            if (key === 'strength' && effects.look === 'Original') return null
            return <div className="rec-field" key={key}>
              <span>{label} · {effects[key]}%</span>
              <RangeSlider ariaLabel={label} min={0} max={100} value={effects[key]}
                onChange={value => setEffects({ ...effects, [key]: value })} />
            </div>
          })}
          {effects.beautify > 0 && <details>
            <summary>Fine-tune Beautify</summary>
            {(['smoothing', 'tone', 'lighting', 'eyes', 'glow'] as const).map(key => {
              const label = { smoothing: 'Skin smoothing', tone: 'Skin tone', lighting: 'Face lighting', eyes: 'Eye detail', glow: 'Soft glow' }[key]
              return <div className="rec-field" key={key}>
                <span>{label} · {effects[key]}%</span>
                <RangeSlider ariaLabel={label} min={0} max={100} value={effects[key]}
                  onChange={value => setEffects({ ...effects, [key]: value })} />
              </div>
            })}
          </details>}
          <label className="rec-field">Background
            <select className="rec-select" aria-label="Background" value={effects.background}
              onChange={e => setEffects({ ...effects, background: e.target.value as CameraEffects['background'] })}>
              <option>None</option><option>Blur</option><option>Replace</option>
            </select>
          </label>
          {effects.background === 'Replace' && !backdropName &&
            <small>Using blur until you choose an image or video below.</small>}
          <small>Camera effects are recorded into the video.</small>
        </details>}

        {layout === 'visualizer' ? (
          <>
            <label className="rec-field">
              <span>Visualizer</span>
              <select
                className="rec-select"
                value={visualizerStyle}
                disabled={isRecording}
                onChange={(e) => setVisualizerStyle(e.target.value as VisualizerStyle)}
              >
                {VISUALIZER_OPTIONS.map((opt) => (
                  <option key={opt.id} value={opt.id}>
                    {opt.label}
                  </option>
                ))}
              </select>
            </label>
          </>
        ) : null}
        {(layout === 'visualizer' || effects.background === 'Replace') ? (
          <>
            <div className="rec-field">
              <span>Background (optional)</span>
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
              <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                <button
                  type="button"
                  className="btn-soft"
                  style={{ flex: 1, minInlineSize: 0, justifyContent: 'center' }}
                  disabled={isRecording}
                  onClick={() => backdropInputRef.current?.click()}
                >
                  <Icon name="upload" />
                  <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {backdropName ?? 'Image or lyric video'}
                  </span>
                </button>
                {backdropName ? (
                  <button
                    type="button"
                    className="icon-btn"
                    aria-label="Clear background"
                    disabled={isRecording}
                    onClick={clearBackdrop}
                  >
                    <Icon name="close" />
                  </button>
                ) : null}
              </div>
            </div>
          </>
        ) : null}

        <label className="rec-field">
          <span>Microphone</span>
          <select
            className="rec-select"
            value={selectedMicId}
            disabled={isRecording}
            onChange={(e) => setSelectedMicId(e.target.value)}
          >
            <option value="">Default microphone</option>
            {mics.map((mic, i) => (
              <option key={mic.deviceId} value={mic.deviceId}>
                {mic.label || `Microphone ${i + 1}`}
              </option>
            ))}
          </select>
        </label>

        <div className="rec-toggles">
          {layout === 'visualizer' ? (
            <>
              <div className="switch-row">
                <span>Show title</span>
                <button
                  type="button"
                  className="switch"
                  aria-label="Show song title overlay"
                  aria-pressed={showTitle}
                  disabled={isRecording}
                  onClick={() => setShowTitle((v) => !v)}
                />
              </div>
              {showTitle ? (
                <input
                  type="text"
                  className="rec-select"
                  value={customTitle}
                  disabled={isRecording}
                  placeholder={/^(youtube|sing browser|local track)$/i.test(songTitle) ? 'Enter song title…' : songTitle}
                  aria-label="Custom song title"
                  onChange={(e) => setCustomTitle(e.target.value)}
                />
              ) : null}
            </>
          ) : null}
          <div className="switch-row">
            <span>SingComfy badge</span>
            <button
              type="button"
              className="switch"
              aria-label="Toggle SingComfy badge"
              aria-pressed={showWatermark}
              disabled={isRecording}
              onClick={() => setShowWatermark((v) => !v)}
            />
          </div>
          <div className="switch-row">
            <span>3s countdown</span>
            <button
              type="button"
              className="switch"
              aria-label="Toggle 3 second countdown"
              aria-pressed={useCountdown}
              disabled={isRecording}
              onClick={() => setUseCountdown((v) => !v)}
            />
          </div>
        </div>
      </div>

      <p className="rec-hint">
        {listeningMode === 'speakers'
          ? 'Room mode: captures your natural voice + speaker mix without double-music echo. Place the speaker behind your laptop for best clarity.'
          : 'Studio stem mode: captures isolated voice + direct backing track. Adjust voice, music, sync, and reverb after stopping.'}
      </p>
    </div>
  )
}
