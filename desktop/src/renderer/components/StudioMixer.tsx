import { cameraTiming, manualChanges, profiles, save } from '../recorder/profiles'
import React, { useEffect, useMemo, useState } from 'react'
import {
  delayStyles,
  formatVoiceGain,
  preset,
  reverbSpaces,
  styles,
  VOCAL_SYNC_LIMIT_MS,
  type DelayStyle,
  type MixSettings,
  type ReverbSpace,
  type StyleSelection,
} from '../recorder/mixEngine'
import {
  MIX_PRESETS_EVENT,
  captureCustomPreset,
  customPresetId,
  deleteCustomPreset,
  findCustomPreset,
  isBuiltInStyle,
  isCustomStyle,
  loadCustomPresets,
  saveCustomPreset,
  toCustomStyle,
  type CustomMixPreset,
} from '../recorder/mixPresets'
import { estimateVocalSync } from '../recorder/vocalSync'
import { applyCustomPreset, measure, suggest } from '../recorder/smartMix'
import type { RecordedTake } from '../recorder/recorderEngine'
import { RangeSlider } from './RangeSlider'

type Key = keyof MixSettings
type NumericKey = Exclude<Key, 'reverbSpace' | 'delayStyle'>

const labels: Record<Key, string> = {
  inputGain: 'Input trim',
  vocalVolume: 'Voice',
  musicVolume: 'Music',
  gate: 'Noise gate',
  deess: 'De-esser',
  highpass: 'Low cut',
  hum: 'Hum filter',
  mudCut: 'Mud cut',
  warmth: 'Warmth',
  clarity: 'Presence',
  air: 'Air / shine',
  saturation: 'Tube warmth',
  leveling: 'Vocal rider',
  compression: 'Compression',
  reverbSpace: 'Reverb space',
  reverb: 'Reverb',
  delayStyle: 'Delay time',
  delay: 'Stereo delay',
  doubler: 'Stereo width',
  ducking: 'Music duck',
  pocket: 'Center pocket',
  musicBass: 'Music bass',
  masterGlue: 'Master glue',
  output: 'Output trim',
  syncOffsetMs: 'Vocal sync',
  audioOffsetMs: 'Audio/video',
}

const allKeys = Object.keys(labels) as Key[]

const groups = {
  Clean: ['gate', 'deess', 'mudCut', 'highpass', 'hum'],
  Tone: ['warmth', 'clarity', 'air', 'saturation'],
  Dynamics: ['vocalVolume', 'inputGain', 'leveling', 'compression'],
  Space: ['reverbSpace', 'reverb', 'delayStyle', 'delay', 'doubler'],
  Master: ['musicVolume', 'pocket', 'ducking', 'musicBass', 'masterGlue', 'output'],
  Timing: ['syncOffsetMs', 'audioOffsetMs'],
} satisfies Record<string, Key[]>

const basicHeadphones: Key[] = ['vocalVolume', 'musicVolume', 'gate', 'clarity', 'air', 'reverb', 'doubler']
const basicSpeakers: Key[] = ['vocalVolume', 'mudCut', 'deess', 'clarity', 'air', 'compression', 'masterGlue']

const isLinearGain = (key: Key) => key === 'vocalVolume' || key === 'musicVolume' || key === 'output' || key === 'inputGain'

function display(key: Key, val: MixSettings[Key]): string {
  if (key === 'reverbSpace') return reverbSpaces.find((r) => r.id === val)?.label ?? String(val)
  if (key === 'delayStyle') return delayStyles.find((d) => d.id === val)?.label ?? String(val)
  const num = val as number
  if (key === 'vocalVolume' || key === 'inputGain') return formatVoiceGain(num)
  if (key.endsWith('Ms')) return (num > 0 ? '+' : '') + num + ' ms'
  if (key === 'highpass' || key === 'hum') return num ? num + ' Hz' : 'Off'
  return Math.round(num * (isLinearGain(key) ? 100 : 1)) + '%'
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
  autoApplied?: boolean
}

const recent = new Map<string, string>()

export function StudioMixer({ take, levels, mix, change, original, compare, autoApplied }: Props) {
  const [customPresets, setCustomPresets] = useState<CustomMixPreset[]>(loadCustomPresets)
  const [style, setStyle] = useState<StyleSelection>(() => {
    const raw = take.style ?? 'Studio Pop'
    if (isCustomStyle(raw)) return findCustomPreset(raw) ? raw : 'Studio Pop'
    return isBuiltInStyle(raw) ? raw : 'Studio Pop'
  })
  const [savingPreset, setSavingPreset] = useState(false)
  const [presetName, setPresetName] = useState('')
  const [advanced, setAdvanced] = useState(false)
  const [group, setGroup] = useState<keyof typeof groups>('Clean')
  const [locked, setLocked] = useState<Key[]>([])
  const [changes, setChanges] = useState<string[]>([])
  const [before, setBefore] = useState<MixSettings>()
  const [message, setMessage] = useState(() => {
    const initialSel = take.style ?? 'Studio Pop'
    const custom = findCustomPreset(initialSel)
    if (autoApplied && custom) {
      return `${custom.name} applied · your FX kept, input trim & balance (${custom.leadDb >= 0 ? '+' : ''}${custom.leadDb.toFixed(1)} dB) adapted to this take.`
    }
    return autoApplied
      ? `${isBuiltInStyle(initialSel) ? initialSel : 'Studio Pop'} auto-mixed · gate, de-ess, mud cut, dual comp & -14 LUFS loudness.`
      : 'Pick a vocal style to auto-mix on this device. Adjust anything afterwards.'
  })
  const { voice, music } = levels
  const room = take.listeningMode === 'speakers'

  useEffect(() => {
    const reload = () => setCustomPresets(loadCustomPresets())
    window.addEventListener(MIX_PRESETS_EVENT, reload)
    return () => window.removeEventListener(MIX_PRESETS_EVENT, reload)
  }, [])

  const activeCustom = isCustomStyle(style) ? customPresets.find((c) => c.id === customPresetId(style)) : undefined

  const [setup, setSetup] = useState(take.setup)
  const [edits, setEdits] = useState<Partial<MixSettings>>({})
  const [dismissed, dismiss] = useState(false)
  const [confirm, setConfirm] = useState(false)
  const [name, setName] = useState(setup?.profile.name ?? '')
  const p = setup?.profile
  const next = setup && manualChanges(setup, edits, mix)
  const routeKey = JSON.stringify([p?.route.key, setup?.camera])
  const [previous] = useState(() => recent.get(routeKey))
  const values = JSON.stringify([next?.vocal?.ms, cameraTiming(next, setup?.camera)?.ms])
  useEffect(() => {
    if (next === p || !next) return
    const timer = setTimeout(() => recent.set(routeKey, values), 600)
    return () => clearTimeout(timer)
  }, [values, routeKey, p])
  const stale = p?.revision && !profiles().rows.some(row => row.id === p.id && row.revision === p.revision)
  const create = !p?.revision || stale

  function applySelection(target: StyleSelection, customOverride?: CustomMixPreset) {
    setStyle(target)
    if (target !== 'Raw' && voice.active <= -52) {
      setMessage('No clear mic signal. Your mix is unchanged.')
      return
    }
    const heldVoice = locked.includes('vocalVolume') ? mix.vocalVolume : undefined
    const heldMusic = locked.includes('musicVolume') ? mix.musicVolume : undefined
    const autoSync = !p?.vocal && edits.syncOffsetMs === undefined && !room && target !== 'Raw' && !locked.includes('syncOffsetMs')
    const sync = autoSync ? levels.sync ?? mix.syncOffsetMs : mix.syncOffsetMs

    const custom = customOverride ?? (isCustomStyle(target) ? customPresets.find((c) => c.id === customPresetId(target)) : undefined)
    const computed = custom
      ? applyCustomPreset(custom, take.listeningMode, voice, music, heldVoice, sync, heldMusic)
      : suggest(
          isBuiltInStyle(target) ? target : 'Studio Pop',
          take.listeningMode,
          voice,
          music,
          heldVoice,
          sync,
          heldMusic,
        )
    computed.audioOffsetMs = mix.audioOffsetMs
    computed.syncOffsetMs = sync
    for (const key of locked) {
      ;(computed as unknown as Record<Key, MixSettings[Key]>)[key] = mix[key]
    }
    const differences = allKeys.filter((k) => computed[k] !== mix[k])
    setChanges(differences.map((k) => `${labels[k]} ${display(k, mix[k])} → ${display(k, computed[k])}`))
    if (differences.length) setBefore(mix)
    change(computed, sync !== mix.syncOffsetMs)
    const timing = !autoSync ? '' : levels.sync == null ? '' : ` · Vocal sync ${display('syncOffsetMs', sync)}`
    if (custom) {
      setMessage(
        `${custom.name} applied · your FX kept, balance (${custom.leadDb >= 0 ? '+' : ''}${custom.leadDb.toFixed(1)} dB) & input trim adapted${timing}.`,
      )
    } else {
      setMessage(
        target === 'Raw'
          ? 'Raw studio capture (timing offsets preserved).'
          : `${target} auto-applied${differences.length ? ` · ${differences.length} studio settings tuned` : ''}${timing}`,
      )
    }
  }

  function openSavePreset() {
    setPresetName(activeCustom?.name ?? '')
    setSavingPreset(true)
  }

  function handleSavePreset(updateExisting: boolean) {
    const trimmed = presetName.trim()
    if (!trimmed) return
    const existingId = updateExisting && activeCustom ? activeCustom.id : undefined
    const captured = captureCustomPreset(trimmed, mix, take.listeningMode, voice, music, mix.syncOffsetMs, existingId)
    const savedPreset = saveCustomPreset(captured)
    setCustomPresets(loadCustomPresets())
    setStyle(toCustomStyle(savedPreset.id))
    setSavingPreset(false)
    setMessage(
      `${existingId ? 'Updated' : 'Saved'} "${savedPreset.name}" · keeps your FX & ${savedPreset.leadDb >= 0 ? '+' : ''}${savedPreset.leadDb.toFixed(1)} dB vocal balance, adapts input trim & loudness per song.`,
    )
  }

  function handleDeletePreset(target: CustomMixPreset) {
    if (!window.confirm(`Delete custom preset "${target.name}"?`)) return
    deleteCustomPreset(target.id)
    setCustomPresets(loadCustomPresets())
    if (style === toCustomStyle(target.id)) {
      setStyle('Studio Pop')
    }
    setSavingPreset(false)
    setMessage(`Deleted preset "${target.name}".`)
  }

  function control(key: Key) {
    const held = locked.includes(key)
    const lockBtn = advanced && key !== 'audioOffsetMs' ? (
      <button
        type="button"
        className="mini-chip"
        aria-pressed={held}
        aria-label={'Lock ' + labels[key] + ' during Auto Mix'}
        onClick={() => setLocked(held ? locked.filter((k) => k !== key) : [...locked, key])}
      >
        {held ? 'Held' : 'Lock'}
      </button>
    ) : null

    if (key === 'reverbSpace') {
      return <div key={key} className="rec-mix-group">
        <div className="studio-slider">
          <span>{labels[key]}</span>
          <select
            className="rec-select"
            aria-label={labels[key]}
            value={mix.reverbSpace}
            onChange={(e) => change({ reverbSpace: e.target.value as ReverbSpace })}
          >
            {reverbSpaces.map((r) => <option key={r.id} value={r.id}>{r.label}</option>)}
          </select>
          <span className="mono" />
          {lockBtn}
        </div>
      </div>
    }

    if (key === 'delayStyle') {
      return <div key={key} className="rec-mix-group">
        <div className="studio-slider">
          <span>{labels[key]}</span>
          <select
            className="rec-select"
            aria-label={labels[key]}
            value={mix.delayStyle}
            onChange={(e) => change({ delayStyle: e.target.value as DelayStyle })}
          >
            {delayStyles.map((d) => <option key={d.id} value={d.id}>{d.label}</option>)}
          </select>
          <span className="mono" />
          {lockBtn}
        </div>
      </div>
    }

    const numKey = key as NumericKey
    const timing = numKey.endsWith('Ms')
    const limit = numKey === 'syncOffsetMs' ? VOCAL_SYNC_LIMIT_MS : 1000
    const min = timing ? -limit : numKey === 'inputGain' ? 35 : numKey === 'output' ? 30 : 0
    const max = timing
      ? limit
      : numKey === 'highpass' ? 180
      : numKey === 'inputGain' ? 600
      : numKey === 'vocalVolume' ? 400
      : numKey === 'musicVolume' || numKey === 'output' ? 200
      : 100
    const factor = isLinearGain(numKey) ? 100 : 1
    const set = (value: number) => {
      const clamped = Math.max(min, Math.min(max, value))
      if (numKey === 'syncOffsetMs' && !held) setLocked([...locked, numKey])
      if (timing) setEdits((old) => ({ ...old, [numKey]: clamped }))
      change({ [numKey]: clamped / factor }, timing)
    }

    return <div key={numKey} className="rec-mix-group">
      <div className="studio-slider">
        <span>{labels[numKey]}</span>
        {numKey === 'hum' ? (
          <select className="rec-select" aria-label={labels[numKey]} value={mix.hum} onChange={(e) => set(+e.target.value)}>
            {[0, 50, 60].map((v) => <option value={v} key={v}>{display('hum', v)}</option>)}
          </select>
        ) : (
          <RangeSlider
            ariaLabel={labels[numKey]}
            min={min}
            max={max}
            step={timing ? 5 : 1}
            ariaValueText={display(numKey, mix[numKey])}
            value={Math.round(mix[numKey] * factor)}
            onChange={set}
          />
        )}
        <span className="mono">{numKey === 'hum' ? '' : display(numKey, mix[numKey])}</span>
        {lockBtn}
      </div>
      {timing && <div className="rec-nudge-row">
        {[-20, 0, 20].map((n) => (
          <button key={n} className="mini-chip" onClick={() => set(n ? mix[numKey] + n : 0)}>
            {n === 0 ? 'Reset' : (n > 0 ? '+' : '') + n + ' ms'}
          </button>
        ))}
      </div>}
    </div>
  }

  // Diagnostic pills showing what Auto Mix is actively fixing on this take
  const activeBadges: string[] = []
  if (!original && style !== 'Raw') {
    if (mix.gate > 0) activeBadges.push(`Gate ${mix.gate}%`)
    if (mix.deess > 0) activeBadges.push(`De-ess ${mix.deess}%`)
    if (mix.mudCut > 0) activeBadges.push(`Mud -${(mix.mudCut * 0.07).toFixed(1)}dB`)
    if (mix.pocket > 0 && !room) activeBadges.push(`Pocket ${mix.pocket}%`)
    if (mix.masterGlue > 0) activeBadges.push('-14 LUFS')
  }

  return <>
    <div className="studio-row">
      <strong>{room ? 'Speaker studio master' : 'Headphone studio mix'}</strong>
      <button className="mini-chip" aria-pressed={original} onClick={compare}>
        {original ? 'Return to mix' : 'Compare original'}
      </button>
    </div>
    {original && <small>Hearing raw original audio (timing kept) · Save MP4 uses your studio mix.</small>}
    <fieldset className="studio-controls">
      <div className="studio-smart">
        <div className="studio-row">
          <strong>✦ Auto Studio Mix</strong>
          <div className="studio-smart-actions">
            <button type="button" className="mini-chip" onClick={openSavePreset}>
              {activeCustom ? 'Save / Edit' : '+ Save preset'}
            </button>
            <button type="button" className="studio-apply" onClick={() => applySelection(style)}>
              Re-analyze
            </button>
          </div>
        </div>

        <div className="studio-presets" role="group" aria-label="Studio vocal presets">
          {styles.map((s) => (
            <button
              key={s}
              type="button"
              className="mini-chip"
              aria-pressed={style === s}
              onClick={() => applySelection(s)}
            >
              {s}
            </button>
          ))}
          {customPresets.map((c) => {
            const sel = toCustomStyle(c.id)
            const selected = style === sel
            return (
              <span key={c.id} className={`studio-custom-pill${selected ? ' active' : ''}`}>
                <button
                  type="button"
                  className="mini-chip"
                  aria-pressed={selected}
                  onClick={() => applySelection(sel, c)}
                  title={`Custom preset · Vocal balance ${c.leadDb >= 0 ? '+' : ''}${c.leadDb.toFixed(1)} dB`}
                >
                  ★ {c.name}
                </button>
                <button
                  type="button"
                  className="studio-custom-del"
                  aria-label={`Delete preset ${c.name}`}
                  title={`Delete ${c.name}`}
                  onClick={() => handleDeletePreset(c)}
                >
                  ×
                </button>
              </span>
            )
          })}
        </div>

        {savingPreset && (
          <div className="studio-save-preset">
            <div className="studio-save-row">
              <input
                type="text"
                className="rec-select"
                placeholder="Preset name (e.g. My Warm Vocal)"
                aria-label="Custom preset name"
                value={presetName}
                maxLength={40}
                autoFocus
                onChange={(e) => setPresetName(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' && presetName.trim()) handleSavePreset(Boolean(activeCustom))
                  if (e.key === 'Escape') setSavingPreset(false)
                }}
              />
              {activeCustom ? (
                <>
                  <button
                    type="button"
                    className="studio-apply"
                    disabled={!presetName.trim()}
                    onClick={() => handleSavePreset(true)}
                  >
                    Update
                  </button>
                  <button
                    type="button"
                    className="mini-chip"
                    disabled={!presetName.trim()}
                    onClick={() => handleSavePreset(false)}
                  >
                    Save as new
                  </button>
                </>
              ) : (
                <button
                  type="button"
                  className="studio-apply"
                  disabled={!presetName.trim()}
                  onClick={() => handleSavePreset(false)}
                >
                  Save
                </button>
              )}
              <button type="button" className="mini-chip" onClick={() => setSavingPreset(false)}>
                Cancel
              </button>
            </div>
            <small>
              Saves your current FX &amp; vocal-to-music balance. Input trim, hum notch &amp; loudness adapt automatically to each new recording.
            </small>
          </div>
        )}

        {activeBadges.length > 0 && (
          <div className="studio-badges">
            {activeBadges.map((b) => <span key={b} className="studio-badge mono">{b}</span>)}
          </div>
        )}
        <small role="status">{message}</small>
        {changes.length > 0 && <details><summary>What changed?</summary>{changes.map((c) => <div key={c}>{c}</div>)}</details>}
        {voice.warnings.map((note) => <small key={note}>{note}</small>)}
      </div>

      <div className="studio-tabs">
        {['Basic', 'Advanced'].map((tabName, i) => (
          <button key={tabName} type="button" aria-pressed={advanced === !!i} onClick={() => setAdvanced(!!i)}>
            {tabName}
          </button>
        ))}
      </div>
      {advanced && <div className="studio-tabs studio-tabs-wrap">
        {(Object.keys(groups) as (keyof typeof groups)[]).map((tabName) => (
          <button key={tabName} type="button" aria-pressed={group === tabName} onClick={() => setGroup(tabName)}>
            {tabName}
          </button>
        ))}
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
            {create && <input aria-label="Profile name" value={name} onChange={(e) => setName(e.target.value)} />}
            {next.vocal !== p.vocal && <small>Vocal sync {p.vocal?.ms ?? 0} → {next.vocal?.ms} ms</small>}
            {setup?.camera && next.cameras !== p.cameras && <small>Audio/video sync {cameraTiming(p, setup.camera)?.ms ?? 0} → {mix.audioOffsetMs} ms</small>}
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

      {(advanced ? groups[group] : (room ? basicSpeakers : basicHeadphones)).map(control)}

      {advanced && <small>{
        group === 'Timing'
          ? 'Voice late? Move Vocal sync left. Voice early? Move it right. Audio/video moves both tracks together.'
          : group === 'Space'
            ? 'Reverb & stereo ping-pong delay auto-duck during active lyrics and bloom cleanly on held notes.'
            : group === 'Master'
              ? 'Center pocket carves 2.5 kHz out of the middle of the beat while keeping stereo guitars & synths wide.'
              : 'Lock any control to preserve it when switching presets or clicking Re-analyze.'
      }</small>}

      <div className="studio-row">
        <small>{locked.length ? locked.length + ' locked' : 'Original raw stems preserved'}</small>
        {before && <button type="button" className="mini-chip" onClick={() => {
          const syncOffsetMs = locked.includes('syncOffsetMs') ? mix.syncOffsetMs : before.syncOffsetMs
          change({ ...before, syncOffsetMs, audioOffsetMs: mix.audioOffsetMs }, syncOffsetMs !== mix.syncOffsetMs)
          setBefore(undefined); setMessage('Auto Mix undone.'); setChanges([])
        }}>Undo</button>}
        <button type="button" className="mini-chip" onClick={() => {
          setLocked([]); setBefore(undefined); setMessage('Reset to raw capture.'); setStyle('Raw'); setChanges([])
          setEdits({})
          const raw = preset('Raw', take.listeningMode)
          if (p) {
            raw.syncOffsetMs = p.vocal?.ms ?? 0
            raw.audioOffsetMs = cameraTiming(p, setup?.camera)?.ms ?? 0
          }
          change(raw, true)
        }}>Reset raw</button>
      </div>
    </fieldset>
    {!take.vocalStem && <div className="rec-warn">No microphone audio captured.</div>}
    {take.audioGaps > 0 && <small>Backing audio restarted {take.audioGaps} time(s). Check playback before saving.</small>}
  </>
}
