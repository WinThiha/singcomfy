import React, { useEffect, useRef } from 'react'
import type { VinylStyle, VisualizerPalette } from '@shared/types'
import { getPalette, VISUALIZER_OPTIONS, type VisualizerStyle } from '../recorder/visualizers'
import { VINYL_STYLE_OPTIONS } from '../recorder/vinylStyles'

function drawVinylThumb(ctx: CanvasRenderingContext2D, id: VinylStyle, pal: ReturnType<typeof getPalette>): void {
  const w = 96
  const h = 56
  ctx.clearRect(0, 0, w, h)
  ctx.fillStyle = '#0d0b14'
  ctx.fillRect(0, 0, w, h)
  const bg = ctx.createRadialGradient(w * 0.5, h * 0.5, 4, w * 0.5, h * 0.5, 52)
  bg.addColorStop(0, `rgba(${pal.rgbPrimary}, 0.28)`)
  bg.addColorStop(1, 'rgba(0,0,0,0)')
  ctx.fillStyle = bg
  ctx.fillRect(0, 0, w, h)

  const cx = w * 0.5
  const cy = h * 0.5
  switch (id) {
    case 'classic':
      ctx.fillStyle = '#09080f'
      ctx.beginPath(); ctx.arc(cx, cy + 9, 15, 0, Math.PI * 2); ctx.fill()
      ctx.strokeStyle = pal.primary; ctx.lineWidth = 1.5
      ctx.beginPath(); ctx.arc(cx, cy + 9, 17, 0, Math.PI * 2); ctx.stroke()
      ctx.fillStyle = pal.secondary; ctx.fillRect(cx - 13, cy - 19, 26, 24)
      ctx.strokeStyle = 'rgba(255,255,255,0.45)'; ctx.lineWidth = 1; ctx.strokeRect(cx - 13, cy - 19, 26, 24)
      break
    case 'turntable':
      ctx.strokeStyle = 'rgba(255,255,255,0.28)'; ctx.lineWidth = 1.2
      ctx.strokeRect(18, 6, 60, 44)
      ctx.beginPath(); ctx.arc(41, 28, 16, 0, Math.PI * 2); ctx.stroke()
      ctx.fillStyle = pal.primary; ctx.beginPath(); ctx.arc(41, 28, 5, 0, Math.PI * 2); ctx.fill()
      ctx.strokeStyle = '#cbd5e1'; ctx.lineWidth = 2
      ctx.beginPath(); ctx.moveTo(69, 12); ctx.lineTo(59, 34); ctx.stroke()
      ctx.fillStyle = pal.accent; ctx.beginPath(); ctx.arc(59, 35, 2.2, 0, Math.PI * 2); ctx.fill()
      break
    case 'cassette':
      ctx.strokeStyle = 'rgba(255,255,255,0.34)'; ctx.lineWidth = 1.4
      ctx.strokeRect(20, 11, 56, 34)
      ctx.fillStyle = pal.primary; ctx.fillRect(24, 15, 48, 8)
      ctx.strokeStyle = pal.accent; ctx.lineWidth = 1.2
      ctx.strokeRect(28, 26, 40, 12)
      ctx.fillStyle = '#f8fafc'
      ctx.beginPath(); ctx.arc(38, 32, 4, 0, Math.PI * 2); ctx.arc(58, 32, 4, 0, Math.PI * 2); ctx.fill()
      break
    case 'jewel':
      ctx.fillStyle = '#cbd5e1'
      ctx.beginPath(); ctx.arc(57, 30, 16, 0, Math.PI * 2); ctx.fill()
      ctx.fillStyle = pal.primary
      ctx.beginPath(); ctx.moveTo(57, 30); ctx.arc(57, 30, 16, -0.4, 0.5); ctx.closePath(); ctx.fill()
      ctx.fillStyle = pal.secondary; ctx.fillRect(24, 10, 32, 32)
      ctx.strokeStyle = 'rgba(255,255,255,0.5)'; ctx.lineWidth = 1.2; ctx.strokeRect(24, 10, 32, 32)
      break
    case 'polaroid':
      ctx.save(); ctx.translate(cx, cy); ctx.rotate(-0.14)
      ctx.fillStyle = 'rgba(220,214,202,0.55)'; ctx.fillRect(-16, -20, 30, 36); ctx.restore()
      ctx.save(); ctx.translate(cx + 2, cy); ctx.rotate(0.06)
      ctx.fillStyle = '#f6f2ea'; ctx.fillRect(-16, -20, 32, 39)
      ctx.fillStyle = pal.primary; ctx.fillRect(-12, -16, 24, 22)
      ctx.strokeStyle = pal.secondary; ctx.lineWidth = 1.4
      ctx.beginPath(); ctx.moveTo(-10, 12); ctx.lineTo(-4, 9); ctx.lineTo(2, 13); ctx.lineTo(9, 10); ctx.stroke()
      ctx.restore()
      break
    case 'floating':
      ctx.strokeStyle = pal.accent; ctx.lineWidth = 1.5
      ctx.beginPath(); ctx.arc(cx, cy, 22, 0, Math.PI * 2); ctx.stroke()
      ctx.fillStyle = '#09080f'; ctx.beginPath(); ctx.arc(cx, cy, 17, 0, Math.PI * 2); ctx.fill()
      ctx.fillStyle = pal.primary; ctx.beginPath(); ctx.arc(cx, cy, 8, 0, Math.PI * 2); ctx.fill()
      ctx.fillStyle = pal.accent; ctx.beginPath(); ctx.arc(cx + 18, cy - 12, 2.5, 0, Math.PI * 2); ctx.fill()
      break
    case 'jukebox':
      ctx.strokeStyle = pal.primary; ctx.lineWidth = 2.4
      ctx.beginPath(); ctx.arc(cx, 28, 20, Math.PI, 0); ctx.lineTo(cx + 20, 48); ctx.lineTo(cx - 20, 48); ctx.closePath(); ctx.stroke()
      ctx.fillStyle = pal.accent; ctx.beginPath(); ctx.arc(cx, 28, 9, 0, Math.PI * 2); ctx.fill()
      ctx.fillStyle = 'rgba(255,255,255,0.65)'; ctx.fillRect(cx - 12, 39, 24, 4)
      break
    case 'magazine':
      ctx.strokeStyle = 'rgba(255,255,255,0.35)'; ctx.lineWidth = 1.2
      ctx.strokeRect(22, 6, 52, 44)
      ctx.fillStyle = pal.primary; ctx.fillRect(26, 11, 24, 19)
      ctx.fillStyle = '#09080f'; ctx.beginPath(); ctx.arc(70, 20, 11, 0, Math.PI * 2); ctx.fill()
      ctx.fillStyle = pal.accent; ctx.fillRect(26, 35, 22, 3); ctx.fillRect(26, 41, 34, 4)
      break
    case 'glass':
      ctx.fillStyle = 'rgba(255,255,255,0.09)'; ctx.strokeStyle = 'rgba(255,255,255,0.28)'; ctx.lineWidth = 1.2
      ctx.fillRect(19, 8, 58, 40); ctx.strokeRect(19, 8, 58, 40)
      ctx.fillStyle = '#09080f'; ctx.beginPath(); ctx.arc(54, 22, 9, 0, Math.PI * 2); ctx.fill()
      ctx.fillStyle = pal.primary; ctx.fillRect(25, 13, 21, 18)
      ctx.fillStyle = pal.accent; ctx.fillRect(25, 36, 46, 3)
      ctx.fillStyle = pal.primary; ctx.beginPath(); ctx.arc(cx, 44, 4, 0, Math.PI * 2); ctx.fill()
      break
    case 'reel':
      ctx.strokeStyle = 'rgba(255,255,255,0.25)'; ctx.lineWidth = 1.2
      ctx.strokeRect(18, 6, 60, 44)
      for (const rx of [35, 61]) {
        ctx.strokeStyle = '#cbd5e1'; ctx.lineWidth = 2.6
        ctx.beginPath(); ctx.arc(rx, 21, 9.5, 0, Math.PI * 2); ctx.stroke()
        ctx.fillStyle = pal.primary; ctx.beginPath(); ctx.arc(rx, 21, 3, 0, Math.PI * 2); ctx.fill()
      }
      ctx.fillStyle = pal.accent; ctx.fillRect(24, 36, 20, 8); ctx.fillRect(52, 36, 20, 8)
      break
  }
}

function drawVizThumb(ctx: CanvasRenderingContext2D, id: VisualizerStyle, pal: ReturnType<typeof getPalette>): void {
  const w = 96
  const h = 56
  ctx.clearRect(0, 0, w, h)
  ctx.fillStyle = '#0d0b14'
  ctx.fillRect(0, 0, w, h)
  const bars = [0.35, 0.72, 0.55, 0.92, 0.68, 0.85, 0.45, 0.62, 0.38]

  switch (id) {
    case 'bars':
      bars.forEach((v, i) => {
        ctx.fillStyle = i % 2 === 0 ? pal.primary : pal.accent
        const bh = v * 34
        ctx.fillRect(14 + i * 8, 46 - bh, 5, bh)
      })
      break
    case 'mirror':
      bars.forEach((v, i) => {
        ctx.fillStyle = i % 2 === 0 ? pal.primary : pal.secondary
        const bh = v * 32
        ctx.fillRect(14 + i * 8, 28 - bh / 2, 5, bh)
      })
      break
    case 'circle':
      ctx.strokeStyle = pal.primary; ctx.lineWidth = 2
      ctx.beginPath(); ctx.arc(48, 28, 12, 0, Math.PI * 2); ctx.stroke()
      for (let i = 0; i < 16; i++) {
        const a = (i / 16) * Math.PI * 2
        const l = 4 + (i % 3) * 3.5
        ctx.strokeStyle = i % 2 === 0 ? pal.accent : pal.primary
        ctx.beginPath()
        ctx.moveTo(48 + Math.cos(a) * 14, 28 + Math.sin(a) * 14)
        ctx.lineTo(48 + Math.cos(a) * (14 + l), 28 + Math.sin(a) * (14 + l))
        ctx.stroke()
      }
      break
    case 'wave':
      ctx.strokeStyle = pal.primary; ctx.lineWidth = 2.4
      ctx.beginPath()
      for (let x = 10; x <= 86; x += 4) {
        const y = 28 + Math.sin(x * 0.16) * 12
        if (x === 10) ctx.moveTo(x, y); else ctx.lineTo(x, y)
      }
      ctx.stroke()
      ctx.strokeStyle = pal.accent; ctx.lineWidth = 1.4
      ctx.beginPath()
      for (let x = 10; x <= 86; x += 4) {
        const y = 28 + Math.cos(x * 0.16) * 8
        if (x === 10) ctx.moveTo(x, y); else ctx.lineTo(x, y)
      }
      ctx.stroke()
      break
    case 'orb': {
      const g = ctx.createRadialGradient(48, 28, 4, 48, 28, 21)
      g.addColorStop(0, pal.accent); g.addColorStop(0.55, pal.primary); g.addColorStop(1, 'rgba(0,0,0,0)')
      ctx.fillStyle = g; ctx.beginPath(); ctx.arc(48, 28, 21, 0, Math.PI * 2); ctx.fill()
      break
    }
    case 'dots':
      for (let c = 0; c < 9; c++) {
        const rows = Math.max(1, Math.round(bars[c] * 5))
        for (let r = 0; r < rows; r++) {
          ctx.fillStyle = r > 3 ? pal.accent : pal.primary
          ctx.beginPath(); ctx.arc(16 + c * 8, 44 - r * 7, 2.2, 0, Math.PI * 2); ctx.fill()
        }
      }
      break
    case 'dna':
      for (let i = 0; i < 10; i++) {
        const x = 14 + i * 7.5
        const dy = Math.sin(i * 0.7) * 12
        ctx.strokeStyle = 'rgba(255,255,255,0.22)'; ctx.lineWidth = 1
        ctx.beginPath(); ctx.moveTo(x, 28 - dy); ctx.lineTo(x, 28 + dy); ctx.stroke()
        ctx.fillStyle = pal.primary; ctx.beginPath(); ctx.arc(x, 28 - dy, 2.5, 0, Math.PI * 2); ctx.fill()
        ctx.fillStyle = pal.accent; ctx.beginPath(); ctx.arc(x, 28 + dy, 2.5, 0, Math.PI * 2); ctx.fill()
      }
      break
    case 'peaks':
      ctx.fillStyle = `rgba(${pal.rgbPrimary}, 0.55)`
      ctx.beginPath(); ctx.moveTo(10, 46); ctx.lineTo(26, 20); ctx.lineTo(42, 34); ctx.lineTo(56, 12); ctx.lineTo(72, 30); ctx.lineTo(86, 46); ctx.closePath(); ctx.fill()
      ctx.strokeStyle = pal.accent; ctx.lineWidth = 1.6; ctx.stroke()
      break
    case 'ring':
      ctx.strokeStyle = pal.primary; ctx.lineWidth = 4
      ctx.beginPath(); ctx.arc(48, 28, 16, 0, Math.PI * 2); ctx.stroke()
      ctx.strokeStyle = pal.accent; ctx.lineWidth = 1.6
      ctx.beginPath(); ctx.arc(48, 28, 11, 0, Math.PI * 2); ctx.stroke()
      break
    case 'fireflies':
      [[20, 18, 2.5], [34, 38, 1.8], [48, 16, 3.2], [62, 34, 2.4], [76, 20, 2], [44, 40, 2], [70, 42, 1.6]].forEach(([x, y, r], i) => {
        ctx.fillStyle = i % 2 === 0 ? pal.accent : pal.primary
        ctx.beginPath(); ctx.arc(x, y, r, 0, Math.PI * 2); ctx.fill()
      })
      break
    case 'blocks':
      for (let c = 0; c < 7; c++) {
        const blocks = Math.max(1, Math.round(bars[c] * 5))
        for (let b = 0; b < blocks; b++) {
          ctx.fillStyle = b === blocks - 1 ? pal.accent : pal.primary
          ctx.fillRect(15 + c * 10, 43 - b * 7, 7, 4.5)
        }
      }
      break
    case 'horizon':
      ctx.strokeStyle = pal.primary; ctx.lineWidth = 1.3
      for (let y = 30; y <= 48; y += 6) {
        ctx.beginPath(); ctx.moveTo(10, y); ctx.lineTo(86, y); ctx.stroke()
      }
      ctx.fillStyle = pal.accent; ctx.beginPath(); ctx.arc(48, 28, 10, Math.PI, 0); ctx.fill()
      break
    case 'off':
      ctx.strokeStyle = 'rgba(255,255,255,0.28)'; ctx.lineWidth = 2
      ctx.beginPath(); ctx.moveTo(34, 16); ctx.lineTo(62, 40); ctx.stroke()
      break
  }
}

interface ThumbCanvasProps {
  kind: 'vinyl' | 'viz'
  id: VinylStyle | VisualizerStyle
  palette: VisualizerPalette
}

export function StyleThumbCanvas({ kind, id, palette }: ThumbCanvasProps): React.ReactElement {
  const ref = useRef<HTMLCanvasElement | null>(null)
  useEffect(() => {
    const c = ref.current
    if (!c) return
    const ctx = c.getContext('2d')
    if (!ctx) return
    const pal = getPalette(palette)
    if (kind === 'vinyl') drawVinylThumb(ctx, id as VinylStyle, pal)
    else drawVizThumb(ctx, id as VisualizerStyle, pal)
  }, [kind, id, palette])
  return <canvas ref={ref} width={96} height={56} className="style-thumb-canvas" aria-hidden="true" />
}

interface StyleThumbnailGridProps {
  kind: 'vinyl' | 'viz'
  value: VinylStyle | VisualizerStyle
  palette: VisualizerPalette
  onChange: (id: any) => void
}

export function StyleThumbnailGrid({
  kind,
  value,
  palette,
  onChange,
}: StyleThumbnailGridProps): React.ReactElement {
  const options = kind === 'vinyl' ? VINYL_STYLE_OPTIONS : VISUALIZER_OPTIONS
  return (
    <div
      className="style-thumb-grid"
      role="group"
      aria-label={kind === 'vinyl' ? 'Vinyl card style' : 'Visualizer style'}
    >
      {options.map((opt) => (
        <button
          key={opt.id}
          type="button"
          className="style-thumb-card"
          aria-pressed={value === opt.id}
          title={opt.label}
          onClick={() => onChange(opt.id)}
        >
          <StyleThumbCanvas kind={kind} id={opt.id} palette={palette} />
          <span className="style-thumb-label">{opt.short}</span>
        </button>
      ))}
    </div>
  )
}
