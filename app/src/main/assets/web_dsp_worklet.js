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
