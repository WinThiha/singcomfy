import React from 'react'
import type { SongFxMemory, WebBookmark } from '@shared/types'
import { Icon } from './Icons'
import { fmtSemis } from './SoundStudioDock'

interface SongbookViewProps {
  bookmarks: WebBookmark[]
  memories: Record<string, SongFxMemory>
  onOpenBookmark: (url: string) => void
  onRemoveBookmark: (url: string) => void
  onAddToQueue: (bookmark: WebBookmark) => void
  onExportJson: () => void
  onImportJson: () => void
}

export function SongbookView({
  bookmarks,
  memories,
  onOpenBookmark,
  onRemoveBookmark,
  onAddToQueue,
  onExportJson,
  onImportJson,
}: SongbookViewProps): React.ReactElement {
  return (
    <div className="pane-inner">
      <div className="view-header">
        <h2>Songbook</h2>
        <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
          <span className="badge">{bookmarks.length} saved</span>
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

      {bookmarks.length === 0 ? (
        <div className="card-box">
          <p style={{ color: 'var(--muted)', fontSize: '0.82rem' }}>
            Click the star icon in the top bar while browsing any YouTube or web karaoke song to
            save it here along with its remembered key, tempo, and vocal removal settings.
          </p>
        </div>
      ) : (
        <div style={{ display: 'grid', gap: 6 }}>
          {bookmarks.map((b) => {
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
      )}
    </div>
  )
}
