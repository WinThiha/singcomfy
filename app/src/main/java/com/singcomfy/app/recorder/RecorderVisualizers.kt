package com.singcomfy.app.recorder

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object RecorderVisualizers {
    private val PINK = Color.parseColor("#FF3D8B")
    private val PINK_LIGHT = Color.parseColor("#FF77B3")
    private val VIOLET = Color.parseColor("#8B5CF6")
    private val GOLD = Color.parseColor("#FFD23F")
    private val GREEN = Color.parseColor("#4ADE80")
    private val BG_DARK = Color.parseColor("#0C0A12")

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rectF = RectF()
    private val path = Path()

    fun draw(
        canvas: Canvas,
        style: VisualizerStyle,
        bins: FloatArray,
        w: Float,
        h: Float,
        timeSec: Float,
    ) {
        if (style == VisualizerStyle.OFF || bins.isEmpty()) return
        val cx = w * 0.5f
        val cy = h * 0.48f
        val count = bins.size
        var sum = 0f
        for (b in bins) sum += b
        val energy = sum / count
        val s = w / 1080f

        canvas.save()
        when (style) {
            VisualizerStyle.BARS -> {
                val boxW = w - 180f * s
                val boxH = 380f * s
                val x0 = (w - boxW) * 0.5f
                val gap = 10f * s
                val barW = max(6f * s, (boxW - gap * (count - 1)) / count)
                fillPaint.shader = LinearGradient(
                    x0, cy - boxH * 0.5f, x0 + boxW, cy + boxH * 0.5f,
                    intArrayOf(PINK, PINK_LIGHT, VIOLET), null, Shader.TileMode.CLAMP,
                )
                for (i in 0 until count) {
                    val amp = bins[i].coerceIn(0.06f, 1f)
                    val bh = max(14f * s, amp * boxH)
                    val bx = x0 + i * (barW + gap)
                    rectF.set(bx, cy - bh * 0.5f, bx + barW, cy + bh * 0.5f)
                    canvas.drawRoundRect(rectF, barW * 0.5f, barW * 0.5f, fillPaint)
                }
                fillPaint.shader = null
            }

            VisualizerStyle.MIRROR -> {
                val boxW = w - 160f * s
                val x0 = (w - boxW) * 0.5f
                val halfH = 220f * s
                val gap = 8f * s
                val barW = max(6f * s, (boxW - gap * (count - 1)) / count)
                val topGrad = LinearGradient(0f, cy - halfH, 0f, cy, intArrayOf(GOLD, PINK, VIOLET), null, Shader.TileMode.CLAMP)
                val botGrad = LinearGradient(0f, cy, 0f, cy + halfH, Color.argb(185, 139, 92, 246), Color.argb(24, 255, 61, 139), Shader.TileMode.CLAMP)
                for (i in 0 until count) {
                    val amp = bins[i].coerceIn(0.05f, 1f)
                    val bh = max(10f * s, amp * halfH)
                    val bx = x0 + i * (barW + gap)
                    fillPaint.shader = topGrad
                    rectF.set(bx, cy - bh - 3f * s, bx + barW, cy - 3f * s)
                    canvas.drawRoundRect(rectF, 5f * s, 5f * s, fillPaint)
                    fillPaint.shader = botGrad
                    rectF.set(bx, cy + 3f * s, bx + barW, cy + 3f * s + bh * 0.72f)
                    canvas.drawRoundRect(rectF, 5f * s, 5f * s, fillPaint)
                }
                fillPaint.shader = null
                fillPaint.color = Color.argb(90, 255, 255, 255)
                canvas.drawRect(x0, cy - 1.5f * s, x0 + boxW, cy + 1.5f * s, fillPaint)
            }

            VisualizerStyle.CIRCLE -> {
                val baseR = 175f * s
                val maxLen = 190f * s
                val spokes = count * 2
                canvas.translate(cx, cy)
                canvas.rotate(timeSec * 7f)
                strokePaint.strokeWidth = 10f * s
                for (i in 0 until spokes) {
                    val angle = (i.toDouble() / spokes) * PI * 2.0
                    val binIdx = if (i < count) i else spokes - 1 - i
                    val amp = bins[binIdx].coerceIn(0.06f, 1f)
                    val len = 18f * s + amp * maxLen
                    strokePaint.color = if (i % 2 == 0) PINK else VIOLET
                    val ca = cos(angle).toFloat()
                    val sa = sin(angle).toFloat()
                    canvas.drawLine(ca * baseR, sa * baseR, ca * (baseR + len), sa * (baseR + len), strokePaint)
                }
                strokePaint.strokeWidth = 3f * s
                strokePaint.color = Color.argb(42, 255, 255, 255)
                canvas.drawCircle(0f, 0f, baseR - 14f * s, strokePaint)
            }

            VisualizerStyle.WAVE -> {
                val padX = 72f * s
                val span = w - padX * 2f
                val specs = arrayOf(
                    Triple(Color.argb(130, 139, 92, 246), 1.15f, 0f to 7f * s),
                    Triple(Color.argb(220, 255, 61, 139), 1.0f, 1.1f to 8f * s),
                    Triple(Color.argb(185, 255, 210, 63), 0.72f, 2.3f to 5f * s),
                )
                for ((col, scale, phaseWidth) in specs) {
                    path.reset()
                    strokePaint.color = col
                    strokePaint.strokeWidth = phaseWidth.second
                    for (i in 0..80) {
                        val t = i / 80f
                        val x = padX + t * span
                        val bIdx = min(count - 1, (t * count).toInt())
                        val amp = (0.08f + bins[bIdx] * 0.92f) * 190f * s * scale
                        val env = sin(t * PI).toFloat()
                        val y = cy + sin(t * PI * 5.0 + timeSec * 4.2 + phaseWidth.first).toFloat() * amp * env
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    canvas.drawPath(path, strokePaint)
                }
            }

            VisualizerStyle.ORB -> {
                val r = (135f + energy * 140f) * s
                strokePaint.strokeWidth = 4f * s
                for (ring in 3 downTo 1) {
                    val rr = r + ring * 52f * s + sin(timeSec * 2.4 + ring).toFloat() * 12f * s
                    strokePaint.color = Color.argb((82 / ring), 255, 61, 139)
                    canvas.drawCircle(cx, cy, rr, strokePaint)
                }
                fillPaint.shader = RadialGradient(
                    cx - 28f * s, cy - 28f * s, max(10f, r),
                    intArrayOf(GOLD, PINK, VIOLET, Color.TRANSPARENT),
                    floatArrayOf(0f, 0.45f, 0.85f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(cx, cy, r, fillPaint)
                fillPaint.shader = null
            }

            VisualizerStyle.DOTS -> {
                val cols = 18
                val rows = 14
                val boxW = w - 180f * s
                val boxH = 420f * s
                val startX = (w - boxW) * 0.5f
                val startY = cy - boxH * 0.5f
                val cellW = boxW / cols
                val cellH = boxH / rows
                val dotR = min(cellW, cellH) * 0.34f
                for (c in 0 until cols) {
                    val bIdx = min(count - 1, (c * count) / cols)
                    val lit = max(1, (bins[bIdx] * rows).roundToInt())
                    for (r in 0 until rows) {
                        val fromBottom = rows - 1 - r
                        val ratio = fromBottom.toFloat() / rows
                        fillPaint.color = if (fromBottom < lit) {
                            when {
                                ratio > 0.72f -> GOLD
                                ratio > 0.38f -> PINK
                                else -> VIOLET
                            }
                        } else Color.argb(22, 255, 255, 255)
                        canvas.drawCircle(startX + (c + 0.5f) * cellW, startY + (r + 0.5f) * cellH, dotR, fillPaint)
                    }
                }
            }

            VisualizerStyle.DNA -> {
                val steps = 30
                val startY = cy - 300f * s
                val spanH = 600f * s
                strokePaint.color = Color.argb(56, 255, 255, 255)
                strokePaint.strokeWidth = 3f * s
                for (i in 0 until steps) {
                    val t = i.toFloat() / (steps - 1)
                    val y = startY + t * spanH
                    val bIdx = min(count - 1, (t * count).toInt())
                    val widthAmp = (140f + bins[bIdx] * 180f) * s
                    val phase = t * PI * 3.5 + timeSec * 2.8
                    val x1 = cx + sin(phase).toFloat() * widthAmp
                    val x2 = cx - sin(phase).toFloat() * widthAmp
                    canvas.drawLine(x1, y, x2, y, strokePaint)
                    val r = (10f + bins[bIdx] * 8f) * s
                    fillPaint.color = PINK
                    canvas.drawCircle(x1, y, r, fillPaint)
                    fillPaint.color = VIOLET
                    canvas.drawCircle(x2, y, r, fillPaint)
                }
            }

            VisualizerStyle.PEAKS -> {
                val baseY = cy + 190f * s
                val layers = arrayOf(
                    Triple(0, Color.argb(90, 139, 92, 246) to VIOLET, 360f * s),
                    Triple(4, Color.argb(110, 255, 61, 139) to PINK, 290f * s),
                    Triple(8, Color.argb(70, 255, 210, 63) to GOLD, 210f * s),
                )
                strokePaint.strokeWidth = 3.5f * s
                for ((shift, colors, mult) in layers) {
                    path.reset()
                    path.moveTo(64f * s, baseY)
                    for (i in 0 until count) {
                        val t = i.toFloat() / (count - 1)
                        val x = 64f * s + t * (w - 128f * s)
                        val env = sin(t * PI).toFloat()
                        val amp = bins[(i + shift) % count] * mult * (0.35f + env * 0.65f)
                        path.lineTo(x, baseY - 18f * s - amp)
                    }
                    path.lineTo(w - 64f * s, baseY)
                    path.close()
                    fillPaint.color = colors.first
                    canvas.drawPath(path, fillPaint)
                    strokePaint.color = colors.second
                    canvas.drawPath(path, strokePaint)
                }
            }

            VisualizerStyle.RING -> {
                val points = 72
                val baseR = 205f * s
                fun drawLoop(scale: Float, col: Int, width: Float, phaseOff: Float) {
                    path.reset()
                    for (i in 0..points) {
                        val t = i.toFloat() / points
                        val angle = t * PI * 2.0 + timeSec * 0.45 + phaseOff
                        val bIdx = (abs(sin(t * PI * 2.0)) * (count - 1)).toInt().coerceIn(0, count - 1)
                        val r = baseR + bins[bIdx] * 145f * s * scale
                        val x = cx + cos(angle).toFloat() * r
                        val y = cy + sin(angle).toFloat() * r
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                    strokePaint.color = col
                    strokePaint.strokeWidth = width
                    canvas.drawPath(path, strokePaint)
                }
                drawLoop(1.15f, Color.argb(130, 139, 92, 246), 6f * s, 0.5f)
                drawLoop(1.0f, PINK, 8f * s, 0f)
                drawLoop(0.65f, Color.argb(180, 255, 210, 63), 4f * s, -0.4f)
            }

            VisualizerStyle.FIREFLIES -> {
                val particles = 42
                for (i in 0 until particles) {
                    val amp = bins[i % count]
                    val px = cx + sin(timeSec * (0.45 + (i % 5) * 0.12) + i * 6.47).toFloat() * (360f + amp * 90f) * s
                    val py = cy + cos(timeSec * (0.38 + (i % 7) * 0.10) + i * 8.15).toFloat() * (320f + amp * 110f) * s
                    val r = max(4f, (6f + amp * 26f + (i % 3) * 3f) * s)
                    val rgb = when (i % 3) {
                        0 -> PINK
                        1 -> VIOLET
                        else -> GOLD
                    }
                    fillPaint.shader = RadialGradient(
                        px, py, r,
                        Color.argb(220, Color.red(rgb), Color.green(rgb), Color.blue(rgb)),
                        Color.TRANSPARENT,
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawCircle(px, py, r, fillPaint)
                }
                fillPaint.shader = null
            }

            VisualizerStyle.BLOCKS -> {
                val cols = 16
                val segs = 14
                val boxW = w - 160f * s
                val boxH = 400f * s
                val x0 = (w - boxW) * 0.5f
                val y0 = cy - boxH * 0.5f
                val colGap = 10f * s
                val rowGap = 6f * s
                val segW = (boxW - colGap * (cols - 1)) / cols
                val segH = (boxH - rowGap * (segs - 1)) / segs
                for (c in 0 until cols) {
                    val bIdx = min(count - 1, (c * count) / cols)
                    val lit = max(1, (bins[bIdx] * segs).roundToInt())
                    for (k in 0 until lit) {
                        val bx = x0 + c * (segW + colGap)
                        val by = y0 + boxH - (k + 1) * segH - k * rowGap
                        val ratio = k.toFloat() / segs
                        fillPaint.color = when {
                            ratio > 0.78f -> PINK
                            ratio > 0.48f -> GOLD
                            else -> GREEN
                        }
                        rectF.set(bx, by, bx + segW, by + segH)
                        canvas.drawRoundRect(rectF, 4f * s, 4f * s, fillPaint)
                    }
                }
            }

            VisualizerStyle.HORIZON -> {
                val sunR = (165f + energy * 45f) * s
                val sunY = cy - 40f * s
                fillPaint.shader = LinearGradient(
                    cx, sunY - sunR, cx, sunY + sunR,
                    intArrayOf(GOLD, PINK, VIOLET), null, Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(cx, sunY, sunR, fillPaint)
                fillPaint.shader = null

                fillPaint.color = BG_DARK
                for (i in 0 until 6) {
                    val ly = sunY + (18f + i * 24f) * s
                    canvas.drawRect(cx - sunR - 4f, ly, cx + sunR + 4f, ly + (4f + i * 1.4f) * s, fillPaint)
                }

                val baseY = sunY + sunR + 30f * s
                val span = w - 120f * s
                path.reset()
                for (i in 0 until count) {
                    val x = 60f * s + (i.toFloat() / (count - 1)) * span
                    val y = baseY - bins[i] * 140f * s
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                strokePaint.color = PINK
                strokePaint.strokeWidth = 6f * s
                canvas.drawPath(path, strokePaint)

                strokePaint.color = Color.argb(102, 139, 92, 246)
                strokePaint.strokeWidth = 2f * s
                for (r in 1..6) {
                    val gy = baseY + r * r * 9f * s
                    canvas.drawLine(60f * s, gy, w - 60f * s, gy, strokePaint)
                }
                for (c in -5..5) {
                    canvas.drawLine(cx + c * 68f * s, baseY, cx + c * 195f * s, baseY + 330f * s, strokePaint)
                }
            }

            VisualizerStyle.OFF -> Unit
        }
        canvas.restore()
    }
}
