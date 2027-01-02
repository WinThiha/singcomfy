package com.singcomfy.app.recorder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Real-time GPU-filtered camera video preview for RecorderReviewScreen.
 *
 * Pipeline: muted MediaPlayer -> SurfaceTexture (OES) -> CameraGlCore (matte, bokeh,
 * fill light, 3D LUT) -> EGL window TextureView. Preserves the existing audio-master
 * MediaPlayer clock and updates live on FX slider changes even while paused.
 */
@Composable
internal fun ReviewCameraSurface(
    file: File,
    cameraEffects: CameraEffectsSnapshot,
    backdropFocus: NormalizedPoint,
    backdropBitmap: Bitmap?,
    backdropVideoUri: Uri?,
    cropToFill: Boolean,
    modifier: Modifier = Modifier,
    onPlayerReady: (MediaPlayer) -> Unit,
    onPlayerReleased: (MediaPlayer) -> Unit,
    onUnsupported: () -> Unit = {},
) {
    val latestOnReady by rememberUpdatedState(onPlayerReady)
    val latestOnReleased by rememberUpdatedState(onPlayerReleased)
    val latestOnUnsupported by rememberUpdatedState(onUnsupported)
    val holderRef = androidx.compose.runtime.remember(file.absolutePath) {
        java.util.concurrent.atomic.AtomicReference<ReviewCameraGlHost?>(null)
    }

    LaunchedEffect(cameraEffects, backdropFocus, backdropBitmap, backdropVideoUri, cropToFill) {
        holderRef.get()?.updateParams(
            fx = cameraEffects,
            focus = backdropFocus,
            backdrop = backdropBitmap,
            backdropVideo = backdropVideoUri,
            crop = cropToFill,
        )
    }

    AndroidView(
        factory = { ctx ->
            val host = ReviewCameraGlHost(
                context = ctx.applicationContext,
                videoFile = file,
                initialFx = cameraEffects,
                initialFocus = backdropFocus,
                initialBackdrop = backdropBitmap,
                initialBackdropVideo = backdropVideoUri,
                initialCrop = cropToFill,
                onReady = { latestOnReady(it) },
                onReleased = { latestOnReleased(it) },
                onUnsupported = { latestOnUnsupported() },
            )
            holderRef.set(host)
            TextureView(ctx).apply {
                isOpaque = false
                tag = host
                surfaceTextureListener = host
            }
        },
        onRelease = { view ->
            val host = view.tag as? ReviewCameraGlHost
            view.tag = null
            holderRef.compareAndSet(host, null)
            host?.shutdown()
        },
        modifier = modifier,
    )
}

private class ReviewCameraGlHost(
    private val context: Context,
    private val videoFile: File,
    initialFx: CameraEffectsSnapshot,
    initialFocus: NormalizedPoint,
    initialBackdrop: Bitmap?,
    initialBackdropVideo: Uri?,
    initialCrop: Boolean,
    private val onReady: (MediaPlayer) -> Unit,
    private val onReleased: (MediaPlayer) -> Unit,
    private val onUnsupported: () -> Unit,
) : TextureView.SurfaceTextureListener {
    companion object {
        private const val TAG = "ReviewCameraSurface"
        private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
        private const val MASK_INTERVAL_MS = 72L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val glExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SingComfy-ReviewGL").apply { isDaemon = true }
    }
    private val released = AtomicBoolean(false)
    private val frameDirty = AtomicBoolean(false)
    private val renderPending = AtomicBoolean(false)
    private val paramGen = AtomicLong(0L)

    @Volatile private var fx: CameraEffectsSnapshot = initialFx
    @Volatile private var focus: NormalizedPoint = initialFocus
    @Volatile private var backdropBmp: Bitmap? = initialBackdrop
    @Volatile private var backdropVideoUri: Uri? = initialBackdropVideo
    @Volatile private var cropToFill: Boolean = initialCrop

    @Volatile private var viewW = 1
    @Volatile private var viewH = 1
    @Volatile private var videoW = 0
    @Volatile private var videoH = 0
    @Volatile private var hasDecodedFrame = false

    private var player: MediaPlayer? = null
    private var decoderSurface: Surface? = null
    private var decoderSt: SurfaceTexture? = null
    private var oesTex = 0
    private val texMatrix = FloatArray(16)

    // Optional video backdrop decoder (muted MediaPlayer -> SurfaceTexture -> OES 2D FBO)
    private var bgPlayer: MediaPlayer? = null
    private var bgSurface: Surface? = null
    private var bgSt: SurfaceTexture? = null
    private var bgOesTex = 0
    private var bgUriBound: Uri? = null
    private val bgTexMatrix = FloatArray(16)
    private var bgW = 0
    private var bgH = 0
    private val bgDirty = AtomicBoolean(false)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private val core = CameraGlCore()
    private var studio: CameraStudio? = null
    private var lastCamera2d: CameraGlCore.Fbo? = null
    private var lastMaskSubmitMs = 0L
    private var lastMaskGenSeen = -1L

    fun updateParams(
        fx: CameraEffectsSnapshot,
        focus: NormalizedPoint,
        backdrop: Bitmap?,
        backdropVideo: Uri?,
        crop: Boolean,
    ) {
        val prevScene = this.fx.scene
        this.fx = fx
        this.focus = focus
        this.backdropBmp = backdrop
        this.backdropVideoUri = backdropVideo
        this.cropToFill = crop
        paramGen.incrementAndGet()
        if (fx.scene != prevScene && fx.scene != CameraScene.None) {
            runCatching { studio?.resetTemporalState() }
            core.resetMaskState()
        }
        scheduleRender()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        if (released.get()) return
        glExecutor.execute {
            if (released.get()) return@execute
            if (!initEgl(surface)) {
                Log.e(TAG, "EGL init failed for ReviewCameraSurface")
                mainHandler.post { if (!released.get()) onUnsupported() }
                return@execute
            }
            if (!core.init()) {
                Log.e(TAG, "Shader init failed for ReviewCameraSurface")
                releaseGl()
                mainHandler.post { if (!released.get()) onUnsupported() }
                return@execute
            }
            oesTex = core.createOesTexture()
            val st = SurfaceTexture(oesTex)
            st.setOnFrameAvailableListener({
                frameDirty.set(true)
                scheduleRender()
            }, mainHandler)
            decoderSt = st
            val ds = Surface(st)
            decoderSurface = ds

            mainHandler.post {
                if (released.get()) return@post
                val mp = MediaPlayer()
                player = mp
                runCatching {
                    mp.setDataSource(videoFile.absolutePath)
                    mp.setSurface(ds)
                    mp.setVolume(0f, 0f)
                    mp.isLooping = false
                    mp.setOnVideoSizeChangedListener { _, vw, vh ->
                        if (vw > 0 && vh > 0) {
                            videoW = vw
                            videoH = vh
                            scheduleRender()
                        }
                    }
                    mp.setOnPreparedListener { prepared ->
                        if (released.get() || player !== prepared) return@setOnPreparedListener
                        videoW = prepared.videoWidth.coerceAtLeast(1)
                        videoH = prepared.videoHeight.coerceAtLeast(1)
                        onReady(prepared)
                    }
                    mp.setOnErrorListener { failed, what, extra ->
                        if (released.get() || player !== failed) return@setOnErrorListener true
                        Log.e(TAG, "MediaPlayer async error for ReviewCameraSurface what=$what extra=$extra")
                        releasePlayers()
                        onUnsupported()
                        true
                    }
                    mp.prepareAsync()
                }.onFailure {
                    Log.e(TAG, "MediaPlayer failed for ReviewCameraSurface", it)
                    releasePlayers()
                    mainHandler.post { if (!released.get()) onUnsupported() }
                }
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        scheduleRender()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        shutdown()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun scheduleRender() {
        if (released.get()) return
        if (!renderPending.compareAndSet(false, true)) return
        runCatching {
            glExecutor.execute {
                renderPending.set(false)
                if (!released.get()) renderFrameOnGlThread()
            }
        }
    }

    private fun renderFrameOnGlThread() {
        if (eglContext == EGL14.EGL_NO_CONTEXT || eglSurface == EGL14.EGL_NO_SURFACE || !core.ready) return
        val curFx = fx
        val st = decoderSt ?: return
        val frameArrived = frameDirty.getAndSet(false)
        if (frameArrived) {
            runCatching {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
                val vw = videoW.coerceAtLeast(2)
                val vh = videoH.coerceAtLeast(2)
                lastCamera2d = core.importOesFrame(oesTex, texMatrix, vw, vh)
                hasDecodedFrame = true
            }
        }
        val camFbo = lastCamera2d ?: return
        if (!hasDecodedFrame) return

        // Manage optional looping video backdrop texture inside GL thread
        val wantBgVideo = curFx.scene == CameraScene.Replace && backdropVideoUri != null
        if (wantBgVideo && backdropVideoUri != bgUriBound) {
            releaseBgVideo()
            setupBgVideo(backdropVideoUri!!)
        } else if (!wantBgVideo && bgUriBound != null) {
            releaseBgVideo()
        }
        var bgTexId = 0
        if (wantBgVideo && bgDirty.getAndSet(false)) {
            bgSt?.let { bst ->
                runCatching {
                    bst.updateTexImage()
                    bst.getTransformMatrix(bgTexMatrix)
                }
            }
        }
        // If we have an OES bg video, convert it into a 2D texture via a temporary read or reuse CameraStudio fallback.
        val resolvedBackdropBmp = if (wantBgVideo) {
            val s = ensureStudio()
            s.currentVideoBackdrop(backdropVideoUri!!, SystemClock.uptimeMillis())
        } else {
            backdropBmp
        }
        bgTexId = 0

        // Async segmentation for Blur / Replace (runs on MediaPipe worker; never blocks display thread)
        val mask = if (curFx.scene != CameraScene.None) {
            val s = ensureStudio()
            val now = SystemClock.uptimeMillis()
            if (now - lastMaskSubmitMs >= MASK_INTERVAL_MS) {
                lastMaskSubmitMs = now
                val sample = core.readSmallSample(camFbo.tex, camFbo.width, camFbo.height, 256)
                if (sample != null) {
                    s.submitAsyncMask(sample) { scheduleRender() }
                }
            }
            s.currentSegMask()
        } else {
            null
        }
        if (mask != null && mask.generation != lastMaskGenSeen) {
            lastMaskGenSeen = mask.generation
        }

        val finalTex = core.applyEffects(
            cameraTex = camFbo.tex,
            width = camFbo.width,
            height = camFbo.height,
            fx = curFx,
            segMask = mask,
            backdrop = resolvedBackdropBmp,
            backdropFocus = focus,
            backdropTexOverride = bgTexId,
            backdropWidth = bgW,
            backdropHeight = bgH,
        )

        val dw = viewW.coerceAtLeast(1)
        val dh = viewH.coerceAtLeast(1)
        val uv = if (cropToFill) {
            core.coverUvRect(camFbo.width, camFbo.height, dw, dh)
        } else {
            floatArrayOf(0f, 0f, 1f, 1f)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glClearColor(0.05f, 0.04f, 0.08f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        core.drawBlit(finalTex, 0, 0, 0, dw, dh, uv[0], uv[1], uv[2], uv[3], flipY = false)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)

        // While Replace/Blur waits for a fresh mask update, schedule one follow-up draw.
        if (curFx.scene != CameraScene.None && mask == null) {
            mainHandler.postDelayed({ scheduleRender() }, 60L)
        }
    }

    private fun ensureStudio(): CameraStudio {
        studio?.let { return it }
        return CameraStudio(context).also { studio = it }
    }

    private fun setupBgVideo(uri: Uri) {
        bgUriBound = uri
        // Video backdrop frames are decoded asynchronously by CameraStudio.currentVideoBackdrop.
    }

    private fun releaseBgVideo() {
        bgUriBound = null
        val p = bgPlayer
        bgPlayer = null
        if (p != null) {
            mainHandler.post {
                runCatching { if (p.isPlaying) p.stop() }
                runCatching { p.release() }
            }
        }
        runCatching { bgSurface?.release() }
        bgSurface = null
        runCatching { bgSt?.release() }
        bgSt = null
        if (bgOesTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(bgOesTex), 0)
            bgOesTex = 0
        }
        bgW = 0; bgH = 0
    }

    private fun initEgl(outputSt: SurfaceTexture): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) || num[0] == 0) {
            return false
        }
        val config = configs[0] ?: return false
        eglContext = EGL14.eglCreateContext(
            eglDisplay, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, config, outputSt, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false
        return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    private fun releasePlayers() {
        val mp = player
        player = null
        if (mp != null) {
            onReleased(mp)
            runCatching { mp.setOnPreparedListener(null) }
            runCatching { mp.setOnSeekCompleteListener(null) }
            runCatching { mp.setOnVideoSizeChangedListener(null) }
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }

    private fun releaseGl() {
        releaseBgVideo()
        runCatching { decoderSurface?.release() }
        decoderSurface = null
        runCatching { decoderSt?.setOnFrameAvailableListener(null) }
        runCatching { decoderSt?.release() }
        decoderSt = null
        if (oesTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTex), 0)
            oesTex = 0
        }
        core.release()
        runCatching { studio?.close() }
        studio = null
        lastCamera2d = null
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    fun shutdown() {
        if (!released.compareAndSet(false, true)) return
        // Release MediaPlayer on main thread before tearing down its decoder Surface on the GL thread.
        mainHandler.post {
            releasePlayers()
            runCatching {
                glExecutor.execute {
                    releaseGl()
                    glExecutor.shutdown()
                }
            }.onFailure {
                glExecutor.shutdown()
            }
        }
    }
}
