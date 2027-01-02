package com.singcomfy.app.recorder

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class CameraLook(val label: String) {
    Original("Original"),
    CleanPortrait("Clean Portrait"),
    WarmFilm("Warm Film"),
    BrightPop("Bright Pop"),
    SoftGlow("Soft Glow"),
    StageNeon("Stage Neon"),
    MoodyNoir("Moody Noir"),
}

/**
 * Procedural 16x16x16 3D LUT generator for Android OpenGL ES 3.0.
 * Mirrors Desktop's cameraLut.ts so both platforms render identical filmic S-curves,
 * highlight rolloff, split-toning, and YCbCr skin-tone protection.
 */
internal object CameraLut {
    const val LUT_SIZE = 16

    private val cache = EnumMap<CameraLook, ByteBuffer>(CameraLook::class.java)

    private fun clamp01(v: Float): Float = when {
        v < 0f -> 0f
        v > 1f -> 1f
        else -> v
    }

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = clamp01((x - edge0) / (edge1 - edge0))
        return t * t * (3f - 2f * t)
    }

    /** Filmic S-curve with gentle shadow toe and smooth highlight shoulder rolloff. */
    private fun filmicCurve(x: Float, contrast: Float, lift: Float, shoulder: Float): Float {
        val v = clamp01(x)
        val s = if (v < 0.5f) {
            0.5f * (2f * v).pow(contrast)
        } else {
            1f - 0.5f * (2f * (1f - v)).pow(contrast)
        }
        val rolled = if (shoulder > 0f) s / (1f + shoulder * max(0f, s - 0.65f) * 1.35f) else s
        val maxRolled = if (shoulder > 0f) 1f / (1f + shoulder * 0.35f * 1.35f) else 1f
        val norm = rolled / maxRolled
        return clamp01(lift + norm * (1f - lift * 0.88f))
    }

    /** Inclusive YCbCr skin-tone probability (0..1) so stylized looks protect natural skin hues. */
    private fun skinProtection(r: Float, g: Float, b: Float): Float {
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        val cb = -0.168736f * r - 0.331264f * g + 0.5f * b + 0.5f
        val cr = 0.5f * r - 0.418688f * g - 0.081312f * b + 0.5f
        val cbW = smoothstep(0.29f, 0.36f, cb) * (1f - smoothstep(0.47f, 0.53f, cb))
        val crW = smoothstep(0.51f, 0.56f, cr) * (1f - smoothstep(0.67f, 0.74f, cr))
        val yW = smoothstep(0.06f, 0.16f, y) * (1f - smoothstep(0.92f, 1.0f, y))
        return cbW * crW * yW
    }

    private fun adjustVibrance(
        rgb: FloatArray,
        sat: Float,
        vibrance: Float,
    ) {
        val r = rgb[0]
        val g = rgb[1]
        val b = rgb[2]
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val chroma = maxC - minC
        val amount = sat + vibrance * (1f - chroma)
        rgb[0] = clamp01(luma + (r - luma) * amount)
        rgb[1] = clamp01(luma + (g - luma) * amount)
        rgb[2] = clamp01(luma + (b - luma) * amount)
    }

    private fun splitTone(
        rgb: FloatArray,
        shR: Float, shG: Float, shB: Float,
        hiR: Float, hiG: Float, hiB: Float,
    ) {
        val r = rgb[0]
        val g = rgb[1]
        val b = rgb[2]
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val shW = (1f - luma).pow(1.8f)
        val hiW = luma.pow(1.6f) * (1f - luma * 0.25f)
        rgb[0] = clamp01(r + shR * shW + hiR * hiW)
        rgb[1] = clamp01(g + shG * shW + hiG * hiW)
        rgb[2] = clamp01(b + shB * shW + hiB * hiW)
    }

    private fun gradeRgb(look: CameraLook, r0: Float, g0: Float, b0: Float, out: FloatArray) {
        out[0] = r0
        out[1] = g0
        out[2] = b0
        if (look == CameraLook.Original) return
        val skin = skinProtection(r0, g0, b0)

        when (look) {
            CameraLook.Original -> Unit
            CameraLook.CleanPortrait -> {
                out[0] = filmicCurve(r0, 1.08f, 0.012f, 0.22f)
                out[1] = filmicCurve(g0, 1.08f, 0.012f, 0.22f)
                out[2] = filmicCurve(b0, 1.08f, 0.014f, 0.22f)
                splitTone(out, -0.012f, 0.0f, 0.016f, 0.016f, 0.010f, -0.008f)
                adjustVibrance(out, 1.04f, 0.12f * (1f - skin * 0.45f))
                out[0] = clamp01(out[0] + 0.014f * skin)
                out[1] = clamp01(out[1] + 0.005f * skin)
            }
            CameraLook.WarmFilm -> {
                out[0] = filmicCurve(r0, 1.10f, 0.025f, 0.38f)
                out[1] = filmicCurve(g0, 1.09f, 0.022f, 0.36f)
                out[2] = filmicCurve(b0, 1.07f, 0.020f, 0.32f)
                splitTone(out, -0.024f, 0.006f, 0.020f, 0.052f, 0.024f, -0.036f)
                adjustVibrance(out, 1.06f, 0.14f * (1f - skin * 0.55f))
                out[0] = clamp01(mix(out[0], out[0] + 0.018f, skin))
                out[1] = clamp01(mix(out[1], out[1] + 0.008f, skin))
                out[2] = clamp01(mix(out[2], out[2] - 0.010f, skin))
            }
            CameraLook.BrightPop -> {
                out[0] = filmicCurve(clamp01(r0.pow(0.90f)), 1.12f, 0.018f, 0.30f)
                out[1] = filmicCurve(clamp01(g0.pow(0.90f)), 1.12f, 0.018f, 0.30f)
                out[2] = filmicCurve(clamp01(b0.pow(0.90f)), 1.11f, 0.022f, 0.28f)
                splitTone(out, -0.008f, 0.004f, 0.022f, 0.022f, 0.016f, 0.006f)
                adjustVibrance(out, 1.10f, 0.24f * (1f - skin * 0.65f))
                out[0] = clamp01(out[0] + 0.018f * skin)
                out[1] = clamp01(out[1] + 0.014f * skin)
                out[2] = clamp01(out[2] + 0.010f * skin)
            }
            CameraLook.SoftGlow -> {
                out[0] = filmicCurve(r0, 0.94f, 0.048f, 0.45f)
                out[1] = filmicCurve(g0, 0.94f, 0.044f, 0.45f)
                out[2] = filmicCurve(b0, 0.95f, 0.052f, 0.42f)
                splitTone(out, 0.022f, -0.004f, 0.036f, 0.030f, 0.016f, 0.012f)
                adjustVibrance(out, 0.92f, 0.06f)
                out[0] = clamp01(out[0] + 0.016f * skin)
                out[1] = clamp01(out[1] + 0.010f * skin)
                out[2] = clamp01(out[2] + 0.008f * skin)
            }
            CameraLook.StageNeon -> {
                out[0] = filmicCurve(r0, 1.18f, 0.010f, 0.26f)
                out[1] = filmicCurve(g0, 1.16f, 0.008f, 0.26f)
                out[2] = filmicCurve(b0, 1.18f, 0.018f, 0.24f)
                val bgFactor = 1f - skin * 0.72f
                splitTone(
                    out,
                    -0.055f * bgFactor, 0.028f * bgFactor, 0.085f * bgFactor,
                    0.075f * bgFactor, -0.022f * bgFactor, 0.068f * bgFactor,
                )
                adjustVibrance(out, 1.0f + 0.26f * bgFactor, 0.22f * bgFactor)
                out[0] = clamp01(out[0] + 0.020f * skin)
                out[1] = clamp01(out[1] + 0.006f * skin)
                out[2] = clamp01(out[2] + 0.012f * skin)
            }
            CameraLook.MoodyNoir -> {
                val lum = clamp01(0.34f * r0 + 0.56f * g0 + 0.10f * b0 + 0.025f * skin)
                val c = filmicCurve(lum, 1.24f, 0.016f, 0.32f)
                out[0] = clamp01(c * 0.985f + 0.004f * (1f - c))
                out[1] = clamp01(c * 0.995f + 0.006f * (1f - c))
                out[2] = clamp01(c * 1.022f + 0.016f * (1f - c))
            }
        }
    }

    /**
     * Generates (and caches) a direct 16x16x16 RGBA8 ByteBuffer for GLES30 `glTexImage3D`.
     */
    fun getLut3D(look: CameraLook): ByteBuffer = synchronized(cache) {
        val existing = cache[look]
        if (existing != null) {
            existing.rewind()
            return existing
        }
        val size = LUT_SIZE
        val buf = ByteBuffer.allocateDirect(size * size * size * 4).order(ByteOrder.nativeOrder())
        val inv = 1f / (size - 1)
        val tmp = FloatArray(3)
        for (b in 0 until size) {
            val bf = b * inv
            for (g in 0 until size) {
                val gf = g * inv
                for (r in 0 until size) {
                    val rf = r * inv
                    gradeRgb(look, rf, gf, bf, tmp)
                    buf.put((clamp01(tmp[0]) * 255f).roundToInt().toByte())
                    buf.put((clamp01(tmp[1]) * 255f).roundToInt().toByte())
                    buf.put((clamp01(tmp[2]) * 255f).roundToInt().toByte())
                    buf.put(0xFF.toByte())
                }
            }
        }
        buf.rewind()
        cache[look] = buf
        buf
    }
}
