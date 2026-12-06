import { ArrayBufferTarget, Muxer } from 'mp4-muxer'
import type { RecorderAudioChunk, RecorderLayout, RecorderVideoRect } from '@shared/types'
import { concatStemChunks, renderMixedAudioBuffer, type AudioStem, type ListeningMode, type MixSettings } from './mixEngine'
import { drawVisualizer, type VisualizerStyle } from './visualizers'

const MIC_WORKLET_SOURCE = `
class SingComfyMicCapture extends AudioWorkletProcessor {
  process(inputs) {
    const input = inputs[0]
    if (input && input[0] && input[0].length > 0) {
      this.port.postMessage(new Float32Array(input[0]))
    }
    return true
  }
}
registerProcessor('singcomfy-mic-capture', SingComfyMicCapture)
`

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
  durationSec: number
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
  video: HTMLVideoElement,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  mirror = false,
  crop: RecorderVideoRect | null = null,
): void {
  const vw = video.videoWidth
  const vh = video.videoHeight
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
      drawCover(ctx, state.cameraVideo, 0, splitY, w, h - splitY, true)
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
      drawCover(ctx, state.cameraVideo, 0, 0, w, h, true)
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

export class RecorderSession {
  private readonly canvas: HTMLCanvasElement
  private readonly ctx: CanvasRenderingContext2D
  private encoder: VideoEncoder | null = null
  private mediaRecorder: MediaRecorder | null = null
  private fallbackChunks: Blob[] = []
  private videoPackets: EncodedVideoPacket[] = []
  private videoDecoderConfig?: VideoDecoderConfig
  private vocalChunks: Array<{ left: Float32Array; right: Float32Array }> = []
  private vocalSampleRate = 48000
  private firstVocalOffsetSec: number | null = null
  private backingChunks: Array<{ left: Float32Array; right: Float32Array }> = []
  private backingSampleRate = 48000
  private firstBackingOffsetSec: number | null = null
  private browserBackingStreamId: number | undefined
  private browserBackingNextFrame = 0
  private micCtx: AudioContext | null = null
  private micWorklet: AudioWorkletNode | null = null
  private micProcessor: ScriptProcessorNode | null = null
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
  ) {
    this.canvas = document.createElement('canvas')
    this.canvas.width = RECORD_WIDTH
    this.canvas.height = RECORD_HEIGHT
    const ctx = this.canvas.getContext('2d', { alpha: false })
    if (!ctx) throw new Error('Could not initialize 2D canvas context')
    this.ctx = ctx
  }

  pushBackingChunk(sampleRate: number, left: Float32Array, right: Float32Array): void {
    if (this.stopped || !this.capturing) return
    this.backingSampleRate = sampleRate
    if (this.firstBackingOffsetSec === null) {
      // Subtract this chunk's own duration since onaudioprocess fires at the end of the block.
      const chunkDurSec = left.length / sampleRate
      const elapsedSec = (performance.now() - this.startPerfMs) / 1000
      this.firstBackingOffsetSec = Math.max(0, elapsedSec - chunkDurSec)
    }
    this.backingChunks.push({ left, right })
  }

  pushBrowserBackingChunk({ streamId, sampleRate, left, right }: RecorderAudioChunk): void {
    if (this.stopped || !this.capturing) return
    const ratio = this.backingSampleRate / sampleRate
    const previousEnd = Math.max(0, Math.round(this.browserBackingNextFrame))
    const start = this.browserBackingStreamId === streamId
      ? this.browserBackingNextFrame
      : (performance.now() - this.startPerfMs) * this.backingSampleRate / 1000 - left.length * ratio
    const end = start + left.length * ratio
    this.browserBackingStreamId = streamId
    this.browserBackingNextFrame = Math.max(previousEnd, end)
    const firstFrame = Math.max(previousEnd, Math.round(start))
    const frameCount = Math.round(end) - firstFrame
    if (frameCount <= 0) return
    if (firstFrame > previousEnd) {
      const silence = new Float32Array(firstFrame - previousEnd)
      this.backingChunks.push({ left: silence, right: silence })
    }
    const outputLeft = new Float32Array(frameCount)
    const outputRight = new Float32Array(frameCount)
    for (let frame = 0; frame < frameCount; frame++) {
      const position = Math.max(0, Math.min(left.length - 1, (firstFrame + frame - start) / ratio))
      const index = Math.floor(position)
      const next = Math.min(index + 1, left.length - 1)
      const fraction = position - index
      outputLeft[frame] = left[index] + (left[next] - left[index]) * fraction
      outputRight[frame] = right[index] + (right[next] - right[index]) * fraction
    }
    this.backingChunks.push({ left: outputLeft, right: outputRight })
  }

  async start(): Promise<void> {
    try {
      await this.startCapture()
    } catch (error) {
      this.cancel()
      throw error
    }
  }

  private async startCapture(): Promise<void> {
    if (this.stopped) return
    this.encodedFrames = 0
    this.lastVideoTimestampUs = -1

    // 1. Prepare vocal PCM capture (AudioWorklet with ScriptProcessor fallback) BEFORE starting t=0 clock
    if (this.micStream) {
      const micCtx = new AudioContext()
      this.micCtx = micCtx
      this.vocalSampleRate = micCtx.sampleRate
      if (micCtx.state !== 'running') await micCtx.resume()
      if (this.stopped) return
      const src = micCtx.createMediaStreamSource(this.micStream)
      const sink = micCtx.createGain()
      sink.gain.value = 0
      this.micSink = sink

      const pushVocal = (mono: Float32Array): void => {
        if (this.stopped || !this.capturing) return
        if (this.firstVocalOffsetSec === null) {
          const chunkDurSec = mono.length / this.vocalSampleRate
          const elapsedSec = (performance.now() - this.startPerfMs) / 1000
          this.firstVocalOffsetSec = Math.max(0, elapsedSec - chunkDurSec)
        }
        this.vocalChunks.push({ left: mono, right: mono })
      }

      let workletAttached = false
      if (micCtx.audioWorklet) {
        const blobUrl = URL.createObjectURL(new Blob([MIC_WORKLET_SOURCE], { type: 'application/javascript' }))
        try {
          await micCtx.audioWorklet.addModule(blobUrl)
          if (this.stopped) return
          const worklet = new AudioWorkletNode(micCtx, 'singcomfy-mic-capture', {
            numberOfInputs: 1,
            numberOfOutputs: 1,
            channelCount: 1,
          })
          worklet.port.onmessage = (event: MessageEvent<Float32Array>) => pushVocal(event.data)
          src.connect(worklet)
          worklet.connect(sink)
          sink.connect(micCtx.destination)
          this.micWorklet = worklet
          workletAttached = true
        } catch {
          // Fall back to ScriptProcessor below if CSP/environment blocks blob worklets
        } finally {
          URL.revokeObjectURL(blobUrl)
        }
      }

      if (this.stopped) return
      if (!workletAttached) {
        const proc = micCtx.createScriptProcessor(2048, 1, 1)
        proc.onaudioprocess = (event) => {
          pushVocal(new Float32Array(event.inputBuffer.getChannelData(0)))
        }
        src.connect(proc)
        proc.connect(sink)
        sink.connect(micCtx.destination)
        this.micProcessor = proc
      }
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
    this.capturing = true

    // 4. Drive compositor with real wall-clock timestamps (zero video/audio drift!)
    const tick = (): void => {
      if (this.stopped) return
      renderCompositorFrame(this.ctx, this.getFrameState())
      if (this.previewCanvas) {
        const pctx = this.previewCanvas.getContext('2d')
        if (pctx) pctx.drawImage(this.canvas, 0, 0, this.previewCanvas.width, this.previewCanvas.height)
      }
      if (this.encoder && this.encoder.state === 'configured' && this.encoder.encodeQueueSize < 4) {
        const rawUs = Math.round((performance.now() - this.startPerfMs) * 1000)
        const timestampUs = this.lastVideoTimestampUs < 0
          ? 0
          : Math.max(this.lastVideoTimestampUs + 1000, rawUs)
        const durationUs = Math.round(1_000_000 / RECORD_FPS)
        this.lastVideoTimestampUs = timestampUs
        const frame = new VideoFrame(this.canvas, { timestamp: timestampUs, duration: durationUs })
        const keyFrame = this.encodedFrames % (RECORD_FPS * 2) === 0
        this.encodedFrames++
        try {
          this.encoder.encode(frame, { keyFrame })
        } finally {
          frame.close()
        }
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
    if (this.micProcessor) {
      this.micProcessor.onaudioprocess = null
      try { this.micProcessor.disconnect() } catch { /* ignore */ }
      this.micProcessor = null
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
    if (this.micProcessor) {
      this.micProcessor.onaudioprocess = null
      try { this.micProcessor.disconnect() } catch { /* ignore */ }
      this.micProcessor = null
    }
    if (this.micSink) {
      try { this.micSink.disconnect() } catch { /* ignore */ }
      this.micSink = null
    }
    if (this.micCtx) {
      await this.micCtx.close().catch(() => {})
      this.micCtx = null
    }

    const durationSec = Math.max(0.2, (performance.now() - this.startPerfMs) / 1000)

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

    const vocalPad = (this.firstVocalOffsetSec ?? 0) * this.vocalSampleRate
    const backingPad = (this.firstBackingOffsetSec ?? 0) * this.backingSampleRate

    return {
      durationSec,
      layout: this.layout,
      listeningMode: this.listeningMode,
      songTitle: this.songTitle,
      previewVideoUrl,
      vocalStem: concatStemChunks(this.vocalChunks, this.vocalSampleRate, vocalPad),
      backingStem: concatStemChunks(this.backingChunks, this.backingSampleRate, backingPad),
      videoPackets: this.videoPackets,
      videoDecoderConfig: this.videoDecoderConfig,
      fallbackWebmBlob,
    }
  }
}

async function pickSupportedAudioConfig(sampleRate: number): Promise<{ codec: 'aac' | 'opus'; config: AudioEncoderConfig } | null> {
  if (typeof AudioEncoder === 'undefined') return null
  const aac: AudioEncoderConfig = {
    codec: 'mp4a.40.2',
    sampleRate,
    numberOfChannels: 2,
    bitrate: 192_000,
  }
  try {
    const res = await AudioEncoder.isConfigSupported(aac)
    if (res.supported) return { codec: 'aac', config: res.config ?? aac }
  } catch { /* fall through */ }

  const opus: AudioEncoderConfig = {
    codec: 'opus',
    sampleRate: 48000,
    numberOfChannels: 2,
    bitrate: 160_000,
  }
  try {
    const res = await AudioEncoder.isConfigSupported(opus)
    if (res.supported) return { codec: 'opus', config: res.config ?? opus }
  } catch { /* unsupported */ }

  return null
}

export async function exportRecordedTake(
  take: RecordedTake,
  mix: MixSettings,
): Promise<{ data: Uint8Array; extension: 'mp4' | 'webm' }> {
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
  )
  const audioSpec = await pickSupportedAudioConfig(targetSampleRate)
  if (!audioSpec) {
    throw new Error('Audio encoding (AAC/Opus) is not supported on this system; cannot export mixed MP4.')
  }

  const target = new ArrayBufferTarget()
  const muxer = new Muxer({
    target,
    video: {
      codec: 'avc',
      width: RECORD_WIDTH,
      height: RECORD_HEIGHT,
    },
    audio: {
      codec: audioSpec.codec,
      sampleRate: targetSampleRate,
      numberOfChannels: 2,
    },
    fastStart: 'in-memory',
  })

  // 1. Add pre-encoded H.264 video packets (zero re-encoding!)
  let firstVideo = true
  for (const pkt of take.videoPackets) {
    const chunk = new EncodedVideoChunk({
      type: pkt.type,
      timestamp: pkt.timestamp,
      duration: pkt.duration,
      data: pkt.data,
    })
    if (firstVideo && take.videoDecoderConfig) {
      muxer.addVideoChunk(chunk, { decoderConfig: take.videoDecoderConfig })
      firstVideo = false
    } else {
      muxer.addVideoChunk(chunk)
    }
  }

  // 2. Encode and add mixed stereo audio
  if (audioSpec) {
    let audioError: unknown = null
    const audioEncoder = new AudioEncoder({
      output: (chunk, meta) => {
        muxer.addAudioChunk(chunk, meta)
      },
      error: (err) => {
        audioError = err
      },
    })
    audioEncoder.configure(audioSpec.config)

    const left = mixedBuffer.getChannelData(0)
    const right = mixedBuffer.getChannelData(1)
    const totalFrames = mixedBuffer.length
    const chunkFrames = 1024

    for (let offset = 0; offset < totalFrames; offset += chunkFrames) {
      const frames = Math.min(chunkFrames, totalFrames - offset)
      const planar = new Float32Array(frames * 2)
      planar.set(left.subarray(offset, offset + frames), 0)
      planar.set(right.subarray(offset, offset + frames), frames)
      const timestamp = Math.round((offset * 1_000_000) / targetSampleRate)
      const audioData = new AudioData({
        format: 'f32-planar',
        sampleRate: targetSampleRate,
        numberOfFrames: frames,
        numberOfChannels: 2,
        timestamp,
        data: planar,
      })
      audioEncoder.encode(audioData)
      audioData.close()
    }

    await audioEncoder.flush()
    audioEncoder.close()
    if (audioError) throw audioError
  }

  muxer.finalize()
  return { data: new Uint8Array(target.buffer), extension: 'mp4' }
}
