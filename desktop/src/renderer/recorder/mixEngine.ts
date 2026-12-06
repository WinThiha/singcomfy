export type ListeningMode = 'headphones' | 'speakers'

export interface AudioStem {
  sampleRate: number
  left: Float32Array
  right: Float32Array
}

export interface MixSettings {
  /** 0 to 2 (1 = 100%). */
  vocalVolume: number
  /** 0 to 2 (1 = 100%). */
  musicVolume: number
  /** -500 to +500 ms. Positive delays vocal relative to music; negative advances vocal. */
  syncOffsetMs: number
  /** 0 to 1. Blends high-pass, gentle presence + compression, and (in headphone mode) subtle room reverb. */
  vocalPolish: number
  /** True for Speaker/Room recordings: disables extra reverb and uses room-mastering EQ/compression. */
  roomMode: boolean
}

export const DEFAULT_MIX_SETTINGS: MixSettings = {
  vocalVolume: 1.0,
  musicVolume: 0.85,
  syncOffsetMs: 0,
  vocalPolish: 0.35,
  roomMode: false,
}

export const DEFAULT_SPEAKERS_MIX: MixSettings = {
  vocalVolume: 1.15,
  musicVolume: 0,
  syncOffsetMs: 0,
  vocalPolish: 0.45,
  roomMode: true,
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

function applyVocalPolishParams(
  polish: number,
  roomMode: boolean,
  highpass: BiquadFilterNode,
  presence: BiquadFilterNode,
  comp: DynamicsCompressorNode,
  dryGain: GainNode,
  wetGain: GainNode,
): void {
  const p = Math.max(0, Math.min(1, polish))
  highpass.frequency.value = p > 0.01 ? (roomMode ? 75 : 85) : 20
  presence.gain.value = p * (roomMode ? 2.2 : 2.5)
  comp.threshold.value = roomMode ? -14 - p * 10 : -10 - p * 12
  comp.ratio.value = 1 + p * (roomMode ? 2.6 : 3.0)
  comp.knee.value = 10
  comp.attack.value = 0.008
  comp.release.value = 0.16
  dryGain.gain.value = 1
  wetGain.gain.value = roomMode ? 0 : p * 0.32
}

export function startMixPlayback(
  ctx: BaseAudioContext,
  vocalBuffer: AudioBuffer | null,
  backingBuffer: AudioBuffer | null,
  settings: MixSettings,
  destination: AudioNode,
  playbackOffsetSec = 0,
  reverbImpulse?: AudioBuffer,
): LiveMixHandle {
  const masterLimiter = ctx.createDynamicsCompressor()
  masterLimiter.threshold.value = -1.0
  masterLimiter.knee.value = 3
  masterLimiter.ratio.value = 16
  masterLimiter.attack.value = 0.002
  masterLimiter.release.value = 0.15
  masterLimiter.connect(destination)

  const vocalGain = ctx.createGain()
  const musicGain = ctx.createGain()
  const highpass = ctx.createBiquadFilter()
  highpass.type = 'highpass'
  const presence = ctx.createBiquadFilter()
  presence.type = 'peaking'
  presence.frequency.value = 3400
  presence.Q.value = 1.0
  const vocalComp = ctx.createDynamicsCompressor()
  const dryGain = ctx.createGain()
  const wetGain = ctx.createGain()
  const convolver = ctx.createConvolver()
  convolver.buffer = reverbImpulse ?? createReverbImpulse(ctx)

  highpass.connect(presence)
  presence.connect(vocalComp)
  vocalComp.connect(dryGain)
  vocalComp.connect(convolver)
  convolver.connect(wetGain)
  dryGain.connect(vocalGain)
  wetGain.connect(vocalGain)
  vocalGain.connect(masterLimiter)
  musicGain.connect(masterLimiter)

  vocalGain.gain.value = Math.max(0, Math.min(2, settings.vocalVolume))
  musicGain.gain.value = Math.max(0, Math.min(2, settings.musicVolume))
  applyVocalPolishParams(settings.vocalPolish, settings.roomMode, highpass, presence, vocalComp, dryGain, wetGain)

  const now = ctx.currentTime
  const syncSec = Math.max(-0.5, Math.min(0.5, settings.syncOffsetMs / 1000))
  const sources: AudioBufferSourceNode[] = []

  if (backingBuffer && playbackOffsetSec < backingBuffer.duration) {
    const src = ctx.createBufferSource()
    src.buffer = backingBuffer
    src.connect(musicGain)
    src.start(now, Math.max(0, playbackOffsetSec))
    sources.push(src)
  }

  if (vocalBuffer) {
    // Positive syncSec delays vocal; negative advances vocal.
    const vocalSeek = playbackOffsetSec - syncSec
    if (vocalSeek >= 0) {
      if (vocalSeek < vocalBuffer.duration) {
        const src = ctx.createBufferSource()
        src.buffer = vocalBuffer
        src.connect(highpass)
        src.start(now, vocalSeek)
        sources.push(src)
      }
    } else {
      const delay = -vocalSeek
      const src = ctx.createBufferSource()
      src.buffer = vocalBuffer
      src.connect(highpass)
      src.start(now + delay, 0)
      sources.push(src)
    }
  }

  return {
    update(next: MixSettings) {
      vocalGain.gain.value = Math.max(0, Math.min(2, next.vocalVolume))
      musicGain.gain.value = Math.max(0, Math.min(2, next.musicVolume))
      applyVocalPolishParams(next.vocalPolish, next.roomMode, highpass, presence, vocalComp, dryGain, wetGain)
    },
    stop() {
      for (const src of sources) {
        try { src.stop() } catch { /* already stopped */ }
        try { src.disconnect() } catch { /* ignore */ }
      }
      for (const node of [highpass, presence, vocalComp, convolver, dryGain, wetGain, vocalGain, musicGain, masterLimiter]) {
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
): Promise<AudioBuffer> {
  const safeDuration = Math.max(0.1, durationSec)
  const totalFrames = Math.ceil(safeDuration * targetSampleRate)
  const offline = new OfflineAudioContext(2, totalFrames, targetSampleRate)
  const vocalBuffer = vocal ? createAudioBufferFromStem(offline, vocal) : null
  const backingBuffer = backing ? createAudioBufferFromStem(offline, backing) : null
  startMixPlayback(offline, vocalBuffer, backingBuffer, settings, offline.destination, 0)
  return offline.startRendering()
}
