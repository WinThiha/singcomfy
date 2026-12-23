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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Native Kotlin DSP stem mixer for Android Recorder Mode.
 * Supports real-time AudioTrack preview and fast offline AAC encoding + MP4 muxing.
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
            val sw = sin(w0)
            val alpha = sw / (2f * q)
            val twoSqrtAAlpha = 2f * sqrt(a) * alpha
            val a0 = (a + 1f) + (a - 1f) * cw + twoSqrtAAlpha
            b0 = (a * ((a + 1f) - (a - 1f) * cw + twoSqrtAAlpha)) / a0
            b1 = (2f * a * ((a - 1f) - (a + 1f) * cw)) / a0
            b2 = (a * ((a + 1f) - (a - 1f) * cw - twoSqrtAAlpha)) / a0
            a1 = (-2f * ((a - 1f) + (a + 1f) * cw)) / a0
            a2 = ((a + 1f) + (a - 1f) * cw - twoSqrtAAlpha) / a0
        }

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    /** Lightweight stereo Schroeder reverb (4 combs + 2 allpasses per channel). */
    private class StereoReverb(sr: Int) {
        private val scale = sr / 44100f
        private val combL = intArrayOf(1116, 1188, 1277, 1356).map { FloatArray((it * scale).toInt().coerceAtLeast(32)) }
        private val combR = intArrayOf(1139, 1211, 1300, 1379).map { FloatArray((it * scale).toInt().coerceAtLeast(32)) }
        private val combIdxL = IntArray(4)
        private val combIdxR = IntArray(4)
        private val combLpL = FloatArray(4)
        private val combLpR = FloatArray(4)
        private val apL = intArrayOf(556, 441).map { FloatArray((it * scale).toInt().coerceAtLeast(16)) }
        private val apR = intArrayOf(579, 464).map { FloatArray((it * scale).toInt().coerceAtLeast(16)) }
        private val apIdxL = IntArray(2)
        private val apIdxR = IntArray(2)

        fun reset() {
            combL.forEach { it.fill(0f) }; combR.forEach { it.fill(0f) }
            combIdxL.fill(0); combIdxR.fill(0)
            combLpL.fill(0f); combLpR.fill(0f)
            apL.forEach { it.fill(0f) }; apR.forEach { it.fill(0f) }
            apIdxL.fill(0); apIdxR.fill(0)
        }

        fun process(x: Float, outLR: FloatArray) {
            val fb = 0.78f
            val damp = 0.35f
            var sumL = 0f
            var sumR = 0f
            for (i in 0 until 4) {
                val bufL = combL[i]
                val idxL = combIdxL[i]
                val oL = bufL[idxL]
                combLpL[i] = oL * (1f - damp) + combLpL[i] * damp
                bufL[idxL] = x + combLpL[i] * fb
                combIdxL[i] = (idxL + 1) % bufL.size
                sumL += oL

                val bufR = combR[i]
                val idxR = combIdxR[i]
                val oR = bufR[idxR]
                combLpR[i] = oR * (1f - damp) + combLpR[i] * damp
                bufR[idxR] = x + combLpR[i] * fb
                combIdxR[i] = (idxR + 1) % bufR.size
                sumR += oR
            }
            var yL = sumL * 0.22f
            var yR = sumR * 0.22f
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
            outLR[0] = yL
            outLR[1] = yR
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
            val envDb = 20f * log10(max(1e-6f, env))
            val over = envDb - thresholdDb
            val halfKnee = kneeDb * 0.5f
            val gainReductionDb = when {
                over <= -halfKnee -> 0f
                over >= halfKnee -> over * (1f - 1f / ratio)
                else -> {
                    val t = (over + halfKnee) / max(0.01f, kneeDb)
                    t * t * halfKnee * (1f - 1f / ratio)
                }
            }
            return if (gainReductionDb <= 0f) 1f else 10f.pow(-gainReductionDb / 20f)
        }
    }

    /**
     * Full studio DSP processor shared identically by live preview, offline export, and live headphone monitoring.
     * Mirrors desktop mixEngine.ts: leveling -> highpass -> hum notch -> warmth -> clarity -> vocal comp
     * -> reverb & 240ms delay -> vocalGain; music -> bass -> space EQ -> ducking -> output -> master limiter.
     */
    class StudioMixProcessor(private val sr: Int = OUT_SAMPLE_RATE) {
        private val hp = Biquad()
        private val hum = Biquad()
        private val warmth = Biquad()
        private val clarity = Biquad()
        private val vocalComp = DynamicsComp(sr, 0.008f, 0.16f, 10f)
        private val reverb = StereoReverb(sr)
        private val delayBuf = FloatArray((sr * 0.24f).toInt().coerceAtLeast(1))
        private var delayIdx = 0
        private val revOut = FloatArray(2)

        private val musicBassL = Biquad()
        private val musicBassR = Biquad()
        private val musicSpaceL = Biquad()
        private val musicSpaceR = Biquad()
        private val masterLimiter = DynamicsComp(sr, 0.001f, 0.12f, 2f)

        private var lastHp = -1f
        private var lastHum = -1f
        private var lastWarmth = Float.NaN
        private var lastClarity = Float.NaN
        private var lastBass = Float.NaN
        private var lastSpaceDb = Float.NaN

        fun reset() {
            hp.reset(); hum.reset(); warmth.reset(); clarity.reset()
            vocalComp.reset(); reverb.reset(); delayBuf.fill(0f); delayIdx = 0
            musicBassL.reset(); musicBassR.reset(); musicSpaceL.reset(); musicSpaceR.reset()
            masterLimiter.reset()
        }

        private fun updateStaticFilters(s: MixSettings) {
            if (abs(s.highpass - lastHp) > 0.5f) {
                lastHp = s.highpass
                hp.setHighPass(sr, s.highpass)
            }
            if (abs(s.hum - lastHum) > 0.5f) {
                lastHum = s.hum
                if (s.hum > 1f) hum.setPeaking(sr, s.hum, -24f, 12f) else hum.setBypass()
            }
            if (abs(s.warmth - lastWarmth) > 0.1f || lastWarmth.isNaN()) {
                lastWarmth = s.warmth
                warmth.setLowShelf(sr, 250f, s.warmth * 0.06f)
            }
            if (abs(s.clarity - lastClarity) > 0.1f || lastClarity.isNaN()) {
                lastClarity = s.clarity
                clarity.setPeaking(sr, 3400f, s.clarity * 0.055f, 1.0f)
            }
            if (abs(s.bass - lastBass) > 0.1f || lastBass.isNaN()) {
                lastBass = s.bass
                musicBassL.setLowShelf(sr, 140f, s.bass * 0.08f)
                musicBassR.setLowShelf(sr, 140f, s.bass * 0.08f)
            }
        }

        private fun interpolateCurve(points: FloatArray, vocalTimeSec: Float, stepSec: Float): Float {
            if (points.isEmpty()) return 0f
            val pos = vocalTimeSec / stepSec - 0.5f
            val idx = kotlin.math.floor(pos).toInt()
            val frac = pos - idx
            val p0 = points[idx.coerceIn(0, points.lastIndex)]
            val p1 = points[(idx + 1).coerceIn(0, points.lastIndex)]
            return p0 + (p1 - p0) * frac
        }

        /** Processes a single vocal sample for live headphone monitoring (no backing, no curves). */
        fun processVocalOnly(x: Float, s: MixSettings, outLR: FloatArray) {
            updateStaticFilters(s)
            var v = clarity.process(warmth.process(hum.process(hp.process(x))))
            val thresh = -10f - s.compression * 0.15f
            val ratio = 1f + s.compression * 0.03f
            v *= vocalComp.gainFor(abs(v), thresh, ratio)

            var vL = v
            var vR = v
            if (s.reverb > 0.1f) {
                reverb.process(v, revOut)
                val wet = s.reverb * 0.004f
                vL += revOut[0] * wet
                vR += revOut[1] * wet
            }
            if (s.delay > 0.1f) {
                val delayed = delayBuf[delayIdx]
                delayBuf[delayIdx] = v
                delayIdx = (delayIdx + 1) % delayBuf.size
                val dGain = s.delay * 0.004f
                vL += delayed * dGain
                vR += delayed * dGain
            } else {
                delayBuf[delayIdx] = 0f
                delayIdx = (delayIdx + 1) % delayBuf.size
            }
            outLR[0] = tanh((vL * s.vocalVolume).toDouble()).toFloat()
            outLR[1] = tanh((vR * s.vocalVolume).toDouble()).toFloat()
        }

        /** Processes one stereo frame of vocal + backing with full adaptive leveling, ducking, EQ, and limiter. */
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

            // 1. Adaptive vocal leveling
            val riderGain = if (curves != null && curves.voice.isNotEmpty() && s.leveling > 0.1f && vocalFrameIdx >= 0) {
                val dbDelta = interpolateCurve(curves.voice, vocalTimeSec, 0.5f) * (s.leveling / 100f)
                10f.pow(dbDelta / 20f)
            } else 1f

            var v = vocalSample * riderGain
            v = clarity.process(warmth.process(hum.process(hp.process(v))))
            val thresh = -10f - s.compression * 0.15f
            val ratio = 1f + s.compression * 0.03f
            v *= vocalComp.gainFor(abs(v), thresh, ratio)

            var vL = v
            var vR = v
            if (s.reverb > 0.1f) {
                reverb.process(v, revOut)
                val wet = s.reverb * 0.004f
                vL += revOut[0] * wet
                vR += revOut[1] * wet
            }
            val delayed = delayBuf[delayIdx]
            delayBuf[delayIdx] = if (s.delay > 0.1f) v else 0f
            delayIdx = (delayIdx + 1) % delayBuf.size
            if (s.delay > 0.1f) {
                val dGain = s.delay * 0.004f
                vL += delayed * dGain
                vR += delayed * dGain
            }
            vL *= s.vocalVolume
            vR *= s.vocalVolume

            // 2. Music chain: volume -> bass -> space EQ -> ducking
            var mL = musicBassL.process(backingL * s.musicVolume)
            var mR = musicBassR.process(backingR * s.musicVolume)
            val duckDepth = if (s.vocalVolume > 0.0001f) s.ducking else 0f
            val duckPoint = if (curves != null && curves.duck.isNotEmpty() && duckDepth > 0.1f && vocalFrameIdx >= 0) {
                interpolateCurve(curves.duck, vocalTimeSec, 0.2f)
            } else 0f
            val spaceDb = duckPoint * (-3f * duckDepth / 100f)
            if (abs(spaceDb - lastSpaceDb) > 0.15f || lastSpaceDb.isNaN()) {
                lastSpaceDb = spaceDb
                musicSpaceL.setPeaking(sr, 2500f, spaceDb, 0.8f)
                musicSpaceR.setPeaking(sr, 2500f, spaceDb, 0.8f)
            }
            mL = musicSpaceL.process(mL)
            mR = musicSpaceR.process(mR)
            if (duckPoint > 0.001f && duckDepth > 0.1f) {
                val duckGain = 10f.pow(duckPoint * (-5f * duckDepth / 100f) / 20f)
                mL *= duckGain
                mR *= duckGain
            }

            // 3. Master bus: sum -> output trim -> master limiter -> soft safety ceiling
            var outL = (vL + mL) * s.output
            var outR = (vR + mR) * s.output
            val peak = max(abs(outL), abs(outR))
            val limGain = masterLimiter.gainFor(peak, -4f, 18f)
            outL = tanh((outL * limGain).toDouble()).toFloat()
            outR = tanh((outR * limGain).toDouble()).toFloat()
            outLR[0] = outL
            outLR[1] = outR
        }
    }

    /**
     * Low-memory streaming PCM16 reader backed by RandomAccessFile + a small 16 KiB sliding window.
     * Avoids loading multi-minute 48 kHz PCM stems into heap (prevents OOM on full-song takes).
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
                            // Some devices stop advancing the head just short of the final sample.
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
                                // Keep the raw clap transient intact. Include the reference beat
                                // even in speaker mode so the combined check can be compared.
                                mixOut[0] = (vSample + bL).coerceIn(-1f, 1f)
                                mixOut[1] = (vSample + bR).coerceIn(-1f, 1f)
                            } else proc.processFrame(vSample, bL, bR, vIdx, s, mixOut)
                            outBuf[i * 2] = (mixOut[0] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            outBuf[i * 2 + 1] = (mixOut[1] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        }
                        // Update live visualizer bins from mixed chunk
                        val binSpan = max(1, n / visualizerBins.size)
                        if (!calibration) for (b in visualizerBins.indices) {
                            var peak = 0f
                            val start = b * binSpan
                            val end = min(n, start + binSpan)
                            for (i in start until end) {
                                val a = abs(outBuf[i * 2] / 32768f)
                                if (a > peak) peak = a
                            }
                            val target = (peak * 1.9f).coerceIn(0f, 1f)
                            visualizerBins[b] = visualizerBins[b] * 0.65f + target * 0.35f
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
                    for (b in visualizerBins.indices) visualizerBins[b] = 0f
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

    /** Precomputes per-video-frame 28-bin envelopes from mixed stems for Audio Mode video export. */
    fun computeFrameVisualizerBins(
        take: RecordedTake,
        settings: MixSettings,
        fps: Int,
    ): Array<FloatArray> {
        val vocal = openPcmStream(take.vocalPcmFile, 1, take.vocalSampleRate)
        val backing = openPcmStream(take.backingPcmFile, take.backingChannels.coerceIn(1, 2), take.backingSampleRate)
        val totalFrames = ((take.durationMs / 1000.0) * OUT_SAMPLE_RATE).toInt().coerceAtLeast(OUT_SAMPLE_RATE / 4)
        val syncFrames = ((settings.syncOffsetMs / 1000.0) * OUT_SAMPLE_RATE).toInt()
        val audioFrames = settings.audioOffsetMs * OUT_SAMPLE_RATE / 1000
        val videoFrames = ((take.durationMs * fps) / 1000L).toInt().coerceAtLeast(1)
        val samplesPerVideoFrame = max(1, OUT_SAMPLE_RATE / fps)
        val result = Array(videoFrames) { FloatArray(28) }
        val smooth = FloatArray(28)

        try {
            for (vf in 0 until videoFrames) {
                val baseSample = vf * samplesPerVideoFrame
                val binSpan = max(1, samplesPerVideoFrame / 28)
                for (b in 0 until 28) {
                    var peak = 0f
                    val s0 = baseSample + b * binSpan
                    val s1 = min(totalFrames, s0 + binSpan)
                    var s = s0
                    while (s < s1) {
                        val vIdx = s - audioFrames - syncFrames
                        val v = if (vocal != null && vIdx >= 0) vocal.sampleAt(vIdx, 0) * settings.vocalVolume else 0f
                        val bk = if (backing != null) backing.sampleAt(s - audioFrames, 0) * settings.musicVolume else 0f
                        val m = abs(v + bk)
                        if (m > peak) peak = m
                        s += 4
                    }
                    val target = (peak * 1.9f).coerceIn(0f, 1f)
                    smooth[b] = smooth[b] * 0.65f + target * 0.35f
                    result[vf][b] = smooth[b]
                }
            }
        } finally {
            vocal?.close()
            backing?.close()
        }
        return result
    }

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
        val fadeFrames = min(totalFrames, (OUT_SAMPLE_RATE * 0.006f).toInt())
        val info = MediaCodec.BufferInfo()
        // Interleave the original H.264 packets with AAC as it arrives, without buffering the song.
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

        try {
            // Feed PCM and drain all available packets before waiting for another input slot.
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
                            for (i in 0 until maxFrames) {
                                val outIdxFrame = frameCursor + i
                                val f = outIdxFrame - audioFrames
                                val vIdx = f - syncFrames
                                val vSample = if (vocal != null && vIdx >= 0) vocal.sampleAt(vIdx, 0) else 0f
                                val bL = backing?.sampleAt(f, 0) ?: 0f
                                val bR = backing?.sampleAt(f, 1) ?: 0f
                                proc.processFrame(vSample, bL, bR, vIdx, settings, mixOut)
                                val rem = totalFrames - 1 - outIdxFrame
                                val fadeGain = if (fadeFrames > 0 && rem < fadeFrames) rem.toFloat() / fadeFrames else 1f
                                // Leave slight headroom (0.92) for AAC transient overshoot
                                val l = mixOut[0] * fadeGain * 0.92f
                                val r = mixOut[1] * fadeGain * 0.92f
                                inBuf.putShort((l * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                                inBuf.putShort((r * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                            }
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
