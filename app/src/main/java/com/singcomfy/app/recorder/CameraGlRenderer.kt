package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offscreen EGL 1.4 + OpenGL ES 3.0 GPU camera effects renderer for Android.
 * Owns a dedicated single-thread GL executor so the EGL context stays permanently bound
 * on one thread, and reuses double-buffered output Bitmaps + FBOs + textures.
 */
internal class CameraGlRenderer : Closeable {
    companion object {
        private const val TAG = "CameraGlRenderer"
        private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
    }

    private data class FboTarget(
        val fbo: Int,
        val tex: Int,
        var width: Int,
        var height: Int,
    )

    internal data class SegMaskFrame(
        val buffer: ByteBuffer,
        val width: Int,
        val height: Int,
        val generation: Long,
    )

    private val glExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SingComfy-CameraGL").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean(false)
    @Volatile var available: Boolean = false
        private set

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var matteProg = 0
    private var bokehProg = 0
    private var compositeProg = 0
    private var vaoId = 0

    // Cached uniform locations (avoids per-frame glGetUniformLocation driver calls)
    private var mCameraLoc = -1
    private var mRawMaskLoc = -1
    private var mFlipYLoc = -1
    private var mTexelLoc = -1
    private var bCameraLoc = -1
    private var bMatteLoc = -1
    private var bFlipYLoc = -1
    private var bTexelLoc = -1
    private var bRadiusLoc = -1
    private var cFgLoc = -1
    private var cMatteLoc = -1
    private var cBokehLoc = -1
    private var cBackdropLoc = -1
    private var cLutLoc = -1
    private var cFlipYLoc = -1
    private var cBgModeLoc = -1
    private var cHasMatteLoc = -1
    private var cHasBackdropLoc = -1
    private var cBackdropUvLoc = -1
    private var cFillLightLoc = -1
    private var cLutStrengthLoc = -1
    private var cUseLutLoc = -1

    private var cameraTex = 0
    private var segMaskTex = 0
    private var backdropTex = 0
    private val lutTextures = EnumMap<CameraLook, Int>(CameraLook::class.java)

    private var matteFbo: FboTarget? = null
    private var bokehFbo: FboTarget? = null
    private var outputFbo: FboTarget? = null

    private val outBitmaps = arrayOfNulls<Bitmap>(2)
    private var outIndex = 0
    private var readbackBuf: ByteBuffer? = null
    private var curWidth = 0
    private var curHeight = 0

    private var lastMaskGen = -1L
    private var hasSegMask = false
    private var lastBackdropRef: Bitmap? = null
    private var lastBackdropGen = -1

    init {
        available = runCatching {
            glExecutor.submit<Boolean> { initGlOnThread() }.get(5, TimeUnit.SECONDS)
        }.getOrElse {
            Log.w(TAG, "OpenGL ES 3.0 init failed, will use fallback", it)
            false
        }
    }

    private fun initGlOnThread(): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val es3Attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        var ok = EGL14.eglChooseConfig(eglDisplay, es3Attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0
        if (!ok) {
            val es2Attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE,
            )
            ok = EGL14.eglChooseConfig(eglDisplay, es2Attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0
        }
        val config = configs[0] ?: return false

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false

        val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, config, pbufAttribs, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false

        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false

        matteProg = createProgram(CameraShaders.QUAD_VERT, CameraShaders.MATTE_FRAG)
        bokehProg = createProgram(CameraShaders.QUAD_VERT, CameraShaders.BOKEH_FRAG)
        compositeProg = createProgram(CameraShaders.QUAD_VERT, CameraShaders.COMPOSITE_FRAG)
        if (matteProg == 0 || bokehProg == 0 || compositeProg == 0) {
            releaseGlOnThread()
            return false
        }
        mCameraLoc = GLES30.glGetUniformLocation(matteProg, "uCamera")
        mRawMaskLoc = GLES30.glGetUniformLocation(matteProg, "uRawMask")
        mFlipYLoc = GLES30.glGetUniformLocation(matteProg, "uFlipY")
        mTexelLoc = GLES30.glGetUniformLocation(matteProg, "uTexelSize")
        bCameraLoc = GLES30.glGetUniformLocation(bokehProg, "uCamera")
        bMatteLoc = GLES30.glGetUniformLocation(bokehProg, "uMatte")
        bFlipYLoc = GLES30.glGetUniformLocation(bokehProg, "uFlipY")
        bTexelLoc = GLES30.glGetUniformLocation(bokehProg, "uTexelSize")
        bRadiusLoc = GLES30.glGetUniformLocation(bokehProg, "uRadius")
        cFgLoc = GLES30.glGetUniformLocation(compositeProg, "uForeground")
        cMatteLoc = GLES30.glGetUniformLocation(compositeProg, "uMatte")
        cBokehLoc = GLES30.glGetUniformLocation(compositeProg, "uBokeh")
        cBackdropLoc = GLES30.glGetUniformLocation(compositeProg, "uBackdrop")
        cLutLoc = GLES30.glGetUniformLocation(compositeProg, "uLut")
        cFlipYLoc = GLES30.glGetUniformLocation(compositeProg, "uFlipY")
        cBgModeLoc = GLES30.glGetUniformLocation(compositeProg, "uBgMode")
        cHasMatteLoc = GLES30.glGetUniformLocation(compositeProg, "uHasMatte")
        cHasBackdropLoc = GLES30.glGetUniformLocation(compositeProg, "uHasBackdrop")
        cBackdropUvLoc = GLES30.glGetUniformLocation(compositeProg, "uBackdropUvRect")
        cFillLightLoc = GLES30.glGetUniformLocation(compositeProg, "uFillLight")
        cLutStrengthLoc = GLES30.glGetUniformLocation(compositeProg, "uLutStrength")
        cUseLutLoc = GLES30.glGetUniformLocation(compositeProg, "uUseLut")

        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vaoId = vaoArr[0]

        cameraTex = createTex2D()
        segMaskTex = createTex2D()
        backdropTex = createTex2D()
        return true
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) return 0
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun createProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES30.glDeleteShader(vs)
            if (fs != 0) GLES30.glDeleteShader(fs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun createTex2D(): Int {
        val arr = IntArray(1)
        GLES30.glGenTextures(1, arr, 0)
        val tex = arr[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return tex
    }

    private fun createFbo(width: Int, height: Int): FboTarget {
        val tex = createTex2D()
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        val fboArr = IntArray(1)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        val fbo = fboArr[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return FboTarget(fbo, tex, width, height)
    }

    private fun resizeFbo(target: FboTarget, width: Int, height: Int) {
        if (target.width == width && target.height == height) return
        target.width = width
        target.height = height
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.tex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
    }

    private fun ensureSize(w: Int, h: Int) {
        val halfW = max(2, (w / 2f).roundToInt())
        val halfH = max(2, (h / 2f).roundToInt())
        if (matteFbo == null) {
            matteFbo = createFbo(halfW, halfH)
            bokehFbo = createFbo(halfW, halfH)
            outputFbo = createFbo(w, h)
        } else {
            resizeFbo(matteFbo!!, halfW, halfH)
            resizeFbo(bokehFbo!!, halfW, halfH)
            resizeFbo(outputFbo!!, w, h)
        }
        if (curWidth != w || curHeight != h) {
            curWidth = w
            curHeight = h
            outBitmaps[0] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            outBitmaps[1] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            readbackBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        }
    }

    private fun getLutTexture(look: CameraLook): Int {
        lutTextures[look]?.let { return it }
        val arr = IntArray(1)
        GLES30.glGenTextures(1, arr, 0)
        val tex = arr[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        val data = CameraLut.getLut3D(look)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
            CameraLut.LUT_SIZE, CameraLut.LUT_SIZE, CameraLut.LUT_SIZE,
            0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, data,
        )
        lutTextures[look] = tex
        return tex
    }

    fun render(
        frame: Bitmap,
        fx: CameraSettings,
        segMask: SegMaskFrame?,
        backdrop: Bitmap?,
        backdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
        backdropZoom: Float = 1f,
    ): Bitmap? {
        if (!available || closed.get()) return null
        return runCatching {
            glExecutor.submit<Bitmap?> {
                renderOnThread(frame, fx, segMask, backdrop, backdropFocus, backdropZoom)
            }.get()
        }.getOrElse {
            Log.e(TAG, "GL render failed", it)
            null
        }
    }

    private fun renderOnThread(
        frame: Bitmap,
        fx: CameraSettings,
        segMask: SegMaskFrame?,
        backdrop: Bitmap?,
        backdropFocus: NormalizedPoint,
        backdropZoom: Float,
    ): Bitmap? {
        if (closed.get() || eglContext == EGL14.EGL_NO_CONTEXT) return null
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null

        ensureSize(w, h)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTex)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, frame, 0)

        val bgMode = when (fx.scene) {
            CameraScene.None -> 0
            CameraScene.Blur -> 1
            CameraScene.Replace -> 2
        }
        if (bgMode != 0 && segMask != null && segMask.generation != lastMaskGen) {
            lastMaskGen = segMask.generation
            synchronized(segMask.buffer) {
                segMask.buffer.rewind()
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, segMaskTex)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, segMask.width, segMask.height, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, segMask.buffer,
                )
            }
            hasSegMask = true
        } else if (bgMode == 0 || segMask == null) {
            if (segMask == null) hasSegMask = false
        }

        GLES30.glBindVertexArray(vaoId)

        // --- PASS 1: Joint-Bilateral Edge-Refined Matte ---
        val mFbo = matteFbo
        val matteReady = bgMode != 0 && hasSegMask && mFbo != null
        if (matteReady) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, mFbo.fbo)
            GLES30.glViewport(0, 0, mFbo.width, mFbo.height)
            GLES30.glUseProgram(matteProg)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTex)
            GLES30.glUniform1i(mCameraLoc, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, segMaskTex)
            GLES30.glUniform1i(mRawMaskLoc, 1)

            GLES30.glUniform1f(mFlipYLoc, 0f)
            GLES30.glUniform2f(mTexelLoc, 1f / mFbo.width, 1f / mFbo.height)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        // --- Optional Backdrop Texture Upload (Replace mode with focal-point crop) ---
        var hasBackdrop = false
        var bgOx = 0f
        var bgOy = 0f
        var bgSx = 1f
        var bgSy = 1f
        if (bgMode == 2 && backdrop != null && !backdrop.isRecycled && backdrop.width > 0 && backdrop.height > 0) {
            val curGen = backdrop.generationId
            if (backdrop !== lastBackdropRef || curGen != lastBackdropGen) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, backdrop, 0)
                lastBackdropRef = backdrop
                lastBackdropGen = curGen
            }
            val fxPt = backdropFocus.x.coerceIn(0f, 1f)
            val fyPt = backdropFocus.y.coerceIn(0f, 1f)
            val zoom = backdropZoom.coerceIn(1f, 3f)
            val srcAspect = backdrop.width.toFloat() / backdrop.height.toFloat()
            val dstAspect = w.toFloat() / h.toFloat()
            if (srcAspect > dstAspect) {
                bgSx = (dstAspect / srcAspect) / zoom
                bgSy = 1f / zoom
            } else {
                bgSx = 1f / zoom
                bgSy = (srcAspect / dstAspect) / zoom
            }
            bgOx = (fxPt - bgSx * 0.5f).coerceIn(0f, 1f - bgSx)
            bgOy = (fyPt - bgSy * 0.5f).coerceIn(0f, 1f - bgSy)
            hasBackdrop = true
        }

        // --- PASS 2: Circular Disc Bokeh ---
        val bkFbo = bokehFbo
        if (matteReady && (bgMode == 1 || (bgMode == 2 && !hasBackdrop)) && bkFbo != null) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bkFbo.fbo)
            GLES30.glViewport(0, 0, bkFbo.width, bkFbo.height)
            GLES30.glUseProgram(bokehProg)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTex)
            GLES30.glUniform1i(bCameraLoc, 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mFbo.tex)
            GLES30.glUniform1i(bMatteLoc, 1)

            GLES30.glUniform1f(bFlipYLoc, 0f)
            GLES30.glUniform2f(bTexelLoc, 1f / bkFbo.width, 1f / bkFbo.height)
            val radius = max(8f, min(20f, min(bkFbo.width, bkFbo.height) * 0.032f))
            GLES30.glUniform1f(bRadiusLoc, radius)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        // --- PASS 3: Composite + Filmic Fill Light + 3D LUT Color Grading ---
        val outFbo = outputFbo ?: return null
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo.fbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(compositeProg)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTex)
        GLES30.glUniform1i(cFgLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mFbo?.tex ?: segMaskTex)
        GLES30.glUniform1i(cMatteLoc, 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bkFbo?.tex ?: cameraTex)
        GLES30.glUniform1i(cBokehLoc, 2)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropTex)
        GLES30.glUniform1i(cBackdropLoc, 3)

        val useLut = fx.look != CameraLook.Original
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, getLutTexture(fx.look))
        GLES30.glUniform1i(cLutLoc, 4)

        GLES30.glUniform1f(cFlipYLoc, 0f)
        GLES30.glUniform1i(cBgModeLoc, bgMode)
        GLES30.glUniform1f(cHasMatteLoc, if (matteReady) 1f else 0f)
        GLES30.glUniform1f(cHasBackdropLoc, if (hasBackdrop) 1f else 0f)
        GLES30.glUniform4f(cBackdropUvLoc, bgOx, bgOy, bgSx, bgSy)
        GLES30.glUniform1f(cFillLightLoc, fx.light)
        GLES30.glUniform1f(cLutStrengthLoc, fx.strength)
        GLES30.glUniform1f(cUseLutLoc, if (useLut) 1f else 0f)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        val buf = readbackBuf ?: return null
        buf.rewind()
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glBindVertexArray(0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        outIndex = (outIndex + 1) and 1
        val outBmp = outBitmaps[outIndex] ?: return null
        buf.rewind()
        outBmp.copyPixelsFromBuffer(buf)
        return outBmp
    }

    private fun deleteFbo(target: FboTarget?) {
        if (target == null) return
        GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(target.tex), 0)
    }

    private fun releaseGlOnThread() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            for (prog in intArrayOf(matteProg, bokehProg, compositeProg)) {
                if (prog != 0) GLES30.glDeleteProgram(prog)
            }
            val texList = mutableListOf<Int>()
            for (t in intArrayOf(cameraTex, segMaskTex, backdropTex)) {
                if (t != 0) texList.add(t)
            }
            texList.addAll(lutTextures.values)
            if (texList.isNotEmpty()) {
                val arr = texList.toIntArray()
                GLES30.glDeleteTextures(arr.size, arr, 0)
            }
            lutTextures.clear()
            deleteFbo(matteFbo)
            deleteFbo(bokehFbo)
            deleteFbo(outputFbo)
            matteFbo = null
            bokehFbo = null
            outputFbo = null
            if (vaoId != 0) {
                GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
                vaoId = 0
            }
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        outBitmaps[0] = null
        outBitmaps[1] = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        available = false
        runCatching {
            glExecutor.submit { releaseGlOnThread() }.get(2, TimeUnit.SECONDS)
        }
        glExecutor.shutdown()
    }
}
