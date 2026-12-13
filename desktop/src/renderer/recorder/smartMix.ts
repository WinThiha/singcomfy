import { preset, type AudioStem, type MixSettings, type ListeningMode, type StudioStyle } from './mixEngine'

const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v))
const db = (v: number) => Math.round(20 * Math.log10(Math.max(0.00001, v)))

// Only notch a persistent narrow tone, not a single low note. Check both
// mains frequencies against nearby bins across the take without a full FFT.
function humFrequency(stem: AudioStem | null): number {
  if (!stem || stem.left.length < stem.sampleRate * 2) return 0
  const { left, sampleRate } = stem
  const length = Math.floor(sampleRate / 2)
  const bins = [44, 50, 56, 60, 66].map(hz => 2 * Math.cos(2 * Math.PI * hz / sampleRate))
  let fifty = 0, sixty = 0
  for (let n = 0; n < 12; n++) {
    const start = Math.floor((left.length - length) * n / 11)
    const [a, b, c, d, e] = bins.map(coeff => {
      let previous = 0, older = 0
      for (let i = start; i < start + length; i++) {
        const current = left[i] + coeff * previous - older
        older = previous
        previous = current
      }
      return (previous ** 2 + older ** 2 - coeff * previous * older) / length ** 2
    })
    if (b > 0.000001 && b > 6 * Math.max(a, c)) fifty++
    if (d > 0.000001 && d > 6 * Math.max(c, e)) sixty++
  }
  return fifty >= 8 ? 50 : sixty >= 8 ? 60 : 0
}

// Measure 50 ms windows on the original tracks. Keep the time order for
// matching backing levels to sung passages and building the vocal envelope.
export function measure(stem: AudioStem | null, duration: number, vocal = false) {
  const wave = new Float32Array(180)
  const windows: number[] = []
  const noisyWindows: number[] = []
  const warnings: string[] = []
  let peak = 0, clipped = 0, consecutive = 0
  let energy = 0, rumble = 0, body = 0, presence = 0
  if (stem) {
    const { left, right, sampleRate } = stem
    const block = Math.round(sampleRate / 20)
    // One-pole band estimates for low rumble, vocal body and upper presence.
    const alpha = (hz: number) => 1 - Math.exp(-2 * Math.PI * hz / sampleRate)
    const low = alpha(80), mid = alpha(400), high = alpha(2500)
    let bass = 0, warm = 0, dull = 0
    for (let start = 0; start < left.length; start += block) {
      let sum = 0, localPeak = 0, upperEnergy = 0
      const end = Math.min(start + block, left.length)
      for (let i = start; i < end; i++) {
        const l = left[i], r = right[i]
        const magnitude = Math.max(Math.abs(l), Math.abs(r))
        sum += (l * l + r * r) / 2
        localPeak = Math.max(localPeak, magnitude)
        if (!vocal) continue
        consecutive = magnitude >= 0.999 ? consecutive + 1 : 0
        if (consecutive === 3) clipped++
        bass += low * (l - bass)
        warm += mid * (l - warm)
        dull += high * (l - dull)
        rumble += bass * bass
        body += (warm - bass) ** 2
        upperEnergy += (l - dull) ** 2
        energy += l * l
      }
      const bucket = Math.min(wave.length - 1, Math.floor(start * wave.length / (sampleRate * duration)))
      wave[bucket] = Math.max(wave[bucket], localPeak)
      peak = Math.max(peak, localPeak)
      presence += upperEnergy
      const rms = Math.sqrt(sum / (end - start))
      const level = db(rms)
      windows.push(level)
      // A sustained quiet note is not evidence of background noise. Look for
      // broadband energy and irregular peaks together in the quiet windows.
      if (vocal && upperEnergy > sum * 0.1 && localPeak > rms * 2.1) noisyWindows.push(level)
    }
  }
  const sorted = windows.slice().sort((a, b) => a - b)
  const floor = sorted[Math.floor(sorted.length * 0.1)] ?? -100
  const loud = sorted[Math.floor(sorted.length * 0.95)] ?? -100
  const gate = Math.max(-50, Math.min(floor + 8, loud - 18))
  const activeWindows = sorted.filter(level => level > gate)
  const active = percentile(activeWindows, 0.8)
  const spread = active - percentile(activeWindows, 0.2)
  const noisy = windows.length >= 40 && floor > -44 &&
    noisyWindows.filter(level => level <= floor + 3).length >= windows.length * 0.08
  if (vocal && clipped) warnings.push('Possible mic clipping. Lower the input level before your next take.')
  if (vocal && noisy) warnings.push('Quiet sections are loud. Check for background noise or speaker bleed.')
  if (vocal && active <= -50) warnings.push('No clear microphone signal detected.')

  // One correction in dB per half second. Ignore isolated hits and pauses.
  const curve = new Float32Array(vocal ? Math.ceil(windows.length / 10) : 0)
  for (let i = 0; i < curve.length; i++) {
    const phrase = windows.slice(i * 10, i * 10 + 10).filter(level => level > gate)
    if (phrase.length < 4) continue
    const level = percentile(phrase.sort((a, b) => a - b), 0.7)
    curve[i] = clamp(active - level, -5, noisy || clipped ? 0 : 6)
  }
  // Each point covers 200 ms. Ignore single transients. Look ahead one
  // point, hold through short breaths and release gradually into solos.
  const duck = new Float32Array(vocal ? Math.ceil(windows.length / 4) : 0)
  const threshold = Math.max(gate, active - 19, noisy ? floor + 7 : -50)
  for (let i = 0; i < duck.length; i++) {
    const sung = windows.slice(i * 4, i * 4 + 4).filter(level => level > threshold)
    if (sung.length < 2) continue
    const depth = clamp(0.75 + (active - Math.max(...sung)) / 32, 0.45, 1)
    for (let j = Math.max(0, i - 1); j <= Math.min(duck.length - 1, i + 7); j++) {
      const weight = j < i ? 0.45 : j <= i + 3 ? 1 : (i + 8 - j) / 5
      duck[j] = Math.max(duck[j], depth * weight)
    }
  }
  return {
    wave, windows, curve: { voice: curve, duck }, gate, warnings, noisy, clipped, active, spread,
    hum: vocal ? humFrequency(stem) : 0, crest: db(peak) - active,
    brightness: Math.round(clamp(180 * Math.sqrt(presence / Math.max(energy, 1e-10)), 0, 100)),
    bassHeavy: body > energy * 0.48, rumble: rumble > energy * 0.3,
  }
}

function percentile(sorted: number[], fraction: number) {
  return sorted[Math.floor(sorted.length * fraction)] ?? -100
}

type Reading = ReturnType<typeof measure>
export function suggest(
  style: StudioStyle, mode: ListeningMode, voice: Reading, music: Reading,
  heldVoice?: number, syncOffsetMs = 0, heldMusic?: number,
): MixSettings {
  const s = preset(style, mode)
  if (style === 'Raw' || voice.active <= -50) return s
  s.hum = voice.hum
  s.highpass = voice.rumble ? 105 : 75
  const maxGain = voice.clipped ? 1 : voice.noisy ? 1.15 : mode === 'headphones' ? 4 : 1.8
  s.vocalVolume = heldVoice ?? Math.round(100 * clamp(10 ** ((-17 - voice.active) / 20), 0.4, maxGain)) / 100
  s.leveling = mode === 'speakers' ? 0 : clamp((voice.spread - 3) * 6, 0, 75)
  s.compression = clamp(s.compression + (voice.crest - 12) * 2, 8, 65)
  s.clarity = clamp(s.clarity + Math.round((38 - voice.brightness) * 0.4) - (voice.noisy ? 8 : 0), 0, 60)
  s.warmth = clamp(s.warmth + Math.round((voice.brightness - 50) / 4) - (voice.bassHeavy ? 10 : 0), 0, 55)
  if (mode === 'headphones' && music.active > -50 && s.vocalVolume > 0) {
    // Instrumental intros and solos should not set the backing level.
    const offset = Math.round(syncOffsetMs / 50)
    const overlap = music.windows.filter((level, i) => level > music.gate && voice.windows[i - offset] > voice.gate)
    const backing = overlap.length >= 10 ? percentile(overlap.sort((a, b) => a - b), 0.8) : music.active
    // The Music slider controls the instrumental bed. Only the ducking
    // envelope depends on vocal level, so a distant mic cannot mute a solo.
    s.musicVolume = heldMusic ?? Math.round(100 * clamp(10 ** ((-16 - music.active) / 20), 0.72, 1.2)) / 100
    const difference = backing + db(s.musicVolume) - voice.active - db(s.vocalVolume)
    s.ducking = s.musicVolume ? clamp(55 + difference * 7, 20, 100) : 0
    // Match the estimated active stereo mix to -15 dBFS RMS. Apply the
    // trim before the limiter, identically in preview and export.
    const vocals = s.vocalVolume * 10 ** (voice.active / 20)
    const bed = s.musicVolume * 10 ** ((backing - 3.75 * s.ducking / 100) / 20)
    const rms = Math.hypot(vocals, bed)
    s.output = Math.round(100 * clamp(10 ** (-15 / 20) / rms, 0.5, 1)) / 100
  }
  return s
}
