import React, { useEffect, useRef, useState } from 'react'
import { beats, manualBeats, reference, REFERENCE_DURATION_MS, residual } from '../recorder/calibration'
import { cameraTiming, newProfile, profiles, save, write, type Profile, type Route, type Timing } from '../recorder/profiles'
import type { ListeningMode } from '../recorder/mixEngine'
import type { RecordedTake, RecorderSession } from '../recorder/recorderEngine'
import { Icon } from './Icons'
import { RecorderReviewModal } from './RecorderReviewModal'

interface Props {
  open: boolean
  onClose: () => void
  route: Route
  camera?: string
  mode: ListeningMode
  setMode: (mode: ListeningMode) => void
  session: (video: boolean, mode: ListeningMode) => RecorderSession
  begin: () => void
  end: () => void
}

const STEP_LABELS = ['Choose device', 'Check audio', 'Check camera', 'Try together', 'Save profile']

export function ProfileSetup({ open, onClose, route, camera, mode, setMode, session, begin, end }: Props) {
  const data = profiles()
  const matches = data.rows.filter(p => p.route.key === route.key)
  const chosen = data.rows.find(p => p.id === data.selected)
  const first = !data.rows.length
  const [draft, edit] = useState<Profile>()
  const [video, setVideo] = useState(!!camera)
  const [step, go] = useState(0)
  const [error, warn] = useState('')
  const [busy, running] = useState(false)
  const [elapsedMs, setElapsedMs] = useState(0)
  const [activeBeats, setActiveBeats] = useState<number[]>(beats)
  const [camPhase, setCamPhase] = useState<'ready' | 'countdown' | 'clap' | 'pause' | 'checking'>('ready')
  const [camCue, setCamCue] = useState(0)
  const [clip, replay] = useState<RecordedTake>()
  const active = useRef<RecorderSession | undefined>(undefined)
  const key = video ? camera : undefined
  const initialCamera = useRef(camera)

  useEffect(() => {
    window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: Boolean(open || clip) }))
    return () => { window.dispatchEvent(new CustomEvent('singcomfy:modal-open', { detail: false })) }
  }, [open, clip])

  useEffect(() => () => { if (clip) URL.revokeObjectURL(clip.previewVideoUrl) }, [clip])
  useEffect(() => () => { end(); active.current?.cancel(); active.current = undefined }, [])

  function cancelDraft() {
    end()
    active.current?.cancel()
    active.current = undefined
    running(false)
    replay(undefined)
    edit(undefined)
    warn('')
  }

  function closeModal() {
    cancelDraft()
    onClose()
  }

  useEffect(() => {
    if (!open && draft) cancelDraft()
  }, [open])

  useEffect(() => {
    if (draft && draft.route.key !== route.key) {
      if (!draft.revision && !busy && !clip && step <= 1 && !draft.vocal) {
        edit({ ...draft, route, name: draft.name === draft.route.output ? route.output : draft.name })
        return
      }
      cancelDraft()
      warn('Audio device changed. Restart setup.')
    }
  }, [route.key])

  useEffect(() => {
    if (!draft || !video || initialCamera.current === camera) return
    if (busy || clip || step > 2) {
      cancelDraft()
      warn('Camera settings changed. Restart setup.')
    } else initialCamera.current = camera
  }, [camera])

  function start(p = newProfile(route, mode)) {
    begin()
    initialCamera.current = camera
    edit(p)
    go(0)
    warn('')
    setVideo(!!camera)
  }

  function commit(action: () => void, closeAfter = false) {
    try {
      action()
      cancelDraft()
      if (closeAfter) onClose()
    } catch {
      warn('Could not save. Retry or reopen your profile.')
    }
  }

  function advance() {
    replay(undefined)
    go(step === 1 && !key ? 3 : step + 1)
    warn('')
  }

  async function check(p: Profile, manual: boolean) {
    warn('')
    running(true)
    const useVideo = !!key && step !== 1
    const sleep = (ms: number) => new Promise(resolve => setTimeout(resolve, ms))
    let take: RecordedTake | undefined
    try {
      const capture = session(useVideo, p.mode)
      active.current = capture
      const frames: [number, HTMLCanvasElement][] = []
      if (step === 2) {
        setCamPhase('countdown')
        for (let count = 3; count >= 1; count--) {
          if (capture !== active.current) return
          setCamCue(count)
          await sleep(1000)
        }
        if (capture !== active.current) return
        capture.onCheckFrame = (time, image) => {
          if (frames.length >= 180) return
          const small = document.createElement('canvas')
          small.width = 180
          small.height = 320
          small.getContext('2d')!.drawImage(image, 0, 0, 180, 320)
          frames.push([time, small])
        }
      }
      await capture.start()
      if (capture !== active.current) { capture.cancel(); return }
      let origin = 0
      if (step === 2) {
        await sleep(250)
        for (let number = 1; number <= 3; number++) {
          if (capture !== active.current) return
          setCamCue(number)
          setCamPhase('clap')
          await sleep(900)
          if (capture !== active.current) return
          setCamPhase('pause')
          await sleep(750)
        }
        if (capture !== active.current) return
        setCamPhase('checking')
      } else {
        const beatList = manual || step === 3 ? manualBeats : beats
        setActiveBeats(beatList)
        setElapsedMs(0)
        origin = await capture.playReference(reference(beatList), time => setElapsedMs(time))
      }
      if (capture !== active.current) return
      take = await capture.stop()
      if (capture !== active.current) return
      if (!take.vocalStem || !take.vocalStem.left.some(x => Math.abs(x) > .003)) throw Error('No clear microphone signal. Retry or skip.')
      if (step === 1 && !manual) {
        const ms = residual(take.vocalStem, origin)
        if (ms === undefined) throw Error('The sounds were faint or inconsistent. Retry, adjust manually or skip.')
        edit({ ...p, vocal: { ms, automatic: true } })
        advance()
      } else {
        if (step === 2 && key) {
          const mic = take.vocalStem
          const offset = await import('../recorder/clapCheck').then(module =>
            module.checkHands(frames, mic, p.vocal?.ms ?? 0, () => capture === active.current)).catch(() => undefined)
          if (capture !== active.current) return
          if (offset !== undefined) p = { ...p, cameras: { ...p.cameras, [key]: { ms: offset, automatic: true } } }
          take.songTitle = offset === undefined ? 'Claps unclear · Adjust manually' : 'Camera checked automatically'
        }
        replay({ ...take, style: 'Raw', setup: { profile: p, camera: useVideo ? key : undefined, changed: false } })
        take = undefined
      }
    } catch (e) {
      active.current?.cancel()
      warn(e instanceof Error ? e.message : 'Check failed. Retry or skip.')
    } finally {
      if (take) URL.revokeObjectURL(take.previewVideoUrl)
      setCamPhase('ready')
      running(false)
      active.current = undefined
    }
  }

  function status(value?: Timing) {
    if (!value) return 'Unchecked'
    const ms = `${value.ms > 0 ? '+' : ''}${Math.round(value.ms)} ms`
    return `${ms} · ${value.automatic ? 'Auto' : 'Manual'}`
  }

  const modes = (value: ListeningMode, select: Props['setMode']) => (
    <div className="seg seg-two">
      {(['headphones', 'speakers'] as const).map(m => (
        <button key={m} type="button" aria-pressed={m === value} onClick={() => select(m)}>
          {m === 'headphones' ? 'Headphones' : 'Speakers'}
        </button>
      ))}
    </div>
  )

  if (clip && draft) {
    return (
      <RecorderReviewModal
        take={clip}
        onClose={() => replay(undefined)}
        onToast={warn}
        checkResult={mix => {
          const next = { ...draft }
          if (step === 1 || mix.syncOffsetMs !== (draft.vocal?.ms ?? 0)) next.vocal = { ms: mix.syncOffsetMs }
          if (key && (step === 2 || mix.audioOffsetMs !== (cameraTiming(draft, key)?.ms ?? 0))) {
            next.cameras = {
              ...draft.cameras,
              [key]: {
                ms: mix.audioOffsetMs,
                automatic:
                  clip.songTitle === 'Camera checked automatically' &&
                  mix.audioOffsetMs === cameraTiming(clip.setup?.profile, key)?.ms &&
                  mix.syncOffsetMs === (draft.vocal?.ms ?? 0),
              },
            }
          }
          edit(next)
          advance()
        }}
      />
    )
  }

  if (!open) return null

  return (
    <div
      className="rec-review-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label="Device profiles and timing calibration"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget && !busy) closeModal()
      }}
    >
      <div className="profile-modal">
        <div className="profile-modal-head">
          <div>
            <h3>Device Profiles &amp; Timing Calibration</h3>
            <p className="profile-modal-route">
              Active hardware: <span>{route.output}</span> · <span>{route.mic}</span>
            </p>
          </div>
          <button
            type="button"
            className="icon-btn bordered"
            disabled={busy}
            onClick={closeModal}
            aria-label="Close device profile setup"
          >
            <Icon name="close" />
          </button>
        </div>

        <div className="profile-modal-body">
          <div className="profile-modal-left">
            <div className="profile-col-head">
              <span className="rack-label">Saved Profiles</span>
              <button
                type="button"
                className="btn-primary"
                disabled={busy}
                onClick={() => start()}
              >
                <Icon name="plus" />
                {first ? 'Create profile' : 'New'}
              </button>
            </div>

            <div className="profile-list">
              {data.rows.map(p => {
                const isSelected = chosen?.id === p.id
                const camTiming = cameraTiming(p, camera)
                return (
                  <div key={p.id} className={`profile-row${isSelected ? ' active' : ''}`}>
                    <button
                      type="button"
                      className="profile-row-main"
                      disabled={busy}
                      onClick={() => commit(() => write({ ...data, selected: p.id }))}
                    >
                      <span className="profile-row-name">{p.name}</span>
                      <span className="profile-row-meta mono">
                        {p.mode === 'headphones' ? 'Headphones' : 'Speakers'} · Vocal {status(p.vocal)}
                        {camera ? ` · Cam ${status(camTiming)}` : ''}
                      </span>
                    </button>
                    <div className="profile-row-actions">
                      <button
                        type="button"
                        className="mini-chip"
                        disabled={busy}
                        onClick={() => start(p)}
                      >
                        Edit &amp; check
                      </button>
                      <button
                        type="button"
                        className="icon-btn"
                        disabled={busy}
                        aria-label={`Remove ${p.name}`}
                        title="Remove profile"
                        onClick={() => {
                          if (window.confirm('Remove ' + p.name + '?')) {
                            commit(() => write({ ...data, rows: data.rows.filter(row => row !== p) }))
                          }
                        }}
                      >
                        <Icon name="trash" />
                      </button>
                    </div>
                  </div>
                )
              })}

              <div className={`profile-row quick-mode${!chosen ? ' active' : ''}`}>
                <div className="profile-row-main" style={{ cursor: 'default' }}>
                  <span className="profile-row-name">No profile (Quick mode)</span>
                  <span className="profile-row-meta">Choose listening mode manually without saved offsets</span>
                </div>
                {modes(mode, m => commit(() => { write({ ...data, selected: undefined }); setMode(m) }))}
              </div>
            </div>
          </div>

          <div className="profile-modal-right">
            {error ? <div className="rec-warn" role="alert">{error}</div> : null}

            {!draft ? (
              <div className="profile-overview">
                {chosen ? (
                  <>
                    <div className="profile-overview-top">
                      <span className="badge green">Active Profile</span>
                      <h4>{chosen.name}</h4>
                      <p className="profile-desc">
                        {chosen.mode === 'headphones'
                          ? 'Headphones stem mode: captures isolated vocals + direct backing track with automatic sync compensation.'
                          : 'Speakers room mode: captures room vocal + speaker mix without double-music echo.'}
                      </p>
                    </div>

                    <div className="profile-metrics">
                      <div className="profile-metric-card">
                        <span className="rack-label">Vocal Sync</span>
                        <strong className="mono">{status(chosen.vocal)}</strong>
                      </div>
                      <div className="profile-metric-card">
                        <span className="rack-label">Camera Sync</span>
                        <strong className="mono">{camera ? status(cameraTiming(chosen, camera)) : 'Audio-only'}</strong>
                      </div>
                    </div>

                    <div className="profile-overview-actions">
                      <button type="button" className="btn-primary" onClick={() => start(chosen)}>
                        Edit &amp; re-check timing
                      </button>
                      <button type="button" className="btn-soft" onClick={closeModal}>
                        Done
                      </button>
                    </div>
                  </>
                ) : (
                  <>
                    <div className="profile-overview-top">
                      <span className="badge gold">Recommended</span>
                      <h4>Get tighter vocal &amp; camera timing</h4>
                      <p className="profile-desc">
                        Headphones, speakers, and webcams each introduce different delays. Run a quick 10-second check once and SingComfy reuses your offsets automatically.
                      </p>
                      {matches.length > 0 ? (
                        <p className="profile-match-hint">
                          {matches.length === 1
                            ? `Matching saved profile found: ${matches[0].name} — select it on the left.`
                            : 'Matching saved profiles found on the left.'}
                        </p>
                      ) : null}
                    </div>
                    <div className="profile-overview-actions">
                      <button type="button" className="btn-primary" onClick={() => start()}>
                        Set up my device
                      </button>
                      {first && !data.dismissed ? (
                        <button
                          type="button"
                          className="btn-soft"
                          onClick={() => commit(() => write({ ...data, dismissed: true }), true)}
                        >
                          Maybe later
                        </button>
                      ) : null}
                    </div>
                  </>
                )}
              </div>
            ) : (
              <div className="profile-wizard">
                <div className="profile-steps" aria-label="Calibration steps">
                  {STEP_LABELS.map((label, idx) => (
                    <span
                      key={label}
                      className={`profile-step-pill${idx === step ? ' active' : idx < step ? ' done' : ''}`}
                    >
                      {idx + 1}. {label}
                    </span>
                  ))}
                </div>

                {step === 0 ? (
                  <div className="profile-wizard-body">
                    <h4>{STEP_LABELS[0]}</h4>
                    {modes(draft.mode, nextMode => edit({ ...draft, mode: nextMode }))}
                    <div className="profile-fields-grid">
                      {(['output', 'mic'] as const).map(field => (
                        <label key={field} className="rec-field">
                          <span>{field === 'output' ? 'Output device label' : 'Microphone label'}</span>
                          <input
                            className="rec-select"
                            value={draft.route[field]}
                            onChange={e => edit({ ...draft, route: { ...draft.route, [field]: e.target.value } })}
                          />
                        </label>
                      ))}
                    </div>
                    {camera ? (
                      <label className="studio-monitor">
                        <input type="checkbox" checked={video} onChange={e => setVideo(e.target.checked)} />
                        Include camera timing check
                      </label>
                    ) : null}
                    <div className="profile-wizard-actions">
                      <button type="button" className="btn-primary" onClick={advance}>
                        Check timing
                      </button>
                      {key ? (
                        <button type="button" className="btn-soft" onClick={() => go(2)}>
                          Check camera only
                        </button>
                      ) : null}
                      <button type="button" className="mini-chip" onClick={() => go(4)}>
                        Skip checks
                      </button>
                      <button type="button" className="mini-chip" onClick={cancelDraft}>
                        Cancel
                      </button>
                    </div>
                  </div>
                ) : step === 4 ? (
                  <div className="profile-wizard-body">
                    <h4>{STEP_LABELS[4]}</h4>
                    <label className="rec-field">
                      <span>Profile name</span>
                      <input
                        className="rec-select"
                        value={draft.name}
                        onChange={e => edit({ ...draft, name: e.target.value })}
                      />
                    </label>
                    <div className="profile-metrics">
                      <div className="profile-metric-card">
                        <span className="rack-label">Vocal Sync</span>
                        <strong className="mono">{status(draft.vocal)}</strong>
                      </div>
                      {key ? (
                        <div className="profile-metric-card">
                          <span className="rack-label">Audio / Video Sync</span>
                          <strong className="mono">{status(cameraTiming(draft, key))}</strong>
                        </div>
                      ) : null}
                    </div>
                    <div className="profile-wizard-actions">
                      <button
                        type="button"
                        className="btn-primary"
                        disabled={!draft.name.trim()}
                        onClick={() => commit(() => save(draft))}
                      >
                        Save profile
                      </button>
                      <button type="button" className="mini-chip" onClick={cancelDraft}>
                        Cancel
                      </button>
                    </div>
                  </div>
                ) : (
                  <div className="profile-wizard-body">
                    <h4>{STEP_LABELS[step]}</h4>
                    {!busy ? (
                      <p className="profile-desc">
                        {step === 2
                          ? 'Keep both hands in view. After the countdown, clap once at each of the three prompts.'
                          : step === 3
                            ? 'Clap or sing along with the visual beats below to verify everything feels locked in.'
                            : draft.mode === 'headphones'
                              ? 'Auto check: hold one earpiece near your mic (usually near the webcam or keyboard edge). Can’t reach the mic? Use Clap along (manual) instead.'
                              : 'Let the microphone hear the reference tones. Vocal sync shifts the room recording cleanly.'}
                      </p>
                    ) : null}

                    {busy ? (
                      step === 2 ? (() => {
                        const title =
                          camPhase === 'countdown' ? `Get ready · ${camCue}` :
                          camPhase === 'clap' ? `Clap now · ${camCue} of 3` :
                          camPhase === 'pause' ? (camCue === 3 ? 'All done' : `Wait · ${camCue} of 3`) :
                          camPhase === 'checking' ? 'Recording stopped' : 'Check camera'
                        const sub =
                          camPhase === 'countdown' ? 'Hold your hands apart. Wait for “Clap now”.' :
                          camPhase === 'clap' ? 'Recording · Clap once, then separate your hands.' :
                          camPhase === 'pause' ? (camCue === 3 ? 'No more claps. You can lower your hands.' : 'Recording · Keep your hands apart.') :
                          camPhase === 'checking' ? 'You can lower your hands. Checking your claps…' : ''
                        return (
                          <div className="profile-live-cue">
                            <strong style={{ color: camPhase === 'clap' ? 'var(--gold)' : 'var(--text)' }}>{title}</strong>
                            <small>{sub}</small>
                            {(camPhase === 'clap' || camPhase === 'pause') ? (
                              <div className="profile-clap-bars">
                                {[1, 2, 3].map(n => (
                                  <span
                                    key={n}
                                    style={{
                                      background: n < camCue || (n === camCue && camPhase === 'pause')
                                        ? '#5ce1e6' : n === camCue && camPhase === 'clap'
                                        ? '#ffd166' : 'rgba(255,255,255,0.14)',
                                    }}
                                  />
                                ))}
                              </div>
                            ) : null}
                          </div>
                        )
                      })() : (() => {
                        const hitIndex = activeBeats.findIndex(b => elapsedMs >= b && elapsedMs < b + 140)
                        const isHit = hitIndex >= 0
                        return (
                          <div className="profile-live-cue">
                            <div className="ctrl-head">
                              <strong style={{ color: isHit ? 'var(--gold)' : 'var(--text)' }}>
                                {isHit ? '● CLAP / BEAT!' : 'Watch the bar — clap on each dot'}
                              </strong>
                              <span className="mono" style={{ fontSize: '0.74rem', color: 'var(--muted)' }}>
                                {(elapsedMs / 1000).toFixed(1)}s
                              </span>
                            </div>
                            <div className="profile-beat-bar">
                              <div
                                className="profile-beat-fill"
                                style={{ width: `${Math.min(100, (elapsedMs / REFERENCE_DURATION_MS) * 100)}%` }}
                              />
                              {activeBeats.map((b, i) => {
                                const hit = elapsedMs >= b && elapsedMs < b + 160
                                const passed = elapsedMs >= b + 160
                                return (
                                  <span
                                    key={b}
                                    className="profile-beat-dot"
                                    style={{
                                      left: `${(b / REFERENCE_DURATION_MS) * 100}%`,
                                      width: hit ? 15 : 10,
                                      height: hit ? 15 : 10,
                                      background: hit ? '#ffd166' : passed ? '#5ce1e6' : '#ff4588',
                                      boxShadow: hit ? '0 0 10px #ffd166' : 'none',
                                    }}
                                    title={`Beat ${i + 1}`}
                                  />
                                )
                              })}
                              <span
                                className="profile-beat-cursor"
                                style={{ left: `${Math.min(100, (elapsedMs / REFERENCE_DURATION_MS) * 100)}%` }}
                              />
                            </div>
                          </div>
                        )
                      })()
                    ) : (
                      <div className="profile-wizard-actions">
                        <button type="button" className="btn-primary" onClick={() => void check(draft, false)}>
                          {error ? 'Retry auto check' : step === 1 ? 'Start auto check' : 'Start check'}
                        </button>
                        {step === 1 ? (
                          <button type="button" className="btn-soft" onClick={() => void check(draft, true)}>
                            Clap along (manual)
                          </button>
                        ) : null}
                        <button type="button" className="mini-chip" onClick={advance}>
                          Skip
                        </button>
                        <button type="button" className="mini-chip" onClick={cancelDraft}>
                          Cancel
                        </button>
                      </div>
                    )}
                  </div>
                )}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  )
}
