package com.singcomfy.app.recorder

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Native Kotlin Studio Vocal Mix DSP Engine for Android Recorder Mode.
 * Full parity with Desktop v0.8.0 mixEngine.ts:
 * - Vocal: Input Trim -> Smart Gate -> Vocal Rider -> 24dB/oct HPF -> 50/60Hz Hum + 2nd Harmonic
 *   -> Mud Cut -> Dynamic De-Esser -> Warmth -> Presence -> Air Shelf -> Parallel Tube Saturation
 *   -> Dual-Stage Compression (Fast Peak + Opto Leveler) -> Vocal Fader
 * - Vocal Sends: Modulated Stereo Doubler, 4-Space Auto-Ducked Reverb, 4-Timing Auto-Ducked Ping-Pong Delay
 * - Backing: Music Fader -> Music Bass -> Backing Duck -> Mid-Side 2.5kHz Center Vocal Pocket
 * - Master: Bus Glue Compressor -> Output Trim -> Master Limiter -> Smooth Soft-Clipper
 */
object AudioStemMixer {
    const val OUT_SAMPLE_RATE = 48000

    private class Biquad {
        var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
        private var z1 = 0f; private var z2 = 0f

        fun reset() { z1 = 0f; z2 = 0f }

        fun setBypass() {
            b0 = 1f; b1 = 0f; b2 = 0f; a1 = 0f; a2 = 0f
        }

        fun setHighPass(sr: Int, freq: Float, q: Float = 0.7071f) {
            if (freq <= 1f) { setBypass(); return }
            val w0 = (2.0 * PI * freq.coerceIn(5f, sr * 0.45f) / sr).toFloat()
            val cw = cos(w0)
            val alpha = sin(w0) / (2f * q)
            val a0 = 1f + alpha
            b0 = ((1f + cw) * 0.5f) / a0
            b1 = (-(1f + cw)) / a0
            b2 = ((1f + cw) * 0.5f) / a0
            a1 = (-2f * cw) / a0
            a2 = (1f - alpha) / a0
        }

        fun setLowPass(sr: Int, freq: Float, q: Float = 0.7071f) {
            if (freq >= sr * 0.48f) { setBypass(); return }
            val w0 = (2.0 * PI * freq.coerceIn(20f, sr * 0.45f) / sr).toFloat()
            val cw = cos(w0)
            val alpha = sin(w0) / (2f * q)
            val a0 = 1f + alpha
            b0 = ((1f - cw) * 0.5f) / a0
            b1 = (1f - cw) / a0
            b2 = ((1f - cw) * 0.5f) / a0
            a1 = (-2f * cw) / a0
            a2 = (1f - alpha) / a0
        }

        fun setPeaking(sr: Int, freq: Float, gainDb: Float, q: Float = 1.0f) {
            if (abs(gainDb) < 0.01f) { setBypass(); return }
            val a = 10.0.pow(gainDb / 40.0).toFloat()
            val w0 = (2.0 * PI * freq.coerceIn(5f, sr * 0.45f) / sr).toFloat()
            val cw = cos(w0)
            val alpha = sin(w0) / (2f * q)
            val a0 = 1f + alpha / a
            b0 = (1f + alpha * a) / a0
            b1 = (-2f * cw) / a0
            b2 = (1f - alpha * a) / a0
            a1 = (-2f * cw) / a0
            a2 = (1f - alpha / a) / a0
        }

        fun setLowShelf(sr: Int, freq: Float, gainDb: Float, q: Float = 0.7071f) {
            if (abs(gainDb) < 0.01f) { setBypass(); return }
            val a = 10.0.pow(gainDb / 40.0).toFloat()
            val w0 = (2.0 * PI * freq.coerceIn(5f, sr * 0.45f) / sr).toFloat()
            val cw = cos(w0)
            val alpha = sin(w0) / (2f * q)
            val twoSqrtAAlpha = 2f * sqrt(a) * alpha
            val a0 = (a + 1f) + (a - 1f) * cw + twoSqrtAAlpha
            b0 = (a * ((a + 1f) - (a - 1f) * cw + twoSqrtAAlpha)) / a0
            b1 = (2f * a * ((a - 1f) - (a + 1f) * cw)) / a0
            b2 = (a * ((a + 1f) - (a - 1f) * cw - twoSqrtAAlpha)) / a0
            a1 = (-2f * ((a - 1f) + (a + 1f) * cw)) / a0
            a2 = ((a + 1f) + (a - 1f) * cw - twoSqrtAAlpha) / a0
        }

        fun setHighShelf(sr: Int, freq: Float, gainDb: Float, q: Float = 0.7071f) {
            if (abs(gainDb) < 0.01f) { setBypass(); return }
            val a = 10.0.pow(gainDb / 40.0).toFloat()
            val w0 = (2.0 * PI * freq.coerceIn(5f, sr * 0.45f) / sr).toFloat()
            val cw = cos(w0)
            val alpha = sin(w0) / (2f * q)
            val twoSqrtAAlpha = 2f * sqrt(a) * alpha
            val a0 = (a + 1f) - (a - 1f) * cw + twoSqrtAAlpha
            b0 = (a * ((a + 1f) + (a - 1f) * cw + twoSqrtAAlpha)) / a0
            b1 = (-2f * a * ((a - 1f) + (a + 1f) * cw)) / a0
            b2 = (a * ((a + 1f) + (a - 1f) * cw - twoSqrtAAlpha)) / a0
            a1 = (2f * ((a - 1f) - (a + 1f) * cw)) / a0
            a2 = ((a + 1f) - (a - 1f) * cw - twoSqrtAAlpha) / a0
        }

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    /**
     * 4-space sculpted stereo studio reverb (Room / Plate / Hall / Arena):
     * pre-delay -> 4 stereo damped combs + 2 allpasses -> M/S width -> 320 Hz HPF & space LPF.
     */
    private class StereoReverb(private val sr: Int) {
        private val scale = sr / 44100f
        private val baseL = intArrayOf(1116, 1188, 1277, 1356)
        private val baseR = intArrayOf(1139, 1211, 1300, 1379)
        private val maxCombL = baseL.map { FloatArray((it * scale * 1.45f).toInt().coerceAtLeast(64)) }
        private val maxCombR = baseR.map { FloatArray((it * scale * 1.45f).toInt().coerceAtLeast(64)) }
        private val combLenL = IntArray(4) { (baseL[it] * scale).toInt().coerceAtLeast(32) }
        private val combLenR = IntArray(4) { (baseR[it] * scale).toInt().coerceAtLeast(32) }
        private val combIdxL = IntArray(4)
        private val combIdxR = IntArray(4)
        private val combLpL = FloatArray(4)
        private val combLpR = FloatArray(4)

        private val apL = intArrayOf(556, 441).map { FloatArray((it * scale).toInt().coerceAtLeast(16)) }
        private val apR = intArrayOf(579, 464).map { FloatArray((it * scale).toInt().coerceAtLeast(16)) }
        private val apIdxL = IntArray(2)
        private val apIdxR = IntArray(2)

        private val preBuf = FloatArray((sr * 0.08f).toInt().coerceAtLeast(64))
        private var preIdx = 0
        private var preDelaySamples = (sr * 0.024f).toInt()

        private val hpL = Biquad()
        private val hpR = Biquad()
        private val lpL = Biquad()
        private val lpR = Biquad()

        private var activeSpace: ReverbSpace? = null
        private var fb = 0.80f
        private var damp = 0.28f
        private var width = 0.96f

        init {
            configure(ReverbSpace.Plate)
        }

        fun configure(space: ReverbSpace) {
            if (activeSpace == space) return
            activeSpace = space
            fb = space.feedback
            damp = space.damp
            width = space.width
            preDelaySamples = (sr * space.preDelaySec).toInt().coerceIn(1, preBuf.size - 1)
            for (i in 0 until 4) {
                combLenL[i] = (baseL[i] * scale * space.combScale).toInt().coerceIn(32, maxCombL[i].size)
                combLenR[i] = (baseR[i] * scale * space.combScale).toInt().coerceIn(32, maxCombR[i].size)
                if (combIdxL[i] >= combLenL[i]) combIdxL[i] = 0
                if (combIdxR[i] >= combLenR[i]) combIdxR[i] = 0
            }
            hpL.setHighPass(sr, space.hpfHz)
            hpR.setHighPass(sr, space.hpfHz)
            lpL.setLowPass(sr, space.lpfHz)
            lpR.setLowPass(sr, space.lpfHz)
        }

        fun reset() {
            maxCombL.forEach { it.fill(0f) }; maxCombR.forEach { it.fill(0f) }
            combIdxL.fill(0); combIdxR.fill(0)
            combLpL.fill(0f); combLpR.fill(0f)
            apL.forEach { it.fill(0f) }; apR.forEach { it.fill(0f) }
            apIdxL.fill(0); apIdxR.fill(0)
            preBuf.fill(0f); preIdx = 0
            hpL.reset(); hpR.reset(); lpL.reset(); lpR.reset()
        }

        fun process(input: Float, outLR: FloatArray) {
            val readPre = (preIdx - preDelaySamples + preBuf.size) % preBuf.size
            val x = preBuf[readPre]
            preBuf[preIdx] = input
            preIdx = (preIdx + 1) % preBuf.size

            var sumL = 0f
            var sumR = 0f
            for (i in 0 until 4) {
                val bufL = maxCombL[i]
                val idxL = combIdxL[i]
                val oL = bufL[idxL]
                combLpL[i] = oL * (1f - damp) + combLpL[i] * damp
                bufL[idxL] = x + combLpL[i] * fb
                combIdxL[i] = (idxL + 1) % combLenL[i]
                sumL += oL

                val bufR = maxCombR[i]
                val idxR = combIdxR[i]
                val oR = bufR[idxR]
                combLpR[i] = oR * (1f - damp) + combLpR[i] * damp
                bufR[idxR] = x + combLpR[i] * fb
                combIdxR[i] = (idxR + 1) % combLenR[i]
                sumR += oR
            }
            var yL = sumL * 0.24f
            var yR = sumR * 0.24f
            for (i in 0 until 2) {
                val bL = apL[i]
                val idxL = apIdxL[i]
                val dL = bL[idxL]
                bL[idxL] = yL + dL * 0.5f
                yL = dL - yL * 0.5f
                apIdxL[i] = (idxL + 1) % bL.size

                val bR = apR[i]
                val idxR = apIdxR[i]
                val dR = bR[idxR]
                bR[idxR] = yR + dR * 0.5f
                yR = dR - yR * 0.5f
                apIdxR[i] = (idxR + 1) % bR.size
            }
            yL = lpL.process(hpL.process(yL))
            yR = lpR.process(hpR.process(yR))
            val mid = 0.5f * (yL + yR)
            val side = 0.5f * (yL - yR) * width
            outLR[0] = mid + side
            outLR[1] = mid - side
        }
    }

    /** Filtered stereo ping-pong delay (Slap / 1/8 / 1/4 / Ballad) with feedback damping. */
    private class StereoPingPongDelay(private val sr: Int) {
        private val maxSamples = (sr * 0.6f).toInt().coerceAtLeast(1024)
        private val bufL = FloatArray(maxSamples)
        private val bufR = FloatArray(maxSamples)
        private var writeL = 0
        private var writeR = 0
        private val inHp = Biquad().apply { setHighPass(sr, 480f) }
        private val inLp = Biquad().apply { setLowPass(sr, 3200f) }
        private val fbLp = Biquad().apply { setLowPass(sr, 2800f) }

        fun reset() {
            bufL.fill(0f); bufR.fill(0f)
            writeL = 0; writeR = 0
            inHp.reset(); inLp.reset(); fbLp.reset()
        }

        fun process(input: Float, style: DelayStyle, outLR: FloatArray) {
            val filtered = inLp.process(inHp.process(input))
            val tapL = (sr * style.timeSec).toInt().coerceIn(1, maxSamples - 1)
            val tapR = (sr * style.timeSec * 0.94f).toInt().coerceIn(1, maxSamples - 1)
            val readL = (writeL - tapL + maxSamples) % maxSamples
            val readR = (writeR - tapR + maxSamples) % maxSamples

            val dL = bufL[readL]
            val dR = bufR[readR]
            val fb = fbLp.process(dR) * style.feedback

            bufL[writeL] = filtered + fb
            bufR[writeR] = dL
            writeL = (writeL + 1) % maxSamples
            writeR = (writeR + 1) % maxSamples

            // Pan L = -0.68, R = +0.68
            outLR[0] = dL * 0.84f + dR * 0.16f
            outLR[1] = dL * 0.16f + dR * 0.84f
        }
    }

    /** Subtle LFO-modulated stereo vocal doubler / width bus (340..6500 Hz). */
    private class StereoDoubler(private val sr: Int) {
        private val size = (sr * 0.05f).toInt().coerceAtLeast(256)
        private val buf = FloatArray(size)
        private var writeIdx = 0
        private val hp = Biquad().apply { setHighPass(sr, 340f) }
        private val lp = Biquad().apply { setLowPass(sr, 6500f) }
        private var phaseL = 0.0
        private var phaseR = 1.7
        private val incL = 2.0 * PI * 0.55 / sr
        private val incR = 2.0 * PI * 0.73 / sr

        fun reset() {
            buf.fill(0f); writeIdx = 0
            hp.reset(); lp.reset()
            phaseL = 0.0; phaseR = 1.7
        }

        private fun readInterp(delaySamples: Float): Float {
            var pos = writeIdx - delaySamples
            while (pos < 0f) pos += size
            val i0 = pos.toInt() % size
            val i1 = (i0 + 1) % size
            val frac = pos - floor(pos)
            return buf[i0] + (buf[i1] - buf[i0]) * frac
        }

        fun process(input: Float, outLR: FloatArray) {
            val x = lp.process(hp.process(input))
            buf[writeIdx] = x
            val dL = (0.015f + 0.0012f * sin(phaseL).toFloat()) * sr
            val dR = (0.024f + 0.0014f * sin(phaseR).toFloat()) * sr
            val sL = readInterp(dL)
            val sR = readInterp(dR)
            writeIdx = (writeIdx + 1) % size
            phaseL += incL; if (phaseL > 2.0 * PI) phaseL -= 2.0 * PI
            phaseR += incR; if (phaseR > 2.0 * PI) phaseR -= 2.0 * PI
            // Wide stereo ±0.78
            outLR[0] = sL * 0.89f + sR * 0.11f
            outLR[1] = sL * 0.11f + sR * 0.89f
        }
    }

    /** Soft-knee dynamics compressor / limiter shared by vocal chain and master bus. */
    private class DynamicsComp(
        sr: Int,
        attackSec: Float,
        releaseSec: Float,
        private val kneeDb: Float,
    ) {
        private val attackCoeff = exp(-1.0 / (sr * attackSec)).toFloat()
        private val releaseCoeff = exp(-1.0 / (sr * releaseSec)).toFloat()
        private var env = 0f

        fun reset() { env = 0f }

        fun gainFor(level: Float, thresholdDb: Float, ratio: Float): Float {
            if (ratio <= 1.01f) return 1f
            env = if (level > env) {
                attackCoeff * env + (1f - attackCoeff) * level
            } else {
                releaseCoeff * env + (1f - releaseCoeff) * level
            }
            val halfKnee = kneeDb * 0.5f
            // Fast path: skip log10/exp when the envelope sits strictly below the knee start.
            if (env <= 1e-6f) return 1f
            val envDb = 20f * log10(env)
            val over = envDb - thresholdDb
            if (over <= -halfKnee) return 1f
            val slope = 1f - 1f / ratio
            val gainReductionDb = if (over >= halfKnee) {
                over * slope
            } else {
                val t = (over + halfKnee) / max(0.01f, kneeDb)
                t * t * halfKnee * slope
            }
            return if (gainReductionDb <= 0f) 1f else exp(-gainReductionDb * 0.115129255f)
        }
    }

    private val TUBE_NORM = tanh(2.35).toFloat()

    private fun tubeShape(x: Float): Float {
        val c = x.coerceIn(-1.5f, 1.5f)
        return tanh(2.35 * (c + 0.09 * c * c)).toFloat() / TUBE_NORM
    }

    private fun softClip(x: Float): Float {
        val knee = 0.82f
        val ceiling = 0.94f
        val ax = abs(x)
        if (ax <= knee) return x
        val span = ceiling - knee
        return sign(x) * (knee + span * tanh(((ax - knee) / span).toDouble()).toFloat())
    }

    /**
     * Full Studio Vocal Mix Engine shared identically by live preview, offline export, and live headphone monitoring.
     */
    class StudioMixProcessor(private val sr: Int = OUT_SAMPLE_RATE) {
        // Vocal EQ & Cleanup
        private val hp1 = Biquad()
        private val hp2 = Biquad()
        private val hum1 = Biquad()
        private val hum2 = Biquad()
        private val mudCut = Biquad()
        private val deessFilter = Biquad()
        private val warmth = Biquad()
        private val clarity = Biquad()
        private val air = Biquad()

        // Parallel Analog Tube Saturation filters
        private val satHp = Biquad().apply { setHighPass(sr, 120f) }
        private val satLp = Biquad().apply { setLowPass(sr, 8500f) }

        // Dual-stage vocal compression (1176 peak catcher + LA-2A opto leveler)
        private val compFast = DynamicsComp(sr, 0.003f, 0.065f, 6f)
        private val compOpto = DynamicsComp(sr, 0.018f, 0.190f, 14f)

        // Vocal stereo sends
        private val doubler = StereoDoubler(sr)
        private val reverb = StereoReverb(sr)
        private val delay = StereoPingPongDelay(sr)
        private val dblOut = FloatArray(2)
        private val revOut = FloatArray(2)
        private val delOut = FloatArray(2)

        // Backing bus + Mid-Side Center Vocal Pocket
        private val musicBassL = Biquad()
        private val musicBassR = Biquad()
        private val midPocket = Biquad()

        // Master bus
        private val masterGlue = DynamicsComp(sr, 0.015f, 0.140f, 12f)
        private val masterLimiter = DynamicsComp(sr, 0.001f, 0.085f, 2f)

        // Cached coefficients to avoid redundant trig math per sample
        private var lastHp = -1f
        private var lastHum = -1f
        private var lastMud = Float.NaN
        private var lastDeessDb = Float.NaN
        private var lastWarmth = Float.NaN
        private var lastClarity = Float.NaN
        private var lastAir = Float.NaN
        private var lastBass = Float.NaN
        private var lastPocketDb = Float.NaN

        fun reset() {
            hp1.reset(); hp2.reset(); hum1.reset(); hum2.reset()
            mudCut.reset(); deessFilter.reset(); warmth.reset(); clarity.reset(); air.reset()
            satHp.reset(); satLp.reset()
            compFast.reset(); compOpto.reset()
            doubler.reset(); reverb.reset(); delay.reset()
            musicBassL.reset(); musicBassR.reset(); midPocket.reset()
            masterGlue.reset(); masterLimiter.reset()
        }

        private fun updateStaticFilters(s: MixSettings) {
            if (abs(s.highpass - lastHp) > 0.5f) {
                lastHp = s.highpass
                hp1.setHighPass(sr, s.highpass)
                hp2.setHighPass(sr, s.highpass)
            }
            if (abs(s.hum - lastHum) > 0.5f) {
                lastHum = s.hum
                if (s.hum > 1f) {
                    hum1.setPeaking(sr, s.hum, -24f, 14f)
                    hum2.setPeaking(sr, s.hum * 2f, -14f, 14f)
                } else {
                    hum1.setBypass()
                    hum2.setBypass()
                }
            }
            if (abs(s.mudCut - lastMud) > 0.1f || lastMud.isNaN()) {
                lastMud = s.mudCut
                mudCut.setPeaking(sr, 290f, -s.mudCut * 0.07f, 1.1f)
            }
            if (abs(s.warmth - lastWarmth) > 0.1f || lastWarmth.isNaN()) {
                lastWarmth = s.warmth
                warmth.setPeaking(sr, 155f, s.warmth * 0.045f, 0.85f)
            }
            if (abs(s.clarity - lastClarity) > 0.1f || lastClarity.isNaN()) {
                lastClarity = s.clarity
                clarity.setPeaking(sr, 3200f, s.clarity * 0.05f, 1.0f)
            }
            if (abs(s.air - lastAir) > 0.1f || lastAir.isNaN()) {
                lastAir = s.air
                air.setHighShelf(sr, 10500f, s.air * 0.055f, 0.7071f)
            }
            if (abs(s.bass - lastBass) > 0.1f || lastBass.isNaN()) {
                lastBass = s.bass
                musicBassL.setLowShelf(sr, 110f, s.bass * 0.055f)
                musicBassR.setLowShelf(sr, 110f, s.bass * 0.055f)
            }
            reverb.configure(s.reverbSpace)
        }

        private fun interpolateCurve(points: FloatArray, vocalTimeSec: Float, stepSec: Float): Float {
            if (points.isEmpty()) return 0f
            val pos = vocalTimeSec / stepSec - 0.5f
            val idx = floor(pos).toInt()
            val frac = pos - idx
            val p0 = points[idx.coerceIn(0, points.lastIndex)]
            val p1 = points[(idx + 1).coerceIn(0, points.lastIndex)]
            return p0 + (p1 - p0) * frac
        }

        private fun processVocalToneAndDynamics(input: Float, deessCutDb: Float, s: MixSettings): Float {
            if (abs(deessCutDb - lastDeessDb) > 0.25f || lastDeessDb.isNaN()) {
                lastDeessDb = deessCutDb
                deessFilter.setPeaking(sr, 6500f, deessCutDb, 2.6f)
            }
            var v = hp2.process(hp1.process(input))
            v = hum2.process(hum1.process(v))
            v = mudCut.process(v)
            v = deessFilter.process(v)
            v = air.process(clarity.process(warmth.process(v)))

            // Parallel analog tube saturation (unity-gain compensated)
            if (s.saturation > 0.1f) {
                val satAmt = s.saturation / 100f
                val satDrive = 0.9f + satAmt * 0.9f
                val satWet = satLp.process(satHp.process(tubeShape(v * satDrive)))
                val wetGain = (satAmt * 0.35f) / (2.39f * satDrive)
                val dryGain = 1f - satAmt * 0.32f
                v = v * dryGain + satWet * wetGain
            }

            // Dual-stage compression (fast peak + opto leveler + calibrated makeup)
            val comp = s.compression
            if (comp > 0.1f) {
                v *= compFast.gainFor(abs(v), -13f - comp * 0.14f, 1f + comp * 0.035f)
                v *= compOpto.gainFor(abs(v), -17f - comp * 0.16f, 1f + comp * 0.025f)
                v *= 10f.pow((comp * 0.052f) / 20f)
            }
            return v * s.vocalVolume
        }

        /** Processes a single vocal sample for live headphone monitoring (no backing, no curves). */
        fun processVocalOnly(x: Float, s: MixSettings, outLR: FloatArray) {
            updateStaticFilters(s)
            val v = processVocalToneAndDynamics(x, 0f, s)
            var vL = v
            var vR = v

            if (s.doubler > 0.1f) {
                doubler.process(v, dblOut)
                val g = (s.doubler / 100f) * 0.24f
                vL += dblOut[0] * g
                vR += dblOut[1] * g
            }
            if (s.reverb > 0.1f) {
                reverb.process(v, revOut)
                val rn = s.reverb / 100f
                val wet = (rn * rn * 0.48f + rn * 0.32f)
                vL += revOut[0] * wet
                vR += revOut[1] * wet
            }
            if (s.delay > 0.1f) {
                delay.process(v, s.delayStyle, delOut)
                val dn = s.delay / 100f
                val wet = (dn * dn * 0.35f + dn * 0.28f)
                vL += delOut[0] * wet
                vR += delOut[1] * wet
            }
            outLR[0] = softClip(vL)
            outLR[1] = softClip(vR)
        }

        /** Processes one stereo frame of vocal + backing with full v0.8.0 Studio Vocal Mix DSP. */
        fun processFrame(
            vocalSample: Float,
            backingL: Float,
            backingR: Float,
            vocalFrameIdx: Int,
            s: MixSettings,
            outLR: FloatArray,
        ) {
            updateStaticFilters(s)
            val vocalTimeSec = vocalFrameIdx.toFloat() / sr
            val curves = s.curves
            val hasVocalTime = vocalFrameIdx >= 0

            // 1. Pre-FX input trim + Smart Gate + Vocal Rider
            var vIn = vocalSample * s.inputGain.coerceIn(0.25f, 8f)
            if (curves != null && curves.gate.isNotEmpty() && s.gate > 0.1f && hasVocalTime) {
                val open = interpolateCurve(curves.gate, vocalTimeSec, 0.02f).coerceIn(0f, 1f)
                val attenDb = (1f - open) * (-22f * (s.gate / 100f))
                vIn *= 10f.pow(attenDb / 20f)
            }
            if (curves != null && curves.voice.isNotEmpty() && s.leveling > 0.1f && hasVocalTime) {
                val dbDelta = interpolateCurve(curves.voice, vocalTimeSec, 0.04f) * (s.leveling / 100f)
                vIn *= 10f.pow(dbDelta / 20f)
            }

            // Dynamic De-Esser cut (20 ms curve)
            val deessCutDb = if (curves != null && curves.deess.isNotEmpty() && s.deess > 0.1f && hasVocalTime) {
                interpolateCurve(curves.deess, vocalTimeSec, 0.02f).coerceIn(0f, 1f) * (-11f * (s.deess / 100f))
            } else 0f

            val v = processVocalToneAndDynamics(vIn, deessCutDb, s)
            var vL = v
            var vR = v

            // Stereo Doubler / Width
            if (s.doubler > 0.1f) {
                doubler.process(v, dblOut)
                val g = (s.doubler / 100f) * 0.24f
                vL += dblOut[0] * g
                vR += dblOut[1] * g
            }

            // FX Auto-Ducking during active lyrics
            val fxDuckPoint = if (curves != null && curves.fxDuck.isNotEmpty() && hasVocalTime) {
                interpolateCurve(curves.fxDuck, vocalTimeSec, 0.05f).coerceIn(0f, 1f)
            } else 0f

            // Sculpted 4-space Stereo Reverb
            if (s.reverb > 0.1f) {
                val revSend = v * 10f.pow((-3.6f * fxDuckPoint) / 20f)
                reverb.process(revSend, revOut)
                val rn = s.reverb / 100f
                val wet = rn * rn * 0.48f + rn * 0.32f
                vL += revOut[0] * wet
                vR += revOut[1] * wet
            }

            // Filtered Stereo Ping-Pong Delay
            if (s.delay > 0.1f) {
                val delSend = v * 10f.pow((-5.2f * fxDuckPoint) / 20f)
                delay.process(delSend, s.delayStyle, delOut)
                val dn = s.delay / 100f
                val wet = dn * dn * 0.35f + dn * 0.28f
                vL += delOut[0] * wet
                vR += delOut[1] * wet
            }

            // 2. Backing Bus: Music Volume -> Music Bass -> Backing Duck -> Mid-Side 2.5 kHz Center Pocket
            var mL = musicBassL.process(backingL * s.musicVolume)
            var mR = musicBassR.process(backingR * s.musicVolume)
            val activeVoice = s.vocalVolume > 0.0001f
            val duckPoint = if (curves != null && curves.duck.isNotEmpty() && activeVoice && hasVocalTime) {
                interpolateCurve(curves.duck, vocalTimeSec, 0.05f).coerceIn(0f, 1f)
            } else 0f

            if (duckPoint > 0.001f && s.ducking > 0.1f) {
                val duckGain = 10f.pow((duckPoint * (-3.8f * (s.ducking / 100f))) / 20f)
                mL *= duckGain
                mR *= duckGain
            }

            // Mid-Side vocal pocket: carves 2.5 kHz ONLY from center (Mid), keeps stereo Side wide
            if (s.pocket > 0.1f && activeVoice) {
                val pocketDb = duckPoint * (-5.5f * (s.pocket / 100f))
                if (abs(pocketDb - lastPocketDb) > 0.15f || lastPocketDb.isNaN()) {
                    lastPocketDb = pocketDb
                    midPocket.setPeaking(sr, 2500f, pocketDb, 0.85f)
                }
                val mid = midPocket.process(0.5f * (mL + mR))
                val side = 0.5f * (mL - mR)
                mL = mid + side
                mR = mid - side
            }

            // 3. Master Bus: Sum -> Glue Comp -> Output Trim -> Master Limiter -> Soft-Clipper
            var outL = vL + mL
            var outR = vR + mR

            val glue = s.masterGlue
            if (glue > 0.1f) {
                val glueGain = masterGlue.gainFor(max(abs(outL), abs(outR)), -7f - glue * 0.11f, 1f + glue * 0.022f)
                val glueMakeup = 10f.pow((glue * 0.024f) / 20f)
                outL *= glueGain * glueMakeup
                outR *= glueGain * glueMakeup
            }

            outL *= s.output
            outR *= s.output

            val limGain = masterLimiter.gainFor(max(abs(outL), abs(outR)), -2.2f, 20f)
            outLR[0] = softClip(outL * limGain)
            outLR[1] = softClip(outR * limGain)
        }
    }

    /**
     * Low-memory streaming PCM16 reader backed by RandomAccessFile + a small 16 KiB sliding window.
     */
    private class StreamingPcm16(
        file: File,
        private val channels: Int,
        private val srcRate: Int,
    ) : Closeable {
        private val raf = RandomAccessFile(file, "r")
        private val totalBytes = raf.length()
        private val frameBytes = channels * 2
        private val totalFrames = (totalBytes / frameBytes).toInt()
        private val buf = ByteArray(16384)
        private var bufStartByte = -1L
        private var bufLen = 0

        private fun shortAt(sampleIndex: Int): Short {
            val bytePos = sampleIndex.toLong() * 2L
            if (bytePos < 0L || bytePos + 1L >= totalBytes) return 0
            if (bufStartByte < 0L || bytePos < bufStartByte || bytePos + 1L >= bufStartByte + bufLen) {
                val aligned = (bytePos and -2L).coerceAtLeast(0L)
                raf.seek(aligned)
                val read = raf.read(buf, 0, buf.size)
                bufStartByte = aligned
                bufLen = read.coerceAtLeast(0)
                if (bytePos + 1L >= bufStartByte + bufLen) return 0
            }
            val off = (bytePos - bufStartByte).toInt()
            val lo = buf[off].toInt() and 0xFF
            val hi = buf[off + 1].toInt()
            return ((hi shl 8) or lo).toShort()
        }

        fun sampleAt(outFrame: Int, ch: Int): Float {
            if (outFrame < 0 || totalFrames <= 0) return 0f
            val srcPos = outFrame.toDouble() * srcRate.toDouble() / OUT_SAMPLE_RATE.toDouble()
            val i0 = srcPos.toInt()
            if (i0 < 0 || i0 >= totalFrames) return 0f
            val i1 = min(totalFrames - 1, i0 + 1)
            val frac = (srcPos - i0).toFloat()
            val c = min(channels - 1, ch)
            val s0 = shortAt(i0 * channels + c) / 32768f
            if (frac == 0f) return s0
            val s1 = shortAt(i1 * channels + c) / 32768f
            return s0 + (s1 - s0) * frac
        }

        override fun close() {
            runCatching { raf.close() }
        }
    }

    private fun openPcmStream(file: File?, channels: Int, srcRate: Int): StreamingPcm16? {
        if (file == null || !file.exists() || file.length() < 2L) return null
        return runCatching { StreamingPcm16(file, channels.coerceIn(1, 2), srcRate) }.getOrNull()
    }

    /** Real-time preview player driven by a background thread feeding AudioTrack (streams from disk). */
    class LiveStemPreviewPlayer(private val take: RecordedTake, private val calibration: Boolean = false) {
        private val vocalRate = take.vocalSampleRate
        private val backingRate = take.backingSampleRate
        private val backingCh = take.backingChannels.coerceIn(1, 2)
        private val totalFrames = ((take.durationMs / 1000.0) * OUT_SAMPLE_RATE).toInt().coerceAtLeast(1)

        @Volatile var settings = MixSettings()
        @Volatile private var output: AudioTrack? = null
        @Volatile private var origin = 0L
        val currentPositionMs: Long get() = origin + (output?.let {
            runCatching { it.playbackHeadPosition.toLong() }.getOrDefault(0L)
        } ?: 0L) * 1000 / OUT_SAMPLE_RATE
        @Volatile var onComplete: (() -> Unit)? = null
        val visualizerBins = FloatArray(28)
        val visualizerPeaks = FloatArray(28)
        @Volatile var bassEnergy: Float = 0f
            private set

        private val generation = AtomicInteger()
        private var thread: Thread? = null

        fun start(offsetMs: Long, initialSettings: MixSettings, speed: Float = 1f) {
            stop()
            val id = generation.get()
            val finished = onComplete
            settings = initialSettings
            origin = offsetMs.coerceIn(0L, take.durationMs)
            val startFrame = (origin * OUT_SAMPLE_RATE / 1000).toInt().coerceAtMost(totalFrames - 1)
            thread = Thread({
                val vocal = openPcmStream(take.vocalPcmFile, 1, vocalRate)
                val backing = openPcmStream(take.backingPcmFile, backingCh, backingRate)
                val minBuf = AudioTrack.getMinBufferSize(
                    OUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                ).coerceAtLeast(4096)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(OUT_SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                val proc = if (calibration) null else StudioMixProcessor(OUT_SAMPLE_RATE)
                val mixOut = FloatArray(2)
                val chunkFrames = 1024
                val outBuf = ShortArray(chunkFrames * 2)
                val fftAnalyzer = SpectrumAnalyzer(OUT_SAMPLE_RATE, 1024, 28)
                val fftRing = FloatArray(2048)
                var fftWritePos = 0
                var frame = startFrame
                var completedNaturally = false
                try {
                    if (generation.get() != id) return@Thread
                    if (speed != 1f) track.playbackRate = (OUT_SAMPLE_RATE * speed).toInt()
                    output = track
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                    track.play()
                    while (generation.get() == id) {
                        if (frame >= totalFrames) {
                            val deadline = android.os.SystemClock.elapsedRealtime() +
                                track.bufferSizeInFrames * 1000L / track.playbackRate + 250
                            while (generation.get() == id && track.playbackHeadPosition < frame - startFrame &&
                                android.os.SystemClock.elapsedRealtime() < deadline) {
                                Thread.sleep(5)
                            }
                            completedNaturally = generation.get() == id
                            break
                        }
                        val s = settings
                        val syncFrames = ((s.syncOffsetMs / 1000.0) * OUT_SAMPLE_RATE).toInt()
                        val audioFrames = s.audioOffsetMs * OUT_SAMPLE_RATE / 1000
                        val n = min(chunkFrames, totalFrames - frame)
                        for (i in 0 until n) {
                            val f = frame + i - audioFrames
                            val vIdx = f - syncFrames
                            val vSample = if (vocal != null && vIdx >= 0) vocal.sampleAt(vIdx, 0) else 0f
                            val bL = backing?.sampleAt(f, 0) ?: 0f
                            val bR = backing?.sampleAt(f, 1) ?: 0f
                            if (proc == null) {
                                mixOut[0] = (vSample + bL).coerceIn(-1f, 1f)
                                mixOut[1] = (vSample + bR).coerceIn(-1f, 1f)
                            } else proc.processFrame(vSample, bL, bR, vIdx, s, mixOut)
                            outBuf[i * 2] = (mixOut[0] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            outBuf[i * 2 + 1] = (mixOut[1] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        }
                        // Update live 28-band log-spaced FFT visualizer bins + peak-hold caps from mixed chunk
                        if (!calibration) {
                            for (i in 0 until n) {
                                fftRing[fftWritePos] = (outBuf[i * 2] + outBuf[i * 2 + 1]) / 65536f
                                fftWritePos = (fftWritePos + 1) % fftRing.size
                            }
                            fftAnalyzer.analyzeRing(fftRing, fftWritePos, n.toFloat() / OUT_SAMPLE_RATE)
                            System.arraycopy(fftAnalyzer.bins, 0, visualizerBins, 0, visualizerBins.size)
                            System.arraycopy(fftAnalyzer.peaks, 0, visualizerPeaks, 0, visualizerPeaks.size)
                            bassEnergy = fftAnalyzer.bass
                        }
                        val written = track.write(outBuf, 0, n * 2)
                        if (written <= 0) break
                        frame += written / 2
                    }
                } finally {
                    runCatching { track.pause(); track.flush() }
                    runCatching { track.release() }
                    vocal?.close()
                    backing?.close()
                    fftAnalyzer.reset()
                    for (b in visualizerBins.indices) {
                        visualizerBins[b] = 0f
                        visualizerPeaks[b] = 0f
                    }
                    bassEnergy = 0f
                    if (completedNaturally) finished?.invoke()
                }
            }, "SingComfyPreviewMix").apply { start() }
        }

        fun stop() {
            generation.incrementAndGet()
            output?.let { runCatching { it.pause(); it.flush() } }
            thread?.join(80)
            output = null
            thread = null
        }
    }

    data class FrameSpectrum(
        val bins: Array<FloatArray>,
        val peaks: Array<FloatArray>,
        val bass: FloatArray,
    )

    /** Precomputes per-video-frame 28-band log-spaced FFT spectrum, peak-hold caps, and bass energy. */
    fun computeFrameSpectrum(
        take: RecordedTake,
        settings: MixSettings,
        fps: Int,
    ): FrameSpectrum {
        val vocal = openPcmStream(take.vocalPcmFile, 1, take.vocalSampleRate)
        val backing = openPcmStream(take.backingPcmFile, take.backingChannels.coerceIn(1, 2), take.backingSampleRate)
        val totalFrames = ((take.durationMs / 1000.0) * OUT_SAMPLE_RATE).toInt().coerceAtLeast(OUT_SAMPLE_RATE / 4)
        val syncFrames = ((settings.syncOffsetMs / 1000.0) * OUT_SAMPLE_RATE).toInt()
        val audioFrames = settings.audioOffsetMs * OUT_SAMPLE_RATE / 1000
        val videoFrames = ((take.durationMs * fps) / 1000L).toInt().coerceAtLeast(1)
        val samplesPerVideoFrame = max(1, OUT_SAMPLE_RATE / fps)
        val fftSize = 1024
        val analyzer = SpectrumAnalyzer(OUT_SAMPLE_RATE, fftSize, 28)
        val window = FloatArray(fftSize)
        val binsOut = Array(videoFrames) { FloatArray(28) }
        val peaksOut = Array(videoFrames) { FloatArray(28) }
        val bassOut = FloatArray(videoFrames)
        val dtSec = 1f / fps

        try {
            for (vf in 0 until videoFrames) {
                val centerSample = vf * samplesPerVideoFrame + samplesPerVideoFrame / 2
                val startSample = centerSample - fftSize / 2
                for (i in 0 until fftSize) {
                    val s = startSample + i
                    if (s in 0 until totalFrames) {
                        val vIdx = s - audioFrames - syncFrames
                        val v = if (vocal != null && vIdx >= 0) vocal.sampleAt(vIdx, 0) * settings.vocalVolume * settings.inputGain else 0f
                        val bk = if (backing != null) {
                            (backing.sampleAt(s - audioFrames, 0) + backing.sampleAt(s - audioFrames, 1)) * 0.5f * settings.musicVolume
                        } else 0f
                        window[i] = v + bk
                    } else {
                        window[i] = 0f
                    }
                }
                analyzer.analyze(window, 0, fftSize, dtSec)
                System.arraycopy(analyzer.bins, 0, binsOut[vf], 0, 28)
                System.arraycopy(analyzer.peaks, 0, peaksOut[vf], 0, 28)
                bassOut[vf] = analyzer.bass
            }
        } finally {
            vocal?.close()
            backing?.close()
        }
        return FrameSpectrum(binsOut, peaksOut, bassOut)
    }

    /** Backwards-compatible wrapper returning smoothed 28-band FFT bins per video frame. */
    fun computeFrameVisualizerBins(
        take: RecordedTake,
        settings: MixSettings,
        fps: Int,
    ): Array<FloatArray> = computeFrameSpectrum(take, settings, fps).bins

    /** Offline mixes stems into AAC (streaming from disk) and remuxes with the pre-encoded H.264 video into outputMp4. */
    fun exportMixedMp4(videoFile: File, take: RecordedTake, settings: MixSettings, outputMp4: File, onProgress: (Float) -> Unit) {
        val vocal = openPcmStream(take.vocalPcmFile, 1, take.vocalSampleRate)
        val backing = openPcmStream(take.backingPcmFile, take.backingChannels.coerceIn(1, 2), take.backingSampleRate)
        val totalFrames = ((take.durationMs / 1000.0) * OUT_SAMPLE_RATE).toInt().coerceAtLeast(OUT_SAMPLE_RATE / 4)
        val syncFrames = ((settings.syncOffsetMs / 1000.0) * OUT_SAMPLE_RATE).toInt()
        val audioFrames = settings.audioOffsetMs * OUT_SAMPLE_RATE / 1000

        val extractor = MediaExtractor()
        extractor.setDataSource(videoFile.absolutePath)
        var videoTrackIndex = -1
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                videoTrackIndex = i
                break
            }
        }
        require(videoTrackIndex >= 0) { "Recorded video track not found" }
        extractor.selectTrack(videoTrackIndex)
        val videoFormat = extractor.getTrackFormat(videoTrackIndex)

        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, OUT_SAMPLE_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codecName = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
            .findEncoderForFormat(audioFormat) ?: error("AAC encoder unavailable")
        var priming = AacDelay.packets(codecName, audioFormat)
        var audioOriginUs: Long? = null
        val audioEncoder = MediaCodec.createByCodecName(codecName)
        audioEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioEncoder.start()

        val muxer = MediaMuxer(outputMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerVideoTrack = -1
        var muxerAudioTrack = -1
        var muxerStarted = false

        val proc = StudioMixProcessor(OUT_SAMPLE_RATE)
        val mixOut = FloatArray(2)
        var pcmScratch = ShortArray(4096)
        val fadeFrames = min(totalFrames, (OUT_SAMPLE_RATE * 0.008f).toInt())
        val info = MediaCodec.BufferInfo()
        val videoBuffer = ByteBuffer.allocate(max(512 * 1024, videoFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 0)))
        val videoInfo = MediaCodec.BufferInfo()
        fun writeVideoThrough(timeUs: Long) {
            while (extractor.sampleTime in 0L..timeUs) {
                videoBuffer.clear()
                val size = extractor.readSampleData(videoBuffer, 0)
                if (size < 0) break
                val key = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                videoInfo.set(0, size, extractor.sampleTime, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(muxerVideoTrack, videoBuffer, videoInfo)
                extractor.advance()
            }
        }
        var lastPercent = -1
        var frameCursor = 0
        var inputDone = false
        var outputDone = false
        val audioStartMs = android.os.SystemClock.elapsedRealtime()

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = audioEncoder.dequeueInputBuffer(1_000)
                    if (inIdx >= 0) {
                        val inBuf = audioEncoder.getInputBuffer(inIdx)!!
                        inBuf.clear()
                        inBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val maxFrames = min(inBuf.capacity() / 4, totalFrames - frameCursor)
                        if (maxFrames <= 0) {
                            audioEncoder.queueInputBuffer(
                                inIdx, 0, 0,
                                (frameCursor * 1_000_000L) / OUT_SAMPLE_RATE,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val ptsUs = (frameCursor * 1_000_000L) / OUT_SAMPLE_RATE
                            val neededShorts = maxFrames * 2
                            if (pcmScratch.size < neededShorts) pcmScratch = ShortArray(neededShorts)
                            val invFade = if (fadeFrames > 0) 1f / fadeFrames else 0f
                            val lastIdx = totalFrames - 1
                            var o = 0
                            for (i in 0 until maxFrames) {
                                val outIdxFrame = frameCursor + i
                                val f = outIdxFrame - audioFrames
                                val vIdx = f - syncFrames
                                val vSample = if (vocal != null && vIdx >= 0) vocal.sampleAt(vIdx, 0) else 0f
                                val bL = backing?.sampleAt(f, 0) ?: 0f
                                val bR = backing?.sampleAt(f, 1) ?: 0f
                                proc.processFrame(vSample, bL, bR, vIdx, settings, mixOut)
                                val rem = lastIdx - outIdxFrame
                                val scale = if (fadeFrames > 0 && rem < fadeFrames) (rem * invFade) * 30800.98f else 30800.98f
                                var l = (mixOut[0] * scale).toInt()
                                var r = (mixOut[1] * scale).toInt()
                                if (l < -32768) l = -32768 else if (l > 32767) l = 32767
                                if (r < -32768) r = -32768 else if (r > 32767) r = 32767
                                pcmScratch[o++] = l.toShort()
                                pcmScratch[o++] = r.toShort()
                            }
                            inBuf.asShortBuffer().put(pcmScratch, 0, neededShorts)
                            inBuf.position(maxFrames * 4)
                            audioEncoder.queueInputBuffer(inIdx, 0, maxFrames * 4, ptsUs, 0)
                            frameCursor += maxFrames
                            val percent = (frameCursor * 100L / totalFrames).toInt()
                            if (lastPercent != percent) {
                                lastPercent = percent
                                onProgress(percent / 100f)
                            }
                        }
                    }
                }

                while (!outputDone) {
                    val outIdx = audioEncoder.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            muxerVideoTrack = muxer.addTrack(videoFormat)
                            muxerAudioTrack = muxer.addTrack(audioEncoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                                if (priming > 0) {
                                    priming--
                                } else {
                                    val origin = audioOriginUs ?: info.presentationTimeUs.also { audioOriginUs = it }
                                    info.presentationTimeUs -= origin
                                    writeVideoThrough(info.presentationTimeUs)
                                    muxer.writeSampleData(muxerAudioTrack, audioEncoder.getOutputBuffer(outIdx)!!, info)
                                }
                            }
                            audioEncoder.releaseOutputBuffer(outIdx, false)
                            outputDone = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        }
                    }
                }
            }
            check(muxerStarted)
            writeVideoThrough(Long.MAX_VALUE)
            muxerStarted = false
            muxer.stop()
            android.util.Log.i("RecordingExport", "Audio mix+mux done durMs=${take.durationMs} wallMs=${android.os.SystemClock.elapsedRealtime() - audioStartMs}")
        } finally {
            vocal?.close()
            backing?.close()
            runCatching { audioEncoder.stop() }
            runCatching { audioEncoder.release() }
            runCatching { extractor.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }
}
