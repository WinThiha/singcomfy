import { ArrayBufferTarget, Muxer } from 'mp4-muxer'
import type { RecorderAudioChunk, RecorderLayout, RecorderVideoRect } from '@shared/types'
import { concatStemChunks, renderMixedAudioBuffer, type AudioStem, type ListeningMode, type MixSettings, type MixCurves } from './mixEngine'
import { drawVisualizer, type VisualizerStyle } from './visualizers'

import { cameraFilter, type CameraBackground, type CameraEffects } from './cameraEffects'
import type { StyleSelection } from './mixEngine'
import micModule from '../../dsp/capture.js?url&no-inline'

export const RECORD_WIDTH = 1080
export const RECORD_HEIGHT = 1920
export const RECORD_FPS = 30

export interface EncodedVideoPacket {
  data: Uint8Array
  type: 'key' | 'delta'
  timestamp: number
  duration: number
}

export interface RecordedTake {
  setup?: import('./profiles').CaptureSetup
  durationSec: number
  style?: StyleSelection
  checkedLevel?: number
  audioGaps: number
  layout: RecorderLayout
  listeningMode: ListeningMode
  songTitle: string
  previewVideoUrl: string
  vocalStem: AudioStem | null
  backingStem: AudioStem | null
  /** Present when encoded with WebCodecs H.264 (fast MP4 mux path). */
  videoPackets: EncodedVideoPacket[]
  videoDecoderConfig?: VideoDecoderConfig
  /** Present when falling back to MediaRecorder WebM. */
  fallbackWebmBlob?: Blob
}

export interface CompositorFrameState {
  layout: RecorderLayout
  showWatermark: boolean
  songTitle: string
  effects: CameraEffects
  background: CameraBackground
  cameraVideo: HTMLVideoElement | null
  karaokeVideo: HTMLVideoElement | null
  /** Normalized crop rect (0..1) inside karaokeVideo (for Sing Browser capture). */
  karaokeCrop: RecorderVideoRect | null
  /** Optional user-picked background image or video for Audio / Visualizer mode. */
  backdropMedia: HTMLImageElement | HTMLVideoElement | null
  /** Visualizer style for Audio mode ('off' hides it). */
  visualizerStyle: VisualizerStyle
  /** Optional 0..1 frequency/amplitude bars for Audio + Visualizer mode. */
  visualizerBins: Float32Array
  /** Elapsed clock in seconds for smooth animated visualizers. */
  timeSec: number
  brandIcon: HTMLImageElement | null
}

function drawCover(
  ctx: CanvasRenderingContext2D,
  video: HTMLVideoElement | HTMLCanvasElement | HTMLImageElement,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  mirror = false,
  crop: RecorderVideoRect | null = null,
): void {
  const vw = video instanceof HTMLVideoElement ? video.videoWidth : video.width
  const vh = video instanceof HTMLVideoElement ? video.videoHeight : video.height
  if (vw <= 0 || vh <= 0) return

  const sxBase = crop ? crop.x * vw : 0
  const syBase = crop ? crop.y * vh : 0
  const swBase = crop ? crop.width * vw : vw
  const shBase = crop ? crop.height * vh : vh
  if (swBase <= 2 || shBase <= 2) return

  const srcAspect = swBase / shBase
  const dstAspect = dw / dh
  let sx = sxBase
  let sy = syBase
  let sw = swBase
  let sh = shBase

  if (srcAspect > dstAspect) {
    sw = shBase * dstAspect
    sx = sxBase + (swBase - sw) / 2
  } else {
    sh = swBase / dstAspect
    sy = syBase + (shBase - sh) / 2
  }

  ctx.save()
  ctx.beginPath()
  ctx.rect(dx, dy, dw, dh)
  ctx.clip()
  if (mirror) {
    ctx.translate(dx + dw, dy)
    ctx.scale(-1, 1)
    ctx.drawImage(video, sx, sy, sw, sh, 0, 0, dw, dh)
  } else {
    ctx.drawImage(video, sx, sy, sw, sh, dx, dy, dw, dh)
  }
  ctx.restore()
}

// Tiny reusable offscreen canvas for fast GPU-friendly backdrop blur (avoids 35ms/frame CSS Gaussian blur).
let blurScratchCanvas: HTMLCanvasElement | null = null
let blurScratchCtx: CanvasRenderingContext2D | null = null

function drawContainWithBackdrop(
  ctx: CanvasRenderingContext2D,
  video: HTMLVideoElement,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  crop: RecorderVideoRect | null = null,
): void {
  const vw = video.videoWidth
  const vh = video.videoHeight
  if (vw <= 0 || vh <= 0) return

  const sx = crop ? crop.x * vw : 0
  const sy = crop ? crop.y * vh : 0
  const sw = crop ? crop.width * vw : vw
  const sh = crop ? crop.height * vh : vh
  if (sw <= 2 || sh <= 2) return

  // Fast downscale-upscale ambient blur behind letterboxed karaoke video so 16:9 lyrics are never clipped.
  ctx.save()
  ctx.beginPath()
  ctx.rect(dx, dy, dw, dh)
  ctx.clip()

  if (!blurScratchCanvas) {
    blurScratchCanvas = document.createElement('canvas')
    blurScratchCanvas.width = 48
    blurScratchCanvas.height = 36
    blurScratchCtx = blurScratchCanvas.getContext('2d', { alpha: false })
  }
  if (blurScratchCanvas && blurScratchCtx) {
    blurScratchCtx.drawImage(video, sx, sy, sw, sh, 0, 0, blurScratchCanvas.width, blurScratchCanvas.height)
    ctx.imageSmoothingEnabled = true
    ctx.imageSmoothingQuality = 'high'
    ctx.drawImage(blurScratchCanvas, dx - 16, dy - 16, dw + 32, dh + 32)
    ctx.fillStyle = 'rgba(8, 7, 13, 0.52)'
    ctx.fillRect(dx, dy, dw, dh)
  }

  const srcAspect = sw / sh
  const dstAspect = dw / dh
  let rw = dw
  let rh = dh
  if (srcAspect > dstAspect) {
    rh = dw / srcAspect
  } else {
    rw = dh * srcAspect
  }
  const rx = dx + (dw - rw) / 2
  const ry = dy + (dh - rh) / 2
  ctx.drawImage(video, sx, sy, sw, sh, rx, ry, rw, rh)
  ctx.restore()
}

function drawRoundedRect(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number,
): void {
  const radius = Math.min(r, w / 2, h / 2)
  ctx.beginPath()
  ctx.moveTo(x + radius, y)
  ctx.arcTo(x + w, y, x + w, y + h, radius)
  ctx.arcTo(x + w, y + h, x, y + h, radius)
  ctx.arcTo(x, y + h, x, y, radius)
  ctx.arcTo(x, y, x + w, y, radius)
  ctx.closePath()
}

function drawWatermark(ctx: CanvasRenderingContext2D, brandIcon: HTMLImageElement | null): void {
  // Top-left safe zone avoids TikTok/Reels right-hand buttons and bottom captions.
  const padX = 20
  const x = 36
  const y = 44
  const h = 58
  ctx.save()
  ctx.font = '700 26px system-ui, -apple-system, "Segoe UI", sans-serif'
  const label = 'SingComfy'
  const textWidth = ctx.measureText(label).width
  const iconSize = brandIcon && brandIcon.complete && brandIcon.naturalWidth > 0 ? 32 : 0
  const gap = iconSize ? 12 : 0
  const w = padX * 2 + iconSize + gap + textWidth

  drawRoundedRect(ctx, x, y, w, h, 29)
  ctx.fillStyle = 'rgba(12, 10, 18, 0.56)'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.lineWidth = 1.5
  ctx.stroke()

  if (iconSize && brandIcon) {
    ctx.drawImage(brandIcon, x + padX, y + (h - iconSize) / 2, iconSize, iconSize)
  }
  ctx.fillStyle = 'rgba(255, 255, 255, 0.92)'
  ctx.textBaseline = 'middle'
  ctx.fillText(label, x + padX + iconSize + gap, y + h / 2 + 1)
  ctx.restore()
}

function drawCamera(ctx: CanvasRenderingContext2D, state: CompositorFrameState, top: number): void {
  const camera = state.cameraVideo!
  const fx = state.effects
  const w = RECORD_WIDTH, h = RECORD_HEIGHT - top
  const foreground = state.background.compose(camera, fx)
  ctx.save()
  if (fx.background !== 'None') {
    const media = state.backdropMedia
    if (fx.background === 'Replace' && media &&
        (media instanceof HTMLVideoElement ? media.readyState >= 2 : media.naturalWidth > 0)) {
      drawCover(ctx, media, 0, top, w, h)
    } else {
      ctx.filter = 'blur(14px)'
      drawCover(ctx, state.background.blurSource ?? camera, 0, top, w, h, true)
    }
  }
  ctx.filter = cameraFilter(fx)
  if (foreground) drawCover(ctx, foreground, 0, top, w, h, true)
  ctx.restore()
}

export function renderCompositorFrame(
  ctx: CanvasRenderingContext2D,
  state: CompositorFrameState,
): void {
  const cw = ctx.canvas.width
  const ch = ctx.canvas.height
  const w = RECORD_WIDTH
  const h = RECORD_HEIGHT
  ctx.save()
  if (cw !== w || ch !== h) {
    ctx.scale(cw / w, ch / h)
  }

  // Base dark background
  const bg = ctx.createLinearGradient(0, 0, 0, h)
  bg.addColorStop(0, '#130d1e')
  bg.addColorStop(0.5, '#0c0a12')
  bg.addColorStop(1, '#160d24')
  ctx.fillStyle = bg
  ctx.fillRect(0, 0, w, h)

  const hasKaraoke = Boolean(state.karaokeVideo && state.karaokeVideo.videoWidth > 0 && state.karaokeVideo.videoHeight > 0)
  const hasCamera = Boolean(state.cameraVideo && state.cameraVideo.videoWidth > 0 && state.cameraVideo.videoHeight > 0)

  if (state.layout === 'split') {
    const splitY = Math.round(h * 0.44)
    if (hasKaraoke && state.karaokeVideo) {
      drawContainWithBackdrop(ctx, state.karaokeVideo, 0, 0, w, splitY, state.karaokeCrop)
    } else {
      ctx.save()
      ctx.fillStyle = 'rgba(255, 255, 255, 0.04)'
      ctx.fillRect(0, 0, w, splitY)
      ctx.fillStyle = 'rgba(255, 255, 255, 0.5)'
      ctx.font = '600 30px system-ui, -apple-system, "Segoe UI", sans-serif'
      ctx.textAlign = 'center'
      ctx.textBaseline = 'middle'
      ctx.fillText(state.songTitle || 'Karaoke Video', w / 2, splitY / 2)
      ctx.restore()
    }

    if (hasCamera && state.cameraVideo) {
      drawCamera(ctx, state, splitY)
    } else {
      ctx.save()
      ctx.fillStyle = 'rgba(255, 255, 255, 0.03)'
      ctx.fillRect(0, splitY, w, h - splitY)
      ctx.fillStyle = 'rgba(255, 255, 255, 0.45)'
      ctx.font = '600 30px system-ui, -apple-system, "Segoe UI", sans-serif'
      ctx.textAlign = 'center'
      ctx.textBaseline = 'middle'
      ctx.fillText('Camera Preview', w / 2, splitY + (h - splitY) / 2)
      ctx.restore()
    }

    // Subtle divider line
    ctx.save()
    const lineGrad = ctx.createLinearGradient(0, splitY, w, splitY)
    lineGrad.addColorStop(0, 'rgba(255, 61, 139, 0.15)')
    lineGrad.addColorStop(0.5, 'rgba(255, 61, 139, 0.75)')
    lineGrad.addColorStop(1, 'rgba(124, 92, 255, 0.15)')
    ctx.fillStyle = lineGrad
    ctx.fillRect(0, splitY - 2, w, 4)
    ctx.restore()
  } else if (state.layout === 'camera') {
    if (hasCamera && state.cameraVideo) {
      drawCamera(ctx, state, 0)
    } else {
      ctx.save()
      ctx.fillStyle = 'rgba(255, 255, 255, 0.5)'
      ctx.font = '600 34px system-ui, -apple-system, "Segoe UI", sans-serif'
      ctx.textAlign = 'center'
      ctx.textBaseline = 'middle'
      ctx.fillText('Enable Camera for Selfie Mode', w / 2, h / 2)
      ctx.restore()
    }
  } else {
    // Audio + Visualizer mode (no screen capture — clean visualizer card or optional user backdrop)
    const backdrop = state.backdropMedia
    const hasBackdropImage = backdrop instanceof HTMLImageElement && backdrop.complete && backdrop.naturalWidth > 0
    const hasBackdropVideo = backdrop instanceof HTMLVideoElement && backdrop.videoWidth > 0 && backdrop.videoHeight > 0

    if (hasBackdropVideo) {
      drawCover(ctx, backdrop, 0, 0, w, h, false)
      ctx.fillStyle = 'rgba(10, 8, 16, 0.42)'
      ctx.fillRect(0, 0, w, h)
    } else if (hasBackdropImage) {
      const iw = backdrop.naturalWidth
      const ih = backdrop.naturalHeight
      const srcAspect = iw / ih
      const dstAspect = w / h
      let sx = 0
      let sy = 0
      let sw = iw
      let sh = ih
      if (srcAspect > dstAspect) {
        sw = ih * dstAspect
        sx = (iw - sw) / 2
      } else {
        sh = iw / dstAspect
        sy = (ih - sh) / 2
      }
      ctx.drawImage(backdrop, sx, sy, sw, sh, 0, 0, w, h)
      ctx.fillStyle = 'rgba(10, 8, 16, 0.42)'
      ctx.fillRect(0, 0, w, h)
    } else {
      ctx.save()
      const rad = ctx.createRadialGradient(w / 2, h * 0.46, 40, w / 2, h * 0.46, 500)
      rad.addColorStop(0, 'rgba(255, 61, 139, 0.28)')
      rad.addColorStop(0.55, 'rgba(124, 92, 255, 0.14)')
      rad.addColorStop(1, 'rgba(12, 10, 18, 0)')
      ctx.fillStyle = rad
      ctx.fillRect(0, 0, w, h)
      ctx.restore()
    }

    drawVisualizer(ctx, state.visualizerStyle, state.visualizerBins, w, h, state.timeSec)

    if (state.songTitle) {
      ctx.save()
      ctx.fillStyle = 'rgba(255, 255, 255, 0.94)'
      ctx.font = '700 40px system-ui, -apple-system, "Segoe UI", sans-serif'
      ctx.textAlign = 'center'
      ctx.textBaseline = 'middle'
      const title = state.songTitle.length > 38 ? `${state.songTitle.slice(0, 36)}…` : state.songTitle
      ctx.fillText(title, w / 2, h - 300)
      ctx.restore()
    }
  }

  if (state.showWatermark) {
    drawWatermark(ctx, state.brandIcon)
  }
  ctx.restore()
}

async function pickSupportedVideoConfig(): Promise<VideoEncoderConfig | null> {
  if (typeof VideoEncoder === 'undefined') return null
  const candidates: VideoEncoderConfig[] = [
    {
      codec: 'avc1.640028',
      width: RECORD_WIDTH,
      height: RECORD_HEIGHT,
      bitrate: 5_000_000,
      framerate: RECORD_FPS,
    },
    {
      codec: 'avc1.420028',
      width: RECORD_WIDTH,
      height: RECORD_HEIGHT,
      bitrate: 4_500_000,
      framerate: RECORD_FPS,
    },
    {
      codec: 'avc1.42001f',
      width: RECORD_WIDTH,
      height: RECORD_HEIGHT,
      bitrate: 4_000_000,
      framerate: RECORD_FPS,
    },
  ]
  for (const cfg of candidates) {
    try {
      const res = await VideoEncoder.isConfigSupported(cfg)
      if (res.supported) return res.config ?? cfg
    } catch {
      // try next profile
    }
  }
  return null
}

function buildPreviewMp4Blob(
  packets: EncodedVideoPacket[],
  decoderConfig?: VideoDecoderConfig,
): Blob {
  const target = new ArrayBufferTarget()
  const muxer = new Muxer({
    target,
    video: {
      codec: 'avc',
      width: RECORD_WIDTH,
      height: RECORD_HEIGHT,
    },
    fastStart: 'in-memory',
  })
  let first = true
  for (const pkt of packets) {
    const chunk = new EncodedVideoChunk({
      type: pkt.type,
      timestamp: pkt.timestamp,
      duration: pkt.duration,
      data: pkt.data,
    })
    if (first && decoderConfig) {
      muxer.addVideoChunk(chunk, { decoderConfig })
      first = false
    } else {
      muxer.addVideoChunk(chunk)
    }
  }
  muxer.finalize()
  return new Blob([target.buffer], { type: 'video/mp4' })
}

interface MicBlock {
  frame: number
  mono: Float32Array
}

interface MicClockPoint {
  micFrame: number
  videoFrame: number // elapsed video time in microphone sample units
}

// At a digital dropout, taper just the adjoining 2 ms instead of stepping
// between silence and an arbitrary point in a waveform.
function fadeGaps(data: Float32Array, sampleRate: number): void {
  const fade = Math.round(sampleRate * 0.002)
  let start = 0
  for (let i = 0; i <= data.length; i++) {
    if (i < data.length && data[i] === 0) continue
    if (start === 0 || i === data.length || i - start >= sampleRate / 1000) {
      for (let n = 0; n < fade; n++) {
        if (start > n) data[start - 1 - n] *= n / fade
        if (i + n < data.length) data[i + n] *= n / fade
      }
    }
    start = i + 1
  }
}

function buildVocalStem(blocks: MicBlock[], clock: MicClockPoint[], sampleRate: number): AudioStem | null {
  if (!blocks.length) return null
  const first = clock[0]
  const last = clock[clock.length - 1]
  if (!last.videoFrame || last.micFrame === first.micFrame) return null
  // Place blocks by capture time. Missing blocks stay silent, and messages
  // queued before the take began cannot push the rest of the track later.
  const input = new Float32Array(last.micFrame - first.micFrame)
  for (const { frame, mono } of blocks) {
    const start = frame - first.micFrame
    if (start >= input.length || start + mono.length <= 0) continue
    input.set(mono.subarray(Math.max(0, -start), input.length - start), Math.max(0, start))
  }

  fadeGaps(input, sampleRate)

  // Use a single take-wide clock ratio instead of piecewise 1-second resampling.
  // Main-thread/quantum jitter in 1-second slices otherwise causes audible pitch warble and gaps.
  const output = new Float32Array(last.videoFrame)
  const rawRate = input.length / last.videoFrame
  const rate = rawRate >= 0.99 && rawRate <= 1.01 ? rawRate : 1
  for (let j = 0; j < output.length; j++) {
    const pos = j * rate
    const index = Math.floor(pos)
    if (index >= input.length) break
    const next = input[index + 1] ?? input[index]
    output[j] = input[index] + (next - input[index]) * (pos - index)
  }
  return { sampleRate, left: output, right: output }
}

export class RecorderSession {
  private readonly canvas: HTMLCanvasElement
  private readonly ctx: CanvasRenderingContext2D
  private encoder: VideoEncoder | null = null
  private mediaRecorder: MediaRecorder | null = null
  private fallbackChunks: Blob[] = []
  private videoPackets: EncodedVideoPacket[] = []
  private videoDecoderConfig?: VideoDecoderConfig
  private vocalChunks: MicBlock[] = []
  private vocalSampleRate = 48000
  private vocalClock: MicClockPoint[] = []
  private backingChunks: Array<{ left: Float32Array; right: Float32Array }> = []
  private readonly backingSampleRate = 48000
  private backingNextFrame = 0
  private backingClock?: { stream: number; rate: number; origin: number; nextTime: number; fraction: number; driftCount: number }
  private audioGaps = 0
  private lastBackingPeak = 0

  readBackingLevel(): number {
    const peak = this.lastBackingPeak
    this.lastBackingPeak = 0
    return peak
  }
  private micCtx: AudioContext | null = null
  private micWorklet: AudioWorkletNode | null = null
  private micSink: GainNode | null = null
  private frameTimer: number | null = null
  private startPerfMs = 0
  private capturing = false
  private lastVideoTimestampUs = -1
  private encodedFrames = 0
  private stopped = false

  constructor(
    private readonly layout: RecorderLayout,
    private readonly listeningMode: ListeningMode,
    private readonly songTitle: string,
    private readonly getFrameState: () => CompositorFrameState,
    private readonly micStream: MediaStream | null,
    private readonly previewCanvas: HTMLCanvasElement | null = null,
    private readonly outputDeviceId = '',
  ) {
    this.canvas = document.createElement('canvas')
    this.canvas.width = RECORD_WIDTH
    this.canvas.height = RECORD_HEIGHT
    const ctx = this.canvas.getContext('2d', { alpha: false })
    if (!ctx) throw new Error('Could not initialize 2D canvas context')
    this.ctx = ctx
  }

  onCheckFrame?: (time: number, frame: HTMLCanvasElement) => void

  async playReference(samples: Float32Array, tick: (ms: number) => void): Promise<number> {
    const ctx = this.micCtx
    if (!ctx) throw Error('Select a working microphone first.')
    const routable = ctx as AudioContext & { setSinkId?(id: string): Promise<void> }
    if (this.outputDeviceId && routable.setSinkId) {
      await routable.setSinkId(this.outputDeviceId).catch(() => {})
    }
    const source = ctx.createBufferSource()
    source.buffer = ctx.createBuffer(1, samples.length, 48000)
    source.buffer.getChannelData(0).set(samples)
    source.connect(ctx.destination)
    const start = ctx.currentTime + .2
    source.start(start)
    let origin = 0
    while (!this.stopped && ctx.currentTime < start + 4.4) {
      await new Promise(resolve => setTimeout(resolve, 20))
      const stamp = ctx.getOutputTimestamp()
      if (stamp.performanceTime && stamp.contextTime) {
        origin = stamp.performanceTime + (start - stamp.contextTime) * 1000 - this.startPerfMs
        tick(performance.now() - this.startPerfMs - origin)
      }
    }
    if (!origin || this.stopped) throw Error('Output timing unavailable. Retry or skip.')
    this.pushBackingChunk(48000, samples, samples, 0, performance.timeOrigin + this.startPerfMs + origin + samples.length / 48)
    return Math.round(origin * 48)
  }

  pushBackingChunk(sampleRate: number, left: Float32Array, right: Float32Array, sourceTime: number,
    capturedAt: number, stream = 0): void {
    if (this.stopped || !this.capturing) return
    const rate = this.backingSampleRate
    const duration = left.length / sampleRate
    const elapsed = (performance.now() - this.startPerfMs) / 1000
    const wall = (capturedAt - performance.timeOrigin - this.startPerfMs) / 1000 - duration
    if (wall + duration <= 0 || elapsed - wall > 5 || wall > elapsed + 1) return

    // Anchor once per stream. Ignore single-packet IPC jitter, but re-anchor on real stalls (>250ms sustained).
    let clock = this.backingClock
    const wallDrift = clock ? Math.abs(sourceTime - clock.origin - wall) : 0
    if (clock) {
      clock.driftCount = wallDrift > 0.25 ? clock.driftCount + 1 : 0
    }
    const boundary = !clock || clock.stream !== stream || clock.rate !== sampleRate ||
      Math.abs(sourceTime - clock.nextTime) > duration * 0.65 ||
      (clock.driftCount >= 4)
    if (!clock || boundary) {
      if (clock) this.audioGaps++
      clock = this.backingClock = { stream, rate: sampleRate, origin: sourceTime - wall, nextTime: sourceTime, fraction: 0, driftCount: 0 }
    }
    clock.nextTime = sourceTime + duration
    const start = boundary ? Math.round(wall * rate) : this.backingNextFrame
    // Nudge sustained clock skew gradually. Ignore sub-frame scheduling jitter.
    const skew = wall * rate - start
    const correction = Math.abs(skew) > rate * 0.02 ? Math.max(-1, Math.min(1, skew * 0.001)) : 0
    const exact = duration * rate + clock.fraction + correction
    const frames = Math.round(exact)
    clock.fraction = exact - frames
    const first = Math.max(start, this.backingNextFrame)
    const count = start + frames - first
    if (count <= 0 || first + count > (elapsed + 1) * rate) return
    const previous = this.backingChunks.at(-1)
    if (first > this.backingNextFrame) {
      const silence = new Float32Array(first - this.backingNextFrame)
      this.backingChunks.push({ left: silence, right: silence })
    }
    const resample = (input: Float32Array): Float32Array => {
      const output = new Float32Array(count)
      for (let i = 0; i < count; i++) {
        const pos = Math.min(input.length - 1, (first - start + i) * left.length / frames)
        const index = Math.floor(pos)
        const value = input[index] + ((input[index + 1] ?? input[index]) - input[index]) * (pos - index)
        output[i] = Number.isFinite(value) ? value : 0
      }
      return output
    }
    const block = { left: resample(left), right: resample(right) }
    for (let i = 0; i < count; i++) {
      this.lastBackingPeak = Math.max(this.lastBackingPeak, Math.abs(block.left[i]), Math.abs(block.right[i]))
    }
    if (boundary) {
      for (const channel of ['left', 'right'] as const) {
        const tail = previous?.[channel]
        for (let i = 0; i < Math.min(96, count); i++) {
          block[channel][i] *= i / 96
          if (tail && tail.length > i) tail[tail.length - 1 - i] *= i / 96
        }
      }
    }
    this.backingChunks.push(block)
    this.backingNextFrame = first + count
  }

  pushBrowserBackingChunk(chunk: RecorderAudioChunk): void {
    this.pushBackingChunk(chunk.sampleRate, chunk.left, chunk.right, chunk.sourceTime, chunk.capturedAt, chunk.streamId)
  }

  async start(): Promise<void> {
    try {
      await this.startCapture()
    } catch (error) {
      this.cancel()
      throw error
    }
  }

  private sampleMicClock(elapsedSec: number): void {
    if (!this.micCtx) return
    this.vocalClock.push({
      micFrame: Math.round(this.micCtx.currentTime * this.vocalSampleRate),
      videoFrame: Math.round(elapsedSec * this.vocalSampleRate),
    })
  }

  private async startCapture(): Promise<void> {
    if (this.stopped) return
    this.encodedFrames = 0
    this.lastVideoTimestampUs = -1

    // 1. Prepare vocal PCM capture BEFORE starting t=0 clock
    if (this.micStream) {
      const micCtx = new AudioContext({ sampleRate: 48000 })
      this.micCtx = micCtx
      this.vocalSampleRate = micCtx.sampleRate
      if (micCtx.state !== 'running') await micCtx.resume()
      if (this.stopped) return
      const src = micCtx.createMediaStreamSource(this.micStream)
      const settings = this.micStream.getAudioTracks()[0]?.getSettings() as MediaTrackSettings & { latency?: number }
      const latency = settings?.latency ?? 0
      const inputFrames = latency > 0 && latency < 1 ? Math.round(latency * micCtx.sampleRate) : 0
      const sink = micCtx.createGain()
      sink.gain.value = 0
      this.micSink = sink

      const pushVocal = (block: MicBlock): void => {
        if (this.stopped || !this.capturing) return
        this.vocalChunks.push({ frame: block.frame - inputFrames, mono: block.mono })
      }

      // Do not silently switch to a main-thread processor under video load.
      await micCtx.audioWorklet.addModule(micModule)
      if (this.stopped) return
      const worklet = new AudioWorkletNode(micCtx, 'singcomfy-mic-capture', {
        numberOfInputs: 1, numberOfOutputs: 1, channelCount: 1, channelCountMode: 'explicit',
      })
      worklet.port.onmessage = (event: MessageEvent<MicBlock>) => pushVocal(event.data)
      src.connect(worklet)
      worklet.connect(sink)
      sink.connect(micCtx.destination)
      this.micWorklet = worklet
    }

    // 2. Prepare video encoder BEFORE starting t=0 clock
    const videoConfig = await pickSupportedVideoConfig()
    if (this.stopped) return
    if (videoConfig) {
      const encoder = new VideoEncoder({
        output: (chunk, meta) => {
          const data = new Uint8Array(chunk.byteLength)
          chunk.copyTo(data)
          if (meta?.decoderConfig && !this.videoDecoderConfig) {
            this.videoDecoderConfig = meta.decoderConfig
          }
          this.videoPackets.push({
            data,
            type: chunk.type,
            timestamp: chunk.timestamp,
            duration: chunk.duration ?? Math.round(1_000_000 / RECORD_FPS),
          })
        },
        error: (err) => {
          console.error('SingComfy VideoEncoder error', err)
        },
      })
      this.encoder = encoder
      encoder.configure(videoConfig)
    } else {
      throw new Error('H.264 video encoding (WebCodecs) is not supported on this system.')
    }

    // 3. Latch shared t=0 wall-clock for video, vocal, and backing stems simultaneously
    this.startPerfMs = performance.now()
    this.sampleMicClock(0)
    this.capturing = true

    // Preserve elapsed time across missed frames.
    const tick = (): void => {
      if (this.stopped) return
      const elapsed = (performance.now() - this.startPerfMs) / 1000
      const lastPoint = this.vocalClock.at(-1)
      if (lastPoint && elapsed >= lastPoint.videoFrame / this.vocalSampleRate + 1) this.sampleMicClock(elapsed)
      // Avoid spending a full compositor pass on frames the encoder cannot accept.
      if (!this.encoder || this.encoder.state !== 'configured' || this.encoder.encodeQueueSize >= 4) return
      renderCompositorFrame(this.ctx, this.getFrameState())
      if (this.previewCanvas) {
        const pctx = this.previewCanvas.getContext('2d')
        if (pctx) pctx.drawImage(this.canvas, 0, 0, this.previewCanvas.width, this.previewCanvas.height)
      }
      const rawUs = Math.round((performance.now() - this.startPerfMs) * 1000)
      const timestampUs = this.lastVideoTimestampUs < 0
        ? 0
        : Math.max(this.lastVideoTimestampUs + 1000, rawUs)
      const durationUs = Math.round(1_000_000 / RECORD_FPS)
      this.lastVideoTimestampUs = timestampUs
      this.onCheckFrame?.(timestampUs / 1000, this.canvas)
      const frame = new VideoFrame(this.canvas, { timestamp: timestampUs, duration: durationUs })
      const keyFrame = this.encodedFrames % (RECORD_FPS * 2) === 0
      this.encodedFrames++
      try {
        this.encoder.encode(frame, { keyFrame })
      } finally {
        frame.close()
      }
    }
    tick()
    this.frameTimer = window.setInterval(tick, Math.round(1000 / RECORD_FPS))
  }

  /** Aborts an active recording and releases all timers, audio nodes, and encoders. */
  cancel(): void {
    if (this.stopped) return
    this.stopped = true
    this.capturing = false

    if (this.frameTimer !== null) {
      window.clearInterval(this.frameTimer)
      this.frameTimer = null
    }
    if (this.micWorklet) {
      this.micWorklet.port.onmessage = null
      try { this.micWorklet.disconnect() } catch { /* ignore */ }
      this.micWorklet = null
    }
    if (this.micSink) {
      try { this.micSink.disconnect() } catch { /* ignore */ }
      this.micSink = null
    }
    if (this.micCtx) {
      void this.micCtx.close().catch(() => {})
      this.micCtx = null
    }
    if (this.encoder) {
      try { this.encoder.close() } catch { /* ignore */ }
      this.encoder = null
    }
    if (this.mediaRecorder) {
      const rec = this.mediaRecorder
      this.mediaRecorder = null
      try { if (rec.state !== 'inactive') rec.stop() } catch { /* ignore */ }
    }
  }

  async stop(): Promise<RecordedTake> {
    if (this.stopped) throw new Error('Session already stopped')
    this.stopped = true
    const elapsed = (performance.now() - this.startPerfMs) / 1000
    this.sampleMicClock(elapsed)
    const durationSec = Math.max(0.2, elapsed)
    this.capturing = false

    if (this.frameTimer !== null) {
      window.clearInterval(this.frameTimer)
      this.frameTimer = null
    }

    if (this.micWorklet) {
      this.micWorklet.port.onmessage = null
      try { this.micWorklet.disconnect() } catch { /* ignore */ }
      this.micWorklet = null
    }
    if (this.micSink) {
      try { this.micSink.disconnect() } catch { /* ignore */ }
      this.micSink = null
    }
    if (this.micCtx) {
      await this.micCtx.close().catch(() => {})
      this.micCtx = null
    }

    let previewVideoUrl = ''
    let fallbackWebmBlob: Blob | undefined

    if (this.encoder) {
      try {
        await this.encoder.flush()
      } catch (err) {
        console.error('SingComfy VideoEncoder flush error', err)
      }
      try { this.encoder.close() } catch { /* ignore */ }
      this.encoder = null
      // Recompute exact frame durations from consecutive wall-clock timestamps so MP4 playback speed matches real time.
      for (let i = 0; i < this.videoPackets.length - 1; i++) {
        const delta = this.videoPackets[i + 1].timestamp - this.videoPackets[i].timestamp
        if (delta > 0) this.videoPackets[i].duration = delta
      }
      const last = this.videoPackets.at(-1)
      if (last) last.duration = Math.max(1000, Math.round(durationSec * 1_000_000) - last.timestamp)
      const previewBlob = buildPreviewMp4Blob(this.videoPackets, this.videoDecoderConfig)
      previewVideoUrl = URL.createObjectURL(previewBlob)
    } else if (this.mediaRecorder) {
      const rec = this.mediaRecorder
      this.mediaRecorder = null
      await new Promise<void>((resolve) => {
        rec.onstop = () => resolve()
        if (rec.state !== 'inactive') rec.stop()
        else resolve()
      })
      fallbackWebmBlob = new Blob(this.fallbackChunks, { type: rec.mimeType || 'video/webm' })
      previewVideoUrl = URL.createObjectURL(fallbackWebmBlob)
    }

    const backingStem = concatStemChunks(this.backingChunks, this.backingSampleRate)
    if (backingStem) {
      fadeGaps(backingStem.left, backingStem.sampleRate)
      fadeGaps(backingStem.right, backingStem.sampleRate)
    }
    return {
      durationSec,
      audioGaps: this.audioGaps,
      layout: this.layout,
      listeningMode: this.listeningMode,
      songTitle: this.songTitle,
      previewVideoUrl,
      vocalStem: buildVocalStem(this.vocalChunks, this.vocalClock, this.vocalSampleRate),
      backingStem,
      videoPackets: this.videoPackets,
      videoDecoderConfig: this.videoDecoderConfig,
      fallbackWebmBlob,
    }
  }
}

export async function exportRecordedTake(
  take: RecordedTake,
  mix: MixSettings,
  curves: MixCurves,
): Promise<Uint8Array> {
  if (take.videoPackets.length === 0) {
    throw new Error('No H.264 video packets were captured; cannot export mixed MP4.')
  }

  const targetSampleRate = 48000
  const mixedBuffer = await renderMixedAudioBuffer(
    take.vocalStem,
    take.backingStem,
    take.durationSec,
    mix,
    targetSampleRate,
    curves,
  )
  const worker = new Worker(new URL('./exportWorker.ts', import.meta.url), { type: 'module' })
  try {
    return await new Promise<Uint8Array>((resolve, reject) => {
      worker.onerror = (event) => reject(new Error(event.message || 'Export worker failed.'))
      worker.onmessage = ({ data }) => data.error ? reject(new Error(data.error)) : resolve(data.result)
      const left = mixedBuffer.getChannelData(0).slice()
      const right = mixedBuffer.getChannelData(1).slice()
      worker.postMessage({
        width: RECORD_WIDTH, height: RECORD_HEIGHT, targetSampleRate, left, right,
        videoPackets: take.videoPackets, videoDecoderConfig: take.videoDecoderConfig,
      }, [left.buffer, right.buffer, ...take.videoPackets.map((pkt) => pkt.data.buffer)])
    })
  } finally {
    worker.terminate()
  }
}
