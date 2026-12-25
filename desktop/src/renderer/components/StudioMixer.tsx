import { manualChanges, profiles, save } from '../recorder/profiles'
import React, { useEffect, useMemo, useState } from 'react'
import { formatVoiceGain, preset, styles, VOCAL_SYNC_LIMIT_MS, type MixSettings, type StudioStyle } from '../recorder/mixEngine'
import { estimateVocalSync } from '../recorder/vocalSync'
import { measure, suggest } from '../recorder/smartMix'
import type { RecordedTake } from '../recorder/recorderEngine'
import { RangeSlider } from './RangeSlider'

type Key = keyof MixSettings
const labels: Record<Key, string> = {
  vocalVolume: 'Voice', musicVolume: 'Music', ducking: 'Music ducking', warmth: 'Warmth', clarity: 'Clarity',
  leveling: 'Vocal leveling', compression: 'Compression', highpass: 'Low cut', hum: 'Hum filter', reverb: 'Reverb',
  delay: 'Delay', musicBass: 'Music bass', output: 'Output', syncOffsetMs: 'Vocal sync', audioOffsetMs: 'Audio/video sync',
}
const keys = Object.keys(labels) as Key[]
const groups = {
  Voice: ['vocalVolume', 'warmth', 'clarity', 'leveling', 'compression', 'highpass', 'hum'],
  Space: ['reverb', 'delay'],
  Music: ['musicVolume', 'ducking', 'musicBass', 'output'],
  Timing: ['syncOffsetMs', 'audioOffsetMs'],
} satisfies Record<string, Key[]>
const basic: Key[] = ['vocalVolume', 'musicVolume', 'warmth', 'clarity', 'reverb']
const gain = (key: Key) => key === 'vocalVolume' || key === 'musicVolume' || key === 'output'
function display(key: Key, val: number) {
  if (key === 'vocalVolume') return formatVoiceGain(val)
  if (key.endsWith('Ms')) return (val > 0 ? '+' : '') + val + ' ms'
  if (key === 'highpass' || key === 'hum') return val ? val + ' Hz' : 'Off'
  return Math.round(val * (gain(key) ? 100 : 1)) + '%'
}

export function useLevels(take: RecordedTake) {
  return useMemo(() => ({
    voice: measure(take.vocalStem, take.durationSec, true),
    music: measure(take.backingStem, take.durationSec),
    sync: take.listeningMode === 'headphones' ? estimateVocalSync(take.vocalStem, take.backingStem, take.durationSec) : undefined,
  }), [take])
}

export function StemTimeline({ levels, mix, durationSec, progress, seek }: {
  levels: ReturnType<typeof useLevels>
  mix: MixSettings
  durationSec: number
  progress: number
  seek: (fraction: number) => void
}) {
  return <div className="studio-wave">
    {(['voice', 'music'] as const).map(name => <svg key={name} viewBox="0 0 540 40" preserveAspectRatio="none"
      aria-label={name + ' waveform'} role="img">
      {Array.from(levels[name].wave, (value, i) => {
        const h = 18 * Math.sqrt(Math.min(1, value))
        const shift = mix.audioOffsetMs + (name === 'voice' ? mix.syncOffsetMs : 0)
        const x = i * 3 + 1 + 540 * shift / (1000 * durationSec)
        return <line key={i} x1={x} x2={x} y1={19 - h} y2={21 + h} />
      })}
    </svg>)}
    <i style={{ left: (progress * 100) + '%' }} />
    <input type="range" min="0" max="1000" step="1" value={Math.round(progress * 1000)}
      aria-label="Seek waveforms" onChange={e => seek(+e.target.value / 1000)} />
  </div>
}

interface Props {
  take: RecordedTake
  levels: ReturnType<typeof useLevels>
  mix: MixSettings
  change: (next: Partial<MixSettings>, sync?: boolean) => void
  original: boolean
  compare: () => void
}

const recent = new Map<string, string>()

export function StudioMixer({ take, levels, mix, change, original, compare }: Props) {
  const [style, setStyle] = useState<StudioStyle>(take.style ?? 'Natural')
  const [advanced, setAdvanced] = useState(false)
  const [group, setGroup] = useState<keyof typeof groups>('Voice')
  const [locked, setLocked] = useState<Key[]>([])
  const [changes, setChanges] = useState<string[]>([])
  const [before, setBefore] = useState<MixSettings>()
  const [message, setMessage] = useState('')
  const { voice, music } = levels
  const room = take.listeningMode === 'speakers'

  const [setup, setSetup] = useState(take.setup)
  const [edits, setEdits] = useState<Partial<MixSettings>>({})
  const [dismissed, dismiss] = useState(false)
  const [confirm, setConfirm] = useState(false)
  const [name, setName] = useState(setup?.profile.name ?? '')
  const p = setup?.profile
  const next = setup && manualChanges(setup, edits, mix)
  const routeKey = JSON.stringify([p?.route.key, setup?.camera])
  const [previous] = useState(() => recent.get(routeKey))
  const values = JSON.stringify([next?.vocal?.ms, setup?.camera && next?.cameras[setup.camera]?.ms])
  useEffect(() => {
    if (next === p || !next) return
    const timer = setTimeout(() => recent.set(routeKey, values), 600)
    return () => clearTimeout(timer)
  }, [values, routeKey, p])
  const stale = p?.revision && !profiles().rows.some(row => row.id === p.id && row.revision === p.revision)
  const create = !p?.revision || stale
  function apply() {
    if (style !== 'Raw' && voice.active <= -50) return setMessage('No clear mic signal. Your mix is unchanged.')
    const heldVoice = locked.includes('vocalVolume') ? mix.vocalVolume : undefined
    const heldMusic = locked.includes('musicVolume') ? mix.musicVolume : undefined
    const autoSync = !p?.vocal && edits.syncOffsetMs === undefined && !room && style !== 'Raw' && !locked.includes('syncOffsetMs')
    const sync = autoSync ? levels.sync ?? mix.syncOffsetMs : mix.syncOffsetMs
    const next = suggest(style, take.listeningMode, voice, music, heldVoice, sync, heldMusic)
    next.audioOffsetMs = mix.audioOffsetMs
    next.syncOffsetMs = sync
    for (const key of locked) next[key] = mix[key]
    const differences = keys.filter(k => next[k] !== mix[k])
    setChanges(differences.map(k => labels[k] + ' ' + display(k, mix[k]) + ' → ' + display(k, next[k])))
    if (differences.length) setBefore(mix)
    change(next, sync !== mix.syncOffsetMs)
    const timing = !autoSync ? '' : levels.sync == null ? ' No reliable timing match. Vocal sync unchanged.'
      : ' Vocal sync ' + display('syncOffsetMs', sync) + '.'
    setMessage((differences.length
      ? style + ' · ' + differences.length + ' settings changed'
      : 'Your settings already match.') + timing)
  }

  function control(key: Key) {
    const timing = key.endsWith('Ms')
    const limit = key === 'syncOffsetMs' ? VOCAL_SYNC_LIMIT_MS : 1000
    const min = timing ? -limit : 0
    const max = timing ? limit : key === 'highpass' ? 180 : key === 'vocalVolume' ? 400 : key === 'musicVolume' ? 200 : 100
    const factor = gain(key) ? 100 : 1
    const held = locked.includes(key)
    const set = (value: number) => {
      if (key === 'syncOffsetMs' && !held) setLocked([...locked, key])
      if (timing) setEdits(old => ({ ...old, [key]: Math.max(min, Math.min(max, value)) }))
      change({ [key]: Math.max(min, Math.min(max, value)) / factor }, timing)
    }
    return <div key={key} className="rec-mix-group">
      <div className="studio-slider">
        <span>{labels[key]}</span>
        {key === 'hum' ? <select className="rec-select" aria-label={labels[key]} value={mix[key]} onChange={e => set(+e.target.value)}>
          {[0, 50, 60].map(v => <option value={v} key={v}>{display(key, v)}</option>)}
        </select> : <RangeSlider ariaLabel={labels[key]} min={min} max={max} step={timing ? 5 : 1}
          ariaValueText={display(key, mix[key])} value={Math.round(mix[key] * factor)} onChange={set} />}
        <span className="mono">{key === 'hum' ? '' : display(key, mix[key])}</span>
        {advanced && key !== 'audioOffsetMs' && <button type="button" className="mini-chip" aria-pressed={held}
          aria-label={'Lock ' + labels[key] + ' during Smart Mix'}
          onClick={() => setLocked(held ? locked.filter(k => k !== key) : [...locked, key])}>{held ? 'Held' : 'Lock'}</button>}
      </div>
      {timing && <div className="rec-nudge-row">
        {[-20, 0, 20].map(n => <button key={n} className="mini-chip" onClick={() => set(n ? mix[key] + n : 0)}>
          {n === 0 ? 'Reset' : (n > 0 ? '+' : '') + n + ' ms'}
        </button>)}
      </div>}
    </div>
  }

  return <>
    <div className="studio-row">
      <strong>{room ? 'Speaker mix' : 'Headphone mix'}</strong>
      <button className="mini-chip" aria-pressed={original} onClick={compare}>
        {original ? 'Return to mix' : 'Compare original'}
      </button>
    </div>
    {original && <small>Original audio · Save MP4 uses your edited mix.</small>}
    <fieldset className="studio-controls">
      <div className="studio-smart">
        <div className="studio-row">
          <strong>✦ Smart Mix</strong>
          <select className="rec-select" value={style} aria-label="Mix style" onChange={e => setStyle(e.target.value as StudioStyle)}>
            {styles.map(s => <option key={s}>{s}</option>)}
          </select>
          <button className="studio-apply" onClick={apply}>Apply</button>
        </div>
        <small role="status">{message || 'Balance the original tracks on this device. Adjust anything afterwards.'}</small>
        {changes.length > 0 && <details><summary>What changed?</summary>{changes.map(c => <div key={c}>{c}</div>)}</details>}
        {mix.ducking > 0 && !room && <small>Music dips while you sing and returns during breaks. Adjust in Advanced → Music.</small>}
        {voice.warnings.map(note => <small key={note}>{note}</small>)}
      </div>
      <div className="studio-tabs">
        {['Basic', 'Advanced'].map((name, i) => <button key={name} aria-pressed={advanced === !!i} onClick={() => setAdvanced(!!i)}>{name}</button>)}
      </div>
      {advanced && <div className="studio-tabs">
        {(Object.keys(groups) as (keyof typeof groups)[]).map(name => <button key={name} aria-pressed={group === name}
          onClick={() => setGroup(name)}>{name}</button>)}
      </div>}
      {advanced && group === 'Timing' && p && next && <div className="rec-field">
        <strong>{p.revision ? p.name : 'No profile'}</strong>
        {setup?.changed && <small>Device changed during capture. Run a fresh check in Recorder.</small>}
        {next !== p && <>
          {!dismissed && previous === values && <small>You’ve used this adjustment before. Consider checking your setup again.</small>}
          {!dismissed && <span>{create ? 'Keep this timing for next time?' : 'Remember these timing changes for ' + p.name + '?'}</span>}
          {!confirm ? <div>
            <button className="btn primary" onClick={() => setConfirm(true)}>{create ? 'Create profile' : 'Update profile'}</button>
            {!dismissed && <button className="mini-chip" onClick={() => dismiss(true)}>This take only</button>}
          </div> : <>
            {!!stale && <small>Profile changed. Save a new copy.</small>}
            {create && <input aria-label="Profile name" value={name} onChange={e => setName(e.target.value)} />}
            {next.vocal !== p.vocal && <small>Vocal sync {p.vocal?.ms ?? 0} → {next.vocal?.ms} ms</small>}
            {setup?.camera && next.cameras !== p.cameras && <small>Audio/video sync {p.cameras[setup.camera]?.ms ?? 0} → {mix.audioOffsetMs} ms</small>}
            <button className="btn primary" disabled={!name.trim()} onClick={() => {
              try {
                const profile = save({ ...next, name: name.trim(), ...(stale ? { id: crypto.randomUUID(), revision: 0 } : {}) })
                setSetup({ ...setup!, profile })
                setEdits({})
                setConfirm(false)
              } catch { setMessage('Could not save. Your take is safe. Retry.') }
            }}>Save profile</button>
            <button className="mini-chip" onClick={() => setConfirm(false)}>Cancel</button>
          </>}
        </>}
      </div>}
      {(advanced ? groups[group] : basic).map(control)}
      {advanced && <small>{group === 'Timing' ? 'Voice late? Move Vocal sync left. Voice early? Move it right. Unlock for Smart Mix. Audio/video moves both tracks together.' : 'Lock a setting to keep it when you apply Smart Mix.'}</small>}
      <div className="studio-row">
        <small>{locked.length ? locked.length + ' locked' : 'Original tracks kept for this review'}</small>
        {before && <button className="mini-chip" onClick={() => {
          const syncOffsetMs = locked.includes('syncOffsetMs') ? mix.syncOffsetMs : before.syncOffsetMs
          change({ ...before, syncOffsetMs, audioOffsetMs: mix.audioOffsetMs }, syncOffsetMs !== mix.syncOffsetMs)
          setBefore(undefined); setMessage('Smart Mix undone.'); setChanges([])
        }}>Undo mix</button>}
        <button className="mini-chip" onClick={() => {
          setLocked([]); setBefore(undefined); setMessage('Reset to original.'); setStyle('Raw'); setChanges([])
          setEdits({})
          change(preset('Raw', take.listeningMode), true)
        }}>Reset all</button>
      </div>
    </fieldset>
    {!take.vocalStem && <div className="rec-warn">No microphone audio captured.</div>}
    {take.audioGaps > 0 && <small>Backing audio restarted {take.audioGaps} time(s). Check playback before saving.</small>}
  </>
}
