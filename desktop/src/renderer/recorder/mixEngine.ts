export type ListeningMode = 'headphones' | 'speakers'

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

export interface MixCurves { voice: Float32Array; duck: Float32Array }

export const VOCAL_SYNC_LIMIT_MS = 1500

export interface MixSettings {
  /** 0 to 4 (1 = 100%). */
  vocalVolume: number
  /** 0 to 2 (1 = 100%). */
  musicVolume: number
  /** Positive delays vocal relative to music. Negative advances vocal. */
  syncOffsetMs: number
  audioOffsetMs: number
  warmth: number
  clarity: number
  ducking: number
  leveling: number
  compression: number
  highpass: number
  hum: number
  reverb: number
  delay: number
  musicBass: number
  output: number
}

export const RAW_MIX: MixSettings = {
  vocalVolume: 1, musicVolume: 1, syncOffsetMs: 0, audioOffsetMs: 0,
  warmth: 0, clarity: 0, ducking: 0, leveling: 0, compression: 0, highpass: 0, hum: 0,
  reverb: 0, delay: 0, musicBass: 0, output: 1,
}

export const styles = ['Natural', 'Warm', 'Pop', 'Concert', 'Raw'] as const
export type StudioStyle = typeof styles[number]

export function preset(style: StudioStyle, mode: ListeningMode): MixSettings {
  const room = mode === 'speakers'
  const raw = { ...RAW_MIX, musicVolume: room ? 0 : 1 }
  if (style === 'Raw') return raw
  const color = {
    Natural: { warmth: 10, clarity: 18, reverb: 9, delay: 0, compression: 20 },
    Warm: { warmth: 45, clarity: 12, reverb: 15, delay: 0, compression: 26 },
    Pop: { warmth: 12, clarity: 29, reverb: 13, delay: 3, compression: 30 },
    Concert: { warmth: 18, clarity: 23, reverb: 26, delay: 7, compression: 25 },
  }[style]
  return { ...raw, ...color, highpass: 75, musicVolume: room ? 0 : 0.82,
    ...(room ? { reverb: 0, delay: 0 } : {}) }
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

export function createReverbImpulse(ctx: BaseAudioContext, durationSec = 1.25, decay = 2.8): AudioBuffer {
  const rate = ctx.sampleRate
  const length = Math.max(1, Math.floor(rate * durationSec))
  const impulse = ctx.createBuffer(2, length, rate)
  // Deterministic PRNG so preview and offline export sound identical.
  let seed = 0x51a9c0f3
  const nextRand = (): number => {
    seed = (seed * 1664525 + 1013904223) >>> 0
    return (seed / 0xffffffff) * 2 - 1
  }
  for (let ch = 0; ch < 2; ch++) {
    const data = impulse.getChannelData(ch)
    let lp = 0
    for (let i = 0; i < length; i++) {
      const t = i / length
      // Short pre-delay (~18ms) keeps lyrics crisp before the tail blooms.
      const preDelay = i < rate * 0.018 ? 0 : 1
      const env = Math.pow(1 - t, decay) * preDelay
      const noise = nextRand()
      // Soft one-pole low-pass so the reverb tail stays warm, never metallic.
      lp = lp * 0.62 + noise * 0.38
      data[i] = lp * env * 0.65
    }
  }
  return impulse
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
  reverbImpulse?: AudioBuffer,
  monitor?: AudioNode,
  curves?: MixCurves,
  speed = 1,
): LiveMixHandle {
  const masterLimiter = ctx.createDynamicsCompressor()
  masterLimiter.threshold.value = -4
  masterLimiter.knee.value = 2
  masterLimiter.ratio.value = 18
  masterLimiter.attack.value = 0.001
  masterLimiter.release.value = 0.12
  const output = ctx.createGain()
  output.connect(masterLimiter).connect(destination)

  function filter(type: BiquadFilterType, frequency: number, q = 0.7): BiquadFilterNode {
    const node = ctx.createBiquadFilter()
    node.type = type
    node.frequency.value = frequency
    node.Q.value = q
    return node
  }
  const rider = ctx.createGain()
  const vocalGain = ctx.createGain()
  const musicGain = ctx.createGain()
  const highpass = filter('highpass', 0)
  const hum = filter('peaking', 50, 12)
  const warmth = filter('lowshelf', 250)
  const presence = filter('peaking', 3400, 1)
  const musicRider = ctx.createGain()
  const space = filter('peaking', 2500, 0.8)
  const bass = filter('lowshelf', 140)
  const vocalComp = ctx.createDynamicsCompressor()
  vocalComp.knee.value = 10
  vocalComp.attack.value = 0.008
  vocalComp.release.value = 0.16
  const wetGain = ctx.createGain()
  const echo = ctx.createDelay()
  echo.delayTime.value = 0.24
  const echoGain = ctx.createGain()
  const convolver = ctx.createConvolver()
  convolver.buffer = reverbImpulse ?? createReverbImpulse(ctx)

  rider.connect(highpass).connect(hum).connect(warmth).connect(presence).connect(vocalComp)
  vocalComp.connect(vocalGain)
  vocalComp.connect(convolver).connect(wetGain).connect(vocalGain)
  vocalComp.connect(echo).connect(echoGain).connect(vocalGain)
  vocalGain.connect(output)
  musicGain.connect(bass).connect(space).connect(musicRider).connect(output)

  const now = ctx.currentTime
  const syncSec = Math.max(-VOCAL_SYNC_LIMIT_MS, Math.min(VOCAL_SYNC_LIMIT_MS, settings.syncOffsetMs)) / 1000
  const mixPosition = playbackOffsetSec - settings.audioOffsetMs / 1000
  const vocalPosition = mixPosition - syncSec
  let leveling = 0, ducking = 0

  // Anchor all automation to vocal time, including the user's sync offset.
  // Interpolate the current point on seek or when editing the amount live.
  function automate(param: AudioParam, points: Float32Array, step: number, amount: number, live: boolean, eq = false) {
    const time = live ? ctx.currentTime : now
    if (live) param.cancelAndHoldAtTime(time)
    const start = time + (live ? 0.03 : 0)
    const position = (vocalPosition + start - now) / step - 0.5
    const index = Math.floor(position)
    function value(i: number) {
      const point = points[Math.max(0, Math.min(i, points.length - 1))]
      return eq ? point * amount : 10 ** (point * amount / 20)
    }
    const initial = value(index) + (value(index + 1) - value(index)) * (position - index)
    if (live) param.linearRampToValueAtTime(initial, start)
    else param.setValueAtTime(initial, start)
    if (!amount) return
    for (let i = Math.max(0, index + 1); i < points.length; i++) {
      if (i > index + 1 && points[i] === points[i - 1] && points[i] === points[i + 1]) continue
      param.linearRampToValueAtTime(value(i), start + (i - position) * step)
    }
  }

  function apply(s: MixSettings, live = false): void {
    function set(param: AudioParam, value: number): void {
      if (live) param.setTargetAtTime(value, ctx.currentTime, 0.012)
      else param.value = value
    }
    if (curves?.voice.length && leveling !== s.leveling) {
      leveling = s.leveling
      automate(rider.gain, curves.voice, 0.5, leveling / 100, live)
    }
    const depth = s.vocalVolume ? s.ducking : 0
    if (curves?.duck.length && backingBuffer && ducking !== depth) {
      ducking = depth
      automate(musicRider.gain, curves.duck, 0.2, -5 * depth / 100, live)
      automate(space.gain, curves.duck, 0.2, -3 * depth / 100, live, true)
    }
    set(vocalGain.gain, s.vocalVolume)
    set(musicGain.gain, s.musicVolume)
    set(highpass.frequency, s.highpass)
    set(hum.frequency, s.hum || 50)
    set(hum.gain, s.hum ? -24 : 0)
    set(warmth.gain, s.warmth * 0.06)
    set(presence.gain, s.clarity * 0.055)
    set(vocalComp.threshold, -10 - s.compression * 0.15)
    set(vocalComp.ratio, 1 + s.compression * 0.03)
    set(wetGain.gain, s.reverb * 0.004)
    set(echoGain.gain, s.delay * 0.004)
    set(bass.gain, s.musicBass * 0.08)
    set(output.gain, s.output)
  }
  apply(settings)

  const sources: AudioBufferSourceNode[] = []

  function schedule(buffer: AudioBuffer | null, destination: AudioNode, position: number): void {
    if (!buffer || position >= buffer.duration) return
    const src = ctx.createBufferSource()
    src.buffer = buffer
    src.connect(destination)
    src.playbackRate.value = speed
    src.start(now + Math.max(0, -position) / speed, Math.max(0, position))
    sources.push(src)
  }
  schedule(backingBuffer, musicGain, mixPosition)
  schedule(vocalBuffer, rider, vocalPosition)
  monitor?.connect(highpass)

  return {
    update(next: MixSettings) {
      apply(next, true)
    },
    stop() {
      monitor?.disconnect(highpass)
      for (const src of sources) {
        try { src.stop() } catch { /* already stopped */ }
        try { src.disconnect() } catch { /* ignore */ }
      }
      for (const node of [rider, highpass, hum, warmth, presence, vocalComp, convolver, echo, echoGain, wetGain, vocalGain, musicGain, bass, space, musicRider, output, masterLimiter]) {
        try { node.disconnect() } catch { /* ignore */ }
      }
    },
  }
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
  // Leave headroom for AAC overshoot even on transients faster than the limiter.
  const channels = [rendered.getChannelData(0), rendered.getChannelData(1)]
  // Reverb and compressor lookahead can still be audible when the video ends.
  const fade = Math.min(totalFrames, Math.round(targetSampleRate * 0.006))
  let peak = 0
  for (const channel of channels) {
    for (let i = 0; i < fade; i++) channel[totalFrames - 1 - i] *= i / fade
    for (let i = 0; i < channel.length; i++) peak = Math.max(peak, Math.abs(channel[i]))
  }
  if (peak > 0.8) {
    for (const channel of channels) {
      for (let i = 0; i < channel.length; i++) channel[i] *= 0.8 / peak
    }
  }
  return rendered
}
