/**
 * Lightweight radix-2 Cooley-Tukey FFT with Hann window and log-spaced 28-band mapping.
 * Shared across Desktop live preview, offline Audio/Vinyl re-composition, and peak-hold ballistics.
 */

export const SPECTRUM_BANDS = 28

export interface SpectrumBallistics {
  bins: Float32Array
  peaks: Float32Array
  holdFrames: Float32Array
  bass: number
}

export function createSpectrumBallistics(bandCount = SPECTRUM_BANDS): SpectrumBallistics {
  return {
    bins: new Float32Array(bandCount),
    peaks: new Float32Array(bandCount),
    holdFrames: new Float32Array(bandCount),
    bass: 0,
  }
}

export function resetSpectrumBallistics(state: SpectrumBallistics): void {
  state.bins.fill(0)
  state.peaks.fill(0)
  state.holdFrames.fill(0)
  state.bass = 0
}

/**
 * Updates smoothed 28-band magnitudes with fast-attack / slow-release ballistics,
 * peak-hold caps (hold + smooth gravity drop), and bass energy metric (0..1).
 */
export function updateSpectrumBallistics(
  state: SpectrumBallistics,
  rawBands: Float32Array,
  dtSec = 1 / 30,
): void {
  const dt = Math.max(0.004, Math.min(0.1, dtSec))
  const attack = 1 - Math.exp(-dt * 28)   // snappy rise
  const release = 1 - Math.exp(-dt * 5.8) // smooth natural decay
  const peakFall = dt * 0.42
  const n = Math.min(state.bins.length, rawBands.length)

  let bassSum = 0
  const bassCount = Math.min(5, n)

  for (let i = 0; i < n; i++) {
    const target = Math.max(0, Math.min(1, rawBands[i]))
    const cur = state.bins[i]
    const next = target > cur ? cur + (target - cur) * attack : cur + (target - cur) * release
    state.bins[i] = next

    if (next >= state.peaks[i]) {
      state.peaks[i] = next
      state.holdFrames[i] = 0.24 // hold ~240ms before falling
    } else if (state.holdFrames[i] > 0) {
      state.holdFrames[i] = Math.max(0, state.holdFrames[i] - dt)
    } else {
      state.peaks[i] = Math.max(next, state.peaks[i] - peakFall)
    }

    if (i < bassCount) bassSum += next
  }

  const rawBass = bassCount > 0 ? bassSum / bassCount : 0
  const bassAlpha = rawBass > state.bass ? 1 - Math.exp(-dt * 20) : 1 - Math.exp(-dt * 6)
  state.bass = state.bass + (rawBass - state.bass) * bassAlpha
}

/**
 * Computes log-spaced band edges (inclusive start, exclusive end) for an FFT bin array.
 * Covers ~45 Hz to ~14 kHz so bass, vocal fundamentals, presence, and air each get dedicated bars.
 */
export function buildLogBandEdges(
  fftSize: number,
  sampleRate: number,
  bandCount = SPECTRUM_BANDS,
  minHz = 45,
  maxHz = 14000,
): Int32Array {
  const half = fftSize >> 1
  const safeMax = Math.min(maxHz, sampleRate * 0.46)
  const safeMin = Math.min(minHz, safeMax * 0.5)
  const ratio = safeMax / safeMin
  const binHz = sampleRate / fftSize
  const edges = new Int32Array(bandCount + 1)

  for (let b = 0; b <= bandCount; b++) {
    const f = safeMin * Math.pow(ratio, b / bandCount)
    const idx = Math.round(f / binHz)
    edges[b] = Math.max(1, Math.min(half - 1, idx))
  }
  // Ensure every band spans at least 1 FFT bin monotonically
  for (let b = 1; b <= bandCount; b++) {
    if (edges[b] <= edges[b - 1]) {
      edges[b] = Math.min(half - 1, edges[b - 1] + 1)
    }
  }
  return edges
}

/**
 * Maps an AnalyserNode's byte frequency bins (linear dB-scaled 0..255) into log-spaced 28 bands.
 */
export function mapAnalyserToLogBands(
  freqBytes: Uint8Array,
  edges: Int32Array,
  out: Float32Array,
): void {
  const bandCount = Math.min(out.length, edges.length - 1)
  const maxIdx = freqBytes.length - 1
  for (let b = 0; b < bandCount; b++) {
    const start = Math.min(maxIdx, edges[b])
    const end = Math.min(freqBytes.length, Math.max(start + 1, edges[b + 1]))
    let peak = 0
    let sum = 0
    for (let i = start; i < end; i++) {
      const v = freqBytes[i]
      if (v > peak) peak = v
      sum += v
    }
    const avg = sum / (end - start)
    // Blend peak and average so sharp vocal/snare hits punch while keeping smooth bar bodies
    const raw = (peak * 0.65 + avg * 0.35) / 255
    // Gentle treble lift compensates natural pink-spectrum rolloff in music
    const tilt = 1 + (b / Math.max(1, bandCount - 1)) * 0.28
    out[b] = Math.max(0, Math.min(1, Math.pow(raw, 1.15) * tilt))
  }
}

/**
 * In-place radix-2 Cooley-Tukey FFT on real/imag arrays of power-of-2 length.
 */
function fftInPlace(re: Float32Array, im: Float32Array): void {
  const n = re.length
  // Bit-reversal permutation
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1
    while (j & bit) {
      j ^= bit
      bit >>= 1
    }
    j ^= bit
    if (i < j) {
      const tr = re[i]; re[i] = re[j]; re[j] = tr
      const ti = im[i]; im[i] = im[j]; im[j] = ti
    }
  }
  // Butterfly stages
  for (let len = 2; len <= n; len <<= 1) {
    const half = len >> 1
    const ang = (-2 * Math.PI) / len
    const wCos = Math.cos(ang)
    const wSin = Math.sin(ang)
    for (let i = 0; i < n; i += len) {
      let wr = 1
      let wi = 0
      for (let j = 0; j < half; j++) {
        const idx1 = i + j
        const idx2 = idx1 + half
        const tr = wr * re[idx2] - wi * im[idx2]
        const ti = wr * im[idx2] + wi * re[idx2]
        re[idx2] = re[idx1] - tr
        im[idx2] = im[idx1] - ti
        re[idx1] += tr
        im[idx1] += ti
        const nextWr = wr * wCos - wi * wSin
        wi = wr * wSin + wi * wCos
        wr = nextWr
      }
    }
  }
}

export class OfflineSpectrumAnalyzer {
  readonly fftSize: number
  readonly bandCount: number
  private readonly hann: Float32Array
  private readonly re: Float32Array
  private readonly im: Float32Array
  private readonly edges: Int32Array
  private readonly rawBands: Float32Array
  private readonly ballistics: SpectrumBallistics

  constructor(sampleRate: number, fftSize = 1024, bandCount = SPECTRUM_BANDS) {
    this.fftSize = fftSize
    this.bandCount = bandCount
    this.hann = new Float32Array(fftSize)
    for (let i = 0; i < fftSize; i++) {
      this.hann[i] = 0.5 * (1 - Math.cos((2 * Math.PI * i) / (fftSize - 1)))
    }
    this.re = new Float32Array(fftSize)
    this.im = new Float32Array(fftSize)
    this.edges = buildLogBandEdges(fftSize, sampleRate, bandCount)
    this.rawBands = new Float32Array(bandCount)
    this.ballistics = createSpectrumBallistics(bandCount)
  }

  analyzeWindow(
    samplesLeft: Float32Array,
    samplesRight: Float32Array | null,
    centerFrame: number,
    dtSec: number,
  ): { bins: Float32Array; peaks: Float32Array; bass: number } {
    const n = this.fftSize
    const start = centerFrame - (n >> 1)
    const len = samplesLeft.length
    for (let i = 0; i < n; i++) {
      const idx = start + i
      if (idx >= 0 && idx < len) {
        const s = samplesRight ? (samplesLeft[idx] + samplesRight[idx]) * 0.5 : samplesLeft[idx]
        this.re[i] = s * this.hann[i]
      } else {
        this.re[i] = 0
      }
      this.im[i] = 0
    }

    fftInPlace(this.re, this.im)

    const norm = 2 / n
    const minDb = -66
    const dbRange = 62
    for (let b = 0; b < this.bandCount; b++) {
      const s = this.edges[b]
      const e = Math.max(s + 1, this.edges[b + 1])
      let peakMag = 0
      let sumMag = 0
      for (let i = s; i < e; i++) {
        const mag = Math.hypot(this.re[i], this.im[i]) * norm
        if (mag > peakMag) peakMag = mag
        sumMag += mag
      }
      const blend = peakMag * 0.65 + (sumMag / (e - s)) * 0.35
      const db = 20 * Math.log10(Math.max(1e-6, blend))
      const normalized = Math.max(0, Math.min(1, (db - minDb) / dbRange))
      const tilt = 1 + (b / Math.max(1, this.bandCount - 1)) * 0.25
      this.rawBands[b] = Math.max(0, Math.min(1, normalized * tilt))
    }

    updateSpectrumBallistics(this.ballistics, this.rawBands, dtSec)
    return {
      bins: this.ballistics.bins.slice(),
      peaks: this.ballistics.peaks.slice(),
      bass: this.ballistics.bass,
    }
  }
}
