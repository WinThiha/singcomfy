import type { VisualizerPalette } from '@shared/types'

export type VisualizerStyle =
  | 'off'
  | 'bars'
  | 'mirror'
  | 'circle'
  | 'wave'
  | 'orb'
  | 'dots'
  | 'dna'
  | 'peaks'
  | 'ring'
  | 'fireflies'
  | 'blocks'
  | 'horizon'

export interface PaletteSpec {
  id: VisualizerPalette
  label: string
  primary: string
  secondary: string
  accent: string
  low: string
  rgbPrimary: string
  rgbSecondary: string
  rgbAccent: string
  swatch: string
}

export const VISUALIZER_PALETTES: PaletteSpec[] = [
  {
    id: 'neon',
    label: 'Neon',
    primary: '#ff3d8b',
    secondary: '#8b5cf6',
    accent: '#ffd23f',
    low: '#ff77b3',
    rgbPrimary: '255, 61, 139',
    rgbSecondary: '139, 92, 246',
    rgbAccent: '255, 210, 63',
    swatch: 'linear-gradient(135deg, #ffd23f 0%, #ff3d8b 50%, #8b5cf6 100%)',
  },
  {
    id: 'cyan',
    label: 'Cyan',
    primary: '#22d3ee',
    secondary: '#3b82f6',
    accent: '#a5f3fc',
    low: '#38bdf8',
    rgbPrimary: '34, 211, 238',
    rgbSecondary: '59, 130, 246',
    rgbAccent: '165, 243, 252',
    swatch: 'linear-gradient(135deg, #a5f3fc 0%, #22d3ee 50%, #3b82f6 100%)',
  },
  {
    id: 'gold',
    label: 'Gold',
    primary: '#f59e0b',
    secondary: '#b45309',
    accent: '#fef08a',
    low: '#fbbf24',
    rgbPrimary: '245, 158, 11',
    rgbSecondary: '180, 83, 9',
    rgbAccent: '254, 240, 138',
    swatch: 'linear-gradient(135deg, #fef08a 0%, #f59e0b 55%, #b45309 100%)',
  },
  {
    id: 'sunset',
    label: 'Sunset',
    primary: '#fb7185',
    secondary: '#f97316',
    accent: '#fde047',
    low: '#f43f5e',
    rgbPrimary: '251, 113, 133',
    rgbSecondary: '249, 115, 22',
    rgbAccent: '253, 224, 71',
    swatch: 'linear-gradient(135deg, #fde047 0%, #f97316 50%, #fb7185 100%)',
  },
  {
    id: 'mono',
    label: 'Mono',
    primary: '#f8fafc',
    secondary: '#94a3b8',
    accent: '#e2e8f0',
    low: '#cbd5e1',
    rgbPrimary: '248, 250, 252',
    rgbSecondary: '148, 163, 184',
    rgbAccent: '226, 232, 240',
    swatch: 'linear-gradient(135deg, #ffffff 0%, #cbd5e1 55%, #64748b 100%)',
  },
]

export function getPalette(id: VisualizerPalette): PaletteSpec {
  return VISUALIZER_PALETTES.find((p) => p.id === id) ?? VISUALIZER_PALETTES[0]
}

export const VISUALIZER_OPTIONS: Array<{ id: VisualizerStyle; label: string; short: string }> = [
  { id: 'bars', label: 'Neon Bars', short: 'Bars' },
  { id: 'mirror', label: 'Mirror Spectrum', short: 'Mirror' },
  { id: 'circle', label: 'Radial Halo', short: 'Halo' },
  { id: 'wave', label: 'Ribbon Wave', short: 'Wave' },
  { id: 'orb', label: 'Pulse Orb', short: 'Orb' },
  { id: 'dots', label: 'LED Matrix', short: 'Matrix' },
  { id: 'dna', label: 'Dual Helix', short: 'Helix' },
  { id: 'peaks', label: 'Mountain Peaks', short: 'Peaks' },
  { id: 'ring', label: 'Neon Ring', short: 'Ring' },
  { id: 'fireflies', label: 'Starfield Pulse', short: 'Stars' },
  { id: 'blocks', label: 'Retro Equalizer', short: 'EQ' },
  { id: 'horizon', label: 'Synthwave Horizon', short: 'Horizon' },
  { id: 'off', label: 'Off (None)', short: 'Off' },
]

function roundedRect(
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

function averageEnergy(bins: Float32Array): number {
  if (bins.length === 0) return 0
  let sum = 0
  for (let i = 0; i < bins.length; i++) sum += bins[i]
  return sum / bins.length
}

function bassEnergy(bins: Float32Array): number {
  const n = Math.min(5, bins.length)
  if (n === 0) return 0
  let sum = 0
  for (let i = 0; i < n; i++) sum += bins[i]
  return sum / n
}

// Reusable offscreen canvas for transparent HORIZON sun scanline cutouts (never paints opaque #0C0A12 over backdrops).
let horizonCanvas: HTMLCanvasElement | null = null
let horizonCtx: CanvasRenderingContext2D | null = null

export interface DrawVisualizerOptions {
  palette?: VisualizerPalette
  peaks?: Float32Array
  bass?: number
  /** Vertical center ratio (defaults to 0.48). */
  centerYRatio?: number
}

export function drawVisualizer(
  ctx: CanvasRenderingContext2D,
  style: VisualizerStyle,
  bins: Float32Array,
  w: number,
  h: number,
  timeSec: number,
  options: DrawVisualizerOptions = {},
): void {
  if (style === 'off' || bins.length === 0) return

  const pal = getPalette(options.palette ?? 'neon')
  const peaks = options.peaks
  const cx = w / 2
  const cy = h * (options.centerYRatio ?? 0.48)
  const count = bins.length
  const energy = averageEnergy(bins)
  const bass = options.bass ?? bassEnergy(bins)
  const minSide = Math.min(w, h)
  const s = minSide / 1080
  const pulse = 1 + bass * 0.08

  ctx.save()

  switch (style) {
    case 'bars': {
      const boxW = Math.min(w * 0.84, minSide * 0.96)
      const boxH = Math.min(h * 0.34, 420 * s)
      const x = (w - boxW) / 2
      const gap = Math.max(4, 10 * s)
      const barW = Math.max(5, (boxW - gap * (count - 1)) / count)
      const grad = ctx.createLinearGradient(x, cy - boxH / 2, x + boxW, cy + boxH / 2)
      grad.addColorStop(0, pal.primary)
      grad.addColorStop(0.5, pal.low)
      grad.addColorStop(1, pal.secondary)

      // Soft aura glow behind active bars
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (14 + bass * 18) * s
      ctx.fillStyle = grad
      for (let i = 0; i < count; i++) {
        const amp = Math.max(0.05, Math.min(1, bins[i]))
        const barH = Math.max(12 * s, amp * boxH)
        roundedRect(ctx, x + i * (barW + gap), cy - barH / 2, barW, barH, barW / 2)
        ctx.fill()
      }
      ctx.restore()

      // Peak-hold caps
      if (peaks) {
        ctx.fillStyle = pal.accent
        for (let i = 0; i < Math.min(count, peaks.length); i++) {
          const p = Math.max(0.06, Math.min(1, peaks[i]))
          const ph = p * boxH
          const bx = x + i * (barW + gap)
          const capH = Math.max(3, 5 * s)
          roundedRect(ctx, bx, cy - ph / 2 - capH - 3 * s, barW, capH, capH / 2)
          ctx.fill()
          roundedRect(ctx, bx, cy + ph / 2 + 3 * s, barW, capH, capH / 2)
          ctx.fill()
        }
      }
      break
    }

    case 'mirror': {
      const boxW = Math.min(w * 0.86, minSide * 0.98)
      const x = (w - boxW) / 2
      const halfH = Math.min(h * 0.19, 230 * s)
      const gap = Math.max(4, 8 * s)
      const barW = Math.max(5, (boxW - gap * (count - 1)) / count)
      const topGrad = ctx.createLinearGradient(0, cy - halfH, 0, cy)
      topGrad.addColorStop(0, pal.accent)
      topGrad.addColorStop(0.5, pal.primary)
      topGrad.addColorStop(1, pal.secondary)
      const botGrad = ctx.createLinearGradient(0, cy, 0, cy + halfH)
      botGrad.addColorStop(0, `rgba(${pal.rgbSecondary}, 0.72)`)
      botGrad.addColorStop(1, `rgba(${pal.rgbPrimary}, 0.08)`)

      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (12 + bass * 14) * s
      for (let i = 0; i < count; i++) {
        const amp = Math.max(0.05, Math.min(1, bins[i]))
        const bh = Math.max(10 * s, amp * halfH)
        const bx = x + i * (barW + gap)
        ctx.fillStyle = topGrad
        roundedRect(ctx, bx, cy - bh - 3 * s, barW, bh, 5 * s)
        ctx.fill()
        ctx.fillStyle = botGrad
        roundedRect(ctx, bx, cy + 3 * s, barW, bh * 0.72, 5 * s)
        ctx.fill()
      }
      ctx.restore()

      if (peaks) {
        ctx.fillStyle = pal.accent
        for (let i = 0; i < Math.min(count, peaks.length); i++) {
          const bh = Math.max(10 * s, Math.min(1, peaks[i]) * halfH)
          const bx = x + i * (barW + gap)
          ctx.fillRect(bx, cy - bh - 9 * s, barW, Math.max(3, 4 * s))
        }
      }

      ctx.fillStyle = 'rgba(255, 255, 255, 0.4)'
      ctx.fillRect(x, cy - 1.5 * s, boxW, Math.max(2, 3 * s))
      break
    }

    case 'circle': {
      const baseR = 175 * s * pulse
      const maxLen = 195 * s
      const spokes = count * 2
      ctx.translate(cx, cy)
      ctx.rotate(timeSec * 0.14)

      // Subtle inner halo ring
      const halo = ctx.createRadialGradient(0, 0, baseR * 0.4, 0, 0, baseR * 1.4)
      halo.addColorStop(0, `rgba(${pal.rgbPrimary}, ${0.14 + bass * 0.2})`)
      halo.addColorStop(1, `rgba(${pal.rgbSecondary}, 0)`)
      ctx.fillStyle = halo
      ctx.beginPath()
      ctx.arc(0, 0, baseR * 1.4, 0, Math.PI * 2)
      ctx.fill()

      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (10 + bass * 14) * s
      for (let i = 0; i < spokes; i++) {
        const angle = (i / spokes) * Math.PI * 2
        const binIdx = i < count ? i : spokes - 1 - i
        const amp = Math.max(0.06, Math.min(1, bins[binIdx]))
        const len = 18 * s + amp * maxLen
        const x1 = Math.cos(angle) * baseR
        const y1 = Math.sin(angle) * baseR
        const x2 = Math.cos(angle) * (baseR + len)
        const y2 = Math.sin(angle) * (baseR + len)
        ctx.strokeStyle = i % 2 === 0 ? pal.primary : pal.secondary
        ctx.lineWidth = Math.max(4, 10 * s)
        ctx.lineCap = 'round'
        ctx.beginPath()
        ctx.moveTo(x1, y1)
        ctx.lineTo(x2, y2)
        ctx.stroke()
      }
      ctx.restore()

      ctx.beginPath()
      ctx.arc(0, 0, baseR - 14 * s, 0, Math.PI * 2)
      ctx.strokeStyle = `rgba(${pal.rgbAccent}, 0.35)`
      ctx.lineWidth = Math.max(2, 3 * s)
      ctx.stroke()
      break
    }

    case 'wave': {
      const layers = [
        { color: `rgba(${pal.rgbSecondary}, 0.55)`, scale: 1.15, phase: 0, width: 7 * s },
        { color: `rgba(${pal.rgbPrimary}, 0.9)`, scale: 1.0, phase: 1.1, width: 8 * s },
        { color: `rgba(${pal.rgbAccent}, 0.78)`, scale: 0.72, phase: 2.3, width: 5 * s },
      ]
      const padX = w * 0.065
      const span = w - padX * 2
      const maxAmp = Math.min(h * 0.16, 200 * s) * pulse
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (12 + bass * 16) * s
      for (const layer of layers) {
        ctx.beginPath()
        ctx.strokeStyle = layer.color
        ctx.lineWidth = Math.max(2.5, layer.width)
        ctx.lineCap = 'round'
        ctx.lineJoin = 'round'
        for (let i = 0; i <= 84; i++) {
          const t = i / 84
          const x = padX + t * span
          const bIdx = Math.min(count - 1, Math.floor(t * count))
          const amp = (0.08 + bins[bIdx] * 0.92) * maxAmp * layer.scale
          const env = Math.sin(t * Math.PI)
          const y = cy + Math.sin(t * Math.PI * 5 + timeSec * 4.2 + layer.phase) * amp * env
          if (i === 0) ctx.moveTo(x, y)
          else ctx.lineTo(x, y)
        }
        ctx.stroke()
      }
      ctx.restore()
      break
    }

    case 'orb': {
      const r = (135 + energy * 125 + bass * 55) * s
      for (let ring = 3; ring >= 1; ring--) {
        const rr = r + ring * 52 * s + Math.sin(timeSec * 2.4 + ring) * 12 * s
        ctx.beginPath()
        ctx.arc(cx, cy, rr, 0, Math.PI * 2)
        ctx.strokeStyle = `rgba(${pal.rgbPrimary}, ${0.34 / ring})`
        ctx.lineWidth = Math.max(2, 4 * s)
        ctx.stroke()
      }
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (26 + bass * 24) * s
      const grad = ctx.createRadialGradient(cx - 28 * s, cy - 28 * s, 10 * s, cx, cy, r)
      grad.addColorStop(0, pal.accent)
      grad.addColorStop(0.45, pal.primary)
      grad.addColorStop(0.85, pal.secondary)
      grad.addColorStop(1, `rgba(${pal.rgbSecondary}, 0)`)
      ctx.fillStyle = grad
      ctx.beginPath()
      ctx.arc(cx, cy, r, 0, Math.PI * 2)
      ctx.fill()
      ctx.restore()
      break
    }

    case 'dots': {
      const cols = 18
      const rows = 14
      const boxW = Math.min(w * 0.84, minSide * 0.96)
      const boxH = Math.min(h * 0.34, 420 * s)
      const startX = (w - boxW) / 2
      const startY = cy - boxH / 2
      const cellW = boxW / cols
      const cellH = boxH / rows
      const dotR = Math.min(cellW, cellH) * 0.34
      for (let c = 0; c < cols; c++) {
        const bIdx = Math.min(count - 1, Math.floor((c / cols) * count))
        const lit = Math.max(1, Math.round(bins[bIdx] * rows))
        const peakRow = peaks
          ? Math.min(rows - 1, Math.max(lit - 1, Math.round(peaks[Math.min(peaks.length - 1, bIdx)] * rows) - 1))
          : -1
        for (let r = 0; r < rows; r++) {
          const fromBottom = rows - 1 - r
          const active = fromBottom < lit
          const isPeak = fromBottom === peakRow && peakRow >= lit
          const ratio = fromBottom / rows
          ctx.beginPath()
          ctx.arc(startX + (c + 0.5) * cellW, startY + (r + 0.5) * cellH, dotR, 0, Math.PI * 2)
          if (isPeak) {
            ctx.fillStyle = pal.accent
          } else if (active) {
            ctx.fillStyle = ratio > 0.72 ? pal.accent : ratio > 0.38 ? pal.primary : pal.secondary
          } else {
            ctx.fillStyle = 'rgba(255, 255, 255, 0.08)'
          }
          ctx.fill()
        }
      }
      break
    }

    case 'dna': {
      const steps = 30
      const spanH = Math.min(h * 0.44, 580 * s)
      const startY = cy - spanH / 2
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (10 + bass * 10) * s
      for (let i = 0; i < steps; i++) {
        const t = i / (steps - 1)
        const y = startY + t * spanH
        const bIdx = Math.min(count - 1, Math.floor(t * count))
        const widthAmp = (120 + bins[bIdx] * 175) * s * pulse
        const phase = t * Math.PI * 3.5 + timeSec * 2.8
        const x1 = cx + Math.sin(phase) * widthAmp
        const x2 = cx - Math.sin(phase) * widthAmp

        ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
        ctx.lineWidth = Math.max(1.5, 3 * s)
        ctx.beginPath()
        ctx.moveTo(x1, y)
        ctx.lineTo(x2, y)
        ctx.stroke()

        const dotR = (9 + bins[bIdx] * 8) * s
        ctx.fillStyle = pal.primary
        ctx.beginPath()
        ctx.arc(x1, y, dotR, 0, Math.PI * 2)
        ctx.fill()

        ctx.fillStyle = pal.secondary
        ctx.beginPath()
        ctx.arc(x2, y, dotR, 0, Math.PI * 2)
        ctx.fill()
      }
      ctx.restore()
      break
    }

    case 'peaks': {
      const baseY = cy + Math.min(h * 0.16, 190 * s)
      const padX = w * 0.06
      const maxH = Math.min(h * 0.28, 360 * s)
      const layers = [
        { shift: 0, color: `rgba(${pal.rgbSecondary}, 0.34)`, stroke: pal.secondary, mult: maxH },
        { shift: 4, color: `rgba(${pal.rgbPrimary}, 0.42)`, stroke: pal.primary, mult: maxH * 0.8 },
        { shift: 8, color: `rgba(${pal.rgbAccent}, 0.25)`, stroke: pal.accent, mult: maxH * 0.58 },
      ]
      for (const layer of layers) {
        ctx.beginPath()
        ctx.moveTo(padX, baseY)
        for (let i = 0; i < count; i++) {
          const t = i / (count - 1)
          const x = padX + t * (w - padX * 2)
          const env = Math.sin(t * Math.PI)
          const amp = bins[(i + layer.shift) % count] * layer.mult * (0.35 + env * 0.65)
          ctx.lineTo(x, baseY - 14 * s - amp)
        }
        ctx.lineTo(w - padX, baseY)
        ctx.closePath()
        ctx.fillStyle = layer.color
        ctx.fill()
        ctx.strokeStyle = layer.stroke
        ctx.lineWidth = Math.max(2, 3.5 * s)
        ctx.stroke()
      }
      break
    }

    case 'ring': {
      const points = 72
      const baseR = 205 * s * pulse
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (14 + bass * 16) * s
      const drawLoop = (scale: number, stroke: string, width: number, phaseOffset: number): void => {
        ctx.beginPath()
        for (let i = 0; i <= points; i++) {
          const t = i / points
          const angle = t * Math.PI * 2 + timeSec * 0.45 + phaseOffset
          const bIdx = Math.floor(Math.abs(Math.sin(t * Math.PI * 2)) * (count - 1))
          const r = baseR + bins[bIdx] * 145 * s * scale
          const x = cx + Math.cos(angle) * r
          const y = cy + Math.sin(angle) * r
          if (i === 0) ctx.moveTo(x, y)
          else ctx.lineTo(x, y)
        }
        ctx.closePath()
        ctx.strokeStyle = stroke
        ctx.lineWidth = Math.max(2, width)
        ctx.stroke()
      }
      drawLoop(1.15, `rgba(${pal.rgbSecondary}, 0.55)`, 6 * s, 0.5)
      drawLoop(1.0, pal.primary, 8 * s, 0)
      drawLoop(0.65, `rgba(${pal.rgbAccent}, 0.78)`, 4 * s, -0.4)
      ctx.restore()
      break
    }

    case 'fireflies': {
      const particles = 46
      const spreadX = Math.min(w * 0.36, 360 * s)
      const spreadY = Math.min(h * 0.28, 320 * s)
      for (let i = 0; i < particles; i++) {
        const seedA = i * 1.6180339
        const seedB = i * 2.7182818
        const amp = bins[i % count]
        const px = cx + Math.sin(timeSec * (0.45 + (i % 5) * 0.12) + seedA * 4) * (spreadX + amp * 90 * s)
        const py = cy + Math.cos(timeSec * (0.38 + (i % 7) * 0.1) + seedB * 3) * (spreadY + amp * 110 * s)
        const r = Math.max(4, (6 + amp * 28 + (i % 3) * 3) * s)
        const grad = ctx.createRadialGradient(px, py, 0, px, py, r)
        const tint = i % 3 === 0 ? pal.rgbPrimary : i % 3 === 1 ? pal.rgbSecondary : pal.rgbAccent
        grad.addColorStop(0, `rgba(${tint}, 0.9)`)
        grad.addColorStop(1, `rgba(${tint}, 0)`)
        ctx.fillStyle = grad
        ctx.beginPath()
        ctx.arc(px, py, r, 0, Math.PI * 2)
        ctx.fill()
      }
      break
    }

    case 'blocks': {
      const cols = 16
      const segments = 14
      const boxW = Math.min(w * 0.86, minSide * 0.98)
      const boxH = Math.min(h * 0.32, 400 * s)
      const x0 = (w - boxW) / 2
      const y0 = cy - boxH / 2
      const colGap = Math.max(4, 10 * s)
      const rowGap = Math.max(3, 6 * s)
      const segW = (boxW - colGap * (cols - 1)) / cols
      const segH = (boxH - rowGap * (segments - 1)) / segments
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = (8 + bass * 10) * s
      for (let c = 0; c < cols; c++) {
        const bIdx = Math.min(count - 1, Math.floor((c / cols) * count))
        const lit = Math.max(1, Math.round(bins[bIdx] * segments))
        for (let seg = 0; seg < lit; seg++) {
          const bx = x0 + c * (segW + colGap)
          const by = y0 + boxH - (seg + 1) * segH - seg * rowGap
          const ratio = seg / segments
          ctx.fillStyle = ratio > 0.78 ? pal.primary : ratio > 0.48 ? pal.accent : pal.secondary
          roundedRect(ctx, bx, by, segW, segH, 4 * s)
          ctx.fill()
        }
        if (peaks) {
          const peakIdx = Math.min(peaks.length - 1, bIdx)
          const peakSeg = Math.min(segments - 1, Math.max(lit, Math.round(peaks[peakIdx] * segments) - 1))
          const bx = x0 + c * (segW + colGap)
          const by = y0 + boxH - (peakSeg + 1) * segH - peakSeg * rowGap
          ctx.fillStyle = pal.accent
          roundedRect(ctx, bx, by, segW, segH * 0.65, 3 * s)
          ctx.fill()
        }
      }
      ctx.restore()
      break
    }

    case 'horizon': {
      // Transparent scanline cutout sun rendered on reusable offscreen canvas so custom backdrops show cleanly through slices!
      const sunR = (155 + energy * 38 + bass * 24) * s
      const sunY = cy - 40 * s
      const sunCanvasSize = Math.max(64, Math.ceil(sunR * 2.4))
      if (!horizonCanvas) {
        horizonCanvas = document.createElement('canvas')
        horizonCtx = horizonCanvas.getContext('2d')
      }
      if (horizonCanvas && horizonCtx) {
        if (horizonCanvas.width !== sunCanvasSize || horizonCanvas.height !== sunCanvasSize) {
          horizonCanvas.width = sunCanvasSize
          horizonCanvas.height = sunCanvasSize
        }
        const hctx = horizonCtx
        const sc = sunCanvasSize / 2
        hctx.save()
        hctx.clearRect(0, 0, sunCanvasSize, sunCanvasSize)
        hctx.globalCompositeOperation = 'source-over'
        const sunGrad = hctx.createLinearGradient(sc, sc - sunR, sc, sc + sunR)
        sunGrad.addColorStop(0, pal.accent)
        sunGrad.addColorStop(0.55, pal.primary)
        sunGrad.addColorStop(1, pal.secondary)
        hctx.fillStyle = sunGrad
        hctx.beginPath()
        hctx.arc(sc, sc, sunR, 0, Math.PI * 2)
        hctx.fill()

        // True alpha cutout scanlines (destination-out)
        hctx.globalCompositeOperation = 'destination-out'
        for (let i = 0; i < 6; i++) {
          const ly = sc + (16 + i * 23) * s
          const lh = (4 + i * 1.6) * s
          hctx.fillRect(sc - sunR - 6, ly, sunR * 2 + 12, lh)
        }
        hctx.restore()

        ctx.save()
        ctx.shadowColor = pal.primary
        ctx.shadowBlur = (20 + bass * 20) * s
        ctx.drawImage(horizonCanvas, cx - sc, sunY - sc)
        ctx.restore()
      }

      // Reactive horizon equalizer line
      const baseY = sunY + sunR + 26 * s
      const padX = w * 0.055
      const span = w - padX * 2
      ctx.save()
      ctx.shadowColor = pal.primary
      ctx.shadowBlur = 10 * s
      ctx.beginPath()
      for (let i = 0; i < count; i++) {
        const x = padX + (i / (count - 1)) * span
        const y = baseY - bins[i] * 140 * s
        if (i === 0) ctx.moveTo(x, y)
        else ctx.lineTo(x, y)
      }
      ctx.strokeStyle = pal.primary
      ctx.lineWidth = Math.max(3, 6 * s)
      ctx.lineJoin = 'round'
      ctx.stroke()
      ctx.restore()

      // Perspective grid lines below horizon
      ctx.strokeStyle = `rgba(${pal.rgbSecondary}, 0.44)`
      ctx.lineWidth = Math.max(1, 2 * s)
      const gridBottom = Math.min(h - 40 * s, baseY + 320 * s)
      for (let r = 1; r <= 6; r++) {
        const gy = baseY + r * r * 9 * s
        if (gy > gridBottom) break
        ctx.beginPath()
        ctx.moveTo(padX, gy)
        ctx.lineTo(w - padX, gy)
        ctx.stroke()
      }
      for (let c = -5; c <= 5; c++) {
        ctx.beginPath()
        ctx.moveTo(cx + c * 68 * s, baseY)
        ctx.lineTo(cx + c * 195 * s, gridBottom)
        ctx.stroke()
      }
      break
    }
  }

  ctx.restore()
}

/** Slim horizontal EQ ribbon used in Floating Card Split bottom edge. */
export function drawSlimEqRibbon(
  ctx: CanvasRenderingContext2D,
  bins: Float32Array,
  x: number,
  y: number,
  w: number,
  h: number,
  palette: VisualizerPalette,
): void {
  if (bins.length === 0) return
  const pal = getPalette(palette)
  const count = bins.length
  const gap = Math.max(3, w * 0.009)
  const barW = Math.max(4, (w - gap * (count - 1)) / count)
  const grad = ctx.createLinearGradient(x, y, x + w, y)
  grad.addColorStop(0, pal.secondary)
  grad.addColorStop(0.5, pal.primary)
  grad.addColorStop(1, pal.accent)

  ctx.save()
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = 8
  ctx.fillStyle = grad
  for (let i = 0; i < count; i++) {
    const amp = Math.max(0.08, Math.min(1, bins[i]))
    const bh = Math.max(4, amp * h)
    roundedRect(ctx, x + i * (barW + gap), y + h - bh, barW, bh, barW / 2)
    ctx.fill()
  }
  ctx.restore()
}

/** Slim centered waveform used at the bottom of Corner PiP mode. */
export function drawSlimWaveform(
  ctx: CanvasRenderingContext2D,
  bins: Float32Array,
  x: number,
  y: number,
  w: number,
  h: number,
  timeSec: number,
  palette: VisualizerPalette,
): void {
  if (bins.length === 0) return
  const pal = getPalette(palette)
  const midY = y + h * 0.5
  const count = bins.length
  ctx.save()
  ctx.shadowColor = pal.primary
  ctx.shadowBlur = 8
  const grad = ctx.createLinearGradient(x, y, x + w, y)
  grad.addColorStop(0, pal.secondary)
  grad.addColorStop(0.5, pal.primary)
  grad.addColorStop(1, pal.accent)
  ctx.strokeStyle = grad
  ctx.lineWidth = Math.max(2.5, h * 0.08)
  ctx.lineCap = 'round'
  ctx.lineJoin = 'round'
  ctx.beginPath()
  for (let i = 0; i <= 56; i++) {
    const t = i / 56
    const px = x + t * w
    const idx = Math.min(count - 1, Math.floor(t * count))
    const env = Math.sin(t * Math.PI)
    const amp = (0.1 + bins[idx] * 0.9) * h * 0.48 * env
    const py = midY + Math.sin(t * Math.PI * 6 + timeSec * 5) * amp
    if (i === 0) ctx.moveTo(px, py)
    else ctx.lineTo(px, py)
  }
  ctx.stroke()
  ctx.restore()
}
