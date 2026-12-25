import React, { useState } from 'react'
import { EQ_LABELS, EQ_PRESETS } from '@shared/constants'
import type { AbLoop, EqPreset, FxParams } from '@shared/types'
import { Icon } from './Icons'
import { RangeSlider } from './RangeSlider'

interface SoundStudioDockProps {
  fx: FxParams
  loop: AbLoop
  hasMedia: boolean
  liveRunning: boolean
  wsolaFallbackActive: boolean
  eqOpen: boolean
  customEqPresets: EqPreset[]
  engineStatusText: string
  engineDotTone: 'ok' | 'warn' | 'idle'
  statusToast: {
    message: string
    tone?: 'info' | 'warning' | 'error'
    savedPath?: string
  } | null
  onToggleEq: () => void
  onUpdateFx: (partial: Partial<FxParams>) => void
  onStepPitch: (delta: number) => void
  onResetAll: () => void
  onSaveCustomEq: (name: string, gains: number[]) => void
  onDeleteCustomEq: (name: string) => void
  onSetLoopA: () => void
  onSetLoopB: () => void
  onClearLoop: () => void
  onRevealFile: (path: string) => void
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
  eqOpen,
  customEqPresets,
  engineStatusText,
  engineDotTone,
  statusToast,
  onToggleEq,
  onUpdateFx,
  onStepPitch,
  onResetAll,
  onSaveCustomEq,
  onDeleteCustomEq,
  onSetLoopA,
  onSetLoopB,
  onClearLoop,
  onRevealFile,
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

  const updateEqBand = (index: number, value: number): void => {
    const gains = [...fx.eqGains]
    gains[index] = value
    onUpdateFx({ eqGains: gains, eqEnabled: true })
  }

  return (
    <section className="bottom-studio" aria-label="Audio console and equalizer">
      {eqOpen ? (
        <div className="eq-bay">
          <div className="eq-bay-panel eq-bay-bands">
            <div className="eq-bay-head">
              <div className="eq-bay-title-row">
                <span className="rack-label">10-Band Equalizer</span>
                <button
                  type="button"
                  className="switch"
                  aria-label="Enable 10-band equalizer"
                  aria-pressed={fx.eqEnabled}
                  onClick={() => onUpdateFx({ eqEnabled: !fx.eqEnabled })}
                />
              </div>

              <div className="eq-presets-inline" role="group" aria-label="EQ presets">
                {allPresets.map((preset) => (
                  <span key={preset.name} className="eq-preset-chip">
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
                        className="icon-btn eq-preset-del"
                        aria-label={`Delete preset ${preset.name}`}
                        onClick={() => onDeleteCustomEq(preset.name)}
                      >
                        <Icon name="close" />
                      </button>
                    ) : null}
                  </span>
                ))}
                <button
                  type="button"
                  className="mini-chip"
                  aria-pressed={savingEq}
                  onClick={() => setSavingEq((s) => !s)}
                >
                  + Save
                </button>
              </div>
            </div>

            {savingEq ? (
              <form
                className="eq-save-form"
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
                  className="rec-select"
                  value={presetName}
                  onChange={(e) => setPresetName(e.target.value)}
                  placeholder="Custom EQ preset name…"
                  aria-label="Custom EQ preset name"
                />
                <button type="submit" className="btn-primary">
                  Save
                </button>
              </form>
            ) : null}

            <div className={`eq-faders eq-faders-wide${fx.eqEnabled ? '' : ' disabled'}`}>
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
          </div>

          <div className="eq-bay-panel eq-bay-engine">
            <div className="eq-bay-head">
              <span className="rack-label">Output &amp; DSP Engine</span>
              <button type="button" className="mini-chip" onClick={onResetAll}>
                <Icon name="reload" />
                Reset all
              </button>
            </div>

            <div className="eq-engine-grid">
              <div className="eq-mini-slider">
                <div className="ctrl-head">
                  <label htmlFor="boost-slider">Output Boost</label>
                  <button
                    type="button"
                    className="mono eq-val-reset"
                    title="Click to reset to 0 dB"
                    onClick={() => onUpdateFx({ gainDb: 0 })}
                  >
                    {fx.gainDb > 0 ? `+${fx.gainDb}` : fx.gainDb} dB
                  </button>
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

              <div className="eq-mini-slider">
                <div className="ctrl-head">
                  <label htmlFor="balance-slider">Stereo Balance</label>
                  <button
                    type="button"
                    className="mono eq-val-reset"
                    title="Click to center"
                    onClick={() => onUpdateFx({ balance: 0 })}
                  >
                    {balLabel}
                  </button>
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
            </div>

            <div className="eq-engine-controls">
              <label className="eq-inline-field">
                <span>Pitch profile</span>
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
              </label>

              <div className="eq-switches-row">
                <div className="switch-row compact">
                  <span>Formant{wsolaFallbackActive ? ' (N/A)' : ''}</span>
                  <button
                    type="button"
                    className="switch"
                    disabled={wsolaFallbackActive}
                    aria-label="Formant preservation"
                    aria-pressed={!wsolaFallbackActive && fx.formantPreserve}
                    onClick={() => onUpdateFx({ formantPreserve: !fx.formantPreserve })}
                  />
                </div>
                <div className="switch-row compact">
                  <span>Bypass</span>
                  <button
                    type="button"
                    className="switch"
                    aria-label="Master bypass"
                    aria-pressed={fx.masterBypass}
                    onClick={() => onUpdateFx({ masterBypass: !fx.masterBypass })}
                  />
                </div>
              </div>
            </div>
          </div>
        </div>
      ) : null}

      <div className="console-bar">
        <div className="console-left">
          <div className="console-module" role="group" aria-label="Key and pitch">
            <span className="console-lbl">Key</span>
            <button
              type="button"
              className="console-step"
              onClick={() => onStepPitch(-1)}
              aria-label="Lower key by 1 semitone"
              title="Lower key (−1 st)"
            >
              <Icon name="minus" />
            </button>
            <button
              type="button"
              className={`console-key-val mono${Math.abs(fx.pitchSemitones) > 0.01 ? ' shifted' : ''}`}
              onClick={() => onUpdateFx({ pitchSemitones: 0 })}
              title="Click to reset key to 0"
            >
              {fmtSemis(fx.pitchSemitones)} st
            </button>
            <button
              type="button"
              className="console-step"
              onClick={() => onStepPitch(1)}
              aria-label="Raise key by 1 semitone"
              title="Raise key (+1 st)"
            >
              <Icon name="plus" />
            </button>
            <div className="console-key-chips">
              <button
                type="button"
                className="mini-chip"
                aria-pressed={Math.abs(fx.pitchSemitones + 5) < 0.01}
                onClick={() => onUpdateFx({ pitchSemitones: -5 })}
                title="Male −5 semitones"
              >
                −5
              </button>
              <button
                type="button"
                className="mini-chip"
                onClick={() => onStepPitch(-0.5)}
                title="Down half semitone"
              >
                −½
              </button>
              <button
                type="button"
                className="mini-chip"
                onClick={() => onStepPitch(0.5)}
                title="Up half semitone"
              >
                +½
              </button>
              <button
                type="button"
                className="mini-chip"
                aria-pressed={Math.abs(fx.pitchSemitones - 5) < 0.01}
                onClick={() => onUpdateFx({ pitchSemitones: 5 })}
                title="Female +5 semitones"
              >
                +5
              </button>
            </div>
          </div>

          <div className="console-module console-vocal">
            <label htmlFor="vocal-slider" className="console-lbl">
              Vocal
            </label>
            <div className="console-slider-wrap">
              <RangeSlider
                id="vocal-slider"
                min={0}
                max={100}
                step={1}
                value={vocalPct}
                ariaValueText={`${vocalPct} percent vocal removal`}
                onChange={(v) => onUpdateFx({ vocalRemoval: v / 100 })}
              />
            </div>
            <button
              type="button"
              className="mini-chip mono"
              aria-pressed={vocalPct > 5}
              onClick={() => onUpdateFx({ vocalRemoval: fx.vocalRemoval > 0.05 ? 0 : 0.85 })}
              title="Toggle vocal remover (0% / 85%)"
            >
              {vocalPct === 0 ? 'Off' : `${vocalPct}%`}
            </button>
          </div>

          <div className="console-module console-speed">
            <label htmlFor="speed-slider" className="console-lbl">
              Speed
            </label>
            <div className="console-slider-wrap sm">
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
            <button
              type="button"
              className="mini-chip mono"
              aria-pressed={tempoPct !== 100}
              onClick={() => onUpdateFx({ tempo: 1 })}
              title="Click to reset speed to 100%"
            >
              {tempoPct}%
            </button>
          </div>

          <div className="console-module console-loop" role="group" aria-label="A–B Loop">
            <span className="console-lbl">Loop</span>
            <button
              type="button"
              className={`mini-chip${loop.a !== null ? ' is-set' : ''}`}
              disabled={!hasMedia}
              onClick={onSetLoopA}
              title="Set loop start A"
            >
              {loop.a !== null ? `A ${fmtSec(loop.a)}` : 'A'}
            </button>
            <button
              type="button"
              className={`mini-chip${loop.b !== null ? ' is-set' : ''}`}
              disabled={!hasMedia || loop.a === null}
              onClick={onSetLoopB}
              title="Set loop end B"
            >
              {loop.b !== null ? `B ${fmtSec(loop.b)}` : 'B'}
            </button>
            {loop.a !== null ? (
              <button
                type="button"
                className="icon-btn"
                style={{ inlineSize: 20, minBlockSize: 20 }}
                onClick={onClearLoop}
                aria-label="Clear loop"
                title="Clear A–B loop"
              >
                <Icon name="close" />
              </button>
            ) : null}
          </div>
        </div>

        <div className="console-right">
          {statusToast ? (
            <span
              className={`console-status toast ${statusToast.tone ?? 'info'}`}
              role="status"
            >
              {statusToast.savedPath ? (
                <button
                  type="button"
                  className="mini-chip"
                  onClick={() => onRevealFile(statusToast.savedPath!)}
                >
                  Show in Folder
                </button>
              ) : null}
              <span className="console-status-text">{statusToast.message}</span>
            </span>
          ) : (
            <span className="console-status" title={engineStatusText}>
              <i
                className={`status-dot${engineDotTone === 'warn' ? ' warn' : engineDotTone === 'idle' ? ' idle' : ''}`}
                aria-hidden="true"
              />
              <span className="console-status-text">{engineStatusText}</span>
            </span>
          )}

          <button
            type="button"
            className={`btn-soft console-eq-btn${eqOpen ? ' active' : ''}`}
            aria-pressed={eqOpen}
            onClick={onToggleEq}
            title="Toggle 10-Band Equalizer & Engine options"
          >
            <Icon name="sliders" />
            <span>EQ</span>
            {fx.eqEnabled ? <span className="eq-on-dot" aria-hidden="true" /> : null}
          </button>
        </div>
      </div>
    </section>
  )
}
