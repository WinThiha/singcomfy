import React, { useCallback, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import type { NormalizedPoint } from '../recorder/recorderEngine'
import { Icon } from './Icons'

interface FocalCropPickerProps {
  mediaUrl: string
  mediaType: 'image' | 'video'
  focus: NormalizedPoint
  onChange: (next: NormalizedPoint) => void
  label?: string
}

const CENTER: NormalizedPoint = { x: 0.5, y: 0.5 }

function clamp01(v: number): number {
  return Math.max(0, Math.min(1, v))
}

export function FocalCropPicker({
  mediaUrl,
  mediaType,
  focus,
  onChange,
  label = 'Focal Point',
}: FocalCropPickerProps): React.ReactElement {
  const [open, setOpen] = useState(false)
  const [dragging, setDragging] = useState(false)
  const stageRef = useRef<HTMLDivElement | null>(null)
  const pctX = Math.round(focus.x * 100)
  const pctY = Math.round(focus.y * 100)
  const isCentered = Math.abs(focus.x - 0.5) < 0.01 && Math.abs(focus.y - 0.5) < 0.01

  useEffect(() => {
    if (!open) return
    window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: true }))
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false)
    }
    window.addEventListener('keydown', onKey)
    return () => {
      window.removeEventListener('keydown', onKey)
      window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: false }))
    }
  }, [open])

  const updateFromClient = useCallback((clientX: number, clientY: number) => {
    const el = stageRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    if (rect.width <= 0 || rect.height <= 0) return
    onChange({
      x: clamp01((clientX - rect.left) / rect.width),
      y: clamp01((clientY - rect.top) / rect.height),
    })
  }, [onChange])

  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    e.preventDefault()
    e.currentTarget.setPointerCapture(e.pointerId)
    setDragging(true)
    updateFromClient(e.clientX, e.clientY)
  }

  const handlePointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging) return
    updateFromClient(e.clientX, e.clientY)
  }

  const handlePointerUp = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.currentTarget.hasPointerCapture(e.pointerId)) {
      e.currentTarget.releasePointerCapture(e.pointerId)
    }
    setDragging(false)
  }

  const objPos = `${pctX}% ${pctY}%`
  const renderThumb = (className: string, style?: React.CSSProperties) =>
    mediaType === 'video' ? (
      <video src={mediaUrl} muted playsInline className={className} style={{ objectPosition: objPos, ...style }} />
    ) : (
      <img src={mediaUrl} alt="" className={className} style={{ objectPosition: objPos, ...style }} draggable={false} />
    )

  return (
    <div className="focal-picker">
      <div className="focal-compact-row">
        <div className="focal-mini-thumb">
          {renderThumb('focal-mini-media')}
          <span className="focal-mini-dot" style={{ left: `${pctX}%`, top: `${pctY}%` }} />
        </div>
        <div className="focal-compact-meta">
          <span className="focal-label">{label}</span>
          <span className="focal-coord mono">{pctX}%, {pctY}%</span>
        </div>
        <div className="focal-compact-actions">
          {!isCentered ? (
            <button type="button" className="mini-chip" onClick={() => onChange(CENTER)}>
              Center
            </button>
          ) : null}
          <button
            type="button"
            className="mini-chip focal-toggle"
            onClick={() => setOpen(true)}
          >
            Adjust Crop
          </button>
        </div>
      </div>

      {open ? createPortal(
        <div
          className="profile-modal-backdrop"
          role="dialog"
          aria-modal="true"
          aria-label="Adjust target crop focal point"
          onMouseDown={(e) => {
            if (e.target === e.currentTarget) setOpen(false)
          }}
        >
          <div className="studio-picker-modal focal-modal">
            <div className="profile-modal-head">
              <div>
                <h3>Target Crop · {label}</h3>
                <p className="profile-modal-route">Click or drag the target to keep the subject framed across every aspect ratio.</p>
              </div>
              <button type="button" className="icon-btn bordered" aria-label="Close crop modal" onClick={() => setOpen(false)}>
                <Icon name="close" />
              </button>
            </div>

            <div className="focal-modal-body">
              <div className="focal-stage-col">
                <div
                  ref={stageRef}
                  className={`focal-stage modal-size${dragging ? ' dragging' : ''}`}
                  role="application"
                  aria-label="Drag target crosshair to set focal crop point"
                  onPointerDown={handlePointerDown}
                  onPointerMove={handlePointerMove}
                  onPointerUp={handlePointerUp}
                  onPointerCancel={handlePointerUp}
                >
                  {mediaType === 'video' ? (
                    <video src={mediaUrl} muted playsInline className="focal-stage-media" />
                  ) : (
                    <img src={mediaUrl} alt="" className="focal-stage-media" draggable={false} />
                  )}
                  <div className="focal-thirds" aria-hidden="true" />
                  <div
                    className="focal-crosshair"
                    style={{ left: `${pctX}%`, top: `${pctY}%` }}
                    aria-hidden="true"
                  >
                    <span className="focal-crosshair-ring" />
                    <span className="focal-crosshair-dot" />
                  </div>
                </div>
                <div className="focal-stage-foot">
                  <span className="focal-coord mono">FOCAL {pctX}%, {pctY}%</span>
                  <button type="button" className="mini-chip" onClick={() => onChange(CENTER)}>
                    Center (50%, 50%)
                  </button>
                </div>
              </div>

              <div className="focal-previews-col">
                <span className="focal-preview-title">Live Crop Previews</span>
                <div className="focal-previews-grid modal-size">
                  <div className="focal-preview-chip tall-lg">
                    {renderThumb('focal-preview-media')}
                    <span className="focal-preview-tag mono">9:16</span>
                  </div>
                  <div className="focal-previews-stack">
                    <div className="focal-preview-chip square-lg">
                      {renderThumb('focal-preview-media')}
                      <span className="focal-preview-tag mono">1:1</span>
                    </div>
                    <div className="focal-preview-chip wide-lg">
                      {renderThumb('focal-preview-media')}
                      <span className="focal-preview-tag mono">16:9</span>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <div className="profile-wizard-actions" style={{ justifyContent: 'flex-end' }}>
              <button type="button" className="btn-primary" onClick={() => setOpen(false)}>
                Done
              </button>
            </div>
          </div>
        </div>,
        document.body,
      ) : null}
    </div>
  )
}
