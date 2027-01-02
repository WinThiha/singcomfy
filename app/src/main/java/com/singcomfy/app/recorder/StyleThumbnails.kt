package com.singcomfy.app.recorder

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Miniature Canvas thumbnail renderers matching Desktop StyleThumbnailGrid.tsx
 * for the 6 recording layouts, 10 Vinyl styles, and 12+Off Visualizer styles.
 */
object StyleThumbnails {
    private val BARS = floatArrayOf(0.35f, 0.72f, 0.55f, 0.92f, 0.68f, 0.85f, 0.45f, 0.62f, 0.38f)

    private fun withAlpha(color: Int, alpha: Float): Int =
        Color.argb((alpha * 255f).roundToInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    fun drawLayoutThumb(canvas: Canvas, layout: RecorderLayout, w: Float, h: Float, palette: VisualizerPalette) {
        val pal = RecorderVisualizers.colorsFor(palette)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val rect = RectF()
        val sx = w / 48f
        val sy = h / 48f

        fill.color = 0xFF0D0B14.toInt()
        canvas.drawRect(0f, 0f, w, h, fill)

        canvas.save()
        canvas.scale(sx, sy)
        when (layout) {
            RecorderLayout.SPLIT -> {
                fill.color = withAlpha(pal.secondary, 0.55f)
                rect.set(6f, 6f, 42f, 22f)
                canvas.drawRoundRect(rect, 3f, 3f, fill)
                fill.color = withAlpha(pal.primary, 0.55f)
                rect.set(6f, 25f, 42f, 42f)
                canvas.drawRoundRect(rect, 3f, 3f, fill)
                stroke.color = pal.primary
                stroke.strokeWidth = 1.6f
                canvas.drawLine(6f, 23.5f, 42f, 23.5f, stroke)
            }
            RecorderLayout.FLOATING_CARD -> {
                fill.color = withAlpha(pal.primary, 0.32f)
                rect.set(6f, 6f, 42f, 42f)
                canvas.drawRoundRect(rect, 5f, 5f, fill)
                fill.color = withAlpha(pal.secondary, 0.9f)
                rect.set(10f, 10f, 38f, 26f)
                canvas.drawRoundRect(rect, 3f, 3f, fill)
                stroke.color = pal.primary
                stroke.strokeWidth = 1.5f
                canvas.drawRoundRect(rect, 3f, 3f, stroke)
            }
            RecorderLayout.CORNER_PIP -> {
                fill.color = withAlpha(pal.secondary, 0.45f)
                rect.set(6f, 6f, 42f, 42f)
                canvas.drawRoundRect(rect, 5f, 5f, fill)
                fill.color = pal.primary
                canvas.drawCircle(33f, 33f, 8.5f, fill)
                stroke.color = Color.WHITE
                stroke.strokeWidth = 1.4f
                canvas.drawCircle(33f, 33f, 8.5f, stroke)
            }
            RecorderLayout.CAMERA -> {
                fill.color = withAlpha(pal.primary, 0.42f)
                rect.set(6f, 6f, 42f, 42f)
                canvas.drawRoundRect(rect, 5f, 5f, fill)
                fill.color = withAlpha(Color.WHITE, 0.9f)
                canvas.drawCircle(24f, 19f, 5.5f, fill)
                rect.set(14f, 27f, 34f, 39f)
                canvas.drawRoundRect(rect, 7f, 7f, fill)
            }
            RecorderLayout.VISUALIZER -> {
                val hs = floatArrayOf(12f, 22f, 16f, 28f, 19f)
                hs.forEachIndexed { idx, bh ->
                    fill.color = if (idx % 2 == 0) pal.primary else pal.accent
                    rect.set(9f + idx * 6.5f, 24f - bh * 0.5f, 13f + idx * 6.5f, 24f + bh * 0.5f)
                    canvas.drawRoundRect(rect, 2f, 2f, fill)
                }
            }
            RecorderLayout.VINYL_CARD -> {
                fill.color = 0xFF171322.toInt()
                canvas.drawCircle(24f, 24f, 16f, fill)
                stroke.color = pal.primary
                stroke.strokeWidth = 2f
                canvas.drawCircle(24f, 24f, 16f, stroke)
                fill.color = pal.accent
                canvas.drawCircle(24f, 24f, 6f, fill)
                fill.color = 0xFF0D0B14.toInt()
                canvas.drawCircle(24f, 24f, 2.2f, fill)
            }
        }
        canvas.restore()
    }

    fun drawVinylThumb(canvas: Canvas, style: VinylStyle, w: Float, h: Float, palette: VisualizerPalette) {
        val pal = RecorderVisualizers.colorsFor(palette)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()

        fill.color = 0xFF0D0B14.toInt()
        canvas.drawRect(0f, 0f, w, h, fill)

        canvas.save()
        canvas.scale(w / 96f, h / 56f)

        fill.shader = RadialGradient(48f, 28f, 52f, withAlpha(pal.primary, 0.28f), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 96f, 56f, fill)
        fill.shader = null

        val cx = 48f
        val cy = 28f
        when (style) {
            VinylStyle.CLASSIC -> {
                fill.color = 0xFF09080F.toInt()
                canvas.drawCircle(cx, cy + 9f, 15f, fill)
                stroke.color = pal.primary
                stroke.strokeWidth = 1.5f
                canvas.drawCircle(cx, cy + 9f, 17f, stroke)
                fill.color = pal.secondary
                canvas.drawRect(cx - 13f, cy - 19f, cx + 13f, cy + 5f, fill)
                stroke.color = withAlpha(Color.WHITE, 0.45f)
                stroke.strokeWidth = 1f
                canvas.drawRect(cx - 13f, cy - 19f, cx + 13f, cy + 5f, stroke)
            }
            VinylStyle.TURNTABLE -> {
                stroke.color = withAlpha(Color.WHITE, 0.28f)
                stroke.strokeWidth = 1.2f
                canvas.drawRect(18f, 6f, 78f, 50f, stroke)
                canvas.drawCircle(41f, 28f, 16f, stroke)
                fill.color = pal.primary
                canvas.drawCircle(41f, 28f, 5f, fill)
                stroke.color = 0xFFCBD5E1.toInt()
                stroke.strokeWidth = 2f
                canvas.drawLine(69f, 12f, 59f, 34f, stroke)
                fill.color = pal.accent
                canvas.drawCircle(59f, 35f, 2.2f, fill)
            }
            VinylStyle.CASSETTE -> {
                stroke.color = withAlpha(Color.WHITE, 0.34f)
                stroke.strokeWidth = 1.4f
                canvas.drawRect(20f, 11f, 76f, 45f, stroke)
                fill.color = pal.primary
                canvas.drawRect(24f, 15f, 72f, 23f, fill)
                stroke.color = pal.accent
                stroke.strokeWidth = 1.2f
                canvas.drawRect(28f, 26f, 68f, 38f, stroke)
                fill.color = 0xFFF8FAFC.toInt()
                canvas.drawCircle(38f, 32f, 4f, fill)
                canvas.drawCircle(58f, 32f, 4f, fill)
            }
            VinylStyle.JEWEL -> {
                fill.color = 0xFFCBD5E1.toInt()
                canvas.drawCircle(57f, 30f, 16f, fill)
                fill.color = pal.primary
                canvas.drawArc(RectF(41f, 14f, 73f, 46f), -23f, 52f, true, fill)
                fill.color = pal.secondary
                canvas.drawRect(24f, 10f, 56f, 42f, fill)
                stroke.color = withAlpha(Color.WHITE, 0.5f)
                stroke.strokeWidth = 1.2f
                canvas.drawRect(24f, 10f, 56f, 42f, stroke)
            }
            VinylStyle.POLAROID -> {
                canvas.save()
                canvas.translate(cx, cy)
                canvas.rotate(-8f)
                fill.color = withAlpha(0xFFDCD6CA.toInt(), 0.55f)
                canvas.drawRect(-16f, -20f, 14f, 16f, fill)
                canvas.restore()
                canvas.save()
                canvas.translate(cx + 2f, cy)
                canvas.rotate(3.5f)
                fill.color = 0xFFF6F2EA.toInt()
                canvas.drawRect(-16f, -20f, 16f, 19f, fill)
                fill.color = pal.primary
                canvas.drawRect(-12f, -16f, 12f, 6f, fill)
                stroke.color = pal.secondary
                stroke.strokeWidth = 1.4f
                path.moveTo(-10f, 12f)
                path.lineTo(-4f, 9f)
                path.lineTo(2f, 13f)
                path.lineTo(9f, 10f)
                canvas.drawPath(path, stroke)
                canvas.restore()
            }
            VinylStyle.FLOATING -> {
                stroke.color = pal.accent
                stroke.strokeWidth = 1.5f
                canvas.drawCircle(cx, cy, 22f, stroke)
                fill.color = 0xFF09080F.toInt()
                canvas.drawCircle(cx, cy, 17f, fill)
                fill.color = pal.primary
                canvas.drawCircle(cx, cy, 8f, fill)
                fill.color = pal.accent
                canvas.drawCircle(cx + 18f, cy - 12f, 2.5f, fill)
            }
            VinylStyle.JUKEBOX -> {
                stroke.color = pal.primary
                stroke.strokeWidth = 2.4f
                path.arcTo(RectF(cx - 20f, 8f, cx + 20f, 48f), 180f, 180f, true)
                path.lineTo(cx + 20f, 48f)
                path.lineTo(cx - 20f, 48f)
                path.close()
                canvas.drawPath(path, stroke)
                fill.color = pal.accent
                canvas.drawCircle(cx, 28f, 9f, fill)
                fill.color = withAlpha(Color.WHITE, 0.65f)
                canvas.drawRect(cx - 12f, 39f, cx + 12f, 43f, fill)
            }
            VinylStyle.MAGAZINE -> {
                stroke.color = withAlpha(Color.WHITE, 0.35f)
                stroke.strokeWidth = 1.2f
                canvas.drawRect(22f, 6f, 74f, 50f, stroke)
                fill.color = pal.primary
                canvas.drawRect(26f, 11f, 50f, 30f, fill)
                fill.color = 0xFF09080F.toInt()
                canvas.drawCircle(70f, 20f, 11f, fill)
                fill.color = pal.accent
                canvas.drawRect(26f, 35f, 48f, 38f, fill)
                canvas.drawRect(26f, 41f, 60f, 45f, fill)
            }
            VinylStyle.GLASS -> {
                fill.color = withAlpha(Color.WHITE, 0.09f)
                stroke.color = withAlpha(Color.WHITE, 0.28f)
                stroke.strokeWidth = 1.2f
                canvas.drawRect(19f, 8f, 77f, 48f, fill)
                canvas.drawRect(19f, 8f, 77f, 48f, stroke)
                fill.color = 0xFF09080F.toInt()
                canvas.drawCircle(54f, 22f, 9f, fill)
                fill.color = pal.primary
                canvas.drawRect(25f, 13f, 46f, 31f, fill)
                fill.color = pal.accent
                canvas.drawRect(25f, 36f, 71f, 39f, fill)
                fill.color = pal.primary
                canvas.drawCircle(cx, 44f, 4f, fill)
            }
            VinylStyle.REEL -> {
                stroke.color = withAlpha(Color.WHITE, 0.25f)
                stroke.strokeWidth = 1.2f
                canvas.drawRect(18f, 6f, 78f, 50f, stroke)
                for (rx in listOf(35f, 61f)) {
                    stroke.color = 0xFFCBD5E1.toInt()
                    stroke.strokeWidth = 2.6f
                    canvas.drawCircle(rx, 21f, 9.5f, stroke)
                    fill.color = pal.primary
                    canvas.drawCircle(rx, 21f, 3f, fill)
                }
                fill.color = pal.accent
                canvas.drawRect(24f, 36f, 44f, 44f, fill)
                canvas.drawRect(52f, 36f, 72f, 44f, fill)
            }
        }
        canvas.restore()
    }

    fun drawVizThumb(canvas: Canvas, style: VisualizerStyle, w: Float, h: Float, palette: VisualizerPalette) {
        val pal = RecorderVisualizers.colorsFor(palette)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path()

        fill.color = 0xFF0D0B14.toInt()
        canvas.drawRect(0f, 0f, w, h, fill)

        canvas.save()
        canvas.scale(w / 96f, h / 56f)
        when (style) {
            VisualizerStyle.BARS -> {
                BARS.forEachIndexed { i, v ->
                    fill.color = if (i % 2 == 0) pal.primary else pal.accent
                    val bh = v * 34f
                    canvas.drawRect(14f + i * 8f, 46f - bh, 19f + i * 8f, 46f, fill)
                }
            }
            VisualizerStyle.MIRROR -> {
                BARS.forEachIndexed { i, v ->
                    fill.color = if (i % 2 == 0) pal.primary else pal.secondary
                    val bh = v * 32f
                    canvas.drawRect(14f + i * 8f, 28f - bh * 0.5f, 19f + i * 8f, 28f + bh * 0.5f, fill)
                }
            }
            VisualizerStyle.CIRCLE -> {
                stroke.color = pal.primary
                stroke.strokeWidth = 2f
                canvas.drawCircle(48f, 28f, 12f, stroke)
                for (i in 0 until 16) {
                    val a = (i / 16.0) * PI * 2.0
                    val l = 4f + (i % 3) * 3.5f
                    stroke.color = if (i % 2 == 0) pal.accent else pal.primary
                    canvas.drawLine(
                        48f + cos(a).toFloat() * 14f,
                        28f + sin(a).toFloat() * 14f,
                        48f + cos(a).toFloat() * (14f + l),
                        28f + sin(a).toFloat() * (14f + l),
                        stroke,
                    )
                }
            }
            VisualizerStyle.WAVE -> {
                stroke.color = pal.primary
                stroke.strokeWidth = 2.4f
                var x = 10f
                while (x <= 86f) {
                    val y = 28f + sin(x * 0.16f) * 12f
                    if (x == 10f) path.moveTo(x, y) else path.lineTo(x, y)
                    x += 4f
                }
                canvas.drawPath(path, stroke)
                path.reset()
                stroke.color = pal.accent
                stroke.strokeWidth = 1.4f
                x = 10f
                while (x <= 86f) {
                    val y = 28f + cos(x * 0.16f) * 8f
                    if (x == 10f) path.moveTo(x, y) else path.lineTo(x, y)
                    x += 4f
                }
                canvas.drawPath(path, stroke)
            }
            VisualizerStyle.ORB -> {
                fill.shader = RadialGradient(
                    48f, 28f, 21f,
                    intArrayOf(pal.accent, pal.primary, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(48f, 28f, 21f, fill)
                fill.shader = null
            }
            VisualizerStyle.DOTS -> {
                for (c in 0 until 9) {
                    val rows = max(1, (BARS[c] * 5f).roundToInt())
                    for (r in 0 until rows) {
                        fill.color = if (r > 3) pal.accent else pal.primary
                        canvas.drawCircle(16f + c * 8f, 44f - r * 7f, 2.2f, fill)
                    }
                }
            }
            VisualizerStyle.DNA -> {
                for (i in 0 until 10) {
                    val x = 14f + i * 7.5f
                    val dy = sin(i * 0.7f) * 12f
                    stroke.color = withAlpha(Color.WHITE, 0.22f)
                    stroke.strokeWidth = 1f
                    canvas.drawLine(x, 28f - dy, x, 28f + dy, stroke)
                    fill.color = pal.primary
                    canvas.drawCircle(x, 28f - dy, 2.5f, fill)
                    fill.color = pal.accent
                    canvas.drawCircle(x, 28f + dy, 2.5f, fill)
                }
            }
            VisualizerStyle.PEAKS -> {
                path.moveTo(10f, 46f)
                path.lineTo(26f, 20f)
                path.lineTo(42f, 34f)
                path.lineTo(56f, 12f)
                path.lineTo(72f, 30f)
                path.lineTo(86f, 46f)
                path.close()
                fill.color = withAlpha(pal.primary, 0.55f)
                canvas.drawPath(path, fill)
                stroke.color = pal.accent
                stroke.strokeWidth = 1.6f
                canvas.drawPath(path, stroke)
            }
            VisualizerStyle.RING -> {
                stroke.color = pal.primary
                stroke.strokeWidth = 4f
                canvas.drawCircle(48f, 28f, 16f, stroke)
                stroke.color = pal.accent
                stroke.strokeWidth = 1.6f
                canvas.drawCircle(48f, 28f, 11f, stroke)
            }
            VisualizerStyle.FIREFLIES -> {
                val pts = listOf(
                    Triple(20f, 18f, 2.5f), Triple(34f, 38f, 1.8f), Triple(48f, 16f, 3.2f),
                    Triple(62f, 34f, 2.4f), Triple(76f, 20f, 2f), Triple(44f, 40f, 2f), Triple(70f, 42f, 1.6f),
                )
                pts.forEachIndexed { i, (x, y, r) ->
                    fill.color = if (i % 2 == 0) pal.accent else pal.primary
                    canvas.drawCircle(x, y, r, fill)
                }
            }
            VisualizerStyle.BLOCKS -> {
                for (c in 0 until 7) {
                    val blocks = max(1, (BARS[c] * 5f).roundToInt())
                    for (b in 0 until blocks) {
                        fill.color = if (b == blocks - 1) pal.accent else pal.primary
                        canvas.drawRect(15f + c * 10f, 43f - b * 7f, 22f + c * 10f, 47.5f - b * 7f, fill)
                    }
                }
            }
            VisualizerStyle.HORIZON -> {
                stroke.color = pal.primary
                stroke.strokeWidth = 1.3f
                var y = 30f
                while (y <= 48f) {
                    canvas.drawLine(10f, y, 86f, y, stroke)
                    y += 6f
                }
                fill.color = pal.accent
                canvas.drawArc(RectF(38f, 18f, 58f, 38f), 180f, 180f, true, fill)
            }
            VisualizerStyle.OFF -> {
                stroke.color = withAlpha(Color.WHITE, 0.28f)
                stroke.strokeWidth = 2f
                canvas.drawLine(34f, 16f, 62f, 40f, stroke)
            }
        }
        canvas.restore()
    }
}
