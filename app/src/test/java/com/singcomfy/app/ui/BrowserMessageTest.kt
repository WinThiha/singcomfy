package com.singcomfy.app.ui

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrowserMessageTest {
    private val now = 50000L

    private fun decode(data: JSONObject, recording: Boolean = true) =
        BrowserMessage.parse(data.toString(), recording, now)

    @Test fun playbackOnlyAcceptsTypedFiniteState() {
        val state = JSONObject("""{"type":"state","playing":true,"hasMedia":true,"currentTime":3.25,"duration":23,"dspMode":"worklet"}""")
        assertEquals(BrowserMessage.Playback(true, true, 3.25, 23.0, "worklet"), decode(state, false))
        for ((key, invalid) in listOf("playing" to "true", "hasMedia" to false, "dspMode" to "unknown",
            "duration" to -1, "currentTime" to "NaN", "currentTime" to 1e24)
        ) {
            assertNull(decode(JSONObject(state.toString()).put(key, invalid)))
        }
        assertNull(BrowserMessage.parse("[".repeat(10000), true))
        assertNull(BrowserMessage.parse("""{"type":"togglePlay"}""", true))
        assertNull(BrowserMessage.parse("invalid", true))
    }

    @Test fun cropIsConfinedToThePlayerAndOnlyAcceptedDuringCapture() {
        val rect = JSONObject("""{"x":0.5,"y":0,"width":0.5,"height":0.75}""")
        val data = JSONObject().put("type", "recordRect").put("rect", rect)
        assertEquals(BrowserMessage.Crop(0.5f, 0f, 1f, 0.75f), decode(data))
        assertNull(decode(data, false))
        for ((key, value) in listOf("x" to -1.0, "y" to 0.9, "width" to 0.75, "height" to 0.0)) {
            data.put("rect", JSONObject(rect.toString()).put(key, value))
            assertNull(decode(data))
        }
        assertEquals(BrowserMessage.ClearCrop, decode(data.put("rect", JSONObject.NULL)))
    }

    @Test fun audioRequiresACompleteTimedStereoBlockAndAnActiveTap() {
        val bytes = ByteArray(8192).apply { this[0] = 1; this[1] = 2 }
        val encoded = Base64.getEncoder().encodeToString(bytes)
        val block = JSONObject().put("type", "recordAudio").put("sampleRate", 48000)
            .put("firstFrameMs", now - 0.25).put("pcm16", encoded)
        val audio = decode(block) as BrowserMessage.Audio
        assertEquals(4096, audio.samples.size)
        assertEquals(513, audio.samples[0].toInt())
        assertEquals(49999.75, audio.firstFrameMs, 0.0)
        assertNull(decode(block, false))
        for ((key, invalid) in listOf("sampleRate" to 0, "sampleRate" to 88200.25,
            "firstFrameMs" to now - 10001, "firstFrameMs" to now + 1001, "pcm16" to "X",
            "pcm16" to encoded.repeat(2), "pcm16" to encoded.replaceFirst('A', '!'),
            "pcm16" to Base64.getEncoder().encodeToString(bytes.copyOf(8191)))
        ) {
            assertNull(decode(JSONObject(block.toString()).put(key, invalid)))
        }
    }
}
