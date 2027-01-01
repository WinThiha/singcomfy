import { ArrayBufferTarget, Muxer } from 'mp4-muxer'
import {
  ExportAspectRatio,
  PipCorner,
  RecorderAudioChunk,
  RecorderLayout,
  RecorderVideoRect,
  VinylStyle,
  VisualizerPalette,
} from '@shared/types'
import { concatStemChunks, renderMixedAudioBuffer, type AudioStem, type ListeningMode, type MixSettings, type MixCurves } from './mixEngine'
import { drawSlimEqRibbon, drawSlimWaveform, drawVisualizer, getPalette, type VisualizerStyle } from './visualizers'
import { drawVinylCardStyle, VINYL_STYLE_OPTIONS } from './vinylStyles'
import { OfflineSpectrumAnalyzer } from './fft'
import { cameraFilter, defaultCamera, type CameraBackground, type CameraEffects, type CameraLook, type DepthLayerSpec } from './cameraEffects'
import type { StyleSelection } from './mixEngine'
import micModule from '../../dsp/capture.js?url&no-inline'

export { VINYL_STYLE_OPTIONS }

export interface CameraEffectsSnapshot {
  look: CameraLook
  strength: number
  light: number
  background: CameraEffects['background']
}

export const RECORD_WIDTH = 1080
export const RECORD_HEIGHT = 1920
export const RECORD_FPS = 30

const MAX_AUX_BYTES = 80 * 1024 * 1024

export const ASPECT_RATIO_OPTIONS: Array<{ id: ExportAspectRatio; label: string; width: number; height: number; bitrate: number }> = [
  { id: '9:16', label: '9:16', width: 1080, height: 1920, bitrate: 5_000_000 },
  { id: '4:5', label: '4:5', width: 1080, height: 1350, bitrate: 4_500_000 },
  { id: '1:1', label: '1:1', width: 1080, height: 1080, bitrate: 4_000_000 },
  { id: '16:9', label: '16:9', width: 1920, height: 1080, bitrate: 5_500_000 },
]

export const RECORDING_STYLE_OPTIONS: Array<{ id: RecorderLayout; label: string; short: string; needsCamera: boolean; needsKaraoke: boolean }> = [
  { id: 'split', label: 'Split', short: 'Split', needsCamera: true, needsKaraoke: true },
  { id: 'floating_card', label: 'Floating Card', short: 'Card', needsCamera: true, needsKaraoke: true },
  { id: 'corner_pip', label: 'Corner PiP', short: 'PiP', needsCamera: true, needsKaraoke: true },
  { id: 'camera', label: 'Selfie', short: 'Selfie', needsCamera: true, needsKaraoke: false },
  { id: 'visualizer', label: 'Visualizer', short: 'Audio', needsCamera: false, needsKaraoke: false },
  { id: 'vinyl_card', label: 'Vinyl Card', short: 'Vinyl', needsCamera: false, needsKaraoke: false },
]

export const PIP_CORNER_OPTIONS: Array<{ id: PipCorner; label: string }> = [
  { id: 'bottom-right', label: 'BR' },
  { id: 'bottom-left', label: 'BL' },
  { id: 'top-right', label: 'TR' },
  { id: 'top-left', label: 'TL' },
]

export function getAspectDimensions(ratio: ExportAspectRatio): { width: number; height: number; bitrate: number } {
  const found = ASPECT_RATIO_OPTIONS.find((a) => a.id === ratio) ?? ASPECT_RATIO_OPTIONS[0]
  return { width: found.width, height: found.height, bitrate: found.bitrate }
}

export interface NormalizedPoint {
  x: number
  y: number
}

export interface OutputStyleConfig {
  layout: RecorderLayout
  aspectRatio: ExportAspectRatio
  visualizerStyle: VisualizerStyle
  visualizerPalette: VisualizerPalette
  vinylStyle?: VinylStyle
  pipCorner: PipCorner
  cardPos?: NormalizedPoint
  pipPos?: NormalizedPoint
  backdropFocus?: NormalizedPoint
  showWatermark: boolean
  showTitle: boolean
  songTitle: string
  cameraEffects?: CameraEffectsSnapshot
  backdropChanged?: boolean
}

function samePoint(a?: NormalizedPoint, b?: NormalizedPoint): boolean {
  if (!a && !b) return true
  if (!a || !b) return false
  return Math.abs(a.x - b.x) < 0.002 && Math.abs(a.y - b.y) < 0.002
}

function sameCameraEffects(a?: CameraEffectsSnapshot, b?: CameraEffectsSnapshot): boolean {
  const ea: CameraEffectsSnapshot = a ?? { look: 'Original', strength: 80, light: 0, background: 'None' }
  const eb: CameraEffectsSnapshot = b ?? { look: 'Original', strength: 80, light: 0, background: 'None' }
  return ea.look === eb.look && ea.strength === eb.strength && ea.light === eb.light && ea.background === eb.background
}

export function isSameOutputConfig(a: OutputStyleConfig, b: OutputStyleConfig): boolean {
  return (
    a.layout === b.layout &&
    a.aspectRatio === b.aspectRatio &&
    a.visualizerStyle === b.visualizerStyle &&
    a.visualizerPalette === b.visualizerPalette &&
    (a.vinylStyle ?? 'classic') === (b.vinylStyle ?? 'classic') &&
    a.pipCorner === b.pipCorner &&
    samePoint(a.cardPos, b.cardPos) &&
    samePoint(a.pipPos, b.pipPos) &&
    samePoint(a.backdropFocus, b.backdropFocus) &&
    a.showWatermark === b.showWatermark &&
    a.showTitle === b.showTitle &&
    a.songTitle === b.songTitle &&
    !a.backdropChanged &&
    !b.backdropChanged &&
    sameCameraEffects(a.cameraEffects, b.cameraEffects)
  )
}

/** Shared geometry helper for Floating Card so rendering, dragging, and export always agree. */
export function getFloatingCardRect(
  w: number,
  h: number,
  showWatermark: boolean,
  cardPos?: NormalizedPoint,
): { x: number; y: number; w: number; h: number } {
  const s = Math.min(w, h) / 1080
  const landscape = w > h * 1.15
  const cardW = landscape ? w * 0.44 : w * 0.88
  const cardH = Math.round(cardW * (9 / 16))
  const pad = Math.round(20 * s)
  const defaultX = landscape ? Math.round(w * 0.035) : Math.round((w - cardW) / 2)
  const defaultY = Math.round((showWatermark ? 112 : 48) * s)
  if (!cardPos) return { x: defaultX, y: defaultY, w: cardW, h: cardH }
  const maxX = Math.max(pad, w - cardW - pad)
  const maxY = Math.max(pad, h - cardH - pad)
  const x = Math.round(Math.max(pad, Math.min(maxX, cardPos.x * w - cardW / 2)))
  const y = Math.round(Math.max(pad, Math.min(maxY, cardPos.y * h - cardH / 2)))
  return { x, y, w: cardW, h: cardH }
}

/** Shared geometry helper for Corner PiP circle so rendering, dragging, and export always agree. */
export function getCornerPipCircle(
  w: number,
  h: number,
  showWatermark: boolean,
  corner: PipCorner,
  pipPos?: NormalizedPoint,
): { cx: number; cy: number; r: number } {
  const s = Math.min(w, h) / 1080
  const landscape = w > h * 1.15
  const r = Math.round(landscape ? h * 0.165 : w * 0.165)
  const marginX = Math.round(48 * s)
  const marginTop = Math.round((showWatermark ? 128 : 56) * s)
  const marginBot = Math.round(138 * s)
  const defaultCx = corner.includes('left') ? marginX + r : w - marginX - r
  const defaultCy = corner.includes('top') ? marginTop + r : h - marginBot - r
  if (!pipPos) return { cx: defaultCx, cy: defaultCy, r }
  const pad = Math.round(16 * s)
  const cx = Math.round(Math.max(r + pad, Math.min(w - r - pad, pipPos.x * w)))
  const cy = Math.round(Math.max(r + pad, Math.min(h - r - pad, pipPos.y * h)))
  return { cx, cy, r }
}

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
  aspectRatio: ExportAspectRatio
  originalConfig: OutputStyleConfig
  listeningMode: ListeningMode
  songTitle: string
  previewVideoUrl: string
  vocalStem: AudioStem | null
  backingStem: AudioStem | null
  /** Present when encoded with WebCodecs H.264 (fast MP4 mux path). */
  videoPackets: EncodedVideoPacket[]
  videoDecoderConfig?: VideoDecoderConfig
  /** Raw auxiliary streams for genuine post-record style switching & aspect re-composition. */
  cameraPackets?: EncodedVideoPacket[]
  cameraDecoderConfig?: VideoDecoderConfig
  cameraPreviewUrl?: string
  cameraWidth?: number
  cameraHeight?: number
  karaokePackets?: EncodedVideoPacket[]
  karaokeDecoderConfig?: VideoDecoderConfig
  karaokePreviewUrl?: string
  karaokeWidth?: number
  karaokeHeight?: number
  /** Snapshot of backdrop media (image or video URL) if present during capture. */
  backdropSnapshotUrl?: string
  backdropSnapshotType?: 'image' | 'video'
  /** Present when falling back to MediaRecorder WebM. */
  fallbackWebmBlob?: Blob
}

export interface CompositorFrameState {
  layout: RecorderLayout
  aspectRatio?: ExportAspectRatio
  pipCorner?: PipCorner
  cardPos?: NormalizedPoint
  pipPos?: NormalizedPoint
  backdropFocus?: NormalizedPoint
  showWatermark: boolean
  showTitle?: boolean
  songTitle: string
  effects: CameraEffects
  /** Optional when running offline fallback without WebGL2 context. */
  background: CameraBackground | null
  cameraVideo: HTMLVideoElement | null
  /** Pre-rendered camera canvas or video frame (used during offline post-record re-composition). */
  cameraFrame?: CanvasImageSource | null
  cameraFrameWidth?: number
  cameraFrameHeight?: number
  /** Set true when cameraFrame already has mirror applied (so it is not double-mirrored). */
  cameraAlreadyMirrored?: boolean
  karaokeVideo: HTMLVideoElement | null
  /** Pre-rendered karaoke frame (used during offline post-record re-composition). */
  karaokeFrame?: CanvasImageSource | null
  karaokeFrameWidth?: number
  karaokeFrameHeight?: number
  /** Normalized crop rect (0..1) inside karaokeVideo (for Sing Browser capture). */
  karaokeCrop: RecorderVideoRect | null
  /** Optional user-picked background image or video for Audio / Vinyl / Replace mode. */
  backdropMedia: HTMLImageElement | HTMLVideoElement | null
  /** Visualizer style for Audio mode ('off' hides it). */
  visualizerStyle: VisualizerStyle
  /** Vinyl Card style for Vinyl mode. */
  vinylStyle?: VinylStyle
  /** Color palette for visualizers, rings, accents, and vinyl cards. */
  visualizerPalette?: VisualizerPalette
  /** Optional 0..1 log-spaced 28-band FFT spectrum magnitudes. */
  visualizerBins: Float32Array
  /** Optional peak-hold values matching visualizerBins. */
  visualizerPeaks?: Float32Array
  /** Optional smoothed bass energy (0..1). */
  bassEnergy?: number
  /** Elapsed clock in seconds for smooth animated visualizers & vinyl rotation. */
  timeSec: number
  /** Optional total duration in seconds for Vinyl Card progress bar. */
  durationSec?: number
  /** Optional playback position in seconds for Vinyl Card progress bar. */
  progressSec?: number
  brandIcon: HTMLImageElement | null
}

function getSourceDims(source: CanvasImageSource): { w: number; h: number } {
  if (source instanceof HTMLVideoElement) return { w: source.videoWidth, h: source.videoHeight }
  if (source instanceof HTMLImageElement) return { w: source.naturalWidth || source.width, h: source.naturalHeight || source.height }
  if (typeof VideoFrame !== 'undefined' && source instanceof VideoFrame) {
    return { w: source.displayWidth, h: source.displayHeight }
  }
  if (source instanceof HTMLCanvasElement || (typeof OffscreenCanvas !== 'undefined' && source instanceof OffscreenCanvas)) {
    return { w: source.width, h: source.height }
  }
  if (typeof ImageBitmap !== 'undefined' && source instanceof ImageBitmap) {
    return { w: source.width, h: source.height }
  }
  return { w: 0, h: 0 }
}

function drawCover(
  ctx: CanvasRenderingContext2D,
  source: CanvasImageSource,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  mirror = false,
  crop: RecorderVideoRect | null = null,
  knownW?: number,
  knownH?: number,
  focus?: NormalizedPoint,
): void {
  const dims = knownW && knownH ? { w: knownW, h: knownH } : getSourceDims(source)
  const vw = dims.w
  const vh = dims.h
  if (vw <= 0 || vh <= 0) return

  const sxBase = crop ? crop.x * vw : 0
  const syBase = crop ? crop.y * vh : 0
  const swBase = crop ? crop.width * vw : vw
  const shBase = crop ? crop.height * vh : vh
  if (swBase <= 2 || shBase <= 2) return

  const fx = Math.max(0, Math.min(1, focus?.x ?? 0.5))
  const fy = Math.max(0, Math.min(1, focus?.y ?? 0.5))
  const srcAspect = swBase / shBase
  const dstAspect = dw / dh
  let sx = sxBase
  let sy = syBase
  let sw = swBase
  let sh = shBase

  if (srcAspect > dstAspect) {
    sw = shBase * dstAspect
    sx = Math.max(sxBase, Math.min(sxBase + swBase - sw, sxBase + swBase * fx - sw / 2))
  } else {
    sh = swBase / dstAspect
    sy = Math.max(syBase, Math.min(syBase + shBase - sh, syBase + shBase * fy - sh / 2))
  }

  ctx.save()
  ctx.beginPath()
  ctx.rect(dx, dy, dw, dh)
  ctx.clip()
  if (mirror) {
    ctx.translate(dx + dw, dy)
    ctx.scale(-1, 1)
    ctx.drawImage(source, sx, sy, sw, sh, 0, 0, dw, dh)
  } else {
    ctx.drawImage(source, sx, sy, sw, sh, dx, dy, dw, dh)
  }
  ctx.restore()
}

// Tiny reusable offscreen canvas for fast GPU-friendly backdrop blur (avoids 35ms/frame CSS Gaussian blur).
let blurScratchCanvas: HTMLCanvasElement | null = null
let blurScratchCtx: CanvasRenderingContext2D | null = null

function drawContainWithBackdrop(
  ctx: CanvasRenderingContext2D,
  source: CanvasImageSource,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  crop: RecorderVideoRect | null = null,
  knownW?: number,
  knownH?: number,
): void {
  const dims = knownW && knownH ? { w: knownW, h: knownH } : getSourceDims(source)
  const vw = dims.w
  const vh = dims.h
  if (vw <= 0 || vh <= 0) return

  const sx = crop ? crop.x * vw : 0
  const sy = crop ? crop.y * vh : 0
  const sw = crop ? crop.width * vw : vw
  const sh = crop ? crop.height * vh : vh
  if (sw <= 2 || sh <= 2) return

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
    blurScratchCtx.drawImage(source, sx, sy, sw, sh, 0, 0, blurScratchCanvas.width, blurScratchCanvas.height)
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
  ctx.drawImage(source, sx, sy, sw, sh, rx, ry, rw, rh)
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

function drawWatermark(ctx: CanvasRenderingContext2D, w: number, h: number, brandIcon: HTMLImageElement | null): void {
  const s = Math.min(w, h) / 1080
  const padX = 20 * s
  const x = Math.round(34 * s)
  const y = Math.round(38 * s)
  const pillH = Math.round(54 * s)
  ctx.save()
  ctx.font = `700 ${Math.round(24 * s)}px system-ui, -apple-system, "Segoe UI", sans-serif`
  const label = 'SingComfy'
  const textWidth = ctx.measureText(label).width
  const iconSize = brandIcon && brandIcon.complete && brandIcon.naturalWidth > 0 ? Math.round(30 * s) : 0
  const gap = iconSize ? Math.round(10 * s) : 0
  const pillW = padX * 2 + iconSize + gap + textWidth

  drawRoundedRect(ctx, x, y, pillW, pillH, pillH / 2)
  ctx.fillStyle = 'rgba(12, 10, 18, 0.56)'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.lineWidth = Math.max(1, 1.5 * s)
  ctx.stroke()

  if (iconSize && brandIcon) {
    ctx.drawImage(brandIcon, x + padX, y + (pillH - iconSize) / 2, iconSize, iconSize)
  }
  ctx.fillStyle = 'rgba(255, 255, 255, 0.92)'
  ctx.textBaseline = 'middle'
  ctx.fillText(label, x + padX + iconSize + gap, y + pillH / 2 + 1)
  ctx.restore()
}

function drawSongPill(ctx: CanvasRenderingContext2D, title: string, w: number, h: number, rightSide: boolean): void {
  const clean = title.trim()
  if (!clean) return
  const s = Math.min(w, h) / 1080
  const truncated = clean.length > 32 ? `${clean.slice(0, 30)}…` : clean
  ctx.save()
  ctx.font = `600 ${Math.round(22 * s)}px system-ui, -apple-system, "Segoe UI", sans-serif`
  const maxTextW = w * 0.48
  let text = truncated
  while (text.length > 6 && ctx.measureText(text).width > maxTextW) {
    text = `${text.slice(0, -2)}…`
  }
  const tw = ctx.measureText(text).width
  const padX = Math.round(20 * s)
  const pillH = Math.round(48 * s)
  const pillW = tw + padX * 2
  const y = Math.round(41 * s)
  const x = rightSide ? w - pillW - Math.round(34 * s) : (w - pillW) * 0.5

  drawRoundedRect(ctx, x, y, pillW, pillH, pillH / 2)
  ctx.fillStyle = 'rgba(12, 10, 18, 0.58)'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.lineWidth = Math.max(1, 1.5 * s)
  ctx.stroke()
  ctx.fillStyle = 'rgba(255, 255, 255, 0.94)'
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.fillText(text, x + pillW / 2, y + pillH / 2 + 1)
  ctx.restore()
}

function formatClock(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

function drawCameraRegion(
  ctx: CanvasRenderingContext2D,
  state: CompositorFrameState,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  depthLayer?: DepthLayerSpec | null,
): boolean {
  const mirror = !state.cameraAlreadyMirrored
  if (state.cameraFrame) {
    drawCover(ctx, state.cameraFrame, dx, dy, dw, dh, mirror, null, state.cameraFrameWidth, state.cameraFrameHeight)
    return true
  }
  const camera = state.cameraVideo
  if (!camera || camera.videoWidth <= 0 || camera.videoHeight <= 0) return false
  const fx = state.effects
  const bg = state.background
  const frame = bg ? bg.compose(camera, fx, state.backdropMedia, depthLayer, state.backdropFocus) : camera
  ctx.save()
  if (bg?.usesGpu) {
    if (frame) drawCover(ctx, frame, dx, dy, dw, dh, true)
  } else {
    if (fx.background !== 'None' && bg) {
      const media = state.backdropMedia
      if (fx.background === 'Replace' && media &&
          (media instanceof HTMLVideoElement ? media.readyState >= 2 : media.naturalWidth > 0)) {
        drawCover(ctx, media, dx, dy, dw, dh)
      } else {
        ctx.filter = 'blur(14px)'
        drawCover(ctx, bg.blurSource ?? camera, dx, dy, dw, dh, true)
      }
    }
    ctx.filter = cameraFilter(fx)
    if (frame) drawCover(ctx, frame, dx, dy, dw, dh, true)
  }
  ctx.restore()
  return true
}

function drawBackdrop(
  ctx: CanvasRenderingContext2D,
  backdrop: HTMLImageElement | HTMLVideoElement | null,
  w: number,
  h: number,
  primaryRgb: string,
  secondaryRgb: string,
  focus?: NormalizedPoint,
): boolean {
  const hasBackdropImage = backdrop instanceof HTMLImageElement && backdrop.complete && backdrop.naturalWidth > 0
  const hasBackdropVideo = backdrop instanceof HTMLVideoElement && backdrop.videoWidth > 0 && backdrop.videoHeight > 0
  if (hasBackdropVideo) {
    drawCover(ctx, backdrop, 0, 0, w, h, false, null, undefined, undefined, focus)
    ctx.fillStyle = 'rgba(10, 8, 16, 0.44)'
    ctx.fillRect(0, 0, w, h)
    return true
  }
  if (hasBackdropImage) {
    drawCover(ctx, backdrop, 0, 0, w, h, false, null, backdrop.naturalWidth, backdrop.naturalHeight, focus)
    ctx.fillStyle = 'rgba(10, 8, 16, 0.44)'
    ctx.fillRect(0, 0, w, h)
    return true
  }
  ctx.save()
  const rad = ctx.createRadialGradient(w / 2, h * 0.46, Math.min(w, h) * 0.04, w / 2, h * 0.46, Math.max(w, h) * 0.56)
  rad.addColorStop(0, `rgba(${primaryRgb}, 0.28)`)
  rad.addColorStop(0.55, `rgba(${secondaryRgb}, 0.14)`)
  rad.addColorStop(1, 'rgba(12, 10, 18, 0)')
  ctx.fillStyle = rad
  ctx.fillRect(0, 0, w, h)
  ctx.restore()
  return false
}

function drawVinylCard(
  ctx: CanvasRenderingContext2D,
  state: CompositorFrameState,
  w: number,
  h: number,
): void {
  const pal = getPalette(state.visualizerPalette ?? 'neon')
  const bins = state.visualizerBins
  const bass = state.bassEnergy ?? (bins.length > 0 ? (bins[0] + (bins[1] ?? 0) + (bins[2] ?? 0)) / 3 : 0)
  const minSide = Math.min(w, h)
  const s = minSide / 1080
  const landscape = w > h * 1.15

  // Ambient cover-art or gradient backdrop
  const backdrop = state.backdropMedia
  const hasBackdropImage = backdrop instanceof HTMLImageElement && backdrop.complete && backdrop.naturalWidth > 0
  const hasBackdropVideo = backdrop instanceof HTMLVideoElement && backdrop.videoWidth > 0 && backdrop.videoHeight > 0
  if (hasBackdropVideo || hasBackdropImage) {
    drawContainWithBackdrop(ctx, backdrop!, 0, 0, w, h)
    ctx.fillStyle = 'rgba(10, 8, 16, 0.58)'
    ctx.fillRect(0, 0, w, h)
  } else {
    const bg = ctx.createRadialGradient(w * 0.5, h * 0.45, 40 * s, w * 0.5, h * 0.45, Math.max(w, h) * 0.68)
    bg.addColorStop(0, `rgba(${pal.rgbPrimary}, 0.24)`)
    bg.addColorStop(0.5, `rgba(${pal.rgbSecondary}, 0.12)`)
    bg.addColorStop(1, 'rgba(8, 7, 13, 0)')
    ctx.fillStyle = bg
    ctx.fillRect(0, 0, w, h)
  }

  // Disc + Sleeve geometry
  const discR = (landscape ? minSide * 0.29 : minSide * 0.31) * (1 + bass * 0.03)
  const sleeveSize = discR * 1.88
  const centerY = landscape ? h * 0.48 : h * 0.43
  const sleeveX = landscape ? w * 0.5 - sleeveSize * 0.72 : w * 0.5 - sleeveSize * 0.5
  const sleeveY = landscape ? centerY - sleeveSize * 0.5 : centerY - sleeveSize * 0.76
  const discCx = landscape ? sleeveX + sleeveSize * 0.94 : w * 0.5
  const discCy = landscape ? centerY : sleeveY + sleeveSize * 0.92

  // Radial pulse spokes emanating from the vinyl disc
  const spokes = Math.max(24, bins.length * 2)
  ctx.save()
  ctx.translate(discCx, discCy)
  ctx.rotate(state.timeSec * 0.18)
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = (10 + bass * 16) * s
  for (let i = 0; i < spokes; i++) {
    const ang = (i / spokes) * Math.PI * 2
    const bIdx = i < bins.length ? i % Math.max(1, bins.length) : (spokes - 1 - i) % Math.max(1, bins.length)
    const amp = bins.length > 0 ? Math.max(0.05, Math.min(1, bins[bIdx])) : 0.15
    const len = (14 + amp * 92) * s
    ctx.strokeStyle = i % 2 === 0 ? `rgba(${pal.rgbPrimary}, 0.78)` : `rgba(${pal.rgbAccent}, 0.65)`
    ctx.lineWidth = Math.max(3, 6 * s)
    ctx.lineCap = 'round'
    ctx.beginPath()
    ctx.moveTo(Math.cos(ang) * (discR + 8 * s), Math.sin(ang) * (discR + 8 * s))
    ctx.lineTo(Math.cos(ang) * (discR + 8 * s + len), Math.sin(ang) * (discR + 8 * s + len))
    ctx.stroke()
  }
  ctx.restore()

  // Spinning vinyl record
  ctx.save()
  ctx.translate(discCx, discCy)
  ctx.shadowColor = 'rgba(0, 0, 0, 0.7)'
  ctx.shadowBlur = 32 * s
  ctx.shadowOffsetY = 14 * s
  ctx.fillStyle = '#0e0c14'
  ctx.beginPath()
  ctx.arc(0, 0, discR, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  ctx.save()
  ctx.translate(discCx, discCy)
  ctx.rotate(state.timeSec * 0.85) // smooth ~8 RPM spin

  // Subtle concentric grooves
  for (let r = discR * 0.42; r < discR * 0.96; r += Math.max(5, 10 * s)) {
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.055)'
    ctx.lineWidth = Math.max(1, 1.4 * s)
    ctx.beginPath()
    ctx.arc(0, 0, r, 0, Math.PI * 2)
    ctx.stroke()
  }
  // Anisotropic specular sheen arc that spins with record
  ctx.strokeStyle = `rgba(${pal.rgbAccent}, 0.16)`
  ctx.lineWidth = discR * 0.22
  ctx.beginPath()
  ctx.arc(0, 0, discR * 0.68, -0.4, 0.45)
  ctx.stroke()
  ctx.beginPath()
  ctx.arc(0, 0, discR * 0.68, Math.PI - 0.4, Math.PI + 0.45)
  ctx.stroke()

  // Center label
  const labelR = discR * 0.34
  const labelGrad = ctx.createLinearGradient(-labelR, -labelR, labelR, labelR)
  labelGrad.addColorStop(0, pal.primary)
  labelGrad.addColorStop(1, pal.secondary)
  ctx.fillStyle = labelGrad
  ctx.beginPath()
  ctx.arc(0, 0, labelR, 0, Math.PI * 2)
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.35)'
  ctx.lineWidth = Math.max(2, 3 * s)
  ctx.stroke()

  // Spindle hole
  ctx.fillStyle = '#0c0a12'
  ctx.beginPath()
  ctx.arc(0, 0, labelR * 0.2, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  // Framed cover art / gradient sleeve peeking over the spinning vinyl
  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.62)'
  ctx.shadowBlur = 40 * s
  ctx.shadowOffsetY = 18 * s
  drawRoundedRect(ctx, sleeveX, sleeveY, sleeveSize, sleeveSize, 28 * s)
  ctx.fillStyle = '#181424'
  ctx.fill()
  ctx.restore()

  ctx.save()
  drawRoundedRect(ctx, sleeveX, sleeveY, sleeveSize, sleeveSize, 28 * s)
  ctx.clip()
  if (hasBackdropVideo || hasBackdropImage) {
    drawCover(ctx, backdrop!, sleeveX, sleeveY, sleeveSize, sleeveSize, false)
  } else {
    const sg = ctx.createLinearGradient(sleeveX, sleeveY, sleeveX + sleeveSize, sleeveY + sleeveSize)
    sg.addColorStop(0, pal.primary)
    sg.addColorStop(0.55, pal.secondary)
    sg.addColorStop(1, '#120e20')
    ctx.fillStyle = sg
    ctx.fillRect(sleeveX, sleeveY, sleeveSize, sleeveSize)
    // Minimal musical note glyph
    ctx.fillStyle = 'rgba(255, 255, 255, 0.85)'
    ctx.font = `700 ${Math.round(sleeveSize * 0.38)}px system-ui, -apple-system, sans-serif`
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.fillText('♪', sleeveX + sleeveSize * 0.5, sleeveY + sleeveSize * 0.5)
  }
  ctx.restore()

  // Subtle glass border on sleeve
  ctx.save()
  drawRoundedRect(ctx, sleeveX, sleeveY, sleeveSize, sleeveSize, 28 * s)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
  ctx.lineWidth = Math.max(2, 3 * s)
  ctx.stroke()
  ctx.restore()

  // Song title, subtitle & progress bar
  const infoY = landscape ? h * 0.86 : h * 0.81
  const cleanTitle = state.songTitle.trim() || 'SingComfy Cover'
  ctx.save()
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
  ctx.font = `800 ${Math.round((landscape ? 42 : 44) * s)}px system-ui, -apple-system, "Segoe UI", sans-serif`
  const maxTextW = w * 0.82
  let titleText = cleanTitle
  while (titleText.length > 8 && ctx.measureText(titleText).width > maxTextW) {
    titleText = `${titleText.slice(0, -2)}…`
  }
  ctx.fillText(titleText, w * 0.5, infoY)

  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.88)`
  ctx.font = `600 ${Math.round(22 * s)}px system-ui, -apple-system, "Segoe UI", sans-serif`
  ctx.fillText('SINGCOMFY COVER', w * 0.5, infoY + 42 * s)

  const dur = Math.max(0, state.durationSec ?? 0)
  const pos = Math.max(0, state.progressSec ?? state.timeSec)
  const frac = dur > 0 ? Math.min(1, pos / dur) : (Math.sin(state.timeSec * 0.25) * 0.5 + 0.5)
  const barW = Math.min(w * 0.72, 680 * s)
  const barX = (w - barW) * 0.5
  const barY = infoY + 86 * s
  const barH = Math.max(5, 8 * s)

  drawRoundedRect(ctx, barX, barY, barW, barH, barH / 2)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.fill()
  const fillW = Math.max(barH, barW * frac)
  const barGrad = ctx.createLinearGradient(barX, barY, barX + barW, barY)
  barGrad.addColorStop(0, pal.secondary)
  barGrad.addColorStop(1, pal.primary)
  drawRoundedRect(ctx, barX, barY, fillW, barH, barH / 2)
  ctx.fillStyle = barGrad
  ctx.fill()

  ctx.fillStyle = 'rgba(255, 255, 255, 0.65)'
  ctx.font = `600 ${Math.round(20 * s)}px ui-monospace, SFMono-Regular, Menlo, monospace`
  ctx.textAlign = 'left'
  ctx.fillText(formatClock(pos), barX, barY + 28 * s)
  ctx.textAlign = 'right'
  ctx.fillText(dur > 0 ? formatClock(dur) : '--:--', barX + barW, barY + 28 * s)
  ctx.restore()
}

export function renderCompositorFrame(
  ctx: CanvasRenderingContext2D,
  state: CompositorFrameState,
): void {
  const { width: w, height: h } = getAspectDimensions(state.aspectRatio ?? '9:16')
  const cw = ctx.canvas.width
  const ch = ctx.canvas.height
  ctx.save()
  if (cw !== w || ch !== h) {
    ctx.scale(cw / w, ch / h)
  }

  const pal = getPalette(state.visualizerPalette ?? 'neon')
  const s = Math.min(w, h) / 1080
  const landscape = w > h * 1.15

  // Base dark background
  const bg = ctx.createLinearGradient(0, 0, 0, h)
  bg.addColorStop(0, '#130d1e')
  bg.addColorStop(0.5, '#0c0a12')
  bg.addColorStop(1, '#160d24')
  ctx.fillStyle = bg
  ctx.fillRect(0, 0, w, h)

  const karaokeSrc = state.karaokeFrame ?? (state.karaokeVideo && state.karaokeVideo.videoWidth > 0 && state.karaokeVideo.videoHeight > 0 ? state.karaokeVideo : null)
  const karaokeW = state.karaokeFrame ? state.karaokeFrameWidth : state.karaokeVideo?.videoWidth
  const karaokeH = state.karaokeFrame ? state.karaokeFrameHeight : state.karaokeVideo?.videoHeight
  const karaokeCrop = state.karaokeFrame ? null : state.karaokeCrop

  const hasCamera = Boolean(
    state.cameraFrame || (state.cameraVideo && state.cameraVideo.videoWidth > 0 && state.cameraVideo.videoHeight > 0),
  )

  const bass = state.bassEnergy ?? (state.visualizerBins.length > 0 ? (state.visualizerBins[0] + (state.visualizerBins[1] ?? 0) + (state.visualizerBins[2] ?? 0)) / 3 : 0)

  switch (state.layout) {
    case 'split': {
      if (landscape) {
        const splitX = Math.round(w * 0.56)
        if (karaokeSrc) {
          drawContainWithBackdrop(ctx, karaokeSrc, 0, 0, splitX, h, karaokeCrop, karaokeW, karaokeH)
        } else {
          ctx.fillStyle = 'rgba(255,255,255,0.04)'
          ctx.fillRect(0, 0, splitX, h)
          ctx.fillStyle = 'rgba(255,255,255,0.5)'
          ctx.font = `600 ${Math.round(30 * s)}px system-ui, -apple-system, sans-serif`
          ctx.textAlign = 'center'
          ctx.textBaseline = 'middle'
          ctx.fillText(state.songTitle || 'Karaoke Video', splitX / 2, h / 2)
        }
        if (hasCamera) {
          drawCameraRegion(ctx, state, splitX, 0, w - splitX, h)
        } else {
          ctx.fillStyle = 'rgba(255,255,255,0.03)'
          ctx.fillRect(splitX, 0, w - splitX, h)
        }
        const lineGrad = ctx.createLinearGradient(splitX, 0, splitX, h)
        lineGrad.addColorStop(0, `rgba(${pal.rgbPrimary}, 0.2)`)
        lineGrad.addColorStop(0.5, pal.primary)
        lineGrad.addColorStop(1, `rgba(${pal.rgbSecondary}, 0.2)`)
        ctx.fillStyle = lineGrad
        ctx.fillRect(splitX - 2, 0, 4, h)
      } else {
        const splitY = Math.round(h * 0.44)
        if (karaokeSrc) {
          drawContainWithBackdrop(ctx, karaokeSrc, 0, 0, w, splitY, karaokeCrop, karaokeW, karaokeH)
        } else {
          ctx.fillStyle = 'rgba(255,255,255,0.04)'
          ctx.fillRect(0, 0, w, splitY)
          ctx.fillStyle = 'rgba(255,255,255,0.5)'
          ctx.font = `600 ${Math.round(30 * s)}px system-ui, -apple-system, sans-serif`
          ctx.textAlign = 'center'
          ctx.textBaseline = 'middle'
          ctx.fillText(state.songTitle || 'Karaoke Video', w / 2, splitY / 2)
        }
        if (hasCamera) {
          drawCameraRegion(ctx, state, 0, splitY, w, h - splitY)
        } else {
          ctx.fillStyle = 'rgba(255,255,255,0.03)'
          ctx.fillRect(0, splitY, w, h - splitY)
          ctx.fillStyle = 'rgba(255,255,255,0.45)'
          ctx.font = `600 ${Math.round(30 * s)}px system-ui, -apple-system, sans-serif`
          ctx.textAlign = 'center'
          ctx.textBaseline = 'middle'
          ctx.fillText('Camera Preview', w / 2, splitY + (h - splitY) / 2)
        }
        const lineGrad = ctx.createLinearGradient(0, splitY, w, splitY)
        lineGrad.addColorStop(0, `rgba(${pal.rgbPrimary}, 0.15)`)
        lineGrad.addColorStop(0.5, pal.primary)
        lineGrad.addColorStop(1, `rgba(${pal.rgbSecondary}, 0.15)`)
        ctx.fillStyle = lineGrad
        ctx.fillRect(0, splitY - 2, w, 4)
      }
      break
    }

    case 'floating_card': {
      // Full-bleed camera background + floating rounded 16:9 karaoke card + slim bottom EQ ribbon
      if (hasCamera) {
        drawCameraRegion(ctx, state, 0, 0, w, h)
      } else {
        drawBackdrop(ctx, state.backdropMedia, w, h, pal.rgbPrimary, pal.rgbSecondary, state.backdropFocus)
      }

      // Soft bottom vignette for EQ ribbon & title readability
      const botVig = ctx.createLinearGradient(0, h * 0.72, 0, h)
      botVig.addColorStop(0, 'rgba(8, 7, 13, 0)')
      botVig.addColorStop(1, 'rgba(8, 7, 13, 0.72)')
      ctx.fillStyle = botVig
      ctx.fillRect(0, h * 0.72, w, h * 0.28)

      const { x: cardX, y: cardY, w: cardW, h: cardH } = getFloatingCardRect(w, h, state.showWatermark, state.cardPos)
      const radius = Math.round(28 * s)

      ctx.save()
      ctx.shadowColor = 'rgba(0, 0, 0, 0.62)'
      ctx.shadowBlur = Math.round(36 * s)
      ctx.shadowOffsetY = Math.round(14 * s)
      drawRoundedRect(ctx, cardX, cardY, cardW, cardH, radius)
      ctx.fillStyle = '#0c0a12'
      ctx.fill()
      ctx.restore()

      ctx.save()
      drawRoundedRect(ctx, cardX, cardY, cardW, cardH, radius)
      ctx.clip()
      if (karaokeSrc) {
        drawContainWithBackdrop(ctx, karaokeSrc, cardX, cardY, cardW, cardH, karaokeCrop, karaokeW, karaokeH)
      } else {
        ctx.fillStyle = 'rgba(255,255,255,0.06)'
        ctx.fillRect(cardX, cardY, cardW, cardH)
        ctx.fillStyle = 'rgba(255,255,255,0.65)'
        ctx.font = `600 ${Math.round(26 * s)}px system-ui, -apple-system, sans-serif`
        ctx.textAlign = 'center'
        ctx.textBaseline = 'middle'
        ctx.fillText(state.songTitle || 'Karaoke Card', cardX + cardW / 2, cardY + cardH / 2)
      }
      ctx.restore()

      ctx.save()
      drawRoundedRect(ctx, cardX, cardY, cardW, cardH, radius)
      ctx.strokeStyle = `rgba(${pal.rgbPrimary}, 0.55)`
      ctx.lineWidth = Math.max(2, 3 * s)
      ctx.stroke()
      ctx.restore()

      // Optional slim bottom EQ ribbon + title
      const eqW = Math.min(w * 0.72, 680 * s)
      const eqH = Math.round(64 * s)
      drawSlimEqRibbon(ctx, state.visualizerBins, (w - eqW) / 2, h - eqH - Math.round(78 * s), eqW, eqH, state.visualizerPalette ?? 'neon')
      if (state.songTitle && (state.showTitle ?? true)) {
        ctx.save()
        ctx.fillStyle = 'rgba(255, 255, 255, 0.92)'
        ctx.font = `700 ${Math.round(28 * s)}px system-ui, -apple-system, sans-serif`
        ctx.textAlign = 'center'
        ctx.textBaseline = 'middle'
        const t = state.songTitle.length > 36 ? `${state.songTitle.slice(0, 34)}…` : state.songTitle
        ctx.fillText(t, w / 2, h - Math.round(42 * s))
        ctx.restore()
      }
      break
    }

    case 'corner_pip': {
      // Fullscreen karaoke background + glowing circular singer PiP + top song pill + slim bottom waveform
      if (karaokeSrc) {
        drawContainWithBackdrop(ctx, karaokeSrc, 0, 0, w, h, karaokeCrop, karaokeW, karaokeH)
      } else {
        drawBackdrop(ctx, state.backdropMedia, w, h, pal.rgbPrimary, pal.rgbSecondary, state.backdropFocus)
      }

      const corner = state.pipCorner ?? 'bottom-right'
      const { cx, cy, r: pipR } = getCornerPipCircle(w, h, state.showWatermark, corner, state.pipPos)

      // Outer bass-reactive glow ring
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (22 + bass * 26) * s
      ctx.beginPath()
      ctx.arc(cx, cy, pipR + 5 * s, 0, Math.PI * 2)
      ctx.strokeStyle = pal.primary
      ctx.lineWidth = Math.max(4, (6 + bass * 4) * s)
      ctx.stroke()
      ctx.restore()

      // Circular camera clip
      ctx.save()
      ctx.beginPath()
      ctx.arc(cx, cy, pipR, 0, Math.PI * 2)
      ctx.clip()
      if (hasCamera) {
        drawCameraRegion(ctx, state, cx - pipR, cy - pipR, pipR * 2, pipR * 2)
      } else {
        ctx.fillStyle = '#14111d'
        ctx.fillRect(cx - pipR, cy - pipR, pipR * 2, pipR * 2)
        ctx.fillStyle = 'rgba(255,255,255,0.5)'
        ctx.font = `600 ${Math.round(22 * s)}px system-ui, sans-serif`
        ctx.textAlign = 'center'
        ctx.textBaseline = 'middle'
        ctx.fillText('CAM', cx, cy)
      }
      ctx.restore()

      if (state.songTitle) {
        drawSongPill(ctx, state.songTitle, w, h, state.showWatermark)
      }

      const wfW = Math.min(w * 0.78, 760 * s)
      const wfH = Math.round(62 * s)
      drawSlimWaveform(ctx, state.visualizerBins, (w - wfW) / 2, h - wfH - Math.round(36 * s), wfW, wfH, state.timeSec, state.visualizerPalette ?? 'neon')
      break
    }

    case 'camera': {
      if (hasCamera) {
        drawCameraRegion(ctx, state, 0, 0, w, h)
      } else {
        ctx.fillStyle = 'rgba(255, 255, 255, 0.5)'
        ctx.font = `600 ${Math.round(34 * s)}px system-ui, -apple-system, "Segoe UI", sans-serif`
        ctx.textAlign = 'center'
        ctx.textBaseline = 'middle'
        ctx.fillText('Enable Camera for Selfie Mode', w / 2, h / 2)
      }
      break
    }

    case 'vinyl_card': {
      drawVinylCardStyle(ctx, state.vinylStyle ?? 'classic', state, w, h)
      break
    }

    case 'visualizer':
    default: {
      drawBackdrop(ctx, state.backdropMedia, w, h, pal.rgbPrimary, pal.rgbSecondary, state.backdropFocus)
      drawVisualizer(ctx, state.visualizerStyle, state.visualizerBins, w, h, state.timeSec, {
        palette: state.visualizerPalette ?? 'neon',
        peaks: state.visualizerPeaks,
        bass,
      })
      if (state.songTitle && (state.showTitle ?? false)) {
        ctx.save()
        ctx.fillStyle = 'rgba(255, 255, 255, 0.94)'
        ctx.font = `700 ${Math.round(40 * s)}px system-ui, -apple-system, "Segoe UI", sans-serif`
        ctx.textAlign = 'center'
        ctx.textBaseline = 'middle'
        const title = state.songTitle.length > 38 ? `${state.songTitle.slice(0, 36)}…` : state.songTitle
        ctx.fillText(title, w / 2, h - Math.round(landscape ? 90 * s : 240 * s))
        ctx.restore()
      }
      break
    }
  }

  if (state.showWatermark) {
    drawWatermark(ctx, w, h, state.brandIcon)
  }
  ctx.restore()
}

async function pickSupportedVideoConfig(width: number, height: number, bitrate: number): Promise<VideoEncoderConfig | null> {
  if (typeof VideoEncoder === 'undefined') return null
  const candidates: VideoEncoderConfig[] = [
    { codec: 'avc1.640028', width, height, bitrate, framerate: RECORD_FPS },
    { codec: 'avc1.420028', width, height, bitrate: Math.min(bitrate, 4_500_000), framerate: RECORD_FPS },
    { codec: 'avc1.42001f', width, height, bitrate: Math.min(bitrate, 3_500_000), framerate: RECORD_FPS },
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

function buildMp4Blob(
  packets: EncodedVideoPacket[],
  width: number,
  height: number,
  decoderConfig?: VideoDecoderConfig,
): Blob {
  const target = new ArrayBufferTarget()
  const muxer = new Muxer({
    target,
    video: { codec: 'avc', width, height },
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

function evenDim(n: number): number {
  return Math.max(2, Math.round(n / 2) * 2)
}

interface AuxStreamRecorder {
  canvas: HTMLCanvasElement
  ctx: CanvasRenderingContext2D
  encoder: VideoEncoder
  packets: EncodedVideoPacket[]
  decoderConfig?: VideoDecoderConfig
  width: number
  height: number
  bytes: number
  frames: number
  capped: boolean
}

function normalizePacketDurations(packets: EncodedVideoPacket[], durationSec: number): void {
  for (let i = 0; i < packets.length - 1; i++) {
    const delta = packets[i + 1].timestamp - packets[i].timestamp
    if (delta > 0) packets[i].duration = delta
  }
  const last = packets.at(-1)
  if (last) last.duration = Math.max(1000, Math.round(durationSec * 1_000_000) - last.timestamp)
}

interface MicBlock {
  frame: number
  mono: Float32Array
}

interface MicClockPoint {
  micFrame: number
  videoFrame: number
}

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
  const input = new Float32Array(last.micFrame - first.micFrame)
  for (const { frame, mono } of blocks) {
    const start = frame - first.micFrame
    if (start >= input.length || start + mono.length <= 0) continue
    input.set(mono.subarray(Math.max(0, -start), input.length - start), Math.max(0, start))
  }
  fadeGaps(input, sampleRate)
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
  private readonly outWidth: number
  private readonly outHeight: number
  private readonly outBitrate: number
  private readonly initialConfig: OutputStyleConfig
  private encoder: VideoEncoder | null = null
  private cameraAux: AuxStreamRecorder | null = null
  private karaokeAux: AuxStreamRecorder | null = null
  private auxBytesTotal = 0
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
    private readonly aspectRatio: ExportAspectRatio = '9:16',
    private readonly enableAuxCapture = true,
  ) {
    const dims = getAspectDimensions(aspectRatio)
    this.outWidth = dims.width
    this.outHeight = dims.height
    this.outBitrate = dims.bitrate
    const snap = getFrameState()
    this.initialConfig = {
      layout,
      aspectRatio,
      visualizerStyle: snap.visualizerStyle,
      visualizerPalette: snap.visualizerPalette ?? 'neon',
      vinylStyle: snap.vinylStyle ?? 'classic',
      pipCorner: snap.pipCorner ?? 'bottom-right',
      cardPos: snap.cardPos,
      pipPos: snap.pipPos,
      backdropFocus: snap.backdropFocus,
      showWatermark: snap.showWatermark,
      showTitle: snap.showTitle ?? false,
      songTitle: snap.songTitle || songTitle,
      cameraEffects: {
        look: snap.effects.look,
        strength: snap.effects.strength,
        light: snap.effects.light,
        background: snap.effects.background,
      },
    }
    this.canvas = document.createElement('canvas')
    this.canvas.width = this.outWidth
    this.canvas.height = this.outHeight
    const ctx = this.canvas.getContext('2d', { alpha: false })
    if (!ctx) throw new Error('Could not initialize 2D canvas context')
    this.ctx = ctx
  }

  onCheckFrame?: (time: number, frame: HTMLCanvasElement) => void

  private async createAuxRecorder(width: number, height: number, bitrate: number): Promise<AuxStreamRecorder | null> {
    const w = evenDim(width)
    const h = evenDim(height)
    const cfg = await pickSupportedVideoConfig(w, h, bitrate)
    if (!cfg) return null
    const canvas = document.createElement('canvas')
    canvas.width = w
    canvas.height = h
    const ctx = canvas.getContext('2d', { alpha: false })
    if (!ctx) return null
    const rec: AuxStreamRecorder = {
      canvas,
      ctx,
      encoder: null as unknown as VideoEncoder,
      packets: [],
      width: w,
      height: h,
      bytes: 0,
      frames: 0,
      capped: false,
    }
    const encoder = new VideoEncoder({
      output: (chunk, meta) => {
        if (rec.capped || this.auxBytesTotal >= MAX_AUX_BYTES) {
          rec.capped = true
          return
        }
        const data = new Uint8Array(chunk.byteLength)
        chunk.copyTo(data)
        if (meta?.decoderConfig && !rec.decoderConfig) {
          rec.decoderConfig = meta.decoderConfig
        }
        rec.packets.push({
          data,
          type: chunk.type,
          timestamp: chunk.timestamp,
          duration: chunk.duration ?? Math.round(1_000_000 / RECORD_FPS),
        })
        rec.bytes += data.byteLength
        this.auxBytesTotal += data.byteLength
      },
      error: (err) => {
        console.warn('SingComfy aux VideoEncoder warning:', err)
        rec.capped = true
      },
    })
    encoder.configure(cfg)
    rec.encoder = encoder
    return rec
  }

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

    // 2. Prepare primary video encoder BEFORE starting t=0 clock
    const videoConfig = await pickSupportedVideoConfig(this.outWidth, this.outHeight, this.outBitrate)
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

    // 3. Prepare auxiliary raw camera & karaoke encoders for genuine post-record style switching
    if (this.enableAuxCapture) {
      const initState = this.getFrameState()
      const camEl = initState.cameraVideo
      if (camEl && camEl.videoWidth > 0 && camEl.videoHeight > 0) {
        const scale = Math.min(1, 960 / Math.max(camEl.videoWidth, camEl.videoHeight))
        this.cameraAux = await this.createAuxRecorder(
          camEl.videoWidth * scale,
          camEl.videoHeight * scale,
          1_800_000,
        )
      }
      const karEl = initState.karaokeVideo
      if (karEl && karEl.videoWidth > 0 && karEl.videoHeight > 0) {
        const crop = initState.karaokeCrop
        const cw = crop ? crop.width * karEl.videoWidth : karEl.videoWidth
        const ch = crop ? crop.height * karEl.videoHeight : karEl.videoHeight
        const scale = Math.min(1, 854 / Math.max(cw, ch, 1))
        this.karaokeAux = await this.createAuxRecorder(cw * scale, ch * scale, 1_200_000)
      }
      if (this.stopped) return
    }

    // 4. Latch shared t=0 wall-clock for video, vocal, and backing stems simultaneously
    this.startPerfMs = performance.now()
    this.sampleMicClock(0)
    this.capturing = true

    const tick = (): void => {
      if (this.stopped) return
      const elapsed = (performance.now() - this.startPerfMs) / 1000
      const lastPoint = this.vocalClock.at(-1)
      if (lastPoint && elapsed >= lastPoint.videoFrame / this.vocalSampleRate + 1) this.sampleMicClock(elapsed)
      if (!this.encoder || this.encoder.state !== 'configured' || this.encoder.encodeQueueSize >= 4) return

      const state = this.getFrameState()
      const renderState: CompositorFrameState = {
        ...state,
        aspectRatio: this.aspectRatio,
        durationSec: Math.max(state.durationSec ?? 0, elapsed),
        progressSec: elapsed,
      }
      renderCompositorFrame(this.ctx, renderState)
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

      // Store RAW unprocessed webcam frames in cameraAux so LUT, Fill Light, and BG effects
      // remain 100% non-destructive and changeable after recording.
      if (this.cameraAux && !this.cameraAux.capped && this.cameraAux.encoder.state === 'configured' &&
          this.cameraAux.encoder.encodeQueueSize < 4 && state.cameraVideo && state.cameraVideo.videoWidth > 0) {
        const aux = this.cameraAux
        drawCover(aux.ctx, state.cameraVideo, 0, 0, aux.width, aux.height, false)
        const vf = new VideoFrame(aux.canvas, { timestamp: timestampUs, duration: durationUs })
        const kf = aux.frames % (RECORD_FPS * 2) === 0
        aux.frames++
        try {
          aux.encoder.encode(vf, { keyFrame: kf })
        } finally {
          vf.close()
        }
      }

      // Encode auxiliary cropped karaoke video stream
      if (this.karaokeAux && !this.karaokeAux.capped && this.karaokeAux.encoder.state === 'configured' &&
          this.karaokeAux.encoder.encodeQueueSize < 4 && state.karaokeVideo && state.karaokeVideo.videoWidth > 0) {
        const aux = this.karaokeAux
        drawContainWithBackdrop(aux.ctx, state.karaokeVideo, 0, 0, aux.width, aux.height, state.karaokeCrop)
        const vf = new VideoFrame(aux.canvas, { timestamp: timestampUs, duration: durationUs })
        const kf = aux.frames % (RECORD_FPS * 2) === 0
        aux.frames++
        try {
          aux.encoder.encode(vf, { keyFrame: kf })
        } finally {
          vf.close()
        }
      }
    }
    tick()
    this.frameTimer = window.setInterval(tick, Math.round(1000 / RECORD_FPS))
  }

  private closeAux(aux: AuxStreamRecorder | null): void {
    if (!aux) return
    try { aux.encoder.close() } catch { /* ignore */ }
  }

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
    this.closeAux(this.cameraAux)
    this.closeAux(this.karaokeAux)
    this.cameraAux = null
    this.karaokeAux = null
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
      try { await this.encoder.flush() } catch (err) { console.error('SingComfy VideoEncoder flush error', err) }
      try { this.encoder.close() } catch { /* ignore */ }
      this.encoder = null
      normalizePacketDurations(this.videoPackets, durationSec)
      const previewBlob = buildMp4Blob(this.videoPackets, this.outWidth, this.outHeight, this.videoDecoderConfig)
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

    // Flush auxiliary raw streams for post-record style switching
    let cameraPackets: EncodedVideoPacket[] | undefined
    let cameraDecoderConfig: VideoDecoderConfig | undefined
    let cameraPreviewUrl: string | undefined
    let cameraWidth: number | undefined
    let cameraHeight: number | undefined
    if (this.cameraAux) {
      const aux = this.cameraAux
      this.cameraAux = null
      try { await aux.encoder.flush() } catch { /* ignore */ }
      try { aux.encoder.close() } catch { /* ignore */ }
      if (aux.packets.length > 0) {
        normalizePacketDurations(aux.packets, durationSec)
        cameraPackets = aux.packets
        cameraDecoderConfig = aux.decoderConfig
        cameraWidth = aux.width
        cameraHeight = aux.height
        cameraPreviewUrl = URL.createObjectURL(buildMp4Blob(aux.packets, aux.width, aux.height, aux.decoderConfig))
      }
    }

    let karaokePackets: EncodedVideoPacket[] | undefined
    let karaokeDecoderConfig: VideoDecoderConfig | undefined
    let karaokePreviewUrl: string | undefined
    let karaokeWidth: number | undefined
    let karaokeHeight: number | undefined
    if (this.karaokeAux) {
      const aux = this.karaokeAux
      this.karaokeAux = null
      try { await aux.encoder.flush() } catch { /* ignore */ }
      try { aux.encoder.close() } catch { /* ignore */ }
      if (aux.packets.length > 0) {
        normalizePacketDurations(aux.packets, durationSec)
        karaokePackets = aux.packets
        karaokeDecoderConfig = aux.decoderConfig
        karaokeWidth = aux.width
        karaokeHeight = aux.height
        karaokePreviewUrl = URL.createObjectURL(buildMp4Blob(aux.packets, aux.width, aux.height, aux.decoderConfig))
      }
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
      aspectRatio: this.aspectRatio,
      originalConfig: this.initialConfig,
      listeningMode: this.listeningMode,
      songTitle: this.songTitle,
      previewVideoUrl,
      vocalStem: buildVocalStem(this.vocalChunks, this.vocalClock, this.vocalSampleRate),
      backingStem,
      videoPackets: this.videoPackets,
      videoDecoderConfig: this.videoDecoderConfig,
      cameraPackets,
      cameraDecoderConfig,
      cameraPreviewUrl,
      cameraWidth,
      cameraHeight,
      karaokePackets,
      karaokeDecoderConfig,
      karaokePreviewUrl,
      karaokeWidth,
      karaokeHeight,
      fallbackWebmBlob,
    }
  }
}

async function seekVideoTo(video: HTMLVideoElement, timeSec: number): Promise<void> {
  if (Math.abs(video.currentTime - timeSec) < 0.008 && video.readyState >= 2) return
  await new Promise<void>((resolve) => {
    const done = (): void => {
      video.removeEventListener('seeked', done)
      resolve()
    }
    const timer = window.setTimeout(done, 250)
    video.addEventListener('seeked', () => {
      window.clearTimeout(timer)
      done()
    }, { once: true })
    video.currentTime = Math.max(0, Math.min(video.duration || timeSec, timeSec))
  })
}

async function loadVideoElement(url: string): Promise<HTMLVideoElement> {
  const video = document.createElement('video')
  video.muted = true
  video.playsInline = true
  video.preload = 'auto'
  video.src = url
  await new Promise<void>((resolve, reject) => {
    if (video.readyState >= 2) return resolve()
    video.onloadeddata = () => resolve()
    video.onerror = () => reject(new Error('Failed to load source clip for re-composition.'))
    video.load()
  })
  return video
}

/**
 * Re-composes a recorded take into a new style, visualizer, palette, corner, or aspect ratio
 * using hardware WebCodecs H.264 encoding and offline 28-band FFT spectrum analysis.
 */
async function recomposeVideoPackets(
  take: RecordedTake,
  config: OutputStyleConfig,
  left: Float32Array,
  right: Float32Array,
  sampleRate: number,
  backdropMedia: HTMLImageElement | HTMLVideoElement | null,
  brandIcon: HTMLImageElement | null,
  cameraEffects: CameraEffects | null,
  /** Optional when running offline fallback without WebGL2 context. */
  background: CameraBackground | null | null,
  onProgress?: (fraction: number) => void,
): Promise<{ packets: EncodedVideoPacket[]; decoderConfig?: VideoDecoderConfig; width: number; height: number }> {
  const { width, height, bitrate } = getAspectDimensions(config.aspectRatio)
  const encCfg = await pickSupportedVideoConfig(width, height, bitrate)
  if (!encCfg) throw new Error('H.264 encoder unavailable for re-composition.')

  const canvas = document.createElement('canvas')
  canvas.width = width
  canvas.height = height
  const ctx = canvas.getContext('2d', { alpha: false })
  if (!ctx) throw new Error('Could not create canvas for re-composition.')

  const needCamera = ['split', 'floating_card', 'corner_pip', 'camera'].includes(config.layout)
  const needKaraoke = ['split', 'floating_card', 'corner_pip'].includes(config.layout)

  const camVideo = needCamera && take.cameraPreviewUrl ? await loadVideoElement(take.cameraPreviewUrl) : null
  const karVideo = needKaraoke && take.karaokePreviewUrl ? await loadVideoElement(take.karaokePreviewUrl) : null

  const packets: EncodedVideoPacket[] = []
  let decoderConfig: VideoDecoderConfig | undefined
  const encoder = new VideoEncoder({
    output: (chunk, meta) => {
      const data = new Uint8Array(chunk.byteLength)
      chunk.copyTo(data)
      if (meta?.decoderConfig && !decoderConfig) decoderConfig = meta.decoderConfig
      packets.push({
        data,
        type: chunk.type,
        timestamp: chunk.timestamp,
        duration: chunk.duration ?? Math.round(1_000_000 / RECORD_FPS),
      })
    },
    error: (err) => console.error('Recompose VideoEncoder error:', err),
  })
  encoder.configure(encCfg)

  const analyzer = new OfflineSpectrumAnalyzer(sampleRate, 1024, 28)
  const totalFrames = Math.max(1, Math.ceil(take.durationSec * RECORD_FPS))
  const frameDurUs = Math.round(1_000_000 / RECORD_FPS)
  const dtSec = 1 / RECORD_FPS
  const resolvedEffects: CameraEffects = cameraEffects ?? {
    ...defaultCamera,
    ...(config.cameraEffects ?? {}),
  }
  const hasCamFx = resolvedEffects.look !== 'Original' || resolvedEffects.light > 0 || resolvedEffects.background !== 'None'

  try {
    for (let i = 0; i < totalFrames; i++) {
      const timeSec = i / RECORD_FPS
      if (camVideo) {
        await seekVideoTo(camVideo, timeSec)
        if (background && resolvedEffects.background !== 'None') {
          await background.segmentFrame(camVideo, timeSec * 1000)
        }
      }
      if (karVideo) await seekVideoTo(karVideo, timeSec)
      if (backdropMedia instanceof HTMLVideoElement && backdropMedia.duration > 0) {
        await seekVideoTo(backdropMedia, timeSec % backdropMedia.duration)
      }

      const centerSample = Math.round(timeSec * sampleRate)
      const spec = analyzer.analyzeWindow(left, right, centerSample, dtSec)

      renderCompositorFrame(ctx, {
        layout: config.layout,
        aspectRatio: config.aspectRatio,
        pipCorner: config.pipCorner,
        cardPos: config.cardPos,
        pipPos: config.pipPos,
        backdropFocus: config.backdropFocus,
        showWatermark: config.showWatermark,
        showTitle: config.showTitle,
        songTitle: config.songTitle,
        effects: resolvedEffects,
        background,
        cameraVideo: camVideo,
        cameraFrame: camVideo && !(hasCamFx && background) ? camVideo : undefined,
        cameraFrameWidth: camVideo?.videoWidth,
        cameraFrameHeight: camVideo?.videoHeight,
        cameraAlreadyMirrored: false,
        karaokeVideo: karVideo,
        karaokeFrame: karVideo ?? undefined,
        karaokeFrameWidth: karVideo?.videoWidth,
        karaokeFrameHeight: karVideo?.videoHeight,
        karaokeCrop: null,
        backdropMedia,
        visualizerStyle: config.visualizerStyle,
        vinylStyle: config.vinylStyle ?? 'classic',
        visualizerPalette: config.visualizerPalette,
        visualizerBins: spec.bins,
        visualizerPeaks: spec.peaks,
        bassEnergy: spec.bass,
        timeSec,
        durationSec: take.durationSec,
        progressSec: timeSec,
        brandIcon,
      })

      while (encoder.encodeQueueSize >= 8) {
        await new Promise((r) => setTimeout(r, 4))
      }
      const vf = new VideoFrame(canvas, { timestamp: i * frameDurUs, duration: frameDurUs })
      try {
        encoder.encode(vf, { keyFrame: i % (RECORD_FPS * 2) === 0 })
      } finally {
        vf.close()
      }
      if (onProgress && i % 6 === 0) onProgress(i / totalFrames)
    }
    await encoder.flush()
    normalizePacketDurations(packets, take.durationSec)
    onProgress?.(1)
  } finally {
    try { encoder.close() } catch { /* ignore */ }
    if (camVideo) { camVideo.pause(); camVideo.removeAttribute('src'); camVideo.load() }
    if (karVideo) { karVideo.pause(); karVideo.removeAttribute('src'); karVideo.load() }
  }

  return { packets, decoderConfig, width, height }
}

export async function exportRecordedTake(
  take: RecordedTake,
  mix: MixSettings,
  curves: MixCurves,
  outputConfig?: OutputStyleConfig,
  extras?: {
    backdropMedia?: HTMLImageElement | HTMLVideoElement | null
    brandIcon?: HTMLImageElement | null
    background?: CameraBackground | null
    cameraEffects?: CameraEffects | null
    onProgress?: (fraction: number) => void
  },
): Promise<Uint8Array> {
  const targetSampleRate = 48000
  const mixedBuffer = await renderMixedAudioBuffer(
    take.vocalStem,
    take.backingStem,
    take.durationSec,
    mix,
    targetSampleRate,
    curves,
  )
  const left = mixedBuffer.getChannelData(0).slice()
  const right = mixedBuffer.getChannelData(1).slice()

  const cfg = outputConfig ?? take.originalConfig
  const needsRecompose = Boolean(outputConfig && !isSameOutputConfig(outputConfig, take.originalConfig))

  let packets: EncodedVideoPacket[]
  let decoderConfig: VideoDecoderConfig | undefined
  let width: number
  let height: number

  if (!needsRecompose && take.videoPackets.length > 0) {
    // Copy packet buffers so live review preview stays valid if modal remains open or user re-exports
    packets = take.videoPackets.map((pkt) => ({ ...pkt, data: pkt.data.slice() }))
    decoderConfig = take.videoDecoderConfig
    const dims = getAspectDimensions(take.aspectRatio)
    width = dims.width
    height = dims.height
  } else {
    const recomposed = await recomposeVideoPackets(
      take,
      cfg,
      left,
      right,
      targetSampleRate,
      extras?.backdropMedia ?? null,
      extras?.brandIcon ?? null,
      extras?.cameraEffects ?? null,
      extras?.background ?? null,
      extras?.onProgress,
    )
    packets = recomposed.packets
    decoderConfig = recomposed.decoderConfig
    width = recomposed.width
    height = recomposed.height
  }

  if (packets.length === 0) {
    throw new Error('No H.264 video packets were available; cannot export mixed MP4.')
  }

  const worker = new Worker(new URL('./exportWorker.ts', import.meta.url), { type: 'module' })
  try {
    return await new Promise<Uint8Array>((resolve, reject) => {
      worker.onerror = (event) => reject(new Error(event.message || 'Export worker failed.'))
      worker.onmessage = ({ data }) => data.error ? reject(new Error(data.error)) : resolve(data.result)
      worker.postMessage({
        width, height, targetSampleRate, left, right,
        videoPackets: packets, videoDecoderConfig: decoderConfig,
      }, [left.buffer, right.buffer, ...packets.map((pkt) => pkt.data.buffer)])
    })
  } finally {
    worker.terminate()
  }
}
