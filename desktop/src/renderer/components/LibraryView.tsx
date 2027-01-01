import React, { useMemo, useRef, useState } from 'react'
import type { AbLoop, LocalBookmark, LocalTrack, SavedStem, SongFxMemory, StemModelStatus } from '@shared/types'
import { Icon } from './Icons'
import { LyricsPanel } from './LyricsPanel'
import { RangeSlider } from './RangeSlider'
import { fmtSec, fmtSemis } from './SoundStudioDock'

interface LibraryViewProps {
  tracks: LocalTrack[]
  watchedFolders: string[]
  memories: Record<string, SongFxMemory>
  localBookmarks: LocalBookmark[]
  savedStems: Record<string, SavedStem>
  stemModelStatus: StemModelStatus | null
  separatingTrackId: string | null
  separationProgress: { progress: number; message: string } | null
  activeTrack: LocalTrack | null
  directStreamTitle: string | null
  playing: boolean
  currentTime: number
  duration: number
  loop: AbLoop
  videoHostRef: React.RefObject<HTMLDivElement | null>
  isVideoActive: boolean
  onSelectTrack: (track: LocalTrack) => void
  onTogglePlay: () => void
  onSeek: (sec: number) => void
  onAddToQueue: (track: LocalTrack) => void
  onToggleBookmark: (track: LocalTrack) => void
  onSeparateTrack: (track: LocalTrack) => void
  onCancelSeparate: () => void
  onExportStem: (track: LocalTrack) => void
  onDeleteStem: (track: LocalTrack) => void
  isLocalActive: boolean
  vocalRemoval: number
  onSetVocalRemoval: (value: number) => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error') => void
  onOpenFiles: () => void
  onOpenDirectLink: (url: string) => void
  onAddFolder: () => void
  onRescan: () => void
  onDropFiles: (paths: string[]) => void
}

export function LibraryView({
  tracks,
  watchedFolders,
  memories,
  localBookmarks,
  savedStems,
  stemModelStatus,
  separatingTrackId,
  separationProgress,
  activeTrack,
  directStreamTitle,
  playing,
  currentTime,
  duration,
  loop,
  videoHostRef,
  isVideoActive,
  onSelectTrack,
  onTogglePlay,
  onSeek,
  onAddToQueue,
  onToggleBookmark,
  onSeparateTrack,
  onCancelSeparate,
  onExportStem,
  onDeleteStem,
  isLocalActive,
  vocalRemoval,
  onSetVocalRemoval,
  onToast,
  onOpenFiles,
  onOpenDirectLink,
  onAddFolder,
  onRescan,
  onDropFiles,
}: LibraryViewProps): React.ReactElement {
  const [filter, setFilter] = useState<'all' | 'audio' | 'video'>('all')
  const [sortBy, setSortBy] = useState<'recent' | 'title' | 'duration'>('recent')
  const [folderFilter, setFolderFilter] = useState<string>('')
  const [query, setQuery] = useState('')
  const [dragOver, setDragOver] = useState(false)
  const [linkUrl, setLinkUrl] = useState('')
  const dialogRef = useRef<HTMLDialogElement | null>(null)

  const bookmarkedIds = useMemo(() => new Set(localBookmarks.map((b) => b.trackId)), [localBookmarks])

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase()
    const list = tracks.filter((t) => {
      if (filter === 'audio' && t.isVideo) return false
      if (filter === 'video' && !t.isVideo) return false
      if (folderFilter && t.folder !== folderFilter) return false
      if (q && !`${t.title} ${t.artist} ${t.format}`.toLowerCase().includes(q)) return false
      return true
    })
    return [...list].sort((a, b) => {
      if (sortBy === 'title') return a.title.localeCompare(b.title)
      if (sortBy === 'duration') return (b.durationSec || 0) - (a.durationSec || 0)
      return (b.addedAt || 0) - (a.addedAt || 0)
    })
  }, [tracks, filter, sortBy, folderFilter, query])

  const folderName = (fullPath: string): string => {
    const normalized = fullPath.replace(/[\\/]+$/, '')
    const parts = normalized.split(/[\\/]/)
    return parts[parts.length - 1] || fullPath
  }

  const hasPlayer = activeTrack !== null || directStreamTitle !== null
  const safeDur = duration > 0 ? duration : activeTrack?.durationSec || 1
  const aPct = loop.a !== null ? (loop.a / safeDur) * 100 : null
  const bPct = loop.b !== null ? (loop.b / safeDur) * 100 : null

  return (
    <div
      className="pane-inner"
      onDragOver={(e) => {
        e.preventDefault()
        setDragOver(true)
      }}
      onDragLeave={() => setDragOver(false)}
      onDrop={(e) => {
        e.preventDefault()
        setDragOver(false)
        const files = Array.from(e.dataTransfer.files)
        const paths = files
          .map((f) => window.singcomfy.library.getPathForFile(f))
          .filter((p) => p.length > 0)
        if (paths.length > 0) onDropFiles(paths)
      }}
    >
      <div className="view-header">
        <h2>Local Library</h2>
        <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
          <button type="button" className="btn-soft" onClick={onOpenFiles}>
            <Icon name="folder" />
            Open file
          </button>
          <button
            type="button"
            className="btn-soft"
            onClick={() => dialogRef.current?.showModal()}
          >
            <Icon name="link" />
            HTTPS link
          </button>
          <button type="button" className="icon-btn bordered" onClick={onRescan} aria-label="Rescan folders" title="Rescan folders">
            <Icon name="reload" />
          </button>
        </div>
      </div>

      <div className="pill-row">
        {watchedFolders.map((dir) => (
          <button
            key={dir}
            type="button"
            className="pill"
            aria-pressed={folderFilter === dir}
            onClick={() => setFolderFilter(folderFilter === dir ? '' : dir)}
            title={dir}
          >
            <Icon name="folder" />
            {folderName(dir)}
          </button>
        ))}
        <button type="button" className="pill" onClick={onAddFolder}>
          <Icon name="plus" />
          Add folder
        </button>
      </div>

      <div className={`drop-hint${dragOver ? ' over' : ''}`}>
        <Icon name="music" />
        <span>
          Drop audio or video files (.mp3, .flac, .wav, .mp4, .webm) or folders here to play with Signalsmith DSP.
        </span>
      </div>

      <section
        className="local-video-stage"
        aria-label="Local media player"
        hidden={!hasPlayer}
      >
        <div
          ref={videoHostRef}
          style={{ display: hasPlayer && isVideoActive ? 'block' : 'none', background: '#000' }}
        />
        {hasPlayer ? (
          <div className="lib-stage-grid">
            <div className="lib-now-playing">
              <div className="lib-track-head">
                <span className="art-thumb lib-art-lg">
                  {activeTrack?.coverDataUrl ? (
                    <img src={activeTrack.coverDataUrl} alt="" />
                  ) : (
                    <Icon name={isVideoActive ? 'video' : 'music'} />
                  )}
                </span>
                <div className="song-text">
                  <div className="song-name lib-song-title">{activeTrack?.title ?? directStreamTitle}</div>
                  <div className="song-artist">
                    {activeTrack
                      ? (activeTrack.artist || 'Local file')
                      : 'Direct HTTPS Stream'}
                  </div>
                  <div className="lib-meta-pills">
                    {activeTrack ? (
                      <span className="badge mono">{activeTrack.format}</span>
                    ) : null}
                    {loop.a !== null ? (
                      <span className="badge gold mono">
                        A-B {fmtSec(loop.a)}{loop.b !== null ? ` - ${fmtSec(loop.b)}` : '...'}
                      </span>
                    ) : null}
                  </div>
                </div>
                {activeTrack ? (
                  <div className="lib-track-actions">
                    <button
                      type="button"
                      className="icon-btn bordered"
                      aria-label={bookmarkedIds.has(activeTrack.id) ? 'Remove from Songbook' : 'Save to Songbook'}
                      title={bookmarkedIds.has(activeTrack.id) ? 'Saved in Songbook' : 'Save to Songbook'}
                      onClick={() => onToggleBookmark(activeTrack)}
                      style={bookmarkedIds.has(activeTrack.id) ? { color: 'var(--gold)' } : undefined}
                    >
                      <Icon name="star" />
                    </button>
                    <button
                      type="button"
                      className="btn-soft"
                      onClick={() => onAddToQueue(activeTrack)}
                    >
                      <Icon name="plus" />
                      Queue
                    </button>
                  </div>
                ) : null}
              </div>

              <div className="seek-box">
                {aPct !== null && bPct !== null ? (
                  <span
                    className="loop-overlay"
                    style={{ left: `${aPct}%`, width: `${Math.max(1, bPct - aPct)}%` }}
                  />
                ) : null}
                {aPct !== null ? <span className="loop-pin" style={{ left: `${aPct}%` }} /> : null}
                {bPct !== null ? <span className="loop-pin" style={{ left: `${bPct}%` }} /> : null}
                <RangeSlider
                  min={0}
                  max={safeDur}
                  step={0.25}
                  value={Math.min(currentTime, safeDur)}
                  ariaLabel="Playback position"
                  ariaValueText={`${fmtSec(currentTime)} of ${fmtSec(safeDur)}`}
                  onChange={onSeek}
                />
              </div>

              <div className="lib-transport-row">
                <span className="mono lib-time">{fmtSec(currentTime)}</span>
                <div className="lib-transport-center">
                  <button
                    type="button"
                    className="mini-chip mono"
                    onClick={() => onSeek(Math.max(0, currentTime - 5))}
                  >
                    -5s
                  </button>
                  <button
                    type="button"
                    className="play-btn lib-play-btn"
                    onClick={onTogglePlay}
                    aria-label={playing ? 'Pause' : 'Play'}
                  >
                    <Icon name={playing ? 'pause' : 'play'} />
                  </button>
                  <button
                    type="button"
                    className="mini-chip mono"
                    onClick={() => onSeek(Math.min(safeDur, currentTime + 5))}
                  >
                    +5s
                  </button>
                </div>
                <span className="mono lib-time">{fmtSec(safeDur)}</span>
              </div>

              {activeTrack ? (
                <div className="lib-stem-card">
                  {savedStems[activeTrack.id] ? (
                    <>
                      <div className="lib-stem-head">
                        <span className="badge lib-stem-ready">
                          AI Stem Ready · {(savedStems[activeTrack.id].sizeBytes / 1_000_000).toFixed(1)} MB
                        </span>
                        <div className="lib-stem-utils">
                          <button type="button" className="mini-chip" onClick={() => onExportStem(activeTrack)}>
                            Export
                          </button>
                          <button type="button" className="mini-chip lib-stem-del" onClick={() => onDeleteStem(activeTrack)}>
                            Delete
                          </button>
                        </div>
                      </div>
                      <div className="lib-stem-toggle" role="group" aria-label="AI stem playback mode">
                        <button
                          type="button"
                          className={isLocalActive && vocalRemoval >= 0.99 ? 'active' : ''}
                          aria-pressed={isLocalActive && vocalRemoval >= 0.99}
                          disabled={!isLocalActive}
                          title={isLocalActive ? undefined : 'Play this track first to switch between original and instrumental'}
                          onClick={() => onSetVocalRemoval(1)}
                        >
                          Play Instrumental
                        </button>
                        <button
                          type="button"
                          className={isLocalActive && vocalRemoval < 0.99 ? 'active' : ''}
                          aria-pressed={isLocalActive && vocalRemoval < 0.99}
                          disabled={!isLocalActive}
                          title={isLocalActive ? undefined : 'Play this track first to switch between original and instrumental'}
                          onClick={() => onSetVocalRemoval(0)}
                        >
                          {isLocalActive && vocalRemoval > 0.01 && vocalRemoval < 0.99
                            ? `Guide Vocal (${Math.round((1 - vocalRemoval) * 100)}%)`
                            : 'Play Original'}
                        </button>
                      </div>
                    </>
                  ) : separatingTrackId === activeTrack.id || stemModelStatus?.downloading ? (
                    <div className="lib-stem-head">
                      <span className="lib-stem-progress">
                        {stemModelStatus?.downloading
                          ? `Downloading AI model (${(stemModelStatus.bytesDownloaded / 1_000_000).toFixed(1)} / ${(stemModelStatus.totalBytes / 1_000_000).toFixed(1)} MB)...`
                          : separationProgress?.message || 'Separating vocals...'}
                      </span>
                      <button type="button" className="mini-chip" onClick={onCancelSeparate}>
                        Cancel
                      </button>
                    </div>
                  ) : (
                    <div className="lib-stem-head">
                      <span className="lib-stem-hint">
                        {stemModelStatus?.downloaded ? 'Offline AI model ready' : 'First run downloads ~67 MB model'}
                      </span>
                      <button
                        type="button"
                        className="btn-soft"
                        disabled={Boolean(separatingTrackId)}
                        onClick={() => onSeparateTrack(activeTrack)}
                      >
                        AI Separate Vocals
                      </button>
                    </div>
                  )}
                </div>
              ) : null}
            </div>

            {activeTrack ? (
              <div className="lib-lyrics-col">
                <LyricsPanel
                  track={activeTrack}
                  currentTime={currentTime}
                  onSeek={onSeek}
                  onToast={onToast}
                />
              </div>
            ) : null}
          </div>
        ) : null}
      </section>

      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
        <div className="pill-row">
          {(['all', 'audio', 'video'] as const).map((kind) => (
            <button
              key={kind}
              type="button"
              className="pill"
              aria-pressed={filter === kind}
              onClick={() => setFilter(kind)}
            >
              {kind === 'all' ? 'All' : kind === 'audio' ? 'Audio' : 'Video'}
            </button>
          ))}
        </div>
        <input
          type="search"
          className="search-input"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          placeholder="Filter library by title, artist, or format…"
          aria-label="Filter local library"
        />
        <select
          className="sc-select"
          value={sortBy}
          onChange={(e) => setSortBy(e.target.value as 'recent' | 'title' | 'duration')}
          aria-label="Sort library"
          style={{ width: 'auto', minWidth: 118 }}
        >
          <option value="recent">Sort: Recent</option>
          <option value="title">Sort: Title</option>
          <option value="duration">Sort: Duration</option>
        </select>
      </div>

      <div style={{ display: 'grid', gap: 6 }}>
        {filtered.length === 0 ? (
          <div className="card-box">
            <p style={{ color: 'var(--muted)', fontSize: '0.8rem' }}>
              {tracks.length === 0
                ? 'No audio or video files found yet. Add a watched folder or drop files here.'
                : 'No tracks match your filter.'}
            </p>
          </div>
        ) : (
          filtered.map((track) => {
            const mem = memories[track.id]
            const isActive = activeTrack?.id === track.id
            return (
              <div key={track.id} className={`track-item${isActive ? ' current' : ''}`}>
                <button
                  type="button"
                  className="track-hit"
                  onClick={() => onSelectTrack(track)}
                >
                  <span className="art-thumb">
                    {track.coverDataUrl ? (
                      <img src={track.coverDataUrl} alt="" />
                    ) : (
                      <Icon name={track.isVideo ? 'video' : 'music'} />
                    )}
                  </span>
                  <span className="song-text">
                    <span className="song-name" style={{ display: 'block' }}>
                      {track.title}
                    </span>
                    <span className="song-artist" style={{ display: 'block' }}>
                      {track.artist || folderName(track.folder)}
                    </span>
                  </span>
                </button>
                <span className="badge">{track.format}</span>
                {track.durationSec > 0 ? (
                  <span className="mono" style={{ fontSize: '0.72rem', color: 'var(--subtle)' }}>
                    {fmtSec(track.durationSec)}
                  </span>
                ) : null}
                {mem && Math.abs(mem.pitchSemitones) > 0.01 ? (
                  <span className="badge key mono">{fmtSemis(mem.pitchSemitones)}</span>
                ) : null}
                {mem && mem.vocalRemoval >= 0.05 ? (
                  <span className="badge mono">Vocal {Math.round(mem.vocalRemoval * 100)}%</span>
                ) : null}
                <button
                  type="button"
                  className="icon-btn"
                  aria-label={bookmarkedIds.has(track.id) ? `Remove ${track.title} from Songbook` : `Save ${track.title} to Songbook`}
                  title={bookmarkedIds.has(track.id) ? 'Saved in Songbook' : 'Save to Songbook'}
                  onClick={() => onToggleBookmark(track)}
                  style={bookmarkedIds.has(track.id) ? { color: 'var(--gold)' } : undefined}
                >
                  <Icon name="star" />
                </button>
                <button
                  type="button"
                  className="icon-btn"
                  aria-label={`Add ${track.title} to queue`}
                  title="Add to Queue"
                  onClick={() => onAddToQueue(track)}
                >
                  <Icon name="plus" />
                </button>
              </div>
            )
          })
        )}
      </div>

      <dialog ref={dialogRef} className="sc-dialog">
        <form
          style={{ display: 'grid', gap: 12 }}
          onSubmit={(e) => {
            e.preventDefault()
            const trimmed = linkUrl.trim()
            if (!trimmed) return
            onOpenDirectLink(trimmed)
            setLinkUrl('')
            dialogRef.current?.close()
          }}
        >
          <h3 style={{ fontSize: '0.95rem' }}>Open HTTPS Media Link</h3>
          <p style={{ fontSize: '0.76rem', color: 'var(--muted)' }}>
            Direct audio/video streams (.mp3, .flac, .mp4, .m3u8) play through Signalsmith DSP.
            Websites open in Sing Browser.
          </p>
          <input
            type="url"
            className="search-input"
            value={linkUrl}
            onChange={(e) => setLinkUrl(e.target.value)}
            placeholder="https://example.com/backing-track.mp3"
            required
          />
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <button
              type="button"
              className="btn-soft"
              onClick={() => dialogRef.current?.close()}
            >
              Cancel
            </button>
            <button type="submit" className="btn-primary">
              Open
            </button>
          </div>
        </form>
      </dialog>
    </div>
  )
}
