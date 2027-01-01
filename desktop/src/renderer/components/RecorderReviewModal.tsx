import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import brandIconUrl from '../../../build/icons/64x64.png'
import type { ExportAspectRatio, PipCorner, RecorderLayout, VinylStyle, VisualizerPalette } from '@shared/types'
import {
  createAudioBufferFromStem,
  createReverbBank,
  preset,
  startMixPlayback,
  type LiveMixHandle,
  type MixSettings,
  type ReverbBank,
} from '../recorder/mixEngine'
import { applyCustomPreset, suggest } from '../recorder/smartMix'
import { findCustomPreset, isBuiltInStyle, isCustomStyle } from '../recorder/mixPresets'
import {
  ASPECT_RATIO_OPTIONS,
  PIP_CORNER_OPTIONS,
  RECORDING_STYLE_OPTIONS,
  exportRecordedTake,
  getAspectDimensions,
  getCornerPipCircle,
  getFloatingCardRect,
  isSameOutputConfig,
  renderCompositorFrame,
  type CameraEffectsSnapshot,
  type OutputStyleConfig,
  type RecordedTake,
} from '../recorder/recorderEngine'
import { CameraBackground, defaultCamera, looks, type CameraEffects, type CameraLook } from '../recorder/cameraEffects'
import { VISUALIZER_PALETTES, type VisualizerStyle } from '../recorder/visualizers'
import { OfflineSpectrumAnalyzer } from '../recorder/fft'
import { cameraTiming } from '../recorder/profiles'
import { FocalCropPicker } from './FocalCropPicker'
import { ActiveStyleRow, StylePickerModal } from './StylePickerModal'
import { StudioMixer, StemTimeline, useLevels } from './StudioMixer'
import { Icon } from './Icons'
import { RangeSlider } from './RangeSlider'
import { fmtSec } from './SoundStudioDock'

interface RecorderReviewModalProps {
  checkResult?: (mix: MixSettings) => void
  take: RecordedTake
  onClose: () => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error', savedPath?: string) => void
}

// Each queued job owns a copy of encoded packets after review closes.
let exportQueue = Promise.resolve()

export function RecorderReviewModal({
  take,
  checkResult,
  onClose,
  onToast,
}: RecorderReviewModalProps): React.ReactElement {
  const levels = useLevels(take)
  const resolvedSelection = (() => {
    const raw = take.style ?? 'Studio Pop'
    if (isCustomStyle(raw)) return findCustomPreset(raw) ? raw : 'Studio Pop'
    return isBuiltInStyle(raw) ? raw : 'Studio Pop'
  })()
  const [initialAutoApplied] = useState(() => !checkResult && resolvedSelection !== 'Raw' && levels.voice.active > -52)
  const [mix, setMix] = useState<MixSettings>(() => {
    const profile = take.setup?.profile
    const camera = take.setup?.camera
    const syncOffsetMs = profile?.vocal?.ms ?? (
      !checkResult && resolvedSelection !== 'Raw' && take.listeningMode === 'headphones' && levels.sync != null
        ? levels.sync
        : 0
    )
    const audioOffsetMs = cameraTiming(profile, camera)?.ms ?? 0

    if (!checkResult && resolvedSelection !== 'Raw' && levels.voice.active > -52) {
      const custom = findCustomPreset(resolvedSelection)
      const auto = custom
        ? applyCustomPreset(custom, take.listeningMode, levels.voice, levels.music, undefined, syncOffsetMs)
        : suggest(
            isBuiltInStyle(resolvedSelection) ? resolvedSelection : 'Studio Pop',
            take.listeningMode,
            levels.voice,
            levels.music,
            undefined,
            syncOffsetMs,
          )
      auto.syncOffsetMs = syncOffsetMs
      auto.audioOffsetMs = audioOffsetMs
      return auto
    }
    const initial = preset(isBuiltInStyle(resolvedSelection) ? resolvedSelection : 'Raw', take.listeningMode)
    if (take.checkedLevel !== undefined && checkResult === undefined) initial.vocalVolume = take.checkedLevel
    initial.syncOffsetMs = syncOffsetMs
    initial.audioOffsetMs = audioOffsetMs
    return initial
  })

  // Post-record recording video style, aspect ratio, vinyl style, camera effects, visualizer, palette & PiP corner state
  const [outputConfig, setOutputConfig] = useState<OutputStyleConfig>(() => ({
    ...take.originalConfig,
    vinylStyle: take.originalConfig.vinylStyle ?? 'classic',
    cameraEffects: take.originalConfig.cameraEffects ?? {
      look: defaultCamera.look,
      strength: defaultCamera.strength,
      light: defaultCamera.light,
      background: defaultCamera.background,
    },
    backdropChanged: false,
  }))
  const [backdropName, setBackdropName] = useState<string | null>(take.backdropSnapshotUrl ? 'Captured art' : null)
  const [customBackdrop, setCustomBackdrop] = useState<{ file: File; url: string; type: 'image' | 'video' } | null>(null)
  const [bgStatus, setBgStatus] = useState('')
  const [draggingOverlay, setDraggingOverlay] = useState(false)
  const [stylePickerOpen, setStylePickerOpen] = useState(false)
  const dragOffsetRef = useRef<{ dx: number; dy: number } | null>(null)
  const didDragRef = useRef(false)
  const backdropInputRef = useRef<HTMLInputElement | null>(null)
  const isModified = !checkResult && !isSameOutputConfig(outputConfig, take.originalConfig)
  const hasCameraSource = Boolean(take.cameraPreviewUrl)
  const hasKaraokeSource = Boolean(take.karaokePreviewUrl)
  const canUseStyle = useCallback((id: RecorderLayout): boolean => {
    if (id === take.originalConfig.layout) return true
    if (id === 'visualizer' || id === 'vinyl_card') return true
    if (id === 'camera') return hasCameraSource
    // split, floating_card, corner_pip work whenever at least camera or karaoke was captured
    return hasCameraSource || hasKaraokeSource
  }, [take.originalConfig.layout, hasCameraSource, hasKaraokeSource])

  const [original, setOriginal] = useState(false)
  const [loop, setLoop] = useState(!!checkResult)
  const [playing, setPlaying] = useState(false)
  const [currentTime, setCurrentTime] = useState(0)
  const [exporting, setExporting] = useState(false)

  const videoRef = useRef<HTMLVideoElement | null>(null)
  const camVideoRef = useRef<HTMLVideoElement | null>(null)
  const karVideoRef = useRef<HTMLVideoElement | null>(null)
  const previewCanvasRef = useRef<HTMLCanvasElement | null>(null)
  const brandImgRef = useRef<HTMLImageElement | null>(null)
  const backdropMediaRef = useRef<HTMLImageElement | HTMLVideoElement | null>(null)
  const reviewBg = useMemo(() => new CameraBackground(), [])
  const audioCtxRef = useRef<AudioContext | null>(null)
  const vocalBufRef = useRef<AudioBuffer | null>(null)
  const backingBufRef = useRef<AudioBuffer | null>(null)
  const reverbBankRef = useRef<ReverbBank | null>(null)
  const mixHandleRef = useRef<LiveMixHandle | null>(null)
  const speed = useRef(1)
  const [slow, setSlow] = useState(false)
  const generation = useRef(0)
  const requested = useRef(false)
  const audioStartRef = useRef(0)
  const mixRef = useRef(mix)
  const audition = useRef(mix)
  const currentTimeRef = useRef(currentTime)
  currentTimeRef.current = currentTime
  const outputConfigRef = useRef(outputConfig)
  outputConfigRef.current = outputConfig

  const aspectDims = getAspectDimensions(outputConfig.aspectRatio)
  const useRecomposePreview = !checkResult && isModified

  // Preload brand icon & optional backdrop snapshot (or user-uploaded cover art/BG from Review)
  const activeBackdropUrl = customBackdrop ? customBackdrop.url : (outputConfig.backdropChanged ? null : take.backdropSnapshotUrl ?? null)
  const activeBackdropType = customBackdrop ? customBackdrop.type : (outputConfig.backdropChanged ? null : take.backdropSnapshotType ?? null)
  useEffect(() => {
    const img = new Image()
    img.src = brandIconUrl
    brandImgRef.current = img

    if (activeBackdropUrl) {
      if (activeBackdropType === 'video') {
        const vid = document.createElement('video')
        vid.src = activeBackdropUrl
        vid.muted = true
        vid.loop = true
        vid.playsInline = true
        void vid.play().catch(() => {})
        backdropMediaRef.current = vid
      } else {
        const bImg = new Image()
        bImg.src = activeBackdropUrl
        backdropMediaRef.current = bImg
      }
    } else {
      backdropMediaRef.current = null
    }
    return () => {
      if (backdropMediaRef.current instanceof HTMLVideoElement) {
        backdropMediaRef.current.pause()
        backdropMediaRef.current.removeAttribute('src')
        backdropMediaRef.current.load()
      }
      backdropMediaRef.current = null
    }
  }, [activeBackdropUrl, activeBackdropType])

  // Revoke any custom uploaded backdrop blob URL on unmount/replace
  useEffect(() => () => {
    if (customBackdrop?.url) URL.revokeObjectURL(customBackdrop.url)
  }, [customBackdrop])

  const camFx: CameraEffectsSnapshot = outputConfig.cameraEffects ?? {
    look: 'Original',
    strength: 80,
    light: 0,
    background: 'None',
  }
  const layoutUsesCamera = outputConfig.layout === 'camera' ||
    outputConfig.layout === 'split' ||
    outputConfig.layout === 'floating_card' ||
    outputConfig.layout === 'corner_pip'
  const needPersonSeg = useRecomposePreview && hasCameraSource && layoutUsesCamera && camFx.background !== 'None'
  useEffect(() => {
    if (!needPersonSeg) {
      setBgStatus('')
      return
    }
    return reviewBg.track('person', setBgStatus)
  }, [needPersonSeg, reviewBg])

  useEffect(() => () => reviewBg.dispose(), [reviewBg])

  // Prepare Web Audio context, decoded stem buffers, and studio reverb bank once for this take
  useEffect(() => {
    const ctx = new AudioContext()
    audioCtxRef.current = ctx
    vocalBufRef.current = take.vocalStem ? createAudioBufferFromStem(ctx, take.vocalStem) : null
    backingBufRef.current = take.backingStem ? createAudioBufferFromStem(ctx, take.backingStem) : null
    reverbBankRef.current = createReverbBank(ctx)

    return () => {
      mixHandleRef.current?.stop()
      mixHandleRef.current = null
      void ctx.close().catch(() => {})
      audioCtxRef.current = null
    }
  }, [take])

  // Sync auxiliary videos immediately whenever recompose mode activates (including while paused)
  useEffect(() => {
    if (!useRecomposePreview) return
    const t = currentTimeRef.current
    const syncAux = (el: HTMLVideoElement | null): void => {
      if (!el) return
      if (el.readyState >= 1 && Math.abs(el.currentTime - t) > 0.04) {
        el.currentTime = t
      }
      if (requested.current && el.paused) {
        void el.play().catch(() => {})
      }
    }
    syncAux(camVideoRef.current)
    syncAux(karVideoRef.current)
  }, [useRecomposePreview, outputConfig.layout, outputConfig.aspectRatio, take.cameraPreviewUrl, take.karaokePreviewUrl])

  // Render live re-composed preview canvas whenever style/aspect/visualizer/palette differs from original
  const previewAnalyzer = useMemo(() => new OfflineSpectrumAnalyzer(48000, 1024, 28), [])
  useEffect(() => {
    if (!useRecomposePreview) return
    let rafId = 0
    let lastTs = performance.now()

    const drawLoop = (now: number): void => {
      const canvas = previewCanvasRef.current
      if (canvas) {
        const ctx = canvas.getContext('2d')
        if (ctx) {
          const dtSec = Math.max(0.016, Math.min(0.08, (now - lastTs) / 1000))
          lastTs = now
          const t = currentTimeRef.current
          const cfg = outputConfigRef.current

          // Compute real FFT spectrum from stems for live visualizer / vinyl preview
          const vStem = take.vocalStem
          const bStem = take.backingStem
          const sampleRate = bStem?.sampleRate ?? vStem?.sampleRate ?? 48000
          const centerSample = Math.round(t * sampleRate)
          const leftArr = bStem?.left ?? vStem?.left ?? new Float32Array(1024)
          const rightArr = bStem?.right ?? vStem?.right ?? null
          const spec = previewAnalyzer.analyzeWindow(leftArr, rightArr, centerSample, dtSec)

          const camEl = camVideoRef.current
          const karEl = karVideoRef.current
          const mainEl = videoRef.current
          const camReady = Boolean(camEl && camEl.readyState >= 2 && camEl.videoWidth > 0)
          const karReady = Boolean(karEl && karEl.readyState >= 2 && karEl.videoWidth > 0)
          const mainReady = Boolean(mainEl && mainEl.readyState >= 2 && mainEl.videoWidth > 0)
          const needsCam = cfg.layout === 'camera' ||
            cfg.layout === 'split' || cfg.layout === 'floating_card' || cfg.layout === 'corner_pip'
          const needsKar = cfg.layout === 'split' || cfg.layout === 'floating_card' || cfg.layout === 'corner_pip'

          // Never flash an empty black frame while aux videos are decoding or missing
          const liveCamSnap: CameraEffectsSnapshot = cfg.cameraEffects ?? {
            look: 'Original', strength: 80, light: 0, background: 'None',
          }
          const fullCamFx: CameraEffects = { ...defaultCamera, ...liveCamSnap }
          const hasCamFx = liveCamSnap.look !== 'Original' || liveCamSnap.light > 0 || liveCamSnap.background !== 'None'
          if (needsCam && !camReady && (!needsKar || !karReady) && mainReady && mainEl) {
            ctx.fillStyle = '#07060d'
            ctx.fillRect(0, 0, canvas.width, canvas.height)
            const s = Math.min(canvas.width / mainEl.videoWidth, canvas.height / mainEl.videoHeight)
            const dw = mainEl.videoWidth * s
            const dh = mainEl.videoHeight * s
            ctx.drawImage(mainEl, (canvas.width - dw) / 2, (canvas.height - dh) / 2, dw, dh)
          } else {
            renderCompositorFrame(ctx, {
              layout: cfg.layout,
              aspectRatio: cfg.aspectRatio,
              pipCorner: cfg.pipCorner,
              showWatermark: cfg.showWatermark,
              showTitle: cfg.showTitle,
              songTitle: cfg.songTitle,
              effects: fullCamFx,
              background: reviewBg,
              cameraVideo: camReady ? camEl : null,
              cameraFrame: camReady && camEl && !hasCamFx ? camEl : undefined,
              cameraFrameWidth: camEl?.videoWidth,
              cameraFrameHeight: camEl?.videoHeight,
              cameraAlreadyMirrored: false,
              karaokeVideo: karReady ? karEl : null,
              karaokeFrame: karReady && karEl ? karEl : undefined,
              karaokeFrameWidth: karEl?.videoWidth,
              karaokeFrameHeight: karEl?.videoHeight,
              karaokeCrop: null,
              backdropMedia: backdropMediaRef.current,
              visualizerStyle: cfg.visualizerStyle,
              vinylStyle: cfg.vinylStyle ?? 'classic',
              cardPos: cfg.cardPos,
              pipPos: cfg.pipPos,
              backdropFocus: cfg.backdropFocus,
              visualizerPalette: cfg.visualizerPalette,
              visualizerBins: spec.bins,
              visualizerPeaks: spec.peaks,
              bassEnergy: spec.bass,
              timeSec: t,
              durationSec: take.durationSec,
              progressSec: t,
              brandIcon: brandImgRef.current,
            })
          }
        }
      }
      rafId = requestAnimationFrame(drawLoop)
    }

    rafId = requestAnimationFrame(drawLoop)
    return () => cancelAnimationFrame(rafId)
  }, [useRecomposePreview, take, previewAnalyzer, reviewBg])

  const stopAudio = useCallback(() => {
    mixHandleRef.current?.stop()
    mixHandleRef.current = null
    if (videoRef.current) videoRef.current.playbackRate = 1
    if (camVideoRef.current) camVideoRef.current.pause()
    if (karVideoRef.current) karVideoRef.current.pause()
  }, [])

  const syncAudio = useCallback(() => {
    const ctx = audioCtxRef.current
    const video = videoRef.current
    if (!ctx || ctx.state !== 'running' || !video || video.paused || video.ended ||
        video.seeking || video.readyState < HTMLMediaElement.HAVE_FUTURE_DATA) return
    if (mixHandleRef.current || !requested.current) return
    const offsetSec = video.currentTime
    const start = ctx.currentTime - offsetSec / speed.current
    audioStartRef.current = start
    mixHandleRef.current = startMixPlayback(
      ctx,
      vocalBufRef.current,
      backingBufRef.current,
      audition.current,
      ctx.destination,
      offsetSec,
      reverbBankRef.current ?? undefined,
      undefined,
      levels.voice.curve,
      speed.current,
    )
    if (camVideoRef.current) {
      camVideoRef.current.currentTime = offsetSec
      void camVideoRef.current.play().catch(() => {})
    }
    if (karVideoRef.current) {
      karVideoRef.current.currentTime = offsetSec
      void karVideoRef.current.play().catch(() => {})
    }
  }, [levels.voice.curve])

  const compare = useCallback(() => {
    const nextOriginal = !original
    audition.current = nextOriginal
      ? {
          ...preset('Raw', take.listeningMode),
          syncOffsetMs: mixRef.current.syncOffsetMs,
          audioOffsetMs: mixRef.current.audioOffsetMs,
        }
      : mixRef.current
    setOriginal(nextOriginal)
    stopAudio()
    syncAudio()
  }, [original, stopAudio, syncAudio, take.listeningMode])

  const transport = useCallback(async (target: number, resume: boolean) => {
    const video = videoRef.current
    const ctx = audioCtxRef.current
    if (!video || !ctx) return
    const id = ++generation.current
    requested.current = resume
    video.pause()
    stopAudio()
    setPlaying(resume)
    const time = Math.max(0, Math.min(take.durationSec, target))
    setCurrentTime(time)
    try {
      if (resume) await ctx.resume()
      if (generation.current !== id) return
      video.currentTime = time
      if (camVideoRef.current) camVideoRef.current.currentTime = time
      if (karVideoRef.current) karVideoRef.current.currentTime = time
      while (video.seeking || video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA) {
        await new Promise(requestAnimationFrame)
        if (generation.current !== id || video !== videoRef.current) return
        if (video.error) throw video.error
      }
      video.playbackRate = speed.current
      if (resume) await video.play()
    } catch {
      if (generation.current !== id) return
      requested.current = false
      setPlaying(false)
      onToast('Could not play the recording preview.', 'error')
    }
  }, [stopAudio, take.durationSec, onToast])

  const togglePlay = () => {
    const resume = !requested.current
    void transport(resume && currentTime >= take.durationSec - .15 ? 0 : currentTime, resume)
  }
  const handleSeek = (time: number) => void transport(time, requested.current)

  useEffect(() => {
    if (!playing) return
    let frame = 0
    const tick = () => {
      const ctx = audioCtxRef.current
      const video = videoRef.current
      if (ctx && video && mixHandleRef.current && !video.seeking && !video.paused) {
        const output = ctx.getOutputTimestamp().contextTime ?? ctx.currentTime
        const position = Math.max(0, Math.min(take.durationSec, (output - audioStartRef.current) * speed.current))
        const drift = video.currentTime - position
        setCurrentTime(position)
        if (Math.abs(drift) > .18 && position > 0 && output > 0) void transport(position, true)
        else video.playbackRate = speed.current * Math.max(.93, Math.min(1.07, 1 - drift))
      }
      frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [playing, transport])

  const updateMix = useCallback((partial: Partial<MixSettings>, restartForSync = false) => {
    const next = { ...mixRef.current, ...partial }
    mixRef.current = next
    const comparing = audition.current !== mixRef.current && original
    audition.current = next
    setOriginal(false)
    setMix(next)
    if (playing) {
      if (restartForSync || comparing) {
        stopAudio()
        syncAudio()
      } else {
        mixHandleRef.current?.update(next)
      }
    }
  }, [original, playing, stopAudio, syncAudio])

  const updateOutput = useCallback((partial: Partial<OutputStyleConfig>) => {
    setOutputConfig((prev) => ({ ...prev, ...partial }))
  }, [])

  const updateCamFx = useCallback((partial: Partial<CameraEffectsSnapshot>) => {
    setOutputConfig((prev) => ({
      ...prev,
      cameraEffects: {
        look: prev.cameraEffects?.look ?? 'Original',
        strength: prev.cameraEffects?.strength ?? 80,
        light: prev.cameraEffects?.light ?? 0,
        background: prev.cameraEffects?.background ?? 'None',
        ...partial,
      },
    }))
  }, [])

  const handleBackdropPick = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0]
    e.target.value = ''
    if (!file) return
    const type: 'image' | 'video' = file.type.startsWith('video/') ? 'video' : 'image'
    const url = URL.createObjectURL(file)
    setCustomBackdrop({ file, url, type })
    setBackdropName(file.name)
    updateOutput({ backdropChanged: true })
  }, [updateOutput])

  const handleClearBackdrop = useCallback(() => {
    setCustomBackdrop(null)
    setBackdropName(null)
    updateOutput({ backdropChanged: true })
  }, [updateOutput])

  const handleExport = useCallback(async () => {
    if (exporting) return
    setExporting(true)
    try {
      if (videoRef.current) {
        generation.current++
        requested.current = false
        videoRef.current.pause()
        stopAudio()
        setPlaying(false)
      }
      const cfg = outputConfigRef.current
      const name = (cfg.songTitle || take.songTitle) ? `${cfg.songTitle || take.songTitle} - SingComfy` : 'singcomfy-cover'
      const recorder = window.singcomfy.recorder
      const { saveId, error } = await recorder.chooseDestination(name)
      if (error) throw new Error(error)
      if (saveId === undefined) return
      const settings = mixRef.current
      const recompose = !isSameOutputConfig(cfg, take.originalConfig)
      const brandIcon = brandImgRef.current
      const exportCamSnap: CameraEffectsSnapshot = cfg.cameraEffects ?? {
        look: 'Original', strength: 80, light: 0, background: 'None',
      }
      const exportCamEffects: CameraEffects = { ...defaultCamera, ...exportCamSnap }
      const needsExportGpu = recompose && (
        exportCamSnap.look !== 'Original' ||
        exportCamSnap.light > 0 ||
        exportCamSnap.background !== 'None'
      )

      // Clone backdrop and auxiliary stream blobs before closing Review can revoke URLs.
      let exportBackdropBlob: Blob | null = null
      let exportBackdropType: 'image' | 'video' | null = null
      let exportCamBlob: Blob | null = null
      let exportKarBlob: Blob | null = null
      if (recompose) {
        const cloneBlob = async (url: string): Promise<Blob | null> => {
          const resp = await fetch(url).catch(() => null)
          return resp?.ok ? resp.blob() : null
        }
        const needCamSrc = ['split', 'floating_card', 'corner_pip', 'camera'].includes(cfg.layout)
        const needKarSrc = ['split', 'floating_card', 'corner_pip'].includes(cfg.layout)
        const [bgBlob, camBlob, karBlob] = await Promise.all([
          activeBackdropUrl && activeBackdropType
            ? (customBackdrop?.file ? Promise.resolve(customBackdrop.file) : cloneBlob(activeBackdropUrl))
            : Promise.resolve(null),
          needCamSrc && take.cameraPreviewUrl ? cloneBlob(take.cameraPreviewUrl) : Promise.resolve(null),
          needKarSrc && take.karaokePreviewUrl ? cloneBlob(take.karaokePreviewUrl) : Promise.resolve(null),
        ])
        if (needCamSrc && take.cameraPreviewUrl && !camBlob) {
          await recorder.finishSave(saveId, null)
          throw new Error('Could not read recorded camera source for export.')
        }
        if (needKarSrc && take.karaokePreviewUrl && !karBlob) {
          await recorder.finishSave(saveId, null)
          throw new Error('Could not read recorded karaoke source for export.')
        }
        if (activeBackdropUrl && activeBackdropType) {
          exportBackdropType = activeBackdropType
          exportBackdropBlob = bgBlob
        }
        exportCamBlob = camBlob
        exportKarBlob = karBlob
      }
      const fallbackImageBackdrop = !exportBackdropBlob && backdropMediaRef.current instanceof HTMLImageElement
        ? backdropMediaRef.current
        : null

      exportQueue = exportQueue.then(async () => {
        // Use a dedicated GPU/2D CameraBackground and export-owned URLs/elements.
        const exportBg = needsExportGpu ? new CameraBackground() : null
        let exportBackdropUrl: string | null = null
        let exportCamUrl: string | null = null
        let exportKarUrl: string | null = null
        let exportBackdropMedia: HTMLImageElement | HTMLVideoElement | null = fallbackImageBackdrop
        try {
          if (exportCamBlob) exportCamUrl = URL.createObjectURL(exportCamBlob)
          if (exportKarBlob) exportKarUrl = URL.createObjectURL(exportKarBlob)
          const exportTake: RecordedTake = recompose
            ? {
                ...take,
                cameraPreviewUrl: exportCamUrl ?? undefined,
                karaokePreviewUrl: exportKarUrl ?? undefined,
              }
            : take
          if (exportBackdropBlob && exportBackdropType) {
            exportBackdropUrl = URL.createObjectURL(exportBackdropBlob)
            if (exportBackdropType === 'video') {
              const vid = document.createElement('video')
              vid.src = exportBackdropUrl
              vid.muted = true
              vid.loop = true
              vid.playsInline = true
              vid.preload = 'auto'
              await new Promise<void>((resolve) => {
                if (vid.readyState >= 2) return resolve()
                const done = () => {
                  vid.removeEventListener('loadeddata', done)
                  vid.removeEventListener('error', done)
                  resolve()
                }
                vid.addEventListener('loadeddata', done)
                vid.addEventListener('error', done)
                vid.load()
              })
              exportBackdropMedia = vid
            } else {
              const img = new Image()
              img.src = exportBackdropUrl
              await new Promise<void>((resolve) => {
                if (img.complete) return resolve()
                img.onload = () => resolve()
                img.onerror = () => resolve()
              })
              exportBackdropMedia = img
            }
          }
          const data = await exportRecordedTake(exportTake, settings, levels.voice.curve, cfg, {
            backdropMedia: exportBackdropMedia,
            brandIcon,
            background: exportBg,
            cameraEffects: exportCamEffects,
          }).catch(async (err) => {
            await recorder.finishSave(saveId, null)
            throw err
          })
          const result = await recorder.finishSave(saveId, data)
          if (result.error) throw new Error(result.error)
          onToast(`Saved ${name}`, 'info', result.filePath)
        } finally {
          exportBg?.dispose()
          if (exportBackdropMedia instanceof HTMLVideoElement) {
            exportBackdropMedia.pause()
            exportBackdropMedia.removeAttribute('src')
            exportBackdropMedia.load()
          }
          if (exportBackdropUrl) URL.revokeObjectURL(exportBackdropUrl)
          if (exportCamUrl) URL.revokeObjectURL(exportCamUrl)
          if (exportKarUrl) URL.revokeObjectURL(exportKarUrl)
        }
      }).catch((err) => {
        onToast(`${name} · ${err instanceof Error ? err.message : 'Export failed.'}`, 'error')
      })
      onToast(
        recompose
          ? 'Re-composing video style & saving in the background…'
          : 'Saving in the background. You can record again.',
        'info',
      )
      onClose()
    } catch (err) {
      onToast(err instanceof Error ? err.message : 'Export failed.', 'error')
    } finally {
      setExporting(false)
    }
  }, [exporting, onClose, onToast, stopAudio, take, levels.voice.curve, activeBackdropUrl, activeBackdropType, customBackdrop])

  const previewScale = Math.min(360 / aspectDims.width, 480 / aspectDims.height)
  const previewW = Math.round(aspectDims.width * previewScale)
  const previewH = Math.round(aspectDims.height * previewScale)

  const canDragOverlay = !checkResult && (outputConfig.layout === 'floating_card' || outputConfig.layout === 'corner_pip')

  const handleReviewPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!canDragOverlay) return
    const rect = e.currentTarget.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return
    const px = ((e.clientX - rect.left) / rect.width) * aspectDims.width
    const py = ((e.clientY - rect.top) / rect.height) * aspectDims.height
    if (outputConfig.layout === 'floating_card') {
      const card = getFloatingCardRect(aspectDims.width, aspectDims.height, outputConfig.showWatermark, outputConfig.cardPos)
      if (px < card.x || px > card.x + card.w || py < card.y || py > card.y + card.h) return
      dragOffsetRef.current = { dx: px - (card.x + card.w / 2), dy: py - (card.y + card.h / 2) }
    } else {
      const pip = getCornerPipCircle(aspectDims.width, aspectDims.height, outputConfig.showWatermark, outputConfig.pipCorner, outputConfig.pipPos)
      if (Math.hypot(px - pip.cx, py - pip.cy) > pip.r * 1.15) return
      dragOffsetRef.current = { dx: px - pip.cx, dy: py - pip.cy }
    }
    didDragRef.current = false
    e.currentTarget.setPointerCapture(e.pointerId)
    setDraggingOverlay(true)
  }

  const handleReviewPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!draggingOverlay || !dragOffsetRef.current) return
    const rect = e.currentTarget.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return
    const px = ((e.clientX - rect.left) / rect.width) * aspectDims.width - dragOffsetRef.current.dx
    const py = ((e.clientY - rect.top) / rect.height) * aspectDims.height - dragOffsetRef.current.dy
    didDragRef.current = true
    const next = {
      x: Math.max(0.05, Math.min(0.95, px / aspectDims.width)),
      y: Math.max(0.05, Math.min(0.95, py / aspectDims.height)),
    }
    if (outputConfig.layout === 'floating_card') updateOutput({ cardPos: next })
    else updateOutput({ pipPos: next })
  }

  const handleReviewPointerUp = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId)
    }
    dragOffsetRef.current = null
    setDraggingOverlay(false)
  }

  return (
    <div className="rec-review-backdrop" role="dialog" aria-modal="true" aria-label="Review and mix recording">
      <div className="rec-review-modal">
        <div className="rec-review-header">
          <div>
            <h2>Review &amp; Mix</h2>
            <p className="rec-review-sub">
              {outputConfig.songTitle || take.songTitle || 'Untitled Cover'} · {fmtSec(take.durationSec)} · {aspectDims.width}×{aspectDims.height}
            </p>
          </div>
          <button type="button" className="icon-btn" aria-label="Close review" disabled={exporting} onClick={onClose}>
            <Icon name="close" />
          </button>
        </div>

        <div className="rec-review-grid">
          <div className="rec-review-stage">
            <div
              className="rec-review-phone"
              style={{
                aspectRatio: `${aspectDims.width} / ${aspectDims.height}`,
                maxInlineSize: aspectDims.width > aspectDims.height ? '360px' : undefined,
                cursor: canDragOverlay ? (draggingOverlay ? 'grabbing' : 'grab') : undefined,
                touchAction: canDragOverlay ? 'none' : undefined,
              }}
              title={canDragOverlay ? `Drag to reposition ${outputConfig.layout === 'floating_card' ? 'card' : 'PiP circle'}` : undefined}
              onPointerDown={handleReviewPointerDown}
              onPointerMove={handleReviewPointerMove}
              onPointerUp={handleReviewPointerUp}
              onPointerCancel={handleReviewPointerUp}
              onClick={() => {
                if (didDragRef.current) {
                  didDragRef.current = false
                  return
                }
                void togglePlay()
              }}
            >
              <video
                ref={videoRef}
                src={take.previewVideoUrl}
                muted
                playsInline
                className="rec-review-video"
                style={useRecomposePreview ? { position: 'absolute', opacity: 0, pointerEvents: 'none', width: 1, height: 1 } : undefined}
                onPlay={() => setPlaying(true)}
                onPlaying={syncAudio}
                onSeeking={stopAudio}
                onSeeked={syncAudio}
                onWaiting={stopAudio}
                onPause={stopAudio}
                onEnded={() => void transport(0, loop)}
              />
              {take.cameraPreviewUrl ? (
                <video
                  ref={camVideoRef}
                  src={take.cameraPreviewUrl}
                  muted
                  playsInline
                  preload="auto"
                  style={{ position: 'absolute', opacity: 0, pointerEvents: 'none', width: 2, height: 2 }}
                  onLoadedMetadata={(e) => { e.currentTarget.currentTime = currentTimeRef.current }}
                />
              ) : null}
              {take.karaokePreviewUrl ? (
                <video
                  ref={karVideoRef}
                  src={take.karaokePreviewUrl}
                  muted
                  playsInline
                  preload="auto"
                  style={{ position: 'absolute', opacity: 0, pointerEvents: 'none', width: 2, height: 2 }}
                  onLoadedMetadata={(e) => { e.currentTarget.currentTime = currentTimeRef.current }}
                />
              ) : null}
              {useRecomposePreview ? (
                <canvas
                  ref={previewCanvasRef}
                  width={previewW}
                  height={previewH}
                  className="rec-review-video"
                />
              ) : null}
            </div>

            <StemTimeline
              levels={levels}
              mix={audition.current}
              durationSec={take.durationSec}
              progress={Math.min(1, currentTime / take.durationSec)}
              seek={(fraction) => handleSeek(fraction * take.durationSec)}
            />
            <div className="rec-review-transport">
              <button
                type="button"
                className="icon-btn"
                aria-label={playing ? 'Pause preview' : 'Play preview'}
                onClick={() => void togglePlay()}
              >
                <Icon name={playing ? 'pause' : 'play'} />
              </button>
              <span className="mono rec-time">{fmtSec(currentTime)}</span>
              <RangeSlider
                min={0}
                max={Math.max(0.1, take.durationSec)}
                step={0.05}
                value={currentTime}
                ariaLabel="Seek preview"
                onChange={handleSeek}
              />
              <span className="mono rec-time">{fmtSec(take.durationSec)}</span>
            </div>
            <div className="rec-nudge-row">
              <button className="mini-chip" onClick={() => handleSeek(currentTime - 5)}>−5s</button>
              <button className="mini-chip" aria-pressed={loop} onClick={() => setLoop(!loop)}>Loop take</button>
              <button className="mini-chip" onClick={() => handleSeek(currentTime + 5)}>+5s</button>
            </div>
          </div>

          <div className="rec-review-mixer">
            {checkResult ? <>
              <strong>{take.songTitle} · Adjust manually</strong>
              {take.setup?.camera && <button className="mini-chip" onClick={() => {
                speed.current = slow ? 1 : .5
                setSlow(!slow)
                handleSeek(currentTime)
              }}>{slow ? 'Normal speed' : 'Slow motion'}</button>}
              {(['syncOffsetMs', 'audioOffsetMs'] as const).map(k => (k === 'audioOffsetMs' && !take.setup?.camera) || (k === 'syncOffsetMs' && !take.backingStem) ? null :
                <label key={k}>{k === 'syncOffsetMs' ? 'Vocal sync' : 'Audio/video sync'} · {mix[k]} ms
                  <RangeSlider ariaLabel={k} min={-1000} max={1000} value={mix[k]} onChange={v => updateMix({ [k]: v }, true)} />
                </label>)}
              <button className="btn primary" onClick={() => checkResult(mix)}>Use timing</button>
              <button className="mini-chip" onClick={onClose}>Retry</button>
            </> : <>
              {/* Post-record Video Style, Aspect Ratio & Visualizer Switcher */}
              <div className="rec-review-style-box">
                <div className="rack-card-head">
                  <span className="rack-label">Video Style &amp; Format</span>
                  <div className="rec-aspect-strip" role="group" aria-label="Export aspect ratio">
                    {ASPECT_RATIO_OPTIONS.map((opt) => (
                      <button
                        key={opt.id}
                        type="button"
                        className="rec-mini-seg"
                        aria-pressed={outputConfig.aspectRatio === opt.id}
                        disabled={exporting}
                        onClick={() => updateOutput({ aspectRatio: opt.id as ExportAspectRatio })}
                      >
                        {opt.label}
                      </button>
                    ))}
                  </div>
                </div>

                <div className="rec-style-strip wrap" role="group" aria-label="Output recording style">
                  {RECORDING_STYLE_OPTIONS.map((opt) => {
                    const available = canUseStyle(opt.id)
                    return (
                      <button
                        key={opt.id}
                        type="button"
                        className="rec-style-chip"
                        aria-pressed={outputConfig.layout === opt.id}
                        disabled={!available || exporting}
                        title={available ? opt.label : `${opt.label} requires captured camera/karaoke source`}
                        onClick={() => updateOutput({ layout: opt.id })}
                      >
                        {opt.label}
                      </button>
                    )
                  })}
                </div>

                <div className="rec-palette-row">
                  <div className="rec-palette-swatches" role="group" aria-label="Color palette">
                    {VISUALIZER_PALETTES.map((pal) => (
                      <button
                        key={pal.id}
                        type="button"
                        className="rec-palette-dot"
                        aria-label={`${pal.label} palette`}
                        aria-pressed={outputConfig.visualizerPalette === pal.id}
                        title={pal.label}
                        style={{ background: pal.swatch }}
                        onClick={() => updateOutput({ visualizerPalette: pal.id as VisualizerPalette })}
                      />
                    ))}
                  </div>

                  {outputConfig.layout === 'corner_pip' ? (
                    <div className="rec-corner-strip" role="group" aria-label="PiP corner">
                      {PIP_CORNER_OPTIONS.map((opt) => (
                        <button
                          key={opt.id}
                          type="button"
                          className="rec-mini-seg"
                          aria-pressed={!outputConfig.pipPos && outputConfig.pipCorner === opt.id}
                          onClick={() => updateOutput({ pipPos: undefined, pipCorner: opt.id as PipCorner })}
                        >
                          {opt.label}
                        </button>
                      ))}
                      {outputConfig.pipPos ? (
                        <button
                          type="button"
                          className="rec-mini-seg"
                          onClick={() => updateOutput({ pipPos: undefined })}
                        >
                          Reset
                        </button>
                      ) : null}
                    </div>
                  ) : outputConfig.layout === 'floating_card' && outputConfig.cardPos ? (
                    <button
                      type="button"
                      className="rec-mini-seg"
                      onClick={() => updateOutput({ cardPos: undefined })}
                    >
                      Reset card
                    </button>
                  ) : null}

                  <label className="studio-monitor compact">
                    <input
                      type="checkbox"
                      checked={outputConfig.showWatermark}
                      onChange={(e) => updateOutput({ showWatermark: e.target.checked })}
                    />
                    Badge
                  </label>
                </div>

                {outputConfig.layout === 'visualizer' ? (
                  <ActiveStyleRow
                    kind="viz"
                    value={outputConfig.visualizerStyle}
                    palette={outputConfig.visualizerPalette}
                    disabled={exporting}
                    onOpen={() => setStylePickerOpen(true)}
                  />
                ) : outputConfig.layout === 'vinyl_card' ? (
                  <ActiveStyleRow
                    kind="vinyl"
                    value={outputConfig.vinylStyle ?? 'classic'}
                    palette={outputConfig.visualizerPalette}
                    disabled={exporting}
                    onOpen={() => setStylePickerOpen(true)}
                  />
                ) : null}

                {/* Upload Cover Art / Backdrop right inside Review */}
                {(outputConfig.layout === 'vinyl_card' || outputConfig.layout === 'visualizer' || (layoutUsesCamera && hasCameraSource && camFx.background === 'Replace')) ? (
                  <>
                    <div className="rack-upload-inline">
                      <input
                        ref={backdropInputRef}
                        type="file"
                        accept="image/*,video/*"
                        style={{ display: 'none' }}
                        onChange={handleBackdropPick}
                      />
                      <button
                        type="button"
                        className="btn-soft"
                        style={{ flex: 1, minInlineSize: 0, justifyContent: 'center' }}
                        onClick={() => backdropInputRef.current?.click()}
                      >
                        <Icon name="upload" />
                        <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                          {backdropName ?? (outputConfig.layout === 'vinyl_card' ? 'Upload cover art / loop' : 'Pick image / video')}
                        </span>
                      </button>
                      {backdropName ? (
                        <button
                          type="button"
                          className="icon-btn"
                          aria-label="Clear cover art or backdrop"
                          onClick={handleClearBackdrop}
                        >
                          <Icon name="close" />
                        </button>
                      ) : null}
                    </div>
                    {activeBackdropUrl && activeBackdropType ? (
                      <FocalCropPicker
                        mediaUrl={activeBackdropUrl}
                        mediaType={activeBackdropType}
                        focus={outputConfig.backdropFocus ?? { x: 0.5, y: 0.5 }}
                        onChange={(next) => updateOutput({ backdropFocus: next })}
                        label={outputConfig.layout === 'vinyl_card' ? 'Cover Focal Point' : 'Backdrop Focal Point'}
                      />
                    ) : null}
                  </>
                ) : null}

                {/* Non-destructive Post-Record Camera Effects */}
                {hasCameraSource && layoutUsesCamera ? (
                  <div style={{ display: 'grid', gap: 6, paddingTop: 4, borderTop: '1px solid rgba(255,255,255,0.08)' }}>
                    <div className="rack-footer-row" style={{ gap: 6 }}>
                      <select
                        className="rec-select compact"
                        aria-label="Post-record camera look"
                        value={camFx.look}
                        onChange={(e) => updateCamFx({ look: e.target.value as CameraLook })}
                      >
                        {looks.map((look) => (
                          <option key={look} value={look}>Look: {look}</option>
                        ))}
                      </select>
                      <select
                        className="rec-select compact"
                        aria-label="Post-record background"
                        value={camFx.background}
                        onChange={(e) => updateCamFx({ background: e.target.value as CameraEffects['background'] })}
                      >
                        <option value="None">BG: None</option>
                        <option value="Blur">BG: Blur</option>
                        <option value="Replace">BG: Replace</option>
                      </select>
                    </div>
                    <div className="rack-slider-pair">
                      <label className="rack-mini-slider">
                        <span>Light <strong className="mono">{camFx.light}%</strong></span>
                        <RangeSlider
                          ariaLabel="Post-record fill light"
                          min={0}
                          max={100}
                          value={camFx.light}
                          onChange={(value) => updateCamFx({ light: value })}
                        />
                      </label>
                      {camFx.look !== 'Original' ? (
                        <label className="rack-mini-slider">
                          <span>Filter <strong className="mono">{camFx.strength}%</strong></span>
                          <RangeSlider
                            ariaLabel="Post-record filter strength"
                            min={0}
                            max={100}
                            value={camFx.strength}
                            onChange={(value) => updateCamFx({ strength: value })}
                          />
                        </label>
                      ) : null}
                    </div>
                    {bgStatus ? <small className="rack-subtle">{bgStatus}</small> : null}
                  </div>
                ) : null}

                {(outputConfig.layout === 'visualizer' || outputConfig.layout === 'vinyl_card' || outputConfig.layout === 'floating_card') ? (
                  <div className="rack-footer-row">
                    <label className="studio-monitor compact">
                      <input
                        type="checkbox"
                        checked={outputConfig.showTitle}
                        onChange={(e) => updateOutput({ showTitle: e.target.checked })}
                      />
                      Title
                    </label>
                    <input
                      type="text"
                      className="rec-select compact"
                      style={{ flex: 1, maxInlineSize: 'none' }}
                      value={outputConfig.songTitle}
                      placeholder="Song title..."
                      onChange={(e) => updateOutput({ songTitle: e.target.value })}
                    />
                  </div>
                ) : null}

                {isModified ? (
                  <small className="rack-subtle">
                    Output style changed: MP4 will re-compose cleanly on export.
                  </small>
                ) : null}
              </div>

              <StudioMixer
                take={take}
                levels={levels}
                mix={mix}
                change={updateMix}
                original={original}
                compare={compare}
                autoApplied={initialAutoApplied}
              />
              {!take.backingStem ? (
                <div className="rec-warn">
                  No backing track audio was captured (the song may have been paused or CORS-blocked). Your voice is still ready to export.
                </div>
              ) : null}

              <div className="rec-review-actions">
                <button type="button" className="btn" disabled={exporting} onClick={onClose}>
                  Retake
                </button>
                <button
                  type="button"
                  className="btn primary"
                  disabled={exporting}
                  onClick={() => void handleExport()}
                >
                  <Icon name="download" />
                  {exporting ? 'Choosing location…' : isModified ? 'Re-compose & Save MP4' : 'Save MP4'}
                </button>
              </div>
            </>}
          </div>
        </div>
      </div>
      <StylePickerModal
        open={stylePickerOpen && (outputConfig.layout === 'vinyl_card' || outputConfig.layout === 'visualizer')}
        kind={outputConfig.layout === 'vinyl_card' ? 'vinyl' : 'viz'}
        value={outputConfig.layout === 'vinyl_card' ? (outputConfig.vinylStyle ?? 'classic') : outputConfig.visualizerStyle}
        palette={outputConfig.visualizerPalette}
        songTitle={outputConfig.songTitle || take.songTitle}
        backdropMedia={backdropMediaRef.current}
        backdropFocus={outputConfig.backdropFocus}
        onChange={(id) => {
          if (outputConfig.layout === 'vinyl_card') updateOutput({ vinylStyle: id as VinylStyle })
          else updateOutput({ visualizerStyle: id as VisualizerStyle })
        }}
        onPaletteChange={(pal) => updateOutput({ visualizerPalette: pal })}
        onClose={() => setStylePickerOpen(false)}
      />
    </div>
  )
}
