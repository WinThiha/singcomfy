import React, { useCallback, useEffect, useRef, useState } from 'react'
import brandIconUrl from '../../../build/icons/64x64.png'
import type { RecorderLayout, RecorderVideoRect } from '@shared/types'
import type { LocalAudioEngine } from '../audio/localAudioEngine'
import type { ListeningMode } from '../recorder/mixEngine'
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
  const [visualizerStyle, setVisualizerStyle] = useState<VisualizerStyle>('bars')
  const [showTitle, setShowTitle] = useState(false)
  const [customTitle, setCustomTitle] = useState('')
  const [showWatermark, setShowWatermark] = useState(true)
  const [useCountdown, setUseCountdown] = useState(true)
  const [cameras, setCameras] = useState<MediaDeviceInfo[]>([])
  const [mics, setMics] = useState<MediaDeviceInfo[]>([])
  const [selectedCameraId, setSelectedCameraId] = useState('')
  const [selectedMicId, setSelectedMicId] = useState('')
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
      setMicLevel(0)
    }
  }, [needsDevices, selectedMicId, refreshDevices])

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
      localEngine?.setAudioTap((sampleRate, left, right) => {
        sessionRef.current?.pushBackingChunk(sampleRate, left, right)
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
      cameraVideo: layoutRef.current === 'visualizer' ? null : cameraVideoRef.current,
      karaokeVideo: layoutRef.current === 'split' ? karaokeVideo : null,
      karaokeCrop,
      backdropMedia: layoutRef.current === 'visualizer' ? backdropMediaRef.current : null,
      visualizerStyle: visualizerStyleRef.current,
      visualizerBins: visualizerBinsRef.current,
      timeSec: performance.now() / 1000,
      brandIcon: brandImgRef.current,
    }
  }, [])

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
          setMicLevel(Math.min(1, rms * 3.4))
        }
      } else {
        for (let i = 0; i < bins.length; i++) bins[i] *= 0.85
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
      setElapsedSec(0)
      setIsRecording(true)
      onRecordingStateChange(true)
      if (!isSourcePlaying) {
        onStartPlayback()
      }
      elapsedTimerRef.current = window.setInterval(() => {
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
      onTakeCompleted(take)
    } catch (err) {
      setIsRecording(false)
      onRecordingStateChange(false)
      onToast(err instanceof Error ? err.message : 'Failed to finish recording.', 'error')
    } finally {
      setIsFinishing(false)
    }
  }, [isFinishing, onPausePlayback, onRecordingStateChange, onTakeCompleted, onToast])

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

      {deviceError ? <div className="rec-warn">{deviceError}</div> : null}

      <div className="rec-action-row">
        {!isRecording ? (
          <button
            type="button"
            className="btn primary rec-start-btn"
            disabled={isFinishing}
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

      <div className="rec-controls-card">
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
