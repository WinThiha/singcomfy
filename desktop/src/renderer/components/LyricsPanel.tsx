import React, { useEffect, useMemo, useRef, useState } from 'react'
import { findActiveLyricIndex } from '@shared/lrcParser'
import type { LocalTrack, TrackLyrics } from '@shared/types'

interface LyricsPanelProps {
  track: LocalTrack
  currentTime: number
  onSeek: (sec: number) => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error') => void
}

export function LyricsPanel({
  track,
  currentTime,
  onSeek,
  onToast,
}: LyricsPanelProps): React.ReactElement {
  const [lyrics, setLyrics] = useState<TrackLyrics | null>(null)
  const [loading, setLoading] = useState(false)
  const [fetchingOnline, setFetchingOnline] = useState(false)
  const [pasteOpen, setPasteOpen] = useState(false)
  const [pasteText, setPasteText] = useState('')
  const listRef = useRef<HTMLDivElement | null>(null)
  const activeLineRef = useRef<HTMLButtonElement | null>(null)

  useEffect(() => {
    let cancelled = false
    setLoading(true)
    setLyrics(null)
    void window.singcomfy.lyrics
      .load(track.id)
      .then((res) => {
        if (!cancelled) setLyrics(res)
      })
      .catch(() => {
        if (!cancelled) setLyrics(null)
      })
      .finally(() => {
        if (!cancelled) setLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [track.id])

  const activeIdx = useMemo(() => {
    if (!lyrics || !lyrics.synced) return -1
    return findActiveLyricIndex(lyrics.lines, currentTime, lyrics.offsetSec)
  }, [lyrics, currentTime])

  useEffect(() => {
    if (activeIdx >= 0 && activeLineRef.current) {
      activeLineRef.current.scrollIntoView({ block: 'center', behavior: 'smooth' })
    }
  }, [activeIdx])

  const nudgeOffset = async (delta: number): Promise<void> => {
    if (!lyrics) return
    const next = Math.round((lyrics.offsetSec + delta) * 10) / 10
    setLyrics({ ...lyrics, offsetSec: next })
    await window.singcomfy.lyrics.setOffset(track.id, next)
  }

  const handleImportFile = async (): Promise<void> => {
    const imported = await window.singcomfy.lyrics.importFile(track.id)
    if (imported) {
      setLyrics(imported)
      onToast('Imported lyrics file.', 'info')
    }
  }

  const handleSavePaste = async (): Promise<void> => {
    const trimmed = pasteText.trim()
    if (!trimmed) return
    const saved = await window.singcomfy.lyrics.save(track.id, trimmed, lyrics?.offsetSec ?? 0)
    setLyrics(saved)
    setPasteOpen(false)
    onToast('Saved lyrics for this track.', 'info')
  }

  const handleFetchLrclib = async (): Promise<void> => {
    if (fetchingOnline) return
    setFetchingOnline(true)
    try {
      const found = await window.singcomfy.lyrics.fetchLrclib(
        track.id,
        track.title,
        track.artist || '',
        track.durationSec || 0,
      )
      if (found) {
        setLyrics(found)
        onToast(found.synced ? 'Loaded synced lyrics from LRCLIB.' : 'Loaded plain lyrics from LRCLIB.', 'info')
      } else {
        onToast('No lyrics found on LRCLIB. Try pasting or importing a .lrc file.', 'warning')
      }
    } catch {
      onToast('Could not reach LRCLIB.', 'error')
    } finally {
      setFetchingOnline(false)
    }
  }

  const handleClear = async (): Promise<void> => {
    await window.singcomfy.lyrics.clear(track.id)
    const reloaded = await window.singcomfy.lyrics.load(track.id)
    setLyrics(reloaded)
    onToast('Cleared saved lyrics.', 'info')
  }

  return (
    <div
      className="card-box"
      style={{
        marginTop: 8,
        padding: '10px 12px',
        display: 'grid',
        gap: 8,
        background: 'rgba(255,255,255,0.03)',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6, flexWrap: 'wrap' }}>
        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
          <strong style={{ fontSize: '0.82rem' }}>Lyrics</strong>
          {lyrics ? (
            <span className="badge mono" style={{ fontSize: '0.68rem' }}>
              {lyrics.synced ? 'Synced' : 'Plain'} · {lyrics.source}
            </span>
          ) : null}
        </div>
        <div style={{ display: 'inline-flex', alignItems: 'center', gap: 5, flexWrap: 'wrap' }}>
          {lyrics?.synced ? (
            <>
              <button
                type="button"
                className="btn-soft"
                style={{ padding: '2px 7px', fontSize: '0.72rem' }}
                onClick={() => void nudgeOffset(-0.5)}
                title="Delay lyrics by 0.5s"
              >
                -0.5s
              </button>
              <span className="mono" style={{ fontSize: '0.72rem', color: 'var(--muted)' }}>
                {lyrics.offsetSec >= 0 ? `+${lyrics.offsetSec.toFixed(1)}s` : `${lyrics.offsetSec.toFixed(1)}s`}
              </span>
              <button
                type="button"
                className="btn-soft"
                style={{ padding: '2px 7px', fontSize: '0.72rem' }}
                onClick={() => void nudgeOffset(0.5)}
                title="Advance lyrics by 0.5s"
              >
                +0.5s
              </button>
            </>
          ) : null}
          <button
            type="button"
            className="btn-soft"
            style={{ padding: '3px 8px', fontSize: '0.72rem' }}
            onClick={() => {
              setPasteText(lyrics?.rawText ?? '')
              setPasteOpen((v) => !v)
            }}
          >
            Paste / Edit
          </button>
          <button
            type="button"
            className="btn-soft"
            style={{ padding: '3px 8px', fontSize: '0.72rem' }}
            onClick={() => void handleImportFile()}
          >
            Import .lrc
          </button>
          <button
            type="button"
            className="btn-soft"
            style={{ padding: '3px 8px', fontSize: '0.72rem' }}
            disabled={fetchingOnline}
            onClick={() => void handleFetchLrclib()}
          >
            {fetchingOnline ? 'Searching...' : 'LRCLIB'}
          </button>
          {lyrics && (lyrics.source === 'saved' || lyrics.source === 'lrclib') ? (
            <button
              type="button"
              className="btn-soft"
              style={{ padding: '3px 8px', fontSize: '0.72rem', color: 'var(--muted)' }}
              onClick={() => void handleClear()}
            >
              Clear
            </button>
          ) : null}
        </div>
      </div>

      {pasteOpen ? (
        <div style={{ display: 'grid', gap: 6 }}>
          <textarea
            value={pasteText}
            onChange={(e) => setPasteText(e.target.value)}
            rows={6}
            placeholder="Paste .lrc timestamped lyrics or plain lyrics (Burmese, English, etc.)..."
            style={{
              width: '100%',
              resize: 'vertical',
              padding: 8,
              borderRadius: 8,
              border: '1px solid rgba(255,255,255,0.12)',
              background: 'rgba(0,0,0,0.35)',
              color: 'inherit',
              fontFamily: 'inherit',
              fontSize: '0.82rem',
            }}
          />
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 6 }}>
            <button type="button" className="btn-soft" onClick={() => setPasteOpen(false)}>
              Cancel
            </button>
            <button type="button" className="btn-primary" onClick={() => void handleSavePaste()}>
              Save Lyrics
            </button>
          </div>
        </div>
      ) : null}

      {loading ? (
        <div style={{ fontSize: '0.78rem', color: 'var(--muted)', padding: '6px 0' }}>Loading lyrics...</div>
      ) : lyrics && lyrics.lines.length > 0 ? (
        <div
          ref={listRef}
          style={{
            maxHeight: 190,
            overflowY: 'auto',
            display: 'grid',
            gap: 4,
            padding: '4px 2px',
          }}
        >
          {lyrics.lines.map((line, idx) => {
            const isActive = idx === activeIdx
            return (
              <button
                key={`${idx}-${line.timeSec}`}
                ref={isActive ? activeLineRef : undefined}
                type="button"
                onClick={() => {
                  if (line.timeSec >= 0) onSeek(Math.max(0, line.timeSec - lyrics.offsetSec))
                }}
                style={{
                  textAlign: 'left',
                  background: isActive ? 'rgba(255, 79, 163, 0.14)' : 'transparent',
                  border: 'none',
                  borderRadius: 6,
                  padding: '4px 8px',
                  cursor: line.timeSec >= 0 ? 'pointer' : 'default',
                  color: isActive ? '#fff' : 'rgba(255,255,255,0.68)',
                  fontWeight: isActive ? 700 : 400,
                  fontSize: isActive ? '0.94rem' : '0.83rem',
                  lineHeight: 1.45,
                  transition: 'color 0.15s ease, background 0.15s ease',
                }}
              >
                {line.text}
              </button>
            )
          })}
        </div>
      ) : (
        <div style={{ fontSize: '0.78rem', color: 'var(--muted)' }}>
          No sidecar .lrc or embedded lyrics found. Paste lyrics, import a .lrc file, or search LRCLIB.
        </div>
      )}
    </div>
  )
}
