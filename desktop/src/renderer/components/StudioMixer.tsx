import React, { useMemo, useState } from 'react'
import { formatVoiceGain, preset, styles, type MixSettings, type StudioStyle } from '../recorder/mixEngine'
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
  }), [take])
}

export function StemTimeline({ levels, progress, seek }: {
  levels: ReturnType<typeof useLevels>
  progress: number
  seek: (fraction: number) => void
}) {
  return <div className="studio-wave">
    {(['voice', 'music'] as const).map(name => <svg key={name} viewBox="0 0 540 40" preserveAspectRatio="none"
      aria-label={name + ' waveform'} role="img">
      {Array.from(levels[name].wave, (value, i) => {
        const h = 18 * Math.sqrt(Math.min(1, value))
        return <line key={i} x1={i * 3 + 1} x2={i * 3 + 1} y1={19 - h} y2={21 + h} />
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

  function apply() {
    if (style !== 'Raw' && voice.active <= -50) return setMessage('No clear mic signal. Your mix is unchanged.')
    const heldVoice = locked.includes('vocalVolume') ? mix.vocalVolume : undefined
    const heldMusic = locked.includes('musicVolume') ? mix.musicVolume : undefined
    const next = suggest(style, take.listeningMode, voice, music, heldVoice, mix.syncOffsetMs, heldMusic)
    // Timing corrections belong to the user across every preset.
    next.audioOffsetMs = mix.audioOffsetMs
    next.syncOffsetMs = mix.syncOffsetMs
    for (const key of locked) next[key] = mix[key]
    const differences = keys.filter(k => next[k] !== mix[k])
    setChanges(differences.map(k => labels[k] + ' ' + display(k, mix[k]) + ' → ' + display(k, next[k])))
    if (differences.length) setBefore(mix)
    change(next)
    setMessage(differences.length
      ? style + ' · ' + differences.length + ' settings changed'
      : 'Your settings already match.')
  }

  function control(key: Key) {
    const timing = key.endsWith('Ms')
    const limit = key === 'syncOffsetMs' ? 500 : 1000
    const min = timing ? -limit : 0
    const max = timing ? limit : key === 'highpass' ? 180 : key === 'vocalVolume' ? 400 : key === 'musicVolume' ? 200 : 100
    const factor = gain(key) ? 100 : 1
    const set = (value: number) => change({ [key]: Math.max(min, Math.min(max, value)) / factor }, timing)
    const held = locked.includes(key)
    return <div key={key} className="rec-mix-group">
      <div className="studio-slider">
        <span>{labels[key]}</span>
        {key === 'hum' ? <select className="rec-select" aria-label={labels[key]} value={mix[key]} onChange={e => set(+e.target.value)}>
          {[0, 50, 60].map(v => <option value={v} key={v}>{display(key, v)}</option>)}
        </select> : <RangeSlider ariaLabel={labels[key]} min={min} max={max} step={timing ? 5 : 1}
          ariaValueText={display(key, mix[key])} value={Math.round(mix[key] * factor)} onChange={set} />}
        <span className="mono">{key === 'hum' ? '' : display(key, mix[key])}</span>
        {advanced && !timing && <button type="button" className="mini-chip" aria-pressed={held}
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
      {(advanced ? groups[group] : basic).map(control)}
      {advanced && <small>{group === 'Timing' ? 'Positive values delay audio. Negative values advance it.' : 'Lock a setting to keep it when you apply Smart Mix.'}</small>}
      <div className="studio-row">
        <small>{locked.length ? locked.length + ' locked' : 'Original tracks kept for this review'}</small>
        {before && <button className="mini-chip" onClick={() => {
          change({ ...before, syncOffsetMs: mix.syncOffsetMs, audioOffsetMs: mix.audioOffsetMs })
          setBefore(undefined); setMessage('Smart Mix undone.'); setChanges([])
        }}>Undo mix</button>}
        <button className="mini-chip" onClick={() => {
          setLocked([]); setBefore(undefined); setMessage('Reset to original.'); setStyle('Raw'); setChanges([])
          change(preset('Raw', take.listeningMode), true)
        }}>Reset all</button>
      </div>
    </fieldset>
    {!take.vocalStem && <div className="rec-warn">No microphone audio captured.</div>}
    {take.audioGaps > 0 && <small>Backing audio restarted {take.audioGaps} time(s). Check playback before saving.</small>}
  </>
}
