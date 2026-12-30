package com.singcomfy.app.recorder

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private fun toDb(gain: Float) = 20f * log10(max(1e-5f, gain))
private fun fromDb(db: Float) = 10f.pow(db / 20f)

fun voiceLabel(volume: Float): String {
    if (volume <= 0.0001f) return "Muted"
    val v = (200f * log10(volume)).roundToInt() / 10f
    return (if (v > 0f) "+" else "") + "%.1f dB".format(v)
}

private fun List<Float>.percentile(fraction: Float): Float {
    if (isEmpty()) return -100f
    val idx = (size * fraction).toInt().coerceIn(0, lastIndex)
    return this[idx]
}

/**
 * High-resolution acoustic & spectral analysis for a recorded stem.
 * Mirrors Desktop v0.8.0 smartMix.ts: K-weighted loudness, 6-band spectral profiling,
 * mains hum detection, and 5 glitch-free automation curves (20ms/40ms/50ms).
 */
internal class StemLevels(
    val wave: FloatArray,
    val windows50: FloatArray,
    val curves: MixCurves,
    val gate: Float,
    val floor: Float,
    val snr: Float,
    val warnings: List<String>,
    val noisy: Boolean,
    val clipped: Boolean,
    val active: Float,
    val spread: Float,
    val hum: Float,
    val crest: Float,
    val mudScore: Int,
    val warmthScore: Int,
    val presenceScore: Int,
    val sibilanceScore: Int,
    val airScore: Int,
    val rumble: Boolean,
)

internal fun measureOverlapBacking(voice: StemLevels, music: StemLevels, syncOffsetMs: Int): Float {
    val offset = (syncOffsetMs / 50f).roundToInt()
    val overlap = ArrayList<Float>()
    for (i in music.windows50.indices) {
        val mv = music.windows50[i]
        val vv = voice.windows50.getOrNull(i - offset) ?: -100f
        if (mv > music.gate && vv > voice.gate) overlap.add(mv)
    }
    return if (overlap.size >= 10) {
        overlap.sort()
        overlap.percentile(0.78f)
    } else {
        music.active
    }
}

internal suspend fun measureStem(
    file: File?,
    rate: Int,
    channels: Int,
    durationMs: Long,
    vocal: Boolean,
): StemLevels {
    val wave = FloatArray(180)
    val windows50 = ArrayList<Float>()
    val win20Db = ArrayList<Float>()
    val win20SibRatio = ArrayList<Float>()
    val win20SibDb = ArrayList<Float>()
    val noisyWindows = ArrayList<Float>()
    val frameTotal = ArrayList<Double>()
    val frameRumble = ArrayList<Double>()
    val frameWarm = ArrayList<Double>()
    val frameMud = ArrayList<Double>()
    val framePres = ArrayList<Double>()
    val frameSib = ArrayList<Double>()
    val frameAir = ArrayList<Double>()

    var peak = 0f
    var clippedCount = 0
    var consecutive = 0
    var fifty = 0
    var sixty = 0
    var gWindowsTested = 0

    if (file != null && file.exists() && rate > 0) {
        val ch = channels.coerceIn(1, 2)
        val block20Frames = max(1, (rate * 0.02).roundToInt())
        val block50Samples = max(1, (rate * 0.05).roundToInt())
        val totalExpectedFrames = ((durationMs / 1000.0) * rate).coerceAtLeast(1.0)

        fun alpha(hz: Double) = (1.0 - exp(-2.0 * PI * hz / rate)).toFloat()
        val a90 = alpha(90.0)
        val a210 = alpha(210.0)
        val a480 = alpha(480.0)
        val a2000 = alpha(2000.0)
        val a4800 = alpha(4800.0)
        val a9500 = alpha(9500.0)
        val kHpA = exp(-2.0 * PI * 60.0 / rate).toFloat()
        val kHsA = alpha(1600.0)

        var lp90 = 0f; var lp210 = 0f; var lp480 = 0f
        var lp2000 = 0f; var lp4800 = 0f; var lp9500 = 0f
        var kHpInL = 0f; var kHpOutL = 0f; var kHsL = 0f
        var kHpInR = 0f; var kHpOutR = 0f; var kHsR = 0f

        var accum50Sum = 0.0
        var accum50Count = 0

        // Goertzel mains hum detector (50 Hz / 60 Hz vs neighboring bins)
        val humCoeff = intArrayOf(44, 50, 56, 60, 66).map { 2.0 * cos(2.0 * PI * it / rate) }
        val gPrev = DoubleArray(5)
        val gOlder = DoubleArray(5)
        var gSamples = 0

        val bytes = ByteArray(block20Frames * ch * 2)
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var frameCursor = 0L

        file.inputStream().buffered().use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val readBytes = input.read(bytes)
                val frames = readBytes / (ch * 2)
                if (frames <= 0) break

                var sumRaw = 0.0
                var sumK = 0.0
                var localPeak = 0f
                var eRumble = 0.0; var eWarm = 0.0; var eMud = 0.0
                var ePres = 0.0; var eSib = 0.0; var eAir = 0.0

                for (f in 0 until frames) {
                    val base = f * ch * 2
                    val l = pcm.getShort(base) / 32768f
                    val r = if (ch == 2) pcm.getShort(base + 2) / 32768f else l
                    val mag = max(abs(l), abs(r))
                    if (mag > localPeak) localPeak = mag
                    sumRaw += 0.5 * (l * l + r * r)

                    // K-weighted perceptual loudness
                    val yL = kHpA * (kHpOutL + l - kHpInL); kHpInL = l; kHpOutL = yL
                    kHsL += kHsA * (yL - kHsL)
                    val kL = yL + 0.58f * (yL - kHsL)

                    val yR = kHpA * (kHpOutR + r - kHpInR); kHpInR = r; kHpOutR = yR
                    kHsR += kHsA * (yR - kHsR)
                    val kR = yR + 0.58f * (yR - kHsR)
                    val kSq = 0.5 * (kL * kL + kR * kR)
                    sumK += kSq

                    accum50Sum += kSq
                    accum50Count++
                    if (accum50Count >= block50Samples) {
                        windows50.add(toDb(sqrt(accum50Sum / accum50Count).toFloat()))
                        accum50Sum = 0.0
                        accum50Count = 0
                    }

                    if (!vocal) continue
                    consecutive = if (mag >= 0.998f) consecutive + 1 else 0
                    if (consecutive == 3) clippedCount++

                    lp90 += a90 * (l - lp90)
                    lp210 += a210 * (l - lp210)
                    lp480 += a480 * (l - lp480)
                    lp2000 += a2000 * (l - lp2000)
                    lp4800 += a4800 * (l - lp4800)
                    lp9500 += a9500 * (l - lp9500)

                    val bRumble = lp90
                    val bWarm = lp210 - lp90
                    val bMud = lp480 - lp210
                    val bPres = lp4800 - lp2000
                    val bSib = lp9500 - lp4800
                    val bAir = l - lp9500

                    eRumble += bRumble * bRumble
                    eWarm += bWarm * bWarm
                    eMud += bMud * bMud
                    ePres += bPres * bPres
                    eSib += bSib * bSib
                    eAir += bAir * bAir

                    // Sample half-second windows periodically for mains hum detection
                    if (win20Db.size % 125 < 25) {
                        for (k in 0 until 5) {
                            val next = l + humCoeff[k] * gPrev[k] - gOlder[k]
                            gOlder[k] = gPrev[k]
                            gPrev[k] = next
                        }
                        if (++gSamples >= rate / 2) {
                            val invSq = 1.0 / (gSamples.toDouble() * gSamples.toDouble())
                            val p = DoubleArray(5) { k ->
                                (gPrev[k] * gPrev[k] + gOlder[k] * gOlder[k] - humCoeff[k] * gPrev[k] * gOlder[k]) * invSq
                            }
                            gWindowsTested++
                            if (p[1] > 1e-6 && p[1] > 6.0 * max(p[0], p[2])) fifty++
                            if (p[3] > 1e-6 && p[3] > 6.0 * max(p[2], p[4])) sixty++
                            gSamples = 0
                            gPrev.fill(0.0)
                            gOlder.fill(0.0)
                        }
                    }
                }

                val startBucket = ((frameCursor * wave.size) / totalExpectedFrames).toInt().coerceIn(0, wave.lastIndex)
                frameCursor += frames
                val endBucket = ((frameCursor * wave.size) / totalExpectedFrames).toInt().coerceIn(startBucket + 1, wave.size)
                for (b in startBucket until endBucket) {
                    if (localPeak > wave[b]) wave[b] = localPeak
                }
                if (localPeak > peak) peak = localPeak

                val rmsK = sqrt(sumK / frames).toFloat()
                val level20 = toDb(rmsK)
                win20Db.add(level20)

                if (vocal) {
                    val rmsRaw = sqrt(sumRaw / frames).toFloat()
                    val sibRms = sqrt(eSib / frames).toFloat()
                    val bodyRms = sqrt((eWarm + eMud + ePres) / frames).toFloat()
                    win20SibDb.add(toDb(sibRms))
                    win20SibRatio.add(sibRms / max(bodyRms, 1e-5f))
                    frameTotal.add(sumRaw)
                    frameRumble.add(eRumble)
                    frameWarm.add(eWarm)
                    frameMud.add(eMud)
                    framePres.add(ePres)
                    frameSib.add(eSib)
                    frameAir.add(eAir)

                    if ((eSib + eAir) > sumRaw * 0.08 && localPeak > rmsRaw * 2.1f) {
                        noisyWindows.add(level20)
                    }
                }
            }
        }
        if (accum50Count > 0) {
            windows50.add(toDb(sqrt(accum50Sum / accum50Count).toFloat()))
        }
    }

    val sorted50 = windows50.sorted()
    val floor = sorted50.percentile(0.10f)
    val loud = sorted50.percentile(0.95f)
    val gateThreshold = max(-52f, min(floor + 9f, loud - 20f))
    val activeWin50 = sorted50.filter { it > gateThreshold }
    val active = activeWin50.percentile(0.78f)
    val spread = max(0f, activeWin50.percentile(0.85f) - activeWin50.percentile(0.20f))
    val snr = max(0f, active - floor)
    val noisy = win20Db.size >= 100 && floor > -44f && snr < 22f &&
        noisyWindows.count { it <= floor + 4f } >= win20Db.size * 0.08f
    val clipped = clippedCount > 0

    val warnings = buildList {
        if (vocal && clipped) add("Possible mic clipping. Lower input gain slightly before your next take.")
        if (vocal && noisy) add("Background noise detected — Smart Gate is cleaning up pauses automatically.")
        if (vocal && active <= -52f) add("No clear microphone signal detected.")
    }

    // Spectral profiling strictly on active vocal frames
    var totE = 0.0; var rumE = 0.0; var warmE = 0.0; var mudE = 0.0
    var presE = 0.0; var sibE = 0.0; var airE = 0.0
    val activeSibRatios = ArrayList<Float>()
    if (vocal) {
        val specThresh = max(gateThreshold, active - 16f)
        for (i in win20Db.indices) {
            if (win20Db[i] <= specThresh) continue
            totE += frameTotal[i]
            rumE += frameRumble[i]
            warmE += frameWarm[i]
            mudE += frameMud[i]
            presE += framePres[i]
            sibE += frameSib[i]
            airE += frameAir[i]
            activeSibRatios.add(win20SibRatio[i])
        }
    }
    val safeTot = max(totE, 1e-10)
    val mudScore = (160.0 * sqrt(mudE / safeTot)).roundToInt().coerceIn(0, 100)
    val warmthScore = (180.0 * sqrt(warmE / safeTot)).roundToInt().coerceIn(0, 100)
    val presenceScore = (220.0 * sqrt(presE / safeTot)).roundToInt().coerceIn(0, 100)
    activeSibRatios.sort()
    val p92Sib = if (activeSibRatios.isEmpty()) 0f else activeSibRatios.percentile(0.92f).coerceAtLeast(0f)
    val sibilanceScore = (p92Sib * 140f).roundToInt().coerceIn(0, 100)
    val airScore = (420.0 * sqrt(airE / safeTot)).roundToInt().coerceIn(0, 100)
    val rumble = rumE > safeTot * 0.22

    // Curve 1: Smart Noise Gate / Expander (20 ms)
    val gateCurve = FloatArray(if (vocal) win20Db.size else 0)
    if (vocal && win20Db.isNotEmpty()) {
        val openDb = maxOf(floor + 7.5f, active - 26f, -50f)
        val holdDb = maxOf(floor + 4.5f, openDb - 4.0f)
        val closeDb = floor + 2.0f
        val kneeSpan = max(2.5f, holdDb - closeDb)
        var state = 0f
        var holdFrames = 0
        for (i in win20Db.indices) {
            val ahead = max(win20Db[i], win20Db[min(win20Db.lastIndex, i + 1)])
            when {
                ahead >= openDb -> {
                    state = min(1f, state + 0.65f)
                    holdFrames = 9
                }
                ahead >= holdDb && holdFrames > 0 -> {
                    state = min(1f, state + 0.35f)
                    holdFrames = max(holdFrames - 1, 4)
                }
                holdFrames > 0 -> holdFrames--
                else -> {
                    val proximity = ((ahead - closeDb) / kneeSpan).coerceIn(0f, 1f) * 0.3f
                    state = max(proximity, state * 0.84f)
                    if (state < 0.01f) state = 0f
                }
            }
            gateCurve[i] = state
        }
    }

    // Curve 2: Dynamic De-Esser (20 ms)
    val deessCurve = FloatArray(if (vocal) win20Db.size else 0)
    if (vocal && win20Db.isNotEmpty()) {
        val sibFloorDb = active - 24f
        var env = 0f
        for (i in win20Db.indices) {
            val ratio = win20SibRatio[i]
            val sibDb = win20SibDb[i]
            val target = if (sibDb > sibFloorDb && ratio > 0.28f) {
                ((ratio - 0.28f) / 0.52f).coerceIn(0f, 1f)
            } else 0f
            env = if (target > env) env + (target - env) * 0.85f else env * 0.55f
            deessCurve[i] = env
        }
    }

    // Curve 3: Smooth Vocal Rider / Leveler (40 ms, rolling 240 ms phrases)
    val riderLen = if (vocal) (win20Db.size + 1) / 2 else 0
    val voiceCurve = FloatArray(riderLen)
    if (vocal && riderLen > 0) {
        val rawRider = FloatArray(riderLen)
        val riderThresh = max(gateThreshold, active - 21f)
        val maxBoost = if (clipped) 0f else if (noisy) 2.5f else 6.5f
        for (i in 0 until riderLen) {
            val from = max(0, i * 2 - 5)
            val to = min(win20Db.size, i * 2 + 7)
            var sum = 0f
            var count = 0
            for (j in from until to) {
                if (win20Db[j] > riderThresh) {
                    sum += win20Db[j]
                    count++
                }
            }
            rawRider[i] = if (count >= 3) {
                ((active - sum / count) * 0.78f).coerceIn(-5.5f, maxBoost)
            } else 0f
        }
        var smooth = 0f
        for (i in 0 until riderLen) {
            smooth += (rawRider[i] - smooth) * 0.28f
            voiceCurve[i] = smooth
        }
    }

    // Curve 4 & 5: Backing Ducking + Reverb/Delay Send Ducking (50 ms)
    val duckCurve = FloatArray(if (vocal) windows50.size else 0)
    val fxDuckCurve = FloatArray(if (vocal) windows50.size else 0)
    if (vocal && windows50.isNotEmpty()) {
        val duckThresh = maxOf(gateThreshold, active - 20f, if (noisy) floor + 7f else -52f)
        var hold = 0
        var env = 0f
        for (i in windows50.indices) {
            val ahead = max(windows50[i], windows50[min(windows50.lastIndex, i + 1)])
            when {
                ahead > duckThresh -> {
                    val intensity = (0.65f + (ahead - (active - 12f)) / 24f).coerceIn(0.55f, 1f)
                    env = max(env + (intensity - env) * 0.55f, env)
                    hold = 5
                }
                hold > 0 -> hold--
                else -> {
                    env *= 0.88f
                    if (env < 0.01f) env = 0f
                }
            }
            duckCurve[i] = env
        }

        var fxEnv = 0f
        for (i in windows50.indices) {
            val lv = windows50[i]
            val target = if (lv > duckThresh + 2f) ((lv - duckThresh) / 14f).coerceIn(0f, 1f) else 0f
            fxEnv = if (target > fxEnv) fxEnv + (target - fxEnv) * 0.65f else fxEnv * 0.78f
            if (fxEnv < 0.01f) fxEnv = 0f
            fxDuckCurve[i] = fxEnv
        }
    }

    val humNeeded = max(2, ceil(max(1, gWindowsTested) * 0.65).toInt())
    val detectedHum = when {
        !vocal -> 0f
        fifty >= humNeeded -> 50f
        sixty >= humNeeded -> 60f
        else -> 0f
    }

    return StemLevels(
        wave = wave,
        windows50 = windows50.toFloatArray(),
        curves = MixCurves(
            voice = voiceCurve,
            gate = gateCurve,
            deess = deessCurve,
            duck = duckCurve,
            fxDuck = fxDuckCurve,
        ),
        gate = gateThreshold,
        floor = floor,
        snr = snr,
        warnings = warnings,
        noisy = noisy,
        clipped = clipped,
        active = active,
        spread = spread,
        hum = detectedHum,
        crest = max(0f, toDb(peak) - active),
        mudScore = mudScore,
        warmthScore = warmthScore,
        presenceScore = presenceScore,
        sibilanceScore = sibilanceScore,
        airScore = airScore,
        rumble = rumble,
    )
}

internal class StudioAnalysis(val voice: StemLevels, val music: StemLevels, val vocalSyncMs: Int?) {
    val curves: MixCurves = voice.curves

    fun applyCustomPreset(
        custom: CustomMixPreset,
        mode: ListeningMode,
        syncOffsetMs: Int = 0,
        heldVoice: Float? = null,
        heldMusic: Float? = null,
    ): MixSettings {
        val room = mode == ListeningMode.SPEAKERS
        var s = custom.toStaticMix(mode).copy(curves = curves)
        if (voice.active <= -52f) return s

        val maxTrim = if (voice.clipped) 1.4f else if (room) 2.2f else 6.0f
        val targetInputDb = if (room) -16.5f else -18.0f
        val inputGain = (fromDb(targetInputDb - voice.active).coerceIn(0.35f, maxTrim) * 100f).roundToInt() / 100f
        s = s.copy(inputGain = inputGain, hum = voice.hum)

        val postFxVocalDb = voice.active + toDb(s.inputGain) + s.compression * 0.033f
        if (!room && music.active > -52f) {
            val overlapBacking = measureOverlapBacking(voice, music, syncOffsetMs)
            val musicVol = heldMusic ?: (fromDb(-16.5f - music.active).coerceIn(0.35f, 1.9f) * 100f).roundToInt() / 100f
            val bedAtVocalDb = overlapBacking + toDb(musicVol)
            val desiredVocalDb = (bedAtVocalDb + custom.leadDb).coerceIn(-26.0f, -11.0f)
            val vocalVol = heldVoice ?: (fromDb(desiredVocalDb - postFxVocalDb).coerceIn(0.35f, 2.8f) * 100f).roundToInt() / 100f

            val vocalLin = vocalVol * fromDb(postFxVocalDb)
            val duckedBedLin = musicVol * fromDb(overlapBacking - 2.6f * (s.ducking / 100f))
            val combinedRms = hypot(vocalLin, duckedBedLin)
            val glueBoost = fromDb(s.masterGlue * 0.018f)
            val output = ((fromDb(-14.2f) / max(combinedRms * glueBoost, 1e-4f)).coerceIn(0.55f, 1.8f) * 100f).roundToInt() / 100f
            s = s.copy(musicVolume = musicVol, vocalVolume = vocalVol, output = output)
        } else {
            val vocalVol = heldVoice ?: 1.0f
            val glueBoostDb = s.masterGlue * 0.018f
            val output = ((fromDb(-14.5f) / max(fromDb(postFxVocalDb + glueBoostDb), 1e-4f)).coerceIn(0.65f, 1.35f) * 100f).roundToInt() / 100f
            s = s.copy(vocalVolume = vocalVol, output = output)
        }
        return s
    }

    fun suggest(
        style: VocalStyle,
        mode: ListeningMode,
        syncOffsetMs: Int = 0,
        heldVoice: Float? = null,
        heldMusic: Float? = null,
    ): MixSettings {
        var s = style.preset(mode).copy(curves = curves)
        if (style == VocalStyle.Raw || voice.active <= -52f) return s

        val room = mode == ListeningMode.SPEAKERS

        // 1. Pre-FX input normalization
        val maxTrim = if (voice.clipped) 1.4f else if (room) 2.2f else 6.0f
        val targetInputDb = if (room) -16.5f else -18.0f
        val inputGain = (fromDb(targetInputDb - voice.active).coerceIn(0.35f, maxTrim) * 100f).roundToInt() / 100f

        // 2. Cleanup: Hum, Rumble, Smart Gate, Mud Cut, Dynamic De-Esser
        val highpass = if (voice.rumble) max(s.highpass, 110f) else max(s.highpass, 80f)
        val gate = if (!room) {
            when {
                voice.snr >= 36f -> (s.gate * 0.6f).roundToInt().coerceIn(18, 38).toFloat()
                voice.snr >= 22f -> (s.gate + (34f - voice.snr) * 1.4f).roundToInt().coerceIn(35, 76).toFloat()
                else -> (55f + (22f - voice.snr) * 0.8f).roundToInt().coerceIn(45, 72).toFloat()
            }
        } else 0f
        val mudCut = (s.mudCut + (voice.mudScore - 40) * 0.9f).roundToInt().coerceIn(12, 82).toFloat()
        val deess = (s.deess + (voice.sibilanceScore - 36) * 0.75f).roundToInt().coerceIn(18, 82).toFloat()

        // 3. Tone & Color
        val warmth = (s.warmth + (28 - voice.warmthScore) * 0.45f - max(0, voice.mudScore - 55) * 0.4f)
            .roundToInt().coerceIn(0, 68).toFloat()
        val clarity = (s.clarity + (38 - voice.presenceScore) * 0.55f - if (voice.noisy) 6f else 0f)
            .roundToInt().coerceIn(8, 72).toFloat()
        val air = (s.air + (24 - voice.airScore) * 0.65f - if (voice.noisy) 12f else 0f)
            .roundToInt().coerceIn(6, 74).toFloat()
        val saturation = if (voice.clipped) (s.saturation * 0.5f).roundToInt().toFloat() else s.saturation

        // 4. Dynamics
        val leveling = if (!room) {
            (s.leveling + (voice.spread - 8f) * 3.5f - if (voice.noisy) 15f else 0f)
                .roundToInt().coerceIn(15, 82).toFloat()
        } else 0f
        val compression = if (!room) {
            (s.compression + (voice.crest - 13f) * 1.8f).roundToInt().coerceIn(20, 76).toFloat()
        } else {
            (26f + (voice.crest - 12f) * 1.2f).roundToInt().coerceIn(16, 48).toFloat()
        }

        val reverb = if (voice.noisy && !room) (s.reverb * 0.72f).roundToInt().toFloat() else s.reverb
        val delay = if (voice.noisy && !room) (s.delay * 0.75f).roundToInt().toFloat() else s.delay
        val doubler = if (voice.noisy && !room) (s.doubler * 0.75f).roundToInt().toFloat() else s.doubler

        s = s.copy(
            inputGain = inputGain,
            hum = voice.hum,
            highpass = highpass,
            gate = gate,
            mudCut = mudCut,
            deess = deess,
            warmth = warmth,
            clarity = clarity,
            air = air,
            saturation = saturation,
            leveling = leveling,
            compression = compression,
            reverb = reverb,
            delay = delay,
            doubler = doubler,
        )

        // 5. Commercial Vocal-to-Backing Balance & Loudness Calibration
        if (!room && music.active > -52f) {
            val overlapBacking = measureOverlapBacking(voice, music, syncOffsetMs)
            val musicVol = heldMusic ?: (fromDb(-16.5f - music.active).coerceIn(0.35f, 1.9f) * 100f).roundToInt() / 100f
            val styleLeadDb = when (style) {
                VocalStyle.StudioPop -> 2.5f
                VocalStyle.SmoothBallad -> 2.1f
                VocalStyle.WarmRnB -> 1.9f
                VocalStyle.Natural -> 1.5f
                VocalStyle.LiveConcert -> 2.3f
                VocalStyle.Raw -> 0f
            }
            val bedAtVocalDb = overlapBacking + toDb(musicVol)
            val postFxVocalDb = voice.active + toDb(s.inputGain) + s.compression * 0.033f
            val desiredVocalDb = (bedAtVocalDb + styleLeadDb).coerceIn(-26.0f, -11.0f)
            val vocalVol = heldVoice ?: (fromDb(desiredVocalDb - postFxVocalDb).coerceIn(0.35f, 2.5f) * 100f).roundToInt() / 100f

            val densityDelta = bedAtVocalDb - (postFxVocalDb + toDb(vocalVol))
            val pocket = if (musicVol > 0f) (s.pocket + densityDelta * 4f).roundToInt().coerceIn(30, 88).toFloat() else 0f
            val ducking = if (musicVol > 0f) (s.ducking + densityDelta * 4.5f).roundToInt().coerceIn(18, 78).toFloat() else 0f

            val vocalLin = vocalVol * fromDb(postFxVocalDb)
            val duckedBedLin = musicVol * fromDb(overlapBacking - 2.6f * (ducking / 100f))
            val combinedRms = hypot(vocalLin, duckedBedLin)
            val glueBoost = fromDb(s.masterGlue * 0.018f)
            val output = ((fromDb(-14.2f) / max(combinedRms * glueBoost, 1e-4f)).coerceIn(0.55f, 1.8f) * 100f).roundToInt() / 100f

            s = s.copy(
                musicVolume = musicVol,
                vocalVolume = vocalVol,
                pocket = pocket,
                ducking = ducking,
                output = output,
            )
        } else {
            val vocalVol = heldVoice ?: 1.0f
            val postFxDb = targetInputDb + s.compression * 0.035f + s.masterGlue * 0.018f
            val output = ((fromDb(-14.5f) / max(fromDb(postFxDb), 1e-4f)).coerceIn(0.65f, 1.35f) * 100f).roundToInt() / 100f
            s = s.copy(vocalVolume = vocalVol, output = output)
        }

        return s
    }
}

internal suspend fun analyze(take: RecordedTake) = StudioAnalysis(
    measureStem(take.vocalPcmFile, take.vocalSampleRate, 1, take.durationMs, true),
    measureStem(take.backingPcmFile, take.backingSampleRate, take.backingChannels.coerceIn(1, 2), take.durationMs, false),
    estimateVocalSync(take),
)
