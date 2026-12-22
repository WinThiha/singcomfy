import { VOCAL_SYNC_LIMIT_MS, type AudioStem } from './mixEngine'

// Match identical audio leaking into the mic, never a presumed vocal rhythm.
// Average each millisecond, then difference to suppress DC and low hum.
function windowMs(stem: AudioStem, start: number, width: number) {
  const { left, right, sampleRate } = stem
  let frame = Math.floor(start * sampleRate / 1000)
  if (Math.floor((start + width + 1) * sampleRate / 1000) > left.length) return
  const result = new Float32Array(width)
  let previous = 0
  for (let i = 0; i <= width; i++) {
    const end = Math.floor((start + i + 1) * sampleRate / 1000)
    const count = end - frame
    let sum = 0
    while (frame < end) {
      sum += left[frame] + right[frame]
      frame++
    }
    const avg = sum / (2 * count)
    if (i) result[i - 1] = avg - previous
    previous = avg
  }
  return result
}

export function estimateVocalSync(vocal: AudioStem | null, backing: AudioStem | null, durationSec: number) {
  if (!vocal || !backing || durationSec < 6) return
  const radius = VOCAL_SYNC_LIMIT_MS
  const width = 600
  const span = Math.floor(durationSec * 1000) - 2 * radius - width - 1
  const matches: number[] = []
  for (let i = 0; i < 7; i++) {
    const start = Math.floor(span * i / 6)
    const v = windowMs(vocal, start, width + 2 * radius)
    const m = windowMs(backing, start + radius, width)
    if (!v || !m) continue
    const energy = m.reduce((sum, x) => sum + x * x, 0)
    if (energy < 1e-6) continue
    const scores = new Float64Array(2 * radius + 1)
    let peak = 0
    for (let k = 0; k < scores.length; k++) {
      let dot = 0, power = 0
      for (let j = 0; j < width; j++) {
        const x = v[k + j]
        dot += x * m[j]
        power += x * x
      }
      if (power > 1e-6) scores[k] = Math.abs(dot) / Math.sqrt(energy * power)
      if (scores[k] > scores[peak]) peak = k
    }
    if (scores[peak] < 0.35 || scores.some((score, k) => Math.abs(k - peak) > 5 && score > scores[peak] * 0.8)) continue
    matches.push(radius - peak)
  }
  if (matches.length < 3) return
  const median = matches.sort((a, b) => a - b)[Math.floor(matches.length / 2)]
  if (matches.every(lag => Math.abs(lag - median) <= 5)) return median
}
