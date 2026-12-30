// Real-time 2048-pt STFT stereo spectral center-suppression vocal remover worklet.
class SingComfyVocalProcessor extends AudioWorkletProcessor {
  constructor() {
    super()
    const N = 2048
    const HALF = N >> 1
    this.N = N
    this.HALF = HALF
    this.MASK = N - 1
    this.HOP = 512

    this.bitRev = new Int32Array(N)
    this.cosTable = new Float32Array(HALF)
    this.sinTable = new Float32Array(HALF)
    this.winA = new Float32Array(N)
    this.winS = new Float32Array(N)
    this.bandW = new Float32Array(HALF + 1)

    for (let i = 0; i < N; i++) {
      let rev = 0
      let v = i
      for (let b = 0; b < 11; b++) {
        rev = (rev << 1) | (v & 1)
        v >>>= 1
      }
      this.bitRev[i] = rev
    }
    for (let i = 0; i < HALF; i++) {
      const ang = (-2 * Math.PI * i) / N
      this.cosTable[i] = Math.cos(ang)
      this.sinTable[i] = Math.sin(ang)
    }
    const synthScale = 2 / 3
    for (let i = 0; i < N; i++) {
      const w = 0.5 * (1 - Math.cos((2 * Math.PI * i) / N))
      this.winA[i] = w
      this.winS[i] = w * synthScale
    }

    const binHz = sampleRate / N
    for (let k = 0; k <= HALF; k++) {
      const f = k * binHz
      if (f < 140) this.bandW[k] = 0
      else if (f < 240) this.bandW[k] = 0.5 * (1 - Math.cos((Math.PI * (f - 140)) / 100))
      else if (f <= 4500) this.bandW[k] = 1
      else if (f < 9000) this.bandW[k] = 0.15 + 0.85 * 0.5 * (1 + Math.cos((Math.PI * (f - 4500)) / 4500))
      else this.bandW[k] = 0.15
    }

    this.inL = new Float32Array(N)
    this.inR = new Float32Array(N)
    this.outL = new Float32Array(N)
    this.outR = new Float32Array(N)
    this.fftRe = new Float32Array(N)
    this.fftIm = new Float32Array(N)
    this.smoothG = new Float32Array(HALF + 1)
    this.smoothG.fill(1)

    this.writePos = 0
    this.hopCount = 0
    this.vocal = 0
    this.bypass = true

    this.port.onmessage = (event) => {
      const msg = event.data
      if (!msg) return
      if (typeof msg.vocal === 'number' && Number.isFinite(msg.vocal)) {
        this.vocal = Math.min(1, Math.max(0, msg.vocal))
      }
      if (typeof msg.bypass === 'boolean') {
        if (msg.bypass && !this.bypass) {
          this.inL.fill(0)
          this.inR.fill(0)
          this.outL.fill(0)
          this.outR.fill(0)
          this.smoothG.fill(1)
          this.writePos = 0
          this.hopCount = 0
        }
        this.bypass = msg.bypass
      }
    }
  }

  _fft(re, im, inverse) {
    const N = this.N
    const bitRev = this.bitRev
    for (let i = 0; i < N; i++) {
      const j = bitRev[i]
      if (j > i) {
        const tr = re[i]; re[i] = re[j]; re[j] = tr
        const ti = im[i]; im[i] = im[j]; im[j] = ti
      }
    }
    const cosT = this.cosTable
    const sinT = this.sinTable
    for (let len = 2; len <= N; len <<= 1) {
      const halfLen = len >>> 1
      const step = N / len
      for (let i = 0; i < N; i += len) {
        let t = 0
        for (let j = 0; j < halfLen; j++) {
          const wr = cosT[t]
          const wi = inverse ? -sinT[t] : sinT[t]
          t += step
          const u = i + j
          const v = u + halfLen
          const vr = re[v] * wr - im[v] * wi
          const vi = re[v] * wi + im[v] * wr
          re[v] = re[u] - vr
          im[v] = im[u] - vi
          re[u] += vr
          im[u] += vi
        }
      }
    }
    if (inverse) {
      const invN = 1 / N
      for (let i = 0; i < N; i++) {
        re[i] *= invN
        im[i] *= invN
      }
    }
  }

  _processFrame() {
    const N = this.N
    const HALF = this.HALF
    const MASK = this.MASK
    const wp = this.writePos
    const re = this.fftRe
    const im = this.fftIm
    const inL = this.inL
    const inR = this.inR
    const winA = this.winA
    const winS = this.winS
    const bandW = this.bandW
    const smoothG = this.smoothG
    const vocal = this.vocal

    for (let i = 0; i < N; i++) {
      const idx = (wp + i) & MASK
      const w = winA[i]
      re[i] = inL[idx] * w
      im[i] = inR[idx] * w
    }

    this._fft(re, im, false)

    for (let k = 1; k < HALF; k++) {
      const bw = bandW[k]
      if (bw <= 0) continue
      const nk = N - k
      const aRe = re[k], aIm = im[k]
      const bRe = re[nk], bIm = im[nk]

      const lRe = 0.5 * (aRe + bRe)
      const lIm = 0.5 * (aIm - bIm)
      const rRe = 0.5 * (aIm + bIm)
      const rIm = 0.5 * (bRe - aRe)

      const mRe = 0.5 * (lRe + rRe)
      const mIm = 0.5 * (lIm + rIm)
      const sRe = 0.5 * (lRe - rRe)
      const sIm = 0.5 * (lIm - rIm)

      const mPow = mRe * mRe + mIm * mIm
      const sPow = sRe * sRe + sIm * sIm
      let rawMask = (mPow - sPow) / (mPow + sPow + 1e-12)
      if (rawMask < 0) rawMask = 0
      else if (rawMask > 1) rawMask = 1
      const centerMask = rawMask * Math.sqrt(rawMask)

      let target = 1 - vocal * bw * centerMask
      if (target < 0) target = 0
      else if (target > 1) target = 1
      const g = 0.55 * smoothG[k] + 0.45 * target
      smoothG[k] = g

      const sg = 1 + 0.25 * vocal * bw
      const nmRe = mRe * g, nmIm = mIm * g
      const nsRe = sRe * sg, nsIm = sIm * sg
      const nlRe = nmRe + nsRe, nlIm = nmIm + nsIm
      const nrRe = nmRe - nsRe, nrIm = nmIm - nsIm

      re[k] = nlRe - nrIm
      im[k] = nlIm + nrRe
      re[nk] = nlRe + nrIm
      im[nk] = nrRe - nlIm
    }

    this._fft(re, im, true)

    const outL = this.outL
    const outR = this.outR
    for (let i = 0; i < N; i++) {
      const idx = (wp + i) & MASK
      const w = winS[i]
      outL[idx] += re[i] * w
      outR[idx] += im[i] * w
    }
  }

  process(inputs, outputs) {
    const input = inputs[0]
    const output = outputs[0]
    if (!output || output.length === 0) return true
    const outL = output[0]
    const outR = output.length > 1 ? output[1] : null
    if (!input || input.length === 0) {
      outL.fill(0)
      if (outR) outR.fill(0)
      return true
    }
    const inL = input[0]
    const inR = input.length > 1 ? input[1] : inL
    const frames = outL.length

    if (this.bypass || this.vocal <= 0.001) {
      for (let i = 0; i < frames; i++) {
        outL[i] = inL[i]
        if (outR) outR[i] = inR[i]
      }
      return true
    }

    const MASK = this.MASK
    const HOP = this.HOP
    const ringInL = this.inL
    const ringInR = this.inR
    const ringOutL = this.outL
    const ringOutR = this.outR
    let wp = this.writePos
    let hc = this.hopCount

    for (let i = 0; i < frames; i++) {
      ringInL[wp] = inL[i]
      ringInR[wp] = inR[i]
      outL[i] = ringOutL[wp]
      if (outR) outR[i] = ringOutR[wp]
      ringOutL[wp] = 0
      ringOutR[wp] = 0
      wp = (wp + 1) & MASK
      hc++
      if (hc >= HOP) {
        hc = 0
        this.writePos = wp
        this._processFrame()
      }
    }
    this.writePos = wp
    this.hopCount = hc
    return true
  }
}

registerProcessor('singcomfy-vocal', SingComfyVocalProcessor)
