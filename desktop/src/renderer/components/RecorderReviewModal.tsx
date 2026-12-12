import React, { useCallback, useEffect, useRef, useState } from 'react'
import {
  createAudioBufferFromStem,
  createReverbImpulse,
  DEFAULT_MIX_SETTINGS,
  DEFAULT_SPEAKERS_MIX,
  startMixPlayback,
  type LiveMixHandle,
  type MixSettings,
} from '../recorder/mixEngine'
import { exportRecordedTake, type RecordedTake } from '../recorder/recorderEngine'
import { Icon } from './Icons'
import { RangeSlider } from './RangeSlider'
import { fmtSec } from './SoundStudioDock'

interface RecorderReviewModalProps {
  take: RecordedTake
  onClose: () => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error', savedPath?: string) => void
}

// Each queued job owns the take's encoded packets after review closes.
let exportQueue = Promise.resolve()

export function RecorderReviewModal({
  take,
  onClose,
  onToast,
}: RecorderReviewModalProps): React.ReactElement {
  const [mix, setMix] = useState<MixSettings>(() =>
    take.listeningMode === 'speakers' ? { ...DEFAULT_SPEAKERS_MIX } : { ...DEFAULT_MIX_SETTINGS },
  )
  const [playing, setPlaying] = useState(false)
  const [currentTime, setCurrentTime] = useState(0)
  const [exporting, setExporting] = useState(false)

  const videoRef = useRef<HTMLVideoElement | null>(null)
  const audioCtxRef = useRef<AudioContext | null>(null)
  const vocalBufRef = useRef<AudioBuffer | null>(null)
  const backingBufRef = useRef<AudioBuffer | null>(null)
  const reverbBufRef = useRef<AudioBuffer | null>(null)
  const mixHandleRef = useRef<LiveMixHandle | null>(null)
  const mixRef = useRef(mix)
  mixRef.current = mix

  // Prepare Web Audio context and decoded stem buffers once for this take
  useEffect(() => {
    const ctx = new AudioContext()
    audioCtxRef.current = ctx
    vocalBufRef.current = take.vocalStem ? createAudioBufferFromStem(ctx, take.vocalStem) : null
    backingBufRef.current = take.backingStem ? createAudioBufferFromStem(ctx, take.backingStem) : null
    reverbBufRef.current = createReverbImpulse(ctx)

    return () => {
      mixHandleRef.current?.stop()
      mixHandleRef.current = null
      void ctx.close().catch(() => {})
      audioCtxRef.current = null
    }
  }, [take])

  const stopAudio = useCallback(() => {
    mixHandleRef.current?.stop()
    mixHandleRef.current = null
  }, [])

  const startAudioAt = useCallback(async (offsetSec: number) => {
    const ctx = audioCtxRef.current
    if (!ctx) return
    stopAudio()
    if (ctx.state !== 'running') await ctx.resume()
    mixHandleRef.current = startMixPlayback(
      ctx,
      vocalBufRef.current,
      backingBufRef.current,
      mixRef.current,
      ctx.destination,
      offsetSec,
      reverbBufRef.current ?? undefined,
    )
  }, [stopAudio])

  const togglePlay = useCallback(async () => {
    const video = videoRef.current
    if (!video) return
    if (playing) {
      video.pause()
      stopAudio()
      setPlaying(false)
    } else {
      const startAt = video.currentTime >= take.durationSec - 0.15 ? 0 : video.currentTime
      video.currentTime = startAt
      await startAudioAt(startAt)
      await video.play().catch(() => {})
      setPlaying(true)
    }
  }, [playing, startAudioAt, stopAudio, take.durationSec])

  const handleSeek = useCallback((nextSec: number) => {
    const video = videoRef.current
    if (!video) return
    const clamped = Math.max(0, Math.min(take.durationSec, nextSec))
    video.currentTime = clamped
    setCurrentTime(clamped)
    if (playing) {
      void startAudioAt(clamped)
    }
  }, [playing, startAudioAt, take.durationSec])

  const updateMix = useCallback((partial: Partial<MixSettings>, restartForSync = false) => {
    const next = { ...mixRef.current, ...partial }
    mixRef.current = next
    setMix(next)
    if (playing) {
      if (restartForSync && videoRef.current) void startAudioAt(videoRef.current.currentTime)
      else mixHandleRef.current?.update(next)
    }
  }, [playing, startAudioAt])

  const handleExport = useCallback(async () => {
    if (exporting) return
    setExporting(true)
    try {
      if (playing && videoRef.current) {
        videoRef.current.pause()
        stopAudio()
        setPlaying(false)
      }
      const name = take.songTitle ? `${take.songTitle} - SingComfy` : 'singcomfy-cover'
      const recorder = window.singcomfy.recorder
      const { saveId, error } = await recorder.chooseDestination(name)
      if (error) throw new Error(error)
      if (saveId === undefined) return
      const settings = mixRef.current
      exportQueue = exportQueue.then(async () => {
        const data = await exportRecordedTake(take, settings).catch(async (err) => {
          await recorder.finishSave(saveId, null)
          throw err
        })
        const result = await recorder.finishSave(saveId, data)
        if (result.error) throw new Error(result.error)
        onToast(`Saved ${name}`, 'info', result.filePath)
      }).catch((err) => {
        onToast(`${name} · ${err instanceof Error ? err.message : 'Export failed.'}`, 'error')
      })
      onToast('Saving in the background. You can record again.', 'info')
      onClose()
    } catch (err) {
      onToast(err instanceof Error ? err.message : 'Export failed.', 'error')
    } finally {
      setExporting(false)
    }
  }, [exporting, onClose, onToast, playing, stopAudio, take])

  return (
    <div className="rec-review-backdrop" role="dialog" aria-modal="true" aria-label="Review and mix recording">
      <div className="rec-review-modal">
        <div className="rec-review-header">
          <div>
            <h2>Review &amp; Mix</h2>
            <p className="rec-review-sub">
              {take.songTitle || 'Untitled Cover'} · {fmtSec(take.durationSec)} · 1080×1920
            </p>
          </div>
          <button type="button" className="icon-btn" aria-label="Close review" onClick={onClose}>
            <Icon name="close" />
          </button>
        </div>

        <div className="rec-review-grid">
          <div className="rec-review-stage">
            <div className="rec-review-phone">
              <video
                ref={videoRef}
                src={take.previewVideoUrl}
                muted
                playsInline
                className="rec-review-video"
                onClick={() => void togglePlay()}
                onTimeUpdate={(e) => setCurrentTime(e.currentTarget.currentTime)}
                onEnded={() => {
                  stopAudio()
                  setPlaying(false)
                }}
              />
            </div>

            <div className="rec-review-transport">
              <button
                type="button"
                className="icon-btn"
                aria-label={playing ? 'Pause preview' : 'Play preview'}
                onClick={() => void togglePlay()}
              >
                <Icon name={playing ? 'pause' : 'play'} />
              </button>
              <span className="mono rec-time">{fmtSec(currentTime)}</span>
              <RangeSlider
                min={0}
                max={Math.max(0.1, take.durationSec)}
                step={0.05}
                value={currentTime}
                ariaLabel="Seek preview"
                onChange={handleSeek}
              />
              <span className="mono rec-time">{fmtSec(take.durationSec)}</span>
            </div>
          </div>

          <div className="rec-review-mixer">
            <div className="rec-mix-group">
              <div className="rec-mix-head">
                <span>Voice Volume</span>
                <span className="mono">{Math.round(mix.vocalVolume * 100)}%</span>
              </div>
              <RangeSlider
                min={0}
                max={2}
                step={0.02}
                value={mix.vocalVolume}
                ariaLabel="Voice volume"
                onChange={(v) => updateMix({ vocalVolume: v })}
              />
            </div>

            <div className="rec-mix-group">
              <div className="rec-mix-head">
                <span>Music Volume</span>
                <span className="mono">{Math.round(mix.musicVolume * 100)}%</span>
              </div>
              <RangeSlider
                min={0}
                max={2}
                step={0.02}
                value={mix.musicVolume}
                ariaLabel="Music volume"
                onChange={(v) => updateMix({ musicVolume: v })}
              />
            </div>

            {(['syncOffsetMs', 'audioOffsetMs'] as const).map((key) => {
              const vocal = key === 'syncOffsetMs'
              const label = vocal ? 'Vocal Sync' : 'Audio/Video Sync'
              const limit = vocal ? 500 : 1000
              const value = mix[key]
              const change = (ms: number) => updateMix({ [key]: Math.max(-limit, Math.min(limit, ms)) }, true)
              return (
                <div className="rec-mix-group" key={key}>
                  <div className="rec-mix-head">
                    <span>{label}</span>
                    <span className="mono">{value > 0 ? '+' : ''}{value} ms</span>
                  </div>
                  <RangeSlider min={-limit} max={limit} step={5} value={value}
                    ariaLabel={label + ' offset in milliseconds'} onChange={change} />
                  <div className="rec-nudge-row">
                    <button type="button" className="mini-chip" onClick={() => change(value - 20)}>−20 ms</button>
                    <button type="button" className="mini-chip" onClick={() => change(0)}>Reset</button>
                    <button type="button" className="mini-chip" onClick={() => change(value + 20)}>+20 ms</button>
                  </div>
                </div>
              )
            })}
            <small>Positive values delay audio. Negative values play it earlier.</small>

            <div className="rec-mix-group">
              <div className="rec-mix-head">
                <span>{mix.roomMode ? 'Room Polish (Clarity & Leveling)' : 'Vocal Polish (Reverb & Clarity)'}</span>
                <span className="mono">{Math.round(mix.vocalPolish * 100)}%</span>
              </div>
              <RangeSlider
                min={0}
                max={1}
                step={0.05}
                value={mix.vocalPolish}
                ariaLabel="Vocal polish"
                onChange={(v) => updateMix({ vocalPolish: v })}
              />
            </div>

            <div className="switch-row">
              <span>Speaker / Room Mode (no extra reverb)</span>
              <button
                type="button"
                className="switch"
                aria-label="Toggle speaker room mode"
                aria-pressed={mix.roomMode}
                onClick={() => updateMix({ roomMode: !mix.roomMode })}
              />
            </div>

            {!take.backingStem ? (
              <div className="rec-warn">
                No backing track audio was captured (the song may have been paused or CORS-blocked). Your voice is still ready to export.
              </div>
            ) : null}

            <div className="rec-review-actions">
              <button type="button" className="btn" disabled={exporting} onClick={onClose}>
                Retake
              </button>
              <button
                type="button"
                className="btn primary"
                disabled={exporting}
                onClick={() => void handleExport()}
              >
                <Icon name="download" />
                {exporting ? 'Choosing location…' : 'Save MP4'}
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}
