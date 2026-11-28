import React from 'react'
import type { QueueItem } from '@shared/types'
import { Icon } from './Icons'

interface QueueViewProps {
  queue: QueueItem[]
  onPlayItem: (item: QueueItem) => void
  onPlayNext: () => void
  onMove: (uid: string, direction: 'up' | 'down') => void
  onRemove: (uid: string) => void
  onClear: () => void
}

export function QueueView({
  queue,
  onPlayItem,
  onPlayNext,
  onMove,
  onRemove,
  onClear,
}: QueueViewProps): React.ReactElement {
  return (
    <div className="pane-inner">
      <div className="view-header">
        <h2>Up Next Queue</h2>
        <div style={{ display: 'flex', gap: 6 }}>
          <button
            type="button"
            className="btn-primary"
            disabled={queue.length === 0}
            onClick={onPlayNext}
          >
            <Icon name="next" />
            Play Next
          </button>
          <button
            type="button"
            className="btn-soft"
            disabled={queue.length === 0}
            onClick={onClear}
          >
            Clear
          </button>
        </div>
      </div>

      {queue.length === 0 ? (
        <div className="card-box">
          <p style={{ color: 'var(--muted)', fontSize: '0.82rem' }}>
            Your karaoke queue is empty. Add songs from Sing Browser, Songbook, or Local Library to
            line up your next tracks.
          </p>
        </div>
      ) : (
        <div style={{ display: 'grid', gap: 6 }}>
          {queue.map((item, idx) => (
            <div key={item.uid} className="track-item">
              <span
                className="mono"
                style={{ inlineSize: 20, textAlign: 'center', fontSize: '0.75rem', color: 'var(--subtle)' }}
              >
                {idx + 1}
              </span>
              <button
                type="button"
                className="track-hit"
                onClick={() => onPlayItem(item)}
              >
                <span className="art-thumb">
                  <Icon name={item.kind === 'web' ? 'sing' : 'music'} />
                </span>
                <span className="song-text">
                  <span className="song-name" style={{ display: 'block' }}>
                    {item.title}
                  </span>
                  <span className="song-artist" style={{ display: 'block' }}>
                    {item.subtitle}
                  </span>
                </span>
              </button>
              {item.singer ? <span className="badge">{item.singer}</span> : null}
              <span className="badge">{item.kind === 'web' ? 'Web' : 'Local'}</span>
              <button
                type="button"
                className="icon-btn"
                disabled={idx === 0}
                aria-label="Move up"
                onClick={() => onMove(item.uid, 'up')}
              >
                <Icon name="up" />
              </button>
              <button
                type="button"
                className="icon-btn"
                disabled={idx === queue.length - 1}
                aria-label="Move down"
                onClick={() => onMove(item.uid, 'down')}
              >
                <Icon name="down" />
              </button>
              <button
                type="button"
                className="icon-btn"
                aria-label="Remove from queue"
                onClick={() => onRemove(item.uid)}
              >
                <Icon name="close" />
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}
