package com.singcomfy.app.recorder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max

/**
 * Hardware Surface-to-Surface GLES 3.0 offline video exporter for CAMERA (Selfie)
 * and recomposed SPLIT layouts.
 *
 * Pipeline: MediaCodec decoder -> SurfaceTexture (OES) -> CameraGlCore -> EGL encoder Surface.
 * Zero full-frame CPU YUV conversion, zero Bitmap.setPixels, zero full-frame glReadPixels.
 */
internal object GpuVideoExporter {
    private const val TAG = "GpuVideoExporter"
    private const val EGL_RECORDABLE_ANDROID = 0x3142
    private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
    private const val FPS = VideoRecorderEngine.FPS
    private const val BITRATE = 3_600_000

    fun canHandle(take: RecordedTake, layout: RecorderLayout, config: AudioOutputConfig): Boolean {
        return when (layout) {
            RecorderLayout.CAMERA -> take.hasCameraVideo
            RecorderLayout.SPLIT,
            RecorderLayout.FLOATING_CARD,
            RecorderLayout.CORNER_PIP,
            -> take.hasCameraVideo && take.hasKaraokeVideo
            else -> false
        }
    }

    /**
     * Exports video-only H.264 MP4 using GPU Surface-to-Surface decoding, FX shading, and encoding.
     * Throws on unsupported codec/EGL so caller can fall back cleanly to Canvas export.
     */
    fun exportVideo(
        context: Context,
        take: RecordedTake,
        layout: RecorderLayout,
        mix: MixSettings,
        config: AudioOutputConfig,
        brandIcon: Bitmap?,
        outVideoFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val startedMs = SystemClock.elapsedRealtime()
        val outW = config.aspect.width
        val outH = config.aspect.height
        val needsSpectrum = layout == RecorderLayout.FLOATING_CARD || layout == RecorderLayout.CORNER_PIP
        val specStartMs = SystemClock.elapsedRealtime()
        val spectrum = if (needsSpectrum) AudioStemMixer.computeFrameSpectrum(take, mix, FPS) else null
        val specMs = if (needsSpectrum) SystemClock.elapsedRealtime() - specStartMs else 0L
        val totalFrames = spectrum?.bins?.size?.coerceAtLeast(1)
            ?: ((take.durationMs.coerceAtLeast(100L) * FPS) / 1000L).toInt().coerceAtLeast(1)
        val emptyBins = FloatArray(0)

        val callbackThread = HandlerThread("SingComfy-GpuDecCb").apply { start() }
        val callbackHandler = Handler(callbackThread.looper)

        var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var encoder: MediaCodec? = null
        var encoderSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerTrack = -1
        var muxerStarted = false

        val core = CameraGlCore()
        var studio: CameraStudio? = null
        var staticBgBmp: Bitmap? = null
        var eqBmp: Bitmap? = null
        var eqCanvas: android.graphics.Canvas? = null
        var camDecoder: SurfaceVideoDecoder? = null
        var karDecoder: SurfaceVideoDecoder? = null
        var bgDecoder: SurfaceVideoDecoder? = null

        try {
            // Configure AVC encoder + recordable EGL surface
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = enc
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val encSurf = enc.createInputSurface()
            encoderSurface = encSurf
            enc.start()

            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "No EGL display" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "EGL init failed" }
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numCfg = IntArray(1)
            check(EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, numCfg, 0) && numCfg[0] > 0) {
                "No recordable EGL ES3 config"
            }
            eglContext = EGL14.eglCreateContext(
                eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "No EGL ES3 context" }
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], encSurf, intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "No EGL encoder surface" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }
            check(core.init()) { "CameraGlCore init failed" }
            if (config.showWatermark) {
                val stripH = ((112f * (outW / 1080f)).toInt()).coerceIn(64, 240)
                val wmBmp = Bitmap.createBitmap(outW, stripH, Bitmap.Config.ARGB_8888)
                VideoRecorderEngine.drawWatermark(android.graphics.Canvas(wmBmp), outW.toFloat(), brandIcon)
                core.setWatermarkBitmap(wmBmp)
                wmBmp.recycle()
            }

            val sScale = outW.coerceAtMost(outH) / 1080f
            val songTitle = config.songTitle.ifBlank { take.songTitle }
            var titleStripH = 0
            var titleStripYGl = 0
            var eqStripW = 0
            var eqStripH = 0
            var eqStripX = 0
            var eqStripYGl = 0
            when (layout) {
                RecorderLayout.FLOATING_CARD -> {
                    if (config.showTitle && songTitle.isNotBlank()) {
                        titleStripH = (72f * sScale).toInt().coerceIn(40, 120)
                        titleStripYGl = (14f * sScale).toInt()
                        val tBmp = Bitmap.createBitmap(outW, titleStripH, Bitmap.Config.ARGB_8888)
                        val tCanvas = android.graphics.Canvas(tBmp)
                        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                            textSize = 28f * sScale
                            textAlign = android.graphics.Paint.Align.CENTER
                            color = android.graphics.Color.argb(235, 255, 255, 255)
                        }
                        val display = if (songTitle.length > 36) "${songTitle.take(34)}…" else songTitle
                        tCanvas.drawText(display, outW * 0.5f, titleStripH - 24f * sScale, paint)
                        core.setTitleStrip(tBmp)
                        tBmp.recycle()
                    }
                    eqStripW = minOf(outW * 0.72f, 680f * sScale).toInt().coerceAtLeast(64)
                    eqStripH = (62f * sScale).toInt().coerceAtLeast(24)
                    eqStripX = (outW - eqStripW) / 2
                    eqStripYGl = (76f * sScale).toInt()
                    eqBmp = Bitmap.createBitmap(eqStripW, eqStripH, Bitmap.Config.ARGB_8888)
                    eqCanvas = android.graphics.Canvas(eqBmp)
                }
                RecorderLayout.CORNER_PIP -> {
                    if (songTitle.isNotBlank()) {
                        titleStripH = (112f * sScale).toInt().coerceIn(64, 160)
                        titleStripYGl = (outH - titleStripH).coerceAtLeast(0)
                        val tBmp = Bitmap.createBitmap(outW, titleStripH, Bitmap.Config.ARGB_8888)
                        RecordingStyles.drawSongPill(
                            android.graphics.Canvas(tBmp),
                            songTitle,
                            outW.toFloat(),
                            outH.toFloat(),
                            config.showWatermark,
                        )
                        core.setTitleStrip(tBmp)
                        tBmp.recycle()
                    }
                    eqStripW = minOf(outW * 0.78f, 760f * sScale).toInt().coerceAtLeast(64)
                    eqStripH = (62f * sScale).toInt().coerceAtLeast(24)
                    eqStripX = (outW - eqStripW) / 2
                    eqStripYGl = (36f * sScale).toInt()
                    eqBmp = Bitmap.createBitmap(eqStripW, eqStripH, Bitmap.Config.ARGB_8888)
                    eqCanvas = android.graphics.Canvas(eqBmp)
                }
                else -> Unit
            }

            // Create decoders attached directly to GLES OES textures
            camDecoder = SurfaceVideoDecoder(context, Uri.fromFile(take.cameraVideoFile!!), core, callbackHandler, loop = false)
            if (layout != RecorderLayout.CAMERA && take.hasKaraokeVideo) {
                karDecoder = SurfaceVideoDecoder(context, Uri.fromFile(take.karaokeVideoFile!!), core, callbackHandler, loop = false)
            }

            val needScene = config.cameraEffects.scene != CameraScene.None
            if (config.cameraEffects.active && needScene) {
                studio = runCatching { CameraStudio(context.applicationContext) }.getOrNull()
            }
            if (config.cameraEffects.scene == CameraScene.Replace && config.backdropUri != null) {
                when (config.backdropType) {
                    BackdropMediaType.IMAGE -> {
                        staticBgBmp = OutputVideoExporter.decodeScaledImage(context, config.backdropUri, 1280)
                    }
                    BackdropMediaType.VIDEO -> {
                        bgDecoder = runCatching {
                            SurfaceVideoDecoder(context, config.backdropUri, core, callbackHandler, loop = true)
                        }.getOrNull()
                    }
                    BackdropMediaType.NONE -> Unit
                }
            }

            muxer = MediaMuxer(outVideoFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            var writtenFrames = 0L

            fun drain(endOfStream: Boolean) {
                if (endOfStream) enc.signalEndOfInputStream()
                while (true) {
                    val outIdx = enc.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) break
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerTrack = muxer.addTrack(enc.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val buf = enc.getOutputBuffer(outIdx)
                            if (buf != null && muxerStarted &&
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0
                            ) {
                                val ptsUs = (writtenFrames * 1_000_000L) / FPS
                                writtenFrames++
                                val norm = MediaCodec.BufferInfo().apply {
                                    set(info.offset, info.size, ptsUs, info.flags)
                                }
                                buf.position(norm.offset)
                                buf.limit(norm.offset + norm.size)
                                muxer.writeSampleData(muxerTrack, buf, norm)
                            }
                            enc.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            val landscape = outW > outH * 1.15f
            val bgColor = floatArrayOf(0.05f, 0.04f, 0.08f, 1f)
            var lastCamFbo: CameraGlCore.Fbo? = null
            var lastKarFbo: CameraGlCore.Fbo? = null
            var lastBgFbo: CameraGlCore.Fbo? = null
            var segMs = 0L
            var glMs = 0L

            for (frameIdx in 0 until totalFrames) {
                val targetUs = (frameIdx * 1_000_000L) / FPS
                val camFbo = camDecoder.decodeToTexture(targetUs) ?: lastCamFbo
                if (camFbo != null) lastCamFbo = camFbo
                val karFbo = karDecoder?.decodeToTexture(targetUs) ?: lastKarFbo
                if (karFbo != null) lastKarFbo = karFbo
                val bgFbo = bgDecoder?.decodeToTexture(targetUs) ?: lastBgFbo
                if (bgFbo != null) lastBgFbo = bgFbo

                val glStart = SystemClock.elapsedRealtime()
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, outW, outH)
                GLES30.glClearColor(bgColor[0], bgColor[1], bgColor[2], bgColor[3])
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

                if (lastCamFbo != null) {
                    val camReadyTex = if (config.cameraEffects.active) {
                        val mask = if (needScene && studio != null) {
                            if (frameIdx % 3 == 0) {
                                val st = SystemClock.elapsedRealtime()
                                val sample = core.readSmallSample(lastCamFbo.tex, lastCamFbo.width, lastCamFbo.height, 256)
                                if (sample != null) {
                                    studio.segmentSync(sample, (targetUs / 1000L).coerceAtLeast(1L))
                                    sample.recycle()
                                }
                                segMs += SystemClock.elapsedRealtime() - st
                            }
                            studio.currentSegMask()
                        } else null
                        core.applyEffects(
                            cameraTex = lastCamFbo.tex,
                            width = lastCamFbo.width,
                            height = lastCamFbo.height,
                            fx = config.cameraEffects,
                            segMask = mask,
                            backdrop = if (bgFbo == null) staticBgBmp else null,
                            backdropFocus = config.backdropFocus,
                            backdropTexOverride = bgFbo?.tex ?: 0,
                            backdropWidth = bgFbo?.width ?: 0,
                            backdropHeight = bgFbo?.height ?: 0,
                            flipY = false,
                        )
                    } else {
                        lastCamFbo.tex
                    }

                    when (layout) {
                        RecorderLayout.CAMERA -> {
                            val uv = core.coverUvRect(lastCamFbo.width, lastCamFbo.height, outW, outH)
                            core.drawBlit(camReadyTex, 0, 0, 0, outW, outH, uv[0], uv[1], uv[2], uv[3], flipY = false)
                        }
                        RecorderLayout.SPLIT -> {
                            // SPLIT (matching RecordingStyles.drawSplit 44% top portrait / 56% left landscape)
                            if (landscape) {
                                val splitX = (outW * 0.56f).toInt()
                                if (lastKarFbo != null) {
                                    core.drawContainWithAmbientBlur(lastKarFbo.tex, lastKarFbo.width, lastKarFbo.height, 0, 0, splitX, outH)
                                }
                                val camW = outW - splitX
                                val cuv = core.coverUvRect(lastCamFbo.width, lastCamFbo.height, camW, outH)
                                core.drawBlit(camReadyTex, 0, splitX, 0, camW, outH, cuv[0], cuv[1], cuv[2], cuv[3], flipY = false)
                                core.drawNeonDivider((splitX - 2).coerceAtLeast(0), 0, 4, outH, config.visualizerPalette, vertical = true)
                            } else {
                                // OpenGL origin (0,0) is bottom-left: karaoke occupies top 44%, camera bottom 56%.
                                val splitY = (outH * 0.56f).toInt()
                                val camH = splitY
                                val karH = outH - splitY
                                val cuv = core.coverUvRect(lastCamFbo.width, lastCamFbo.height, outW, camH)
                                core.drawBlit(camReadyTex, 0, 0, 0, outW, camH, cuv[0], cuv[1], cuv[2], cuv[3], flipY = false)
                                if (lastKarFbo != null) {
                                    core.drawContainWithAmbientBlur(lastKarFbo.tex, lastKarFbo.width, lastKarFbo.height, 0, splitY, outW, karH)
                                }
                                core.drawNeonDivider(0, (splitY - 2).coerceAtLeast(0), outW, 4, config.visualizerPalette, vertical = false)
                            }
                        }
                        RecorderLayout.FLOATING_CARD -> {
                            val pal = RecorderVisualizers.colorsFor(config.visualizerPalette)
                            if (config.swapLayers) {
                                if (lastKarFbo != null) {
                                    core.drawContainWithAmbientBlur(lastKarFbo.tex, lastKarFbo.width, lastKarFbo.height, 0, 0, outW, outH)
                                }
                            } else {
                                val cuv = core.coverUvRect(lastCamFbo.width, lastCamFbo.height, outW, outH)
                                core.drawBlit(camReadyTex, 0, 0, 0, outW, outH, cuv[0], cuv[1], cuv[2], cuv[3], flipY = false)
                            }
                            core.drawBottomVignette(outW, outH)

                            val cardRect = RecordingStyles.floatingCardBounds(outW.toFloat(), outH.toFloat(), config.cardX, config.cardY)
                            val cardW = cardRect.width()
                            val cardH = cardRect.height()
                            val borderColor = android.graphics.Color.argb(
                                145,
                                android.graphics.Color.red(pal.primary),
                                android.graphics.Color.green(pal.primary),
                                android.graphics.Color.blue(pal.primary),
                            )
                            val fgTex: Int
                            val fgUv: FloatArray
                            if (config.swapLayers) {
                                fgTex = camReadyTex
                                fgUv = core.coverUvRect(lastCamFbo.width, lastCamFbo.height, cardW.toInt().coerceAtLeast(1), cardH.toInt().coerceAtLeast(1))
                            } else if (lastKarFbo != null) {
                                val cf = core.renderContainToFbo(
                                    lastKarFbo.tex, lastKarFbo.width, lastKarFbo.height,
                                    cardW.toInt().coerceAtLeast(2), cardH.toInt().coerceAtLeast(2),
                                )
                                fgTex = cf.tex
                                fgUv = floatArrayOf(0f, 0f, 1f, 1f)
                            } else {
                                fgTex = 0
                                fgUv = floatArrayOf(0f, 0f, 1f, 1f)
                            }
                            if (fgTex != 0) {
                                core.drawShapedOverlay(
                                    srcTex = fgTex,
                                    innerLeftPx = cardRect.left,
                                    innerTopCanvasPx = cardRect.top,
                                    innerW = cardW,
                                    innerH = cardH,
                                    outH = outH,
                                    radiusPx = 28f * sScale,
                                    uvRect = fgUv,
                                    borderWidthPx = maxOf(2f, 3f * sScale),
                                    borderColorArgb = borderColor,
                                    shadowAlpha = 0.47f,
                                    shadowOffsetYPx = 14f * sScale,
                                )
                            }
                            val bins = spectrum?.bins?.getOrNull(frameIdx) ?: emptyBins
                            val eb = eqBmp
                            val ec = eqCanvas
                            if (eb != null && ec != null) {
                                eb.eraseColor(android.graphics.Color.TRANSPARENT)
                                RecorderVisualizers.drawSlimEqRibbon(
                                    ec, bins, 0f, 0f, eqStripW.toFloat(), eqStripH.toFloat(), config.visualizerPalette,
                                )
                                core.updateEqStrip(eb)
                                core.drawEqStrip(eqStripX, eqStripYGl, eqStripW, eqStripH)
                            }
                            if (titleStripH > 0) {
                                core.drawTitleStrip(0, titleStripYGl, outW, titleStripH)
                            }
                        }
                        RecorderLayout.CORNER_PIP -> {
                            val pal = RecorderVisualizers.colorsFor(config.visualizerPalette)
                            if (config.swapLayers) {
                                val cuv = core.coverUvRect(lastCamFbo.width, lastCamFbo.height, outW, outH)
                                core.drawBlit(camReadyTex, 0, 0, 0, outW, outH, cuv[0], cuv[1], cuv[2], cuv[3], flipY = false)
                            } else if (lastKarFbo != null) {
                                core.drawContainWithAmbientBlur(lastKarFbo.tex, lastKarFbo.width, lastKarFbo.height, 0, 0, outW, outH)
                            }
                            val (cx, cy, pipR) = RecordingStyles.pipCircleParams(outW.toFloat(), outH.toFloat(), config.pipX, config.pipY)
                            val bass = spectrum?.bass?.getOrNull(frameIdx) ?: 0f
                            val glowColor = android.graphics.Color.argb(
                                (110 + bass * 90).toInt().coerceIn(0, 255),
                                android.graphics.Color.red(pal.primary),
                                android.graphics.Color.green(pal.primary),
                                android.graphics.Color.blue(pal.primary),
                            )
                            val fgTex = if (config.swapLayers) (lastKarFbo?.tex ?: 0) else camReadyTex
                            val fgSrcW = if (config.swapLayers) (lastKarFbo?.width ?: 1) else lastCamFbo.width
                            val fgSrcH = if (config.swapLayers) (lastKarFbo?.height ?: 1) else lastCamFbo.height
                            if (fgTex != 0) {
                                val diam = pipR * 2f
                                val fgUv = core.coverUvRect(fgSrcW, fgSrcH, diam.toInt().coerceAtLeast(1), diam.toInt().coerceAtLeast(1))
                                core.drawShapedOverlay(
                                    srcTex = fgTex,
                                    innerLeftPx = cx - pipR,
                                    innerTopCanvasPx = cy - pipR,
                                    innerW = diam,
                                    innerH = diam,
                                    outH = outH,
                                    radiusPx = pipR,
                                    uvRect = fgUv,
                                    borderWidthPx = maxOf(4f, (6f + bass * 4f) * sScale),
                                    borderColorArgb = pal.primary,
                                    glowWidthPx = maxOf(8f, (16f + bass * 10f) * sScale),
                                    glowColorArgb = glowColor,
                                )
                            }
                            if (titleStripH > 0) {
                                core.drawTitleStrip(0, titleStripYGl, outW, titleStripH)
                            }
                            val bins = spectrum?.bins?.getOrNull(frameIdx) ?: emptyBins
                            val eb = eqBmp
                            val ec = eqCanvas
                            if (eb != null && ec != null) {
                                eb.eraseColor(android.graphics.Color.TRANSPARENT)
                                RecorderVisualizers.drawSlimWaveform(
                                    ec, bins, 0f, 0f, eqStripW.toFloat(), eqStripH.toFloat(),
                                    frameIdx.toFloat() / FPS, config.visualizerPalette,
                                )
                                core.updateEqStrip(eb)
                                core.drawEqStrip(eqStripX, eqStripYGl, eqStripW, eqStripH)
                            }
                        }
                        else -> Unit
                    }
                    if (config.showWatermark) {
                        core.drawWatermark(outW, outH)
                    }
                }
                glMs += SystemClock.elapsedRealtime() - glStart

                val ptsNs = (frameIdx.toLong() * 1_000_000_000L) / FPS
                EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, ptsNs)
                EGL14.eglSwapBuffers(eglDisplay, eglSurface)
                drain(false)

                if (frameIdx % 10 == 0) {
                    onProgress(frameIdx.toFloat() / totalFrames)
                }
            }
            drain(true)
            check(muxerStarted && writtenFrames > 0) { "No frames encoded" }
            muxerStarted = false
            muxer.stop()
            Log.i(
                TAG,
                "GPU export done layout=$layout frames=$totalFrames wallMs=${SystemClock.elapsedRealtime() - startedMs} specMs=$specMs segMs=$segMs glMs=$glMs",
            )
        } finally {
            runCatching { camDecoder?.release() }
            runCatching { karDecoder?.release() }
            runCatching { bgDecoder?.release() }
            runCatching { studio?.close() }
            runCatching { staticBgBmp?.recycle() }
            runCatching { eqBmp?.recycle() }
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                core.release()
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { encoderSurface?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            callbackThread.quitSafely()
        }
    }

    /** Offline MediaCodec decoder rendering straight into a GLES OES SurfaceTexture (zero CPU YUV). */
    private class SurfaceVideoDecoder(
        context: Context,
        uri: Uri,
        private val core: CameraGlCore,
        callbackHandler: Handler,
        private val loop: Boolean,
    ) {
        private val extractor = MediaExtractor()
        private val decoder: MediaCodec
        private val oesTex: Int
        private val st: SurfaceTexture
        private val surface: Surface
        private val texMatrix = FloatArray(16)
        private val info = MediaCodec.BufferInfo()

        private val lock = ReentrantLock()
        private val frameAvailable = lock.newCondition()
        private var pendingFrame = false

        private var inputEos = false
        private var outputEos = false
        private var currentPtsUs = -1L
        private var loopOffsetUs = 0L
        private var videoDurationUs = 1_000_000L
        private var videoW = 0
        private var videoH = 0
        private var lastFbo: CameraGlCore.Fbo? = null
        private var ownedFbo: CameraGlCore.Fbo? = null

        init {
            val retriever = MediaMetadataRetriever()
            runCatching {
                retriever.setDataSource(context, uri)
                val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                videoDurationUs = (durMs * 1000L).coerceAtLeast(1_000_000L)
                videoW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                videoH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) {
                    val tmp = videoW; videoW = videoH; videoH = tmp
                }
            }
            runCatching { retriever.release() }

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
            require(trackIndex >= 0 && trackFormat != null) { "No video track" }
            extractor.selectTrack(trackIndex)
            if (videoW <= 0) videoW = trackFormat.getInteger(MediaFormat.KEY_WIDTH)
            if (videoH <= 0) videoH = trackFormat.getInteger(MediaFormat.KEY_HEIGHT)
            // Keep decoded frames deterministic on offline non-display SurfaceTexture.
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                trackFormat.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
            }

            oesTex = core.createOesTexture()
            st = SurfaceTexture(oesTex)
            st.setOnFrameAvailableListener({
                lock.withLock {
                    pendingFrame = true
                    frameAvailable.signalAll()
                }
            }, callbackHandler)
            surface = Surface(st)

            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(trackFormat, surface, null, 0)
            decoder.start()
        }

        fun decodeToTexture(targetUs: Long): CameraGlCore.Fbo? {
            if (outputEos && !loop) return lastFbo
            var guard = 0
            while (currentPtsUs + loopOffsetUs < targetUs && guard < 80) {
                guard++
                // Saturate hardware decoder input queue before polling output.
                var pumped = 0
                while (!inputEos && pumped < 6) {
                    val inIdx = decoder.dequeueInputBuffer(0)
                    if (inIdx < 0) break
                    pumped++
                    val inBuf = decoder.getInputBuffer(inIdx)!!
                    val size = extractor.readSampleData(inBuf, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEos = true
                    } else {
                        decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, 2_000)
                if (outIdx >= 0) {
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val hasFrame = info.size > 0
                    if (hasFrame) {
                        val pts = info.presentationTimeUs
                        currentPtsUs = pts
                        // Skip rendering intermediate frames that are well behind targetUs.
                        val skipDraw = !isEos && (pts + loopOffsetUs < targetUs - 16_000L)
                        if (skipDraw) {
                            decoder.releaseOutputBuffer(outIdx, false)
                        } else {
                            decoder.releaseOutputBuffer(outIdx, true)
                            if (awaitFrame()) {
                                st.updateTexImage()
                                st.getTransformMatrix(texMatrix)
                                val target = core.ensureOwnedFbo(ownedFbo, max(2, videoW), max(2, videoH)).also { ownedFbo = it }
                                lastFbo = core.importOesFrame(oesTex, texMatrix, max(2, videoW), max(2, videoH), target)
                            }
                        }
                    } else {
                        decoder.releaseOutputBuffer(outIdx, false)
                    }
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
                    if (!loop) break
                }
            }
            return lastFbo
        }

        private fun awaitFrame(): Boolean {
            lock.withLock {
                var remainingNs = TimeUnit.MILLISECONDS.toNanos(50)
                while (!pendingFrame && remainingNs > 0L) {
                    remainingNs = frameAvailable.awaitNanos(remainingNs)
                }
                if (pendingFrame) {
                    pendingFrame = false
                    return true
                }
                return false
            }
        }

        fun release() {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            runCatching { extractor.release() }
            runCatching { surface.release() }
            runCatching { st.setOnFrameAvailableListener(null) }
            runCatching { st.release() }
            core.deleteOwnedFbo(ownedFbo)
            ownedFbo = null
            lastFbo = null
            if (oesTex != 0) GLES30.glDeleteTextures(1, intArrayOf(oesTex), 0)
        }
    }
}
