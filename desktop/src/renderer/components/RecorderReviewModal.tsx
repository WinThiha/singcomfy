import React, { useCallback, useEffect, useRef, useState } from 'react'
import {
  createAudioBufferFromStem,
  createReverbImpulse,
  preset,
  startMixPlayback,
  type LiveMixHandle,
  type MixSettings,
} from '../recorder/mixEngine'
import { exportRecordedTake, type RecordedTake } from '../recorder/recorderEngine'
import { StudioMixer, StemTimeline, useLevels } from './StudioMixer'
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
  const levels = useLevels(take)
  const [mix, setMix] = useState<MixSettings>(() => {
    const initial = preset(take.style ?? 'Natural', take.listeningMode)
    if (take.checkedLevel !== undefined) initial.vocalVolume = take.checkedLevel
    return initial
  })
  const [original, setOriginal] = useState(false)
  const [loop, setLoop] = useState(false)
  const [playing, setPlaying] = useState(false)
  const [currentTime, setCurrentTime] = useState(0)
  const [exporting, setExporting] = useState(false)

  const videoRef = useRef<HTMLVideoElement | null>(null)
  const audioCtxRef = useRef<AudioContext | null>(null)
  const vocalBufRef = useRef<AudioBuffer | null>(null)
  const backingBufRef = useRef<AudioBuffer | null>(null)
  const reverbBufRef = useRef<AudioBuffer | null>(null)
  const mixHandleRef = useRef<LiveMixHandle | null>(null)
  const audioStartRef = useRef(0)
  const mixRef = useRef(mix)
  const audition = useRef(mix)
  const compare = () => {
    audition.current = original ? mix : preset('Raw', take.listeningMode)
    setOriginal(!original)
    stopAudio()
    syncAudio()
  }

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

  const syncAudio = useCallback(() => {
    const ctx = audioCtxRef.current
    const video = videoRef.current
    if (!ctx || ctx.state !== 'running' || !video || video.paused || video.ended ||
        video.seeking || video.readyState < HTMLMediaElement.HAVE_FUTURE_DATA) return
    // Seek completion and playback can both fire for the same frame.
    const offsetSec = video.currentTime
    const start = ctx.currentTime - offsetSec
    if (mixHandleRef.current && Math.abs(start - audioStartRef.current) < 0.08) return
    stopAudio()
    audioStartRef.current = start
    mixHandleRef.current = startMixPlayback(
      ctx,
      vocalBufRef.current,
      backingBufRef.current,
      audition.current,
      ctx.destination,
      offsetSec,
      reverbBufRef.current ?? undefined,
      undefined, levels.voice.curve,
    )
  }, [stopAudio, levels.voice.curve])

  const togglePlay = useCallback(async () => {
    const video = videoRef.current
    if (!video) return
    if (!video.paused) {
      video.pause()
      stopAudio()
      setPlaying(false)
    } else {
      if (video.ended || video.currentTime >= take.durationSec - 0.15) video.currentTime = 0
      try {
        await Promise.all([audioCtxRef.current?.resume(), video.play()])
        syncAudio()
      } catch (error) {
        if (video !== videoRef.current || (error instanceof DOMException && error.name === 'AbortError')) return
        video.pause()
        stopAudio()
        setPlaying(false)
        onToast('Could not play the recording preview.', 'error')
      }
    }
  }, [onToast, syncAudio, stopAudio, take.durationSec])

  const handleSeek = useCallback((nextSec: number) => {
    const video = videoRef.current
    if (!video) return
    const clamped = Math.max(0, Math.min(take.durationSec, nextSec))
    if (video.currentTime === clamped) return
    stopAudio()
    video.currentTime = clamped
    setCurrentTime(clamped)
  }, [stopAudio, take.durationSec])

  const updateMix = useCallback((partial: Partial<MixSettings>, restartForSync = false) => {
    const next = { ...mixRef.current, ...partial }
    mixRef.current = next
    const comparing = audition.current !== mix
    audition.current = next
    setOriginal(false)
    setMix(next)
    if (playing) {
      if (restartForSync || comparing) {
        stopAudio()
        syncAudio()
      } else mixHandleRef.current?.update(next)
    }
  }, [mix, playing, stopAudio, syncAudio])

  const handleExport = useCallback(async () => {
    if (exporting) return
    setExporting(true)
    try {
      if (videoRef.current) {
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
        const data = await exportRecordedTake(take, settings, levels.voice.curve).catch(async (err) => {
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
  }, [exporting, onClose, onToast, stopAudio, take, levels.voice.curve])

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
                loop={loop}
                playsInline
                className="rec-review-video"
                onClick={() => void togglePlay()}
                onPlay={() => setPlaying(true)}
                onPlaying={syncAudio}
                onSeeking={stopAudio}
                onSeeked={syncAudio}
                onWaiting={stopAudio}
                onPause={() => {
                  stopAudio()
                  setPlaying(false)
                }}
                onTimeUpdate={(e) => {
                  setCurrentTime(e.currentTarget.currentTime)
                  syncAudio()
                }}
                onEnded={() => {
                  stopAudio()
                  setPlaying(false)
                }}
              />
            </div>

            <StemTimeline levels={levels} mix={audition.current} durationSec={take.durationSec}
              progress={Math.min(1, currentTime / take.durationSec)}
              seek={fraction => handleSeek(fraction * take.durationSec)} />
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
            <div className="rec-nudge-row">
              <button className="mini-chip" onClick={() => handleSeek((videoRef.current?.currentTime ?? 0) - 5)}>−5s</button>
              <button className="mini-chip" aria-pressed={loop} onClick={() => setLoop(!loop)}>Loop take</button>
              <button className="mini-chip" onClick={() => handleSeek((videoRef.current?.currentTime ?? 0) + 5)}>+5s</button>
            </div>
          </div>

          <div className="rec-review-mixer">
            <StudioMixer take={take} levels={levels} mix={mix} change={updateMix} original={original} compare={compare} />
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
