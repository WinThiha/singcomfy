import { createBackingTap, type BackingTap } from '../../dsp/backingTap'
import captureUrl from '../../dsp/capture.js?url&no-inline'
import vocalUrl from '../../dsp/vocalRemover.js?url&no-inline'
import Hls from 'hls.js'
import stretchModuleUrl from 'signalsmith-stretch?url'
import { createMediaDsp } from '../../dsp/webDspBridge'
import type { DspMode, StretchFactory } from '../../dsp/webDspBridge'
import { DEFAULT_FX } from '../../shared/constants'
import type { FxParams } from '../../shared/types'

export type LocalDspMode = DspMode | 'cors_unsupported'

async function loadStretch(): Promise<StretchFactory> {
  // @ts-expect-error Signalsmith 1.3.2 has no TypeScript declarations.
  const { default: factory } = await import('signalsmith-stretch') as { default: StretchFactory }
  factory.moduleUrl = new URL(stretchModuleUrl, window.location.href).href
  return factory
}

export class LocalAudioEngine {
  private ctx?: AudioContext
  private graph?: ReturnType<typeof createMediaDsp>
  private hls?: Hls
  private wantPlay = false
  private playRevision = 0
  private hlsRecovering = false
  private hlsWasPlaying = false
  private hlsRecoveryTimer?: ReturnType<typeof setTimeout>
  private recoverNativeHlsError?: (message: string) => void
  private resumeRecoveredHls?: () => void
  private corsAttemptUrl?: string
  private sourceReady?: Promise<void>
  private finishSourceLoad?: () => void
  private nativeAudio?: HTMLAudioElement
  private nativeClock?: GainNode
  private terminalError = false
  private fx = DEFAULT_FX
  private mode: LocalDspMode = 'idle'
  private deviceId = ''
  private outputRouting = Promise.resolve(true)
  private loopA: number | null = null
  private loopB: number | null = null
  private loopFrame = 0
  private disposed = false
  private audioTapCb: ((sampleRate: number, left: Float32Array, right: Float32Array, sourceTime: number, capturedAt: number) => void) | null = null
  private audioTap?: BackingTap
  private audioTapAttachedTo?: AudioNode
  private stemEl?: HTMLAudioElement
  private stemSource?: MediaElementAudioSourceNode
  private stemGain?: GainNode
  private stemUrl: string | null = null
  private stemOffsetSec = 0

  constructor(
    private readonly mediaEl: HTMLMediaElement,
    private readonly onStatus?: (mode: LocalDspMode) => void,
    private readonly onError?: (message: string) => void,
    private readonly onOutputWarning?: (message: string) => void,
  ) {
    mediaEl.addEventListener('play', this.onPlay)
    mediaEl.addEventListener('pause', this.onPause)
    mediaEl.addEventListener('ended', this.onEnded)
    mediaEl.addEventListener('error', this.onMediaError)
    mediaEl.addEventListener('emptied', this.resetHistory)
    mediaEl.addEventListener('timeupdate', this.onMediaTime)
    mediaEl.addEventListener('loadedmetadata', this.onMetadata)
    for (const event of ['playing', 'waiting', 'seeking', 'seeked', 'ratechange', 'volumechange', 'timeupdate']) {
      mediaEl.addEventListener(event, this.syncNativeAudio)
      mediaEl.addEventListener(event, this.syncStemAudio)
    }
  }

  loadSource(url: string, isHls = false): void {
    if (this.disposed) return
    this.pause()
    this.setLoop(null, null)
    this.destroyHls()
    this.finishSourceLoad?.()
    this.corsAttemptUrl = undefined
    this.releaseNativeAudio()
    this.clearInstrumentalStem()
    this.graph?.setConnected(false)
    this.terminalError = false
    this.setMode('loading')
    this.mediaEl.removeAttribute('src')
    this.mediaEl.removeAttribute('crossorigin')
    const source = new URL(url, location.href)
    const hlsSource = isHls || /\.m3u8$/i.test(source.pathname)
    const remote = source.protocol === 'https:' && source.origin !== location.origin

    if (hlsSource && Hls.isSupported()) {
      this.loadHls(url)
    } else {
      if (source.protocol === 'singcomfy-media:' || remote) this.mediaEl.crossOrigin = 'anonymous'
      if (remote && !hlsSource) {
        this.corsAttemptUrl = url
        // Let Studio's initial play wait for either the CORS load or its native retry.
        this.sourceReady = new Promise((resolve) => {
          this.finishSourceLoad = () => {
            this.finishSourceLoad = undefined
            this.sourceReady = undefined
            resolve()
          }
        })
      }
      this.mediaEl.src = url
      this.mediaEl.load()
    }
    this.applyFx(this.fx)
  }

  applyFx(fx: FxParams): void {
    if (this.disposed) return
    this.fx = fx
    if (this.graph && this.mediaEl.readyState >= HTMLMediaElement.HAVE_METADATA && this.mode !== 'cors_unsupported') {
      this.graph.apply(fx)
      this.applyStemBlend()
      this.setMode(this.graph.mode())
    } else {
      this.mediaEl.preservesPitch = true
      this.mediaEl.playbackRate = fx.masterBypass ? 1 : Math.max(0.5, Math.min(1.5, fx.tempo))
    }
    this.syncNativeAudio()
    this.syncStemAudio()
  }

  setInstrumentalStem(stemUrl: string | null, primingSamples = 0, sampleRate = 44100): void {
    if (this.disposed) return
    const nextOffset = sampleRate > 0 ? Math.max(0, primingSamples / sampleRate) : 0
    if (this.stemUrl === stemUrl && Math.abs(this.stemOffsetSec - nextOffset) < 0.0005) return
    this.clearInstrumentalStem()
    if (!stemUrl) {
      this.graph?.setStemBypassVocal(false)
      this.applyStemBlend()
      return
    }
    this.stemUrl = stemUrl
    this.stemOffsetSec = nextOffset
    const el = new Audio()
    el.crossOrigin = 'anonymous'
    el.preload = 'auto'
    el.src = stemUrl
    el.addEventListener('loadedmetadata', this.syncStemAudio)
    el.addEventListener('canplay', this.syncStemAudio)
    el.load()
    this.stemEl = el
    this.attachStemToGraph()
    this.syncStemAudio()
  }

  private clearInstrumentalStem(): void {
    this.stemUrl = null
    this.stemOffsetSec = 0
    if (this.stemGain) {
      try { this.stemGain.disconnect() } catch { /* ignore */ }
      this.stemGain = undefined
    }
    if (this.stemSource) {
      try { this.stemSource.disconnect() } catch { /* ignore */ }
      this.stemSource = undefined
    }
    if (this.stemEl) {
      this.stemEl.removeEventListener('loadedmetadata', this.syncStemAudio)
      this.stemEl.removeEventListener('canplay', this.syncStemAudio)
      this.stemEl.pause()
      this.stemEl.removeAttribute('src')
      this.stemEl.load()
      this.stemEl = undefined
    }
    if (this.graph && this.ctx) {
      this.graph.setStemBypassVocal(false)
      this.graph.sourceGain.gain.setTargetAtTime(1, this.ctx.currentTime, 0.015)
    }
  }

  private attachStemToGraph(): void {
    if (!this.stemEl || !this.ctx || !this.graph || this.stemSource) return
    try {
      this.stemSource = this.ctx.createMediaElementSource(this.stemEl)
      this.stemGain = this.ctx.createGain()
      this.stemGain.gain.value = 0
      this.stemSource.connect(this.stemGain).connect(this.graph.inputBus)
      this.graph.setStemBypassVocal(true)
      this.applyStemBlend()
    } catch {
      this.clearInstrumentalStem()
    }
  }

  private applyStemBlend(): void {
    if (!this.graph || !this.ctx) return
    const now = this.ctx.currentTime
    if (this.stemGain && this.stemUrl) {
      const vocal = this.fx.masterBypass ? 0 : Math.min(1, Math.max(0, this.fx.vocalRemoval))
      this.graph.setStemBypassVocal(true)
      this.graph.sourceGain.gain.setTargetAtTime(1 - vocal, now, 0.015)
      this.stemGain.gain.setTargetAtTime(vocal, now, 0.015)
    } else {
      this.graph.setStemBypassVocal(false)
      this.graph.sourceGain.gain.setTargetAtTime(1, now, 0.015)
    }
  }

  private syncStemAudio = (): void => {
    const stem = this.stemEl
    if (!stem) return
    const el = this.mediaEl
    stem.preservesPitch = true
    const rate = el.playbackRate
    if (stem.playbackRate !== rate) stem.playbackRate = rate
    const targetTime = Math.max(0, el.currentTime + this.stemOffsetSec)
    if (stem.readyState >= HTMLMediaElement.HAVE_METADATA && !stem.seeking && Math.abs(stem.currentTime - targetTime) > 0.045) {
      stem.currentTime = targetTime
    }
    if (this.wantPlay && !el.paused && !el.ended && !el.seeking && el.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) {
      if (stem.paused) void stem.play().catch(() => {})
    } else if (!stem.paused) {
      stem.pause()
    }
  }

  setLoop(a: number | null, b: number | null): void {
    this.loopA = a !== null && Number.isFinite(a) && a >= 0 ? a : null
    this.loopB = this.loopA !== null && b !== null && Number.isFinite(b) && b > this.loopA + 0.25 ? b : null
    this.watchLoop()
  }

  async setOutputDevice(deviceId: string): Promise<boolean> {
    if (this.disposed) return false
    this.deviceId = deviceId
    const output = this.outputTarget()
    const isCurrent = () => !this.disposed && this.deviceId === deviceId && this.outputTarget() === output
    this.outputRouting = this.outputRouting.then(async () => {
      if (!isCurrent()) return true
      if (!output.setSinkId) return !deviceId
      try {
        await output.setSinkId(deviceId)
        return true
      } catch {
        if (!isCurrent()) return true
        if (deviceId) await output.setSinkId('').catch(() => {})
        return !isCurrent()
      }
    })
    return this.outputRouting
  }

  private outputTarget(): (AudioContext | HTMLMediaElement) & { setSinkId?(id: string): Promise<void> } {
    if (this.mode === 'cors_unsupported') return this.nativeAudio ?? this.mediaEl
    return this.graph && this.ctx ? this.ctx : this.mediaEl
  }

  private applyCurrentOutputDevice(): void {
    const deviceId = this.deviceId
    void this.setOutputDevice(deviceId).then((ok) => {
      if (!ok) this.onOutputWarning?.(deviceId
        ? 'Audio output device unavailable; using system default'
        : 'Could not switch back to system default output')
    })
  }

  async play(): Promise<void> {
    if (this.disposed || this.terminalError) return
    this.wantPlay = true
    const revision = ++this.playRevision
    if (this.hlsRecovering) {
      this.hlsWasPlaying = true
      if (this.mediaEl.readyState >= HTMLMediaElement.HAVE_METADATA && !this.mediaEl.error) {
        this.resumeRecoveredHls?.()
      }
      return
    }
    await this.sourceReady
    if (this.disposed || !this.wantPlay || this.terminalError || revision !== this.playRevision) return
    if (this.ctx && this.ctx.state !== 'running') await this.ctx.resume()
    if (this.disposed || !this.wantPlay || this.terminalError || revision !== this.playRevision) return
    await this.mediaEl.play()
  }

  pause(): void {
    this.wantPlay = false
    this.hlsWasPlaying = false
    this.playRevision++
    this.mediaEl.pause()
    this.nativeAudio?.pause()
    this.stemEl?.pause()
    this.watchLoop()
  }

  hasPlayIntent(): boolean {
    return this.wantPlay
  }

  isRecovering(): boolean {
    return this.hlsRecovering || Boolean(this.corsAttemptUrl)
  }

  async resume(): Promise<void> {
    await this.sourceReady
    if (this.disposed) return
    if (this.ctx && this.ctx.state !== 'running') await this.ctx.resume()
  }

  setAudioTap(cb: ((sampleRate: number, left: Float32Array, right: Float32Array, sourceTime: number, capturedAt: number) => void) | null): void {
    this.audioTapCb = cb
    if (!cb) {
      this.teardownAudioTap()
      return
    }
    this.attachAudioTap()
  }

  private attachAudioTap(): void {
    if (!this.audioTapCb || !this.ctx || !this.graph) return
    const output = this.graph.outputNode
    if (this.audioTap && this.audioTapAttachedTo === output) return
    this.teardownAudioTap()
    const ctx = this.ctx
    this.audioTap = createBackingTap(ctx, captureUrl, ({ left, right, time, capturedAt }) => {
      this.audioTapCb?.(ctx.sampleRate, left, right, time, capturedAt)
    })
    output.connect(this.audioTap.input)
    this.audioTapAttachedTo = output
  }

  private teardownAudioTap(): void {
    if (this.audioTap) {
      try { this.audioTapAttachedTo?.disconnect(this.audioTap.input) } catch { /* already detached */ }
      this.audioTap.stop()
      this.audioTap = undefined
    }
    this.audioTapAttachedTo = undefined
  }

  destroy(): void {
    if (this.disposed) return
    this.disposed = true
    this.mediaEl.removeEventListener('play', this.onPlay)
    this.mediaEl.removeEventListener('pause', this.onPause)
    this.mediaEl.removeEventListener('ended', this.onEnded)
    this.mediaEl.removeEventListener('error', this.onMediaError)
    this.mediaEl.removeEventListener('emptied', this.resetHistory)
    this.mediaEl.removeEventListener('timeupdate', this.onMediaTime)
    this.mediaEl.removeEventListener('loadedmetadata', this.onMetadata)
    for (const event of ['playing', 'waiting', 'seeking', 'seeked', 'ratechange', 'volumechange', 'timeupdate']) {
      this.mediaEl.removeEventListener(event, this.syncNativeAudio)
      this.mediaEl.removeEventListener(event, this.syncStemAudio)
    }
    cancelAnimationFrame(this.loopFrame)
    this.pause()
    this.destroyHls()
    this.finishSourceLoad?.()
    this.releaseNativeAudio()
    this.clearInstrumentalStem()
    this.mediaEl.removeAttribute('src')
    this.mediaEl.load()
    this.teardownAudioTap()
    this.graph?.destroy()
    if (this.ctx) void this.ctx.close().catch(() => {})
    this.setMode('idle')
  }

  private ensureGraph(): void {
    if (this.graph || this.mode === 'unsupported') return
    try {
      const ctx = new AudioContext()
      this.ctx = ctx
      this.graph = createMediaDsp(ctx, this.mediaEl, loadStretch, this.fx, (mode) => {
        if (this.graph && this.mode !== 'cors_unsupported' && this.mediaEl.readyState >= HTMLMediaElement.HAVE_METADATA) {
          this.setMode(mode)
        }
      }, undefined, vocalUrl)
      if (this.audioTapCb) this.attachAudioTap()
      if (this.stemEl) this.attachStemToGraph()
      this.setMode(this.graph.mode())
    } catch {
      if (this.ctx) void this.ctx.close().catch(() => {})
      this.ctx = undefined
      this.setMode('unsupported')
    }
  }

  private setMode(mode: LocalDspMode): void {
    if (this.mode === mode) return
    this.mode = mode
    this.onStatus?.(mode)
  }

  private onPlay = (): void => {
    if (this.hls && !this.wantPlay) {
      this.mediaEl.pause()
      return
    }
    if (this.hls) this.hlsWasPlaying = true
    void this.resume().catch(() => {})
    this.watchLoop()
  }

  private onPause = (): void => {
    if (!this.mediaEl.error && !this.hlsRecovering) {
      this.hlsWasPlaying = false
    }
    this.syncNativeAudio()
    this.watchLoop()
  }

  private loadHls(url: string): void {
    const hls = new Hls({ enableInterstitialPlayback: false })
    this.hls = hls
    let mediaRecoveries = 0
    let networkRetries = 0

    const recover = (mediaError: boolean, transient: boolean, message: string): void => {
      if (this.hls !== hls) return
      this.hlsWasPlaying ||= this.wantPlay && !this.mediaEl.paused && !this.mediaEl.ended
      const startPosition = this.mediaEl.currentTime > 0 ? this.mediaEl.currentTime : -1
      this.hlsRecovering = true
      clearTimeout(this.hlsRecoveryTimer)
      try {
        if (mediaError && mediaRecoveries < 2) {
          mediaRecoveries++
          const wasLoading = hls.loadingEnabled
          hls.recoverMediaError()
          // HLS.js stops its loaders before emitting a fatal error to the application.
          if (!wasLoading && hls.levels.length) hls.startLoad(startPosition)
        } else if (!mediaError && transient && networkRetries < 1) {
          networkRetries++
          if (hls.levels.length) hls.startLoad(startPosition)
          else hls.loadSource(url)
        } else {
          this.failHls(message)
          return
        }
      } catch {
        this.failHls(message)
        return
      }
      if (mediaError && this.hls === hls && this.hlsRecovering) {
        this.hlsRecoveryTimer = setTimeout(() => recover(mediaError, transient, message), 30_000)
      }
    }
    this.recoverNativeHlsError = (message) => {
      if (!this.hlsRecovering) recover(true, true, message)
    }
    this.resumeRecoveredHls = () => {
      if (this.hls !== hls || !this.hlsRecovering || this.mediaEl.error ||
          this.mediaEl.readyState < HTMLMediaElement.HAVE_METADATA) return
      clearTimeout(this.hlsRecoveryTimer)
      this.hlsRecovering = false
      if (this.wantPlay && this.hlsWasPlaying && this.mediaEl.paused) void this.mediaEl.play().catch(() => {})
    }
    hls.on(Hls.Events.FRAG_BUFFERED, () => {
      if (this.hls === hls) this.resumeRecoveredHls?.()
    })
    hls.on(Hls.Events.ERROR, (_event, data) => {
      if (!data.fatal || this.hls !== hls) return
      const message = `HLS playback failed (${data.details}).`
      if (data.type === Hls.ErrorTypes.MEDIA_ERROR) recover(true, true, message)
      else if (data.type === Hls.ErrorTypes.NETWORK_ERROR) {
        const code = data.response?.code ?? 0
        recover(false, code < 400 || code >= 500 || code === 408 || code === 429, message)
      } else this.failHls(message)
    })
    hls.loadSource(url)
    if (this.hls === hls) hls.attachMedia(this.mediaEl)
  }

  private failHls(message: string): void {
    this.terminalError = true
    this.pause()
    this.destroyHls()
    this.onError?.(message)
  }

  private destroyHls(): void {
    const hls = this.hls
    this.hls = undefined
    clearTimeout(this.hlsRecoveryTimer)
    this.hlsRecoveryTimer = undefined
    this.hlsRecovering = false
    this.hlsWasPlaying = false
    this.recoverNativeHlsError = undefined
    this.resumeRecoveredHls = undefined
    hls?.destroy()
  }

  private onMetadata = (): void => {
    this.corsAttemptUrl = undefined
    if (this.mode === 'cors_unsupported') {
      this.startNativeAudio()
    } else {
      this.ensureGraph()
      if (this.graph) {
        this.graph.setConnected(true)
        this.graph.apply(this.fx)
        this.attachStemToGraph()
        this.applyStemBlend()
        this.setMode(this.graph.mode())
      }
      this.applyCurrentOutputDevice()
    }
    this.finishSourceLoad?.()
    this.resumeRecoveredHls?.()
    if (!this.mediaEl.paused) void this.resume().catch(() => {})
  }

  private onMediaError = (): void => {
    const error = this.mediaEl.error
    if (!error || this.terminalError) return
    if (this.corsAttemptUrl && this.mode !== 'cors_unsupported' && this.mediaEl.readyState < HTMLMediaElement.HAVE_METADATA) {
      const url = this.corsAttemptUrl
      this.setMode('cors_unsupported')
      this.mediaEl.removeAttribute('crossorigin')
      this.mediaEl.src = url
      this.mediaEl.load()
      return
    }
    const description = ['unknown error', 'loading was aborted', 'network error', 'decoding error', 'unsupported source'][error.code]
    const message = `Media playback failed (${description ?? 'unknown error'}).${error.message ? ` ${error.message}` : ''}`
    if (this.recoverNativeHlsError) {
      this.recoverNativeHlsError(message)
      return
    }
    this.terminalError = true
    this.corsAttemptUrl = undefined
    this.pause()
    this.finishSourceLoad?.()
    this.onError?.(message)
  }

  private startNativeAudio(): void {
    if (!this.graph || !this.ctx || this.nativeAudio) {
      this.applyCurrentOutputDevice()
      return
    }
    // The visible element is already owned by Web Audio. Keep its picture and transport,
    // and let an untapped element provide audio for the same resource.
    this.nativeClock = this.ctx.createGain()
    this.nativeClock.gain.value = 0
    this.graph.source.connect(this.nativeClock).connect(this.ctx.destination)
    const audio = new Audio(this.mediaEl.currentSrc)
    this.nativeAudio = audio
    audio.currentTime = this.mediaEl.currentTime
    this.applyCurrentOutputDevice()
    this.syncNativeAudio()
  }

  private releaseNativeAudio(): void {
    if (this.nativeClock) {
      this.graph?.source.disconnect(this.nativeClock)
      this.nativeClock.disconnect()
      this.nativeClock = undefined
    }
    if (this.nativeAudio) {
      this.nativeAudio.pause()
      this.nativeAudio.removeAttribute('src')
      this.nativeAudio.load()
      this.nativeAudio = undefined
    }
  }

  private syncNativeAudio = (): void => {
    const audio = this.nativeAudio
    if (!audio) return
    const el = this.mediaEl
    audio.volume = el.volume
    audio.muted = el.muted
    audio.preservesPitch = el.preservesPitch
    audio.playbackRate = el.playbackRate
    if (audio.readyState >= HTMLMediaElement.HAVE_METADATA && !audio.seeking && Math.abs(audio.currentTime - el.currentTime) > 0.15) {
      audio.currentTime = el.currentTime
    }
    if (this.wantPlay && !el.paused && !el.ended && !el.seeking && el.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) {
      if (audio.paused) void audio.play().catch(() => {})
    } else audio.pause()
  }

  private resetHistory = (): void => {
    this.graph?.resetHistory()
  }

  private onEnded = (): void => {
    this.hlsWasPlaying = false
    this.syncNativeAudio()
    if (this.wantPlay && this.loopA !== null && this.loopB !== null && this.loopB > this.loopA) {
      this.mediaEl.currentTime = this.loopA
      void this.mediaEl.play().catch(() => {})
    } else {
      this.wantPlay = false
    }
    this.watchLoop()
  }

  private onMediaTime = (): void => {
    const el = this.mediaEl
    // A network restart can keep using buffered audio without emitting FRAG_BUFFERED.
    if (this.hlsRecovering && !el.paused && !el.seeking && el.readyState >= HTMLMediaElement.HAVE_FUTURE_DATA) {
      this.resumeRecoveredHls?.()
    }
    this.enforceLoop()
  }

  private enforceLoop = (): void => {
    const el = this.mediaEl
    if (!el.paused && !el.ended && !el.seeking && this.loopA !== null && this.loopB !== null && el.currentTime >= this.loopB) {
      el.currentTime = this.loopA
    }
  }

  private watchLoop = (): void => {
    const active = !this.disposed && !this.mediaEl.paused && !this.mediaEl.ended && this.loopB !== null
    if (active && !this.loopFrame) {
      this.loopFrame = requestAnimationFrame(() => {
        this.loopFrame = 0
        this.enforceLoop()
        this.watchLoop()
      })
    } else if (!active && this.loopFrame) {
      cancelAnimationFrame(this.loopFrame)
      this.loopFrame = 0
    }
  }
}
