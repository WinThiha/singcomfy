import React, { useMemo, useState } from 'react'
import type { LocalBookmark, LocalTrack, SavedRecording, SongFxMemory, WebBookmark } from '@shared/types'
import { Icon } from './Icons'
import { fmtSemis } from './SoundStudioDock'

interface SongbookViewProps {
  bookmarks: WebBookmark[]
  localBookmarks: LocalBookmark[]
  localTracks: LocalTrack[]
  savedRecordings: SavedRecording[]
  memories: Record<string, SongFxMemory>
  onOpenBookmark: (url: string) => void
  onRemoveBookmark: (url: string) => void
  onOpenLocalTrack: (track: LocalTrack) => void
  onRemoveLocalBookmark: (trackId: string) => void
  onAddToQueue: (bookmark: WebBookmark) => void
  onAddLocalToQueue: (track: LocalTrack) => void
  onPlayRecording: (filePath: string) => void
  onRevealRecording: (filePath: string) => void
  onDeleteRecording: (filePath: string) => void
  onExportJson: () => void
  onImportJson: () => void
}

function fmtBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

function fmtDate(ts: number): string {
  if (!ts) return ''
  try {
    return new Date(ts).toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' })
  } catch {
    return ''
  }
}

export function SongbookView({
  bookmarks,
  localBookmarks,
  localTracks,
  savedRecordings,
  memories,
  onOpenBookmark,
  onRemoveBookmark,
  onOpenLocalTrack,
  onRemoveLocalBookmark,
  onAddToQueue,
  onAddLocalToQueue,
  onPlayRecording,
  onRevealRecording,
  onDeleteRecording,
  onExportJson,
  onImportJson,
}: SongbookViewProps): React.ReactElement {
  const [tab, setTab] = useState<'songs' | 'recordings'>('songs')
  const [query, setQuery] = useState('')

  const trackById = useMemo(() => new Map(localTracks.map((t) => [t.id, t])), [localTracks])
  const totalSaved = bookmarks.length + localBookmarks.length

  const q = query.trim().toLowerCase()
  const filteredWeb = useMemo(
    () => (q ? bookmarks.filter((b) => `${b.title} ${b.url}`.toLowerCase().includes(q)) : bookmarks),
    [bookmarks, q],
  )
  const filteredLocal = useMemo(
    () =>
      q
        ? localBookmarks.filter((b) => `${b.title} ${b.artist}`.toLowerCase().includes(q))
        : localBookmarks,
    [localBookmarks, q],
  )
  const filteredRecordings = useMemo(
    () => (q ? savedRecordings.filter((r) => r.title.toLowerCase().includes(q)) : savedRecordings),
    [savedRecordings, q],
  )

  return (
    <div className="pane-inner">
      <div className="view-header">
        <h2>Songbook</h2>
        <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
          <span className="badge">
            {tab === 'songs' ? `${totalSaved} saved` : `${savedRecordings.length} recordings`}
          </span>
          <button type="button" className="btn-soft" onClick={onExportJson}>
            <Icon name="download" />
            Export
          </button>
          <button type="button" className="btn-soft" onClick={onImportJson}>
            <Icon name="upload" />
            Import
          </button>
        </div>
      </div>

      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
        <div className="pill-row">
          <button
            type="button"
            className="pill"
            aria-pressed={tab === 'songs'}
            onClick={() => setTab('songs')}
          >
            <Icon name="star" />
            Saved Songs ({totalSaved})
          </button>
          <button
            type="button"
            className="pill"
            aria-pressed={tab === 'recordings'}
            onClick={() => setTab('recordings')}
          >
            <Icon name="video" />
            Recordings ({savedRecordings.length})
          </button>
        </div>
        <input
          type="search"
          className="search-input"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder={tab === 'songs' ? 'Filter saved songs…' : 'Filter recordings…'}
          aria-label={tab === 'songs' ? 'Filter saved songs' : 'Filter recordings'}
        />
      </div>

      {tab === 'songs' ? (
        totalSaved === 0 ? (
          <div className="card-box">
            <p style={{ color: 'var(--muted)', fontSize: '0.82rem' }}>
              Star any YouTube/web karaoke song in Sing or any local track in Library to save it
              here along with its remembered key, tempo, and vocal removal settings.
            </p>
          </div>
        ) : (
          <div style={{ display: 'grid', gap: 6 }}>
            {filteredLocal.map((b) => {
              const track = trackById.get(b.trackId)
              const mem = memories[b.trackId]
              return (
                <div key={b.trackId} className="track-item">
                  <button
                    type="button"
                    className="track-hit"
                    disabled={!track}
                    onClick={() => track && onOpenLocalTrack(track)}
                    title={track ? `Play ${b.title}` : 'File not currently in Library'}
                  >
                    <span className="art-thumb">
                      {track?.coverDataUrl ? (
                        <img src={track.coverDataUrl} alt="" />
                      ) : (
                        <Icon name={b.isVideo ? 'video' : 'music'} />
                      )}
                    </span>
                    <span className="song-text">
                      <span className="song-name" style={{ display: 'block' }}>
                        {b.title}
                      </span>
                      <span className="song-artist" style={{ display: 'block' }}>
                        {b.artist || 'Local file'}
                        {!track ? ' · Unavailable' : ''}
                      </span>
                    </span>
                  </button>
                  <span className="badge">Local</span>
                  {mem && Math.abs(mem.pitchSemitones) > 0.01 ? (
                    <span className="badge key mono">KEY {fmtSemis(mem.pitchSemitones)}</span>
                  ) : null}
                  {mem && mem.vocalRemoval >= 0.05 ? (
                    <span className="badge mono">Vocal {Math.round(mem.vocalRemoval * 100)}%</span>
                  ) : null}
                  {track ? (
                    <button
                      type="button"
                      className="icon-btn"
                      aria-label={`Add ${b.title} to queue`}
                      title="Add to Queue"
                      onClick={() => onAddLocalToQueue(track)}
                    >
                      <Icon name="plus" />
                    </button>
                  ) : null}
                  <button
                    type="button"
                    className="icon-btn"
                    aria-label={`Remove ${b.title}`}
                    title="Remove from Songbook"
                    onClick={() => onRemoveLocalBookmark(b.trackId)}
                  >
                    <Icon name="trash" />
                  </button>
                </div>
              )
            })}

            {filteredWeb.map((b) => {
              const mem = b.videoKey ? memories[b.videoKey] : undefined
              let host = b.url
              try {
                host = new URL(b.url).hostname
              } catch {
                // keep raw
              }
              return (
                <div key={b.url} className="track-item">
                  <button
                    type="button"
                    className="track-hit"
                    onClick={() => onOpenBookmark(b.url)}
                  >
                    <span className="art-thumb">
                      <Icon name="sing" />
                    </span>
                    <span className="song-text">
                      <span className="song-name" style={{ display: 'block' }}>
                        {b.title}
                      </span>
                      <span className="song-artist" style={{ display: 'block' }}>
                        {host}
                      </span>
                    </span>
                  </button>
                  {mem && Math.abs(mem.pitchSemitones) > 0.01 ? (
                    <span className="badge key mono">KEY {fmtSemis(mem.pitchSemitones)}</span>
                  ) : null}
                  {mem && mem.vocalRemoval >= 0.05 ? (
                    <span className="badge mono">Vocal {Math.round(mem.vocalRemoval * 100)}%</span>
                  ) : null}
                  <button
                    type="button"
                    className="icon-btn"
                    aria-label={`Add ${b.title} to queue`}
                    title="Add to Queue"
                    onClick={() => onAddToQueue(b)}
                  >
                    <Icon name="plus" />
                  </button>
                  <button
                    type="button"
                    className="icon-btn"
                    aria-label={`Remove ${b.title}`}
                    title="Remove bookmark"
                    onClick={() => onRemoveBookmark(b.url)}
                  >
                    <Icon name="trash" />
                  </button>
                </div>
              )
            })}
          </div>
        )
      ) : filteredRecordings.length === 0 ? (
        <div className="card-box">
          <p style={{ color: 'var(--muted)', fontSize: '0.82rem' }}>
            {savedRecordings.length === 0
              ? 'No saved recordings yet. Record a take from the Record dock tab and save it as MP4 to see it here.'
              : 'No recordings match your filter.'}
          </p>
        </div>
      ) : (
        <div style={{ display: 'grid', gap: 6 }}>
          {filteredRecordings.map((rec) => (
            <div key={rec.id} className="track-item">
              <button
                type="button"
                className="track-hit"
                onClick={() => onPlayRecording(rec.filePath)}
              >
                <span className="art-thumb">
                  <Icon name="video" />
                </span>
                <span className="song-text">
                  <span className="song-name" style={{ display: 'block' }}>
                    {rec.title}
                  </span>
                  <span className="song-artist" style={{ display: 'block' }}>
                    {fmtDate(rec.savedAt)} · {fmtBytes(rec.sizeBytes)}
                  </span>
                </span>
              </button>
              <button
                type="button"
                className="icon-btn"
                aria-label={`Reveal ${rec.title} in folder`}
                title="Show in folder"
                onClick={() => onRevealRecording(rec.filePath)}
              >
                <Icon name="folder" />
              </button>
              <button
                type="button"
                className="icon-btn"
                aria-label={`Delete ${rec.title}`}
                title="Move to trash"
                onClick={() => onDeleteRecording(rec.filePath)}
              >
                <Icon name="trash" />
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
