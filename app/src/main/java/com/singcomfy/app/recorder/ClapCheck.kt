package com.singcomfy.app.recorder

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.core.RunningMode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.hypot

internal data class ClapResult(val title: String, val offset: Int? = null) {
    companion object {
        const val SUCCESS = "Camera checked automatically"
        val Faint = ClapResult("Clap sounds were too close to the background noise")
        val Obscured = ClapResult("Couldn’t see three matching hand contacts")
        val Inconsistent = ClapResult("Clap timings didn’t agree")
        val Unavailable = ClapResult("Hand tracking unavailable")
    }
}

private fun findClapAttacks(mic: ShortArray): MutableList<Int> {
    // Isolated attacks above the noise floor. One unusually loud clap shouldn't hide the rest.
    val peaks = (0 until mic.size / 240).map { block ->
        (0 until 240).maxOf { abs(mic[block * 240 + it].toInt()) }
    }
    if (peaks.isEmpty()) return mutableListOf()
    val attacks = mutableListOf<Int>()
    // Compare a short attack against the local background. A breath or a single
    // noisy block before contact must not disqualify an otherwise clear clap.
    for (i in 20 until peaks.size) {
        if (peaks[i] < 450 || i * 5 - (attacks.lastOrNull() ?: -500) <= 350) continue
        val floor = peaks.subList(i - 20, i).sorted()[10]
        if (peaks[i] >= floor * 4 && peaks[i] >= peaks[i - 4] * 2) attacks.add(i * 5)
    }
    return attacks
}

internal fun clapAdjustment(mic: ShortArray, gaps: List<Pair<Int, Float>>, vocal: Int): ClapResult {
    val attacks = findClapAttacks(mic)
    if (attacks.size < 3) return ClapResult.Faint

    // Count the first closed frame only, even when the palms stay together.
    val contacts = mutableListOf<Int>()
    var open: Int? = null
    var closed: Int? = null
    for ((time, gap) in gaps) {
        if (gap > 1f) {
            closed?.let { if (time - it in 25..500) contacts.add(it) }
            open = time
            closed = null
        } else if (gap <= .7f && closed == null && open != null && time - open <= 250) {
            closed = time
        }
    }
    // Match each sound and each contact at most once. Ignore unmatched noise or extra claps.
    val offsets = mutableListOf<Int>()
    for (contact in contacts) {
        val sound = attacks.minByOrNull { abs(contact - it) } ?: break
        if (abs(contact - sound) <= 300) {
            attacks.remove(sound)
            offsets.add(contact - sound)
        }
    }
    if (offsets.size < 3) return ClapResult.Obscured
    offsets.sort()
    // Allow two video frames of variation at 30 fps. Reject competing clusters.
    val groups = offsets.indices.map { i -> offsets.drop(i).takeWhile { it - offsets[i] <= 67 } }
    val best = groups.maxBy { it.size }
    if (best.size < 3 || best.size * 2 <= offsets.size ||
        groups.any { it.size == best.size && it.last() - best.first() > 67 }) return ClapResult.Inconsistent
    val offset = best[best.size / 2] - vocal
    return if (offset in -1000..1000) ClapResult(ClapResult.SUCCESS, offset) else ClapResult.Inconsistent
}

// https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task
internal suspend fun checkHands(context: Context, frames: List<Pair<Int, Bitmap>>, mic: ShortArray, vocal: Int): ClapResult {
    // Short-circuit immediately when audio lacks 3 claps, skipping MediaPipe startup entirely.
    val attacks = findClapAttacks(mic)
    if (attacks.size < 3) return ClapResult.Faint

    // Only analyze frames around detected clap peaks ([-650ms, +850ms] covers open+contact+reopen)
    // and cap cadence at ~20 fps (45 ms spacing) to dramatically speed up "Checking your timing...".
    val sampled = mutableListOf<Pair<Int, Bitmap>>()
    var lastTime = Int.MIN_VALUE
    for (item in frames) {
        val t = item.first
        if (attacks.any { t in (it - 650)..(it + 850) } && (lastTime == Int.MIN_VALUE || t - lastTime >= 45)) {
            sampled.add(item)
            lastTime = t
        }
    }
    if (sampled.isEmpty()) return ClapResult.Obscured

    val options = HandLandmarker.HandLandmarkerOptions.builder()
        .setBaseOptions(BaseOptions.builder().setModelAssetPath("vision/hand_landmarker.task").build())
        .setRunningMode(RunningMode.VIDEO).setNumHands(2).build()
    val gaps = mutableListOf<Pair<Int, Float>>()
    HandLandmarker.createFromOptions(context, options).use { detector ->
        for ((time, bitmap) in sampled) {
            currentCoroutineContext().ensureActive()
            BitmapImageBuilder(bitmap).build().use { input ->
                val hands = detector.detectForVideo(input, time.toLong()).landmarks()
                if (hands.size == 2) {
                    // Middle finger knuckles relative to the smaller palm length.
                    val a = hands[0][9]
                    val b = hands[1][9]
                    val scale = hands.minOf { hypot((it[0].x() - it[9].x()) * bitmap.width, (it[0].y() - it[9].y()) * bitmap.height) }
                    if (scale >= 10) gaps.add(time to hypot((a.x() - b.x()) * bitmap.width, (a.y() - b.y()) * bitmap.height) / scale)
                }
            }
        }
    }
    return clapAdjustment(mic, gaps, vocal)
}
