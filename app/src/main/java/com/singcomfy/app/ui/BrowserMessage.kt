package com.singcomfy.app.ui

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/** The current page is still untrusted, even when it holds the correct message port. */
internal sealed interface BrowserMessage {
    data class Playback(
        val playing: Boolean, val hasMedia: Boolean, val current: Double, val duration: Double, val mode: String,
    ) : BrowserMessage
    data class Crop(val x: Float, val y: Float, val right: Float, val bottom: Float) : BrowserMessage
    data object ClearCrop : BrowserMessage
    class Audio(val rate: Int, val samples: ShortArray, val firstFrameMs: Double) : BrowserMessage

    companion object {
        // The worklet and the ScriptProcessor fallback both send 2048 stereo 16-bit frames.
        private const val BLOCK_BYTES = 2048 * 2 * 2
        private const val BASE64_LENGTH = ((BLOCK_BYTES + 2) / 3) * 4
        private val modes = setOf("idle", "loading", "worklet", "fallback", "unsupported", "web_basic", "cors_unsupported")

        fun parse(raw: String, recording: Boolean, nowMs: Long = System.currentTimeMillis()): BrowserMessage? {
            // This protocol has no arrays or free text. Reject excess nesting before JSON decoding.
            if (raw.length > (if (recording) BASE64_LENGTH + 256 else 512) ||
                '[' in raw || raw.count { it == '{' } > 2
            ) return null
            val data = try {
                JSONObject(raw)
            } catch (_: JSONException) {
                return null
            }
            return when (data.opt("type")) {
                "state" -> {
                    val playing = data.opt("playing") as? Boolean ?: return null
                    val hasMedia = data.opt("hasMedia") as? Boolean ?: return null
                    if (playing && !hasMedia) return null
                    val time = data.number("currentTime", 0.0..1e12) ?: return null
                    val duration = data.number("duration", 0.0..1e12) ?: return null
                    val mode = (data.opt("dspMode") as? String)?.takeIf { it in modes } ?: return null
                    Playback(playing, hasMedia, time, duration, mode)
                }
                "recordRect" -> {
                    if (!recording) return null
                    if (data.has("rect") && data.isNull("rect")) return ClearCrop
                    val rect = data.optJSONObject("rect") ?: return null
                    val x = rect.number("x", 0.0..1.0) ?: return null
                    val y = rect.number("y", 0.0..1.0) ?: return null
                    val w = rect.number("width", 0.0..1.0) ?: return null
                    val h = rect.number("height", 0.0..1.0) ?: return null
                    if (w <= 0.02 || h <= 0.02 || x + w > 1.0 || y + h > 1.0) return null
                    Crop(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
                }
                "recordAudio" -> {
                    if (!recording) return null
                    val rate = data.number("sampleRate", 8000.0..192000.0) ?: return null
                    if (rate != rate.toInt().toDouble()) return null
                    val start = data.number("firstFrameMs", (nowMs - 10000.0)..(nowMs + 1000.0)) ?: return null
                    val encoded = data.opt("pcm16") as? String ?: return null
                    if (encoded.length != BASE64_LENGTH) return null
                    val bytes = try {
                        Base64.getDecoder().decode(encoded)
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                    if (bytes.size != BLOCK_BYTES) return null
                    val samples = ShortArray(BLOCK_BYTES / 2)
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                    Audio(rate.toInt(), samples, start)
                }
                else -> null
            }
        }

        private fun JSONObject.number(key: String, range: ClosedFloatingPointRange<Double>) =
            (opt(key) as? Number)?.toDouble()?.takeIf { it in range }
    }
}
