package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared GLES 3.0 texture-to-texture camera effects core used by both
 * ReviewCameraSurface (real-time Review preview) and GpuVideoExporter (Surface-to-Surface export).
 *
 * Caller must invoke all methods on the thread that owns the current EGL context.
 */
internal class CameraGlCore {
    companion object {
        private const val TAG = "CameraGlCore"
    }

    data class Fbo(
        val fbo: Int,
        val tex: Int,
        var width: Int,
        var height: Int,
    )

    private var oesProg = 0
    private var matteProg = 0
    private var bokehProg = 0
    private var compositeProg = 0
    private var blitProg = 0
    private var shapeProg = 0
    private var vaoId = 0

    // Cached uniform locations
    private var oesTexLoc = -1
    private var oesMatrixLoc = -1

    private var mCameraLoc = -1
    private var mRawMaskLoc = -1
    private var mFlipYLoc = -1
    private var mFlipMaskYLoc = -1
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
    private var cFlipBackdropYLoc = -1
    private var cBackdropUvLoc = -1
    private var cFillLightLoc = -1
    private var cLutStrengthLoc = -1
    private var cUseLutLoc = -1

    private var blitTexLoc = -1
    private var blitUvRectLoc = -1
    private var blitFlipYLoc = -1
    private var blitDimLoc = -1

    private var sQuadSizeLoc = -1
    private var sUvRectLoc = -1
    private var sInnerMinLoc = -1
    private var sInnerSizeLoc = -1
    private var sTexLoc = -1
    private var sCenterLoc = -1
    private var sHalfSizeLoc = -1
    private var sRadiusLoc = -1
    private var sBorderWidthLoc = -1
    private var sBorderColorLoc = -1
    private var sGlowWidthLoc = -1
    private var sGlowColorLoc = -1
    private var sShadowAlphaLoc = -1
    private var sShadowOffsetLoc = -1

    private var segMaskTex = 0
    private var backdropTex = 0
    private val lutTextures = EnumMap<CameraLook, Int>(CameraLook::class.java)

    private var camera2dFbo: Fbo? = null
    private var matteFbo: Fbo? = null
    private var bokehFbo: Fbo? = null
    private var effectFbo: Fbo? = null
    private var sampleFbo: Fbo? = null
    private var blurFbo: Fbo? = null
    private var containFbo: Fbo? = null
    private var watermarkTex = 0
    private var watermarkW = 0
    private var watermarkH = 0
    private var dividerTex = 0
    private var vignetteTex = 0
    private var titleTex = 0
    private var titleW = 0
    private var titleH = 0
    private var eqTex = 0
    private var eqW = 0
    private var eqH = 0

    private var sampleBuf: ByteBuffer? = null
    private var lastMaskGen = -1L
    private var hasSegMask = false
    private var lastBackdropRef: Bitmap? = null
    private var lastBackdropGen = -1

    var ready: Boolean = false
        private set

    fun init(): Boolean {
        oesProg = createProgram(CameraShaders.OES_VERT, CameraShaders.OES_FRAG)
        matteProg = createProgram(CameraShaders.QUAD_VERT, CameraShaders.MATTE_FRAG)
        bokehProg = createProgram(CameraShaders.QUAD_VERT, CameraShaders.BOKEH_FRAG)
        compositeProg = createProgram(CameraShaders.QUAD_VERT, CameraShaders.COMPOSITE_FRAG)
        blitProg = createProgram(CameraShaders.BLIT_VERT, CameraShaders.BLIT_FRAG)
        shapeProg = createProgram(CameraShaders.SHAPE_VERT, CameraShaders.SHAPE_FRAG)
        if (oesProg == 0 || matteProg == 0 || bokehProg == 0 || compositeProg == 0 || blitProg == 0 || shapeProg == 0) {
            release()
            return false
        }

        oesTexLoc = GLES30.glGetUniformLocation(oesProg, "uExternal")
        oesMatrixLoc = GLES30.glGetUniformLocation(oesProg, "uTexMatrix")

        mCameraLoc = GLES30.glGetUniformLocation(matteProg, "uCamera")
        mRawMaskLoc = GLES30.glGetUniformLocation(matteProg, "uRawMask")
        mFlipYLoc = GLES30.glGetUniformLocation(matteProg, "uFlipY")
        mFlipMaskYLoc = GLES30.glGetUniformLocation(matteProg, "uFlipMaskY")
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
        cFlipBackdropYLoc = GLES30.glGetUniformLocation(compositeProg, "uFlipBackdropY")
        cBackdropUvLoc = GLES30.glGetUniformLocation(compositeProg, "uBackdropUvRect")
        cFillLightLoc = GLES30.glGetUniformLocation(compositeProg, "uFillLight")
        cLutStrengthLoc = GLES30.glGetUniformLocation(compositeProg, "uLutStrength")
        cUseLutLoc = GLES30.glGetUniformLocation(compositeProg, "uUseLut")

        blitTexLoc = GLES30.glGetUniformLocation(blitProg, "uTex")
        blitUvRectLoc = GLES30.glGetUniformLocation(blitProg, "uUvRect")
        blitFlipYLoc = GLES30.glGetUniformLocation(blitProg, "uFlipY")
        blitDimLoc = GLES30.glGetUniformLocation(blitProg, "uDim")

        sQuadSizeLoc = GLES30.glGetUniformLocation(shapeProg, "uQuadSizePx")
        sUvRectLoc = GLES30.glGetUniformLocation(shapeProg, "uUvRect")
        sInnerMinLoc = GLES30.glGetUniformLocation(shapeProg, "uInnerMinPx")
        sInnerSizeLoc = GLES30.glGetUniformLocation(shapeProg, "uInnerSizePx")
        sTexLoc = GLES30.glGetUniformLocation(shapeProg, "uTex")
        sCenterLoc = GLES30.glGetUniformLocation(shapeProg, "uCenterPx")
        sHalfSizeLoc = GLES30.glGetUniformLocation(shapeProg, "uHalfSizePx")
        sRadiusLoc = GLES30.glGetUniformLocation(shapeProg, "uRadiusPx")
        sBorderWidthLoc = GLES30.glGetUniformLocation(shapeProg, "uBorderWidthPx")
        sBorderColorLoc = GLES30.glGetUniformLocation(shapeProg, "uBorderColor")
        sGlowWidthLoc = GLES30.glGetUniformLocation(shapeProg, "uGlowWidthPx")
        sGlowColorLoc = GLES30.glGetUniformLocation(shapeProg, "uGlowColor")
        sShadowAlphaLoc = GLES30.glGetUniformLocation(shapeProg, "uShadowAlpha")
        sShadowOffsetLoc = GLES30.glGetUniformLocation(shapeProg, "uShadowOffsetPx")

        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vaoId = vaoArr[0]
        segMaskTex = createTex2D()
        backdropTex = createTex2D()
        ready = true
        return true
    }

    fun createOesTexture(): Int {
        val arr = IntArray(1)
        GLES30.glGenTextures(1, arr, 0)
        val tex = arr[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return tex
    }

    fun resetMaskState() {
        lastMaskGen = -1L
        hasSegMask = false
    }

    /** Allocates or resizes a caller-owned FBO (prevents multi-decoder texture clobbering). */
    fun ensureOwnedFbo(existing: Fbo?, width: Int, height: Int): Fbo =
        ensureFbo(existing, width.coerceAtLeast(2), height.coerceAtLeast(2))

    fun deleteOwnedFbo(target: Fbo?) = deleteFbo(target)

    /** Converts a SurfaceTexture OES frame into either an internal or caller-owned RGBA 2D texture. */
    fun importOesFrame(
        oesTex: Int,
        texMatrix: FloatArray,
        width: Int,
        height: Int,
        target: Fbo? = null,
    ): Fbo {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val dst = if (target != null) {
            ensureFbo(target, w, h)
        } else {
            ensureFbo(camera2dFbo, w, h).also { camera2dFbo = it }
        }
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dst.fbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(oesProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glUniform1i(oesTexLoc, 0)
        GLES30.glUniformMatrix4fv(oesMatrixLoc, 1, false, texMatrix, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return dst
    }

    /** Draws a contain-fitted frame over an ambient blurred fill into targetFbo (default screen 0). */
    fun drawContainWithAmbientBlur(
        srcTex: Int,
        srcW: Int,
        srcH: Int,
        vpX: Int,
        vpY: Int,
        vpW: Int,
        vpH: Int,
        targetFbo: Int = 0,
    ) {
        if (srcW <= 0 || srcH <= 0 || vpW <= 0 || vpH <= 0) return
        val bf = ensureFbo(blurFbo, 48, 36).also { blurFbo = it }
        drawBlit(srcTex, bf.fbo, 0, 0, bf.width, bf.height, 0f, 0f, 1f, 1f, flipY = false)
        drawBlit(bf.tex, targetFbo, vpX, vpY, vpW, vpH, 0f, 0f, 1f, 1f, flipY = false, dim = 0.52f)
        val scale = min(vpW.toFloat() / srcW, vpH.toFloat() / srcH)
        val rw = (srcW * scale).roundToInt().coerceAtLeast(1)
        val rh = (srcH * scale).roundToInt().coerceAtLeast(1)
        val rx = vpX + (vpW - rw) / 2
        val ry = vpY + (vpH - rh) / 2
        drawBlit(srcTex, targetFbo, rx, ry, rw, rh, 0f, 0f, 1f, 1f, flipY = false)
    }

    /** Renders a contain-with-ambient-blur frame into an internal reusable FBO for rounded-card clipping. */
    fun renderContainToFbo(srcTex: Int, srcW: Int, srcH: Int, dstW: Int, dstH: Int): Fbo {
        val fbo = ensureFbo(containFbo, dstW.coerceAtLeast(2), dstH.coerceAtLeast(2)).also { containFbo = it }
        drawContainWithAmbientBlur(srcTex, srcW, srcH, 0, 0, fbo.width, fbo.height, targetFbo = fbo.fbo)
        return fbo
    }

    /** Draws bottom vignette fade for Floating Card EQ ribbon legibility. */
    fun drawBottomVignette(outW: Int, outH: Int) {
        if (vignetteTex == 0) {
            val bmp = Bitmap.createBitmap(1, 64, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val p = android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, 64f,
                    intArrayOf(android.graphics.Color.TRANSPARENT, android.graphics.Color.argb(184, 8, 7, 13)),
                    null, android.graphics.Shader.TileMode.CLAMP,
                )
            }
            c.drawRect(0f, 0f, 1f, 64f, p)
            vignetteTex = createTex2D()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, vignetteTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
        }
        val vh = (outH * 0.28f).roundToInt().coerceAtLeast(1)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawBlit(vignetteTex, 0, 0, 0, outW, vh, 0f, 0f, 1f, 1f, flipY = true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Uploads a static title/song-pill overlay strip once. */
    fun setTitleStrip(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        if (titleTex == 0) titleTex = createTex2D()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, titleTex)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        titleW = bmp.width
        titleH = bmp.height
    }

    fun drawTitleStrip(x: Int, yBottomGl: Int, w: Int, h: Int) {
        if (titleTex == 0 || titleW <= 0 || titleH <= 0) return
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawBlit(titleTex, 0, x, yBottomGl, w, h, 0f, 0f, 1f, 1f, flipY = true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Uploads or updates the tiny dynamic EQ/waveform strip in place via texSubImage2D. */
    fun updateEqStrip(bmp: Bitmap) {
        if (bmp.isRecycled) return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        if (eqTex == 0 || eqW != bmp.width || eqH != bmp.height) {
            if (eqTex == 0) eqTex = createTex2D()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eqTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            eqW = bmp.width
            eqH = bmp.height
        } else {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, eqTex)
            GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, bmp)
        }
    }

    fun drawEqStrip(x: Int, yBottomGl: Int, w: Int, h: Int) {
        if (eqTex == 0 || eqW <= 0 || eqH <= 0) return
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawBlit(eqTex, 0, x, yBottomGl, w, h, 0f, 0f, 1f, 1f, flipY = true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Draws a textured rounded rectangle or circle with optional drop shadow, glow ring, and AA border. */
    fun drawShapedOverlay(
        srcTex: Int,
        innerLeftPx: Float,
        innerTopCanvasPx: Float,
        innerW: Float,
        innerH: Float,
        outH: Int,
        radiusPx: Float,
        uvRect: FloatArray,
        borderWidthPx: Float,
        borderColorArgb: Int,
        glowWidthPx: Float = 0f,
        glowColorArgb: Int = 0,
        shadowAlpha: Float = 0f,
        shadowOffsetYPx: Float = 0f,
    ) {
        val pad = max(max(borderWidthPx, glowWidthPx) + 4f, if (shadowAlpha > 0f) 24f else 4f)
        val innerBottomGl = outH.toFloat() - (innerTopCanvasPx + innerH)
        val vpX = (innerLeftPx - pad).toInt()
        val vpY = (innerBottomGl - pad).toInt()
        val vpW = (innerW + pad * 2f).roundToInt().coerceAtLeast(1)
        val vpH = (innerH + pad * 2f).roundToInt().coerceAtLeast(1)
        val innerMinX = innerLeftPx - vpX.toFloat()
        val innerMinY = innerBottomGl - vpY.toFloat()

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(vpX, vpY, vpW, vpH)
        GLES30.glUseProgram(shapeProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1i(sTexLoc, 0)
        GLES30.glUniform2f(sQuadSizeLoc, vpW.toFloat(), vpH.toFloat())
        GLES30.glUniform4f(sUvRectLoc, uvRect[0], uvRect[1], uvRect[2], uvRect[3])
        GLES30.glUniform2f(sInnerMinLoc, innerMinX, innerMinY)
        GLES30.glUniform2f(sInnerSizeLoc, innerW, innerH)
        GLES30.glUniform2f(sCenterLoc, innerMinX + innerW * 0.5f, innerMinY + innerH * 0.5f)
        GLES30.glUniform2f(sHalfSizeLoc, innerW * 0.5f, innerH * 0.5f)
        GLES30.glUniform1f(sRadiusLoc, radiusPx)
        GLES30.glUniform1f(sBorderWidthLoc, borderWidthPx)
        GLES30.glUniform4f(
            sBorderColorLoc,
            android.graphics.Color.red(borderColorArgb) / 255f,
            android.graphics.Color.green(borderColorArgb) / 255f,
            android.graphics.Color.blue(borderColorArgb) / 255f,
            android.graphics.Color.alpha(borderColorArgb) / 255f,
        )
        GLES30.glUniform1f(sGlowWidthLoc, glowWidthPx)
        GLES30.glUniform4f(
            sGlowColorLoc,
            android.graphics.Color.red(glowColorArgb) / 255f,
            android.graphics.Color.green(glowColorArgb) / 255f,
            android.graphics.Color.blue(glowColorArgb) / 255f,
            android.graphics.Color.alpha(glowColorArgb) / 255f,
        )
        GLES30.glUniform1f(sShadowAlphaLoc, shadowAlpha)
        GLES30.glUniform2f(sShadowOffsetLoc, 0f, -shadowOffsetYPx)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Uploads a transparent watermark strip once and blends it at top-left in OpenGL space. */
    fun setWatermarkBitmap(bmp: Bitmap?) {
        if (bmp == null || bmp.isRecycled) return
        if (watermarkTex == 0) watermarkTex = createTex2D()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, watermarkTex)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        watermarkW = bmp.width
        watermarkH = bmp.height
    }

    fun drawWatermark(outW: Int, outH: Int) {
        if (watermarkTex == 0 || watermarkW <= 0 || watermarkH <= 0) return
        val topY = (outH - watermarkH).coerceAtLeast(0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawBlit(watermarkTex, 0, 0, topY, watermarkW.coerceAtMost(outW), watermarkH.coerceAtMost(outH), 0f, 0f, 1f, 1f, flipY = true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Uploads and draws a 4-stop neon split divider matching RecordingStyles.drawSplit. */
    fun drawNeonDivider(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        palette: VisualizerPalette,
        vertical: Boolean,
    ) {
        if (dividerTex == 0) {
            val pal = RecorderVisualizers.colorsFor(palette)
            val bmp = Bitmap.createBitmap(if (vertical) 1 else 64, if (vertical) 64 else 1, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val p = android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(
                    0f, 0f, if (vertical) 0f else 64f, if (vertical) 64f else 0f,
                    intArrayOf(
                        android.graphics.Color.argb(45, android.graphics.Color.red(pal.primary), android.graphics.Color.green(pal.primary), android.graphics.Color.blue(pal.primary)),
                        pal.primary,
                        android.graphics.Color.argb(45, android.graphics.Color.red(pal.secondary), android.graphics.Color.green(pal.secondary), android.graphics.Color.blue(pal.secondary)),
                    ),
                    null, android.graphics.Shader.TileMode.CLAMP,
                )
            }
            c.drawRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), p)
            dividerTex = createTex2D()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, dividerTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
        }
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawBlit(dividerTex, 0, x, y, w, h, 0f, 0f, 1f, 1f, flipY = false)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Reads back a small <= 256 px upright RGBA bitmap sample from a 2D texture for MediaPipe. */
    fun readSmallSample(srcTex: Int, srcW: Int, srcH: Int, maxDim: Int = 256): Bitmap? {
        if (srcW <= 0 || srcH <= 0) return null
        val scale = min(1f, maxDim.toFloat() / max(srcW, srcH))
        val sw = max(2, (srcW * scale).roundToInt())
        val sh = max(2, (srcH * scale).roundToInt())
        val fbo = ensureFbo(sampleFbo, sw, sh).also { sampleFbo = it }
        drawBlit(srcTex, fbo.fbo, 0, 0, sw, sh, 0f, 0f, 1f, 1f, flipY = true)
        val bytes = sw * sh * 4
        val buf = sampleBuf?.takeIf { it.capacity() == bytes }
            ?: ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).also { sampleBuf = it }
        buf.rewind()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.fbo)
        GLES30.glReadPixels(0, 0, sw, sh, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        buf.rewind()
        bmp.copyPixelsFromBuffer(buf)
        return bmp
    }

    /**
     * Runs the camera effects pipeline from a 2D RGBA texture into an internal RGBA 2D FBO
     * (zero CPU readback). Caller can blit the returned texture straight to screen or encoder Surface.
     */
    fun applyEffects(
        cameraTex: Int,
        width: Int,
        height: Int,
        fx: CameraEffectsSnapshot,
        segMask: CameraGlRenderer.SegMaskFrame?,
        backdrop: Bitmap?,
        backdropFocus: NormalizedPoint,
        backdropTexOverride: Int = 0,
        backdropWidth: Int = 0,
        backdropHeight: Int = 0,
        flipY: Boolean = false,
    ): Int {
        if (!fx.active) return cameraTex
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val halfW = max(2, (w * 0.5f).roundToInt())
        val halfH = max(2, (h * 0.5f).roundToInt())
        val mFbo = ensureFbo(matteFbo, halfW, halfH).also { matteFbo = it }
        val bkFbo = ensureFbo(bokehFbo, halfW, halfH).also { bokehFbo = it }
        val outFbo = ensureFbo(effectFbo, w, h).also { effectFbo = it }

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
        } else if (segMask == null) {
            hasSegMask = false
        }

        GLES30.glBindVertexArray(vaoId)
        val flipVal = if (flipY) 1f else 0f

        // Pass 1: Joint-bilateral matte refinement
        val matteReady = bgMode != 0 && hasSegMask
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
            GLES30.glUniform1f(mFlipYLoc, flipVal)
            GLES30.glUniform1f(mFlipMaskYLoc, if (!flipY) 1f else 0f)
            GLES30.glUniform2f(mTexelLoc, 1f / mFbo.width, 1f / mFbo.height)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        // Optional backdrop texture (either GPU video texture or cached/generation-checked Bitmap)
        var hasBackdrop = false
        var usingBitmapBackdrop = false
        var activeBgTex = backdropTex
        var bgOx = 0f
        var bgOy = 0f
        var bgSx = 1f
        var bgSy = 1f
        var srcW = 0
        var srcH = 0
        if (bgMode == 2 && backdropTexOverride != 0 && backdropWidth > 0 && backdropHeight > 0) {
            activeBgTex = backdropTexOverride
            srcW = backdropWidth
            srcH = backdropHeight
            hasBackdrop = true
        } else if (bgMode == 2 && backdrop != null && !backdrop.isRecycled && backdrop.width > 0 && backdrop.height > 0) {
            val curGen = backdrop.generationId
            if (backdrop !== lastBackdropRef || curGen != lastBackdropGen) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropTex)
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, backdrop, 0)
                lastBackdropRef = backdrop
                lastBackdropGen = curGen
            }
            srcW = backdrop.width
            srcH = backdrop.height
            hasBackdrop = true
            usingBitmapBackdrop = true
        }
        if (hasBackdrop) {
            val fxPt = backdropFocus.x.coerceIn(0f, 1f)
            val fyPt = if (usingBitmapBackdrop) backdropFocus.y.coerceIn(0f, 1f)
                       else 1f - backdropFocus.y.coerceIn(0f, 1f)
            val zoom = fx.backdropZoom.coerceIn(1f, 3f)
            val srcAspect = srcW.toFloat() / srcH.toFloat()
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
        }

        // Pass 2: Disc bokeh (Blur, or fallback when Replace has no media yet)
        if (matteReady && (bgMode == 1 || (bgMode == 2 && !hasBackdrop))) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bkFbo.fbo)
            GLES30.glViewport(0, 0, bkFbo.width, bkFbo.height)
            GLES30.glUseProgram(bokehProg)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTex)
            GLES30.glUniform1i(bCameraLoc, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mFbo.tex)
            GLES30.glUniform1i(bMatteLoc, 1)
            GLES30.glUniform1f(bFlipYLoc, flipVal)
            GLES30.glUniform2f(bTexelLoc, 1f / bkFbo.width, 1f / bkFbo.height)
            GLES30.glUniform1f(bRadiusLoc, max(8f, min(20f, min(bkFbo.width, bkFbo.height) * 0.032f)))
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        // Pass 3: Composite + Fill light + 3D LUT color grading
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo.fbo)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(compositeProg)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cameraTex)
        GLES30.glUniform1i(cFgLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mFbo.tex)
        GLES30.glUniform1i(cMatteLoc, 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bkFbo.tex)
        GLES30.glUniform1i(cBokehLoc, 2)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, activeBgTex)
        GLES30.glUniform1i(cBackdropLoc, 3)

        val useLut = fx.look != CameraLook.Original
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, getLutTexture(fx.look))
        GLES30.glUniform1i(cLutLoc, 4)

        GLES30.glUniform1f(cFlipYLoc, flipVal)
        GLES30.glUniform1i(cBgModeLoc, bgMode)
        GLES30.glUniform1f(cHasMatteLoc, if (matteReady) 1f else 0f)
        GLES30.glUniform1f(cHasBackdropLoc, if (hasBackdrop) 1f else 0f)
        GLES30.glUniform1f(cFlipBackdropYLoc, if (usingBitmapBackdrop && !flipY) 1f else 0f)
        GLES30.glUniform4f(cBackdropUvLoc, bgOx, bgOy, bgSx, bgSy)
        GLES30.glUniform1f(cFillLightLoc, fx.light)
        GLES30.glUniform1f(cLutStrengthLoc, fx.strength)
        GLES30.glUniform1f(cUseLutLoc, if (useLut) 1f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glBindVertexArray(0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return outFbo.tex
    }

    /** Draws a 2D texture into a target framebuffer viewport rectangle. */
    fun drawBlit(
        srcTex: Int,
        targetFbo: Int,
        vpX: Int,
        vpY: Int,
        vpW: Int,
        vpH: Int,
        uvOx: Float,
        uvOy: Float,
        uvSx: Float,
        uvSy: Float,
        flipY: Boolean = false,
        dim: Float = 0f,
    ) {
        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(vpX, vpY, vpW, vpH)
        GLES30.glUseProgram(blitProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1i(blitTexLoc, 0)
        GLES30.glUniform4f(blitUvRectLoc, uvOx, uvOy, uvSx, uvSy)
        GLES30.glUniform1f(blitFlipYLoc, if (flipY) 1f else 0f)
        GLES30.glUniform1f(blitDimLoc, dim)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindVertexArray(0)
        if (targetFbo != 0) GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /** Computes cover-crop UV rect matching PreviewView FILL_CENTER / drawCover. */
    fun coverUvRect(srcW: Int, srcH: Int, dstW: Int, dstH: Int): FloatArray {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return floatArrayOf(0f, 0f, 1f, 1f)
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val dstAspect = dstW.toFloat() / dstH.toFloat()
        return if (srcAspect > dstAspect) {
            val sx = dstAspect / srcAspect
            floatArrayOf((1f - sx) * 0.5f, 0f, sx, 1f)
        } else {
            val sy = srcAspect / dstAspect
            floatArrayOf(0f, (1f - sy) * 0.5f, 1f, sy)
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

    private fun ensureFbo(existing: Fbo?, width: Int, height: Int): Fbo {
        if (existing != null) {
            if (existing.width != width || existing.height != height) {
                existing.width = width
                existing.height = height
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, existing.tex)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
                )
            }
            return existing
        }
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
        return Fbo(fbo, tex, width, height)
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
        val link = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, link, 0)
        if (link[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        if (shader == 0) return 0
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun deleteFbo(target: Fbo?) {
        if (target == null) return
        GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0)
        GLES30.glDeleteTextures(1, intArrayOf(target.tex), 0)
    }

    fun release() {
        ready = false
        for (p in intArrayOf(oesProg, matteProg, bokehProg, compositeProg, blitProg, shapeProg)) {
            if (p != 0) GLES30.glDeleteProgram(p)
        }
        oesProg = 0; matteProg = 0; bokehProg = 0; compositeProg = 0; blitProg = 0; shapeProg = 0
        val textures = mutableListOf<Int>()
        for (t in intArrayOf(segMaskTex, backdropTex, watermarkTex, dividerTex, vignetteTex, titleTex, eqTex)) {
            if (t != 0) textures.add(t)
        }
        textures.addAll(lutTextures.values)
        if (textures.isNotEmpty()) GLES30.glDeleteTextures(textures.size, textures.toIntArray(), 0)
        lutTextures.clear()
        segMaskTex = 0; backdropTex = 0; watermarkTex = 0; dividerTex = 0; vignetteTex = 0
        titleTex = 0; eqTex = 0; watermarkW = 0; watermarkH = 0; titleW = 0; titleH = 0; eqW = 0; eqH = 0
        deleteFbo(camera2dFbo); camera2dFbo = null
        deleteFbo(matteFbo); matteFbo = null
        deleteFbo(bokehFbo); bokehFbo = null
        deleteFbo(effectFbo); effectFbo = null
        deleteFbo(sampleFbo); sampleFbo = null
        deleteFbo(blurFbo); blurFbo = null
        deleteFbo(containFbo); containFbo = null
        if (vaoId != 0) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vaoId), 0)
            vaoId = 0
        }
        lastBackdropRef = null
        lastBackdropGen = -1
        lastMaskGen = -1L
        hasSegMask = false
        sampleBuf = null
    }
}
