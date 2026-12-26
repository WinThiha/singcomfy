import { RAW_MIX, preset, type AudioStem, type MixCurves, type MixSettings, type ListeningMode, type StudioStyle } from './mixEngine'
import type { CustomMixPreset } from './mixPresets'

const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v))
const toDb = (v: number) => 20 * Math.log10(Math.max(1e-5, v))

// Only notch a persistent narrow tone, not a single low note. Check both
// mains frequencies against nearby bins across the take without a full FFT.
function humFrequency(stem: AudioStem | null): number {
  if (!stem || stem.left.length < stem.sampleRate * 2) return 0
  const { left, sampleRate } = stem
  const length = Math.floor(sampleRate / 2)
  const bins = [44, 50, 56, 60, 66].map((hz) => 2 * Math.cos((2 * Math.PI * hz) / sampleRate))
  let fifty = 0, sixty = 0
  for (let n = 0; n < 12; n++) {
    const start = Math.floor(((left.length - length) * n) / 11)
    const [a, b, c, d, e] = bins.map((coeff) => {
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

function percentile(sorted: number[], fraction: number): number {
  if (!sorted.length) return -100
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.floor(sorted.length * fraction)))
  return sorted[idx]
}

export interface StemAnalysis {
  wave: Float32Array
  /** 50 ms perceptual (K-weighted) loudness windows in dBFS. */
  windows: number[]
  curve: MixCurves
  gate: number
  floor: number
  snr: number
  warnings: string[]
  noisy: boolean
  clipped: boolean
  /** Active K-weighted loudness (80th percentile of active singing/music windows) in dBFS. */
  active: number
  /** Dynamic range spread (p85 - p20 of active windows) in dB. */
  spread: number
  hum: number
  crest: number
  /** Perceptual band ratios measured strictly on active vocal windows (0..100). */
  mudScore: number
  warmthScore: number
  presenceScore: number
  sibilanceScore: number
  airScore: number
  rumble: boolean
}

/**
 * High-resolution acoustic & spectral analyzer.
 * Runs a single fast pass over PCM to profile spectral balance, SNR, sibilance,
 * and build glitch-free 20ms/40ms/50ms automation curves for live preview and export.
 */
export function measure(stem: AudioStem | null, duration: number, vocal = false): StemAnalysis {
  const wave = new Float32Array(180)
  const windows50: number[] = []
  const win20Db: number[] = []
  const win20SibRatio: number[] = []
  const win20SibDb: number[] = []
  const noisyWindows: number[] = []
  const warnings: string[] = []

  let peak = 0, clipped = 0, consecutive = 0
  // Active-window spectral accumulators (updated per 20 ms frame, filtered after threshold detection)
  const frameTotal: number[] = []
  const frameRumble: number[] = []
  const frameWarm: number[] = []
  const frameMud: number[] = []
  const framePres: number[] = []
  const frameSib: number[] = []
  const frameAir: number[] = []

  if (stem && stem.left.length > 0 && stem.sampleRate > 0) {
    const { left, right, sampleRate } = stem
    const block20 = Math.max(1, Math.round(sampleRate * 0.02)) // 20 ms resolution

    // One-pole crossover filters for clean band energy estimation
    const alpha = (hz: number) => 1 - Math.exp((-2 * Math.PI * hz) / sampleRate)
    const a90 = alpha(90)
    const a210 = alpha(210)
    const a480 = alpha(480)
    const a2000 = alpha(2000)
    const a4800 = alpha(4800)
    const a9500 = alpha(9500)
    // Approximate K-weighting for perceptual loudness (60 Hz HPF + 1.6 kHz shelf)
    const kHpA = Math.exp((-2 * Math.PI * 60) / sampleRate)
    const kHsA = alpha(1600)

    let lp90 = 0, lp210 = 0, lp480 = 0, lp2000 = 0, lp4800 = 0, lp9500 = 0
    let kHpInL = 0, kHpOutL = 0, kHsL = 0
    let kHpInR = 0, kHpOutR = 0, kHsR = 0

    let accum50Sum = 0
    let accum50Count = 0
    const block50Samples = Math.max(1, Math.round(sampleRate * 0.05))

    for (let start = 0; start < left.length; start += block20) {
      const end = Math.min(start + block20, left.length)
      const count = end - start
      let sumRaw = 0, sumK = 0, localPeak = 0
      let eRumble = 0, eWarm = 0, eMud = 0, ePres = 0, eSib = 0, eAir = 0

      for (let i = start; i < end; i++) {
        const l = left[i], r = right[i]
        const mag = Math.max(Math.abs(l), Math.abs(r))
        if (mag > localPeak) localPeak = mag
        sumRaw += 0.5 * (l * l + r * r)

        // Perceptual K-weighted energy (for both vocal and backing loudness!)
        const yL = kHpA * (kHpOutL + l - kHpInL); kHpInL = l; kHpOutL = yL
        kHsL += kHsA * (yL - kHsL)
        const kL = yL + 0.58 * (yL - kHsL)

        const yR = kHpA * (kHpOutR + r - kHpInR); kHpInR = r; kHpOutR = yR
        kHsR += kHsA * (yR - kHsR)
        const kR = yR + 0.58 * (yR - kHsR)
        const kSq = 0.5 * (kL * kL + kR * kR)
        sumK += kSq

        accum50Sum += kSq
        accum50Count++
        if (accum50Count >= block50Samples) {
          windows50.push(toDb(Math.sqrt(accum50Sum / accum50Count)))
          accum50Sum = 0
          accum50Count = 0
        }

        if (!vocal) continue
        consecutive = mag >= 0.998 ? consecutive + 1 : 0
        if (consecutive === 3) clipped++

        lp90 += a90 * (l - lp90)
        lp210 += a210 * (l - lp210)
        lp480 += a480 * (l - lp480)
        lp2000 += a2000 * (l - lp2000)
        lp4800 += a4800 * (l - lp4800)
        lp9500 += a9500 * (l - lp9500)

        const bRumble = lp90
        const bWarm = lp210 - lp90
        const bMud = lp480 - lp210
        const bPres = lp4800 - lp2000
        const bSib = lp9500 - lp4800
        const bAir = l - lp9500

        eRumble += bRumble * bRumble
        eWarm += bWarm * bWarm
        eMud += bMud * bMud
        ePres += bPres * bPres
        eSib += bSib * bSib
        eAir += bAir * bAir
      }

      const bucket = Math.min(wave.length - 1, Math.floor((start * wave.length) / Math.max(1, sampleRate * duration)))
      if (localPeak > wave[bucket]) wave[bucket] = localPeak
      if (localPeak > peak) peak = localPeak

      const rmsK = Math.sqrt(sumK / count)
      const level20 = toDb(rmsK)
      win20Db.push(level20)

      if (vocal) {
        const rmsRaw = Math.sqrt(sumRaw / count)
        const sibRms = Math.sqrt(eSib / count)
        const bodyRms = Math.sqrt((eWarm + eMud + ePres) / count)
        win20SibDb.push(toDb(sibRms))
        win20SibRatio.push(sibRms / Math.max(bodyRms, 1e-5))
        frameTotal.push(sumRaw)
        frameRumble.push(eRumble)
        frameWarm.push(eWarm)
        frameMud.push(eMud)
        framePres.push(ePres)
        frameSib.push(eSib)
        frameAir.push(eAir)

        if ((eSib + eAir) > sumRaw * 0.08 && localPeak > rmsRaw * 2.1) {
          noisyWindows.push(level20)
        }
      }
    }
    if (accum50Count > 0) {
      windows50.push(toDb(Math.sqrt(accum50Sum / accum50Count)))
    }
  }

  const sorted50 = windows50.slice().sort((a, b) => a - b)
  const floor = percentile(sorted50, 0.1)
  const loud = percentile(sorted50, 0.95)
  const gateThreshold = Math.max(-52, Math.min(floor + 9, loud - 20))
  const activeWin50 = sorted50.filter((lv) => lv > gateThreshold)
  const active = percentile(activeWin50, 0.78)
  const spread = Math.max(0, percentile(activeWin50, 0.85) - percentile(activeWin50, 0.2))
  const snr = Math.max(0, active - floor)
  const noisy = win20Db.length >= 100 && floor > -44 && snr < 22 &&
    noisyWindows.filter((lv) => lv <= floor + 4).length >= win20Db.length * 0.08

  if (vocal && clipped) warnings.push('Possible mic clipping. Lower input gain slightly before your next take.')
  if (vocal && noisy) warnings.push('Background noise detected — Smart Gate is cleaning up pauses automatically.')
  if (vocal && active <= -52) warnings.push('No clear microphone signal detected.')

  // ===== SPECTRAL PROFILING ON ACTIVE VOCAL FRAMES ONLY =====
  let totE = 0, rumE = 0, warmE = 0, mudE = 0, presE = 0, sibE = 0, airE = 0
  const activeSibRatios: number[] = []
  if (vocal) {
    const specThresh = Math.max(gateThreshold, active - 16)
    for (let i = 0; i < win20Db.length; i++) {
      if (win20Db[i] <= specThresh) continue
      totE += frameTotal[i]
      rumE += frameRumble[i]
      warmE += frameWarm[i]
      mudE += frameMud[i]
      presE += framePres[i]
      sibE += frameSib[i]
      airE += frameAir[i]
      activeSibRatios.push(win20SibRatio[i])
    }
  }
  const safeTot = Math.max(totE, 1e-10)
  const mudScore = Math.round(clamp(160 * Math.sqrt(mudE / safeTot), 0, 100))
  const warmthScore = Math.round(clamp(180 * Math.sqrt(warmE / safeTot), 0, 100))
  const presenceScore = Math.round(clamp(220 * Math.sqrt(presE / safeTot), 0, 100))
  activeSibRatios.sort((a, b) => a - b)
  const p92Sib = percentile(activeSibRatios, 0.92)
  const sibilanceScore = Math.round(clamp((p92Sib > 0 ? p92Sib : 0) * 140, 0, 100))
  const airScore = Math.round(clamp(420 * Math.sqrt(airE / safeTot), 0, 100))
  const rumble = rumE > safeTot * 0.22

  // ===== CURVE 1: SMART NOISE GATE / EXPANDER (20 ms resolution, lookahead + hold + smooth release) =====
  const gateCurve = new Float32Array(vocal ? win20Db.length : 0)
  if (vocal && win20Db.length > 0) {
    const openDb = Math.max(floor + 7.5, active - 26, -50)
    const holdDb = Math.max(floor + 4.5, openDb - 4.0)
    const closeDb = floor + 2.0
    const kneeSpan = Math.max(2.5, holdDb - closeDb)
    let state = 0 // 0 = closed, 1 = open
    let holdFrames = 0
    for (let i = 0; i < win20Db.length; i++) {
      // 20 ms lookahead prevents chopping initial consonants/breaths
      const ahead = Math.max(win20Db[i], win20Db[Math.min(win20Db.length - 1, i + 1)])
      if (ahead >= openDb) {
        state = Math.min(1, state + 0.65) // fast natural open (~20-40ms)
        holdFrames = 9 // 180 ms hold
      } else if (ahead >= holdDb && holdFrames > 0) {
        state = Math.min(1, state + 0.35)
        holdFrames = Math.max(holdFrames - 1, 4)
      } else if (holdFrames > 0) {
        holdFrames--
      } else {
        // Soft-knee expansion above room floor; closes cleanly to 0 on room noise
        const proximity = clamp((ahead - closeDb) / kneeSpan, 0, 1) * 0.3
        state = Math.max(proximity, state * 0.84)
        if (state < 0.01) state = 0
      }
      gateCurve[i] = state
    }
  }

  // ===== CURVE 2: DYNAMIC DE-ESSER (20 ms resolution, triggers strictly on harsh S/SH/T) =====
  const deessCurve = new Float32Array(vocal ? win20Db.length : 0)
  if (vocal && win20Db.length > 0) {
    const sibFloorDb = active - 24
    let env = 0
    for (let i = 0; i < win20Db.length; i++) {
      const ratio = win20SibRatio[i]
      const sibDb = win20SibDb[i]
      let target = 0
      if (sibDb > sibFloorDb && ratio > 0.28) {
        target = clamp((ratio - 0.28) / 0.52, 0, 1)
      }
      // Fast attack (20 ms) to catch sharp 'S', quick release (40-60 ms) to leave vowels crystal clear
      env = target > env ? env + (target - env) * 0.85 : env * 0.55
      deessCurve[i] = env
    }
  }

  // ===== CURVE 3: SMOOTH VOCAL RIDER / LEVELER (40 ms resolution, smoothed over 240 ms phrases) =====
  const riderLen = vocal ? Math.ceil(win20Db.length / 2) : 0
  const voiceCurve = new Float32Array(riderLen)
  if (vocal && riderLen > 0) {
    const rawRider = new Float32Array(riderLen)
    const riderThresh = Math.max(gateThreshold, active - 21)
    const maxBoost = clipped ? 0 : noisy ? 2.5 : 6.5
    for (let i = 0; i < riderLen; i++) {
      // Rolling 240 ms phrase window around i
      const from = Math.max(0, i * 2 - 5)
      const to = Math.min(win20Db.length, i * 2 + 7)
      let sum = 0, count = 0
      for (let j = from; j < to; j++) {
        if (win20Db[j] > riderThresh) {
          sum += win20Db[j]
          count++
        }
      }
      if (count >= 3) {
        const localLevel = sum / count
        rawRider[i] = clamp((active - localLevel) * 0.78, -5.5, maxBoost)
      } else {
        rawRider[i] = 0 // never boost silence/room tone
      }
    }
    // Smooth transitions so vocal leveling is 100% invisible
    let smooth = 0
    for (let i = 0; i < riderLen; i++) {
      smooth += (rawRider[i] - smooth) * 0.28
      voiceCurve[i] = smooth
    }
  }

  // ===== CURVE 4 & 5: BACKING DUCKING + REVERB/DELAY SEND DUCKING (50 ms resolution) =====
  const duckCurve = new Float32Array(vocal ? windows50.length : 0)
  const fxDuckCurve = new Float32Array(vocal ? windows50.length : 0)
  if (vocal && windows50.length > 0) {
    const duckThresh = Math.max(gateThreshold, active - 20, noisy ? floor + 7 : -52)
    let hold = 0
    let env = 0
    for (let i = 0; i < windows50.length; i++) {
      // 50 ms lookahead for backing ducking
      const ahead = Math.max(windows50[i], windows50[Math.min(windows50.length - 1, i + 1)])
      if (ahead > duckThresh) {
        const intensity = clamp(0.65 + (ahead - (active - 12)) / 24, 0.55, 1)
        env = Math.max(env + (intensity - env) * 0.55, env)
        hold = 5 // 250 ms breath hold
      } else if (hold > 0) {
        hold--
      } else {
        env *= 0.88 // ~550 ms smooth bloom back into solos/breaks
        if (env < 0.01) env = 0
      }
      duckCurve[i] = env
    }

    // FX ducking: tight to active syllables so tails bloom immediately on phrase endings
    let fxEnv = 0
    for (let i = 0; i < windows50.length; i++) {
      const level = windows50[i]
      const target = level > duckThresh + 2 ? clamp((level - duckThresh) / 14, 0, 1) : 0
      fxEnv = target > fxEnv ? fxEnv + (target - fxEnv) * 0.65 : fxEnv * 0.78
      if (fxEnv < 0.01) fxEnv = 0
      fxDuckCurve[i] = fxEnv
    }
  }

  return {
    wave,
    windows: windows50,
    curve: {
      voice: voiceCurve,
      gate: gateCurve,
      deess: deessCurve,
      duck: duckCurve,
      fxDuck: fxDuckCurve,
    },
    gate: gateThreshold,
    floor,
    snr,
    warnings,
    noisy,
    clipped: clipped > 0,
    active,
    spread,
    hum: vocal ? humFrequency(stem) : 0,
    crest: Math.max(0, toDb(peak) - active),
    mudScore,
    warmthScore,
    presenceScore,
    sibilanceScore,
    airScore,
    rumble,
  }
}

export function measureOverlapBacking(voice: StemAnalysis, music: StemAnalysis, syncOffsetMs: number): number {
  const offset = Math.round(syncOffsetMs / 50)
  const overlap = music.windows.filter((lv, i) => lv > music.gate && (voice.windows[i - offset] ?? -100) > voice.gate)
  return overlap.length >= 10
    ? percentile(overlap.slice().sort((a, b) => a - b), 0.78)
    : music.active
}

/**
 * Applies a saved Custom Preset while adapting take-dependent calibration per recording:
 * keeps the user's exact EQ/dynamics/space/width signature, while re-normalizing mic input trim,
 * mains hum notch, vocal-over-music balance (using the preset's saved leadDb), and -14 LUFS output.
 */
export function applyCustomPreset(
  custom: CustomMixPreset,
  mode: ListeningMode,
  voice: StemAnalysis,
  music: StemAnalysis,
  heldVoice?: number,
  syncOffsetMs = 0,
  heldMusic?: number,
): MixSettings {
  const room = mode === 'speakers'
  const s: MixSettings = {
    ...RAW_MIX,
    ...custom.fx,
    musicVolume: room ? 0 : 0.88,
    ...(room ? { ducking: 0, pocket: 0 } : {}),
  }
  if (voice.active <= -52) return s

  // 1. Auto-adapt pre-FX input trim & hum notch to this specific recording
  const maxTrim = voice.clipped ? 1.4 : room ? 2.2 : 6.0
  const targetInputDb = room ? -16.5 : -18.0
  s.inputGain = Math.round(100 * clamp(10 ** ((targetInputDb - voice.active) / 20), 0.35, maxTrim)) / 100
  s.hum = voice.hum

  // 2. Auto-adapt vocal/music faders & master output to this song's loudness while preserving custom.leadDb
  const postFxVocalDb = voice.active + toDb(s.inputGain) + s.compression * 0.033
  if (!room && music.active > -52) {
    const overlapBacking = measureOverlapBacking(voice, music, syncOffsetMs)
    s.musicVolume = heldMusic ?? Math.round(100 * clamp(10 ** ((-16.5 - music.active) / 20), 0.35, 1.9)) / 100
    const bedAtVocalDb = overlapBacking + toDb(s.musicVolume)
    const desiredVocalDb = clamp(bedAtVocalDb + custom.leadDb, -26.0, -11.0)
    s.vocalVolume = heldVoice ?? Math.round(100 * clamp(10 ** ((desiredVocalDb - postFxVocalDb) / 20), 0.35, 2.8)) / 100

    const vocalLin = s.vocalVolume * 10 ** (postFxVocalDb / 20)
    const duckedBedLin = s.musicVolume * 10 ** ((overlapBacking - 2.6 * (s.ducking / 100)) / 20)
    const combinedRms = Math.hypot(vocalLin, duckedBedLin)
    const glueBoost = 10 ** ((s.masterGlue * 0.018) / 20)
    s.output = Math.round(100 * clamp(10 ** (-14.2 / 20) / Math.max(combinedRms * glueBoost, 1e-4), 0.55, 1.8)) / 100
  } else {
    s.vocalVolume = heldVoice ?? 1.0
    const glueBoostDb = s.masterGlue * 0.018
    s.output = Math.round(100 * clamp(10 ** (-14.5 / 20) / Math.max(10 ** ((postFxVocalDb + glueBoostDb) / 20), 1e-4), 0.65, 1.35)) / 100
  }

  return s
}

export function suggest(
  style: StudioStyle,
  mode: ListeningMode,
  voice: StemAnalysis,
  music: StemAnalysis,
  heldVoice?: number,
  syncOffsetMs = 0,
  heldMusic?: number,
): MixSettings {
  const s = preset(style, mode)
  if (style === 'Raw' || voice.active <= -52) return s

  // 1. Pre-FX input normalization: bring ANY desktop mic cleanly to -18 dBFS BEFORE compression & saturation!
  const maxTrim = voice.clipped ? 1.4 : mode === 'headphones' ? 6.0 : 2.2
  const targetInputDb = mode === 'headphones' ? -18.0 : -16.5
  s.inputGain = Math.round(100 * clamp(10 ** ((targetInputDb - voice.active) / 20), 0.35, maxTrim)) / 100

  // 2. Cleanup: Hum, Rumble, Smart Noise Gate, Mud Cut, Dynamic De-Esser
  s.hum = voice.hum
  s.highpass = voice.rumble ? Math.max(s.highpass, 110) : Math.max(s.highpass, 80)

  if (mode === 'headphones') {
    // Tune gate smoothly to room SNR: studio mic gets light touch, noisy laptop room gets clean silence
    if (voice.snr >= 36) s.gate = Math.round(clamp(s.gate * 0.6, 18, 38))
    else if (voice.snr >= 22) s.gate = Math.round(clamp(s.gate + (34 - voice.snr) * 1.4, 35, 76))
    else s.gate = Math.round(clamp(55 + (22 - voice.snr) * 0.8, 45, 72))
  }

  // Adaptive Mud Cut (290 Hz): typical USB/headset mics average mudScore ~42-65
  s.mudCut = Math.round(clamp(s.mudCut + (voice.mudScore - 40) * 0.9, 12, 82))

  // Adaptive Dynamic De-Esser (6.5 kHz)
  s.deess = Math.round(clamp(s.deess + (voice.sibilanceScore - 36) * 0.75, 18, 82))

  // 3. Tone & Color: Warmth (155 Hz), Presence (3.2 kHz), Air (10.5 kHz), Analog Saturation
  s.warmth = Math.round(clamp(s.warmth + (28 - voice.warmthScore) * 0.45 - Math.max(0, voice.mudScore - 55) * 0.4, 0, 68))
  s.clarity = Math.round(clamp(s.clarity + (38 - voice.presenceScore) * 0.55 - (voice.noisy ? 6 : 0), 8, 72))
  s.air = Math.round(clamp(s.air + (24 - voice.airScore) * 0.65 - (voice.noisy ? 12 : 0), 6, 74))
  if (voice.clipped) s.saturation = Math.round(s.saturation * 0.5)

  // 4. Dynamics: Smooth Vocal Rider + Dual-Stage Studio Compression
  if (mode === 'headphones') {
    s.leveling = Math.round(clamp(s.leveling + (voice.spread - 8) * 3.5 - (voice.noisy ? 15 : 0), 15, 82))
    s.compression = Math.round(clamp(s.compression + (voice.crest - 13) * 1.8, 20, 76))
  } else {
    s.leveling = 0
    s.compression = Math.round(clamp(26 + (voice.crest - 12) * 1.2, 16, 48))
  }

  // If room is very noisy, keep reverb & doubler tasteful so room hiss isn't amplified
  if (voice.noisy && mode === 'headphones') {
    s.reverb = Math.round(s.reverb * 0.72)
    s.delay = Math.round(s.delay * 0.75)
    s.doubler = Math.round(s.doubler * 0.75)
  }

  // 5. Commercial Vocal-to-Backing Balance & Loudness Calibration
  if (mode === 'headphones' && music.active > -52) {
    // Measure backing loudness strictly where vocals overlap (never fooled by quiet intros or big solos)
    const overlapBacking = measureOverlapBacking(voice, music, syncOffsetMs)

    // Normalize backing bed to -16.5 dBFS K-weighted reference (handles both loud -8 LUFS pop and quiet acoustic beats)
    s.musicVolume = heldMusic ?? Math.round(100 * clamp(10 ** ((-16.5 - music.active) / 20), 0.35, 1.9)) / 100

    // Style-specific vocal lead lift over the overlapping backing bed (+1.5 to +2.5 dB upfront pop feel)
    const styleLeadDb: Record<Exclude<StudioStyle, 'Raw'>, number> = {
      'Studio Pop': 2.5,
      'Smooth Ballad': 2.1,
      'Warm R&B': 1.9,
      Natural: 1.5,
      'Live Concert': 2.3,
    }
    const bedAtVocalDb = overlapBacking + toDb(s.musicVolume)
    const postFxVocalDb = voice.active + toDb(s.inputGain) + s.compression * 0.033
    const desiredVocalDb = clamp(bedAtVocalDb + styleLeadDb[style], -26.0, -11.0)
    s.vocalVolume = heldVoice ?? Math.round(100 * clamp(10 ** ((desiredVocalDb - postFxVocalDb) / 20), 0.35, 2.5)) / 100

    // Adapt sidechain pocket & bed ducking to how dense/loud the backing track is under vocals
    const densityDelta = bedAtVocalDb - (postFxVocalDb + toDb(s.vocalVolume))
    s.pocket = s.musicVolume > 0 ? Math.round(clamp(s.pocket + densityDelta * 4, 30, 88)) : 0
    s.ducking = s.musicVolume > 0 ? Math.round(clamp(s.ducking + densityDelta * 4.5, 18, 78)) : 0

    // Calibrate master output so live preview already plays near commercial -14 LUFS
    const vocalLin = s.vocalVolume * 10 ** (postFxVocalDb / 20)
    const duckedBedLin = s.musicVolume * 10 ** ((overlapBacking - 2.6 * (s.ducking / 100)) / 20)
    const combinedRms = Math.hypot(vocalLin, duckedBedLin)
    const glueBoost = 10 ** ((s.masterGlue * 0.018) / 20)
    s.output = Math.round(100 * clamp(10 ** (-14.2 / 20) / Math.max(combinedRms * glueBoost, 1e-4), 0.55, 1.8)) / 100
  } else {
    s.vocalVolume = heldVoice ?? 1.0
    const postFxDb = targetInputDb + s.compression * 0.035 + s.masterGlue * 0.018
    s.output = Math.round(100 * clamp(10 ** (-14.5 / 20) / Math.max(10 ** (postFxDb / 20), 1e-4), 0.65, 1.35)) / 100
  }

  return s
}
