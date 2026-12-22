package com.singcomfy.app.recorder

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val VOCAL_SYNC_LIMIT_MS = 1500

// Look for the same audio leaking into the mic, never for the singer following a beat.
// Reading only seven short windows bounds memory independently of the song length.
internal suspend fun estimateVocalSync(take: RecordedTake): Int? {
    val vocal = take.vocalPcmFile ?: return null
    val backing = take.backingPcmFile ?: return null
    if (take.listeningMode != ListeningMode.HEADPHONES || take.durationMs < 6000 ||
        take.vocalSampleRate < 1000 || take.backingSampleRate < 1000) return null
    val radius = VOCAL_SYNC_LIMIT_MS
    val width = 600
    val span = take.durationMs - 2 * radius - width - 1
    val matches = mutableListOf<Int>()
    RandomAccessFile(vocal, "r").use { mic ->
        RandomAccessFile(backing, "r").use { music ->
            for (i in 0..6) {
                currentCoroutineContext().ensureActive()
                val start = span * i / 6
                val v = mic.window(start, width + radius * 2, take.vocalSampleRate, 1) ?: continue
                val m = music.window(start + radius, width, take.backingSampleRate, take.backingChannels) ?: continue
                val energy = m.sumOf { (it * it).toDouble() }
                if (energy < 1e-6) continue
                val scores = DoubleArray(radius * 2 + 1)
                var peak = 0
                for (k in scores.indices) {
                    var dot = 0.0
                    var power = 0.0
                    for (j in m.indices) {
                        val x = v[k + j]
                        power += x * x
                        dot += x * m[j]
                    }
                    if (power > 1e-6) scores[k] = abs(dot) / sqrt(energy * power)
                    if (scores[k] > scores[peak]) peak = k
                }
                if (scores[peak] < .35 || scores.indices.any { abs(it - peak) > 5 && scores[it] > scores[peak] * .8 }) continue
                matches += radius - peak
            }
        }
    }
    if (matches.size < 3) return null
    val median = matches.sorted()[matches.size / 2]
    return median.takeIf { matches.all { abs(it - median) <= 5 } }
}

// Average each millisecond across channels, then difference to suppress DC and low hum.
private fun RandomAccessFile.window(startMs: Long, width: Int, rate: Int, channels: Int): FloatArray? {
    val first = startMs * rate / 1000
    val frames = ((startMs + width + 1) * rate / 1000 - first).toInt()
    val bytes = ByteArray(frames * channels * 2)
    seek(first * channels * 2)
    if (length() - filePointer < bytes.size) return null
    readFully(bytes)
    val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val result = FloatArray(width)
    var last = 0f
    for (i in 0..width) {
        val end = ((startMs + i + 1) * rate / 1000 - first).toInt() * channels
        val count = end - pcm.position()
        var sum = 0f
        repeat(count) { sum += pcm.get() }
        val avg = sum / (32768f * count)
        if (i > 0) result[i - 1] = avg - last
        last = avg
    }
    return result
}
