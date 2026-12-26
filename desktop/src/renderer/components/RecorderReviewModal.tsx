import React, { useCallback, useEffect, useRef, useState } from 'react'
import {
  createAudioBufferFromStem,
  createReverbBank,
  preset,
  startMixPlayback,
  type LiveMixHandle,
  type MixSettings,
  type ReverbBank,
} from '../recorder/mixEngine'
import { applyCustomPreset, suggest } from '../recorder/smartMix'
import { findCustomPreset, isBuiltInStyle, isCustomStyle } from '../recorder/mixPresets'
import { exportRecordedTake, type RecordedTake } from '../recorder/recorderEngine'
import { cameraTiming } from '../recorder/profiles'
import { StudioMixer, StemTimeline, useLevels } from './StudioMixer'
import { Icon } from './Icons'
import { RangeSlider } from './RangeSlider'
import { fmtSec } from './SoundStudioDock'

interface RecorderReviewModalProps {
  checkResult?: (mix: MixSettings) => void
  take: RecordedTake
  onClose: () => void
  onToast: (message: string, tone?: 'info' | 'warning' | 'error', savedPath?: string) => void
}

// Each queued job owns the take's encoded packets after review closes.
let exportQueue = Promise.resolve()

export function RecorderReviewModal({
  take,
  checkResult,
  onClose,
  onToast,
}: RecorderReviewModalProps): React.ReactElement {
  const levels = useLevels(take)
  const resolvedSelection = (() => {
    const raw = take.style ?? 'Studio Pop'
    if (isCustomStyle(raw)) return findCustomPreset(raw) ? raw : 'Studio Pop'
    return isBuiltInStyle(raw) ? raw : 'Studio Pop'
  })()
  const [initialAutoApplied] = useState(() => !checkResult && resolvedSelection !== 'Raw' && levels.voice.active > -52)
  const [mix, setMix] = useState<MixSettings>(() => {
    const profile = take.setup?.profile
    const camera = take.setup?.camera
    const syncOffsetMs = profile?.vocal?.ms ?? (
      !checkResult && resolvedSelection !== 'Raw' && take.listeningMode === 'headphones' && levels.sync != null
        ? levels.sync
        : 0
    )
    const audioOffsetMs = cameraTiming(profile, camera)?.ms ?? 0

    if (!checkResult && resolvedSelection !== 'Raw' && levels.voice.active > -52) {
      const custom = findCustomPreset(resolvedSelection)
      const auto = custom
        ? applyCustomPreset(custom, take.listeningMode, levels.voice, levels.music, undefined, syncOffsetMs)
        : suggest(
            isBuiltInStyle(resolvedSelection) ? resolvedSelection : 'Studio Pop',
            take.listeningMode,
            levels.voice,
            levels.music,
            undefined,
            syncOffsetMs,
          )
      auto.syncOffsetMs = syncOffsetMs
      auto.audioOffsetMs = audioOffsetMs
      return auto
    }
    const initial = preset(isBuiltInStyle(resolvedSelection) ? resolvedSelection : 'Raw', take.listeningMode)
    if (take.checkedLevel !== undefined && checkResult === undefined) initial.vocalVolume = take.checkedLevel
    initial.syncOffsetMs = syncOffsetMs
    initial.audioOffsetMs = audioOffsetMs
    return initial
  })
  const [original, setOriginal] = useState(false)
  const [loop, setLoop] = useState(!!checkResult)
  const [playing, setPlaying] = useState(false)
  const [currentTime, setCurrentTime] = useState(0)
  const [exporting, setExporting] = useState(false)

  const videoRef = useRef<HTMLVideoElement | null>(null)
  const audioCtxRef = useRef<AudioContext | null>(null)
  const vocalBufRef = useRef<AudioBuffer | null>(null)
  const backingBufRef = useRef<AudioBuffer | null>(null)
  const reverbBankRef = useRef<ReverbBank | null>(null)
  const mixHandleRef = useRef<LiveMixHandle | null>(null)
  const speed = useRef(1)
  const [slow, setSlow] = useState(false)
  const generation = useRef(0)
  const requested = useRef(false)
  const audioStartRef = useRef(0)
  const mixRef = useRef(mix)
  const audition = useRef(mix)

  // Prepare Web Audio context, decoded stem buffers, and studio reverb bank once for this take
  useEffect(() => {
    const ctx = new AudioContext()
    audioCtxRef.current = ctx
    vocalBufRef.current = take.vocalStem ? createAudioBufferFromStem(ctx, take.vocalStem) : null
    backingBufRef.current = take.backingStem ? createAudioBufferFromStem(ctx, take.backingStem) : null
    reverbBankRef.current = createReverbBank(ctx)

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
    if (videoRef.current) videoRef.current.playbackRate = 1
  }, [])

  const syncAudio = useCallback(() => {
    const ctx = audioCtxRef.current
    const video = videoRef.current
    if (!ctx || ctx.state !== 'running' || !video || video.paused || video.ended ||
        video.seeking || video.readyState < HTMLMediaElement.HAVE_FUTURE_DATA) return
    if (mixHandleRef.current || !requested.current) return
    const offsetSec = video.currentTime
    const start = ctx.currentTime - offsetSec / speed.current
    audioStartRef.current = start
    mixHandleRef.current = startMixPlayback(
      ctx,
      vocalBufRef.current,
      backingBufRef.current,
      audition.current,
      ctx.destination,
      offsetSec,
      reverbBankRef.current ?? undefined,
      undefined,
      levels.voice.curve,
      speed.current,
    )
  }, [levels.voice.curve])

  const compare = useCallback(() => {
    const nextOriginal = !original
    audition.current = nextOriginal
      ? {
          ...preset('Raw', take.listeningMode),
          syncOffsetMs: mixRef.current.syncOffsetMs,
          audioOffsetMs: mixRef.current.audioOffsetMs,
        }
      : mixRef.current
    setOriginal(nextOriginal)
    stopAudio()
    syncAudio()
  }, [original, stopAudio, syncAudio, take.listeningMode])

  const transport = useCallback(async (target: number, resume: boolean) => {
    const video = videoRef.current
    const ctx = audioCtxRef.current
    if (!video || !ctx) return
    const id = ++generation.current
    requested.current = resume
    video.pause()
    stopAudio()
    setPlaying(resume)
    const time = Math.max(0, Math.min(take.durationSec, target))
    setCurrentTime(time)
    try {
      if (resume) await ctx.resume()
      if (generation.current !== id) return
      video.currentTime = time
      while (video.seeking || video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA) {
        await new Promise(requestAnimationFrame)
        if (generation.current !== id || video !== videoRef.current) return
        if (video.error) throw video.error
      }
      video.playbackRate = speed.current
      if (resume) await video.play()
    } catch {
      if (generation.current !== id) return
      requested.current = false
      setPlaying(false)
      onToast('Could not play the recording preview.', 'error')
    }
  }, [stopAudio, take.durationSec, onToast])

  const togglePlay = () => {
    const resume = !requested.current
    void transport(resume && currentTime >= take.durationSec - .15 ? 0 : currentTime, resume)
  }
  const handleSeek = (time: number) => void transport(time, requested.current)

  useEffect(() => {
    if (!playing) return
    let frame = 0
    const tick = () => {
      const ctx = audioCtxRef.current
      const video = videoRef.current
      if (ctx && video && mixHandleRef.current && !video.seeking && !video.paused) {
        const output = ctx.getOutputTimestamp().contextTime ?? ctx.currentTime
        const position = Math.max(0, (output - audioStartRef.current) * speed.current)
        const drift = video.currentTime - position
        setCurrentTime(position)
        if (Math.abs(drift) > .18 && position > 0 && output > 0) void transport(position, true)
        else video.playbackRate = speed.current * Math.max(.93, Math.min(1.07, 1 - drift))
      }
      frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [playing, transport])

  const updateMix = useCallback((partial: Partial<MixSettings>, restartForSync = false) => {
    const next = { ...mixRef.current, ...partial }
    mixRef.current = next
    const comparing = audition.current !== mixRef.current && original
    audition.current = next
    setOriginal(false)
    setMix(next)
    if (playing) {
      if (restartForSync || comparing) {
        stopAudio()
        syncAudio()
      } else {
        mixHandleRef.current?.update(next)
      }
    }
  }, [original, playing, stopAudio, syncAudio])

  const handleExport = useCallback(async () => {
    if (exporting) return
    setExporting(true)
    try {
      if (videoRef.current) {
        generation.current++
        requested.current = false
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
                playsInline
                className="rec-review-video"
                onClick={() => void togglePlay()}
                onPlay={() => setPlaying(true)}
                onPlaying={syncAudio}
                onSeeking={stopAudio}
                onSeeked={syncAudio}
                onWaiting={stopAudio}
                onPause={stopAudio}
                onEnded={() => void transport(0, loop)}
              />
            </div>

            <StemTimeline
              levels={levels}
              mix={audition.current}
              durationSec={take.durationSec}
              progress={Math.min(1, currentTime / take.durationSec)}
              seek={(fraction) => handleSeek(fraction * take.durationSec)}
            />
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
              <button className="mini-chip" onClick={() => handleSeek(currentTime - 5)}>−5s</button>
              <button className="mini-chip" aria-pressed={loop} onClick={() => setLoop(!loop)}>Loop take</button>
              <button className="mini-chip" onClick={() => handleSeek(currentTime + 5)}>+5s</button>
            </div>
          </div>

          <div className="rec-review-mixer">
            {checkResult ? <>
              <strong>{take.songTitle} · Adjust manually</strong>
              {take.setup?.camera && <button className="mini-chip" onClick={() => {
                speed.current = slow ? 1 : .5
                setSlow(!slow)
                handleSeek(currentTime)
              }}>{slow ? 'Normal speed' : 'Slow motion'}</button>}
              {(['syncOffsetMs', 'audioOffsetMs'] as const).map(k => (k === 'audioOffsetMs' && !take.setup?.camera) || (k === 'syncOffsetMs' && !take.backingStem) ? null :
                <label key={k}>{k === 'syncOffsetMs' ? 'Vocal sync' : 'Audio/video sync'} · {mix[k]} ms
                  <RangeSlider ariaLabel={k} min={-1000} max={1000} value={mix[k]} onChange={v => updateMix({ [k]: v }, true)} />
                </label>)}
              <button className="btn primary" onClick={() => checkResult(mix)}>Use timing</button>
              <button className="mini-chip" onClick={onClose}>Retry</button>
            </> : <>
              <StudioMixer
                take={take}
                levels={levels}
                mix={mix}
                change={updateMix}
                original={original}
                compare={compare}
                autoApplied={initialAutoApplied}
              />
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
            </>}
          </div>
        </div>
      </div>
    </div>
  )
}
