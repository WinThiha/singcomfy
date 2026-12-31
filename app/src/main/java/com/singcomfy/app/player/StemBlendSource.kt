package com.singcomfy.app.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.singcomfy.app.dsp.SavedStemMeta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.coroutines.coroutineContext

/**
 * Decodes a saved compressed AAC instrumental stem into a delay-compensated stereo 16-bit PCM
 * cache file and memory-maps it so [FxAudioProcessor] can blend original + instrumental with
 * zero allocations and sample-accurate timing on the real-time audio thread.
 */
object StemBlendSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loadJob: Job? = null

    private class ActiveStem(
        val mediaId: String,
        val sampleRate: Int,
        val totalFrames: Long,
        val map: MappedByteBuffer,
    )

    @Volatile
    private var active: ActiveStem? = null

    fun prepare(ctx: Context, meta: SavedStemMeta?) {
        loadJob?.cancel()
        loadJob = null
        if (meta == null) {
            clear()
            return
        }
        if (active?.mediaId == meta.mediaId) return
        clear()
        val appCtx = ctx.applicationContext
        loadJob = scope.launch {
            val decoded = runCatching { decodeStemToMappedPcm(appCtx, meta) }.getOrNull() ?: return@launch
            coroutineContext.ensureActive()
            active = decoded
        }
    }

    @Synchronized
    fun clear() {
        active = null
    }

    fun isActiveFor(mediaId: String?): Boolean {
        val cur = active ?: return false
        return mediaId != null && cur.mediaId == mediaId
    }

    /**
     * Blends [floats] (interleaved stereo in [-1, 1]) with the delay-aligned instrumental stem
     * starting at [startPosUs] with [playbackSampleRate]. Returns true if blended.
     */
    fun blendInto(
        mediaId: String?,
        floats: FloatArray,
        frames: Int,
        channels: Int,
        playbackSampleRate: Int,
        startPosUs: Long,
        vocalRemoval: Float,
    ): Boolean {
        val cur = active ?: return false
        if (mediaId == null || cur.mediaId != mediaId || channels < 2 || playbackSampleRate <= 0) return false
        val vocal = vocalRemoval.coerceIn(0f, 1f)
        val dry = 1f - vocal
        val stemSr = cur.sampleRate.toDouble()
        val ratio = stemSr / playbackSampleRate.toDouble()
        val startStemFrame = (startPosUs.coerceAtLeast(0L) / 1_000_000.0) * stemSr
        val maxFrame = (cur.totalFrames - 1L).coerceAtLeast(0L)
        val map = cur.map

        var idx = 0
        for (f in 0 until frames) {
            val pos = startStemFrame + f * ratio
            val f0 = pos.toLong().coerceIn(0L, maxFrame)
            val byteOffset = (f0 * 4L).toInt()
            if (byteOffset + 4 <= map.capacity()) {
                val sL = map.getShort(byteOffset) / 32768f
                val sR = map.getShort(byteOffset + 2) / 32768f
                floats[idx] = floats[idx] * dry + sL * vocal
                floats[idx + 1] = floats[idx + 1] * dry + sR * vocal
            }
            idx += channels
        }
        return true
    }

    private suspend fun decodeStemToMappedPcm(ctx: Context, meta: SavedStemMeta): ActiveStem? {
        val stemFile = File(meta.filePath)
        if (!stemFile.isFile) return null
        val extractor = MediaExtractor()
        var srcSr = meta.sampleRate
        var srcCh = 2
        var writtenFrames = 0L
        var skipFramesRemaining = meta.primingSamples.coerceAtLeast(0)

        try {
            extractor.setDataSource(stemFile.absolutePath)
            var trackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIdx = i
                    format = f
                    break
                }
            }
            if (trackIdx < 0 || format == null) return null
            extractor.selectTrack(trackIdx)
            srcSr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                val pcmFile = File.createTempFile("stem-blend-", ".pcm", ctx.cacheDir)
                RandomAccessFile(pcmFile, "rw").use { out ->
                    // Android keeps the open descriptor and its mapping alive after unlink.
                    // No decoded copy is left on disk after cancellation or process death.
                    check(pcmFile.delete()) { "Cannot unlink temporary audio" }
                    while (!outputDone) {
                        coroutineContext.ensureActive()
                        if (!inputDone) {
                            val inIdx = codec.dequeueInputBuffer(10_000)
                            if (inIdx >= 0) {
                                val inBuf = codec.getInputBuffer(inIdx)!!
                                val n = extractor.readSampleData(inBuf, 0)
                                if (n < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val fmt = codec.outputFormat
                                if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcSr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            outIdx >= 0 -> {
                                if (info.size > 0) {
                                    val outBuf = codec.getOutputBuffer(outIdx)!!.duplicate()
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    val frameBytes = srcCh.coerceAtLeast(1) * 2
                                    val frames = info.size / frameBytes
                                    val toSkip = skipFramesRemaining.coerceAtMost(frames)
                                    skipFramesRemaining -= toSkip
                                    val keep = frames - toSkip
                                    if (keep > 0) {
                                        if (srcCh == 2) {
                                            val bytes = ByteArray(keep * 4)
                                            outBuf.position(info.offset + toSkip * 4)
                                            outBuf.get(bytes)
                                            out.write(bytes)
                                        } else {
                                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                            outBuf.position(info.offset + toSkip * frameBytes)
                                            val stereo = ByteArray(keep * 4)
                                            val dst = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN)
                                            val sb = outBuf.asShortBuffer()
                                            for (f in 0 until keep) {
                                                val s0 = sb.get()
                                                val s1 = if (srcCh >= 2) sb.get() else s0
                                                for (e in 2 until srcCh) sb.get()
                                                dst.putShort(s0)
                                                dst.putShort(s1)
                                            }
                                            out.write(stereo)
                                        }
                                        writtenFrames += keep
                                    }
                                }
                                codec.releaseOutputBuffer(outIdx, false)
                                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                            }
                        }
                    }
                    if (writtenFrames <= 0L) return null
                    val map = out.channel.map(FileChannel.MapMode.READ_ONLY, 0L, out.length())
                    map.order(ByteOrder.LITTLE_ENDIAN)
                    return ActiveStem(meta.mediaId, srcSr, writtenFrames, map)
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }
}
