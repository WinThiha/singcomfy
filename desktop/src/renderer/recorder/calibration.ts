import type { AudioStem } from './mixEngine'

export const beats = [550, 1320, 1980, 2820, 3520]
export const manualBeats = [800, 1500, 2200, 2900, 3600]
export const REFERENCE_DURATION_MS = 4200
const pulse = Float32Array.from({ length: 1440 }, (_, i) =>
  .21 * Math.sin(Math.PI * i / 1440) * Math.sin(2 * Math.PI * (600 + i * .95) * i / 48000))

export function reference(times = beats) {
  const data = new Float32Array(Math.round(48000 * REFERENCE_DURATION_MS / 1000))
  for (const time of times) data.set(pulse, time * 48)
  return data
}

export function residual(stem: AudioStem | null, origin: number) {
  if (!stem || stem.sampleRate !== 48000) return
  const ref = pulse.filter((_, i) => i % 4 === 0)
  const energy = ref.reduce((sum, x) => sum + x * x, 0)
  const offsets: number[] = []
  for (const time of beats) {
    let score = .48, offset: number | undefined
    for (let lag = -1800; lag <= 6000; lag++) {
      const first = origin + time * 48 + lag * 4
      if (first < 0 || first + pulse.length > stem.left.length) continue
      let xx = 0, xy = 0
      for (let i = 0; i < ref.length; i++) {
        const x = stem.left[first + i * 4]
        xx += x * x
        xy += ref[i] * x
      }
      if (xx < .0022) continue
      const match = Math.abs(xy) / Math.sqrt(xx * energy)
      if (match > score) {
        score = match
        offset = Math.round(-lag / 12)
      }
    }
    if (offset !== undefined) offsets.push(offset)
  }
  offsets.sort((a, b) => a - b)
  if (offsets.length >= 3 && offsets.at(-1)! - offsets[0] <= 10) return offsets[Math.floor(offsets.length / 2)]
}
