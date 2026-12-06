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

export const VISUALIZER_OPTIONS: Array<{ id: VisualizerStyle; label: string }> = [
  { id: 'bars', label: 'Neon Bars' },
  { id: 'mirror', label: 'Mirror Spectrum' },
  { id: 'circle', label: 'Radial Halo' },
  { id: 'wave', label: 'Ribbon Wave' },
  { id: 'orb', label: 'Pulse Orb' },
  { id: 'dots', label: 'LED Matrix' },
  { id: 'dna', label: 'Dual Helix' },
  { id: 'peaks', label: 'Mountain Peaks' },
  { id: 'ring', label: 'Neon Ring' },
  { id: 'fireflies', label: 'Starfield Pulse' },
  { id: 'blocks', label: 'Retro Equalizer' },
  { id: 'horizon', label: 'Synthwave Horizon' },
  { id: 'off', label: 'Off (None)' },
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

export function drawVisualizer(
  ctx: CanvasRenderingContext2D,
  style: VisualizerStyle,
  bins: Float32Array,
  w: number,
  h: number,
  timeSec: number,
): void {
  if (style === 'off' || bins.length === 0) return

  const cx = w / 2
  const cy = h * 0.48
  const count = bins.length
  const energy = averageEnergy(bins)

  ctx.save()

  switch (style) {
    case 'bars': {
      const boxW = w - 180
      const boxH = 380
      const x = (w - boxW) / 2
      const gap = 10
      const barW = Math.max(8, (boxW - gap * (count - 1)) / count)
      const grad = ctx.createLinearGradient(x, cy - boxH / 2, x + boxW, cy + boxH / 2)
      grad.addColorStop(0, '#ff3d8b')
      grad.addColorStop(0.5, '#ff77b3')
      grad.addColorStop(1, '#8b5cf6')
      ctx.fillStyle = grad
      for (let i = 0; i < count; i++) {
        const amp = Math.max(0.06, Math.min(1, bins[i]))
        const barH = Math.max(14, amp * boxH)
        roundedRect(ctx, x + i * (barW + gap), cy - barH / 2, barW, barH, barW / 2)
        ctx.fill()
      }
      break
    }

    case 'mirror': {
      const boxW = w - 160
      const x = (w - boxW) / 2
      const halfH = 220
      const gap = 8
      const barW = Math.max(8, (boxW - gap * (count - 1)) / count)
      const topGrad = ctx.createLinearGradient(0, cy - halfH, 0, cy)
      topGrad.addColorStop(0, '#ffd23f')
      topGrad.addColorStop(0.5, '#ff3d8b')
      topGrad.addColorStop(1, '#8b5cf6')
      const botGrad = ctx.createLinearGradient(0, cy, 0, cy + halfH)
      botGrad.addColorStop(0, 'rgba(139, 92, 246, 0.72)')
      botGrad.addColorStop(1, 'rgba(255, 61, 139, 0.08)')
      for (let i = 0; i < count; i++) {
        const amp = Math.max(0.05, Math.min(1, bins[i]))
        const bh = Math.max(10, amp * halfH)
        const bx = x + i * (barW + gap)
        ctx.fillStyle = topGrad
        roundedRect(ctx, bx, cy - bh - 3, barW, bh, 5)
        ctx.fill()
        ctx.fillStyle = botGrad
        roundedRect(ctx, bx, cy + 3, barW, bh * 0.72, 5)
        ctx.fill()
      }
      ctx.fillStyle = 'rgba(255, 255, 255, 0.35)'
      ctx.fillRect(x, cy - 1.5, boxW, 3)
      break
    }

    case 'circle': {
      const baseR = 175
      const maxLen = 190
      const spokes = count * 2
      ctx.translate(cx, cy)
      ctx.rotate(timeSec * 0.12)
      for (let i = 0; i < spokes; i++) {
        const angle = (i / spokes) * Math.PI * 2
        const binIdx = i < count ? i : spokes - 1 - i
        const amp = Math.max(0.06, Math.min(1, bins[binIdx]))
        const len = 18 + amp * maxLen
        const x1 = Math.cos(angle) * baseR
        const y1 = Math.sin(angle) * baseR
        const x2 = Math.cos(angle) * (baseR + len)
        const y2 = Math.sin(angle) * (baseR + len)
        ctx.strokeStyle = i % 2 === 0 ? '#ff3d8b' : '#8b5cf6'
        ctx.lineWidth = 10
        ctx.lineCap = 'round'
        ctx.beginPath()
        ctx.moveTo(x1, y1)
        ctx.lineTo(x2, y2)
        ctx.stroke()
      }
      ctx.beginPath()
      ctx.arc(0, 0, baseR - 14, 0, Math.PI * 2)
      ctx.strokeStyle = 'rgba(255, 255, 255, 0.16)'
      ctx.lineWidth = 3
      ctx.stroke()
      break
    }

    case 'wave': {
      const layers = [
        { color: 'rgba(139, 92, 246, 0.5)', scale: 1.15, phase: 0, width: 7 },
        { color: 'rgba(255, 61, 139, 0.85)', scale: 1.0, phase: 1.1, width: 8 },
        { color: 'rgba(255, 210, 63, 0.72)', scale: 0.72, phase: 2.3, width: 5 },
      ]
      const padX = 72
      const span = w - padX * 2
      for (const layer of layers) {
        ctx.beginPath()
        ctx.strokeStyle = layer.color
        ctx.lineWidth = layer.width
        ctx.lineCap = 'round'
        ctx.lineJoin = 'round'
        for (let i = 0; i <= 84; i++) {
          const t = i / 84
          const x = padX + t * span
          const bIdx = Math.min(count - 1, Math.floor(t * count))
          const amp = (0.08 + bins[bIdx] * 0.92) * 190 * layer.scale
          const env = Math.sin(t * Math.PI)
          const y = cy + Math.sin(t * Math.PI * 5 + timeSec * 4.2 + layer.phase) * amp * env
          if (i === 0) ctx.moveTo(x, y)
          else ctx.lineTo(x, y)
        }
        ctx.stroke()
      }
      break
    }

    case 'orb': {
      const r = 135 + energy * 140
      for (let ring = 3; ring >= 1; ring--) {
        const rr = r + ring * 52 + Math.sin(timeSec * 2.4 + ring) * 12
        ctx.beginPath()
        ctx.arc(cx, cy, rr, 0, Math.PI * 2)
        ctx.strokeStyle = `rgba(255, 61, 139, ${0.32 / ring})`
        ctx.lineWidth = 4
        ctx.stroke()
      }
      const grad = ctx.createRadialGradient(cx - 28, cy - 28, 12, cx, cy, r)
      grad.addColorStop(0, '#ffd23f')
      grad.addColorStop(0.45, '#ff3d8b')
      grad.addColorStop(0.85, '#8b5cf6')
      grad.addColorStop(1, 'rgba(139, 92, 246, 0)')
      ctx.fillStyle = grad
      ctx.beginPath()
      ctx.arc(cx, cy, r, 0, Math.PI * 2)
      ctx.fill()
      break
    }

    case 'dots': {
      const cols = 18
      const rows = 14
      const boxW = w - 180
      const boxH = 420
      const startX = (w - boxW) / 2
      const startY = cy - boxH / 2
      const cellW = boxW / cols
      const cellH = boxH / rows
      const dotR = Math.min(cellW, cellH) * 0.34
      for (let c = 0; c < cols; c++) {
        const bIdx = Math.min(count - 1, Math.floor((c / cols) * count))
        const lit = Math.max(1, Math.round(bins[bIdx] * rows))
        for (let r = 0; r < rows; r++) {
          const fromBottom = rows - 1 - r
          const active = fromBottom < lit
          const ratio = fromBottom / rows
          ctx.beginPath()
          ctx.arc(startX + (c + 0.5) * cellW, startY + (r + 0.5) * cellH, dotR, 0, Math.PI * 2)
          ctx.fillStyle = active
            ? ratio > 0.72
              ? '#ffd23f'
              : ratio > 0.38
                ? '#ff3d8b'
                : '#8b5cf6'
            : 'rgba(255, 255, 255, 0.08)'
          ctx.fill()
        }
      }
      break
    }

    case 'dna': {
      const steps = 32
      const startY = cy - 300
      const spanH = 600
      for (let i = 0; i < steps; i++) {
        const t = i / (steps - 1)
        const y = startY + t * spanH
        const bIdx = Math.min(count - 1, Math.floor(t * count))
        const widthAmp = 140 + bins[bIdx] * 180
        const phase = t * Math.PI * 3.5 + timeSec * 2.8
        const x1 = cx + Math.sin(phase) * widthAmp
        const x2 = cx - Math.sin(phase) * widthAmp

        ctx.strokeStyle = 'rgba(255, 255, 255, 0.22)'
        ctx.lineWidth = 3
        ctx.beginPath()
        ctx.moveTo(x1, y)
        ctx.lineTo(x2, y)
        ctx.stroke()

        ctx.fillStyle = '#ff3d8b'
        ctx.beginPath()
        ctx.arc(x1, y, 10 + bins[bIdx] * 8, 0, Math.PI * 2)
        ctx.fill()

        ctx.fillStyle = '#8b5cf6'
        ctx.beginPath()
        ctx.arc(x2, y, 10 + bins[bIdx] * 8, 0, Math.PI * 2)
        ctx.fill()
      }
      break
    }

    case 'peaks': {
      const baseY = cy + 190
      const layers = [
        { shift: 0, color: 'rgba(139, 92, 246, 0.35)', stroke: '#8b5cf6', mult: 360 },
        { shift: 4, color: 'rgba(255, 61, 139, 0.42)', stroke: '#ff3d8b', mult: 290 },
        { shift: 8, color: 'rgba(255, 210, 63, 0.26)', stroke: '#ffd23f', mult: 210 },
      ]
      for (const layer of layers) {
        ctx.beginPath()
        ctx.moveTo(64, baseY)
        for (let i = 0; i < count; i++) {
          const t = i / (count - 1)
          const x = 64 + t * (w - 128)
          const env = Math.sin(t * Math.PI)
          const amp = bins[(i + layer.shift) % count] * layer.mult * (0.35 + env * 0.65)
          ctx.lineTo(x, baseY - 18 - amp)
        }
        ctx.lineTo(w - 64, baseY)
        ctx.closePath()
        ctx.fillStyle = layer.color
        ctx.fill()
        ctx.strokeStyle = layer.stroke
        ctx.lineWidth = 3.5
        ctx.stroke()
      }
      break
    }

    case 'ring': {
      const points = 72
      const baseR = 205
      const drawLoop = (scale: number, stroke: string, width: number, phaseOffset: number): void => {
        ctx.beginPath()
        for (let i = 0; i <= points; i++) {
          const t = i / points
          const angle = t * Math.PI * 2 + timeSec * 0.45 + phaseOffset
          const bIdx = Math.floor(Math.abs(Math.sin(t * Math.PI * 2)) * (count - 1))
          const r = (baseR + bins[bIdx] * 145 * scale)
          const x = cx + Math.cos(angle) * r
          const y = cy + Math.sin(angle) * r
          if (i === 0) ctx.moveTo(x, y)
          else ctx.lineTo(x, y)
        }
        ctx.closePath()
        ctx.strokeStyle = stroke
        ctx.lineWidth = width
        ctx.stroke()
      }
      drawLoop(1.15, 'rgba(139, 92, 246, 0.5)', 6, 0.5)
      drawLoop(1.0, '#ff3d8b', 8, 0)
      drawLoop(0.65, 'rgba(255, 210, 63, 0.7)', 4, -0.4)
      break
    }

    case 'fireflies': {
      const particles = 46
      for (let i = 0; i < particles; i++) {
        const seedA = i * 1.6180339
        const seedB = i * 2.7182818
        const bIdx = i % count
        const amp = bins[bIdx]
        const px = cx + Math.sin(timeSec * (0.45 + (i % 5) * 0.12) + seedA * 4) * (360 + amp * 90)
        const py = cy + Math.cos(timeSec * (0.38 + (i % 7) * 0.1) + seedB * 3) * (320 + amp * 110)
        const r = 6 + amp * 26 + (i % 3) * 3
        const grad = ctx.createRadialGradient(px, py, 0, px, py, r)
        const tint = i % 3 === 0 ? '255, 61, 139' : i % 3 === 1 ? '139, 92, 246' : '255, 210, 63'
        grad.addColorStop(0, `rgba(${tint}, ${0.85})`)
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
      const boxW = w - 160
      const boxH = 400
      const x0 = (w - boxW) / 2
      const y0 = cy - boxH / 2
      const colGap = 10
      const rowGap = 6
      const segW = (boxW - colGap * (cols - 1)) / cols
      const segH = (boxH - rowGap * (segments - 1)) / segments
      for (let c = 0; c < cols; c++) {
        const bIdx = Math.min(count - 1, Math.floor((c / cols) * count))
        const lit = Math.max(1, Math.round(bins[bIdx] * segments))
        for (let s = 0; s < lit; s++) {
          const bx = x0 + c * (segW + colGap)
          const by = y0 + boxH - (s + 1) * segH - s * rowGap
          const ratio = s / segments
          ctx.fillStyle = ratio > 0.78 ? '#ff3d8b' : ratio > 0.48 ? '#ffd23f' : '#4ade80'
          roundedRect(ctx, bx, by, segW, segH, 4)
          ctx.fill()
        }
      }
      break
    }

    case 'horizon': {
      // Glowing synthwave sun
      const sunR = 165 + energy * 45
      const sunY = cy - 40
      const sunGrad = ctx.createLinearGradient(cx, sunY - sunR, cx, sunY + sunR)
      sunGrad.addColorStop(0, '#ffd23f')
      sunGrad.addColorStop(0.55, '#ff3d8b')
      sunGrad.addColorStop(1, '#8b5cf6')
      ctx.fillStyle = sunGrad
      ctx.beginPath()
      ctx.arc(cx, sunY, sunR, 0, Math.PI * 2)
      ctx.fill()

      // Horizon scanlines cutting the lower sun
      ctx.fillStyle = '#0c0a12'
      for (let i = 0; i < 6; i++) {
        const ly = sunY + 18 + i * 24
        ctx.fillRect(cx - sunR - 4, ly, sunR * 2 + 8, 4 + i * 1.4)
      }

      // Reactive horizon equalizer line
      const baseY = sunY + sunR + 30
      const span = w - 120
      ctx.beginPath()
      for (let i = 0; i < count; i++) {
        const x = 60 + (i / (count - 1)) * span
        const y = baseY - bins[i] * 140
        if (i === 0) ctx.moveTo(x, y)
        else ctx.lineTo(x, y)
      }
      ctx.strokeStyle = '#ff3d8b'
      ctx.lineWidth = 6
      ctx.lineJoin = 'round'
      ctx.stroke()

      // Perspective grid lines below horizon
      ctx.strokeStyle = 'rgba(139, 92, 246, 0.4)'
      ctx.lineWidth = 2
      for (let r = 1; r <= 6; r++) {
        const gy = baseY + r * r * 9
        ctx.beginPath()
        ctx.moveTo(60, gy)
        ctx.lineTo(w - 60, gy)
        ctx.stroke()
      }
      for (let c = -5; c <= 5; c++) {
        ctx.beginPath()
        ctx.moveTo(cx + c * 68, baseY)
        ctx.lineTo(cx + c * 195, baseY + 330)
        ctx.stroke()
      }
      break
    }
  }

  ctx.restore()
}
