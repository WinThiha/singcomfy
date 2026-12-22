package com.singcomfy.app.recorder

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private fun db(gain: Float) = 20f * log10(max(.00001f, gain))
private fun gain(db: Float) = 10f.pow(db / 20f)
fun voiceLabel(volume: Float): String {
    if (volume <= 0.0001f) return "Muted"
    val v = (200f * log10(volume)).roundToInt() / 10f
    return (if (v > 0f) "+" else "") + "%.1f dB".format(v)
}

// Retain only 50 ms measurements, never the full multi-minute recording.
internal class StemLevels(
    val wave: FloatArray,
    val levels: FloatArray, val peaks: FloatArray, val brightness: Float,
    val rumble: Boolean, val heavy: Boolean, val clipped: Boolean, val hum: Float,
    noisyBlocks: List<Float>,
    mic: Boolean,
) {
    private val sorted = levels.sorted()
    private val floor = sorted.percentile(.1f)
    val gate = max(-50f, min(floor + 8, sorted.percentile(.95f) - 18))
    private val voiced = sorted.filter { it > gate }
    val active = voiced.percentile(.8f)
    val spread = active - voiced.percentile(.2f)
    val crest = db(peaks.maxOrNull() ?: 0f) - active
    val noisy = levels.size >= 40 && floor > -44 && noisyBlocks.count { it <= floor + 3 } >= levels.size * .08
    val warnings: List<String> = buildList {
        if (mic && clipped) add("Possible mic clipping. Lower the input level before your next take.")
        if (mic && noisy) add("Quiet sections are loud. Check for background noise or speaker bleed.")
        if (mic && active <= -50f) add("No clear microphone signal detected.")
    }

    fun automation(): MixCurves {
        val voice = FloatArray((levels.size + 9) / 10) { i ->
            val phrase = levels.slice(i * 10 until min(levels.size, i * 10 + 10)).filter { it > gate }.sorted()
            if (phrase.size < 4) 0f else (active - phrase.percentile(.7f)).coerceIn(-5f, if (noisy || clipped) 0f else 6f)
        }
        val duck = FloatArray((levels.size + 3) / 4)
        val threshold = maxOf(gate, active - 19, if (noisy) floor + 7 else -50f)
        for (i in duck.indices) {
            val sung = levels.slice(i * 4 until min(levels.size, i * 4 + 4)).filter { it > threshold }
            if (sung.size < 2) continue
            val amount = (.75f + (active - sung.max()) / 32).coerceIn(.45f, 1f)
            for (j in max(0, i - 1)..min(duck.lastIndex, i + 7)) {
                val weight = if (j < i) .45f else if (j <= i + 3) 1f else (i + 8 - j) / 5f
                duck[j] = max(duck[j], weight * amount)
            }
        }
        return MixCurves(voice, duck)
    }
}

private fun List<Float>.percentile(p: Float) = getOrNull((size * p).toInt()) ?: -100f

private suspend fun measure(file: File?, rate: Int, channels: Int, durationMs: Long, mic: Boolean): StemLevels {
    val wave = FloatArray(180)
    val levels = mutableListOf<Float>()
    val peaks = mutableListOf<Float>()
    val noise = mutableListOf<Float>()
    var clipped = false
    var consecutive = 0
    var energy = 0.0
    var rumble = 0.0
    var body = 0.0
    var upper = 0.0
    fun alpha(hz: Int) = (1 - exp(-2 * PI * hz / rate)).toFloat()
    val low = alpha(80)
    val mid = alpha(400)
    val high = alpha(2500)
    var bass = 0f
    var warm = 0f
    var dull = 0f
    val coeff = intArrayOf(44, 50, 56, 60, 66).map { 2 * cos(2 * PI * it / rate) }
    val prev = DoubleArray(5)
    val older = DoubleArray(5)
    var fifty = 0
    var sixty = 0
    var samples = 0
    val totalExpectedFrames = ((durationMs / 1000.0) * rate).coerceAtLeast(1.0)
    var frameCursor = 0L
    if (file != null && file.exists() && rate > 0) file.inputStream().buffered().use { input ->
        val blockFrames = (rate / 20).coerceAtLeast(1)
        val bytes = ByteArray(blockFrames * channels * 2)
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (true) {
            currentCoroutineContext().ensureActive()
            val readBytes = input.read(bytes)
            val count = readBytes / 2
            if (count <= 0) break
            var sum = 0.0
            var presence = 0.0
            var peak = 0f
            for (i in 0 until count) {
                val x = pcm.getShort(i * 2) / 32768f
                peak = max(peak, abs(x))
                sum += x * x
                if (!mic) continue
                consecutive = if (abs(x) >= .999f) consecutive + 1 else 0
                if (consecutive >= 3) clipped = true
                bass += low * (x - bass)
                warm += mid * (x - warm)
                dull += high * (x - dull)
                rumble += bass * bass
                body += (warm - bass) * (warm - bass)
                presence += (x - dull) * (x - dull)
                // Compare narrow mains tones with neighboring bins in half-second windows.
                if (levels.size % 100 < 10) {
                    for (k in prev.indices) {
                        val next = x + coeff[k] * prev[k] - older[k]
                        older[k] = prev[k]
                        prev[k] = next
                    }
                    if (++samples == rate / 2) {
                        val power = DoubleArray(5) { k ->
                            (prev[k] * prev[k] + older[k] * older[k] - coeff[k] * prev[k] * older[k]) / samples / samples
                        }
                        if (power[1] > max(.000001, 6 * max(power[0], power[2]))) fifty++
                        if (power[3] > max(.000001, 6 * max(power[2], power[4]))) sixty++
                        samples = 0
                        prev.fill(0.0)
                        older.fill(0.0)
                    }
                }
            }
            val startBucket = ((frameCursor * wave.size) / totalExpectedFrames).toInt().coerceIn(0, wave.lastIndex)
            frameCursor += count / channels
            val endBucket = ((frameCursor * wave.size) / totalExpectedFrames).toInt().coerceIn(startBucket + 1, wave.size)
            for (b in startBucket until endBucket) wave[b] = max(wave[b], peak)
            upper += presence
            energy += sum
            val rms = sqrt(sum / count).toFloat()
            levels += db(rms)
            peaks += peak
            if (presence > sum * .1 && peak > rms * 2.1) noise += db(rms)
        }
    }
    val needed = max(2, ceil(levels.size / 100.0 * .65).toInt())
    return StemLevels(wave, levels.toFloatArray(), peaks.toFloatArray(), (180 * sqrt(upper / max(energy, 1e-10))).toFloat().coerceAtMost(100f),
        rumble > energy * .3, body > energy * .48, clipped, if (fifty >= needed) 50f else if (sixty >= needed) 60f else 0f, noise, mic)
}

internal class StudioAnalysis(val voice: StemLevels, val music: StemLevels, val vocalSyncMs: Int?) {
    val curves = voice.automation()

    fun suggest(style: VocalStyle, mode: ListeningMode, sync: Int, heldVoice: Float?, heldMusic: Float?): MixSettings {
        val p = style.preset(mode)
        val v = voice
        if (style == VocalStyle.Raw || v.active <= -50) return p.copy(curves = curves)
        val cap = when { v.clipped -> 1f; v.noisy -> 1.15f; p.roomMode -> 1.8f; else -> 4f }
        val vocal = heldVoice ?: (gain(-17 - v.active).coerceIn(.4f, cap) * 100f).roundToInt() / 100f
        var result = p.copy(vocalVolume = vocal, curves = curves, hum = v.hum, highpass = if (v.rumble) 105f else 75f,
            leveling = if (p.roomMode) 0f else ((v.spread - 3) * 6).coerceIn(0f, 75f).roundToInt().toFloat(),
            compression = (p.compression + (v.crest - 12) * 2).coerceIn(8f, 65f).roundToInt().toFloat(),
            clarity = (p.clarity + ((38 - v.brightness) * .4f).roundToInt() - (if (v.noisy) 8 else 0)).coerceIn(0f, 60f),
            warmth = (p.warmth + ((v.brightness - 50) / 4f).roundToInt() - (if (v.heavy) 10 else 0)).coerceIn(0f, 55f))
        if (!p.roomMode && music.active > -50 && vocal > 0) {
            val offset = (sync / 50f).roundToInt()
            val overlap = music.levels.filterIndexed { i, value -> value > music.gate && (v.levels.getOrNull(i - offset) ?: -100f) > v.gate }
            val backing = if (overlap.size >= 10) overlap.sorted().percentile(.8f) else music.active
            val bed = heldMusic ?: (gain(-16 - music.active).coerceIn(.72f, 1.2f) * 100f).roundToInt() / 100f
            val depth = if (bed == 0f) 0f else (55 + (backing + db(bed) - v.active - db(vocal)) * 7).coerceIn(20f, 100f).roundToInt().toFloat()
            val rms = hypot(vocal * gain(v.active), bed * gain(backing - .0375f * depth))
            val outTrim = ((gain(-15f) / max(rms, 1e-5f)).coerceIn(.5f, 1f) * 100f).roundToInt() / 100f
            result = result.copy(musicVolume = bed, ducking = depth, output = outTrim)
        }
        return result
    }
}

internal suspend fun analyze(take: RecordedTake) = StudioAnalysis(
    measure(take.vocalPcmFile, take.vocalSampleRate, 1, take.durationMs, true),
    measure(take.backingPcmFile, take.backingSampleRate, take.backingChannels.coerceIn(1, 2), take.durationMs, false),
    estimateVocalSync(take),
)
