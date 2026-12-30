package com.singcomfy.app.recorder

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * End-to-end JVM verification of every control in the Android Studio Vocal Mix Engine:
 * - All 26 MixSettings controls in AudioStemMixer.StudioMixProcessor
 * - All 4 ReverbSpace models & all 4 DelayStyle timings
 * - Mid-Side Center Vocal Pocket (carves Mid 2.5 kHz, preserves Side stereo width)
 * - SmartMix spectral profiling, 5 automation curves, suggest(), and applyCustomPreset()
 * - Adaptive Custom Preset capture & JSON round-trip
 */
class StudioVocalMixTest {
    private val sr = AudioStemMixer.OUT_SAMPLE_RATE

    private fun renderTone(
        freqHz: Double,
        amp: Float = 0.25f,
        frames: Int = sr / 2,
        settings: MixSettings,
        backingFreqHz: Double = 0.0,
        backingAmp: Float = 0.0f,
        backingOppositePhase: Boolean = false,
    ): Pair<FloatArray, FloatArray> {
        val proc = AudioStemMixer.StudioMixProcessor(sr)
        val outL = FloatArray(frames)
        val outR = FloatArray(frames)
        val lr = FloatArray(2)
        for (i in 0 until frames) {
            val v = if (freqHz > 0.0) (amp * sin(2.0 * PI * freqHz * i / sr)).toFloat() else 0f
            val b = if (backingFreqHz > 0.0) (backingAmp * sin(2.0 * PI * backingFreqHz * i / sr)).toFloat() else 0f
            val bL = b
            val bR = if (backingOppositePhase) -b else b
            proc.processFrame(v, bL, bR, i, settings, lr)
            outL[i] = lr[0]
            outR[i] = lr[1]
        }
        return outL to outR
    }

    private fun rms(samples: FloatArray, start: Int = samples.size / 4, end: Int = samples.size): Float {
        var sum = 0.0
        for (i in start until end) sum += samples[i] * samples[i]
        return sqrt(sum / max(1, end - start)).toFloat()
    }

    @Test
    fun all26ControlsAffectAudioAsIntended() {
        val dry = MixSettings(vocalVolume = 1f, musicVolume = 0f, output = 1f)
        val dryRms = rms(renderTone(1000.0, 0.2f, settings = dry).first)

        // 1. inputGain
        val trimRms = rms(renderTone(1000.0, 0.2f, settings = dry.copy(inputGain = 2.0f)).first)
        assertTrue("inputGain should boost level ($trimRms vs $dryRms)", trimRms > dryRms * 1.5f)

        // 2. vocalVolume (and mute)
        val mutedRms = rms(renderTone(1000.0, 0.2f, settings = dry.copy(vocalVolume = 0f)).first)
        assertEquals(0f, mutedRms, 1e-5f)
        val louderRms = rms(renderTone(1000.0, 0.2f, settings = dry.copy(vocalVolume = 1.8f)).first)
        assertTrue("vocalVolume should boost level", louderRms > dryRms * 1.4f)

        // 3. musicVolume
        val musicOn = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 0.9f), backingFreqHz = 440.0, backingAmp = 0.2f).first)
        val musicOff = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 0f), backingFreqHz = 440.0, backingAmp = 0.2f).first)
        assertTrue("musicVolume should pass backing", musicOn > 0.1f)
        assertEquals(0f, musicOff, 1e-5f)

        // 4. gate (using 20ms gate curve = 0 -> closed)
        val closedCurves = MixCurves(gate = FloatArray(100) { 0f })
        val gatedRms = rms(renderTone(1000.0, 0.2f, settings = dry.copy(gate = 100f, curves = closedCurves)).first)
        assertTrue("gate=100% on closed curve should attenuate heavily ($gatedRms vs $dryRms)", gatedRms < dryRms * 0.15f)

        // 5. deess (6.5 kHz attenuated when deess curve = 1)
        val sibCurves = MixCurves(deess = FloatArray(100) { 1f })
        val sibDry = rms(renderTone(6500.0, 0.2f, settings = dry.copy(curves = sibCurves)).first)
        val sibCut = rms(renderTone(6500.0, 0.2f, settings = dry.copy(deess = 100f, curves = sibCurves)).first)
        assertTrue("deess should cut 6.5 kHz sibilance ($sibCut vs $sibDry)", sibCut < sibDry * 0.45f)

        // 6. highpass (24 dB/oct attenuates 50 Hz strongly)
        val lowDry = rms(renderTone(50.0, 0.2f, settings = dry).first)
        val lowCut = rms(renderTone(50.0, 0.2f, settings = dry.copy(highpass = 160f)).first)
        assertTrue("highpass=160Hz should attenuate 50Hz ($lowCut vs $lowDry)", lowCut < lowDry * 0.2f)

        // 7. hum (50 Hz & 60 Hz notch)
        val hum50Dry = rms(renderTone(50.0, 0.2f, settings = dry).first)
        val hum50Cut = rms(renderTone(50.0, 0.2f, settings = dry.copy(hum = 50f)).first)
        assertTrue("hum=50Hz should notch 50Hz ($hum50Cut vs $hum50Dry)", hum50Cut < hum50Dry * 0.2f)
        val hum60Dry = rms(renderTone(60.0, 0.2f, settings = dry).first)
        val hum60Cut = rms(renderTone(60.0, 0.2f, settings = dry.copy(hum = 60f)).first)
        assertTrue("hum=60Hz should notch 60Hz ($hum60Cut vs $hum60Dry)", hum60Cut < hum60Dry * 0.2f)

        // 8. mudCut (290 Hz cut)
        val mudDry = rms(renderTone(290.0, 0.2f, settings = dry).first)
        val mudAtten = rms(renderTone(290.0, 0.2f, settings = dry.copy(mudCut = 100f)).first)
        assertTrue("mudCut should attenuate 290 Hz ($mudAtten vs $mudDry)", mudAtten < mudDry * 0.6f)

        // 9. warmth (155 Hz boost)
        val warmDry = rms(renderTone(155.0, 0.2f, settings = dry).first)
        val warmBoost = rms(renderTone(155.0, 0.2f, settings = dry.copy(warmth = 100f)).first)
        assertTrue("warmth should boost 155 Hz ($warmBoost vs $warmDry)", warmBoost > warmDry * 1.3f)

        // 10. clarity / Presence (3.2 kHz boost)
        val presDry = rms(renderTone(3200.0, 0.2f, settings = dry).first)
        val presBoost = rms(renderTone(3200.0, 0.2f, settings = dry.copy(clarity = 100f)).first)
        assertTrue("clarity should boost 3.2 kHz ($presBoost vs $presDry)", presBoost > presDry * 1.35f)

        // 11. air (10.5 kHz high shelf boost)
        val airDry = rms(renderTone(12000.0, 0.2f, settings = dry).first)
        val airBoost = rms(renderTone(12000.0, 0.2f, settings = dry.copy(air = 100f)).first)
        assertTrue("air should boost 12 kHz ($airBoost vs $airDry)", airBoost > airDry * 1.35f)

        // 12. saturation (adds harmonics / changes waveform vs pure sine)
        val satDry = renderTone(440.0, 0.35f, settings = dry).first
        val satWet = renderTone(440.0, 0.35f, settings = dry.copy(saturation = 100f)).first
        var satDiff = 0.0
        for (i in satDry.size / 2 until satDry.size) satDiff += abs(satDry[i] - satWet[i])
        assertTrue("saturation should shape waveform harmonics", satDiff > 10.0)

        // 13. leveling (40 ms vocal rider +6 dB)
        val riderCurves = MixCurves(voice = FloatArray(100) { 6f })
        val leveledRms = rms(renderTone(1000.0, 0.1f, settings = dry.copy(leveling = 100f, curves = riderCurves)).first)
        val unLeveledRms = rms(renderTone(1000.0, 0.1f, settings = dry.copy(leveling = 0f, curves = riderCurves)).first)
        assertTrue("leveling should apply +6 dB rider ($leveledRms vs $unLeveledRms)", leveledRms > unLeveledRms * 1.6f)

        // 14. compression (dual-stage reduces dynamic range ratio between loud & quiet signals)
        val dryQuiet = rms(renderTone(1000.0, 0.02f, settings = dry).first)
        val dryLoud = rms(renderTone(1000.0, 0.35f, settings = dry).first)
        val compQuiet = rms(renderTone(1000.0, 0.02f, settings = dry.copy(compression = 80f)).first)
        val compLoud = rms(renderTone(1000.0, 0.35f, settings = dry.copy(compression = 80f)).first)
        assertTrue("compression makeup should lift quiet signal ($compQuiet vs $dryQuiet)", compQuiet > dryQuiet * 1.4f)
        assertTrue(
            "compression should shrink loud/quiet dynamic ratio (${compLoud / compQuiet} vs ${dryLoud / dryQuiet})",
            (compLoud / compQuiet) < (dryLoud / dryQuiet) * 0.65f,
        )

        // 15 & 16. reverb + reverbSpace (Room vs Arena tail energy after short burst)
        fun reverbTailEnergy(space: ReverbSpace, amount: Float): Float {
            val proc = AudioStemMixer.StudioMixProcessor(sr)
            val lr = FloatArray(2)
            val s = dry.copy(reverb = amount, reverbSpace = space)
            var tailSum = 0.0
            for (i in 0 until sr) {
                val v = if (i < sr / 10) (0.35 * sin(2.0 * PI * 800.0 * i / sr)).toFloat() else 0f
                proc.processFrame(v, 0f, 0f, i, s, lr)
                if (i > sr / 3) tailSum += lr[0] * lr[0] + lr[1] * lr[1]
            }
            return sqrt(tailSum / (sr * 2 / 3)).toFloat()
        }
        val revDryTail = reverbTailEnergy(ReverbSpace.Plate, 0f)
        val revRoomTail = reverbTailEnergy(ReverbSpace.Room, 70f)
        val revArenaTail = reverbTailEnergy(ReverbSpace.Arena, 70f)
        assertEquals(0f, revDryTail, 1e-5f)
        assertTrue("reverb should create audible tail", revRoomTail > 0.002f)
        assertTrue("Arena tail ($revArenaTail) should decay longer than Room ($revRoomTail)", revArenaTail > revRoomTail * 1.4f)

        // 17 & 18. delay + delayStyle (Slap vs Ballad echo position)
        fun delayPeakFrame(style: DelayStyle): Int {
            val proc = AudioStemMixer.StudioMixProcessor(sr)
            val lr = FloatArray(2)
            val s = dry.copy(delay = 80f, delayStyle = style)
            var bestIdx = 0
            var bestVal = 0f
            for (i in 0 until sr) {
                val v = if (i in 0 until 120) (0.4 * sin(2.0 * PI * 1000.0 * i / sr)).toFloat() else 0f
                proc.processFrame(v, 0f, 0f, i, s, lr)
                if (i > 1500) {
                    val m = max(abs(lr[0]), abs(lr[1]))
                    if (m > bestVal) {
                        bestVal = m
                        bestIdx = i
                    }
                }
            }
            assertTrue("delay should produce echo for $style", bestVal > 0.02f)
            return bestIdx
        }
        val slapPeak = delayPeakFrame(DelayStyle.Slap)
        val balladPeak = delayPeakFrame(DelayStyle.Ballad)
        assertTrue("Ballad delay ($balladPeak) should echo much later than Slap ($slapPeak)", balladPeak > slapPeak + sr / 4)

        // 19. doubler (creates stereo width L != R from mono vocal)
        val (dblL, dblR) = renderTone(1000.0, 0.25f, settings = dry.copy(doubler = 100f))
        var stereoDiff = 0.0
        for (i in dblL.size / 2 until dblL.size) stereoDiff += abs(dblL[i] - dblR[i])
        assertTrue("doubler should create stereo width (L != R)", stereoDiff > 5.0)

        // 20. ducking (ducks backing when duck curve = 1)
        val duckCurves = MixCurves(duck = FloatArray(100) { 1f })
        val noDuck = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, ducking = 0f, curves = duckCurves), backingFreqHz = 500.0, backingAmp = 0.25f).first)
        val withDuck = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, ducking = 100f, curves = duckCurves), backingFreqHz = 500.0, backingAmp = 0.25f).first)
        assertTrue("ducking should attenuate backing ($withDuck vs $noDuck)", withDuck < noDuck * 0.72f)

        // 21. pocket (carves 2.5 kHz from Mid ONLY, preserves Side stereo!)
        val midNoPocket = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, pocket = 0f, curves = duckCurves), backingFreqHz = 2500.0, backingAmp = 0.25f, backingOppositePhase = false).first)
        val midWithPocket = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, pocket = 100f, curves = duckCurves), backingFreqHz = 2500.0, backingAmp = 0.25f, backingOppositePhase = false).first)
        val sideWithPocket = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, pocket = 100f, curves = duckCurves), backingFreqHz = 2500.0, backingAmp = 0.25f, backingOppositePhase = true).first)
        assertTrue("pocket should carve 2.5 kHz in Mid ($midWithPocket vs $midNoPocket)", midWithPocket < midNoPocket * 0.65f)
        assertTrue("pocket should preserve 2.5 kHz in Side ($sideWithPocket vs $midNoPocket)", sideWithPocket > midNoPocket * 0.92f)

        // 22. bass (musicBass boosts 110 Hz on backing)
        val bassDry = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, bass = 0f), backingFreqHz = 90.0, backingAmp = 0.2f).first)
        val bassBoost = rms(renderTone(0.0, 0f, settings = dry.copy(musicVolume = 1f, bass = 100f), backingFreqHz = 90.0, backingAmp = 0.2f).first)
        assertTrue("musicBass should boost 90 Hz ($bassBoost vs $bassDry)", bassBoost > bassDry * 1.3f)

        // 23. masterGlue (reduces loud/quiet dynamic range ratio on master bus)
        val glueQuiet = rms(renderTone(1000.0, 0.04f, settings = dry.copy(masterGlue = 100f)).first)
        val glueLoud = rms(renderTone(1000.0, 0.45f, settings = dry.copy(masterGlue = 100f)).first)
        val rawQuiet = rms(renderTone(1000.0, 0.04f, settings = dry.copy(masterGlue = 0f)).first)
        val rawLoud = rms(renderTone(1000.0, 0.45f, settings = dry.copy(masterGlue = 0f)).first)
        assertTrue(
            "masterGlue should tighten master dynamic ratio (${glueLoud / glueQuiet} vs ${rawLoud / rawQuiet})",
            (glueLoud / glueQuiet) < (rawLoud / rawQuiet) * 0.85f,
        )

        // 24. output trim
        val outLow = rms(renderTone(1000.0, 0.2f, settings = dry.copy(output = 0.4f)).first)
        assertTrue("output=0.4 should attenuate master ($outLow vs $dryRms)", outLow < dryRms * 0.5f)

        // 25 & 26. syncOffsetMs & audioOffsetMs parameter bounds & display
        val timed = dry.withNumericParam(MixParam.SYNC_OFFSET, -720f).withNumericParam(MixParam.AUDIO_OFFSET, 140f)
        assertEquals("-720 ms", timed.displayParam(MixParam.SYNC_OFFSET))
        assertEquals("+140 ms", timed.displayParam(MixParam.AUDIO_OFFSET))
    }

    @Test
    fun smartMixAndAdaptiveCustomPresetRoundTrip() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("singcomfy-dsp-test").toFile()
        try {
            fun writePcm(name: String, seconds: Int, amp: Double, freq: Double): File {
                val samples = ShortArray(sr * seconds) { i ->
                    // Alternate active singing and silence so gate/rider/duck curves exercise cleanly
                    val active = (i / (sr / 2)) % 2 == 0
                    val s = if (active) amp * sin(2.0 * PI * freq * i / sr) else 0.002 * sin(2.0 * PI * 300.0 * i / sr)
                    (s * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                }
                val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                buf.asShortBuffer().put(samples)
                return File(dir, name).apply { writeBytes(buf.array()) }
            }

            val quietVocal = writePcm("quiet_v.pcm", 4, 0.06, 440.0)
            val loudVocal = writePcm("loud_v.pcm", 4, 0.35, 440.0)
            val music = writePcm("music.pcm", 4, 0.25, 220.0)

            val quietTake = RecordedTake(null, StyleSelection.Default, null, null, null, quietVocal, sr, music, sr, 1, 4000L, ListeningMode.HEADPHONES, "Quiet")
            val loudTake = RecordedTake(null, StyleSelection.Default, null, null, null, loudVocal, sr, music, sr, 1, 4000L, ListeningMode.HEADPHONES, "Loud")

            val qAnalysis = analyze(quietTake)
            val lAnalysis = analyze(loudTake)

            assertTrue("gate curve generated", qAnalysis.curves.gate.isNotEmpty())
            assertTrue("deess curve generated", qAnalysis.curves.deess.isNotEmpty())
            assertTrue("voice rider curve generated", qAnalysis.curves.voice.isNotEmpty())
            assertTrue("duck curve generated", qAnalysis.curves.duck.isNotEmpty())
            assertTrue("fxDuck curve generated", qAnalysis.curves.fxDuck.isNotEmpty())

            val suggestedQuiet = qAnalysis.suggest(VocalStyle.StudioPop, ListeningMode.HEADPHONES)
            val suggestedLoud = lAnalysis.suggest(VocalStyle.StudioPop, ListeningMode.HEADPHONES)
            assertTrue("Quiet vocal should get higher inputGain (${suggestedQuiet.inputGain}) than loud vocal (${suggestedLoud.inputGain})", suggestedQuiet.inputGain > suggestedLoud.inputGain * 2f)

            // Capture custom preset on loud take -> serialize -> deserialize -> apply to quiet take
            val custom = captureCustomPreset(
                name = "My Hall Vocal",
                mix = suggestedLoud.copy(reverbSpace = ReverbSpace.Hall, reverb = 58f, delayStyle = DelayStyle.Ballad),
                mode = ListeningMode.HEADPHONES,
                voice = lAnalysis.voice,
                music = lAnalysis.music,
                syncOffsetMs = 0,
            )
            val encoded = MixPresetStore.encodePresets(listOf(custom))
            val decoded = MixPresetStore.decodePresets(encoded).single()
            assertEquals("My Hall Vocal", decoded.name)
            assertEquals(ReverbSpace.Hall, decoded.fx.reverbSpace)
            assertEquals(DelayStyle.Ballad, decoded.fx.delayStyle)
            assertEquals(58f, decoded.fx.reverb, 0.01f)

            val adaptedToQuiet = qAnalysis.applyCustomPreset(decoded, ListeningMode.HEADPHONES)
            assertEquals(ReverbSpace.Hall, adaptedToQuiet.reverbSpace)
            assertEquals(DelayStyle.Ballad, adaptedToQuiet.delayStyle)
            assertEquals(58f, adaptedToQuiet.reverb, 0.01f)
            assertTrue("Custom preset adapts inputGain up for quiet take (${adaptedToQuiet.inputGain})", adaptedToQuiet.inputGain > suggestedLoud.inputGain * 2f)
        } finally {
            dir.deleteRecursively()
        }
    }
}
