package com.singcomfy.app.recorder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.view.Surface
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Exports the user's chosen output mode (Split, Selfie, or Audio Visualizer / Image / Video)
 * into a 9:16 H.264 + AAC MP4.
 * - Split & Selfie: instant zero-re-encode remux with mixed stems (~1-2s).
 * - Audio Mode: fast offline hardware H.264 render with visualizer + optional uploaded image or looping video.
 */
object OutputVideoExporter {
    private const val WIDTH = VideoRecorderEngine.WIDTH
    private const val HEIGHT = VideoRecorderEngine.HEIGHT
    private const val FPS = VideoRecorderEngine.FPS
    private const val BITRATE = 3_600_000

    fun export(
        context: Context,
        take: RecordedTake,
        layout: RecorderLayout,
        mix: MixSettings,
        audioConfig: AudioOutputConfig,
        brandIcon: Bitmap?,
        outputMp4: File,
        onProgress: (Float) -> Unit = {},
    ) {
        when (layout) {
            RecorderLayout.SPLIT -> {
                val src = take.splitVideoFile
                require(src != null && src.exists()) { "Split video stream unavailable" }
                onProgress(0.25f)
                AudioStemMixer.exportMixedMp4(src, take, mix, outputMp4)
                onProgress(1f)
            }
            RecorderLayout.CAMERA -> {
                val src = take.cameraVideoFile
                require(src != null && src.exists()) { "Selfie video stream unavailable" }
                onProgress(0.25f)
                AudioStemMixer.exportMixedMp4(src, take, mix, outputMp4)
                onProgress(1f)
            }
            RecorderLayout.VISUALIZER -> {
                val tempVideo = File(context.cacheDir, "recordings/audio_viz_${System.currentTimeMillis()}.mp4")
                tempVideo.parentFile?.mkdirs()
                try {
                    renderAudioModeVideo(context, take, mix, audioConfig, brandIcon, tempVideo) { p ->
                        onProgress(p * 0.85f)
                    }
                    AudioStemMixer.exportMixedMp4(tempVideo, take, mix, outputMp4)
                    onProgress(1f)
                } finally {
                    runCatching { tempVideo.delete() }
                }
            }
        }
    }

    private fun renderAudioModeVideo(
        context: Context,
        take: RecordedTake,
        mix: MixSettings,
        config: AudioOutputConfig,
        brandIcon: Bitmap?,
        outVideoFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val frameBins = AudioStemMixer.computeFrameVisualizerBins(take, mix, FPS)
        val totalFrames = frameBins.size.coerceAtLeast(1)

        var staticImageBmp: Bitmap? = null
        var videoReader: LoopingVideoFrameReader? = null

        try {
            if (config.backdropUri != null) {
                when (config.backdropType) {
                    BackdropMediaType.IMAGE -> {
                        staticImageBmp = decodeScaledImage(context, config.backdropUri, 1280)
                    }
                    BackdropMediaType.VIDEO -> {
                        videoReader = runCatching { LoopingVideoFrameReader(context, config.backdropUri) }.getOrNull()
                    }
                    BackdropMediaType.NONE -> Unit
                }
            }

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface: Surface = encoder.createInputSurface()
            encoder.start()

            val muxer = MediaMuxer(outVideoFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerTrack = -1
            var muxerStarted = false
            var writtenFrames = 0L
            val info = MediaCodec.BufferInfo()

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(240, 255, 255, 255)
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }

            fun drain(endOfStream: Boolean) {
                if (endOfStream) runCatching { encoder.signalEndOfInputStream() }
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerTrack = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val buf = encoder.getOutputBuffer(outIdx)
                            if (buf != null && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                                val ptsUs = (writtenFrames * 1_000_000L) / FPS
                                writtenFrames++
                                val normalized = MediaCodec.BufferInfo().apply {
                                    set(info.offset, info.size, ptsUs, info.flags)
                                }
                                buf.position(normalized.offset)
                                buf.limit(normalized.offset + normalized.size)
                                muxer.writeSampleData(muxerTrack, buf, normalized)
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            try {
                val rawTitle = config.songTitle.trim()
                val isGeneric = Regex("^(youtube|sing browser|local track)$", RegexOption.IGNORE_CASE).matches(rawTitle)
                val displayTitle = if (config.showTitle && !isGeneric) rawTitle else ""

                for (frameIdx in 0 until totalFrames) {
                    val timeSec = frameIdx.toFloat() / FPS
                    val timeUs = (frameIdx * 1_000_000L) / FPS
                    val backdropBmp = videoReader?.frameAtUs(timeUs) ?: staticImageBmp

                    val canvas = runCatching { inputSurface.lockHardwareCanvas() }
                        .getOrElse { inputSurface.lockCanvas(null) }
                    try {
                        val w = canvas.width.toFloat()
                        val h = canvas.height.toFloat()

                        bgPaint.shader = LinearGradient(
                            0f, 0f, 0f, h,
                            intArrayOf(Color.parseColor("#130D1E"), Color.parseColor("#0C0A12"), Color.parseColor("#160D24")),
                            null,
                            Shader.TileMode.CLAMP,
                        )
                        canvas.drawRect(0f, 0f, w, h, bgPaint)
                        bgPaint.shader = null

                        if (backdropBmp != null && !backdropBmp.isRecycled) {
                            VideoRecorderEngine.drawCover(canvas, backdropBmp, 0f, 0f, w, h, false, bmpPaint)
                            bgPaint.color = Color.argb(104, 10, 8, 16)
                            canvas.drawRect(0f, 0f, w, h, bgPaint)
                        } else {
                            bgPaint.shader = RadialGradient(
                                w * 0.5f, h * 0.46f, w * 0.52f,
                                intArrayOf(Color.argb(72, 255, 61, 139), Color.argb(36, 139, 92, 246), Color.TRANSPARENT),
                                floatArrayOf(0f, 0.55f, 1f),
                                Shader.TileMode.CLAMP,
                            )
                            canvas.drawRect(0f, 0f, w, h, bgPaint)
                            bgPaint.shader = null
                        }

                        RecorderVisualizers.draw(canvas, config.visualizerStyle, frameBins[frameIdx], w, h, timeSec)

                        if (displayTitle.isNotBlank()) {
                            textPaint.textSize = w * 0.037f
                            val title = if (displayTitle.length > 36) "${displayTitle.take(34)}…" else displayTitle
                            canvas.drawText(title, w * 0.5f, h * 0.84f, textPaint)
                        }

                        if (config.showWatermark) {
                            VideoRecorderEngine.drawWatermark(canvas, w, brandIcon)
                        }
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }

                    drain(false)
                    if (frameIdx % 10 == 0) {
                        onProgress(frameIdx.toFloat() / totalFrames)
                    }
                }
                drain(true)
            } finally {
                runCatching { encoder.stop() }
                runCatching { encoder.release() }
                runCatching { inputSurface.release() }
                if (muxerStarted) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
        } finally {
            runCatching { staticImageBmp?.recycle() }
            runCatching { videoReader?.release() }
        }
    }

    internal fun decodeScaledImage(context: Context, uri: Uri, maxDim: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxSide = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxSide / (sample * 2) >= maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }

    /**
     * Decodes a user-uploaded video sequentially and loops seamlessly to match the song duration.
     * Uses MediaCodec YUV_420_888 output images converted into a reusable downscaled ARGB Bitmap
     * so it works reliably on all Android devices without custom EGL shaders.
     */
    private class LoopingVideoFrameReader(context: Context, uri: Uri) {
        private val extractor = MediaExtractor()
        private val decoder: MediaCodec
        private val rotationDegrees: Int
        private val videoDurationUs: Long
        private val info = MediaCodec.BufferInfo()
        private var inputEos = false
        private var currentPtsUs = -1L
        private var currentBitmap: Bitmap? = null
        private var argbPixels: IntArray? = null
        private var loopOffsetUs = 0L

        init {
            val retriever = MediaMetadataRetriever()
            var rot = 0
            var durMs = 0L
            runCatching {
                retriever.setDataSource(context, uri)
                rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
            runCatching { retriever.release() }
            rotationDegrees = rot
            videoDurationUs = (durMs * 1000L).coerceAtLeast(1_000_000L)

            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    trackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            require(trackIndex >= 0 && trackFormat != null) { "No video track in uploaded file" }
            extractor.selectTrack(trackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            trackFormat.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(trackFormat, null, null, 0)
            decoder.start()
        }

        fun frameAtUs(targetUs: Long): Bitmap? {
            var guard = 0
            while (currentPtsUs + loopOffsetUs < targetUs && guard < 40) {
                guard++
                if (!inputEos) {
                    val inIdx = decoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = decoder.dequeueOutputBuffer(info, 5_000)
                if (outIdx >= 0) {
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        decoder.releaseOutputBuffer(outIdx, false)
                        // Loop seamlessly back to start of uploaded video
                        loopOffsetUs += max(currentPtsUs.coerceAtLeast(33_333L), videoDurationUs)
                        currentPtsUs = -1L
                        inputEos = false
                        extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        decoder.flush()
                    } else {
                        val image = runCatching { decoder.getOutputImage(outIdx) }.getOrNull()
                        if (image != null) {
                            updateBitmapFromYuvImage(image)
                            image.close()
                        }
                        currentPtsUs = info.presentationTimeUs
                        decoder.releaseOutputBuffer(outIdx, false)
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputEos) {
                    break
                }
            }
            return currentBitmap
        }

        private fun updateBitmapFromYuvImage(image: Image) {
            if (image.format != ImageFormat.YUV_420_888) return
            val srcW = image.width
            val srcH = image.height
            if (srcW <= 0 || srcH <= 0) return

            // Downscale large 1080p/4K uploads to ~480p for fast crisp background blitting
            val step = max(1, max(srcW, srcH) / 540)
            val dstW = max(1, srcW / step)
            val dstH = max(1, srcH / step)

            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixStride = yPlane.pixelStride
            val uRowStride = uPlane.rowStride
            val uPixStride = uPlane.pixelStride
            val vRowStride = vPlane.rowStride
            val vPixStride = vPlane.pixelStride

            val pixels = argbPixels?.takeIf { it.size == dstW * dstH } ?: IntArray(dstW * dstH).also { argbPixels = it }

            for (dy in 0 until dstH) {
                val sy = dy * step
                val uvY = sy shr 1
                val yRowOff = sy * yRowStride
                val uRowOff = uvY * uRowStride
                val vRowOff = uvY * vRowStride
                val dstRowOff = dy * dstW
                for (dx in 0 until dstW) {
                    val sx = dx * step
                    val uvX = sx shr 1
                    val y = (yBuf.get(yRowOff + sx * yPixStride).toInt() and 0xFF) - 16
                    val u = (uBuf.get(uRowOff + uvX * uPixStride).toInt() and 0xFF) - 128
                    val v = (vBuf.get(vRowOff + uvX * vPixStride).toInt() and 0xFF) - 128
                    val c = if (y < 0) 0 else y
                    var r = (298 * c + 409 * v + 128) shr 8
                    var g = (298 * c - 100 * u - 208 * v + 128) shr 8
                    var b = (298 * c + 516 * u + 128) shr 8
                    r = r.coerceIn(0, 255)
                    g = g.coerceIn(0, 255)
                    b = b.coerceIn(0, 255)
                    pixels[dstRowOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }

            val raw = Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.ARGB_8888)
            val finalBmp = if (rotationDegrees != 0) {
                val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                val rotated = Bitmap.createBitmap(raw, 0, 0, dstW, dstH, m, true)
                raw.recycle()
                rotated
            } else raw

            val prev = currentBitmap
            currentBitmap = finalBmp
            if (prev != null && prev !== finalBmp) prev.recycle()
        }

        fun release() {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            runCatching { extractor.release() }
            runCatching { currentBitmap?.recycle() }
            currentBitmap = null
        }
    }
}
