package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Android Canvas port of desktop's 10 Vinyl Card styles (`vinylStyles.ts`).
 * Renders onto a virtual 360x640 artboard scaled into any export aspect ratio (9:16, 4:5, 1:1, 16:9)
 * while the ambient blurred cover backdrop fills edge-to-edge with focal-point framing.
 */
internal object VinylStyles {
    private const val SUBTITLE = "SINGCOMFY COVER"
    private const val VW = 360f
    private const val VH = 640f

    private class Scratch {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rf = RectF()
        val clipPath = Path()
        val linePath = Path()
        val blurScratch = Bitmap.createBitmap(48, 36, Bitmap.Config.ARGB_8888)
        val blurCanvas = Canvas(blurScratch)
        val bins28 = FloatArray(28)
    }

    private val localScratch = ThreadLocal.withInitial { Scratch() }
    private inline val fill: Paint get() = localScratch.get()!!.fill
    private inline val stroke: Paint get() = localScratch.get()!!.stroke
    private inline val bmpPaint: Paint get() = localScratch.get()!!.bmpPaint
    private inline val textPaint: Paint get() = localScratch.get()!!.textPaint
    private inline val rf: RectF get() = localScratch.get()!!.rf
    private inline val clipPath: Path get() = localScratch.get()!!.clipPath
    private inline val linePath: Path get() = localScratch.get()!!.linePath
    private inline val blurScratch: Bitmap get() = localScratch.get()!!.blurScratch
    private inline val blurCanvas: Canvas get() = localScratch.get()!!.blurCanvas
    private inline val bins28: FloatArray get() = localScratch.get()!!.bins28

    private val typefaceBold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val typefaceLight = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val typefaceMono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private class DrawCtx(
        val pal: RecorderVisualizers.PaletteColors,
        val bins: FloatArray,
        val bass: Float,
        val t: Float,
        val progress: Float,
        val dur: Float,
        val pos: Float,
        val title: String,
        val art: Bitmap?,
        val focus: NormalizedPoint,
    )

    private fun alpha(c: Int, a: Float): Int =
        Color.argb((a.coerceIn(0f, 1f) * 255f).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun white(a: Float): Int = Color.argb((a.coerceIn(0f, 1f) * 255f).roundToInt(), 255, 255, 255)
    private fun black(a: Float): Int = Color.argb((a.coerceIn(0f, 1f) * 255f).roundToInt(), 0, 0, 0)

    private fun formatTime(sec: Float): String {
        val s = sec.toInt().coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun fitTitle(paint: Paint, title: String, maxWidth: Float): String {
        var text = title.trim().ifEmpty { "SingComfy Cover" }
        if (paint.measureText(text) <= maxWidth) return text
        while (text.length > 6 && paint.measureText("$text…") > maxWidth) {
            text = text.dropLast(1)
        }
        return "${text.trimEnd()}…"
    }

    private fun normalizeBins(raw: FloatArray): FloatArray {
        if (raw.size == 28) return raw
        if (raw.isEmpty()) {
            bins28.fill(0.08f)
            return bins28
        }
        for (i in 0 until 28) {
            bins28[i] = raw[min(raw.lastIndex, (i * raw.size) / 28)].coerceIn(0f, 1f)
        }
        return bins28
    }

    private fun drawCoverImage(canvas: Canvas, art: Bitmap, dx: Float, dy: Float, dw: Float, dh: Float, focus: NormalizedPoint) {
        VideoRecorderEngine.drawCover(canvas, art, dx, dy, dw, dh, false, bmpPaint, focus)
    }

    private fun drawBackdropFull(canvas: Canvas, w: Float, h: Float, pal: RecorderVisualizers.PaletteColors, art: Bitmap?, dimAlpha: Float, focus: NormalizedPoint) {
        fill.shader = null
        fill.color = 0xFF09080F.toInt()
        canvas.drawRect(0f, 0f, w, h, fill)
        if (art != null && !art.isRecycled) {
            blurCanvas.drawBitmap(art, null, Rect(0, 0, blurScratch.width, blurScratch.height), bmpPaint)
            bmpPaint.alpha = (0.56f * 255f).roundToInt()
            rf.set(-w * 0.06f, -h * 0.06f, w * 1.06f, h * 1.06f)
            canvas.drawBitmap(blurScratch, null, rf, bmpPaint)
            bmpPaint.alpha = 255
            fill.color = Color.argb((dimAlpha.coerceIn(0f, 1f) * 255f).roundToInt(), 9, 8, 15)
            canvas.drawRect(0f, 0f, w, h, fill)
        }
        fill.shader = RadialGradient(
            w * 0.5f, h * 0.42f, max(w, h) * 0.65f,
            intArrayOf(alpha(pal.primary, 0.24f), alpha(pal.secondary, 0.12f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    private fun drawCoverTile(canvas: Canvas, x: Float, y: Float, size: Float, radius: Float, pal: RecorderVisualizers.PaletteColors, art: Bitmap?, focus: NormalizedPoint) {
        canvas.save()
        rf.set(x, y, x + size, y + size)
        clipPath.reset()
        clipPath.addRoundRect(rf, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (art != null && !art.isRecycled) {
            drawCoverImage(canvas, art, x, y, size, size, focus)
        } else {
            fill.shader = LinearGradient(x, y, x + size, y + size, intArrayOf(pal.primary, pal.secondary, 0xFF120E20.toInt()), floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRect(rf, fill)
            fill.shader = null
            textPaint.typeface = typefaceBold
            textPaint.textSize = size * 0.36f
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = white(0.84f)
            val fm = textPaint.fontMetrics
            canvas.drawText("♪", x + size * 0.5f, y + size * 0.52f - (fm.ascent + fm.descent) * 0.5f, textPaint)
        }
        canvas.restore()
    }

    private fun drawVinylDisc(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        angleDeg: Float,
        pal: RecorderVisualizers.PaletteColors,
        art: Bitmap?,
        labelRatio: Float = 0.34f,
        useArtLabel: Boolean = false,
        grooves: Int = 14,
        focus: NormalizedPoint = NormalizedPoint.CENTER,
    ) {
        fill.shader = null
        fill.color = black(0.58f)
        canvas.drawCircle(cx, cy + 5f, r * 1.015f, fill)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        fill.color = 0xFF0E0C14.toInt()
        canvas.drawCircle(0f, 0f, r, fill)

        stroke.color = white(0.14f)
        stroke.strokeWidth = 1.4f
        canvas.drawCircle(0f, 0f, r - 0.7f, stroke)

        val startR = r * (labelRatio + 0.08f)
        val endR = r * 0.95f
        val step = (endR - startR) / grooves
        for (i in 0..grooves) {
            stroke.color = white(if (i % 3 == 0) 0.085f else 0.04f)
            stroke.strokeWidth = 0.85f
            canvas.drawCircle(0f, 0f, startR + i * step, stroke)
        }

        stroke.color = alpha(pal.accent, 0.14f)
        stroke.strokeWidth = r * 0.2f
        rf.set(-r * 0.68f, -r * 0.68f, r * 0.68f, r * 0.68f)
        canvas.drawArc(rf, -20f, 45f, false, stroke)
        canvas.drawArc(rf, 160f, 45f, false, stroke)

        val lr = r * labelRatio
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(0f, 0f, lr, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (useArtLabel && art != null && !art.isRecycled) {
            drawCoverImage(canvas, art, -lr, -lr, lr * 2f, lr * 2f, focus)
        } else {
            fill.shader = LinearGradient(-lr, -lr, lr, lr, pal.primary, pal.secondary, Shader.TileMode.CLAMP)
            canvas.drawRect(-lr, -lr, lr, lr, fill)
            fill.shader = null
            stroke.color = white(0.22f)
            stroke.strokeWidth = 1f
            canvas.drawCircle(0f, 0f, lr * 0.72f, stroke)
        }
        canvas.restore()

        stroke.color = white(0.35f)
        stroke.strokeWidth = 1.5f
        canvas.drawCircle(0f, 0f, lr, stroke)
        fill.color = 0xFF09080F.toInt()
        canvas.drawCircle(0f, 0f, max(3.5f, lr * 0.18f), fill)
        canvas.restore()
    }

    private fun drawProgressBar(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, progress: Float, pal: RecorderVisualizers.PaletteColors) {
        fill.shader = null
        fill.color = white(0.14f)
        rf.set(x, y, x + w, y + h)
        canvas.drawRoundRect(rf, h * 0.5f, h * 0.5f, fill)
        val fw = max(h, w * progress.coerceIn(0.02f, 1f))
        fill.shader = LinearGradient(x, y, x + w, y, intArrayOf(pal.primary, pal.accent, pal.secondary), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        rf.set(x, y, x + fw, y + h)
        canvas.drawRoundRect(rf, h * 0.5f, h * 0.5f, fill)
        fill.shader = null
    }

    private fun drawText(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align, tf: Typeface = typefaceBold) {
        textPaint.typeface = tf
        textPaint.textSize = size
        textPaint.color = color
        textPaint.textAlign = align
        canvas.drawText(text, x, y, textPaint)
    }

    private fun drawClassic(c: Canvas, st: DrawCtx) {
        val discR = 110f * (1f + st.bass * 0.035f)
        val sleeveSize = 204f
        val sleeveX = (VW - sleeveSize) * 0.5f
        val sleeveY = 104f
        val discCx = VW * 0.5f
        val discCy = sleeveY + sleeveSize * 0.92f

        c.save()
        c.translate(discCx, discCy)
        c.rotate(st.t * 9.2f)
        stroke.strokeWidth = 2.4f
        for (i in 0 until 56) {
            val ang = (i / 56.0) * PI * 2.0
            val bi = if (i < 28) i else 55 - i
            val len = 8f + st.bins[bi] * 36f
            stroke.color = if (i % 2 == 0) alpha(st.pal.primary, 0.82f) else alpha(st.pal.accent, 0.7f)
            val ca = cos(ang).toFloat(); val sa = sin(ang).toFloat()
            c.drawLine(ca * (discR + 4f), sa * (discR + 4f), ca * (discR + 4f + len), sa * (discR + 4f + len), stroke)
        }
        c.restore()

        drawVinylDisc(c, discCx, discCy, discR, st.t * 50f, st.pal, st.art, labelRatio = 0.34f, focus = st.focus)

        fill.shader = null
        fill.color = black(0.55f)
        rf.set(sleeveX - 2f, sleeveY + 8f, sleeveX + sleeveSize + 2f, sleeveY + sleeveSize + 14f)
        c.drawRoundRect(rf, 16f, 16f, fill)
        drawCoverTile(c, sleeveX, sleeveY, sleeveSize, 14f, st.pal, st.art, st.focus)
        rf.set(sleeveX, sleeveY, sleeveX + sleeveSize, sleeveY + sleeveSize)
        stroke.color = white(0.22f); stroke.strokeWidth = 1.4f
        c.drawRoundRect(rf, 14f, 14f, stroke)

        textPaint.typeface = typefaceBold; textPaint.textSize = 22f
        drawText(c, fitTitle(textPaint, st.title, VW - 56f), VW * 0.5f, 514f, 22f, white(0.96f), Paint.Align.CENTER)
        drawText(c, SUBTITLE, VW * 0.5f, 537f, 10.5f, alpha(st.pal.accent, 0.88f), Paint.Align.CENTER, typefaceMono)
        drawProgressBar(c, 56f, 562f, VW - 112f, 5f, st.progress, st.pal)
    }

    private fun drawTurntable(c: Canvas, st: DrawCtx) {
        val px = 26f; val py = 62f; val pw = VW - 52f; val ph = 376f
        fill.shader = null; fill.color = black(0.55f)
        rf.set(px - 2f, py + 8f, px + pw + 2f, py + ph + 14f)
        c.drawRoundRect(rf, 24f, 24f, fill)

        rf.set(px, py, px + pw, py + ph)
        fill.shader = LinearGradient(px, py, px, py + ph, 0xFF1D1A29.toInt(), 0xFF100E17.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(rf, 22f, 22f, fill); fill.shader = null
        stroke.color = white(0.14f); stroke.strokeWidth = 1.4f
        c.drawRoundRect(rf, 22f, 22f, stroke)

        val cx = VW * 0.455f; val cy = py + 168f; val platterR = 118f
        fill.color = 0xFF252233.toInt()
        c.drawCircle(cx, cy, platterR + 8f, fill)
        for (i in 0 until 36) {
            val a = (i / 36.0) * PI * 2.0 + st.t * 0.9
            val me = st.bins[i % 14]
            fill.color = if (i % 3 == 0) alpha(st.pal.accent, 0.32f + me * 0.65f) else white(0.22f)
            c.drawCircle(cx + cos(a).toFloat() * (platterR + 3.5f), cy + sin(a).toFloat() * (platterR + 3.5f), 1.6f, fill)
        }
        drawVinylDisc(c, cx, cy, platterR - 3f, st.t * 54f, st.pal, st.art, 0.36f, true, 14, st.focus)

        val pivX = px + pw - 36f; val pivY = py + 44f
        fill.color = 0xFF2B283B.toInt(); c.drawCircle(pivX, pivY, 20f, fill)
        stroke.color = white(0.25f); stroke.strokeWidth = 1.5f; c.drawCircle(pivX, pivY, 20f, stroke)

        c.save()
        c.translate(pivX, pivY)
        c.rotate(13.8f + st.progress * 9.8f)
        fill.color = 0xFF94A3B8.toInt(); rf.set(-6f, -24f, 6f, -8f); c.drawRoundRect(rf, 3f, 3f, fill)
        linePath.reset(); linePath.moveTo(0f, -6f); linePath.cubicTo(10f, 56f, -14f, 124f, -18f, 174f)
        stroke.color = 0xFFCBD5E1.toInt(); stroke.strokeWidth = 4f; c.drawPath(linePath, stroke)
        c.translate(-18f, 174f); c.rotate(15f)
        rf.set(-6f, -2f, 6f, 20f)
        fill.color = 0xFF181524.toInt(); c.drawRoundRect(rf, 3f, 3f, fill)
        stroke.color = st.pal.primary; stroke.strokeWidth = 1.4f; c.drawRoundRect(rf, 3f, 3f, stroke)
        fill.color = st.pal.accent; c.drawCircle(0f, 17f, 2.8f + st.bass * 1.4f, fill)
        c.restore()

        rf.set(px + 18f, py + ph - 52f, px + 52f, py + ph - 28f)
        fill.color = 0xFF13111C.toInt(); c.drawRoundRect(rf, 6f, 6f, fill)
        stroke.color = alpha(st.pal.primary, 0.5f + st.bass * 0.5f); stroke.strokeWidth = 1.4f; c.drawRoundRect(rf, 6f, 6f, stroke)
        fill.color = st.pal.primary; c.drawCircle(px + 35f, py + ph - 40f, 3.5f, fill)

        val bayX = px + 66f; val bayY = py + ph - 52f; val bayW = pw - 86f; val bayH = 26f
        rf.set(bayX, bayY, bayX + bayW, bayY + bayH)
        fill.color = Color.argb(220, 6, 5, 10); c.drawRoundRect(rf, 6f, 6f, fill)
        val barStep = (bayW - 12f) / 28f
        for (i in 0 until 28) {
            val bh = max(3f, st.bins[i] * (bayH - 8f))
            fill.color = when { i < 10 -> st.pal.primary; i < 20 -> st.pal.accent; else -> st.pal.secondary }
            c.drawRect(bayX + 6f + i * barStep, bayY + bayH - 4f - bh, bayX + 6f + i * barStep + max(2f, barStep - 2f), bayY + bayH - 4f, fill)
        }

        drawText(c, "33 RPM  /  $SUBTITLE", 30f, 480f, 10f, alpha(st.pal.accent, 0.9f), Paint.Align.LEFT, typefaceMono)
        textPaint.typeface = typefaceBold; textPaint.textSize = 24f
        drawText(c, fitTitle(textPaint, st.title, VW - 60f), 30f, 510f, 24f, white(0.96f), Paint.Align.LEFT)
        drawProgressBar(c, 30f, 536f, VW - 60f, 5f, st.progress, st.pal)
        drawText(c, formatTime(st.pos), 30f, 558f, 11f, white(0.52f), Paint.Align.LEFT, typefaceMono)
        drawText(c, formatTime(st.dur), VW - 30f, 558f, 11f, white(0.52f), Paint.Align.RIGHT, typefaceMono)
    }

    private fun drawCassette(c: Canvas, st: DrawCtx) {
        val cw = 304f; val ch = 194f; val cx = (VW - cw) * 0.5f; val cy = 128f
        fill.shader = null; fill.color = black(0.55f)
        rf.set(cx - 2f, cy + 8f, cx + cw + 2f, cy + ch + 14f)
        c.drawRoundRect(rf, 16f, 16f, fill)
        rf.set(cx, cy, cx + cw, cy + ch)
        fill.shader = LinearGradient(cx, cy, cx, cy + ch, 0xFF242031.toInt(), 0xFF12101A.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(rf, 14f, 14f, fill); fill.shader = null
        stroke.color = white(0.16f); stroke.strokeWidth = 1.4f; c.drawRoundRect(rf, 14f, 14f, stroke)

        fill.color = white(0.22f)
        for (p in arrayOf(cx + 12f to cy + 12f, cx + cw - 12f to cy + 12f, cx + 12f to cy + ch - 12f, cx + cw - 12f to cy + ch - 12f)) {
            c.drawCircle(p.first, p.second, 3.2f, fill)
        }

        val lx = cx + 18f; val ly = cy + 16f; val lw = cw - 36f; val lh = 124f
        rf.set(lx, ly, lx + lw, ly + lh); fill.color = 0xFFF4F0E8.toInt(); c.drawRoundRect(rf, 8f, 8f, fill)

        c.save()
        rf.set(lx, ly, lx + lw, ly + 38f)
        clipPath.reset(); clipPath.addRoundRect(rf, 8f, 8f, Path.Direction.CW); c.clipPath(clipPath)
        if (st.art != null && !st.art.isRecycled) {
            drawCoverImage(c, st.art, lx, ly - 55f, lw, lw, st.focus)
            fill.color = Color.argb(102, 10, 8, 18); c.drawRect(rf, fill)
        } else {
            fill.shader = LinearGradient(lx, ly, lx + lw, ly, st.pal.primary, st.pal.secondary, Shader.TileMode.CLAMP)
            c.drawRect(rf, fill); fill.shader = null
        }
        c.restore()

        textPaint.typeface = typefaceBold; textPaint.textSize = 13f
        drawText(c, fitTitle(textPaint, st.title.uppercase(), lw - 62f), lx + 12f, ly + 23f, 13f, Color.WHITE, Paint.Align.LEFT)
        drawText(c, "A-90", lx + lw - 12f, ly + 23f, 10f, st.pal.accent, Paint.Align.RIGHT, typefaceMono)

        val wx = lx + 28f; val wy = ly + 50f; val ww = lw - 56f; val wh = 54f
        rf.set(wx, wy, wx + ww, wy + wh)
        fill.color = 0xFF0D0B14.toInt(); c.drawRoundRect(rf, 27f, 27f, fill)
        stroke.color = alpha(st.pal.primary, 0.35f + st.bass * 0.45f); stroke.strokeWidth = 1.6f; c.drawRoundRect(rf, 27f, 27f, stroke)

        val spY = wy + wh * 0.5f; val leftX = wx + 40f; val rightX = wx + ww - 40f
        c.save()
        clipPath.reset(); clipPath.addRoundRect(rf, 27f, 27f, Path.Direction.CW); c.clipPath(clipPath)
        fill.color = 0xFF261D2E.toInt()
        c.drawCircle(leftX, spY, 30f - st.progress * 8f, fill)
        c.drawCircle(rightX, spY, 20f + st.progress * 9f, fill)
        for ((hx, spd) in arrayOf(leftX to 77f, rightX to 62f)) {
            c.save(); c.translate(hx, spY); c.rotate(-st.t * spd)
            fill.color = 0xFFF8FAFC.toInt(); c.drawCircle(0f, 0f, 14f, fill)
            fill.color = 0xFF110F1A.toInt(); c.drawCircle(0f, 0f, 9.5f, fill)
            fill.color = 0xFFF8FAFC.toInt()
            for (k in 0 until 6) {
                c.save(); c.rotate(k * 60f); c.drawRect(-1.5f, -10.5f, 1.5f, -6f, fill); c.restore()
            }
            c.restore()
        }
        c.restore()

        linePath.reset()
        linePath.moveTo(cx + 46f, cy + ch); linePath.lineTo(cx + 62f, cy + ch - 34f)
        linePath.lineTo(cx + cw - 62f, cy + ch - 34f); linePath.lineTo(cx + cw - 46f, cy + ch); linePath.close()
        fill.color = 0xFF191625.toInt(); c.drawPath(linePath, fill)
        stroke.color = white(0.12f); stroke.strokeWidth = 1f; c.drawPath(linePath, stroke)

        val eqX = 32f; val eqY = 368f; val eqW = VW - 64f; val eqH = 88f
        rf.set(eqX, eqY, eqX + eqW, eqY + eqH)
        fill.color = Color.argb(184, 10, 9, 17); c.drawRoundRect(rf, 12f, 12f, fill)
        stroke.color = white(0.1f); stroke.strokeWidth = 1f; c.drawRoundRect(rf, 12f, 12f, stroke)
        val step = (eqW - 24f) / 28f
        for (i in 0 until 28) {
            val bh = max(5f, st.bins[i] * (eqH - 24f))
            val gx = eqX + 12f + i * step; val gy = eqY + eqH - 12f - bh
            fill.shader = LinearGradient(gx, gy, gx, eqY + eqH - 12f, intArrayOf(st.pal.accent, st.pal.primary, st.pal.secondary), null, Shader.TileMode.CLAMP)
            rf.set(gx, gy, gx + max(3f, step - 3f), eqY + eqH - 12f); c.drawRoundRect(rf, 2f, 2f, fill)
        }
        fill.shader = null

        textPaint.typeface = typefaceBold; textPaint.textSize = 22f
        drawText(c, fitTitle(textPaint, st.title, VW - 56f), VW * 0.5f, 502f, 22f, white(0.96f), Paint.Align.CENTER)
        drawText(c, SUBTITLE, VW * 0.5f, 524f, 10.5f, alpha(st.pal.accent, 0.88f), Paint.Align.CENTER, typefaceMono)
        drawProgressBar(c, 48f, 548f, VW - 96f, 5f, st.progress, st.pal)
    }

    private fun drawJewel(c: Canvas, st: DrawCtx) {
        val cdCx = VW * 0.58f; val cdCy = 296f; val cdR = 104f * (1f + st.bass * 0.025f)
        fill.shader = null; fill.color = black(0.55f); c.drawCircle(cdCx, cdCy + 8f, cdR, fill)
        fill.shader = RadialGradient(cdCx, cdCy, cdR, intArrayOf(0xFFCBD5E1.toInt(), 0xFF94A3B8.toInt(), 0xFFE2E8F0.toInt(), 0xFF64748B.toInt()), floatArrayOf(0.18f, 0.38f, 0.72f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cdCx, cdCy, cdR, fill); fill.shader = null

        c.save(); c.translate(cdCx, cdCy); c.rotate(st.t * 66f)
        val hi = (st.bins[18] + st.bins[22] + st.bins[25]) / 3f
        rf.set(-(cdR - 2f), -(cdR - 2f), cdR - 2f, cdR - 2f)
        fill.color = alpha(st.pal.primary, 0.34f + hi * 0.35f); c.drawArc(rf, 0f, 26f, true, fill)
        fill.color = alpha(st.pal.accent, 0.30f + hi * 0.30f); c.drawArc(rf, 26f, 24f, true, fill)
        fill.color = alpha(st.pal.secondary, 0.36f + hi * 0.35f); c.drawArc(rf, 180f, 26f, true, fill)
        fill.color = alpha(st.pal.accent, 0.28f + hi * 0.28f); c.drawArc(rf, 206f, 24f, true, fill)
        fill.color = white(0.32f); c.drawCircle(0f, 0f, cdR * 0.32f, fill)
        fill.color = 0xFF0C0B14.toInt(); c.drawCircle(0f, 0f, cdR * 0.14f, fill)
        c.restore()

        val jx = 40f; val jy = 94f; val jw = 224f; val jh = 204f
        fill.color = black(0.5f); rf.set(jx - 2f, jy + 8f, jx + jw + 2f, jy + jh + 12f); c.drawRoundRect(rf, 10f, 10f, fill)
        rf.set(jx, jy, jx + jw, jy + jh); fill.color = Color.argb(235, 26, 24, 38); c.drawRoundRect(rf, 8f, 8f, fill)
        fill.color = white(0.08f); rf.set(jx, jy, jx + 24f, jy + jh); c.drawRoundRect(rf, 6f, 6f, fill)
        fill.color = white(0.14f)
        var ry = jy + 8f
        while (ry < jy + jh - 6f) { c.drawRect(jx + 4f, ry, jx + 20f, ry + 1.5f, fill); ry += 6f }
        drawCoverTile(c, jx + 28f, jy + 8f, jw - 36f, 4f, st.pal, st.art, st.focus)
        rf.set(jx, jy, jx + jw, jy + jh); stroke.color = white(0.34f); stroke.strokeWidth = 1.6f; c.drawRoundRect(rf, 8f, 8f, stroke)

        val rx = 40f; val wy = 434f; val rw = VW - 80f; val step = rw / 28f
        for (i in 0 until 28) {
            val amp = 4f + st.bins[i] * 26f
            fill.color = if (i % 2 == 0) st.pal.primary else st.pal.accent
            rf.set(rx + i * step, wy - amp * 0.5f, rx + i * step + max(2.5f, step - 3.5f), wy + amp * 0.5f)
            c.drawRoundRect(rf, 2f, 2f, fill)
        }
        textPaint.typeface = typefaceBold; textPaint.textSize = 22f
        drawText(c, fitTitle(textPaint, st.title, VW - 56f), VW * 0.5f, 504f, 22f, white(0.96f), Paint.Align.CENTER)
        drawText(c, "DIGITAL AUDIO  /  $SUBTITLE", VW * 0.5f, 526f, 10.5f, alpha(st.pal.accent, 0.88f), Paint.Align.CENTER, typefaceMono)
        drawProgressBar(c, 52f, 550f, VW - 104f, 4f, st.progress, st.pal)
    }

    private fun drawPolaroid(c: Canvas, st: DrawCtx) {
        fill.shader = RadialGradient(VW * 0.5f, 260f, 175f + st.bass * 24f, alpha(st.pal.primary, 0.28f + st.bass * 0.2f), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 60f, VW, 460f, fill); fill.shader = null
        drawVinylDisc(c, VW * 0.72f, 162f, 68f, st.t * 60f, st.pal, st.art, 0.38f, false, 8, st.focus)

        c.save(); c.translate(VW * 0.46f, 268f); c.rotate(-6.3f)
        fill.color = black(0.42f); rf.set(-116f, -138f, 116f, 148f); c.drawRoundRect(rf, 6f, 6f, fill)
        fill.color = 0xFFDDD6CA.toInt(); rf.set(-116f, -142f, 116f, 144f); c.drawRoundRect(rf, 6f, 6f, fill)
        fill.color = 0xFF1B1826.toInt(); c.drawRect(-102f, -128f, 102f, 76f, fill)
        c.restore()

        c.save(); c.translate(VW * 0.5f, 278f); c.rotate(2f)
        fill.color = black(0.55f); rf.set(-122f, -142f, 122f, 162f); c.drawRoundRect(rf, 6f, 6f, fill)
        fill.color = 0xFFF6F2EA.toInt(); rf.set(-122f, -150f, 122f, 154f); c.drawRoundRect(rf, 6f, 6f, fill)
        drawCoverTile(c, -108f, -136f, 216f, 2f, st.pal, st.art, st.focus)

        linePath.reset()
        for (i in 0 until 28) {
            val x = -96f + (i / 27f) * 192f
            val y = 104f + (if (i % 2 == 0) -1f else 1f) * (2f + st.bins[i] * 14f)
            if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
        }
        stroke.color = st.pal.secondary; stroke.strokeWidth = 2.2f; c.drawPath(linePath, stroke)
        textPaint.typeface = typefaceBold; textPaint.textSize = 18f
        drawText(c, fitTitle(textPaint, st.title, 206f), 0f, 136f, 18f, 0xFF181520.toInt(), Paint.Align.CENTER)
        c.restore()

        drawText(c, SUBTITLE, VW * 0.5f, 514f, 10.5f, alpha(st.pal.accent, 0.9f), Paint.Align.CENTER, typefaceMono)
        drawProgressBar(c, 64f, 538f, VW - 128f, 5f, st.progress, st.pal)
    }

    private fun drawFloating(c: Canvas, st: DrawCtx) {
        val cx = VW * 0.5f; val cy = 256f; val discR = 112f * (1f + st.bass * 0.028f)
        fill.shader = RadialGradient(cx, cy, discR + 68f + st.bass * 22f, intArrayOf(alpha(st.pal.primary, 0.32f + st.bass * 0.25f), Color.TRANSPARENT), floatArrayOf(0.4f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, discR + 68f, fill); fill.shader = null

        c.save(); c.translate(cx, cy); c.rotate(-st.t * 8f)
        linePath.reset()
        for (i in 0..56) {
            val idx = i % 56
            val ang = (idx / 56.0) * PI * 2.0
            val bi = if (idx < 28) idx else 55 - idx
            val rr = discR + 18f + st.bins[bi] * 28f
            val px = cos(ang).toFloat() * rr; val py = sin(ang).toFloat() * rr
            if (i == 0) linePath.moveTo(px, py) else linePath.lineTo(px, py)
        }
        linePath.close()
        stroke.color = alpha(st.pal.accent, 0.85f); stroke.strokeWidth = 2.2f; c.drawPath(linePath, stroke)
        c.restore()

        drawVinylDisc(c, cx, cy, discR, st.t * 45f, st.pal, st.art, 0.46f, true, 16, st.focus)

        val ringR = discR + 9f
        stroke.color = white(0.14f); stroke.strokeWidth = 2.5f; c.drawCircle(cx, cy, ringR, stroke)
        stroke.color = st.pal.primary; stroke.strokeWidth = 2.8f
        rf.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
        c.drawArc(rf, -90f, st.progress * 360f, false, stroke)
        val endA = -PI * 0.5 + st.progress * PI * 2.0
        fill.color = st.pal.accent; c.drawCircle(cx + cos(endA).toFloat() * ringR, cy + sin(endA).toFloat() * ringR, 4.2f, fill)

        textPaint.typeface = typefaceLight; textPaint.textSize = 26f
        drawText(c, fitTitle(textPaint, st.title, VW - 52f), VW * 0.5f, 478f, 26f, white(0.96f), Paint.Align.CENTER, typefaceLight)
        drawText(c, "$SUBTITLE  /  ${formatTime(st.pos)}", VW * 0.5f, 506f, 10f, alpha(st.pal.accent, 0.78f), Paint.Align.CENTER, typefaceMono)
    }

    private fun drawJukebox(c: Canvas, st: DrawCtx) {
        val cx = VW * 0.5f; val archCy = 232f; val archR = 148f
        linePath.reset()
        rf.set(cx - archR, archCy - archR, cx + archR, archCy + archR)
        linePath.arcTo(rf, 180f, 180f, true); linePath.lineTo(cx + archR, 492f); linePath.lineTo(cx - archR, 492f); linePath.close()
        stroke.color = st.pal.primary; stroke.strokeWidth = 5f; c.drawPath(linePath, stroke)

        val r2 = archR - 10f
        linePath.reset()
        rf.set(cx - r2, archCy - r2, cx + r2, archCy + r2)
        linePath.arcTo(rf, 180f, 180f, true); linePath.lineTo(cx + r2, 482f); linePath.lineTo(cx - r2, 482f); linePath.close()
        stroke.color = alpha(st.pal.accent, 0.7f); stroke.strokeWidth = 1.8f; c.drawPath(linePath, stroke)

        for (i in 0 until 28) {
            val ang = PI + (i / 27.0) * PI
            val tiers = max(1, (st.bins[i] * 6f).roundToInt())
            for (k in 0 until 6) {
                val rr = 96f + k * 7f
                fill.color = if (k < tiers) (if (k >= 4) st.pal.accent else if (k >= 2) st.pal.primary else st.pal.secondary) else white(0.08f)
                c.drawCircle(cx + cos(ang).toFloat() * rr, archCy + sin(ang).toFloat() * rr, 2.3f, fill)
            }
        }
        drawVinylDisc(c, cx, archCy + 14f, 82f, st.t * 63f, st.pal, st.art, 0.4f, true, 10, st.focus)

        rf.set(cx - 122f, 360f, cx + 122f, 456f)
        fill.color = Color.argb(230, 13, 10, 22); c.drawRoundRect(rf, 12f, 12f, fill)
        stroke.color = alpha(st.pal.accent, 0.55f); stroke.strokeWidth = 1.5f; c.drawRoundRect(rf, 12f, 12f, stroke)
        fill.color = 0xFFCBD5E1.toInt()
        for (p in arrayOf(cx - 112f to 370f, cx + 112f to 370f, cx - 112f to 446f, cx + 112f to 446f)) {
            c.drawCircle(p.first, p.second, 2.5f, fill)
        }
        drawText(c, "NOW SPINNING  /  $SUBTITLE", cx, 386f, 10f, st.pal.accent, Paint.Align.CENTER, typefaceMono)
        textPaint.typeface = typefaceBold; textPaint.textSize = 22f
        drawText(c, fitTitle(textPaint, st.title.uppercase(), 218f), cx, 416f, 22f, Color.WHITE, Paint.Align.CENTER)
        drawProgressBar(c, cx - 96f, 434f, 192f, 5f, st.progress, st.pal)
        drawText(c, "STEREO HI-FI  01", cx, 524f, 10f, white(0.48f), Paint.Align.CENTER, typefaceMono)
    }

    private fun drawMagazine(c: Canvas, st: DrawCtx) {
        val mx = 22f; val my = 24f; val mw = VW - 44f; val mh = VH - 48f
        fill.shader = null
        stroke.color = white(0.24f); stroke.strokeWidth = 1.2f; c.drawRect(mx, my, mx + mw, my + mh, stroke)
        drawText(c, "SIDE A  /  VOL. 01", mx + 12f, my + 22f, 10f, alpha(st.pal.accent, 0.92f), Paint.Align.LEFT, typefaceMono)
        drawText(c, SUBTITLE, mx + mw - 12f, my + 22f, 10f, alpha(st.pal.accent, 0.92f), Paint.Align.RIGHT, typefaceMono)
        stroke.color = white(0.2f); c.drawLine(mx, my + 34f, mx + mw, my + 34f, stroke)

        c.save(); c.clipRect(mx, my + 34f, mx + mw, my + 300f)
        drawVinylDisc(c, mx + mw - 14f, my + 166f, 98f * (1f + st.bass * 0.02f), st.t * 52f, st.pal, st.art, 0.34f, focus = st.focus)
        c.restore()

        drawCoverTile(c, mx + 14f, my + 48f, 210f, 0f, st.pal, st.art, st.focus)
        stroke.color = white(0.32f); stroke.strokeWidth = 1.2f; c.drawRect(mx + 14f, my + 48f, mx + 224f, my + 258f, stroke)

        val splitY = my + 274f
        stroke.color = white(0.2f); c.drawLine(mx, splitY, mx + mw, splitY, stroke)
        val words = st.title.trim().ifEmpty { "SINGCOMFY COVER" }.uppercase().split(Regex("\\s+"))
        val l1 = words.firstOrNull() ?: "SINGCOMFY"
        val l2 = if (words.size > 1) words.drop(1).joinToString(" ") else "COVER"
        textPaint.typeface = typefaceBold; textPaint.textSize = 40f
        drawText(c, fitTitle(textPaint, l1, mw - 36f), mx + 14f, splitY + 48f, 40f, Color.WHITE, Paint.Align.LEFT)
        drawText(c, fitTitle(textPaint, l2, mw - 56f), mx + 14f, splitY + 92f, 40f, st.pal.primary, Paint.Align.LEFT)
        fill.color = st.pal.accent; c.drawCircle(mx + mw - 24f, splitY + 82f, 6f + st.bass * 4f, fill)

        val eqTop = splitY + 124f; val eqH = 110f
        stroke.color = white(0.2f); c.drawLine(mx, eqTop, mx + mw, eqTop, stroke)
        val barW = (mw - 28f) / 28f
        for (i in 0 until 28) {
            val bh = max(4f, st.bins[i] * (eqH - 28f))
            fill.color = when { i % 4 == 0 -> st.pal.accent; i % 2 == 0 -> st.pal.primary; else -> white(0.72f) }
            c.drawRect(mx + 14f + i * barW, eqTop + eqH - 14f - bh, mx + 14f + i * barW + max(2f, barW - 2.5f), eqTop + eqH - 14f, fill)
        }
        drawProgressBar(c, mx + 14f, my + mh - 28f, mw - 28f, 4f, st.progress, st.pal)
    }

    private fun drawGlass(c: Canvas, st: DrawCtx) {
        fill.shader = RadialGradient(VW * 0.5f, VH * 0.46f, 190f + st.bass * 30f, intArrayOf(alpha(st.pal.primary, 0.34f + st.bass * 0.22f), alpha(st.pal.secondary, 0.18f), Color.TRANSPARENT), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, VW, VH, fill); fill.shader = null

        val gx = 28f; val gy = 74f; val gw = VW - 56f; val gh = 492f
        fill.color = black(0.45f); rf.set(gx - 2f, gy + 10f, gx + gw + 2f, gy + gh + 16f); c.drawRoundRect(rf, 28f, 28f, fill)
        rf.set(gx, gy, gx + gw, gy + gh); fill.color = Color.argb(174, 20, 18, 30); c.drawRoundRect(rf, 26f, 26f, fill)
        stroke.color = white(0.22f); stroke.strokeWidth = 1.3f; c.drawRoundRect(rf, 26f, 26f, stroke)

        drawVinylDisc(c, gx + gw - 74f, gy + 124f, 72f, st.t * 54f, st.pal, st.art, 0.34f, false, 8, st.focus)
        drawCoverTile(c, gx + 24f, gy + 30f, 186f, 18f, st.pal, st.art, st.focus)
        rf.set(gx + 24f, gy + 30f, gx + 210f, gy + 216f); stroke.color = white(0.24f); stroke.strokeWidth = 1.2f; c.drawRoundRect(rf, 18f, 18f, stroke)

        textPaint.typeface = typefaceBold; textPaint.textSize = 21f
        drawText(c, fitTitle(textPaint, st.title, gw - 48f), gx + 24f, gy + 252f, 21f, Color.WHITE, Paint.Align.LEFT)
        drawText(c, SUBTITLE, gx + 24f, gy + 272f, 11f, alpha(st.pal.accent, 0.88f), Paint.Align.LEFT, typefaceMono)

        val eqX = gx + 24f; val eqY = gy + 294f; val eqW = gw - 48f; val eqH = 54f
        rf.set(eqX, eqY, eqX + eqW, eqY + eqH); fill.color = white(0.05f); c.drawRoundRect(rf, 12f, 12f, fill)
        val step = (eqW - 18f) / 28f
        for (i in 0 until 28) {
            val bh = max(4f, st.bins[i] * (eqH - 16f))
            fill.color = if (i % 2 == 0) st.pal.primary else st.pal.accent
            rf.set(eqX + 9f + i * step, eqY + (eqH - bh) * 0.5f, eqX + 9f + i * step + max(2.5f, step - 3f), eqY + (eqH + bh) * 0.5f)
            c.drawRoundRect(rf, 99f, 99f, fill)
        }

        val scX = gx + 24f; val scY = gy + 378f; val scW = gw - 48f
        drawProgressBar(c, scX, scY, scW, 5f, st.progress, st.pal)
        fill.color = Color.WHITE; c.drawCircle(scX + scW * st.progress, scY + 2.5f, 5.5f, fill)
        drawText(c, formatTime(st.pos), scX, scY + 22f, 10.5f, white(0.6f), Paint.Align.LEFT, typefaceMono)
        drawText(c, formatTime(st.dur), scX + scW, scY + 22f, 10.5f, white(0.6f), Paint.Align.RIGHT, typefaceMono)

        val trY = gy + 440f; val midX = gx + gw * 0.5f
        fill.color = st.pal.primary; c.drawCircle(midX, trY, 22f, fill)
        fill.color = 0xFF0B0A12.toInt()
        rf.set(midX - 6f, trY - 8f, midX - 1.8f, trY + 8f); c.drawRoundRect(rf, 2f, 2f, fill)
        rf.set(midX + 2f, trY - 8f, midX + 6.2f, trY + 8f); c.drawRoundRect(rf, 2f, 2f, fill)

        fill.color = white(0.78f)
        linePath.reset(); linePath.moveTo(midX - 58f, trY); linePath.lineTo(midX - 46f, trY - 8f); linePath.lineTo(midX - 46f, trY + 8f); linePath.close()
        c.drawPath(linePath, fill); c.drawRect(midX - 61f, trY - 8f, midX - 58.4f, trY + 8f, fill)
        linePath.reset(); linePath.moveTo(midX + 58f, trY); linePath.lineTo(midX + 46f, trY - 8f); linePath.lineTo(midX + 46f, trY + 8f); linePath.close()
        c.drawPath(linePath, fill); c.drawRect(midX + 58.4f, trY - 8f, midX + 61f, trY + 8f, fill)
    }

    private fun drawReel(c: Canvas, st: DrawCtx) {
        val dx = 22f; val dy = 48f; val dw = VW - 44f; val dh = 524f
        fill.shader = null; fill.color = black(0.55f); rf.set(dx - 2f, dy + 8f, dx + dw + 2f, dy + dh + 14f); c.drawRoundRect(rf, 20f, 20f, fill)
        rf.set(dx, dy, dx + dw, dy + dh)
        fill.shader = LinearGradient(dx, dy, dx, dy + dh, intArrayOf(0xFF22202D.toInt(), 0xFF15131D.toInt(), 0xFF100E17.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(rf, 18f, 18f, fill); fill.shader = null
        stroke.color = white(0.16f); stroke.strokeWidth = 1.4f; c.drawRoundRect(rf, 18f, 18f, stroke)

        val reelY = dy + 104f; val leftRx = VW * 0.305f; val rightRx = VW * 0.695f; val reelR = 66f
        linePath.reset()
        linePath.moveTo(leftRx - 44f, reelY + 34f); linePath.lineTo(dx + 34f, dy + 224f)
        linePath.lineTo(VW * 0.5f, dy + 242f); linePath.lineTo(dx + dw - 34f, dy + 224f); linePath.lineTo(rightRx + 44f, reelY + 34f)
        stroke.color = 0xFF332B3D.toInt(); stroke.strokeWidth = 3f; c.drawPath(linePath, stroke)

        for ((rx, spd) in arrayOf(leftRx to 64f, rightRx to 55f)) {
            c.save(); c.translate(rx, reelY)
            fill.color = 0xFF18131F.toInt(); c.drawCircle(0f, 0f, reelR - 6f, fill)
            c.rotate(st.t * spd)
            fill.color = 0xFFCBD5E1.toInt(); c.drawCircle(0f, 0f, reelR, fill)
            fill.color = 0xFF181421.toInt()
            for (k in 0 until 3) {
                val a = k * 120f
                val outer = reelR * 0.84f; val inner = reelR * 0.34f
                linePath.reset()
                rf.set(-outer, -outer, outer, outer); linePath.arcTo(rf, a + 16f, 88f, true)
                rf.set(-inner, -inner, inner, inner); linePath.arcTo(rf, a + 104f, -88f, false)
                linePath.close(); c.drawPath(linePath, fill)
            }
            fill.color = 0xFF1E1B29.toInt(); c.drawCircle(0f, 0f, 17f, fill)
            stroke.color = st.pal.primary; stroke.strokeWidth = 2.4f; c.drawCircle(0f, 0f, 17f, stroke)
            fill.color = 0xFFF8FAFC.toInt(); c.drawCircle(0f, 0f, 5f, fill)
            c.restore()
        }

        for (p in arrayOf(dx + 34f to dy + 224f, dx + dw - 34f to dy + 224f)) {
            fill.color = 0xFF94A3B8.toInt(); c.drawCircle(p.first, p.second, 9f, fill)
            fill.color = 0xFF14121C.toInt(); c.drawCircle(p.first, p.second, 3f, fill)
        }
        rf.set(VW * 0.5f - 48f, dy + 218f, VW * 0.5f + 48f, dy + 254f)
        fill.color = 0xFF262336.toInt(); c.drawRoundRect(rf, 8f, 8f, fill)
        stroke.color = white(0.2f); stroke.strokeWidth = 1f; c.drawRoundRect(rf, 8f, 8f, stroke)
        drawText(c, "MASTER HEAD", VW * 0.5f, dy + 239f, 9f, white(0.65f), Paint.Align.CENTER, typefaceMono)

        val vuY = dy + 276f; val vuW = (dw - 46f) * 0.5f; val vuH = 74f
        val leftLvl = (st.bins[1] + st.bins[4] + st.bins[7]) / 3f
        val rightLvl = (st.bins[2] + st.bins[6] + st.bins[11]) / 3f
        for ((vx, lvl, chLbl) in arrayOf(Triple(dx + 18f, leftLvl, "VU L"), Triple(dx + 28f + vuW, rightLvl, "VU R"))) {
            rf.set(vx, vuY, vx + vuW, vuY + vuH)
            fill.color = alpha(st.pal.accent, 0.12f + st.bass * 0.14f); c.drawRoundRect(rf, 8f, 8f, fill)
            stroke.color = white(0.22f); stroke.strokeWidth = 1.2f; c.drawRoundRect(rf, 8f, 8f, stroke)
            val mCx = vx + vuW * 0.5f; val mCy = vuY + vuH + 6f
            rf.set(mCx - 52f, mCy - 52f, mCx + 52f, mCy + 52f)
            stroke.color = white(0.45f); stroke.strokeWidth = 1.5f; c.drawArc(rf, 223f, 94f, false, stroke)
            stroke.color = st.pal.primary; c.drawArc(rf, 292f, 25f, false, stroke)
            val nAng = PI * (1.26 + min(1f, lvl * 1.25f) * 0.48)
            stroke.color = st.pal.accent; stroke.strokeWidth = 2f
            c.drawLine(mCx, mCy - 6f, mCx + cos(nAng).toFloat() * 56f, mCy + sin(nAng).toFloat() * 56f, stroke)
            drawText(c, chLbl, vx + 8f, vuY + 14f, 9f, white(0.65f), Paint.Align.LEFT, typefaceMono)
        }

        val anX = dx + 18f; val anY = dy + 366f; val anW = dw - 36f; val anH = 44f
        rf.set(anX, anY, anX + anW, anY + anH); fill.color = Color.argb(224, 7, 6, 11); c.drawRoundRect(rf, 8f, 8f, fill)
        val step = (anW - 14f) / 28f
        for (i in 0 until 28) {
            val bh = max(3f, st.bins[i] * (anH - 12f))
            fill.color = if (i > 20) st.pal.primary else st.pal.accent
            c.drawRect(anX + 7f + i * step, anY + anH - 6f - bh, anX + 7f + i * step + max(2f, step - 2.5f), anY + anH - 6f, fill)
        }
        textPaint.typeface = typefaceBold; textPaint.textSize = 21f
        drawText(c, fitTitle(textPaint, st.title, dw - 48f), VW * 0.5f, dy + 448f, 21f, Color.WHITE, Paint.Align.CENTER)
        drawText(c, "15 IPS MASTER  /  $SUBTITLE", VW * 0.5f, dy + 468f, 10f, alpha(st.pal.accent, 0.88f), Paint.Align.CENTER, typefaceMono)
        drawProgressBar(c, dx + 26f, dy + 490f, dw - 52f, 5f, st.progress, st.pal)
    }

    private fun dimAlpha(style: VinylStyle): Float = when (style) {
        VinylStyle.CLASSIC -> 0.58f
        VinylStyle.TURNTABLE -> 0.72f
        VinylStyle.CASSETTE -> 0.64f
        VinylStyle.JEWEL -> 0.62f
        VinylStyle.POLAROID -> 0.56f
        VinylStyle.FLOATING -> 0.78f
        VinylStyle.JUKEBOX -> 0.76f
        VinylStyle.MAGAZINE -> 0.80f
        VinylStyle.GLASS -> 0.44f
        VinylStyle.REEL -> 0.78f
    }

    fun draw(
        canvas: Canvas,
        style: VinylStyle,
        w: Float,
        h: Float,
        artwork: Bitmap?,
        bins: FloatArray,
        bass: Float,
        timeSec: Float,
        durationSec: Float,
        songTitle: String,
        palette: VisualizerPalette,
        backdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
    ) {
        val pal = RecorderVisualizers.colorsFor(palette)
        val normBins = normalizeBins(bins)
        val art = artwork?.takeIf { !it.isRecycled }
        val dur = max(0f, durationSec)
        val pos = if (dur > 0f) timeSec.coerceIn(0f, dur) else max(0f, timeSec)
        val progress = if (dur > 0f) (pos / dur).coerceIn(0f, 1f) else (sin(timeSec * 0.25f) * 0.5f + 0.5f)

        drawBackdropFull(canvas, w, h, pal, art, dimAlpha(style), backdropFocus)

        val scale = min(w / VW, h / VH) * if (w > h * 1.15f) 0.96f else 1f
        val ox = (w - VW * scale) * 0.5f
        val oy = (h - VH * scale) * 0.5f

        val st = DrawCtx(
            pal = pal,
            bins = normBins,
            bass = bass,
            t = timeSec,
            progress = progress,
            dur = if (dur > 0f) dur else 180f,
            pos = if (dur > 0f) pos else progress * 180f,
            title = songTitle.trim().ifEmpty { "SingComfy Cover" },
            art = art,
            focus = backdropFocus,
        )

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        when (style) {
            VinylStyle.CLASSIC -> drawClassic(canvas, st)
            VinylStyle.TURNTABLE -> drawTurntable(canvas, st)
            VinylStyle.CASSETTE -> drawCassette(canvas, st)
            VinylStyle.JEWEL -> drawJewel(canvas, st)
            VinylStyle.POLAROID -> drawPolaroid(canvas, st)
            VinylStyle.FLOATING -> drawFloating(canvas, st)
            VinylStyle.JUKEBOX -> drawJukebox(canvas, st)
            VinylStyle.MAGAZINE -> drawMagazine(canvas, st)
            VinylStyle.GLASS -> drawGlass(canvas, st)
            VinylStyle.REEL -> drawReel(canvas, st)
        }
        canvas.restore()
    }
}
