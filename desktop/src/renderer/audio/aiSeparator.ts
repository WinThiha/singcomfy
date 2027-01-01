import * as ort from 'onnxruntime-web'
import { ArrayBufferTarget, Muxer } from 'mp4-muxer'

// UVR-MDX-NET-Inst_HQ_3.onnx parameters
const SAMPLE_RATE = 44100
const N_FFT = 6144
const M_FFT = 2048 // N_FFT = 3 * M_FFT
const HOP = 1024
const DIM_F = 3072
const DIM_T = 256
const COMPENSATE = 1.035
const SQRT3_2 = Math.sqrt(3) / 2

export interface SeparationProgress {
  stage: 'loading-model' | 'decoding' | 'separating' | 'encoding'
  progress: number // 0..1
  message: string
}

export interface SeparatedStemResult {
  bytes: Uint8Array
  codec: 'aac' | 'opus'
  sampleRate: number
  primingSamples: number
  durationSec: number
}

// Reusable 6144-pt mixed radix-3 + radix-2 FFT
class Fft6144 {
  private readonly bitRev = new Int32Array(M_FFT)
  private readonly cos2048 = new Float64Array(M_FFT / 2)
  private readonly sin2048 = new Float64Array(M_FFT / 2)
  private readonly tw1Re = new Float64Array(M_FFT)
  private readonly tw1Im = new Float64Array(M_FFT)
  private readonly tw2Re = new Float64Array(M_FFT)
  private readonly tw2Im = new Float64Array(M_FFT)
  private readonly subRe = [new Float64Array(M_FFT), new Float64Array(M_FFT), new Float64Array(M_FFT)]
  private readonly subIm = [new Float64Array(M_FFT), new Float64Array(M_FFT), new Float64Array(M_FFT)]

  constructor() {
    for (let i = 0; i < M_FFT; i++) {
      let rev = 0
      let v = i
      for (let b = 0; b < 11; b++) {
        rev = (rev << 1) | (v & 1)
        v >>>= 1
      }
      this.bitRev[i] = rev
    }
    for (let i = 0; i < M_FFT / 2; i++) {
      const ang = (-2 * Math.PI * i) / M_FFT
      this.cos2048[i] = Math.cos(ang)
      this.sin2048[i] = Math.sin(ang)
    }
    for (let k = 0; k < M_FFT; k++) {
      const a1 = (-2 * Math.PI * k) / N_FFT
      this.tw1Re[k] = Math.cos(a1)
      this.tw1Im[k] = Math.sin(a1)
      const a2 = (-4 * Math.PI * k) / N_FFT
      this.tw2Re[k] = Math.cos(a2)
      this.tw2Im[k] = Math.sin(a2)
    }
  }

  private fft2048(re: Float64Array, im: Float64Array, inverse: boolean): void {
    const bitRev = this.bitRev
    for (let i = 0; i < M_FFT; i++) {
      const j = bitRev[i]
      if (j > i) {
        const tr = re[i]; re[i] = re[j]; re[j] = tr
        const ti = im[i]; im[i] = im[j]; im[j] = ti
      }
    }
    const cosT = this.cos2048
    const sinT = this.sin2048
    for (let len = 2; len <= M_FFT; len <<= 1) {
      const half = len >>> 1
      const step = M_FFT / len
      for (let i = 0; i < M_FFT; i += len) {
        let t = 0
        for (let j = 0; j < half; j++) {
          const wr = cosT[t]
          const wi = inverse ? -sinT[t] : sinT[t]
          t += step
          const u = i + j
          const v = u + half
          const vr = re[v] * wr - im[v] * wi
          const vi = re[v] * wi + im[v] * wr
          re[v] = re[u] - vr
          im[v] = im[u] - vi
          re[u] += vr
          im[u] += vi
        }
      }
    }
  }

  transform(re: Float64Array, im: Float64Array, inverse: boolean): void {
    const [r0, r1, r2] = this.subRe
    const [i0, i1, i2] = this.subIm
    for (let m = 0; m < M_FFT; m++) {
      const p = m * 3
      r0[m] = re[p]; i0[m] = im[p]
      r1[m] = re[p + 1]; i1[m] = im[p + 1]
      r2[m] = re[p + 2]; i2[m] = im[p + 2]
    }
    this.fft2048(r0, i0, inverse)
    this.fft2048(r1, i1, inverse)
    this.fft2048(r2, i2, inverse)

    const sSign = inverse ? -SQRT3_2 : SQRT3_2
    for (let k = 0; k < M_FFT; k++) {
      const ar = r0[k], ai = i0[k]
      const w1r = this.tw1Re[k]
      const w1i = inverse ? -this.tw1Im[k] : this.tw1Im[k]
      const w2r = this.tw2Re[k]
      const w2i = inverse ? -this.tw2Im[k] : this.tw2Im[k]

      const br = r1[k] * w1r - i1[k] * w1i
      const bi = r1[k] * w1i + i1[k] * w1r
      const cr = r2[k] * w2r - i2[k] * w2i
      const ci = r2[k] * w2i + i2[k] * w2r

      const sumR = br + cr
      const sumI = bi + ci
      const difR = br - cr
      const difI = bi - ci

      re[k] = ar + sumR
      im[k] = ai + sumI

      const halfR = ar - 0.5 * sumR
      const halfI = ai - 0.5 * sumI
      const rotR = sSign * difI
      const rotI = -sSign * difR

      re[k + M_FFT] = halfR + rotR
      im[k + M_FFT] = halfI + rotI
      re[k + 2 * M_FFT] = halfR - rotR
      im[k + 2 * M_FFT] = halfI - rotI
    }

    if (inverse) {
      const invN = 1 / N_FFT
      for (let i = 0; i < N_FFT; i++) {
        re[i] *= invN
        im[i] *= invN
      }
    }
  }
}

let cachedSession: Promise<ort.InferenceSession> | null = null
let cachedModelUrl = ''

async function getSession(modelUrl: string): Promise<ort.InferenceSession> {
  if (cachedSession && cachedModelUrl === modelUrl) return cachedSession
  cachedModelUrl = modelUrl

  // Serve ORT JS loader + WASM binary from our own renderer ./ort/ path (works in Vite dev & packaged file://).
  const ortBase = new URL('./ort/', document.baseURI).href
  ort.env.wasm.wasmPaths = {
    mjs: `${ortBase}ort-wasm-simd-threaded.jsep.mjs`,
    wasm: `${ortBase}ort-wasm-simd-threaded.jsep.wasm`,
  }
  ort.env.wasm.proxy = false
  // Only enable threaded WASM when SharedArrayBuffer / cross-origin isolation is active.
  ort.env.wasm.numThreads = globalThis.crossOriginIsolated
    ? Math.min(4, navigator.hardwareConcurrency || 4)
    : 1

  const hasWebGpu = typeof navigator !== 'undefined' && 'gpu' in navigator
  const createWith = (providers: ort.InferenceSession.ExecutionProviderConfig[]) =>
    ort.InferenceSession.create(modelUrl, {
      executionProviders: providers,
      graphOptimizationLevel: 'all',
    })

  cachedSession = (hasWebGpu
    ? createWith(['webgpu', 'wasm']).catch(() => createWith(['wasm']))
    : createWith(['wasm'])
  ).catch((err) => {
    cachedSession = null
    cachedModelUrl = ''
    throw err
  })
  return cachedSession
}

async function decodeTo44kStereo(mediaUrl: string): Promise<{ left: Float32Array; right: Float32Array }> {
  const resp = await fetch(mediaUrl)
  if (!resp.ok) throw new Error(`Could not read track audio (${resp.status})`)
  const arrayBuf = await resp.arrayBuffer()
  const decodeCtx = new AudioContext({ sampleRate: SAMPLE_RATE })
  let decoded: AudioBuffer
  try {
    decoded = await decodeCtx.decodeAudioData(arrayBuf)
  } finally {
    await decodeCtx.close().catch(() => {})
  }
  const targetFrames = Math.ceil(decoded.duration * SAMPLE_RATE)
  if (decoded.sampleRate === SAMPLE_RATE && decoded.numberOfChannels >= 2) {
    return {
      left: new Float32Array(decoded.getChannelData(0)),
      right: new Float32Array(decoded.getChannelData(1)),
    }
  }
  const offline = new OfflineAudioContext(2, targetFrames, SAMPLE_RATE)
  const src = offline.createBufferSource()
  src.buffer = decoded
  src.connect(offline.destination)
  src.start(0)
  const rendered = await offline.startRendering()
  return {
    left: new Float32Array(rendered.getChannelData(0)),
    right: new Float32Array(rendered.getChannelData(1)),
  }
}

async function encodeCompressedM4a(
  left: Float32Array,
  right: Float32Array,
  sampleRate: number,
): Promise<SeparatedStemResult> {
  if (typeof AudioEncoder === 'undefined' || typeof AudioData === 'undefined') {
    throw new Error('WebCodecs AudioEncoder is unavailable in this environment')
  }

  // Prefer AAC-LC (universal playback & ~1024-sample priming delay), fall back to Opus in MP4.
  let codec: 'aac' | 'opus' = 'aac'
  let encoderConfig: AudioEncoderConfig = {
    codec: 'mp4a.40.2',
    sampleRate,
    numberOfChannels: 2,
    bitrate: 128_000,
  }
  let encSampleRate = sampleRate
  let primingSamples = 1024

  const aacSupport = await AudioEncoder.isConfigSupported(encoderConfig).catch(() => ({ supported: false }))
  if (!aacSupport.supported) {
    codec = 'opus'
    encSampleRate = 48000
    primingSamples = 312
    encoderConfig = {
      codec: 'opus',
      sampleRate: encSampleRate,
      numberOfChannels: 2,
      bitrate: 128_000,
    }
    const opusSupport = await AudioEncoder.isConfigSupported(encoderConfig).catch(() => ({ supported: false }))
    if (!opusSupport.supported) {
      throw new Error('Neither AAC nor Opus AudioEncoder is supported on this platform')
    }
  }

  let encL = left
  let encR = right
  if (encSampleRate !== sampleRate) {
    const targetLen = Math.ceil((left.length / sampleRate) * encSampleRate)
    const offline = new OfflineAudioContext(2, targetLen, encSampleRate)
    const buf = offline.createBuffer(2, left.length, sampleRate)
    buf.getChannelData(0).set(left)
    buf.getChannelData(1).set(right)
    const src = offline.createBufferSource()
    src.buffer = buf
    src.connect(offline.destination)
    src.start(0)
    const resampled = await offline.startRendering()
    encL = resampled.getChannelData(0)
    encR = resampled.getChannelData(1)
  }

  const target = new ArrayBufferTarget()
  const muxer = new Muxer({
    target,
    audio: {
      codec,
      numberOfChannels: 2,
      sampleRate: encSampleRate,
    },
    fastStart: 'in-memory',
  })

  let encodeError: Error | null = null
  const encoder = new AudioEncoder({
    output: (chunk, meta) => {
      muxer.addAudioChunk(chunk, meta)
    },
    error: (err) => {
      encodeError = err instanceof Error ? err : new Error(String(err))
    },
  })
  encoder.configure(encoderConfig)

  const blockFrames = 4096
  const totalFrames = encL.length
  for (let offset = 0; offset < totalFrames; offset += blockFrames) {
    if (encodeError) throw encodeError
    const count = Math.min(blockFrames, totalFrames - offset)
    const planar = new Float32Array(count * 2)
    planar.set(encL.subarray(offset, offset + count), 0)
    planar.set(encR.subarray(offset, offset + count), count)
    const audioData = new AudioData({
      format: 'f32-planar',
      sampleRate: encSampleRate,
      numberOfFrames: count,
      numberOfChannels: 2,
      timestamp: Math.round((offset / encSampleRate) * 1_000_000),
      data: planar,
    })
    encoder.encode(audioData)
    audioData.close()
    if (encoder.encodeQueueSize > 8) {
      await new Promise((r) => setTimeout(r, 4))
    }
  }

  await encoder.flush()
  encoder.close()
  if (encodeError) throw encodeError
  muxer.finalize()

  return {
    bytes: new Uint8Array(target.buffer),
    codec,
    sampleRate: encSampleRate,
    primingSamples,
    durationSec: left.length / sampleRate,
  }
}

export async function separateInstrumentalOnDevice(
  mediaUrl: string,
  modelUrl: string,
  onProgress: (p: SeparationProgress) => void,
  signal?: AbortSignal,
): Promise<SeparatedStemResult> {
  if (signal?.aborted) throw new Error('Canceled')

  onProgress({ stage: 'loading-model', progress: 0.02, message: 'Loading AI model...' })
  const session = await getSession(modelUrl)
  if (signal?.aborted) throw new Error('Canceled')

  onProgress({ stage: 'decoding', progress: 0.08, message: 'Decoding audio...' })
  const { left, right } = await decodeTo44kStereo(mediaUrl)
  if (signal?.aborted) throw new Error('Canceled')

  const totalSamples = left.length
  const chunkSamples = (DIM_T - 1) * HOP // 255 * 1024 = 261,120 (~5.92s)
  const stepSamples = Math.floor(chunkSamples / 2) // 50% overlap between chunks
  const padHalf = N_FFT / 2

  const fft = new Fft6144()
  const win = new Float64Array(N_FFT)
  for (let i = 0; i < N_FFT; i++) {
    win[i] = 0.5 * (1 - Math.cos((2 * Math.PI * i) / N_FFT))
  }

  // Output accumulation + overlap weight buffers
  const outL = new Float32Array(totalSamples)
  const outR = new Float32Array(totalSamples)
  const weightSum = new Float32Array(totalSamples)

  const re = new Float64Array(N_FFT)
  const im = new Float64Array(N_FFT)
  const inputData = new Float32Array(4 * DIM_F * DIM_T)
  const chunkOutL = new Float64Array(chunkSamples + N_FFT)
  const chunkOutR = new Float64Array(chunkSamples + N_FFT)
  const olaNorm = new Float64Array(chunkSamples + N_FFT)

  const inputName = session.inputNames[0]
  const outputName = session.outputNames[0]

  const numChunks = Math.max(1, Math.ceil(Math.max(0, totalSamples - chunkSamples) / stepSamples) + 1)

  for (let c = 0; c < numChunks; c++) {
    if (signal?.aborted) throw new Error('Canceled')
    const start = Math.min(c * stepSamples, Math.max(0, totalSamples - chunkSamples))

    // 1. Forward STFT for DIM_T frames -> [1, 4, DIM_F, DIM_T]
    for (let t = 0; t < DIM_T; t++) {
      const center = start + t * HOP
      for (let i = 0; i < N_FFT; i++) {
        const idx = center + i - padHalf
        const w = win[i]
        if (idx >= 0 && idx < totalSamples) {
          re[i] = left[idx] * w
          im[i] = right[idx] * w
        } else {
          re[i] = 0
          im[i] = 0
        }
      }
      fft.transform(re, im, false)

      // Unpack two-real-in-one-complex spectrum for bins 0..DIM_F-1
      // k = 0 (real only)
      inputData[0 * DIM_F * DIM_T + 0 * DIM_T + t] = re[0]
      inputData[1 * DIM_F * DIM_T + 0 * DIM_T + t] = 0
      inputData[2 * DIM_F * DIM_T + 0 * DIM_T + t] = im[0]
      inputData[3 * DIM_F * DIM_T + 0 * DIM_T + t] = 0

      for (let k = 1; k < DIM_F; k++) {
        const nk = N_FFT - k
        const aRe = re[k], aIm = im[k]
        const bRe = re[nk], bIm = im[nk]
        const lRe = 0.5 * (aRe + bRe)
        const lIm = 0.5 * (aIm - bIm)
        const rRe = 0.5 * (aIm + bIm)
        const rIm = 0.5 * (bRe - aRe)
        const base = k * DIM_T + t
        inputData[base] = lRe
        inputData[DIM_F * DIM_T + base] = lIm
        inputData[2 * DIM_F * DIM_T + base] = rRe
        inputData[3 * DIM_F * DIM_T + base] = rIm
      }
    }

    // 2. ONNX inference
    const tensor = new ort.Tensor('float32', inputData, [1, 4, DIM_F, DIM_T])
    const results = await session.run({ [inputName]: tensor })
    const outTensor = results[outputName]
    const spec = outTensor.data as Float32Array

    // 3. Inverse STFT overlap-add
    chunkOutL.fill(0)
    chunkOutR.fill(0)
    olaNorm.fill(0)

    for (let t = 0; t < DIM_T; t++) {
      re.fill(0)
      im.fill(0)
      re[0] = spec[t]
      im[0] = spec[2 * DIM_F * DIM_T + t]
      for (let k = 1; k < DIM_F; k++) {
        const base = k * DIM_T + t
        const lRe = spec[base]
        const lIm = spec[DIM_F * DIM_T + base]
        const rRe = spec[2 * DIM_F * DIM_T + base]
        const rIm = spec[3 * DIM_F * DIM_T + base]
        const nk = N_FFT - k
        re[k] = lRe - rIm
        im[k] = lIm + rRe
        re[nk] = lRe + rIm
        im[nk] = rRe - lIm
      }
      fft.transform(re, im, true)

      const frameStart = t * HOP
      for (let i = 0; i < N_FFT; i++) {
        const w = win[i]
        const pos = frameStart + i
        if (pos < chunkOutL.length) {
          chunkOutL[pos] += re[i] * w
          chunkOutR[pos] += im[i] * w
          olaNorm[pos] += w * w
        }
      }
    }

    // 4. Triangular crossfade into global output buffer
    const validLen = Math.min(chunkSamples, totalSamples - start)
    for (let i = 0; i < validLen; i++) {
      const olaPos = i + padHalf
      const norm = olaNorm[olaPos] > 1e-8 ? 1 / olaNorm[olaPos] : 0
      // Raised-cosine taper at chunk boundaries
      const edge = Math.min(i, validLen - 1 - i)
      const fadeLen = Math.min(stepSamples / 2, validLen / 4)
      const blendW = fadeLen > 0 && edge < fadeLen ? 0.5 * (1 - Math.cos((Math.PI * edge) / fadeLen)) + 1e-3 : 1
      const gIdx = start + i
      outL[gIdx] += chunkOutL[olaPos] * norm * COMPENSATE * blendW
      outR[gIdx] += chunkOutR[olaPos] * norm * COMPENSATE * blendW
      weightSum[gIdx] += blendW
    }

    const frac = (c + 1) / numChunks
    onProgress({
      stage: 'separating',
      progress: 0.1 + frac * 0.78,
      message: `Separating vocals (${Math.round(frac * 100)}%)...`,
    })
    // Yield to event loop so UI updates and cancel works smoothly
    await new Promise((r) => setTimeout(r, 0))
  }

  for (let i = 0; i < totalSamples; i++) {
    const invW = weightSum[i] > 1e-6 ? 1 / weightSum[i] : 0
    outL[i] = Math.max(-1, Math.min(1, outL[i] * invW))
    outR[i] = Math.max(-1, Math.min(1, outR[i] * invW))
  }

  if (signal?.aborted) throw new Error('Canceled')
  onProgress({ stage: 'encoding', progress: 0.9, message: 'Compressing instrumental...' })
  const encoded = await encodeCompressedM4a(outL, outR, SAMPLE_RATE)
  onProgress({ stage: 'encoding', progress: 1, message: 'Done' })
  return encoded
}
