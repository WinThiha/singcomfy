import React, { useState } from 'react'
import { EQ_LABELS, EQ_PRESETS } from '@shared/constants'
import type { AbLoop, DockTab, EqPreset, FxParams } from '@shared/types'
import { Icon } from './Icons'
import { RangeSlider } from './RangeSlider'

interface SoundStudioDockProps {
  fx: FxParams
  loop: AbLoop
  hasMedia: boolean
  liveRunning: boolean
  wsolaFallbackActive: boolean
  dockTab: DockTab
  customEqPresets: EqPreset[]
  onSelectTab: (tab: DockTab) => void
  onCollapse: () => void
  onUpdateFx: (partial: Partial<FxParams>) => void
  onStepPitch: (delta: number) => void
  onResetAll: () => void
  onSaveCustomEq: (name: string, gains: number[]) => void
  onDeleteCustomEq: (name: string) => void
  onSetLoopA: () => void
  onSetLoopB: () => void
  onClearLoop: () => void
  isRecording?: boolean
  recorderPanel?: React.ReactNode
}

export function fmtSemis(semis: number): string {
  const abs = Math.abs(semis)
  const str = Math.abs(abs - Math.round(abs)) < 0.01 ? String(Math.round(abs)) : abs.toFixed(1)
  if (semis > 0.001) return `+${str}`
  if (semis < -0.001) return `−${str}`
  return '0'
}

export function fmtSec(sec: number): string {
  const s = Math.max(0, Math.floor(sec))
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

export function SoundStudioDock({
  fx,
  loop,
  hasMedia,
  liveRunning,
  wsolaFallbackActive,
  dockTab,
  customEqPresets,
  onSelectTab,
  onCollapse,
  onUpdateFx,
  onStepPitch,
  onResetAll,
  onSaveCustomEq,
  onDeleteCustomEq,
  onSetLoopA,
  onSetLoopB,
  onClearLoop,
  isRecording = false,
  recorderPanel,
}: SoundStudioDockProps): React.ReactElement {
  const [savingEq, setSavingEq] = useState(false)
  const [presetName, setPresetName] = useState('')

  const allPresets = [...EQ_PRESETS, ...customEqPresets]
  const activePreset = allPresets.find((p) =>
    p.gains.every((g, idx) => Math.abs(g - (fx.eqGains[idx] ?? 0)) < 0.05)
  )

  const vocalPct = Math.round(fx.vocalRemoval * 100)
  const tempoPct = Math.round(fx.tempo * 100)
  const balLabel =
    Math.abs(fx.balance) < 0.02
      ? 'Center'
      : fx.balance < 0
        ? `L ${Math.round(-fx.balance * 100)}%`
        : `R ${Math.round(fx.balance * 100)}%`

  const stepPitch = (delta: number): void => {
    onStepPitch(delta)
  }

  const updateEqBand = (index: number, value: number): void => {
    const gains = [...fx.eqGains]
    gains[index] = value
    onUpdateFx({ eqGains: gains, eqEnabled: true })
  }

  return (
    <aside className="dock" aria-label="Sound Studio">
      <div className="dock-header">
        <span className="dock-title">
          <Icon name="sliders" />
          Sound Studio
        </span>
        <button
          type="button"
          className="icon-btn"
          onClick={onCollapse}
          aria-label="Collapse Sound Studio"
          title="Collapse Sound Studio"
        >
          <Icon name="fold" />
        </button>
      </div>

      <div className="seg-tabs" role="tablist" aria-label="Sound Studio panels">
        <button
          type="button"
          aria-pressed={dockTab === 'fx'}
          onClick={() => onSelectTab('fx')}
        >
          Key &amp; FX
        </button>
        <button
          type="button"
          aria-pressed={dockTab === 'eq'}
          onClick={() => onSelectTab('eq')}
        >
          EQ
        </button>
        <button
          type="button"
          aria-pressed={dockTab === 'record'}
          onClick={() => onSelectTab('record')}
        >
          {isRecording ? <span className="rec-tab-dot" aria-hidden="true" /> : null}
          Record
        </button>
      </div>

      <div className="dock-content">
        {recorderPanel && (dockTab === 'record' || isRecording) ? recorderPanel : null}
        {dockTab === 'fx' ? (
          <>
            <section className="key-hero" aria-label="Key and pitch">
              <div className="key-hero-head">
                <span>Key / Pitch</span>
                <span className="mono">±12 st</span>
              </div>
              <div className="key-stepper">
                <button
                  type="button"
                  className="step-btn"
                  onClick={() => stepPitch(-1)}
                  aria-label="Lower key by 1 semitone"
                >
                  <Icon name="minus" />
                </button>
                <div className="key-readout">
                  <span className={`key-num${Math.abs(fx.pitchSemitones) > 0.01 ? ' shifted' : ''}`}>
                    {fmtSemis(fx.pitchSemitones)}
                  </span>
                  <span className="key-sub">semitones</span>
                </div>
                <button
                  type="button"
                  className="step-btn"
                  onClick={() => stepPitch(1)}
                  aria-label="Raise key by 1 semitone"
                >
                  <Icon name="plus" />
                </button>
              </div>
              <div className="key-presets" role="group" aria-label="Quick key presets">
                {[
                  { label: 'Male −5', value: -5, absolute: true },
                  { label: '−½', value: -0.5, absolute: false },
                  { label: 'Orig', value: 0, absolute: true },
                  { label: '+½', value: 0.5, absolute: false },
                  { label: 'Female +5', value: 5, absolute: true },
                ].map((btn) => (
                  <button
                    key={btn.label}
                    type="button"
                    aria-pressed={btn.absolute && Math.abs(fx.pitchSemitones - btn.value) < 0.01}
                    onClick={() =>
                      btn.absolute
                        ? onUpdateFx({ pitchSemitones: btn.value })
                        : stepPitch(btn.value)
                    }
                  >
                    {btn.label}
                  </button>
                ))}
              </div>
            </section>

            <div className="ctrl-block">
              <div className="ctrl-head">
                <label htmlFor="vocal-slider">Vocal Remover</label>
                <div className="ctrl-right">
                  <output className="ctrl-val mono">{vocalPct === 0 ? 'Off' : `${vocalPct}%`}</output>
                  <button
                    type="button"
                    className="mini-chip"
                    aria-pressed={vocalPct > 5}
                    onClick={() => onUpdateFx({ vocalRemoval: fx.vocalRemoval > 0.05 ? 0 : 0.85 })}
                  >
                    85%
                  </button>
                </div>
              </div>
              <RangeSlider
                id="vocal-slider"
                min={0}
                max={100}
                step={1}
                value={vocalPct}
                thick
                ariaValueText={`${vocalPct} percent vocal removal`}
                onChange={(v) => onUpdateFx({ vocalRemoval: v / 100 })}
              />
            </div>

            <div className="ctrl-block">
              <div className="ctrl-head">
                <label htmlFor="speed-slider">Speed</label>
                <div className="ctrl-right">
                  <output className={`ctrl-val mono${tempoPct === 100 ? ' muted' : ''}`}>
                    {tempoPct}%
                  </output>
                  {tempoPct !== 100 ? (
                    <button
                      type="button"
                      className="mini-chip"
                      onClick={() => onUpdateFx({ tempo: 1 })}
                    >
                      Reset
                    </button>
                  ) : null}
                </div>
              </div>
              <RangeSlider
                id="speed-slider"
                min={50}
                max={150}
                step={5}
                value={tempoPct}
                disabled={liveRunning}
                ariaValueText={`${tempoPct} percent playback speed`}
                onChange={(v) => onUpdateFx({ tempo: v / 100 })}
              />
            </div>

            <div className="ctrl-block">
              <div className="ctrl-head">
                <span className="ctrl-label">A–B Loop</span>
                {loop.a !== null && loop.b !== null ? (
                  <span className="badge gold mono">
                    {fmtSec(loop.a)}–{fmtSec(loop.b)}
                  </span>
                ) : null}
              </div>
              <div className="loop-bar">
                <button
                  type="button"
                  className={`btn-soft${loop.a !== null ? ' is-set' : ''}`}
                  disabled={!hasMedia}
                  onClick={onSetLoopA}
                >
                  {loop.a !== null ? `A ${fmtSec(loop.a)}` : 'Set A'}
                </button>
                <button
                  type="button"
                  className={`btn-soft${loop.b !== null ? ' is-set' : ''}`}
                  disabled={!hasMedia || loop.a === null}
                  onClick={onSetLoopB}
                >
                  {loop.b !== null ? `B ${fmtSec(loop.b)}` : 'Set B'}
                </button>
                <button
                  type="button"
                  className="btn-soft"
                  disabled={loop.a === null}
                  onClick={onClearLoop}
                >
                  Clear
                </button>
              </div>
            </div>

            <details className="engine-box">
              <summary>
                <span>Signalsmith Engine &amp; Options</span>
                <Icon name="chevDown" />
              </summary>
              <div className="engine-body">
                <div className="ctrl-head">
                  <label htmlFor="pitch-profile" style={{ fontSize: '0.74rem', color: 'var(--muted)' }}>
                    Profile
                  </label>
                  <select
                    id="pitch-profile"
                    className="sc-select"
                    value={fx.pitchProfile}
                    onChange={(e) =>
                      onUpdateFx({ pitchProfile: e.target.value as FxParams['pitchProfile'] })
                    }
                  >
                    <option value="low">Low-Latency (~90 ms)</option>
                    <option value="clarity">Max Clarity (~120 ms)</option>
                  </select>
                </div>

                <div className="switch-row">
                  <span>
                    Formant preserve{wsolaFallbackActive ? ' (Signalsmith only)' : ''}
                  </span>
                  <button
                    type="button"
                    className="switch"
                    disabled={wsolaFallbackActive}
                    aria-label="Formant preservation"
                    aria-pressed={!wsolaFallbackActive && fx.formantPreserve}
                    onClick={() => onUpdateFx({ formantPreserve: !fx.formantPreserve })}
                  />
                </div>

                <div className="switch-row">
                  <span>Master bypass (A/B)</span>
                  <button
                    type="button"
                    className="switch"
                    aria-label="Master bypass"
                    aria-pressed={fx.masterBypass}
                    onClick={() => onUpdateFx({ masterBypass: !fx.masterBypass })}
                  />
                </div>

                <button
                  type="button"
                  className="btn-soft"
                  style={{ inlineSize: '100%' }}
                  onClick={onResetAll}
                >
                  <Icon name="reload" />
                  Reset all effects
                </button>
              </div>
            </details>
          </>
        ) : dockTab === 'eq' ? (
          <>
            <div className="switch-row">
              <strong style={{ fontSize: '0.82rem' }}>10-Band Equalizer</strong>
              <div style={{ display: 'inline-flex', alignItems: 'center', gap: 6 }}>
                <button
                  type="button"
                  className="mini-chip"
                  onClick={() => setSavingEq((s) => !s)}
                >
                  + Save
                </button>
                <button
                  type="button"
                  className="switch"
                  aria-label="Enable 10-band equalizer"
                  aria-pressed={fx.eqEnabled}
                  onClick={() => onUpdateFx({ eqEnabled: !fx.eqEnabled })}
                />
              </div>
            </div>

            {savingEq ? (
              <form
                style={{ display: 'flex', gap: 6 }}
                onSubmit={(e) => {
                  e.preventDefault()
                  const trimmed = presetName.trim()
                  if (!trimmed) return
                  onSaveCustomEq(trimmed, fx.eqGains)
                  setPresetName('')
                  setSavingEq(false)
                }}
              >
                <input
                  type="text"
                  className="search-input"
                  value={presetName}
                  onChange={(e) => setPresetName(e.target.value)}
                  placeholder="Preset name"
                  aria-label="Custom EQ preset name"
                />
                <button type="submit" className="btn-primary">
                  Save
                </button>
              </form>
            ) : null}

            <div className="pill-row" role="group" aria-label="EQ presets">
              {allPresets.map((preset) => (
                <span key={preset.name} style={{ display: 'inline-flex', alignItems: 'center', gap: 2 }}>
                  <button
                    type="button"
                    className="mini-chip"
                    aria-pressed={activePreset?.name === preset.name}
                    onClick={() => onUpdateFx({ eqGains: [...preset.gains], eqEnabled: true })}
                  >
                    {preset.name}
                  </button>
                  {preset.custom ? (
                    <button
                      type="button"
                      className="icon-btn"
                      style={{ inlineSize: 18, minBlockSize: 18 }}
                      aria-label={`Delete preset ${preset.name}`}
                      onClick={() => onDeleteCustomEq(preset.name)}
                    >
                      <Icon name="close" />
                    </button>
                  ) : null}
                </span>
              ))}
            </div>

            <div className={`eq-faders${fx.eqEnabled ? '' : ' disabled'}`}>
              {EQ_LABELS.map((label, idx) => {
                const g = fx.eqGains[idx] ?? 0
                const pos = 50 - (g / 24) * 100
                const barTop = Math.min(50, pos)
                const barHeight = Math.abs(pos - 50)
                return (
                  <label key={label} className="eq-col">
                    <output className={Math.abs(g) >= 0.1 ? 'nonzero' : undefined}>
                      {g > 0 ? `+${Math.round(g)}` : Math.round(g)}
                    </output>
                    <span className="eq-rail">
                      <span
                        className="eq-bar"
                        style={{ top: `${barTop}%`, height: `${barHeight}%` }}
                      />
                      <span className="eq-thumb" style={{ top: `${pos}%` }} />
                      <input
                        type="range"
                        className="eq-native"
                        min={-12}
                        max={12}
                        step={0.5}
                        value={g}
                        disabled={!fx.eqEnabled}
                        aria-label={`${label} Hz`}
                        aria-valuetext={`${g} dB`}
                        title={`${label} Hz · Double-click to reset`}
                        onChange={(e) => updateEqBand(idx, Number(e.target.value))}
                        onDoubleClick={() => updateEqBand(idx, 0)}
                      />
                    </span>
                    <span>{label}</span>
                  </label>
                )
              })}
            </div>

            <div className="ctrl-block">
              <div className="ctrl-head">
                <label htmlFor="boost-slider">Output Boost (Limiter)</label>
                <div className="ctrl-right">
                  <output className="ctrl-val mono">
                    {fx.gainDb > 0 ? `+${fx.gainDb}` : fx.gainDb} dB
                  </output>
                  {fx.gainDb !== 0 ? (
                    <button
                      type="button"
                      className="mini-chip"
                      onClick={() => onUpdateFx({ gainDb: 0 })}
                    >
                      Reset
                    </button>
                  ) : null}
                </div>
              </div>
              <RangeSlider
                id="boost-slider"
                min={-6}
                max={12}
                step={1}
                value={fx.gainDb}
                onChange={(v) => onUpdateFx({ gainDb: v })}
              />
            </div>

            <div className="ctrl-block">
              <div className="ctrl-head">
                <label htmlFor="balance-slider">Stereo Balance</label>
                <div className="ctrl-right">
                  <output className="ctrl-val mono muted">{balLabel}</output>
                  {Math.abs(fx.balance) >= 0.02 ? (
                    <button
                      type="button"
                      className="mini-chip"
                      onClick={() => onUpdateFx({ balance: 0 })}
                    >
                      Center
                    </button>
                  ) : null}
                </div>
              </div>
              <RangeSlider
                id="balance-slider"
                min={-1}
                max={1}
                step={0.05}
                value={fx.balance}
                onChange={(v) => onUpdateFx({ balance: v })}
              />
            </div>
          </>
        ) : dockTab === 'mic' ? (
          <div className="card-box">
            <div className="ctrl-head">
              <strong>Live Microphone Mixer</strong>
              <span className="badge gold">Phase 2</span>
            </div>
            <p style={{ fontSize: '0.76rem', color: 'var(--muted)' }}>
              Sub-15 ms Windows WASAPI microphone monitoring with noise gate, 3-band vocal EQ,
              stereo reverb, and echo arrives in Phase 2 via the native Rust audio engine—completely
              isolated from backing-track pitch shift.
            </p>
          </div>
        ) : null}
      </div>
    </aside>
  )
}
