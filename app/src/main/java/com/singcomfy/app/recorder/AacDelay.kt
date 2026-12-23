package com.singcomfy.app.recorder

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteOrder
import kotlin.math.abs

// AAC-LC encoders can prepend whole access units even when output PTS starts at zero.
// Probe the codec once per process with a known impulse. Never infer this from a singer.
internal object AacDelay {
    private const val FRAMES = 1024
    private const val IMPULSE = FRAMES * 3 + 256
    private val measured = mutableMapOf<String, Int>()

    @Synchronized
    fun packets(codec: String, format: MediaFormat): Int = measured.getOrPut(codec) {
        val encoded = mutableListOf<ByteArray>()
        val encoder = MediaCodec.createByCodecName(codec)
        val decoderFormat = try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val pcm = List(8) { n ->
                java.nio.ByteBuffer.allocate(FRAMES * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                    if (n == IMPULSE / FRAMES) putInt(IMPULSE % FRAMES * 4, 0x60006000)
                }.array()
            }
            process(encoder, pcm) { encoded.add(it) }
            encoder.outputFormat
        } finally { encoder.release() }

        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        var index = 0
        var peak = 0
        var position = 0
        try {
            decoder.configure(decoderFormat, null, null, 0)
            process(decoder, encoded) { bytes ->
                val samples = java.nio.ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (samples.hasRemaining()) {
                    val amplitude = abs(samples.get().toInt())
                    if (amplitude > peak) {
                        position = index / 2
                        peak = amplitude
                    }
                    index++
                }
            }
        } finally { decoder.release() }
        check(peak > 0) { "AAC timing probe produced no audio" }
        ((position - IMPULSE + FRAMES / 2) / FRAMES).coerceAtLeast(0)
    }

    private fun process(codec: MediaCodec, chunks: List<ByteArray>, consume: (ByteArray) -> Unit) {
        codec.start()
        val info = MediaCodec.BufferInfo()
        var sent = 0
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (sent <= chunks.size) {
                val slot = codec.dequeueInputBuffer(1000)
                if (slot >= 0) {
                    val data = chunks.getOrNull(sent)
                    if (data != null) codec.getInputBuffer(slot)!!.put(data)
                    codec.queueInputBuffer(slot, 0, data?.size ?: 0, sent * FRAMES * 1_000_000L / AudioStemMixer.OUT_SAMPLE_RATE,
                        if (data == null) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    sent++
                }
            }
            val slot = codec.dequeueOutputBuffer(info, 1000)
            if (slot < 0) continue
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val bytes = ByteArray(info.size)
                codec.getOutputBuffer(slot)!!.get(bytes)
                consume(bytes)
            }
            codec.releaseOutputBuffer(slot, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
        error("AAC timing probe timed out")
    }
}
