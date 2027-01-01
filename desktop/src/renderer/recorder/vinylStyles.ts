import type { VinylStyle, VisualizerPalette } from '@shared/types'
import { getPalette, type PaletteSpec } from './visualizers'

export const VINYL_STYLE_OPTIONS: Array<{ id: VinylStyle; label: string; short: string }> = [
  { id: 'classic', label: 'Classic Sleeve', short: 'Classic' },
  { id: 'turntable', label: 'Studio Turntable', short: 'Deck' },
  { id: 'cassette', label: 'Retro Cassette', short: 'Tape' },
  { id: 'jewel', label: 'CD Jewel Case', short: 'CD' },
  { id: 'polaroid', label: 'Polaroid Stack', short: 'Polaroid' },
  { id: 'floating', label: 'Floating Vinyl', short: 'Minimal' },
  { id: 'jukebox', label: 'Neon Jukebox', short: 'Jukebox' },
  { id: 'magazine', label: 'Editorial Poster', short: 'Poster' },
  { id: 'glass', label: 'Frosted Player', short: 'Glass' },
  { id: 'reel', label: 'Studio Reel-to-Reel', short: 'Reel' },
]

export interface VinylRenderState {
  songTitle: string
  visualizerPalette?: VisualizerPalette
  visualizerBins: Float32Array
  bassEnergy?: number
  timeSec: number
  durationSec?: number
  progressSec?: number
  backdropMedia: HTMLImageElement | HTMLVideoElement | null
  backdropFocus?: { x: number; y: number }
}

const SUBTITLE = 'SINGCOMFY COVER'

function isMediaReady(media: HTMLImageElement | HTMLVideoElement | null): media is HTMLImageElement | HTMLVideoElement {
  if (!media) return false
  if (media instanceof HTMLVideoElement) return media.readyState >= 2 && media.videoWidth > 0 && media.videoHeight > 0
  return media.complete && media.naturalWidth > 0 && media.naturalHeight > 0
}

function mediaSize(media: HTMLImageElement | HTMLVideoElement): { w: number; h: number } {
  return media instanceof HTMLVideoElement
    ? { w: media.videoWidth, h: media.videoHeight }
    : { w: media.naturalWidth, h: media.naturalHeight }
}

function rrect(ctx: CanvasRenderingContext2D, x: number, y: number, w: number, h: number, r: number): void {
  const rad = Math.min(r, w / 2, h / 2)
  ctx.beginPath()
  ctx.moveTo(x + rad, y)
  ctx.arcTo(x + w, y, x + w, y + h, rad)
  ctx.arcTo(x + w, y + h, x, y + h, rad)
  ctx.arcTo(x, y + h, x, y, rad)
  ctx.arcTo(x, y, x + w, y, rad)
  ctx.closePath()
}

function drawCoverImage(
  ctx: CanvasRenderingContext2D,
  media: HTMLImageElement | HTMLVideoElement,
  dx: number,
  dy: number,
  dw: number,
  dh: number,
  focus?: { x: number; y: number },
): void {
  const { w: sw, h: sh } = mediaSize(media)
  if (sw <= 0 || sh <= 0) return
  const fx = Math.max(0, Math.min(1, focus?.x ?? 0.5))
  const fy = Math.max(0, Math.min(1, focus?.y ?? 0.5))
  const scale = Math.max(dw / sw, dh / sh)
  const cw = dw / scale
  const ch = dh / scale
  const sx = Math.max(0, Math.min(sw - cw, sw * fx - cw * 0.5))
  const sy = Math.max(0, Math.min(sh - ch, sh * fy - ch * 0.5))
  ctx.drawImage(media, sx, sy, cw, ch, dx, dy, dw, dh)
}

function drawBackdropFull(
  ctx: CanvasRenderingContext2D,
  w: number,
  h: number,
  pal: PaletteSpec,
  art: HTMLImageElement | HTMLVideoElement | null,
  dimAlpha: number,
  focus?: { x: number; y: number },
): void {
  ctx.fillStyle = '#09080f'
  ctx.fillRect(0, 0, w, h)
  if (art) {
    ctx.save()
    ctx.filter = `blur(${Math.round(Math.min(w, h) * 0.04)}px)`
    ctx.globalAlpha = 0.56
    drawCoverImage(ctx, art, -w * 0.06, -h * 0.06, w * 1.12, h * 1.12, focus)
    ctx.restore()
    ctx.fillStyle = `rgba(9, 8, 15, ${dimAlpha})`
    ctx.fillRect(0, 0, w, h)
  }
  const rad = ctx.createRadialGradient(w * 0.5, h * 0.4, Math.min(w, h) * 0.04, w * 0.5, h * 0.44, Math.max(w, h) * 0.65)
  rad.addColorStop(0, `rgba(${pal.rgbPrimary}, 0.24)`)
  rad.addColorStop(0.55, `rgba(${pal.rgbSecondary}, 0.12)`)
  rad.addColorStop(1, 'rgba(9, 8, 15, 0)')
  ctx.fillStyle = rad
  ctx.fillRect(0, 0, w, h)
}

function drawCoverTile(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  size: number,
  radius: number,
  pal: PaletteSpec,
  art: HTMLImageElement | HTMLVideoElement | null,
  focus?: { x: number; y: number },
): void {
  ctx.save()
  rrect(ctx, x, y, size, size, radius)
  ctx.clip()
  if (art) {
    drawCoverImage(ctx, art, x, y, size, size, focus)
  } else {
    const g = ctx.createLinearGradient(x, y, x + size, y + size)
    g.addColorStop(0, pal.primary)
    g.addColorStop(0.58, pal.secondary)
    g.addColorStop(1, '#120e20')
    ctx.fillStyle = g
    ctx.fillRect(x, y, size, size)
    ctx.fillStyle = 'rgba(255, 255, 255, 0.84)'
    ctx.font = `700 ${Math.round(size * 0.36)}px system-ui, sans-serif`
    ctx.textAlign = 'center'
    ctx.textBaseline = 'middle'
    ctx.fillText('\u266A', x + size * 0.5, y + size * 0.52)
  }
  ctx.restore()
}

function drawVinylDisc(
  ctx: CanvasRenderingContext2D,
  cx: number,
  cy: number,
  r: number,
  angle: number,
  pal: PaletteSpec,
  art: HTMLImageElement | HTMLVideoElement | null,
  opts?: { labelRatio?: number; useArtLabel?: boolean; grooves?: number; focus?: { x: number; y: number } },
): void {
  const labelRatio = opts?.labelRatio ?? 0.34
  const useArtLabel = Boolean(opts?.useArtLabel && art)
  const grooves = opts?.grooves ?? 14

  ctx.save()
  ctx.translate(cx, cy)
  ctx.shadowColor = 'rgba(0, 0, 0, 0.72)'
  ctx.shadowBlur = 20
  ctx.shadowOffsetY = 8
  ctx.fillStyle = '#0e0c14'
  ctx.beginPath()
  ctx.arc(0, 0, r, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  ctx.save()
  ctx.translate(cx, cy)
  ctx.rotate(angle)

  ctx.strokeStyle = 'rgba(255, 255, 255, 0.14)'
  ctx.lineWidth = 1.4
  ctx.beginPath()
  ctx.arc(0, 0, r - 0.7, 0, Math.PI * 2)
  ctx.stroke()

  const startR = r * (labelRatio + 0.08)
  const endR = r * 0.95
  const step = (endR - startR) / grooves
  for (let i = 0; i <= grooves; i++) {
    const gr = startR + i * step
    ctx.strokeStyle = i % 3 === 0 ? 'rgba(255, 255, 255, 0.085)' : 'rgba(255, 255, 255, 0.04)'
    ctx.lineWidth = 0.85
    ctx.beginPath()
    ctx.arc(0, 0, gr, 0, Math.PI * 2)
    ctx.stroke()
  }

  // Subtle rotational specular arcs (radial, no diagonal sweep)
  ctx.strokeStyle = `rgba(${pal.rgbAccent}, 0.14)`
  ctx.lineWidth = r * 0.2
  ctx.beginPath()
  ctx.arc(0, 0, r * 0.68, -0.36, 0.42)
  ctx.stroke()
  ctx.beginPath()
  ctx.arc(0, 0, r * 0.68, Math.PI - 0.36, Math.PI + 0.42)
  ctx.stroke()

  const lr = r * labelRatio
  ctx.save()
  ctx.beginPath()
  ctx.arc(0, 0, lr, 0, Math.PI * 2)
  ctx.clip()
  if (useArtLabel && art) {
    drawCoverImage(ctx, art, -lr, -lr, lr * 2, lr * 2, opts?.focus)
  } else {
    const lg = ctx.createLinearGradient(-lr, -lr, lr, lr)
    lg.addColorStop(0, pal.primary)
    lg.addColorStop(1, pal.secondary)
    ctx.fillStyle = lg
    ctx.fillRect(-lr, -lr, lr * 2, lr * 2)
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
    ctx.lineWidth = 1
    ctx.beginPath()
    ctx.arc(0, 0, lr * 0.72, 0, Math.PI * 2)
    ctx.stroke()
  }
  ctx.restore()

  ctx.strokeStyle = 'rgba(255, 255, 255, 0.35)'
  ctx.lineWidth = 1.5
  ctx.beginPath()
  ctx.arc(0, 0, lr, 0, Math.PI * 2)
  ctx.stroke()

  ctx.fillStyle = '#09080f'
  ctx.beginPath()
  ctx.arc(0, 0, Math.max(3.5, lr * 0.18), 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()
}

function drawProgressBar(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  progress: number,
  pal: PaletteSpec,
): void {
  rrect(ctx, x, y, w, h, h / 2)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.14)'
  ctx.fill()
  const fw = Math.max(h, w * Math.max(0.02, Math.min(1, progress)))
  const g = ctx.createLinearGradient(x, y, x + w, y)
  g.addColorStop(0, pal.primary)
  g.addColorStop(0.6, pal.accent)
  g.addColorStop(1, pal.secondary)
  rrect(ctx, x, y, fw, h, h / 2)
  ctx.fillStyle = g
  ctx.fill()
}

function fitTitle(ctx: CanvasRenderingContext2D, title: string, maxWidth: number): string {
  let text = title.trim() || 'SingComfy Cover'
  if (ctx.measureText(text).width <= maxWidth) return text
  while (text.length > 6 && ctx.measureText(`${text}\u2026`).width > maxWidth) {
    text = text.slice(0, -1)
  }
  return `${text.trimEnd()}\u2026`
}

function formatTime(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  const m = Math.floor(s / 60)
  const rem = s % 60
  return `${m}:${rem < 10 ? '0' : ''}${rem}`
}

function normalizeBins(raw: Float32Array): Float32Array {
  if (raw.length === 28) return raw
  const out = new Float32Array(28)
  if (raw.length === 0) return out
  for (let i = 0; i < 28; i++) {
    out[i] = raw[Math.min(raw.length - 1, Math.floor((i / 28) * raw.length))]
  }
  return out
}

interface DrawCtx {
  pal: PaletteSpec
  bins: Float32Array
  bass: number
  t: number
  progress: number
  dur: number
  pos: number
  title: string
  art: HTMLImageElement | HTMLVideoElement | null
  focus?: { x: number; y: number }
}

function drawClassic(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, h: number): void {
  const { pal, bins, bass, t, progress, art, title } = st
  const discR = 110 * (1 + bass * 0.035)
  const sleeveSize = 204
  const sleeveX = (w - sleeveSize) / 2
  const sleeveY = 104
  const discCx = w * 0.5
  const discCy = sleeveY + sleeveSize * 0.92

  const spokes = 56
  ctx.save()
  ctx.translate(discCx, discCy)
  ctx.rotate(t * 0.16)
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = 8 + bass * 12
  for (let i = 0; i < spokes; i++) {
    const ang = (i / spokes) * Math.PI * 2
    const bi = i < 28 ? i : 55 - i
    const len = 8 + bins[bi] * 36
    ctx.strokeStyle = i % 2 === 0 ? `rgba(${pal.rgbPrimary}, 0.82)` : `rgba(${pal.rgbAccent}, 0.7)`
    ctx.lineWidth = 2.4
    ctx.lineCap = 'round'
    ctx.beginPath()
    ctx.moveTo(Math.cos(ang) * (discR + 4), Math.sin(ang) * (discR + 4))
    ctx.lineTo(Math.cos(ang) * (discR + 4 + len), Math.sin(ang) * (discR + 4 + len))
    ctx.stroke()
  }
  ctx.restore()

  drawVinylDisc(ctx, discCx, discCy, discR, t * 0.88, pal, art, { labelRatio: 0.34 })

  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.65)'
  ctx.shadowBlur = 24
  ctx.shadowOffsetY = 10
  rrect(ctx, sleeveX, sleeveY, sleeveSize, sleeveSize, 14)
  ctx.fillStyle = '#14111f'
  ctx.fill()
  ctx.restore()

  drawCoverTile(ctx, sleeveX, sleeveY, sleeveSize, 14, pal, art, st.focus)
  rrect(ctx, sleeveX, sleeveY, sleeveSize, sleeveSize, 14)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
  ctx.lineWidth = 1.4
  ctx.stroke()

  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
  ctx.font = '800 22px system-ui, -apple-system, sans-serif'
  ctx.fillText(fitTitle(ctx, title, w - 56), w * 0.5, 514)

  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.88)`
  ctx.font = '700 10.5px ui-monospace, monospace'
  ctx.fillText(SUBTITLE, w * 0.5, 537)
  drawProgressBar(ctx, 56, 562, w - 112, 5, progress, pal)
}

function drawTurntable(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, h: number): void {
  const { pal, bins, bass, t, progress, dur, pos, art, title } = st
  const px = 26, py = 62, pw = w - 52, ph = 376
  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.75)'
  ctx.shadowBlur = 28
  ctx.shadowOffsetY = 12
  rrect(ctx, px, py, pw, ph, 22)
  const plinthGrad = ctx.createLinearGradient(px, py, px, py + ph)
  plinthGrad.addColorStop(0, '#1d1a29')
  plinthGrad.addColorStop(1, '#100e17')
  ctx.fillStyle = plinthGrad
  ctx.fill()
  ctx.restore()

  rrect(ctx, px, py, pw, ph, 22)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.14)'
  ctx.lineWidth = 1.4
  ctx.stroke()

  const cx = w * 0.455
  const cy = py + 168
  const platterR = 118
  ctx.fillStyle = '#252233'
  ctx.beginPath()
  ctx.arc(cx, cy, platterR + 8, 0, Math.PI * 2)
  ctx.fill()

  const dots = 36
  for (let i = 0; i < dots; i++) {
    const a = (i / dots) * Math.PI * 2 + t * 0.9
    const midEnergy = bins[i % 14]
    ctx.fillStyle = i % 3 === 0
      ? `rgba(${pal.rgbAccent}, ${0.32 + midEnergy * 0.65})`
      : 'rgba(255, 255, 255, 0.22)'
    ctx.beginPath()
    ctx.arc(cx + Math.cos(a) * (platterR + 3.5), cy + Math.sin(a) * (platterR + 3.5), 1.6, 0, Math.PI * 2)
    ctx.fill()
  }

  drawVinylDisc(ctx, cx, cy, platterR - 3, t * 0.95, pal, art, { labelRatio: 0.36, useArtLabel: true, focus: st.focus })

  const pivX = px + pw - 36
  const pivY = py + 44
  ctx.fillStyle = '#2b283b'
  ctx.beginPath()
  ctx.arc(pivX, pivY, 20, 0, Math.PI * 2)
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.25)'
  ctx.lineWidth = 1.5
  ctx.stroke()

  ctx.save()
  ctx.translate(pivX, pivY)
  ctx.rotate(0.24 + progress * 0.17)
  ctx.fillStyle = '#94a3b8'
  rrect(ctx, -6, -24, 12, 16, 3)
  ctx.fill()
  ctx.strokeStyle = '#cbd5e1'
  ctx.lineWidth = 4
  ctx.lineCap = 'round'
  ctx.beginPath()
  ctx.moveTo(0, -6)
  ctx.bezierCurveTo(10, 56, -14, 124, -18, 174)
  ctx.stroke()
  ctx.translate(-18, 174)
  ctx.rotate(0.26)
  ctx.fillStyle = '#181524'
  rrect(ctx, -6, -2, 12, 22, 3)
  ctx.fill()
  ctx.strokeStyle = pal.primary
  ctx.lineWidth = 1.4
  ctx.stroke()
  ctx.shadowColor = pal.accent
  ctx.shadowBlur = 8 + bass * 10
  ctx.fillStyle = pal.accent
  ctx.beginPath()
  ctx.arc(0, 17, 2.8 + bass * 1.4, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  rrect(ctx, px + 18, py + ph - 52, 34, 24, 6)
  ctx.fillStyle = '#13111c'
  ctx.fill()
  ctx.strokeStyle = `rgba(${pal.rgbPrimary}, ${0.5 + bass * 0.5})`
  ctx.lineWidth = 1.4
  ctx.stroke()
  ctx.fillStyle = pal.primary
  ctx.beginPath()
  ctx.arc(px + 35, py + ph - 40, 3.5, 0, Math.PI * 2)
  ctx.fill()

  const bayX = px + 66
  const bayY = py + ph - 52
  const bayW = pw - 86
  const bayH = 26
  rrect(ctx, bayX, bayY, bayW, bayH, 6)
  ctx.fillStyle = 'rgba(6, 5, 10, 0.86)'
  ctx.fill()
  const barStep = (bayW - 12) / 28
  for (let i = 0; i < 28; i++) {
    const bh = Math.max(3, bins[i] * (bayH - 8))
    ctx.fillStyle = i < 10 ? pal.primary : i < 20 ? pal.accent : pal.secondary
    ctx.fillRect(bayX + 6 + i * barStep, bayY + bayH - 4 - bh, Math.max(2, barStep - 2), bh)
  }

  ctx.textAlign = 'left'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.9)`
  ctx.font = '700 10px ui-monospace, monospace'
  ctx.fillText(`33 RPM  /  ${SUBTITLE}`, 30, 480)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
  ctx.font = '800 24px system-ui, -apple-system, sans-serif'
  ctx.fillText(fitTitle(ctx, title, w - 60), 30, 510)
  drawProgressBar(ctx, 30, 536, w - 60, 5, progress, pal)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.52)'
  ctx.font = '600 11px ui-monospace, monospace'
  ctx.fillText(formatTime(pos), 30, 558)
  ctx.textAlign = 'right'
  ctx.fillText(formatTime(dur), w - 30, 558)
}

function drawCassette(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, _h: number): void {
  const { pal, bins, bass, t, progress, art, title } = st
  const cw = 304
  const ch = 194
  const cx = (w - cw) / 2
  const cy = 128

  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.72)'
  ctx.shadowBlur = 24
  ctx.shadowOffsetY = 12
  rrect(ctx, cx, cy, cw, ch, 14)
  const shellG = ctx.createLinearGradient(cx, cy, cx, cy + ch)
  shellG.addColorStop(0, '#242031')
  shellG.addColorStop(1, '#12101a')
  ctx.fillStyle = shellG
  ctx.fill()
  ctx.restore()

  rrect(ctx, cx, cy, cw, ch, 14)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.lineWidth = 1.4
  ctx.stroke()

  for (const [sx, sy] of [[cx + 12, cy + 12], [cx + cw - 12, cy + 12], [cx + 12, cy + ch - 12], [cx + cw - 12, cy + ch - 12]]) {
    ctx.fillStyle = 'rgba(255, 255, 255, 0.22)'
    ctx.beginPath()
    ctx.arc(sx, sy, 3.2, 0, Math.PI * 2)
    ctx.fill()
  }

  const lx = cx + 18, ly = cy + 16, lw = cw - 36, lh = 124
  rrect(ctx, lx, ly, lw, lh, 8)
  ctx.fillStyle = '#f4f0e8'
  ctx.fill()

  ctx.save()
  rrect(ctx, lx, ly, lw, 38, 8)
  ctx.clip()
  if (art) {
    drawCoverImage(ctx, art, lx, ly - 55, lw, lw, st.focus)
    ctx.fillStyle = 'rgba(10, 8, 18, 0.4)'
    ctx.fillRect(lx, ly, lw, 38)
  } else {
    const sg = ctx.createLinearGradient(lx, ly, lx + lw, ly)
    sg.addColorStop(0, pal.primary)
    sg.addColorStop(1, pal.secondary)
    ctx.fillStyle = sg
    ctx.fillRect(lx, ly, lw, 38)
  }
  ctx.restore()

  ctx.fillStyle = '#ffffff'
  ctx.textAlign = 'left'
  ctx.textBaseline = 'alphabetic'
  ctx.font = '800 13px system-ui, sans-serif'
  ctx.fillText(fitTitle(ctx, title.toUpperCase(), lw - 62), lx + 12, ly + 23)
  ctx.textAlign = 'right'
  ctx.font = '700 10px ui-monospace, monospace'
  ctx.fillStyle = pal.accent
  ctx.fillText('A-90', lx + lw - 12, ly + 23)

  const wx = lx + 28, wy = ly + 50, ww = lw - 56, wh = 54
  rrect(ctx, wx, wy, ww, wh, 27)
  ctx.fillStyle = '#0d0b14'
  ctx.fill()
  ctx.strokeStyle = `rgba(${pal.rgbPrimary}, ${0.35 + bass * 0.45})`
  ctx.lineWidth = 1.6
  ctx.stroke()

  const leftR = 30 - progress * 8
  const rightR = 20 + progress * 9
  const spY = wy + wh / 2
  const leftX = wx + 40
  const rightX = wx + ww - 40

  ctx.save()
  rrect(ctx, wx, wy, ww, wh, 27)
  ctx.clip()
  ctx.fillStyle = '#261d2e'
  ctx.beginPath()
  ctx.arc(leftX, spY, leftR, 0, Math.PI * 2)
  ctx.arc(rightX, spY, rightR, 0, Math.PI * 2)
  ctx.fill()
  for (const [hx, spd] of [[leftX, 1.35], [rightX, 1.08]] as const) {
    ctx.save()
    ctx.translate(hx, spY)
    ctx.rotate(-t * spd)
    ctx.fillStyle = '#f8fafc'
    ctx.beginPath()
    ctx.arc(0, 0, 14, 0, Math.PI * 2)
    ctx.fill()
    ctx.fillStyle = '#110f1a'
    ctx.beginPath()
    ctx.arc(0, 0, 9.5, 0, Math.PI * 2)
    ctx.fill()
    ctx.fillStyle = '#f8fafc'
    for (let k = 0; k < 6; k++) {
      ctx.save()
      ctx.rotate((k / 6) * Math.PI * 2)
      ctx.fillRect(-1.5, -10.5, 3, 4.5)
      ctx.restore()
    }
    ctx.restore()
  }
  ctx.restore()

  ctx.fillStyle = '#191625'
  ctx.beginPath()
  ctx.moveTo(cx + 46, cy + ch)
  ctx.lineTo(cx + 62, cy + ch - 34)
  ctx.lineTo(cx + cw - 62, cy + ch - 34)
  ctx.lineTo(cx + cw - 46, cy + ch)
  ctx.closePath()
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.12)'
  ctx.stroke()

  const eqX = 32, eqY = 368, eqW = w - 64, eqH = 88
  rrect(ctx, eqX, eqY, eqW, eqH, 12)
  ctx.fillStyle = 'rgba(10, 9, 17, 0.72)'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.1)'
  ctx.stroke()

  const step = (eqW - 24) / 28
  for (let i = 0; i < 28; i++) {
    const bh = Math.max(5, bins[i] * (eqH - 24))
    const gx = eqX + 12 + i * step
    const gy = eqY + eqH - 12 - bh
    const grad = ctx.createLinearGradient(gx, gy, gx, eqY + eqH - 12)
    grad.addColorStop(0, pal.accent)
    grad.addColorStop(0.5, pal.primary)
    grad.addColorStop(1, pal.secondary)
    ctx.fillStyle = grad
    rrect(ctx, gx, gy, Math.max(3, step - 3), bh, 2)
    ctx.fill()
  }

  ctx.textAlign = 'center'
  ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
  ctx.font = '800 22px system-ui, sans-serif'
  ctx.fillText(fitTitle(ctx, title, w - 56), w * 0.5, 502)
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.88)`
  ctx.font = '700 10.5px ui-monospace, monospace'
  ctx.fillText(SUBTITLE, w * 0.5, 524)
  drawProgressBar(ctx, 48, 548, w - 96, 5, progress, pal)
}

function drawJewel(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, _h: number): void {
  const { pal, bins, bass, t, progress, art, title } = st
  const cdCx = w * 0.58
  const cdCy = 296
  const cdR = 104 * (1 + bass * 0.025)

  ctx.save()
  ctx.translate(cdCx, cdCy)
  ctx.shadowColor = 'rgba(0, 0, 0, 0.68)'
  ctx.shadowBlur = 22
  ctx.shadowOffsetY = 10
  const metal = ctx.createRadialGradient(0, 0, 18, 0, 0, cdR)
  metal.addColorStop(0, '#cbd5e1')
  metal.addColorStop(0.32, '#94a3b8')
  metal.addColorStop(0.7, '#e2e8f0')
  metal.addColorStop(1, '#64748b')
  ctx.fillStyle = metal
  ctx.beginPath()
  ctx.arc(0, 0, cdR, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  ctx.save()
  ctx.translate(cdCx, cdCy)
  ctx.rotate(t * 1.15)
  const hiEnergy = (bins[18] + bins[22] + bins[25]) / 3
  const wedges: Array<[number, number, string]> = [
    [0.0, 0.45, `rgba(${pal.rgbPrimary}, ${0.34 + hiEnergy * 0.35})`],
    [0.45, 0.85, `rgba(${pal.rgbAccent}, ${0.3 + hiEnergy * 0.3})`],
    [Math.PI, Math.PI + 0.45, `rgba(${pal.rgbSecondary}, ${0.36 + hiEnergy * 0.35})`],
    [Math.PI + 0.45, Math.PI + 0.9, `rgba(${pal.rgbAccent}, ${0.28 + hiEnergy * 0.28})`],
  ]
  for (const [a1, a2, col] of wedges) {
    ctx.beginPath()
    ctx.moveTo(0, 0)
    ctx.arc(0, 0, cdR - 2, a1, a2)
    ctx.closePath()
    ctx.fillStyle = col
    ctx.fill()
  }
  ctx.fillStyle = 'rgba(255, 255, 255, 0.32)'
  ctx.beginPath()
  ctx.arc(0, 0, cdR * 0.32, 0, Math.PI * 2)
  ctx.fill()
  ctx.fillStyle = '#0c0b14'
  ctx.beginPath()
  ctx.arc(0, 0, cdR * 0.14, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  const jx = 40, jy = 94, jw = 224, jh = 204
  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.65)'
  ctx.shadowBlur = 24
  ctx.shadowOffsetY = 12
  rrect(ctx, jx, jy, jw, jh, 8)
  ctx.fillStyle = 'rgba(26, 24, 38, 0.92)'
  ctx.fill()
  ctx.restore()

  ctx.save()
  rrect(ctx, jx, jy, 24, jh, 6)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.08)'
  ctx.fill()
  for (let y = jy + 8; y < jy + jh - 6; y += 6) {
    ctx.fillStyle = 'rgba(255, 255, 255, 0.14)'
    ctx.fillRect(jx + 4, y, 16, 1.5)
  }
  ctx.restore()

  drawCoverTile(ctx, jx + 28, jy + 8, jw - 36, 4, pal, art, st.focus)
  rrect(ctx, jx, jy, jw, jh, 8)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.34)'
  ctx.lineWidth = 1.6
  ctx.stroke()

  const rx = 40, ry = 434, rw = w - 80
  const step = rw / 28
  for (let i = 0; i < 28; i++) {
    const amp = 4 + bins[i] * 26
    ctx.fillStyle = i % 2 === 0 ? pal.primary : pal.accent
    rrect(ctx, rx + i * step, ry - amp / 2, Math.max(2.5, step - 3.5), amp, 2)
    ctx.fill()
  }

  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
  ctx.font = '800 22px system-ui, sans-serif'
  ctx.fillText(fitTitle(ctx, title, w - 56), w * 0.5, 504)
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.88)`
  ctx.font = '700 10.5px ui-monospace, monospace'
  ctx.fillText(`DIGITAL AUDIO  /  ${SUBTITLE}`, w * 0.5, 526)
  drawProgressBar(ctx, 52, 550, w - 104, 4, progress, pal)
}

function drawPolaroid(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, _h: number): void {
  const { pal, bins, bass, t, progress, art, title } = st
  const aura = ctx.createRadialGradient(w * 0.5, 260, 20, w * 0.5, 260, 175 + bass * 24)
  aura.addColorStop(0, `rgba(${pal.rgbPrimary}, ${0.28 + bass * 0.2})`)
  aura.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = aura
  ctx.fillRect(0, 60, w, 400)

  drawVinylDisc(ctx, w * 0.72, 162, 68, t * 1.05, pal, art, { labelRatio: 0.38, grooves: 8 })

  ctx.save()
  ctx.translate(w * 0.46, 268)
  ctx.rotate(-0.11)
  ctx.shadowColor = 'rgba(0, 0, 0, 0.48)'
  ctx.shadowBlur = 18
  rrect(ctx, -116, -142, 232, 286, 6)
  ctx.fillStyle = '#ddd6ca'
  ctx.fill()
  ctx.fillStyle = '#1b1826'
  ctx.fillRect(-102, -128, 204, 204)
  ctx.restore()

  ctx.save()
  ctx.translate(w * 0.5, 278)
  ctx.rotate(0.035)
  ctx.shadowColor = 'rgba(0, 0, 0, 0.65)'
  ctx.shadowBlur = 26
  ctx.shadowOffsetY = 12
  rrect(ctx, -122, -150, 244, 304, 6)
  ctx.fillStyle = '#f6f2ea'
  ctx.fill()
  ctx.restore()

  ctx.save()
  ctx.translate(w * 0.5, 278)
  ctx.rotate(0.035)
  drawCoverTile(ctx, -108, -136, 216, 2, pal, art, st.focus)

  ctx.strokeStyle = pal.secondary
  ctx.lineWidth = 2.2
  ctx.lineJoin = 'round'
  ctx.beginPath()
  for (let i = 0; i < 28; i++) {
    const x = -96 + (i / 27) * 192
    const dir = i % 2 === 0 ? -1 : 1
    const y = 104 + dir * (2 + bins[i] * 14)
    if (i === 0) ctx.moveTo(x, y)
    else ctx.lineTo(x, y)
  }
  ctx.stroke()

  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = '#181520'
  ctx.font = '800 18px system-ui, -apple-system, sans-serif'
  ctx.fillText(fitTitle(ctx, title, 206), 0, 136)
  ctx.restore()

  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.9)`
  ctx.font = '700 10.5px ui-monospace, monospace'
  ctx.fillText(SUBTITLE, w * 0.5, 514)
  drawProgressBar(ctx, 64, 538, w - 128, 5, progress, pal)
}

function drawFloating(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, _h: number): void {
  const { pal, bins, bass, t, progress, pos, art, title } = st
  const cx = w * 0.5
  const cy = 256
  const discR = 112 * (1 + bass * 0.028)

  const glow = ctx.createRadialGradient(cx, cy, discR * 0.6, cx, cy, discR + 58 + bass * 22)
  glow.addColorStop(0, `rgba(${pal.rgbPrimary}, ${0.32 + bass * 0.25})`)
  glow.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = glow
  ctx.beginPath()
  ctx.arc(cx, cy, discR + 68, 0, Math.PI * 2)
  ctx.fill()

  ctx.save()
  ctx.translate(cx, cy)
  ctx.rotate(-t * 0.14)
  ctx.beginPath()
  const pts = 56
  for (let i = 0; i <= pts; i++) {
    const idx = i % pts
    const ang = (idx / pts) * Math.PI * 2
    const bi = idx < 28 ? idx : 55 - idx
    const rr = discR + 18 + bins[bi] * 28
    const px = Math.cos(ang) * rr
    const py = Math.sin(ang) * rr
    if (i === 0) ctx.moveTo(px, py)
    else ctx.lineTo(px, py)
  }
  ctx.closePath()
  ctx.strokeStyle = `rgba(${pal.rgbAccent}, 0.85)`
  ctx.lineWidth = 2.2
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = 12
  ctx.stroke()
  ctx.restore()

  drawVinylDisc(ctx, cx, cy, discR, t * 0.78, pal, art, { labelRatio: 0.46, useArtLabel: true, grooves: 16, focus: st.focus })

  const ringR = discR + 9
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.14)'
  ctx.lineWidth = 2.5
  ctx.beginPath()
  ctx.arc(cx, cy, ringR, 0, Math.PI * 2)
  ctx.stroke()

  const startA = -Math.PI / 2
  const endA = startA + progress * Math.PI * 2
  ctx.strokeStyle = pal.primary
  ctx.lineWidth = 2.8
  ctx.lineCap = 'round'
  ctx.beginPath()
  ctx.arc(cx, cy, ringR, startA, endA)
  ctx.stroke()

  ctx.save()
  ctx.shadowColor = pal.accent
  ctx.shadowBlur = 10
  ctx.fillStyle = pal.accent
  ctx.beginPath()
  ctx.arc(cx + Math.cos(endA) * ringR, cy + Math.sin(endA) * ringR, 4.2, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = 'rgba(255, 255, 255, 0.96)'
  ctx.font = '300 26px system-ui, -apple-system, sans-serif'
  ctx.fillText(fitTitle(ctx, title, w - 52), w * 0.5, 478)
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.78)`
  ctx.font = '600 10px ui-monospace, monospace'
  ctx.fillText(`${SUBTITLE}  /  ${formatTime(pos)}`, w * 0.5, 506)
}

function drawJukebox(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, _h: number): void {
  const { pal, bins, bass, t, progress, art, title } = st
  const cx = w * 0.5
  const archCy = 232
  const archR = 148

  ctx.save()
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = 14 + bass * 18
  ctx.strokeStyle = pal.primary
  ctx.lineWidth = 5
  ctx.beginPath()
  ctx.arc(cx, archCy, archR, Math.PI, 0, false)
  ctx.lineTo(cx + archR, 492)
  ctx.lineTo(cx - archR, 492)
  ctx.closePath()
  ctx.stroke()

  ctx.shadowColor = pal.accent
  ctx.shadowBlur = 8
  ctx.strokeStyle = `rgba(${pal.rgbAccent}, 0.7)`
  ctx.lineWidth = 1.8
  ctx.beginPath()
  ctx.arc(cx, archCy, archR - 10, Math.PI, 0, false)
  ctx.lineTo(cx + archR - 10, 482)
  ctx.lineTo(cx - archR + 10, 482)
  ctx.closePath()
  ctx.stroke()
  ctx.restore()

  for (let i = 0; i < 28; i++) {
    const ang = Math.PI + (i / 27) * Math.PI
    const tiers = Math.max(1, Math.round(bins[i] * 6))
    for (let k = 0; k < 6; k++) {
      const rr = 96 + k * 7
      ctx.fillStyle = k < tiers
        ? (k >= 4 ? pal.accent : k >= 2 ? pal.primary : pal.secondary)
        : 'rgba(255, 255, 255, 0.08)'
      ctx.beginPath()
      ctx.arc(cx + Math.cos(ang) * rr, archCy + Math.sin(ang) * rr, 2.3, 0, Math.PI * 2)
      ctx.fill()
    }
  }

  drawVinylDisc(ctx, cx, archCy + 14, 82, t * 1.1, pal, art, { labelRatio: 0.4, useArtLabel: true, grooves: 10, focus: st.focus })

  rrect(ctx, cx - 122, 360, 244, 96, 12)
  ctx.fillStyle = 'rgba(13, 10, 22, 0.9)'
  ctx.fill()
  ctx.strokeStyle = `rgba(${pal.rgbAccent}, 0.55)`
  ctx.lineWidth = 1.5
  ctx.stroke()

  for (const [rx, ry] of [[cx - 112, 370], [cx + 112, 370], [cx - 112, 446], [cx + 112, 446]]) {
    ctx.fillStyle = '#cbd5e1'
    ctx.beginPath()
    ctx.arc(rx, ry, 2.5, 0, Math.PI * 2)
    ctx.fill()
  }

  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = pal.accent
  ctx.font = '800 10px ui-monospace, monospace'
  ctx.fillText(`NOW SPINNING  /  ${SUBTITLE}`, cx, 386)
  ctx.fillStyle = '#ffffff'
  ctx.font = '900 22px system-ui, sans-serif'
  ctx.fillText(fitTitle(ctx, title.toUpperCase(), 218), cx, 416)
  drawProgressBar(ctx, cx - 96, 434, 192, 5, progress, pal)

  ctx.fillStyle = 'rgba(255, 255, 255, 0.48)'
  ctx.font = '700 10px ui-monospace, monospace'
  ctx.fillText('STEREO HI-FI  01', cx, 524)
}

function drawMagazine(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, h: number): void {
  const { pal, bins, bass, t, progress, art, title } = st
  const mx = 22, my = 24, mw = w - 44, mh = h - 48
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.24)'
  ctx.lineWidth = 1.2
  ctx.strokeRect(mx, my, mw, mh)

  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.92)`
  ctx.font = '700 10px ui-monospace, monospace'
  ctx.textBaseline = 'alphabetic'
  ctx.textAlign = 'left'
  ctx.fillText('SIDE A  /  VOL. 01', mx + 12, my + 22)
  ctx.textAlign = 'right'
  ctx.fillText(SUBTITLE, mx + mw - 12, my + 22)

  ctx.strokeStyle = 'rgba(255, 255, 255, 0.2)'
  ctx.beginPath()
  ctx.moveTo(mx, my + 34)
  ctx.lineTo(mx + mw, my + 34)
  ctx.stroke()

  ctx.save()
  ctx.beginPath()
  ctx.rect(mx, my + 34, mw, 266)
  ctx.clip()
  drawVinylDisc(ctx, mx + mw - 14, my + 166, 98 * (1 + bass * 0.02), t * 0.9, pal, art, { labelRatio: 0.34 })
  ctx.restore()

  drawCoverTile(ctx, mx + 14, my + 48, 210, 0, pal, art, st.focus)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.32)'
  ctx.lineWidth = 1.2
  ctx.strokeRect(mx + 14, my + 48, 210, 210)

  const splitY = my + 274
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.2)'
  ctx.beginPath()
  ctx.moveTo(mx, splitY)
  ctx.lineTo(mx + mw, splitY)
  ctx.stroke()

  const words = (title.trim() || 'SINGCOMFY COVER').toUpperCase().split(/\s+/)
  const line1 = words[0] ?? 'SINGCOMFY'
  const line2 = words.length > 1 ? words.slice(1).join(' ') : 'COVER'
  ctx.textAlign = 'left'
  ctx.fillStyle = '#ffffff'
  ctx.font = '900 40px system-ui, -apple-system, sans-serif'
  ctx.fillText(fitTitle(ctx, line1, mw - 36), mx + 14, splitY + 48)
  ctx.fillStyle = pal.primary
  ctx.fillText(fitTitle(ctx, line2, mw - 56), mx + 14, splitY + 92)

  ctx.fillStyle = pal.accent
  ctx.beginPath()
  ctx.arc(mx + mw - 24, splitY + 82, 6 + bass * 4, 0, Math.PI * 2)
  ctx.fill()

  const eqTop = splitY + 124
  const eqH = 110
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.2)'
  ctx.beginPath()
  ctx.moveTo(mx, eqTop)
  ctx.lineTo(mx + mw, eqTop)
  ctx.stroke()

  const barW = (mw - 28) / 28
  for (let i = 0; i < 28; i++) {
    const bh = Math.max(4, bins[i] * (eqH - 28))
    ctx.fillStyle = i % 4 === 0 ? pal.accent : i % 2 === 0 ? pal.primary : 'rgba(255, 255, 255, 0.72)'
    ctx.fillRect(mx + 14 + i * barW, eqTop + eqH - 14 - bh, Math.max(2, barW - 2.5), bh)
  }

  drawProgressBar(ctx, mx + 14, my + mh - 28, mw - 28, 4, progress, pal)
}

function drawGlass(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, h: number): void {
  const { pal, bins, bass, t, progress, dur, pos, art, title } = st
  const bloom = ctx.createRadialGradient(w * 0.5, h * 0.45, 24, w * 0.5, h * 0.48, 190 + bass * 30)
  bloom.addColorStop(0, `rgba(${pal.rgbPrimary}, ${0.34 + bass * 0.22})`)
  bloom.addColorStop(0.6, `rgba(${pal.rgbSecondary}, 0.18)`)
  bloom.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = bloom
  ctx.fillRect(0, 0, w, h)

  const gx = 28, gy = 74, gw = w - 56, gh = 492
  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.52)'
  ctx.shadowBlur = 30
  ctx.shadowOffsetY = 14
  rrect(ctx, gx, gy, gw, gh, 26)
  ctx.fillStyle = 'rgba(20, 18, 30, 0.68)'
  ctx.fill()
  ctx.restore()

  rrect(ctx, gx, gy, gw, gh, 26)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
  ctx.lineWidth = 1.3
  ctx.stroke()

  drawVinylDisc(ctx, gx + gw - 74, gy + 124, 72, t * 0.95, pal, art, { labelRatio: 0.34, grooves: 8 })

  const artSize = 186
  const artX = gx + 24
  const artY = gy + 30
  drawCoverTile(ctx, artX, artY, artSize, 18, pal, art, st.focus)
  rrect(ctx, artX, artY, artSize, artSize, 18)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.24)'
  ctx.lineWidth = 1.2
  ctx.stroke()

  ctx.textAlign = 'left'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = '#ffffff'
  ctx.font = '800 21px system-ui, -apple-system, sans-serif'
  ctx.fillText(fitTitle(ctx, title, gw - 48), gx + 24, gy + 252)
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.88)`
  ctx.font = '600 11px ui-monospace, monospace'
  ctx.fillText(SUBTITLE, gx + 24, gy + 272)

  const eqX = gx + 24, eqY = gy + 294, eqW = gw - 48, eqH = 54
  rrect(ctx, eqX, eqY, eqW, eqH, 12)
  ctx.fillStyle = 'rgba(255, 255, 255, 0.05)'
  ctx.fill()
  const step = (eqW - 18) / 28
  for (let i = 0; i < 28; i++) {
    const bh = Math.max(4, bins[i] * (eqH - 16))
    ctx.fillStyle = i % 2 === 0 ? pal.primary : pal.accent
    rrect(ctx, eqX + 9 + i * step, eqY + (eqH - bh) / 2, Math.max(2.5, step - 3), bh, 99)
    ctx.fill()
  }

  const scX = gx + 24, scY = gy + 378, scW = gw - 48
  drawProgressBar(ctx, scX, scY, scW, 5, progress, pal)
  ctx.fillStyle = '#ffffff'
  ctx.beginPath()
  ctx.arc(scX + scW * progress, scY + 2.5, 5.5, 0, Math.PI * 2)
  ctx.fill()

  ctx.fillStyle = 'rgba(255, 255, 255, 0.6)'
  ctx.font = '600 10.5px ui-monospace, monospace'
  ctx.fillText(formatTime(pos), scX, scY + 22)
  ctx.textAlign = 'right'
  ctx.fillText(formatTime(dur), scX + scW, scY + 22)

  const trY = gy + 440
  const midX = gx + gw / 2
  ctx.save()
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = 12 + bass * 10
  ctx.fillStyle = pal.primary
  ctx.beginPath()
  ctx.arc(midX, trY, 22, 0, Math.PI * 2)
  ctx.fill()
  ctx.restore()

  ctx.fillStyle = '#0b0a12'
  rrect(ctx, midX - 6, trY - 8, 4.2, 16, 2)
  ctx.fill()
  rrect(ctx, midX + 2, trY - 8, 4.2, 16, 2)
  ctx.fill()

  ctx.fillStyle = 'rgba(255, 255, 255, 0.78)'
  ctx.beginPath()
  ctx.moveTo(midX - 58, trY)
  ctx.lineTo(midX - 46, trY - 8)
  ctx.lineTo(midX - 46, trY + 8)
  ctx.closePath()
  ctx.fill()
  ctx.fillRect(midX - 61, trY - 8, 2.6, 16)

  ctx.beginPath()
  ctx.moveTo(midX + 58, trY)
  ctx.lineTo(midX + 46, trY - 8)
  ctx.lineTo(midX + 46, trY + 8)
  ctx.closePath()
  ctx.fill()
  ctx.fillRect(midX + 58.4, trY - 8, 2.6, 16)
}

function drawReel(ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, _h: number): void {
  const { pal, bins, bass, t, progress, title } = st
  const dx = 22, dy = 48, dw = w - 44, dh = 524
  ctx.save()
  ctx.shadowColor = 'rgba(0, 0, 0, 0.75)'
  ctx.shadowBlur = 24
  rrect(ctx, dx, dy, dw, dh, 18)
  const plateG = ctx.createLinearGradient(dx, dy, dx, dy + dh)
  plateG.addColorStop(0, '#22202d')
  plateG.addColorStop(0.55, '#15131d')
  plateG.addColorStop(1, '#100e17')
  ctx.fillStyle = plateG
  ctx.fill()
  ctx.restore()

  rrect(ctx, dx, dy, dw, dh, 18)
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
  ctx.lineWidth = 1.4
  ctx.stroke()

  const reelY = dy + 104
  const leftRx = w * 0.305
  const rightRx = w * 0.695
  const reelR = 66

  ctx.strokeStyle = '#332b3d'
  ctx.lineWidth = 3
  ctx.beginPath()
  ctx.moveTo(leftRx - 44, reelY + 34)
  ctx.lineTo(dx + 34, dy + 224)
  ctx.lineTo(w * 0.5, dy + 242)
  ctx.lineTo(dx + dw - 34, dy + 224)
  ctx.lineTo(rightRx + 44, reelY + 34)
  ctx.stroke()

  for (const [rx, spd] of [[leftRx, 1.12], [rightRx, 0.96]] as const) {
    ctx.save()
    ctx.translate(rx, reelY)
    ctx.fillStyle = '#18131f'
    ctx.beginPath()
    ctx.arc(0, 0, reelR - 6, 0, Math.PI * 2)
    ctx.fill()
    ctx.rotate(t * spd)
    ctx.fillStyle = '#cbd5e1'
    ctx.beginPath()
    ctx.arc(0, 0, reelR, 0, Math.PI * 2)
    ctx.fill()
    ctx.fillStyle = '#181421'
    for (let k = 0; k < 3; k++) {
      const a = (k / 3) * Math.PI * 2
      ctx.beginPath()
      ctx.arc(0, 0, reelR * 0.84, a + 0.28, a + 1.82)
      ctx.arc(0, 0, reelR * 0.34, a + 1.82, a + 0.28, true)
      ctx.closePath()
      ctx.fill()
    }
    ctx.fillStyle = '#1e1b29'
    ctx.beginPath()
    ctx.arc(0, 0, 17, 0, Math.PI * 2)
    ctx.fill()
    ctx.strokeStyle = pal.primary
    ctx.lineWidth = 2.4
    ctx.stroke()
    ctx.fillStyle = '#f8fafc'
    ctx.beginPath()
    ctx.arc(0, 0, 5, 0, Math.PI * 2)
    ctx.fill()
    ctx.restore()
  }

  for (const [tx, ty] of [[dx + 34, dy + 224], [dx + dw - 34, dy + 224]]) {
    ctx.fillStyle = '#94a3b8'
    ctx.beginPath()
    ctx.arc(tx, ty, 9, 0, Math.PI * 2)
    ctx.fill()
    ctx.fillStyle = '#14121c'
    ctx.beginPath()
    ctx.arc(tx, ty, 3, 0, Math.PI * 2)
    ctx.fill()
  }
  rrect(ctx, w * 0.5 - 48, dy + 218, 96, 36, 8)
  ctx.fillStyle = '#262336'
  ctx.fill()
  ctx.strokeStyle = 'rgba(255, 255, 255, 0.2)'
  ctx.stroke()
  ctx.textAlign = 'center'
  ctx.textBaseline = 'alphabetic'
  ctx.fillStyle = 'rgba(255, 255, 255, 0.65)'
  ctx.font = '700 9px ui-monospace, monospace'
  ctx.fillText('MASTER HEAD', w * 0.5, dy + 239)

  const vuY = dy + 276
  const vuW = (dw - 46) / 2
  const vuH = 74
  const leftLvl = (bins[1] + bins[4] + bins[7]) / 3
  const rightLvl = (bins[2] + bins[6] + bins[11]) / 3
  for (const [vx, lvl, chLbl] of [[dx + 18, leftLvl, 'VU L'], [dx + 28 + vuW, rightLvl, 'VU R']] as const) {
    rrect(ctx, vx, vuY, vuW, vuH, 8)
    ctx.fillStyle = `rgba(${pal.rgbAccent}, ${0.12 + bass * 0.14})`
    ctx.fill()
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
    ctx.lineWidth = 1.2
    ctx.stroke()

    const mCx = vx + vuW / 2
    const mCy = vuY + vuH + 6
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.45)'
    ctx.lineWidth = 1.5
    ctx.beginPath()
    ctx.arc(mCx, mCy, 52, Math.PI * 1.24, Math.PI * 1.76)
    ctx.stroke()
    ctx.strokeStyle = pal.primary
    ctx.beginPath()
    ctx.arc(mCx, mCy, 52, Math.PI * 1.62, Math.PI * 1.76)
    ctx.stroke()

    const nAng = Math.PI * (1.26 + Math.min(1, lvl * 1.25) * 0.48)
    ctx.strokeStyle = pal.accent
    ctx.lineWidth = 2
    ctx.beginPath()
    ctx.moveTo(mCx, mCy - 6)
    ctx.lineTo(mCx + Math.cos(nAng) * 56, mCy + Math.sin(nAng) * 56)
    ctx.stroke()

    ctx.fillStyle = 'rgba(255, 255, 255, 0.65)'
    ctx.font = '700 9px ui-monospace, monospace'
    ctx.textAlign = 'left'
    ctx.fillText(chLbl, vx + 8, vuY + 14)
  }

  const anX = dx + 18, anY = dy + 366, anW = dw - 36, anH = 44
  rrect(ctx, anX, anY, anW, anH, 8)
  ctx.fillStyle = 'rgba(7, 6, 11, 0.88)'
  ctx.fill()
  const step = (anW - 14) / 28
  for (let i = 0; i < 28; i++) {
    const bh = Math.max(3, bins[i] * (anH - 12))
    ctx.fillStyle = i > 20 ? pal.primary : pal.accent
    ctx.fillRect(anX + 7 + i * step, anY + anH - 6 - bh, Math.max(2, step - 2.5), bh)
  }

  ctx.textAlign = 'center'
  ctx.fillStyle = '#ffffff'
  ctx.font = '800 21px system-ui, sans-serif'
  ctx.fillText(fitTitle(ctx, title, dw - 48), w * 0.5, dy + 448)
  ctx.fillStyle = `rgba(${pal.rgbAccent}, 0.88)`
  ctx.font = '700 10px ui-monospace, monospace'
  ctx.fillText(`15 IPS MASTER  /  ${SUBTITLE}`, w * 0.5, dy + 468)
  drawProgressBar(ctx, dx + 26, dy + 490, dw - 52, 5, progress, pal)
}

const VINYL_RENDERERS: Record<VinylStyle, (ctx: CanvasRenderingContext2D, st: DrawCtx, w: number, h: number) => void> = {
  classic: drawClassic,
  turntable: drawTurntable,
  cassette: drawCassette,
  jewel: drawJewel,
  polaroid: drawPolaroid,
  floating: drawFloating,
  jukebox: drawJukebox,
  magazine: drawMagazine,
  glass: drawGlass,
  reel: drawReel,
}

const DIM_ALPHA: Record<VinylStyle, number> = {
  classic: 0.58,
  turntable: 0.72,
  cassette: 0.64,
  jewel: 0.62,
  polaroid: 0.56,
  floating: 0.78,
  jukebox: 0.76,
  magazine: 0.80,
  glass: 0.44,
  reel: 0.78,
}

export function drawVinylCardStyle(
  ctx: CanvasRenderingContext2D,
  style: VinylStyle,
  state: VinylRenderState,
  w: number,
  h: number,
): void {
  const pal = getPalette(state.visualizerPalette ?? 'neon')
  const bins = normalizeBins(state.visualizerBins)
  const bass = state.bassEnergy ?? (bins[0] + bins[1] + bins[2]) / 3
  const art = isMediaReady(state.backdropMedia) ? state.backdropMedia : null
  const dur = Math.max(0, state.durationSec ?? 0)
  const rawPos = Math.max(0, state.progressSec ?? state.timeSec)
  const pos = dur > 0 ? Math.min(dur, rawPos) : rawPos
  const progress = dur > 0 ? Math.min(1, pos / dur) : (Math.sin(state.timeSec * 0.25) * 0.5 + 0.5)

  drawBackdropFull(ctx, w, h, pal, art, DIM_ALPHA[style] ?? 0.64, state.backdropFocus)

  // Fit virtual 360x640 artboard cleanly inside any aspect ratio (9:16, 4:5, 1:1, 16:9)
  // while the ambient cover backdrop fills edge-to-edge with zero letterboxing.
  const vw = 360
  const vh = 640
  const scale = Math.min(w / vw, h / vh) * (w > h * 1.15 ? 0.96 : 1)
  const ox = (w - vw * scale) * 0.5
  const oy = (h - vh * scale) * 0.5

  ctx.save()
  ctx.translate(ox, oy)
  ctx.scale(scale, scale)
  const renderer = VINYL_RENDERERS[style] ?? VINYL_RENDERERS.classic
  renderer(ctx, {
    pal,
    bins,
    bass,
    t: state.timeSec,
    progress,
    dur: dur > 0 ? dur : 180,
    pos: dur > 0 ? pos : progress * 180,
    title: state.songTitle.trim() || 'SingComfy Cover',
    art,
    focus: state.backdropFocus,
  }, vw, vh)
  ctx.restore()
}
