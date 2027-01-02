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

/**
 * Exports the user's chosen output style & aspect ratio (`9:16`, `4:5`, `1:1`, `16:9`)
 * into an H.264 + AAC MP4.
 * - Split / Selfie at default 9:16: instant zero-re-encode remux with mixed stems.
 * - Floating Card, Corner PiP, Vinyl Card, Visualizer, or any non-9:16 aspect ratio:
 *   hardware H.264 re-composition with 28-band log-spaced FFT spectrum & palette polish.
 */
object OutputVideoExporter {
    internal fun titlePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 255, 255, 255)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    internal fun drawTitle(canvas: android.graphics.Canvas, config: AudioOutputConfig, w: Float, h: Float, paint: Paint) {
        if (!config.showTitle) return
        val title = config.songTitle.trim()
        if (title.isEmpty()) return
        paint.textSize = minOf(w, h) * 0.037f
        val text = if (title.length > 36) "${title.take(34)}…" else title
        val y = if (w > h * 1.15f) h * 0.90f else h * 0.84f
        canvas.drawText(text, w * 0.5f, y, paint)
    }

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
        val startedMs = android.os.SystemClock.elapsedRealtime()
        val isDefaultAspect = audioConfig.aspect == ExportAspect.PORTRAIT_9_16
        fun effective(fx: CameraEffectsSnapshot) = fx.copy(
            strength = if (fx.look == CameraLook.Original) 0f else fx.strength,
            light = if (fx.light <= 0.001f) 0f else fx.light,
            backdropZoom = if (fx.scene == CameraScene.Replace) fx.backdropZoom else 1f,
        )
        val cameraEffectsChanged = effective(audioConfig.cameraEffects) != effective(take.initialCameraEffects) ||
            (audioConfig.cameraEffects.scene == CameraScene.Replace && (
                audioConfig.backdropUri != take.initialBackdropUri ||
                    audioConfig.backdropType != take.initialBackdropType ||
                    audioConfig.backdropFocus != take.initialBackdropFocus
                ))
        val canRecomposeSplit = take.hasCameraVideo && take.hasKaraokeVideo
        when {
            layout == RecorderLayout.SPLIT && isDefaultAspect && take.hasSplitVideo &&
                ((!cameraEffectsChanged && audioConfig.showWatermark == take.showWatermark) || !canRecomposeSplit) -> {
                android.util.Log.i("OutputVideoExporter", "Route=FAST_REMUX_SPLIT")
                val src = take.splitVideoFile!!
                AudioStemMixer.exportMixedMp4(src, take, mix, outputMp4, onProgress)
                onProgress(1f)
            }
            layout == RecorderLayout.CAMERA && isDefaultAspect && take.hasCameraVideo &&
                !audioConfig.cameraEffects.active && !audioConfig.showWatermark -> {
                android.util.Log.i("OutputVideoExporter", "Route=FAST_REMUX_CAMERA")
                val src = take.cameraVideoFile!!
                AudioStemMixer.exportMixedMp4(src, take, mix, outputMp4, onProgress)
                onProgress(1f)
            }
            else -> {
                val tempVideo = File.createTempFile("style_render_", ".mp4", RecordingCache(context.cacheDir).workingDirectory())
                try {
                    val usedGpu = if (GpuVideoExporter.canHandle(take, layout, audioConfig)) {
                        try {
                            android.util.Log.i("OutputVideoExporter", "Route=GPU_EXPORT layout=$layout")
                            GpuVideoExporter.exportVideo(context, take, layout, mix, audioConfig, brandIcon, tempVideo) { p ->
                                onProgress(p * 0.85f)
                            }
                            true
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            android.util.Log.w("OutputVideoExporter", "GPU export failed, falling back to Canvas export", t)
                            false
                        }
                    } else false
                    if (!usedGpu) {
                        android.util.Log.i("OutputVideoExporter", "Route=CANVAS_EXPORT layout=$layout")
                        renderStyledVideo(context, take, layout, mix, audioConfig, brandIcon, tempVideo) { p ->
                            onProgress(p * 0.85f)
                        }
                    }
                    AudioStemMixer.exportMixedMp4(tempVideo, take, mix, outputMp4) { onProgress(0.85f + 0.15f * it) }
                    onProgress(1f)
                } finally {
                    runCatching { tempVideo.delete() }
                }
            }
        }
        android.util.Log.i("OutputVideoExporter", "Total export wallMs=${android.os.SystemClock.elapsedRealtime() - startedMs} layout=$layout")
    }

    private fun renderStyledVideo(
        context: Context,
        take: RecordedTake,
        layout: RecorderLayout,
        mix: MixSettings,
        config: AudioOutputConfig,
        brandIcon: Bitmap?,
        outVideoFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val outW = config.aspect.width
        val outH = config.aspect.height
        val needsSpectrum = layout != RecorderLayout.CAMERA && layout != RecorderLayout.SPLIT
        val spectrum = if (needsSpectrum) AudioStemMixer.computeFrameSpectrum(take, mix, FPS) else null
        val totalFrames = spectrum?.bins?.size?.coerceAtLeast(1)
            ?: ((take.durationMs.coerceAtLeast(100L) * FPS) / 1000L).toInt().coerceAtLeast(1)
        val emptyBins = FloatArray(0)
        val durationSec = take.durationMs / 1000f

        var staticImageBmp: Bitmap? = null
        var rawStaticImageBmp: Bitmap? = null
        var backdropReader: LoopingVideoFrameReader? = null
        var cameraReader: LoopingVideoFrameReader? = null
        var karaokeReader: LoopingVideoFrameReader? = null
        var cameraStudio: CameraStudio? = null

        val needsBackdrop = layout == RecorderLayout.VINYL_CARD ||
            layout == RecorderLayout.VISUALIZER ||
            config.cameraEffects.scene == CameraScene.Replace

        try {
            if (needsBackdrop && config.backdropUri != null) {
                when (config.backdropType) {
                    BackdropMediaType.IMAGE -> {
                        val raw = decodeScaledImage(context, config.backdropUri, 1600)
                        rawStaticImageBmp = raw
                        if (raw != null) {
                            staticImageBmp = if (layout == RecorderLayout.VINYL_CARD || layout == RecorderLayout.VISUALIZER) {
                                val targetAspect = if (layout == RecorderLayout.VINYL_CARD) 1f else outW.toFloat() / outH.toFloat()
                                ImageCropper.renderCropped(raw, targetAspect, config.backdropCrop, 1280)
                            } else {
                                raw
                            }
                        }
                    }
                    BackdropMediaType.VIDEO -> {
                        backdropReader = runCatching { LoopingVideoFrameReader(context, config.backdropUri, loop = true) }.getOrNull()
                    }
                    BackdropMediaType.NONE -> Unit
                }
            }

            val needCamera = layout == RecorderLayout.SPLIT ||
                layout == RecorderLayout.FLOATING_CARD ||
                layout == RecorderLayout.CORNER_PIP ||
                layout == RecorderLayout.CAMERA
            val needKaraoke = layout == RecorderLayout.SPLIT ||
                layout == RecorderLayout.FLOATING_CARD ||
                layout == RecorderLayout.CORNER_PIP

            if (needCamera && take.hasCameraVideo) {
                cameraReader = runCatching { LoopingVideoFrameReader(context, Uri.fromFile(take.cameraVideoFile!!), loop = false) }.getOrNull()
                if (config.cameraEffects.active) {
                    cameraStudio = runCatching { CameraStudio(context.applicationContext) }.getOrNull()
                }
            }
            val fxSettings = CameraSettings(
                look = config.cameraEffects.look,
                strength = config.cameraEffects.strength,
                light = config.cameraEffects.light,
                scene = config.cameraEffects.scene,
                media = config.backdropUri,
                backdropFocus = config.backdropFocus,
                backdropZoom = config.cameraEffects.backdropZoom,
            )
            if (needKaraoke && take.hasKaraokeVideo) {
                karaokeReader = runCatching { LoopingVideoFrameReader(context, Uri.fromFile(take.karaokeVideoFile!!), loop = false) }.getOrNull()
            }

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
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
            val textPaint = titlePaint()
            val pal = RecorderVisualizers.colorsFor(config.visualizerPalette)
            val baseGradient = LinearGradient(
                0f, 0f, 0f, outH.toFloat(),
                intArrayOf(0xFF130D1E.toInt(), 0xFF0C0A12.toInt(), 0xFF160D24.toInt()),
                null, Shader.TileMode.CLAMP,
            )
            val glow = RadialGradient(
                outW * 0.5f, outH * 0.46f, max(outW, outH) * 0.52f,
                intArrayOf(
                    Color.argb(72, Color.red(pal.primary), Color.green(pal.primary), Color.blue(pal.primary)),
                    Color.argb(36, Color.red(pal.secondary), Color.green(pal.secondary), Color.blue(pal.secondary)),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )

            fun drain(endOfStream: Boolean) {
                if (endOfStream) encoder.signalEndOfInputStream()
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
                for (frameIdx in 0 until totalFrames) {
                    val timeSec = frameIdx.toFloat() / FPS
                    val timeUs = (frameIdx * 1_000_000L) / FPS
                    val bins = spectrum?.bins?.get(frameIdx) ?: emptyBins
                    val peaks = spectrum?.peaks?.get(frameIdx) ?: emptyBins
                    val bass = spectrum?.bass?.get(frameIdx) ?: 0f
                    val backdropBmp = backdropReader?.frameAtUs(timeUs) ?: staticImageBmp
                    val camBackdropBmp = if (backdropReader != null) backdropBmp else rawStaticImageBmp
                    val rawCamBmp = cameraReader?.frameAtUs(timeUs)
                    val camBmp = if (rawCamBmp != null && cameraStudio != null && fxSettings.active) {
                        cameraStudio.render(
                            frame = rawCamBmp,
                            fx = fxSettings,
                            backdropFocus = config.backdropFocus,
                            backdropOverride = if (fxSettings.scene == CameraScene.Replace) camBackdropBmp else null,
                            deterministicExport = true,
                            timestampMs = (timeUs / 1000L).coerceAtLeast(1L),
                            skipSegmentation = (frameIdx % 2 != 0),
                        )
                    } else {
                        rawCamBmp
                    }
                    val karBmp = karaokeReader?.frameAtUs(timeUs)

                    val canvas = runCatching { inputSurface.lockHardwareCanvas() }
                        .getOrElse { inputSurface.lockCanvas(null) }
                    try {
                        val w = canvas.width.toFloat()
                        val h = canvas.height.toFloat()

                        when (layout) {
                            RecorderLayout.SPLIT -> {
                                RecordingStyles.drawSplit(canvas, w, h, karBmp, camBmp, false, config.visualizerPalette)
                            }
                            RecorderLayout.FLOATING_CARD -> {
                                RecordingStyles.drawFloatingCard(
                                    canvas, w, h, camBmp, false, karBmp, bins,
                                    config.songTitle.ifBlank { take.songTitle },
                                    config.showTitle, config.showWatermark, config.visualizerPalette,
                                    config.cardPos,
                                    swapLayers = config.swapLayers,
                                    cardXNorm = config.cardX,
                                    cardYNorm = config.cardY,
                                )
                            }
                            RecorderLayout.CORNER_PIP -> {
                                RecordingStyles.drawCornerPip(
                                    canvas, w, h, karBmp, camBmp, false, config.pipCorner,
                                    bins, bass, timeSec, config.songTitle.ifBlank { take.songTitle },
                                    config.showWatermark, config.visualizerPalette,
                                    config.pipPos,
                                    swapLayers = config.swapLayers,
                                    pipXNorm = config.pipX,
                                    pipYNorm = config.pipY,
                                )
                            }
                            RecorderLayout.CAMERA -> {
                                canvas.drawColor(0xFF0C0A12.toInt())
                                if (camBmp != null && !camBmp.isRecycled) {
                                    VideoRecorderEngine.drawCover(canvas, camBmp, 0f, 0f, w, h, false, bmpPaint)
                                }
                            }
                            RecorderLayout.VINYL_CARD -> {
                                VinylStyles.draw(
                                    canvas, config.vinylStyle, w, h, backdropBmp, bins, bass, timeSec,
                                    durationSec, config.songTitle.ifBlank { take.songTitle },
                                    config.visualizerPalette, progressSec = timeSec,
                                )
                            }
                            RecorderLayout.VISUALIZER -> {
                                bgPaint.alpha = 255
                                bgPaint.shader = baseGradient
                                canvas.drawRect(0f, 0f, w, h, bgPaint)
                                bgPaint.shader = null

                                if (backdropBmp != null && !backdropBmp.isRecycled) {
                                    VideoRecorderEngine.drawCover(canvas, backdropBmp, 0f, 0f, w, h, false, bmpPaint, config.backdropFocus)
                                    bgPaint.color = Color.argb(112, 10, 8, 16)
                                    canvas.drawRect(0f, 0f, w, h, bgPaint)
                                } else {
                                    bgPaint.shader = glow
                                    canvas.drawRect(0f, 0f, w, h, bgPaint)
                                    bgPaint.shader = null
                                }

                                RecorderVisualizers.draw(
                                    canvas, config.visualizerStyle, bins, w, h, timeSec,
                                    config.visualizerPalette, peaks, bass,
                                )
                                drawTitle(canvas, config, w, h, textPaint)
                            }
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
                check(muxerStarted && writtenFrames > 0)
                muxerStarted = false
                muxer.stop()
            } finally {
                runCatching { encoder.stop() }
                runCatching { encoder.release() }
                runCatching { inputSurface.release() }
                if (muxerStarted) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
        } finally {
            runCatching { cameraStudio?.close() }
            runCatching { staticImageBmp?.recycle() }
            if (rawStaticImageBmp !== staticImageBmp) {
                runCatching { rawStaticImageBmp?.recycle() }
            }
            runCatching { backdropReader?.release() }
            runCatching { cameraReader?.release() }
            runCatching { karaokeReader?.release() }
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
     * Decodes a user-uploaded video (or recorded auxiliary clip) sequentially and loops seamlessly.
     */
    private class LoopingVideoFrameReader(context: Context, uri: Uri, private val loop: Boolean = true) {
        private val extractor = MediaExtractor()
        private val decoder: MediaCodec
        private val rotationDegrees: Int
        private val videoDurationUs: Long
        private val info = MediaCodec.BufferInfo()
        private var inputEos = false
        private var outputEos = false
        private var currentPtsUs = -1L
        private var currentBitmap: Bitmap? = null
        private var workBitmap: Bitmap? = null
        private var rotatedBitmap: Bitmap? = null
        private var rotatedCanvas: Canvas? = null
        private val rotateMatrix = Matrix()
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
            if (outputEos && !loop) return currentBitmap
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
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (info.size > 0) {
                        val image = runCatching { decoder.getOutputImage(outIdx) }.getOrNull()
                        if (image != null) {
                            updateBitmapFromYuvImage(image)
                            image.close()
                        }
                        currentPtsUs = info.presentationTimeUs
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (isEos) {
                        if (loop) {
                            loopOffsetUs += max(currentPtsUs.coerceAtLeast(33_333L), videoDurationUs)
                            currentPtsUs = -1L
                            inputEos = false
                            extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            decoder.flush()
                        } else {
                            outputEos = true
                            break
                        }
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

            val step = max(1, max(srcW, srcH) / 960)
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
                    if (r < 0) r = 0 else if (r > 255) r = 255
                    if (g < 0) g = 0 else if (g > 255) g = 255
                    if (b < 0) b = 0 else if (b > 255) b = 255
                    pixels[dstRowOff + dx] = -0x1000000 or (r shl 16) or (g shl 8) or b
                }
            }

            // Reuse backing bitmaps across frames to avoid per-frame allocations and GC pauses.
            val raw = workBitmap?.takeIf { !it.isRecycled && it.width == dstW && it.height == dstH }
                ?: Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888).also {
                    workBitmap?.recycle()
                    workBitmap = it
                }
            raw.setPixels(pixels, 0, dstW, 0, 0, dstW, dstH)

            currentBitmap = if (rotationDegrees != 0) {
                val quarterTurn = rotationDegrees == 90 || rotationDegrees == 270
                val rotW = if (quarterTurn) dstH else dstW
                val rotH = if (quarterTurn) dstW else dstH
                val dst = rotatedBitmap?.takeIf { !it.isRecycled && it.width == rotW && it.height == rotH }
                    ?: Bitmap.createBitmap(rotW, rotH, Bitmap.Config.ARGB_8888).also {
                        rotatedBitmap?.recycle()
                        rotatedBitmap = it
                        rotatedCanvas = Canvas(it)
                    }
                rotateMatrix.reset()
                rotateMatrix.postTranslate(-dstW * 0.5f, -dstH * 0.5f)
                rotateMatrix.postRotate(rotationDegrees.toFloat())
                rotateMatrix.postTranslate(rotW * 0.5f, rotH * 0.5f)
                rotatedCanvas?.drawBitmap(raw, rotateMatrix, null)
                dst
            } else {
                raw
            }
        }

        fun release() {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            runCatching { extractor.release() }
            runCatching { workBitmap?.recycle() }
            runCatching { rotatedBitmap?.recycle() }
            workBitmap = null
            rotatedBitmap = null
            rotatedCanvas = null
            currentBitmap = null
        }
    }
}
