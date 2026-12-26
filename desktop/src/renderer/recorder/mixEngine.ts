export type ListeningMode = 'headphones' | 'speakers'
export type ReverbSpace = 'room' | 'plate' | 'hall' | 'arena'
export type DelayStyle = 'slap' | 'eighth' | 'quarter' | 'ballad'

export function formatVoiceGain(gain: number): string {
  if (gain === 0) return 'Muted'
  const db = Math.round(200 * Math.log10(gain)) / 10
  return (db > 0 ? '+' : '') + db.toFixed(1) + ' dB'
}

export interface AudioStem {
  sampleRate: number
  left: Float32Array
  right: Float32Array
}

export interface MixCurves {
  /** Phrase/syllable gain rider (dB) every 40 ms. */
  voice: Float32Array
  /** 0..1 vocal activity envelope every 20 ms (1 = active singing, 0 = room silence). */
  gate: Float32Array
  /** 0..1 sibilance detector every 20 ms (1 = harsh S/SH/T transient). */
  deess: Float32Array
  /** 0..1 backing ducking & center-pocket envelope every 50 ms. */
  duck: Float32Array
  /** 0..1 vocal density envelope every 50 ms for ducking reverb/delay sends during lyrics. */
  fxDuck: Float32Array
}

export const VOCAL_SYNC_LIMIT_MS = 1500

export interface MixSettings {
  /** Pre-FX input normalization trim (0.35 to 6, 1 = 0 dB). Keeps dynamics/saturation in the sweet spot. */
  inputGain: number
  /** Post-FX vocal fader: 0 to 4 (1 = 0 dB). */
  vocalVolume: number
  /** Backing track fader: 0 to 2 (1 = 100%). */
  musicVolume: number
  /** Positive delays vocal relative to music. Negative advances vocal. */
  syncOffsetMs: number
  /** Positive delays audio relative to video. */
  audioOffsetMs: number
  /** 0..100 Smart Noise Gate / Expander depth. */
  gate: number
  /** 0..100 Dynamic De-Esser depth at 6.5 kHz. */
  deess: number
  /** 0..180 Hz High-pass filter (24 dB/oct). */
  highpass: number
  /** 0 | 50 | 60 Hz Mains hum + 2nd harmonic notch. */
  hum: number
  /** 0..100 Mud & boxiness cut around 290 Hz. */
  mudCut: number
  /** 0..100 Vocal body warmth around 155 Hz. */
  warmth: number
  /** 0..100 Presence / vocal clarity around 3.2 kHz. */
  clarity: number
  /** 0..100 Silky high-frequency air shelf at 10.5 kHz. */
  air: number
  /** 0..100 Parallel analog tube warmth/saturation. */
  saturation: number
  /** 0..100 Smooth vocal rider before compression. */
  leveling: number
  /** 0..100 Dual-stage studio vocal compression (fast peak + opto leveler). */
  compression: number
  /** Reverb acoustic space model. */
  reverbSpace: ReverbSpace
  /** 0..100 Sculpted stereo reverb send (ducked under active vocals). */
  reverb: number
  /** Filtered stereo ping-pong delay timing. */
  delayStyle: DelayStyle
  /** 0..100 Filtered stereo ping-pong delay send (ducked under active vocals). */
  delay: number
  /** 0..100 Subtle modulated stereo vocal doubler / width. */
  doubler: number
  /** 0..100 Overall backing bed ducking while singing. */
  ducking: number
  /** 0..100 Mid-channel (center) backing vocal pocket (carves 2.5 kHz from center, keeps L/R wide). */
  pocket: number
  /** 0..100 Backing low-end warmth at 110 Hz. */
  musicBass: number
  /** 0..100 Master bus glue compression & loudness polish. */
  masterGlue: number
  /** Master output trim (0.3 to 2.0, 1 = 100%). */
  output: number
}

export const RAW_MIX: MixSettings = {
  inputGain: 1,
  vocalVolume: 1,
  musicVolume: 1,
  syncOffsetMs: 0,
  audioOffsetMs: 0,
  gate: 0,
  deess: 0,
  highpass: 0,
  hum: 0,
  mudCut: 0,
  warmth: 0,
  clarity: 0,
  air: 0,
  saturation: 0,
  leveling: 0,
  compression: 0,
  reverbSpace: 'plate',
  reverb: 0,
  delayStyle: 'eighth',
  delay: 0,
  doubler: 0,
  ducking: 0,
  pocket: 0,
  musicBass: 0,
  masterGlue: 0,
  output: 1,
}

export const styles = ['Studio Pop', 'Smooth Ballad', 'Warm R&B', 'Natural', 'Live Concert', 'Raw'] as const
export type StudioStyle = typeof styles[number]
export type StyleSelection = StudioStyle | `custom:${string}`

export const reverbSpaces: { id: ReverbSpace; label: string }[] = [
  { id: 'room', label: 'Studio Room' },
  { id: 'plate', label: 'Vocal Plate' },
  { id: 'hall', label: 'Concert Hall' },
  { id: 'arena', label: 'Live Arena' },
]

export const delayStyles: { id: DelayStyle; label: string; timeSec: number; feedback: number }[] = [
  { id: 'slap', label: 'Slap · 115ms', timeSec: 0.115, feedback: 0.18 },
  { id: 'eighth', label: '1/8 · 220ms', timeSec: 0.22, feedback: 0.30 },
  { id: 'quarter', label: '1/4 · 340ms', timeSec: 0.34, feedback: 0.36 },
  { id: 'ballad', label: 'Ballad · 460ms', timeSec: 0.46, feedback: 0.42 },
]

export function preset(style: StudioStyle, mode: ListeningMode): MixSettings {
  const room = mode === 'speakers'
  const raw: MixSettings = { ...RAW_MIX, musicVolume: room ? 0 : 1 }
  if (style === 'Raw') return raw

  const color: Record<Exclude<StudioStyle, 'Raw'>, Partial<MixSettings>> = {
    'Studio Pop': {
      gate: 50, deess: 42, highpass: 95, mudCut: 42,
      warmth: 22, clarity: 42, air: 46, saturation: 30,
      leveling: 52, compression: 54,
      reverbSpace: 'plate', reverb: 34, delayStyle: 'eighth', delay: 22, doubler: 28,
      ducking: 38, pocket: 62, musicBass: 14, masterGlue: 50,
    },
    'Smooth Ballad': {
      gate: 48, deess: 46, highpass: 85, mudCut: 36,
      warmth: 36, clarity: 30, air: 42, saturation: 24,
      leveling: 58, compression: 44,
      reverbSpace: 'hall', reverb: 50, delayStyle: 'ballad', delay: 26, doubler: 20,
      ducking: 42, pocket: 56, musicBass: 18, masterGlue: 44,
    },
    'Warm R&B': {
      gate: 50, deess: 44, highpass: 85, mudCut: 38,
      warmth: 48, clarity: 26, air: 36, saturation: 40,
      leveling: 55, compression: 52,
      reverbSpace: 'plate', reverb: 38, delayStyle: 'quarter', delay: 24, doubler: 34,
      ducking: 40, pocket: 60, musicBass: 24, masterGlue: 52,
    },
    Natural: {
      gate: 36, deess: 32, highpass: 80, mudCut: 28,
      warmth: 18, clarity: 24, air: 26, saturation: 14,
      leveling: 38, compression: 32,
      reverbSpace: 'room', reverb: 24, delayStyle: 'slap', delay: 10, doubler: 10,
      ducking: 28, pocket: 42, musicBass: 8, masterGlue: 34,
    },
    'Live Concert': {
      gate: 45, deess: 38, highpass: 95, mudCut: 40,
      warmth: 28, clarity: 38, air: 40, saturation: 26,
      leveling: 50, compression: 48,
      reverbSpace: 'arena', reverb: 56, delayStyle: 'quarter', delay: 30, doubler: 24,
      ducking: 36, pocket: 55, musicBass: 20, masterGlue: 48,
    },
  }

  return {
    ...raw,
    ...color[style],
    musicVolume: room ? 0 : 0.88,
    ...(room
      ? { gate: 0, leveling: 0, reverb: 0, delay: 0, doubler: 0, ducking: 0, pocket: 0, compression: 28, masterGlue: 42 }
      : {}),
  }
}

export function concatStemChunks(
  chunks: Array<{ left: Float32Array; right: Float32Array }>,
  sampleRate: number,
  leadingSilenceSamples = 0,
): AudioStem | null {
  if (chunks.length === 0 || sampleRate <= 0) return null
  const pad = Math.max(0, Math.round(leadingSilenceSamples))
  let total = pad
  for (const chunk of chunks) total += chunk.left.length
  if (total === 0) return null
  const left = new Float32Array(total)
  const right = new Float32Array(total)
  let offset = pad
  for (const chunk of chunks) {
    left.set(chunk.left, offset)
    right.set(chunk.right, offset)
    offset += chunk.left.length
  }
  return { sampleRate, left, right }
}

export function createAudioBufferFromStem(ctx: BaseAudioContext, stem: AudioStem): AudioBuffer {
  const length = stem.left.length
  const buffer = ctx.createBuffer(2, length, stem.sampleRate)
  buffer.copyToChannel(new Float32Array(stem.left), 0)
  buffer.copyToChannel(new Float32Array(stem.right), 1)
  return buffer
}

interface ReverbSpec {
  durationSec: number
  decay: number
  preDelaySec: number
  erSpreadMs: number
  erLevel: number
  startLpHz: number
  endLpHz: number
  hpHz: number
  width: number
  seed: number
}

const REVERB_SPECS: Record<ReverbSpace, ReverbSpec> = {
  room: {
    durationSec: 0.85, decay: 3.3, preDelaySec: 0.014,
    erSpreadMs: 36, erLevel: 0.42, startLpHz: 8200, endLpHz: 2400, hpHz: 240, width: 0.68, seed: 0x51a9c0f3,
  },
  plate: {
    durationSec: 1.55, decay: 2.55, preDelaySec: 0.024,
    erSpreadMs: 22, erLevel: 0.34, startLpHz: 10500, endLpHz: 3200, hpHz: 280, width: 0.96, seed: 0x67b3e12d,
  },
  hall: {
    durationSec: 2.35, decay: 2.25, preDelaySec: 0.034,
    erSpreadMs: 58, erLevel: 0.38, startLpHz: 9000, endLpHz: 2200, hpHz: 260, width: 1.0, seed: 0x39e4a71b,
  },
  arena: {
    durationSec: 3.15, decay: 2.0, preDelaySec: 0.046,
    erSpreadMs: 88, erLevel: 0.44, startLpHz: 7800, endLpHz: 1850, hpHz: 300, width: 1.0, seed: 0x84c1d59f,
  },
}

/**
 * Generates a realistic, frequency-damped stereo studio reverb impulse response
 * with prime-spaced early reflections, stereo decorrelation, and RMS normalization.
 */
export function createReverbImpulse(ctx: BaseAudioContext, space: ReverbSpace = 'plate'): AudioBuffer {
  const spec = REVERB_SPECS[space] ?? REVERB_SPECS.plate
  const rate = ctx.sampleRate
  const length = Math.max(1, Math.floor(rate * spec.durationSec))
  const impulse = ctx.createBuffer(2, length, rate)
  const left = impulse.getChannelData(0)
  const right = impulse.getChannelData(1)

  const makeRng = (seed: number) => {
    let s = seed >>> 0
    return () => {
      s = (Math.imul(s, 1664525) + 1013904223) >>> 0
      return (s / 0xffffffff) * 2 - 1
    }
  }
  const randL = makeRng(spec.seed)
  const randR = makeRng(spec.seed ^ 0x9e3779b9)

  // 1. Prime-spaced early reflections with alternating polarities and distinct L/R timing
  const erTapsL = [0.11, 0.19, 0.29, 0.41, 0.53, 0.67, 0.83, 0.97]
  const erTapsR = [0.13, 0.23, 0.31, 0.43, 0.59, 0.71, 0.89, 0.99]
  for (let t = 0; t < erTapsL.length; t++) {
    const idxL = Math.min(length - 1, Math.round((erTapsL[t] * spec.erSpreadMs / 1000) * rate))
    const idxR = Math.min(length - 1, Math.round((erTapsR[t] * spec.erSpreadMs / 1000) * rate))
    const amp = spec.erLevel * Math.pow(0.76, t) * (t % 2 === 0 ? 1 : -1)
    left[idxL] += amp
    right[idxR] += amp * 0.96
    // Subtle cross-feed for natural room cohesion
    const crossL = Math.min(length - 1, idxR + Math.round(rate * 0.0023))
    const crossR = Math.min(length - 1, idxL + Math.round(rate * 0.0027))
    left[crossL] += amp * 0.28
    right[crossR] -= amp * 0.28
  }

  // 2. Smoothly blooming, frequency-damped late stereo diffusion tail
  const bloomSamples = Math.max(1, Math.round(rate * 0.028))
  const hpCoeff = Math.exp(-2 * Math.PI * spec.hpHz / rate)
  let lpL = 0, lpR = 0
  let hpInL = 0, hpOutL = 0, hpInR = 0, hpOutR = 0

  for (let i = 0; i < length; i++) {
    const t = i / length
    // Smooth attack bloom prevents metallic onset clicks; exponential tail decays naturally
    const rise = i < bloomSamples ? i / bloomSamples : 1
    const env = Math.pow(1 - t, spec.decay) * rise

    // Time-varying air absorption: bright initial sheen darkening smoothly over tail
    const cutoff = spec.startLpHz * Math.pow(spec.endLpHz / spec.startLpHz, Math.pow(t, 0.7))
    const lpAlpha = 1 - Math.exp(-2 * Math.PI * cutoff / rate)

    const nL = randL() * env
    const nR = randR() * env
    lpL += lpAlpha * (nL - lpL)
    lpR += lpAlpha * (nR - lpR)

    // Remove sub-250Hz mud directly inside the IR
    const yL = hpCoeff * (hpOutL + lpL - hpInL)
    hpInL = lpL
    hpOutL = yL
    const yR = hpCoeff * (hpOutR + lpR - hpInR)
    hpInR = lpR
    hpOutR = yR

    // Mid-Side width shaping
    const mid = 0.5 * (yL + yR)
    const side = 0.5 * (yL - yR) * spec.width
    left[i] += mid + side
    right[i] += mid - side
  }

  // 3. Normalize discrete convolution energy sqrt(sum(h^2)/2) = 1.0 across all 4 spaces
  // so every space has consistent steady-state loudness with convolver.normalize = false.
  let energy = 0
  for (let i = 0; i < length; i++) {
    energy += left[i] * left[i] + right[i] * right[i]
  }
  const convGain = Math.sqrt(energy / 2)
  if (convGain > 1e-6) {
    const scale = 1.0 / convGain
    for (let i = 0; i < length; i++) {
      left[i] *= scale
      right[i] *= scale
    }
  }
  return impulse
}

export type ReverbBank = Record<ReverbSpace, AudioBuffer>

export function createReverbBank(ctx: BaseAudioContext): ReverbBank {
  return {
    room: createReverbImpulse(ctx, 'room'),
    plate: createReverbImpulse(ctx, 'plate'),
    hall: createReverbImpulse(ctx, 'hall'),
    arena: createReverbImpulse(ctx, 'arena'),
  }
}

let tubeCurveCache: Float32Array<ArrayBuffer> | null = null
function getTubeCurve(): Float32Array<ArrayBuffer> {
  if (tubeCurveCache) return tubeCurveCache
  const n = 2048
  const curve = new Float32Array(new ArrayBuffer(n * 4))
  const drive = 2.35
  const norm = Math.tanh(drive)
  for (let i = 0; i < n; i++) {
    const x = (i * 2) / (n - 1) - 1
    // Gentle asymmetric harmonic warmth (subtle 2nd + 3rd harmonics, never harsh clipping)
    const shaped = Math.tanh(drive * (x + 0.09 * x * x)) / norm
    curve[i] = shaped
  }
  tubeCurveCache = curve
  return curve
}

let softClipCurveCache: Float32Array<ArrayBuffer> | null = null
function getSoftClipCurve(): Float32Array<ArrayBuffer> {
  if (softClipCurveCache) return softClipCurveCache
  const n = 4096
  const curve = new Float32Array(new ArrayBuffer(n * 4))
  const knee = 0.82
  const ceiling = 0.94
  const span = ceiling - knee
  for (let i = 0; i < n; i++) {
    const x = (i * 2) / (n - 1) - 1
    const ax = Math.abs(x)
    if (ax <= knee) {
      curve[i] = x
    } else {
      const over = (ax - knee) / span
      curve[i] = Math.sign(x) * (knee + span * Math.tanh(over))
    }
  }
  softClipCurveCache = curve
  return curve
}

export interface LiveMixHandle {
  update: (settings: MixSettings) => void
  stop: () => void
}

export function startMixPlayback(
  ctx: BaseAudioContext,
  vocalBuffer: AudioBuffer | null,
  backingBuffer: AudioBuffer | null,
  settings: MixSettings,
  destination: AudioNode,
  playbackOffsetSec = 0,
  reverbBank?: ReverbBank | AudioBuffer,
  monitor?: AudioNode,
  curves?: MixCurves,
  speed = 1,
): LiveMixHandle {
  const nodes: AudioNode[] = []
  const track = <T extends AudioNode>(node: T): T => {
    nodes.push(node)
    return node
  }
  const makeGain = (value = 1): GainNode => {
    const g = track(ctx.createGain())
    g.gain.value = value
    return g
  }
  const makeFilter = (type: BiquadFilterType, frequency: number, q = 0.707, gain = 0): BiquadFilterNode => {
    const f = track(ctx.createBiquadFilter())
    f.type = type
    f.frequency.value = frequency
    f.Q.value = q
    f.gain.value = gain
    return f
  }

  // ===== MASTER BUS (Glue Compressor -> Output Trim -> Limiter -> Soft Clipper) =====
  const masterSum = makeGain(1)
  const masterGlueComp = track(ctx.createDynamicsCompressor())
  masterGlueComp.attack.value = 0.015
  masterGlueComp.release.value = 0.14
  masterGlueComp.knee.value = 12
  const masterGlueMakeup = makeGain(1)
  const masterOutput = makeGain(1)
  const masterLimiter = track(ctx.createDynamicsCompressor())
  masterLimiter.threshold.value = -2.2
  masterLimiter.knee.value = 2
  masterLimiter.ratio.value = 20
  masterLimiter.attack.value = 0.001
  masterLimiter.release.value = 0.085
  const masterSoftClip = track(ctx.createWaveShaper())
  masterSoftClip.curve = getSoftClipCurve()
  masterSoftClip.oversample = '2x'

  masterSum
    .connect(masterGlueComp)
    .connect(masterGlueMakeup)
    .connect(masterOutput)
    .connect(masterLimiter)
    .connect(masterSoftClip)
    .connect(destination)

  // ===== VOCAL CHANNEL STRIP =====
  const inputTrim = makeGain(1)
  const gateNode = makeGain(1)
  const riderNode = makeGain(1)
  const highpass1 = makeFilter('highpass', 0, 0.707)
  const highpass2 = makeFilter('highpass', 0, 0.707)
  const hum1 = makeFilter('peaking', 50, 14, 0)
  const hum2 = makeFilter('peaking', 100, 14, 0)
  const mudCut = makeFilter('peaking', 290, 1.1, 0)
  const deessFilter = makeFilter('peaking', 6500, 2.6, 0)
  const warmthFilter = makeFilter('peaking', 155, 0.85, 0)
  const presenceFilter = makeFilter('peaking', 3200, 1.0, 0)
  const airFilter = makeFilter('highshelf', 10500, 0.707, 0)

  // Parallel Analog Tube Saturation
  const satDryGain = makeGain(1)
  const satWetPre = makeGain(1.15)
  const satShaper = track(ctx.createWaveShaper())
  satShaper.curve = getTubeCurve()
  satShaper.oversample = '2x'
  const satHpf = makeFilter('highpass', 120, 0.707)
  const satLpf = makeFilter('lowpass', 8500, 0.707)
  const satWetGain = makeGain(0)
  const satSum = makeGain(1)

  // Dual-stage studio vocal compression (1176 peak catcher -> LA-2A opto leveler -> makeup)
  const compFast = track(ctx.createDynamicsCompressor())
  compFast.attack.value = 0.003
  compFast.release.value = 0.065
  compFast.knee.value = 6
  const compOpto = track(ctx.createDynamicsCompressor())
  compOpto.attack.value = 0.018
  compOpto.release.value = 0.19
  compOpto.knee.value = 14
  const compMakeup = makeGain(1)
  const vocalFader = makeGain(1)

  // Vocal wiring
  inputTrim
    .connect(gateNode)
    .connect(riderNode)
    .connect(highpass1)
    .connect(highpass2)
    .connect(hum1)
    .connect(hum2)
    .connect(mudCut)
    .connect(deessFilter)
    .connect(warmthFilter)
    .connect(presenceFilter)
    .connect(airFilter)

  airFilter.connect(satDryGain).connect(satSum)
  airFilter.connect(satWetPre).connect(satShaper).connect(satHpf).connect(satLpf).connect(satWetGain).connect(satSum)
  satSum.connect(compFast).connect(compOpto).connect(compMakeup).connect(vocalFader)

  // Direct center lead -> Master
  vocalFader.connect(masterSum)

  // ===== STEREO VOCAL DOUBLER / WIDTH =====
  const doublerHpf = makeFilter('highpass', 340, 0.707)
  const doublerLpf = makeFilter('lowpass', 6500, 0.707)
  const doublerDelayL = track(ctx.createDelay(0.08))
  doublerDelayL.delayTime.value = 0.015
  const doublerDelayR = track(ctx.createDelay(0.08))
  doublerDelayR.delayTime.value = 0.024
  const doublerPanL = track(ctx.createStereoPanner())
  doublerPanL.pan.value = -0.78
  const doublerPanR = track(ctx.createStereoPanner())
  doublerPanR.pan.value = 0.78
  const doublerGain = makeGain(0)

  const lfoL = track(ctx.createOscillator())
  lfoL.frequency.value = 0.55
  const lfoDepthL = makeGain(0.0012)
  lfoL.connect(lfoDepthL).connect(doublerDelayL.delayTime)

  const lfoR = track(ctx.createOscillator())
  lfoR.frequency.value = 0.73
  const lfoDepthR = makeGain(0.0014)
  lfoR.connect(lfoDepthR).connect(doublerDelayR.delayTime)

  vocalFader.connect(doublerHpf).connect(doublerLpf)
  doublerLpf.connect(doublerDelayL).connect(doublerPanL).connect(doublerGain)
  doublerLpf.connect(doublerDelayR).connect(doublerPanR).connect(doublerGain)
  doublerGain.connect(masterSum)

  // ===== SCULPTED STEREO REVERB BUS (Auto-Ducked Under Active Singing) =====
  const reverbDuckNode = makeGain(1)
  const reverbPreDelay = track(ctx.createDelay(0.1))
  const convolver = track(ctx.createConvolver())
  convolver.normalize = false
  const reverbHpf = makeFilter('highpass', 320, 0.707)
  const reverbLpf = makeFilter('lowpass', 6200, 0.707)
  const reverbWetGain = makeGain(0)

  const resolvedBank: ReverbBank | null = reverbBank && !(reverbBank instanceof AudioBuffer)
    ? reverbBank
    : null
  const localImpulseCache = new Map<ReverbSpace, AudioBuffer>()
  const getImpulse = (space: ReverbSpace): AudioBuffer => {
    if (resolvedBank) return resolvedBank[space]
    if (reverbBank instanceof AudioBuffer && space === 'plate') return reverbBank
    let buf = localImpulseCache.get(space)
    if (!buf) {
      buf = createReverbImpulse(ctx, space)
      localImpulseCache.set(space, buf)
    }
    return buf
  }
  let currentSpace: ReverbSpace = settings.reverbSpace
  convolver.buffer = getImpulse(currentSpace)
  reverbPreDelay.delayTime.value = REVERB_SPECS[currentSpace].preDelaySec

  vocalFader
    .connect(reverbDuckNode)
    .connect(reverbPreDelay)
    .connect(convolver)
    .connect(reverbHpf)
    .connect(reverbLpf)
    .connect(reverbWetGain)
    .connect(masterSum)

  // ===== FILTERED STEREO PING-PONG DELAY (Auto-Ducked Under Active Singing) =====
  const delayDuckNode = makeGain(1)
  const delayHpf = makeFilter('highpass', 480, 0.707)
  const delayLpf = makeFilter('lowpass', 3200, 0.707)
  const delayL = track(ctx.createDelay(1.2))
  const delayR = track(ctx.createDelay(1.2))
  const delayFbLpf = makeFilter('lowpass', 2800, 0.707)
  const delayFbGain = makeGain(0.3)
  const delayPanL = track(ctx.createStereoPanner())
  delayPanL.pan.value = -0.68
  const delayPanR = track(ctx.createStereoPanner())
  delayPanR.pan.value = 0.68
  const delayWetGain = makeGain(0)

  vocalFader.connect(delayDuckNode).connect(delayHpf).connect(delayLpf).connect(delayL)
  delayL.connect(delayPanL).connect(delayWetGain)
  delayL.connect(delayR)
  delayR.connect(delayPanR).connect(delayWetGain)
  delayR.connect(delayFbLpf).connect(delayFbGain).connect(delayL)
  delayWetGain.connect(masterSum)

  // ===== BACKING TRACK BUS WITH MID-SIDE VOCAL POCKET =====
  const musicFader = makeGain(1)
  const musicBass = makeFilter('lowshelf', 110, 0.707, 0)
  const musicRider = makeGain(1)

  // M/S matrix: carves 2.5 kHz vocal pocket ONLY in the center (Mid) while leaving stereo L/R (Side) huge!
  const msSplit = track(ctx.createChannelSplitter(2))
  const midSum = makeGain(1)
  const sideSum = makeGain(1)
  const midL = makeGain(0.5)
  const midR = makeGain(0.5)
  const sideL = makeGain(0.5)
  const sideR = makeGain(-0.5)
  const midPocket = makeFilter('peaking', 2500, 0.85, 0)
  const msMerge = track(ctx.createChannelMerger(2))
  const sideToR = makeGain(-1)

  musicFader.connect(musicBass).connect(musicRider).connect(msSplit)
  msSplit.connect(midL, 0).connect(midSum)
  msSplit.connect(midR, 1).connect(midSum)
  msSplit.connect(sideL, 0).connect(sideSum)
  msSplit.connect(sideR, 1).connect(sideSum)

  midSum.connect(midPocket)
  midPocket.connect(msMerge, 0, 0)
  midPocket.connect(msMerge, 0, 1)
  sideSum.connect(msMerge, 0, 0)
  sideSum.connect(sideToR).connect(msMerge, 0, 1)
  msMerge.connect(masterSum)

  // ===== AUTOMATION & PARAMETER SCHEDULING =====
  const now = ctx.currentTime
  const syncSec = Math.max(-VOCAL_SYNC_LIMIT_MS, Math.min(VOCAL_SYNC_LIMIT_MS, settings.syncOffsetMs)) / 1000
  const mixPosition = playbackOffsetSec - settings.audioOffsetMs / 1000
  const vocalPosition = mixPosition - syncSec

  let appliedLeveling = -1
  let appliedGate = -1
  let appliedDeess = -1
  let appliedDucking = -1
  let appliedPocket = -1
  let appliedFxDuck = false

  function automate(
    param: AudioParam,
    points: Float32Array,
    step: number,
    transform: (point: number) => number,
    live: boolean,
    neutral: number,
    active: boolean,
  ): void {
    const time = live ? ctx.currentTime : now
    if (live) param.cancelAndHoldAtTime(time)
    const start = time + (live ? 0.025 : 0)
    if (!active || !points.length) {
      if (live) param.linearRampToValueAtTime(neutral, start)
      else param.setValueAtTime(neutral, start)
      return
    }
    const elapsedAudio = (start - now) * speed
    const position = (vocalPosition + elapsedAudio) / step - 0.5
    const index = Math.floor(position)
    const sampleAt = (i: number) => transform(points[Math.max(0, Math.min(i, points.length - 1))])
    const frac = position - index
    const initial = sampleAt(index) + (sampleAt(index + 1) - sampleAt(index)) * frac
    if (live) param.linearRampToValueAtTime(initial, start)
    else param.setValueAtTime(initial, start)

    let lastVal = initial
    for (let i = Math.max(0, index + 1); i < points.length; i++) {
      const val = sampleAt(i)
      // Skip flat spans to keep AudioParam event queue tiny & glitch-free
      if (i > index + 1 && i + 1 < points.length && Math.abs(val - lastVal) < 1e-4 && Math.abs(sampleAt(i + 1) - val) < 1e-4) {
        continue
      }
      const targetTime = start + ((i - position) * step) / speed
      param.linearRampToValueAtTime(val, targetTime)
      lastVal = val
    }
  }

  function apply(s: MixSettings, live = false): void {
    function set(param: AudioParam, value: number): void {
      if (!Number.isFinite(value)) return
      if (live) param.setTargetAtTime(value, ctx.currentTime, 0.015)
      else param.value = value
    }

    // 1. Dynamic Automation Curves
    if (curves?.voice.length && appliedLeveling !== s.leveling) {
      appliedLeveling = s.leveling
      const amt = s.leveling / 100
      automate(riderNode.gain, curves.voice, 0.04, (dbVal) => 10 ** ((dbVal * amt) / 20), live, 1, amt > 0)
    }
    if (curves?.gate.length && appliedGate !== s.gate) {
      appliedGate = s.gate
      // Attenuate room silence smoothly up to -22 dB when gate = 100%
      const maxAttenDb = -22 * (s.gate / 100)
      automate(
        gateNode.gain,
        curves.gate,
        0.02,
        (open) => 10 ** (((1 - open) * maxAttenDb) / 20),
        live,
        1,
        s.gate > 0,
      )
    }
    if (curves?.deess.length && appliedDeess !== s.deess) {
      appliedDeess = s.deess
      const maxCutDb = -11 * (s.deess / 100)
      automate(deessFilter.gain, curves.deess, 0.02, (sib) => sib * maxCutDb, live, 0, s.deess > 0)
    }

    const activeVoice = s.vocalVolume > 0
    const duckDepth = activeVoice ? s.ducking : 0
    if (curves?.duck.length && backingBuffer && appliedDucking !== duckDepth) {
      appliedDucking = duckDepth
      const maxDuckDb = -3.8 * (duckDepth / 100)
      automate(musicRider.gain, curves.duck, 0.05, (d) => 10 ** ((d * maxDuckDb) / 20), live, 1, duckDepth > 0)
    }
    const pocketDepth = activeVoice ? s.pocket : 0
    if (curves?.duck.length && backingBuffer && appliedPocket !== pocketDepth) {
      appliedPocket = pocketDepth
      const maxPocketDb = -5.5 * (pocketDepth / 100)
      automate(midPocket.gain, curves.duck, 0.05, (d) => d * maxPocketDb, live, 0, pocketDepth > 0)
    }

    // Auto-duck reverb/delay sends during dense lyrics so tails bloom on phrase endings
    if (curves?.fxDuck.length && !appliedFxDuck) {
      appliedFxDuck = true
      automate(reverbDuckNode.gain, curves.fxDuck, 0.05, (d) => 10 ** ((-3.6 * d) / 20), live, 1, true)
      automate(delayDuckNode.gain, curves.fxDuck, 0.05, (d) => 10 ** ((-5.2 * d) / 20), live, 1, true)
    }

    // 2. Static & Real-Time Sculpted Parameters
    set(inputTrim.gain, monitor ? 1 : Math.max(0.25, Math.min(8, s.inputGain)))
    set(vocalFader.gain, s.vocalVolume)
    set(musicFader.gain, s.musicVolume)

    set(highpass1.frequency, s.highpass)
    set(highpass2.frequency, s.highpass)
    set(hum1.frequency, s.hum || 50)
    set(hum1.gain, s.hum ? -24 : 0)
    set(hum2.frequency, (s.hum || 50) * 2)
    set(hum2.gain, s.hum ? -14 : 0)

    set(mudCut.gain, -s.mudCut * 0.07)
    set(warmthFilter.gain, s.warmth * 0.045)
    set(presenceFilter.gain, s.clarity * 0.05)
    set(airFilter.gain, s.air * 0.055)

    // Parallel analog tube saturation (unity-gain compensated so it adds harmonic body without level jumps)
    const satAmt = s.saturation / 100
    const satDrive = 0.9 + satAmt * 0.9
    set(satWetPre.gain, satDrive)
    set(satWetGain.gain, (satAmt * 0.35) / (2.39 * satDrive))
    set(satDryGain.gain, 1 - satAmt * 0.32)

    // Dual-stage vocal compression + calibrated auto-makeup gain
    const comp = s.compression
    set(compFast.threshold, -13 - comp * 0.14)
    set(compFast.ratio, 1 + comp * 0.035)
    set(compOpto.threshold, -17 - comp * 0.16)
    set(compOpto.ratio, 1 + comp * 0.025)
    // Smooth makeup gain keeps processed vocal level consistent as compression increases
    set(compMakeup.gain, comp > 0 ? 10 ** ((comp * 0.052) / 20) : 1)

    // Stereo doubler
    set(doublerGain.gain, (s.doubler / 100) * 0.24)

    // Reverb space & wet send
    if (s.reverbSpace !== currentSpace) {
      currentSpace = s.reverbSpace
      convolver.buffer = getImpulse(currentSpace)
    }
    const spec = REVERB_SPECS[currentSpace]
    set(reverbPreDelay.delayTime, spec.preDelaySec)
    // Musical curved taper against unity-energy IR: 25-55% sits right in commercial studio sweet spot
    const revNorm = s.reverb / 100
    set(reverbWetGain.gain, revNorm * revNorm * 0.55 + revNorm * 0.38)

    // Filtered stereo ping-pong delay
    const dSpec = delayStyles.find((d) => d.id === s.delayStyle) ?? delayStyles[1]
    set(delayL.delayTime, dSpec.timeSec)
    set(delayR.delayTime, dSpec.timeSec * 0.94)
    set(delayFbGain.gain, dSpec.feedback)
    const delNorm = s.delay / 100
    set(delayWetGain.gain, delNorm * delNorm * 0.35 + delNorm * 0.28)

    // Backing tone
    set(musicBass.gain, s.musicBass * 0.055)

    // Master glue compressor + output trim
    const glue = s.masterGlue
    set(masterGlueComp.threshold, -7 - glue * 0.11)
    set(masterGlueComp.ratio, 1 + glue * 0.022)
    set(masterGlueMakeup.gain, glue > 0 ? 10 ** ((glue * 0.024) / 20) : 1)
    set(masterOutput.gain, s.output)
  }

  apply(settings)

  const sources: AudioScheduledSourceNode[] = []
  lfoL.start(now)
  lfoR.start(now)
  sources.push(lfoL, lfoR)

  function schedule(buffer: AudioBuffer | null, target: AudioNode, position: number): void {
    if (!buffer || position >= buffer.duration) return
    const src = ctx.createBufferSource()
    src.buffer = buffer
    src.connect(target)
    src.playbackRate.value = speed
    src.start(now + Math.max(0, -position) / speed, Math.max(0, position))
    sources.push(src)
  }
  schedule(backingBuffer, musicFader, mixPosition)
  schedule(vocalBuffer, inputTrim, vocalPosition)
  monitor?.connect(inputTrim)

  return {
    update(next: MixSettings) {
      apply(next, true)
    },
    stop() {
      if (monitor) {
        try { monitor.disconnect(inputTrim) } catch { /* ignore */ }
      }
      for (const src of sources) {
        try { src.stop() } catch { /* already stopped */ }
        try { src.disconnect() } catch { /* ignore */ }
      }
      for (const node of nodes) {
        try { node.disconnect() } catch { /* ignore */ }
      }
    },
  }
}

/**
 * Estimates K-weighted integrated active loudness (LUFS approximation) on stereo PCM
 * for consistent commercial loudness normalization during export.
 */
function measureIntegratedLufs(left: Float32Array, right: Float32Array, sampleRate: number): number {
  const n = left.length
  if (n === 0) return -100
  const block = Math.max(1, Math.round(sampleRate * 0.1)) // 100 ms blocks
  // Approximate K-weighting: 60 Hz high-pass + +4 dB high-shelf above 1.6 kHz
  const hpA = Math.exp(-2 * Math.PI * 60 / sampleRate)
  const hsA = 1 - Math.exp(-2 * Math.PI * 1600 / sampleRate)
  const energies: number[] = []
  let hpInL = 0, hpOutL = 0, hsLpL = 0
  let hpInR = 0, hpOutR = 0, hsLpR = 0

  for (let start = 0; start < n; start += block) {
    const end = Math.min(n, start + block)
    let sum = 0
    for (let i = start; i < end; i++) {
      const xL = left[i], xR = right[i]
      const yL = hpA * (hpOutL + xL - hpInL); hpInL = xL; hpOutL = yL
      hsLpL += hsA * (yL - hsLpL)
      const kL = yL + 0.58 * (yL - hsLpL)

      const yR = hpA * (hpOutR + xR - hpInR); hpInR = xR; hpOutR = yR
      hsLpR += hsA * (yR - hsLpR)
      const kR = yR + 0.58 * (yR - hsLpR)

      sum += kL * kL + kR * kR
    }
    const meanSq = sum / (end - start)
    if (meanSq > 1e-7) energies.push(meanSq)
  }
  if (!energies.length) return -100
  // Relative gate (-10 dB below ungated mean) per ITU-R BS.1770
  const ungated = energies.reduce((a, b) => a + b, 0) / energies.length
  const relGate = ungated * 0.1
  const gated = energies.filter((e) => e >= relGate)
  const finalMean = (gated.length ? gated : energies).reduce((a, b) => a + b, 0) / (gated.length || energies.length)
  return -0.691 + 10 * Math.log10(Math.max(finalMean, 1e-10))
}

function softClipSample(x: number): number {
  const knee = 0.85
  const ceiling = 0.94
  const ax = Math.abs(x)
  if (ax <= knee) return x
  const span = ceiling - knee
  return Math.sign(x) * (knee + span * Math.tanh((ax - knee) / span))
}

export async function renderMixedAudioBuffer(
  vocal: AudioStem | null,
  backing: AudioStem | null,
  durationSec: number,
  settings: MixSettings,
  targetSampleRate = 48000,
  curves?: MixCurves,
): Promise<AudioBuffer> {
  const safeDuration = Math.max(0.1, durationSec)
  const totalFrames = Math.ceil(safeDuration * targetSampleRate)
  const offline = new OfflineAudioContext(2, totalFrames, targetSampleRate)
  const vocalBuffer = vocal ? createAudioBufferFromStem(offline, vocal) : null
  const backingBuffer = backing ? createAudioBufferFromStem(offline, backing) : null
  startMixPlayback(offline, vocalBuffer, backingBuffer, settings, offline.destination, 0, undefined, undefined, curves)
  const rendered = await offline.startRendering()

  const left = rendered.getChannelData(0)
  const right = rendered.getChannelData(1)

  // Commercial loudness polish on non-Raw exports (-14 LUFS target, -0.5 dBTP soft ceiling for clean AAC)
  const isProcessed = settings.masterGlue > 0 || settings.compression > 0 || settings.saturation > 0
  if (isProcessed) {
    const lufs = measureIntegratedLufs(left, right, targetSampleRate)
    if (lufs > -42) {
      const targetLufs = -14.0
      const gainDb = Math.max(-4.5, Math.min(5.5, targetLufs - lufs))
      const gain = 10 ** (gainDb / 20)
      for (let i = 0; i < totalFrames; i++) {
        left[i] = softClipSample(left[i] * gain)
        right[i] = softClipSample(right[i] * gain)
      }
    }
  } else {
    // Raw export: protect against AAC inter-sample clipping without crushing dynamics
    let peak = 0
    for (let i = 0; i < totalFrames; i++) {
      peak = Math.max(peak, Math.abs(left[i]), Math.abs(right[i]))
    }
    if (peak > 0.92) {
      const scale = 0.92 / peak
      for (let i = 0; i < totalFrames; i++) {
        left[i] *= scale
        right[i] *= scale
      }
    }
  }

  // Smooth 8 ms fade-out prevents end-of-take reverb/compressor tail click
  const fade = Math.min(totalFrames, Math.round(targetSampleRate * 0.008))
  for (let i = 0; i < fade; i++) {
    const w = i / fade
    left[totalFrames - 1 - i] *= w
    right[totalFrames - 1 - i] *= w
  }
  return rendered
}
