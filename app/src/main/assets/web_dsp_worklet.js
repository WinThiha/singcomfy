'use strict';

/**
 * Stereo-phase-locked WSOLA Hann-windowed 2-tap overlap-add pitch shifter.
 * Runs in AudioWorkletGlobalScope with zero allocations in process().
 */
const RING = 8192;
const MASK = RING - 1;
const GRAIN_LEN = 2048;
const INV_GRAIN = 1 / GRAIN_LEN;
const SEARCH_RADIUS = 256;
const CORR_LEN = 64;
const COARSE_STEP = 4;
const TWO_PI = 2 * Math.PI;
const SAFETY_HEADROOM = SEARCH_RADIUS + 64;

class SingComfyPitchProcessor extends AudioWorkletProcessor {
    constructor() {
        super();
        this.bufL = new Float32Array(RING);
        this.bufR = new Float32Array(RING);
        this.writeIdx = 0;

        this.pitchRatio = 1.0;
        this.bypass = true;

        this.phase1 = 0.0;
        this.phase2 = 0.5;
        this.delay1 = SAFETY_HEADROOM;
        this.delay2 = SAFETY_HEADROOM;

        this.port.onmessage = (event) => {
            const msg = event.data;
            if (!msg) return;
            if (typeof msg.pitchRatio === 'number' && Number.isFinite(msg.pitchRatio)) {
                this.pitchRatio = Math.min(2.0, Math.max(0.5, msg.pitchRatio));
            }
            if (typeof msg.bypass === 'boolean') {
                this.bypass = msg.bypass;
            }
        };
    }

    _baseDelay(ratio) {
        const shrink = ratio > 1.0 ? Math.ceil(GRAIN_LEN * (ratio - 1.0)) : 0;
        return SAFETY_HEADROOM + shrink;
    }

    _monoSumAt(offset) {
        const idx = (this.writeIdx - offset + RING + RING) & MASK;
        return this.bufL[idx] + this.bufR[idx];
    }

    _scoreCandidate(refDelay, candDelay) {
        let corr = 0.0;
        for (let i = 0; i < CORR_LEN; i += 2) {
            const a = this._monoSumAt(refDelay - i);
            const b = this._monoSumAt(candDelay - i);
            corr += a * b;
        }
        return corr;
    }

    _bestDelay(refDelay, nomDelay) {
        let bestDelta = 0;
        let bestScore = -Infinity;
        for (let d = -SEARCH_RADIUS; d <= SEARCH_RADIUS; d += COARSE_STEP) {
            const score = this._scoreCandidate(refDelay, nomDelay + d);
            if (score > bestScore) {
                bestScore = score;
                bestDelta = d;
            }
        }
        let fineDelta = bestDelta;
        const start = Math.max(-SEARCH_RADIUS, bestDelta - COARSE_STEP);
        const end = Math.min(SEARCH_RADIUS, bestDelta + COARSE_STEP);
        for (let d = start; d <= end; d += 1) {
            const score = this._scoreCandidate(refDelay, nomDelay + d);
            if (score > bestScore) {
                bestScore = score;
                fineDelta = d;
            }
        }
        return nomDelay + fineDelta;
    }

    _sampleRing(buf, delay) {
        const rawPos = this.writeIdx - delay;
        const base = Math.floor(rawPos);
        const frac = rawPos - base;
        const i0 = (base + RING + RING) & MASK;
        const i1 = (i0 + 1) & MASK;
        const s0 = buf[i0];
        return s0 + frac * (buf[i1] - s0);
    }

    process(inputs, outputs) {
        const input = inputs[0];
        const output = outputs[0];
        if (!output || output.length === 0) return true;

        const outL = output[0];
        const outR = output.length > 1 ? output[1] : null;
        if (!input || input.length === 0) {
            outL.fill(0);
            if (outR) outR.fill(0);
            return true;
        }

        const inL = input[0];
        const inR = input.length > 1 ? input[1] : inL;
        const frames = outL.length;
        const ratio = this.pitchRatio;
        const isBypass = this.bypass || Math.abs(ratio - 1.0) < 0.0005;

        if (isBypass) {
            for (let i = 0; i < frames; i++) {
                const l = inL[i];
                const r = inR[i];
                this.bufL[this.writeIdx] = l;
                this.bufR[this.writeIdx] = r;
                this.writeIdx = (this.writeIdx + 1) & MASK;
                outL[i] = l;
                if (outR) outR[i] = r;
            }
            const base = SAFETY_HEADROOM;
            this.delay1 = base;
            this.delay2 = base;
            return true;
        }

        const dDelay = 1.0 - ratio;
        const nomDelay = this._baseDelay(ratio);

        for (let i = 0; i < frames; i++) {
            this.bufL[this.writeIdx] = inL[i];
            this.bufR[this.writeIdx] = inR[i];
            this.writeIdx = (this.writeIdx + 1) & MASK;

            this.phase1 += INV_GRAIN;
            if (this.phase1 >= 1.0) {
                this.phase1 -= 1.0;
                this.delay1 = this._bestDelay(Math.round(this.delay2), nomDelay);
            }

            this.phase2 += INV_GRAIN;
            if (this.phase2 >= 1.0) {
                this.phase2 -= 1.0;
                this.delay2 = this._bestDelay(Math.round(this.delay1), nomDelay);
            }

            const w1 = 0.5 * (1.0 - Math.cos(TWO_PI * this.phase1));
            const w2 = 1.0 - w1;

            const l1 = this._sampleRing(this.bufL, this.delay1);
            const r1 = this._sampleRing(this.bufR, this.delay1);
            const l2 = this._sampleRing(this.bufL, this.delay2);
            const r2 = this._sampleRing(this.bufR, this.delay2);

            const lOut = w1 * l1 + w2 * l2;
            const rOut = w1 * r1 + w2 * r2;
            outL[i] = lOut;
            if (outR) outR[i] = rOut;

            this.delay1 += dDelay;
            this.delay2 += dDelay;

            if (this.delay1 < 32) this.delay1 = nomDelay;
            else if (this.delay1 > RING - 64) this.delay1 = nomDelay;
            if (this.delay2 < 32) this.delay2 = nomDelay;
            else if (this.delay2 > RING - 64) this.delay2 = nomDelay;
        }

        return true;
    }
}

registerProcessor('singcomfy-pitch', SingComfyPitchProcessor);

// The render clock keeps moving even when the page is too busy to receive PCM.
class SingComfyBackingCapture extends AudioWorkletProcessor {
    constructor() {
        super();
        this.left = new Float32Array(2048);
        this.right = new Float32Array(2048);
        this.used = 0;
    }

    process(inputs) {
        const [left, right = left] = inputs[0];
        if (!left) {
            this.used = 0;
            return true;
        }
        for (let i = 0; i < left.length; i++) {
            this.left[this.used] = left[i];
            this.right[this.used++] = right[i];
            if (this.used === this.left.length) {
                this.port.postMessage({
                    time: (currentFrame + i + 1 - this.used) / sampleRate,
                    left: this.left, right: this.right,
                });
                this.used = 0;
            }
        }
        return true;
    }
}
registerProcessor('singcomfy-backing', SingComfyBackingCapture);

/**
 * Real-time 2048-pt STFT stereo spectral center-suppression vocal remover.
 * Two-real-in-one-complex radix-2 FFT packing (L -> re, R -> im), 75% overlap-add
 * (hop = 512), periodic Hann analysis/synthesis windows, zero allocations in process().
 */
class SingComfyVocalProcessor extends AudioWorkletProcessor {
    constructor() {
        super();
        const N = 2048;
        const HALF = N >> 1;
        this.N = N;
        this.HALF = HALF;
        this.MASK = N - 1;
        this.HOP = 512;

        this.bitRev = new Int32Array(N);
        this.cosTable = new Float32Array(HALF);
        this.sinTable = new Float32Array(HALF);
        this.winA = new Float32Array(N);
        this.winS = new Float32Array(N);
        this.bandW = new Float32Array(HALF + 1);

        for (let i = 0; i < N; i++) {
            let rev = 0;
            let v = i;
            for (let b = 0; b < 11; b++) {
                rev = (rev << 1) | (v & 1);
                v >>>= 1;
            }
            this.bitRev[i] = rev;
        }
        for (let i = 0; i < HALF; i++) {
            const ang = -2 * Math.PI * i / N;
            this.cosTable[i] = Math.cos(ang);
            this.sinTable[i] = Math.sin(ang);
        }
        const synthScale = 2 / 3;
        for (let i = 0; i < N; i++) {
            const w = 0.5 * (1 - Math.cos(2 * Math.PI * i / N));
            this.winA[i] = w;
            this.winS[i] = w * synthScale;
        }

        const binHz = sampleRate / N;
        for (let k = 0; k <= HALF; k++) {
            const f = k * binHz;
            if (f < 150) this.bandW[k] = 0;
            else if (f < 240) this.bandW[k] = 0.5 * (1 - Math.cos(Math.PI * (f - 150) / 90));
            else if (f <= 5500) this.bandW[k] = 1;
            else if (f < 10500) this.bandW[k] = 0.25 + 0.75 * 0.5 * (1 + Math.cos(Math.PI * (f - 5500) / 5000));
            else this.bandW[k] = 0.25;
        }

        this.inL = new Float32Array(N);
        this.inR = new Float32Array(N);
        this.outL = new Float32Array(N);
        this.outR = new Float32Array(N);
        this.fftRe = new Float32Array(N);
        this.fftIm = new Float32Array(N);
        this.rawMask = new Float32Array(HALF + 1);
        this.smoothMask = new Float32Array(HALF + 1);
        this.slowPow = new Float32Array(HALF + 1);
        this.smoothG = new Float32Array(HALF + 1);
        this.smoothG.fill(1);

        this.writePos = 0;
        this.hopCount = 0;
        this.vocal = 0;
        this.bypass = true;

        this.port.onmessage = (event) => {
            const msg = event.data;
            if (!msg) return;
            if (typeof msg.vocal === 'number' && Number.isFinite(msg.vocal)) {
                this.vocal = Math.min(1, Math.max(0, msg.vocal));
            }
            if (typeof msg.bypass === 'boolean') {
                if (msg.bypass && !this.bypass) {
                    this.inL.fill(0);
                    this.inR.fill(0);
                    this.outL.fill(0);
                    this.outR.fill(0);
                    this.rawMask.fill(0);
                    this.smoothMask.fill(0);
                    this.slowPow.fill(0);
                    this.smoothG.fill(1);
                    this.writePos = 0;
                    this.hopCount = 0;
                }
                this.bypass = msg.bypass;
            }
        };
    }

    _fft(re, im, inverse) {
        const N = this.N;
        const bitRev = this.bitRev;
        for (let i = 0; i < N; i++) {
            const j = bitRev[i];
            if (j > i) {
                const tr = re[i]; re[i] = re[j]; re[j] = tr;
                const ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        const cosT = this.cosTable;
        const sinT = this.sinTable;
        for (let len = 2; len <= N; len <<= 1) {
            const halfLen = len >>> 1;
            const step = N / len;
            for (let i = 0; i < N; i += len) {
                let t = 0;
                for (let j = 0; j < halfLen; j++) {
                    const wr = cosT[t];
                    const wi = inverse ? -sinT[t] : sinT[t];
                    t += step;
                    const u = i + j;
                    const v = u + halfLen;
                    const vr = re[v] * wr - im[v] * wi;
                    const vi = re[v] * wi + im[v] * wr;
                    re[v] = re[u] - vr;
                    im[v] = im[u] - vi;
                    re[u] += vr;
                    im[u] += vi;
                }
            }
        }
        if (inverse) {
            const invN = 1 / N;
            for (let i = 0; i < N; i++) {
                re[i] *= invN;
                im[i] *= invN;
            }
        }
    }

    _processFrame() {
        const N = this.N;
        const HALF = this.HALF;
        const MASK = this.MASK;
        const wp = this.writePos;
        const re = this.fftRe;
        const im = this.fftIm;
        const inL = this.inL;
        const inR = this.inR;
        const winA = this.winA;
        const winS = this.winS;
        const bandW = this.bandW;
        const rawMaskBuf = this.rawMask;
        const smoothMaskBuf = this.smoothMask;
        const slowPow = this.slowPow;
        const smoothG = this.smoothG;
        const vocal = this.vocal;

        for (let i = 0; i < N; i++) {
            const idx = (wp + i) & MASK;
            const w = winA[i];
            re[i] = inL[idx] * w;
            im[i] = inR[idx] * w;
        }

        this._fft(re, im, false);

        rawMaskBuf[0] = 0;
        rawMaskBuf[HALF] = 0;
        for (let k = 1; k < HALF; k++) {
            const bw = bandW[k];
            if (bw <= 0) {
                rawMaskBuf[k] = 0;
                continue;
            }
            const nk = N - k;
            const aRe = re[k], aIm = im[k];
            const bRe = re[nk], bIm = im[nk];

            const lRe = 0.5 * (aRe + bRe);
            const lIm = 0.5 * (aIm - bIm);
            const rRe = 0.5 * (aIm + bIm);
            const rIm = 0.5 * (bRe - aRe);

            const mRe = 0.5 * (lRe + rRe);
            const mIm = 0.5 * (lIm + rIm);
            const sRe = 0.5 * (lRe - rRe);
            const sIm = 0.5 * (lIm - rIm);

            const mPow = mRe * mRe + mIm * mIm;
            const sPow = sRe * sRe + sIm * sIm;
            const totalPow = mPow + sPow + 1e-12;

            const prevEnv = slowPow[k];
            const envAlpha = totalPow > prevEnv ? 0.16 : 0.04;
            slowPow[k] = prevEnv + envAlpha * (totalPow - prevEnv);
            const crest = prevEnv > 1e-9 ? totalPow / prevEnv : 1;
            const transientKeep = crest > 3.2 ? Math.max(0.32, 1 - (crest - 3.2) * 0.18) : 1;

            const centerShare = mPow / totalPow;
            let ratio = (centerShare - 0.36) / 0.64;
            if (ratio < 0) ratio = 0;
            else if (ratio > 1) ratio = 1;
            rawMaskBuf[k] = Math.pow(ratio, 0.85) * transientKeep;
        }

        for (let k = 1; k < HALF; k++) {
            smoothMaskBuf[k] = 0.22 * rawMaskBuf[k - 1] + 0.56 * rawMaskBuf[k] + 0.22 * rawMaskBuf[k + 1];
        }

        const gainFloor = 0.025 * (1 - 0.5 * vocal);
        for (let k = 1; k < HALF; k++) {
            const bw = bandW[k];
            if (bw <= 0) continue;
            const nk = N - k;
            const aRe = re[k], aIm = im[k];
            const bRe = re[nk], bIm = im[nk];

            const lRe = 0.5 * (aRe + bRe);
            const lIm = 0.5 * (aIm - bIm);
            const rRe = 0.5 * (aIm + bIm);
            const rIm = 0.5 * (bRe - aRe);

            const mRe = 0.5 * (lRe + rRe);
            const mIm = 0.5 * (lIm + rIm);
            const sRe = 0.5 * (lRe - rRe);
            const sIm = 0.5 * (lIm - rIm);

            const cut = vocal * bw * smoothMaskBuf[k];
            let target = 1 - cut * (1 + 0.28 * vocal);
            if (target < gainFloor) target = gainFloor;
            else if (target > 1) target = 1;

            const prevG = smoothG[k];
            const alpha = target < prevG ? 0.62 : 0.28;
            const g = prevG + alpha * (target - prevG);
            smoothG[k] = g;

            const sg = 1 + 0.34 * vocal * bw;
            const nmRe = mRe * g, nmIm = mIm * g;
            const nsRe = sRe * sg, nsIm = sIm * sg;
            const nlRe = nmRe + nsRe, nlIm = nmIm + nsIm;
            const nrRe = nmRe - nsRe, nrIm = nmIm - nsIm;

            re[k] = nlRe - nrIm;
            im[k] = nlIm + nrRe;
            re[nk] = nlRe + nrIm;
            im[nk] = nrRe - nlIm;
        }

        this._fft(re, im, true);

        const outL = this.outL;
        const outR = this.outR;
        for (let i = 0; i < N; i++) {
            const idx = (wp + i) & MASK;
            const w = winS[i];
            outL[idx] += re[i] * w;
            outR[idx] += im[i] * w;
        }
    }

    process(inputs, outputs) {
        const input = inputs[0];
        const output = outputs[0];
        if (!output || output.length === 0) return true;
        const outL = output[0];
        const outR = output.length > 1 ? output[1] : null;
        if (!input || input.length === 0) {
            outL.fill(0);
            if (outR) outR.fill(0);
            return true;
        }
        const inL = input[0];
        const inR = input.length > 1 ? input[1] : inL;
        const frames = outL.length;

        if (this.bypass || this.vocal <= 0.001) {
            for (let i = 0; i < frames; i++) {
                outL[i] = inL[i];
                if (outR) outR[i] = inR[i];
            }
            return true;
        }

        const MASK = this.MASK;
        const HOP = this.HOP;
        const ringInL = this.inL;
        const ringInR = this.inR;
        const ringOutL = this.outL;
        const ringOutR = this.outR;
        let wp = this.writePos;
        let hc = this.hopCount;

        for (let i = 0; i < frames; i++) {
            ringInL[wp] = inL[i];
            ringInR[wp] = inR[i];
            outL[i] = ringOutL[wp];
            if (outR) outR[i] = ringOutR[wp];
            ringOutL[wp] = 0;
            ringOutR[wp] = 0;
            wp = (wp + 1) & MASK;
            hc++;
            if (hc >= HOP) {
                hc = 0;
                this.writePos = wp;
                this._processFrame();
            }
        }
        this.writePos = wp;
        this.hopCount = hc;
        return true;
    }
}
registerProcessor('singcomfy-vocal', SingComfyVocalProcessor);
