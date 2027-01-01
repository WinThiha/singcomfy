import React, { useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import type { VinylStyle, VisualizerPalette } from '@shared/types'
import { drawVisualizer, getPalette, VISUALIZER_OPTIONS, VISUALIZER_PALETTES, type VisualizerStyle } from '../recorder/visualizers'
import { drawVinylCardStyle, VINYL_STYLE_OPTIONS } from '../recorder/vinylStyles'
import type { NormalizedPoint } from '../recorder/recorderEngine'
import { StyleThumbCanvas, StyleThumbnailGrid } from './StyleThumbnailGrid'
import { Icon } from './Icons'

interface StylePickerModalProps {
  open: boolean
  kind: 'vinyl' | 'viz'
  value: VinylStyle | VisualizerStyle
  palette: VisualizerPalette
  songTitle?: string
  backdropMedia?: HTMLImageElement | HTMLVideoElement | null
  backdropFocus?: NormalizedPoint
  onChange: (id: any) => void
  onPaletteChange: (pal: VisualizerPalette) => void
  onClose: () => void
}

export function StylePickerModal({
  open,
  kind,
  value,
  palette,
  songTitle,
  backdropMedia,
  backdropFocus,
  onChange,
  onPaletteChange,
  onClose,
}: StylePickerModalProps): React.ReactElement | null {
  const [draftStyle, setDraftStyle] = useState<VinylStyle | VisualizerStyle>(value)
  const [draftPalette, setDraftPalette] = useState<VisualizerPalette>(palette)
  const previewRef = useRef<HTMLCanvasElement | null>(null)
  const draftStyleRef = useRef(draftStyle)
  const draftPaletteRef = useRef(draftPalette)
  draftStyleRef.current = draftStyle
  draftPaletteRef.current = draftPalette

  useEffect(() => {
    if (open) {
      setDraftStyle(value)
      setDraftPalette(palette)
    }
  }, [open, kind, value, palette])

  useEffect(() => {
    if (!open) return
    window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: true }))
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: false }))
    }
  }, [open, onClose])

  // Animate a live preview canvas reacting to smooth simulated audio energy
  useEffect(() => {
    if (!open) return
    let rafId = 0
    const startMs = performance.now()
    const bins = new Float32Array(28)
    const peaks = new Float32Array(28)

    const tick = (now: number) => {
      const c = previewRef.current
      if (c) {
        const ctx = c.getContext('2d')
        if (ctx) {
          const t = (now - startMs) / 1000
          const w = c.width
          const h = c.height
          const beat = Math.pow(Math.max(0, 1 - ((t * 1.9) % 1) * 3), 2)
          for (let i = 0; i < 28; i++) {
            const norm = i / 27
            const v = Math.max(
              0.08,
              Math.min(
                1,
                (i < 5 ? beat * 0.85 : 0) +
                  0.35 * Math.sin(t * 3.1 + i * 0.55) * (1 - norm * 0.45) +
                  0.42 * (1 - Math.abs(norm - 0.38) * 1.4),
              ),
            )
            bins[i] += (v - bins[i]) * 0.25
            peaks[i] = Math.max(bins[i], peaks[i] - 0.012)
          }
          const bass = (bins[0] + bins[1] + bins[2]) / 3
          const pal = draftPaletteRef.current
          const styleId = draftStyleRef.current
          if (kind === 'vinyl') {
            const safeVinyl = (VINYL_STYLE_OPTIONS.some((o) => o.id === styleId) ? styleId : 'classic') as VinylStyle
            drawVinylCardStyle(ctx, safeVinyl, {
              songTitle: songTitle || 'SingComfy Cover',
              visualizerPalette: pal,
              visualizerBins: bins,
              bassEnergy: bass,
              timeSec: t,
              durationSec: 180,
              progressSec: (t * 4 + 48) % 180,
              backdropMedia: backdropMedia ?? null,
              backdropFocus,
            }, w, h)
          } else {
            const safeViz = (VISUALIZER_OPTIONS.some((o) => o.id === styleId) ? styleId : 'bars') as VisualizerStyle
            const p = getPalette(pal)
            ctx.fillStyle = '#09080f'
            ctx.fillRect(0, 0, w, h)
            const g = ctx.createRadialGradient(w * 0.5, h * 0.45, 8, w * 0.5, h * 0.45, h * 0.65)
            g.addColorStop(0, `rgba(${p.rgbPrimary}, 0.28)`)
            g.addColorStop(1, 'rgba(9, 8, 15, 0)')
            ctx.fillStyle = g
            ctx.fillRect(0, 0, w, h)
            drawVisualizer(ctx, safeViz, bins, w, h, t, { palette: pal, peaks, bass })
          }
        }
      }
      rafId = requestAnimationFrame(tick)
    }

    rafId = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(rafId)
  }, [open, kind, songTitle, backdropMedia, backdropFocus])

  if (!open) return null
  const title = kind === 'vinyl' ? 'Choose Vinyl Card Style' : 'Choose Visualizer Style'
  const options = kind === 'vinyl' ? VINYL_STYLE_OPTIONS : VISUALIZER_OPTIONS
  const activeMeta = options.find((o) => o.id === draftStyle) ?? options[0]

  const handleSet = () => {
    onPaletteChange(draftPalette)
    onChange(draftStyle)
    onClose()
  }

  return createPortal(
    <div
      className="profile-modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onClose()
      }}
    >
      <div className="studio-picker-modal with-preview">
        <div className="profile-modal-head">
          <div>
            <h3>{title}</h3>
            <p className="profile-modal-route">Click cards to preview live, then click Set Style to apply.</p>
          </div>
          <button type="button" className="icon-btn bordered" aria-label="Close style picker" onClick={onClose}>
            <Icon name="close" />
          </button>
        </div>

        <div className="studio-picker-body">
          <div className="studio-picker-preview-col">
            <canvas ref={previewRef} width={270} height={480} className="studio-picker-preview-canvas" />
            <span className="studio-picker-preview-name">{activeMeta.label}</span>
          </div>

          <div className="studio-picker-right-col">
            <div className="studio-picker-toolbar">
              <span className="rack-subtle">Color palette</span>
              <div className="rec-palette-swatches" role="group" aria-label="Color palette">
                {VISUALIZER_PALETTES.map((pal) => (
                  <button
                    key={pal.id}
                    type="button"
                    className="rec-palette-dot"
                    aria-label={`${pal.label} palette`}
                    aria-pressed={draftPalette === pal.id}
                    title={pal.label}
                    style={{ background: pal.swatch }}
                    onClick={() => setDraftPalette(pal.id)}
                  />
                ))}
              </div>
            </div>

            <div className="studio-picker-grid-wrap">
              <StyleThumbnailGrid
                kind={kind}
                value={draftStyle}
                palette={draftPalette}
                onChange={setDraftStyle}
              />
            </div>
          </div>
        </div>

        <div className="profile-wizard-actions" style={{ justifyContent: 'flex-end' }}>
          <button type="button" className="btn-soft" onClick={onClose}>
            Cancel
          </button>
          <button type="button" className="btn-primary" onClick={handleSet}>
            Set Style
          </button>
        </div>
      </div>
    </div>,
    document.body,
  )
}

interface ActiveStyleRowProps {
  kind: 'vinyl' | 'viz'
  value: VinylStyle | VisualizerStyle
  palette: VisualizerPalette
  disabled?: boolean
  onOpen: () => void
}

export function ActiveStyleRow({
  kind,
  value,
  palette,
  disabled,
  onOpen,
}: ActiveStyleRowProps): React.ReactElement {
  const list = kind === 'vinyl' ? VINYL_STYLE_OPTIONS : VISUALIZER_OPTIONS
  const found = list.find((o) => o.id === value) ?? list[0]
  return (
    <button
      type="button"
      className="style-active-row"
      disabled={disabled}
      onClick={onOpen}
      title={`Browse all ${list.length} ${kind === 'vinyl' ? 'vinyl card' : 'visualizer'} styles`}
    >
      <span className="style-active-thumb">
        <StyleThumbCanvas kind={kind} id={found.id} palette={palette} />
      </span>
      <span className="style-active-meta">
        <span className="style-active-name">{found.label}</span>
        <span className="style-active-sub">{list.length} styles available</span>
      </span>
      <span className="mini-chip style-active-cta">Browse</span>
    </button>
  )
}
