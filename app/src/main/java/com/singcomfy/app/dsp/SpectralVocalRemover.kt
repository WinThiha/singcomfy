package com.singcomfy.app.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-time 2048-pt STFT stereo spectral center-suppression vocal remover.
 *
 * Uses two-real-in-one-complex radix-2 FFT packing (L in real, R in imag) with
 * 75% overlap-add (hop = 512) and periodic Hann analysis/synthesis windows for
 * unity dry reconstruction. Preserves sub-bass (< 140 Hz) with zero phase dip
 * and preserves panned/decorrelated stereo instruments and cymbal air.
 *
 * Operates with zero allocations in [processFrame] and zero-latency bypass when
 * vocalRemoval <= 0.001.
 */
class SpectralVocalRemover {
    private var sampleRate = 48000

    // Precomputed FFT & window tables
    private val bitRev = IntArray(N)
    private val cosTable = DoubleArray(N / 2)
    private val sinTable = DoubleArray(N / 2)
    private val winAnalysis = DoubleArray(N)
    private val winSynthesis = DoubleArray(N)
    private val bandWeight = DoubleArray(HALF + 1)

    // Streaming ring buffers
    private val inL = DoubleArray(N)
    private val inR = DoubleArray(N)
    private val outL = DoubleArray(N)
    private val outR = DoubleArray(N)
    private var writePos = 0
    private var hopCount = 0

    // FFT scratch & per-bin temporal gain smoother
    private val fftRe = DoubleArray(N)
    private val fftIm = DoubleArray(N)
    private val smoothGain = DoubleArray(HALF + 1) { 1.0 }

    // Click-free bypass crossfade
    private var activeBlend = 0.0
    private var blendStep = 1.0 / 720.0 // ~15 ms at 48 kHz

    init {
        val logN = 11 // 2^11 = 2048
        for (i in 0 until N) {
            var rev = 0
            var v = i
            for (b in 0 until logN) {
                rev = (rev shl 1) or (v and 1)
                v = v ushr 1
            }
            bitRev[i] = rev
        }
        for (i in 0 until N / 2) {
            val angle = -2.0 * PI * i / N
            cosTable[i] = cos(angle)
            sinTable[i] = sin(angle)
        }
        // Periodic Hann window; sum(w^2) over 75% overlap (hop = N/4) is 1.5
        val synthScale = 2.0 / 3.0
        for (i in 0 until N) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * i / N))
            winAnalysis[i] = w
            winSynthesis[i] = w * synthScale
        }
        rebuildBandWeights(48000)
    }

    fun configure(sampleRate: Int) {
        val sr = sampleRate.coerceAtLeast(8000)
        if (sr == this.sampleRate) return
        this.sampleRate = sr
        blendStep = 1.0 / (0.015 * sr).coerceAtLeast(64.0)
        rebuildBandWeights(sr)
        reset()
    }

    fun reset() {
        inL.fill(0.0)
        inR.fill(0.0)
        outL.fill(0.0)
        outR.fill(0.0)
        smoothGain.fill(1.0)
        writePos = 0
        hopCount = 0
        activeBlend = 0.0
    }

    private fun rebuildBandWeights(sr: Int) {
        val binHz = sr.toDouble() / N
        for (k in 0..HALF) {
            val f = k * binHz
            bandWeight[k] = when {
                f < LOW_START_HZ -> 0.0
                f < LOW_END_HZ -> {
                    val t = (f - LOW_START_HZ) / (LOW_END_HZ - LOW_START_HZ)
                    0.5 * (1.0 - cos(PI * t))
                }
                f <= HIGH_START_HZ -> 1.0
                f < HIGH_END_HZ -> {
                    val t = (f - HIGH_START_HZ) / (HIGH_END_HZ - HIGH_START_HZ)
                    HIGH_FLOOR + (1.0 - HIGH_FLOOR) * 0.5 * (1.0 + cos(PI * t))
                }
                else -> HIGH_FLOOR
            }
        }
    }

    /**
     * Process a single stereo sample pair. Writes processed (L, R) into [outPair] (length >= 2).
     * Zero-latency pass-through when vocalRemoval <= 0.001 and crossfade has settled.
     */
    fun processSample(l: Double, r: Double, vocal: Double, outPair: DoubleArray) {
        val engaged = vocal > 0.001
        if (!engaged && activeBlend <= 0.0) {
            outPair[0] = l
            outPair[1] = r
            return
        }

        // Write input into circular buffer & read wet output from OLA ring
        inL[writePos] = l
        inR[writePos] = r
        val wetL = outL[writePos]
        val wetR = outR[writePos]
        outL[writePos] = 0.0
        outR[writePos] = 0.0

        writePos = (writePos + 1) and MASK
        hopCount++
        if (hopCount >= HOP) {
            hopCount = 0
            processFrame(vocal)
        }

        if (engaged) {
            activeBlend = (activeBlend + blendStep).coerceAtMost(1.0)
        } else {
            activeBlend = (activeBlend - blendStep).coerceAtLeast(0.0)
            if (activeBlend <= 0.0) {
                reset()
                outPair[0] = l
                outPair[1] = r
                return
            }
        }

        val dry = 1.0 - activeBlend
        outPair[0] = dry * l + activeBlend * wetL
        outPair[1] = dry * r + activeBlend * wetR
    }

    private fun processFrame(vocal: Double) {
        // 1. Window oldest N samples and pack L -> re, R -> im
        for (i in 0 until N) {
            val idx = (writePos + i) and MASK
            val w = winAnalysis[i]
            fftRe[i] = inL[idx] * w
            fftIm[i] = inR[idx] * w
        }

        // 2. Forward complex FFT
        fft(fftRe, fftIm, inverse = false)

        // 3. Spectral center suppression for bins 0..N/2
        // DC (k = 0) and Nyquist (k = HALF) have imaginary parts = 0
        // DC is below LOW_START_HZ (bandWeight[0] = 0), so leave k = 0 untouched.
        for (k in 1 until HALF) {
            val bw = bandWeight[k]
            if (bw <= 0.0) continue

            val nk = N - k
            val aRe = fftRe[k]
            val aIm = fftIm[k]
            val bRe = fftRe[nk]
            val bIm = fftIm[nk]

            // Unpack L[k] and R[k] from two-real-in-one-complex spectrum
            val lRe = 0.5 * (aRe + bRe)
            val lIm = 0.5 * (aIm - bIm)
            val rRe = 0.5 * (aIm + bIm)
            val rIm = 0.5 * (bRe - aRe)

            // Mid & Side spectra
            val mRe = 0.5 * (lRe + rRe)
            val mIm = 0.5 * (lIm + rIm)
            val sRe = 0.5 * (lRe - rRe)
            val sIm = 0.5 * (lIm - rIm)

            val mPow = mRe * mRe + mIm * mIm
            val sPow = sRe * sRe + sIm * sIm
            val denom = mPow + sPow + 1e-12
            val rawMask = ((mPow - sPow) / denom).coerceIn(0.0, 1.0)
            // Soft selectivity curve: strong cut on dead-center vocals, preserves off-center instruments
            val centerMask = rawMask * sqrt(rawMask)

            val targetGain = (1.0 - vocal * bw * centerMask).coerceIn(0.0, 1.0)
            val g = SMOOTH_PREV * smoothGain[k] + SMOOTH_CURR * targetGain
            smoothGain[k] = g

            val sideBoost = 1.0 + 0.25 * vocal * bw
            val nmRe = mRe * g
            val nmIm = mIm * g
            val nsRe = sRe * sideBoost
            val nsIm = sIm * sideBoost

            val nlRe = nmRe + nsRe
            val nlIm = nmIm + nsIm
            val nrRe = nmRe - nsRe
            val nrIm = nmIm - nsIm

            // Re-pack X'[k] = L'[k] + j*R'[k], X'[N-k] = conj(L'[k]) + j*conj(R'[k])
            fftRe[k] = nlRe - nrIm
            fftIm[k] = nlIm + nrRe
            fftRe[nk] = nlRe + nrIm
            fftIm[nk] = nrRe - nlIm
        }

        // 4. Inverse complex FFT
        fft(fftRe, fftIm, inverse = true)

        // 5. Overlap-add with synthesis window into output ring
        for (i in 0 until N) {
            val idx = (writePos + i) and MASK
            val w = winSynthesis[i]
            outL[idx] += fftRe[i] * w
            outR[idx] += fftIm[i] * w
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until N) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= N) {
            val halfLen = len ushr 1
            val tableStep = N / len
            var i = 0
            while (i < N) {
                var t = 0
                for (j in 0 until halfLen) {
                    val wr = cosTable[t]
                    val wi = if (inverse) -sinTable[t] else sinTable[t]
                    t += tableStep
                    val uIdx = i + j
                    val vIdx = uIdx + halfLen
                    val vr = re[vIdx] * wr - im[vIdx] * wi
                    val vi = re[vIdx] * wi + im[vIdx] * wr
                    re[vIdx] = re[uIdx] - vr
                    im[vIdx] = im[uIdx] - vi
                    re[uIdx] += vr
                    im[uIdx] += vi
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1.0 / N
            for (i in 0 until N) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }

    companion object {
        private const val N = 2048
        private const val HALF = N / 2
        private const val MASK = N - 1
        private const val HOP = 512

        private const val LOW_START_HZ = 140.0
        private const val LOW_END_HZ = 240.0
        private const val HIGH_START_HZ = 4500.0
        private const val HIGH_END_HZ = 9000.0
        private const val HIGH_FLOOR = 0.15

        private const val SMOOTH_PREV = 0.55
        private const val SMOOTH_CURR = 0.45
    }
}
