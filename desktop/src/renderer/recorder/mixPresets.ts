import { RAW_MIX, preset, styles, type ListeningMode, type MixSettings, type StudioStyle, type StyleSelection } from './mixEngine'
import { measureOverlapBacking, type StemAnalysis } from './smartMix'

const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v))
const toDb = (v: number) => 20 * Math.log10(Math.max(1e-5, v))

export type CustomMixFx = Omit<
  MixSettings,
  'inputGain' | 'vocalVolume' | 'musicVolume' | 'output' | 'hum' | 'syncOffsetMs' | 'audioOffsetMs'
>

export interface CustomMixPreset {
  id: string
  name: string
  /** Relative vocal-over-backing lead preference in dB (adapted per take to each song's loudness). */
  leadDb: number
  fx: CustomMixFx
}

const STORAGE_KEY = 'recorder.mixPresets.v1'
export const MIX_PRESETS_EVENT = 'recorder-mix-presets'

export function isCustomStyle(selection: StyleSelection): selection is `custom:${string}` {
  return selection.startsWith('custom:')
}

export function customPresetId(selection: StyleSelection): string | undefined {
  return isCustomStyle(selection) ? selection.slice('custom:'.length) : undefined
}

export function toCustomStyle(id: string): StyleSelection {
  return `custom:${id}`
}

export function isBuiltInStyle(selection: string): selection is StudioStyle {
  return (styles as readonly string[]).includes(selection)
}

export function loadCustomPresets(): CustomMixPreset[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return []
    const parsed = JSON.parse(raw)
    if (!Array.isArray(parsed)) return []
    return parsed.filter(
      (item): item is CustomMixPreset =>
        Boolean(item && typeof item.id === 'string' && typeof item.name === 'string' && item.fx && typeof item.fx === 'object'),
    )
  } catch {
    return []
  }
}

function writeCustomPresets(rows: CustomMixPreset[]): void {
  localStorage.setItem(STORAGE_KEY, JSON.stringify(rows))
  window.dispatchEvent(new Event(MIX_PRESETS_EVENT))
}

export function findCustomPreset(selection: StyleSelection | undefined): CustomMixPreset | undefined {
  if (!selection || !isCustomStyle(selection)) return undefined
  const id = customPresetId(selection)
  return loadCustomPresets().find((p) => p.id === id)
}

export function saveCustomPreset(item: CustomMixPreset): CustomMixPreset {
  const name = item.name.trim()
  if (!name) throw new Error('Preset name cannot be empty.')
  const rows = loadCustomPresets()
  const clean: CustomMixPreset = { ...item, name }
  const idx = rows.findIndex((r) => r.id === clean.id)
  const next = idx >= 0 ? rows.map((r, i) => (i === idx ? clean : r)) : [...rows, clean]
  writeCustomPresets(next)
  return clean
}

export function deleteCustomPreset(id: string): void {
  const rows = loadCustomPresets().filter((r) => r.id !== id)
  writeCustomPresets(rows)
}

export function extractCustomFx(mix: MixSettings): CustomMixFx {
  return {
    gate: mix.gate,
    deess: mix.deess,
    highpass: mix.highpass,
    mudCut: mix.mudCut,
    warmth: mix.warmth,
    clarity: mix.clarity,
    air: mix.air,
    saturation: mix.saturation,
    leveling: mix.leveling,
    compression: mix.compression,
    reverbSpace: mix.reverbSpace,
    reverb: mix.reverb,
    delayStyle: mix.delayStyle,
    delay: mix.delay,
    doubler: mix.doubler,
    ducking: mix.ducking,
    pocket: mix.pocket,
    musicBass: mix.musicBass,
    masterGlue: mix.masterGlue,
  }
}

/**
 * Captures the user's artistic FX signature plus their relative vocal-over-music
 * balance preference (in dB) from the current take.
 */
export function captureCustomPreset(
  name: string,
  mix: MixSettings,
  mode: ListeningMode,
  voice: StemAnalysis,
  music: StemAnalysis,
  syncOffsetMs: number,
  existingId?: string,
): CustomMixPreset {
  let leadDb = 2.0
  if (mode === 'headphones' && voice.active > -52 && music.active > -52 && mix.vocalVolume > 0 && mix.musicVolume > 0) {
    const overlapBacking = measureOverlapBacking(voice, music, syncOffsetMs)
    const bedAtVocalDb = overlapBacking + toDb(mix.musicVolume)
    const postFxVocalDb = voice.active + toDb(mix.inputGain) + mix.compression * 0.033 + toDb(mix.vocalVolume)
    leadDb = Math.round(clamp(postFxVocalDb - bedAtVocalDb, -4, 7) * 10) / 10
  }
  return {
    id: existingId ?? crypto.randomUUID(),
    name: name.trim(),
    leadDb,
    fx: extractCustomFx(mix),
  }
}

/** Builds a static MixSettings preview for live monitoring or fallback when no stem analysis is available. */
export function presetFromSelection(selection: StyleSelection, mode: ListeningMode): MixSettings {
  if (isCustomStyle(selection)) {
    const custom = findCustomPreset(selection)
    if (custom) {
      const room = mode === 'speakers'
      return {
        ...RAW_MIX,
        ...custom.fx,
        musicVolume: room ? 0 : 0.88,
        ...(room ? { ducking: 0, pocket: 0 } : {}),
      }
    }
    return preset('Studio Pop', mode)
  }
  return preset(isBuiltInStyle(selection) ? selection : 'Studio Pop', mode)
}
