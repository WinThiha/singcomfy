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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Kotlin Canvas port of Desktop's 10 Vinyl Card styles (desktop/src/renderer/recorder/vinylStyles.ts).
 * Renders onto a virtual 360x640 artboard fitted cleanly into any aspect ratio (9:16, 4:5, 1:1, 16:9)
 * while the ambient backdrop fills edge-to-edge.
 */
object VinylStyles {
    private const val SUBTITLE = "SINGCOMFY COVER"

    private class ThreadState {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val bmp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF()
        val path = Path()
        val blurScratch = Bitmap.createBitmap(48, 36, Bitmap.Config.ARGB_8888)
        val blurCanvas = Canvas(blurScratch)
        val normBins = FloatArray(28)
    }

    private val threadState = ThreadLocal.withInitial { ThreadState() }

    private fun state(): ThreadState = threadState.get()!!

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun withAlphaF(color: Int, alpha: Float): Int =
        withAlpha(color, (alpha * 255f).roundToInt())

    private fun normalizeBins(raw: FloatArray, out: FloatArray): FloatArray {
        if (raw.isEmpty()) {
            out.fill(0f)
            return out
        }
        if (raw.size == 28) {
            System.arraycopy(raw, 0, out, 0, 28)
            return out
        }
        for (i in 0 until 28) {
            out[i] = raw[min(raw.lastIndex, (i * raw.size) / 28)]
        }
        return out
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

    private fun formatTime(sec: Float): String {
        val s = max(0, floor(sec).toInt())
        val m = s / 60
        val rem = s % 60
        return "%d:%02d".format(m, rem)
    }

    private fun fitTitle(paint: Paint, title: String, maxWidth: Float): String {
        var text = title.trim().ifEmpty { "SingComfy Cover" }
        if (paint.measureText(text) <= maxWidth) return text
        while (text.length > 6 && paint.measureText("$text…") > maxWidth) {
            text = text.dropLast(1)
        }
        return "${text.trimEnd()}…"
    }

    private fun setFont(paint: Paint, size: Float, bold: Boolean = true, mono: Boolean = false, thin: Boolean = false) {
        paint.textSize = size
        paint.typeface = when {
            mono -> Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
            thin -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            else -> Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun drawCover(canvas: Canvas, st: ThreadState, bmp: Bitmap, dx: Float, dy: Float, dw: Float, dh: Float) {
        val sw = bmp.width.toFloat()
        val sh = bmp.height.toFloat()
        if (sw <= 0f || sh <= 0f) return
        val scale = max(dw / sw, dh / sh)
        val cw = dw / scale
        val ch = dh / scale
        val sx = ((sw - cw) * 0.5f).toInt().coerceAtLeast(0)
        val sy = ((sh - ch) * 0.5f).toInt().coerceAtLeast(0)
        val sr = Rect(sx, sy, (sx + cw).roundToInt().coerceAtMost(bmp.width), (sy + ch).roundToInt().coerceAtMost(bmp.height))
        st.rect.set(dx, dy, dx + dw, dy + dh)
        canvas.drawBitmap(bmp, sr, st.rect, st.bmp)
    }

    private fun drawBackdropFull(
        canvas: Canvas,
        st: ThreadState,
        w: Float,
        h: Float,
        pal: RecorderVisualizers.PaletteColors,
        art: Bitmap?,
        dim: Float,
    ) {
        st.fill.shader = null
        st.fill.color = 0xFF09080F.toInt()
        canvas.drawRect(0f, 0f, w, h, st.fill)
        if (art != null && !art.isRecycled) {
            st.blurCanvas.drawBitmap(art, null, Rect(0, 0, st.blurScratch.width, st.blurScratch.height), st.bmp)
            st.bmp.alpha = (0.56f * 255f).roundToInt()
            st.rect.set(-w * 0.06f, -h * 0.06f, w * 1.06f, h * 1.06f)
            canvas.drawBitmap(st.blurScratch, null, st.rect, st.bmp)
            st.bmp.alpha = 255
            st.fill.color = withAlphaF(0xFF09080F.toInt(), dim)
            canvas.drawRect(0f, 0f, w, h, st.fill)
        }
        st.fill.shader = RadialGradient(
            w * 0.5f, h * 0.44f, max(w, h) * 0.65f,
            intArrayOf(withAlphaF(pal.primary, 0.24f), withAlphaF(pal.secondary, 0.12f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, st.fill)
        st.fill.shader = null
    }

    private fun drawCoverTile(
        canvas: Canvas,
        st: ThreadState,
        x: Float,
        y: Float,
        size: Float,
        radius: Float,
        pal: RecorderVisualizers.PaletteColors,
        art: Bitmap?,
    ) {
        canvas.save()
        st.rect.set(x, y, x + size, y + size)
        st.path.reset()
        st.path.addRoundRect(st.rect, radius, radius, Path.Direction.CW)
        canvas.clipPath(st.path)
        if (art != null && !art.isRecycled) {
            drawCover(canvas, st, art, x, y, size, size)
        } else {
            st.fill.shader = LinearGradient(
                x, y, x + size, y + size,
                intArrayOf(pal.primary, pal.secondary, 0xFF120E20.toInt()),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(st.rect, st.fill)
            st.fill.shader = null
            setFont(st.text, size * 0.36f, bold = true)
            st.text.textAlign = Paint.Align.CENTER
            st.text.color = withAlphaF(Color.WHITE, 0.84f)
            val fm = st.text.fontMetrics
            canvas.drawText("♪", x + size * 0.5f, y + size * 0.5f - (fm.ascent + fm.descent) * 0.5f, st.text)
        }
        canvas.restore()
    }

    private fun drawVinylDisc(
        canvas: Canvas,
        st: ThreadState,
        cx: Float,
        cy: Float,
        r: Float,
        angleRad: Float,
        pal: RecorderVisualizers.PaletteColors,
        art: Bitmap?,
        labelRatio: Float = 0.34f,
        useArtLabel: Boolean = false,
        grooves: Int = 14,
    ) {
        // Soft drop shadow
        st.fill.shader = null
        st.fill.color = withAlphaF(Color.BLACK, 0.52f)
        canvas.drawCircle(cx, cy + 7f, r * 1.03f, st.fill)
        st.fill.color = 0xFF0E0C14.toInt()
        canvas.drawCircle(cx, cy, r, st.fill)

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate((angleRad * 180.0 / PI).toFloat())

        st.stroke.shader = null
        st.stroke.color = withAlphaF(Color.WHITE, 0.14f)
        st.stroke.strokeWidth = 1.4f
        canvas.drawCircle(0f, 0f, r - 0.7f, st.stroke)

        val startR = r * (labelRatio + 0.08f)
        val endR = r * 0.95f
        val step = (endR - startR) / max(1, grooves)
        st.stroke.strokeWidth = 0.85f
        for (i in 0..grooves) {
            st.stroke.color = if (i % 3 == 0) withAlphaF(Color.WHITE, 0.085f) else withAlphaF(Color.WHITE, 0.04f)
            canvas.drawCircle(0f, 0f, startR + i * step, st.stroke)
        }

        // Radial groove arcs (rotates with disc)
        st.stroke.color = withAlphaF(pal.accent, 0.14f)
        st.stroke.strokeWidth = r * 0.2f
        val arcR = r * 0.68f
        st.rect.set(-arcR, -arcR, arcR, arcR)
        canvas.drawArc(st.rect, -20.6f, 44.7f, false, st.stroke)
        canvas.drawArc(st.rect, 159.4f, 44.7f, false, st.stroke)

        val lr = r * labelRatio
        canvas.save()
        st.path.reset()
        st.path.addCircle(0f, 0f, lr, Path.Direction.CW)
        canvas.clipPath(st.path)
        if (useArtLabel && art != null && !art.isRecycled) {
            drawCover(canvas, st, art, -lr, -lr, lr * 2f, lr * 2f)
        } else {
            st.fill.shader = LinearGradient(-lr, -lr, lr, lr, intArrayOf(pal.primary, pal.secondary), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(0f, 0f, lr, st.fill)
            st.fill.shader = null
            st.stroke.color = withAlphaF(Color.WHITE, 0.22f)
            st.stroke.strokeWidth = 1f
            canvas.drawCircle(0f, 0f, lr * 0.72f, st.stroke)
        }
        canvas.restore()

        st.stroke.color = withAlphaF(Color.WHITE, 0.35f)
        st.stroke.strokeWidth = 1.5f
        canvas.drawCircle(0f, 0f, lr, st.stroke)

        st.fill.color = 0xFF09080F.toInt()
        canvas.drawCircle(0f, 0f, max(3.5f, lr * 0.18f), st.fill)
        canvas.restore()
    }

    private fun drawProgressBar(
        canvas: Canvas,
        st: ThreadState,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        progress: Float,
        pal: RecorderVisualizers.PaletteColors,
    ) {
        st.fill.shader = null
        st.fill.color = withAlphaF(Color.WHITE, 0.14f)
        st.rect.set(x, y, x + w, y + h)
        canvas.drawRoundRect(st.rect, h * 0.5f, h * 0.5f, st.fill)
        val fw = max(h, w * progress.coerceIn(0.02f, 1f))
        st.fill.shader = LinearGradient(
            x, y, x + w, y,
            intArrayOf(pal.primary, pal.accent, pal.secondary),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        st.rect.set(x, y, x + fw, y + h)
        canvas.drawRoundRect(st.rect, h * 0.5f, h * 0.5f, st.fill)
        st.fill.shader = null
    }

    private fun drawShadowCard(canvas: Canvas, st: ThreadState, x: Float, y: Float, w: Float, h: Float, r: Float, fillColor: Int) {
        st.fill.shader = null
        st.fill.color = withAlphaF(Color.BLACK, 0.42f)
        st.rect.set(x - 2f, y + 6f, x + w + 2f, y + h + 11f)
        canvas.drawRoundRect(st.rect, r + 2f, r + 2f, st.fill)
        st.fill.color = fillColor
        st.rect.set(x, y, x + w, y + h)
        canvas.drawRoundRect(st.rect, r, r, st.fill)
    }

    private data class DrawCtx(
        val pal: RecorderVisualizers.PaletteColors,
        val bins: FloatArray,
        val bass: Float,
        val t: Float,
        val progress: Float,
        val dur: Float,
        val pos: Float,
        val title: String,
        val art: Bitmap?,
    )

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
        progressSec: Float = timeSec,
    ) {
        val st = state()
        val pal = RecorderVisualizers.colorsFor(palette)
        val nBins = normalizeBins(bins, st.normBins)
        val safeDur = max(0f, durationSec)
        val safePos = if (safeDur > 0f) progressSec.coerceIn(0f, safeDur) else max(0f, progressSec)
        val progress = if (safeDur > 0f) (safePos / safeDur).coerceIn(0f, 1f) else (sin(timeSec * 0.25f) * 0.5f + 0.5f)
        val art = artwork?.takeIf { !it.isRecycled }

        drawBackdropFull(canvas, st, w, h, pal, art, dimAlpha(style))

        val vw = 360f
        val vh = 640f
        val scale = min(w / vw, h / vh) * if (w > h * 1.15f) 0.96f else 1f
        val ox = (w - vw * scale) * 0.5f
        val oy = (h - vh * scale) * 0.5f

        val ctx = DrawCtx(
            pal = pal,
            bins = nBins,
            bass = bass,
            t = timeSec,
            progress = progress,
            dur = if (safeDur > 0f) safeDur else 180f,
            pos = if (safeDur > 0f) safePos else progress * 180f,
            title = songTitle.trim().ifEmpty { "SingComfy Cover" },
            art = art,
        )

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        when (style) {
            VinylStyle.CLASSIC -> drawClassic(canvas, st, ctx, vw)
            VinylStyle.TURNTABLE -> drawTurntable(canvas, st, ctx, vw)
            VinylStyle.CASSETTE -> drawCassette(canvas, st, ctx, vw)
            VinylStyle.JEWEL -> drawJewel(canvas, st, ctx, vw)
            VinylStyle.POLAROID -> drawPolaroid(canvas, st, ctx, vw)
            VinylStyle.FLOATING -> drawFloating(canvas, st, ctx, vw)
            VinylStyle.JUKEBOX -> drawJukebox(canvas, st, ctx, vw)
            VinylStyle.MAGAZINE -> drawMagazine(canvas, st, ctx, vw, vh)
            VinylStyle.GLASS -> drawGlass(canvas, st, ctx, vw, vh)
            VinylStyle.REEL -> drawReel(canvas, st, ctx, vw)
        }
        canvas.restore()
    }

    private fun drawClassic(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val discR = 110f * (1f + d.bass * 0.035f)
        val sleeveSize = 204f
        val sleeveX = (w - sleeveSize) * 0.5f
        val sleeveY = 104f
        val discCx = w * 0.5f
        val discCy = sleeveY + sleeveSize * 0.92f

        val spokes = 56
        canvas.save()
        canvas.translate(discCx, discCy)
        canvas.rotate((d.t * 0.16f * 180.0 / PI).toFloat())
        st.stroke.strokeWidth = 2.4f
        for (i in 0 until spokes) {
            val ang = (i.toDouble() / spokes) * PI * 2.0
            val bi = if (i < 28) i else 55 - i
            val len = 8f + d.bins[bi] * 36f
            st.stroke.color = if (i % 2 == 0) withAlphaF(d.pal.primary, 0.82f) else withAlphaF(d.pal.accent, 0.7f)
            val ca = cos(ang).toFloat()
            val sa = sin(ang).toFloat()
            canvas.drawLine(ca * (discR + 4f), sa * (discR + 4f), ca * (discR + 4f + len), sa * (discR + 4f + len), st.stroke)
        }
        canvas.restore()

        drawVinylDisc(canvas, st, discCx, discCy, discR, d.t * 0.88f, d.pal, d.art, labelRatio = 0.34f)
        drawShadowCard(canvas, st, sleeveX, sleeveY, sleeveSize, sleeveSize, 14f, 0xFF14111F.toInt())
        drawCoverTile(canvas, st, sleeveX, sleeveY, sleeveSize, 14f, d.pal, d.art)
        st.stroke.color = withAlphaF(Color.WHITE, 0.22f)
        st.stroke.strokeWidth = 1.4f
        st.rect.set(sleeveX, sleeveY, sleeveX + sleeveSize, sleeveY + sleeveSize)
        canvas.drawRoundRect(st.rect, 14f, 14f, st.stroke)

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = withAlphaF(Color.WHITE, 0.96f)
        setFont(st.text, 22f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, w - 56f), w * 0.5f, 514f, st.text)

        st.text.color = withAlphaF(d.pal.accent, 0.88f)
        setFont(st.text, 10.5f, bold = true, mono = true)
        canvas.drawText(SUBTITLE, w * 0.5f, 537f, st.text)
        drawProgressBar(canvas, st, 56f, 562f, w - 112f, 5f, d.progress, d.pal)
    }

    private fun drawTurntable(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val px = 26f
        val py = 62f
        val pw = w - 52f
        val ph = 376f
        st.fill.shader = null
        st.fill.color = withAlphaF(Color.BLACK, 0.5f)
        st.rect.set(px - 2f, py + 8f, px + pw + 2f, py + ph + 14f)
        canvas.drawRoundRect(st.rect, 24f, 24f, st.fill)
        st.fill.shader = LinearGradient(px, py, px, py + ph, intArrayOf(0xFF1D1A29.toInt(), 0xFF100E17.toInt()), null, Shader.TileMode.CLAMP)
        st.rect.set(px, py, px + pw, py + ph)
        canvas.drawRoundRect(st.rect, 22f, 22f, st.fill)
        st.fill.shader = null
        st.stroke.color = withAlphaF(Color.WHITE, 0.14f)
        st.stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(st.rect, 22f, 22f, st.stroke)

        val cx = w * 0.455f
        val cy = py + 168f
        val platterR = 118f
        st.fill.color = 0xFF252233.toInt()
        canvas.drawCircle(cx, cy, platterR + 8f, st.fill)

        val dots = 36
        for (i in 0 until dots) {
            val a = (i.toDouble() / dots) * PI * 2.0 + d.t * 0.9
            val midEnergy = d.bins[i % 14]
            st.fill.color = if (i % 3 == 0) withAlphaF(d.pal.accent, 0.32f + midEnergy * 0.65f) else withAlphaF(Color.WHITE, 0.22f)
            canvas.drawCircle(cx + cos(a).toFloat() * (platterR + 3.5f), cy + sin(a).toFloat() * (platterR + 3.5f), 1.6f, st.fill)
        }

        drawVinylDisc(canvas, st, cx, cy, platterR - 3f, d.t * 0.95f, d.pal, d.art, labelRatio = 0.36f, useArtLabel = true)

        val pivX = px + pw - 36f
        val pivY = py + 44f
        st.fill.color = 0xFF2B283B.toInt()
        canvas.drawCircle(pivX, pivY, 20f, st.fill)
        st.stroke.color = withAlphaF(Color.WHITE, 0.25f)
        st.stroke.strokeWidth = 1.5f
        canvas.drawCircle(pivX, pivY, 20f, st.stroke)

        canvas.save()
        canvas.translate(pivX, pivY)
        canvas.rotate(((0.24f + d.progress * 0.17f) * 180.0 / PI).toFloat())
        st.fill.color = 0xFF94A3B8.toInt()
        st.rect.set(-6f, -24f, 6f, -8f)
        canvas.drawRoundRect(st.rect, 3f, 3f, st.fill)
        st.stroke.color = 0xFFCBD5E1.toInt()
        st.stroke.strokeWidth = 4f
        st.path.reset()
        st.path.moveTo(0f, -6f)
        st.path.cubicTo(10f, 56f, -14f, 124f, -18f, 174f)
        canvas.drawPath(st.path, st.stroke)
        canvas.translate(-18f, 174f)
        canvas.rotate((0.26f * 180.0 / PI).toFloat())
        st.fill.color = 0xFF181524.toInt()
        st.rect.set(-6f, -2f, 6f, 20f)
        canvas.drawRoundRect(st.rect, 3f, 3f, st.fill)
        st.stroke.color = d.pal.primary
        st.stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(st.rect, 3f, 3f, st.stroke)
        st.fill.color = d.pal.accent
        canvas.drawCircle(0f, 17f, 2.8f + d.bass * 1.4f, st.fill)
        canvas.restore()

        st.fill.color = 0xFF13111C.toInt()
        st.rect.set(px + 18f, py + ph - 52f, px + 52f, py + ph - 28f)
        canvas.drawRoundRect(st.rect, 6f, 6f, st.fill)
        st.stroke.color = withAlphaF(d.pal.primary, 0.5f + d.bass * 0.5f)
        st.stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(st.rect, 6f, 6f, st.stroke)
        st.fill.color = d.pal.primary
        canvas.drawCircle(px + 35f, py + ph - 40f, 3.5f, st.fill)

        val bayX = px + 66f
        val bayY = py + ph - 52f
        val bayW = pw - 86f
        val bayH = 26f
        st.fill.color = withAlphaF(0xFF06050A.toInt(), 0.86f)
        st.rect.set(bayX, bayY, bayX + bayW, bayY + bayH)
        canvas.drawRoundRect(st.rect, 6f, 6f, st.fill)
        val barStep = (bayW - 12f) / 28f
        for (i in 0 until 28) {
            val bh = max(3f, d.bins[i] * (bayH - 8f))
            st.fill.color = when {
                i < 10 -> d.pal.primary
                i < 20 -> d.pal.accent
                else -> d.pal.secondary
            }
            val bx = bayX + 6f + i * barStep
            canvas.drawRect(bx, bayY + bayH - 4f - bh, bx + max(2f, barStep - 2f), bayY + bayH - 4f, st.fill)
        }

        st.text.textAlign = Paint.Align.LEFT
        st.text.color = withAlphaF(d.pal.accent, 0.9f)
        setFont(st.text, 10f, bold = true, mono = true)
        canvas.drawText("33 RPM  /  $SUBTITLE", 30f, 480f, st.text)
        st.text.color = withAlphaF(Color.WHITE, 0.96f)
        setFont(st.text, 24f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, w - 60f), 30f, 510f, st.text)
        drawProgressBar(canvas, st, 30f, 536f, w - 60f, 5f, d.progress, d.pal)
        st.text.color = withAlphaF(Color.WHITE, 0.52f)
        setFont(st.text, 11f, bold = true, mono = true)
        canvas.drawText(formatTime(d.pos), 30f, 558f, st.text)
        st.text.textAlign = Paint.Align.RIGHT
        canvas.drawText(formatTime(d.dur), w - 30f, 558f, st.text)
    }

    private fun drawCassette(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val cw = 304f
        val ch = 194f
        val cx = (w - cw) * 0.5f
        val cy = 128f
        st.fill.shader = null
        st.fill.color = withAlphaF(Color.BLACK, 0.5f)
        st.rect.set(cx - 2f, cy + 8f, cx + cw + 2f, cy + ch + 14f)
        canvas.drawRoundRect(st.rect, 16f, 16f, st.fill)
        st.fill.shader = LinearGradient(cx, cy, cx, cy + ch, intArrayOf(0xFF242031.toInt(), 0xFF12101A.toInt()), null, Shader.TileMode.CLAMP)
        st.rect.set(cx, cy, cx + cw, cy + ch)
        canvas.drawRoundRect(st.rect, 14f, 14f, st.fill)
        st.fill.shader = null
        st.stroke.color = withAlphaF(Color.WHITE, 0.16f)
        st.stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(st.rect, 14f, 14f, st.stroke)

        st.fill.color = withAlphaF(Color.WHITE, 0.22f)
        for ((sx, sy) in listOf(cx + 12f to cy + 12f, cx + cw - 12f to cy + 12f, cx + 12f to cy + ch - 12f, cx + cw - 12f to cy + ch - 12f)) {
            canvas.drawCircle(sx, sy, 3.2f, st.fill)
        }

        val lx = cx + 18f
        val ly = cy + 16f
        val lw = cw - 36f
        val lh = 124f
        st.fill.color = 0xFFF4F0E8.toInt()
        st.rect.set(lx, ly, lx + lw, ly + lh)
        canvas.drawRoundRect(st.rect, 8f, 8f, st.fill)

        canvas.save()
        st.rect.set(lx, ly, lx + lw, ly + 38f)
        st.path.reset()
        st.path.addRoundRect(st.rect, 8f, 8f, Path.Direction.CW)
        canvas.clipPath(st.path)
        if (d.art != null) {
            drawCover(canvas, st, d.art, lx, ly - 55f, lw, lw)
            st.fill.color = withAlphaF(0xFF0A0812.toInt(), 0.4f)
            canvas.drawRect(lx, ly, lx + lw, ly + 38f, st.fill)
        } else {
            st.fill.shader = LinearGradient(lx, ly, lx + lw, ly, intArrayOf(d.pal.primary, d.pal.secondary), null, Shader.TileMode.CLAMP)
            canvas.drawRect(lx, ly, lx + lw, ly + 38f, st.fill)
            st.fill.shader = null
        }
        canvas.restore()

        st.text.color = Color.WHITE
        st.text.textAlign = Paint.Align.LEFT
        setFont(st.text, 13f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title.uppercase(), lw - 62f), lx + 12f, ly + 23f, st.text)
        st.text.textAlign = Paint.Align.RIGHT
        setFont(st.text, 10f, bold = true, mono = true)
        st.text.color = d.pal.accent
        canvas.drawText("A-90", lx + lw - 12f, ly + 23f, st.text)

        val wx = lx + 28f
        val wy = ly + 50f
        val ww = lw - 56f
        val wh = 54f
        st.fill.color = 0xFF0D0B14.toInt()
        st.rect.set(wx, wy, wx + ww, wy + wh)
        canvas.drawRoundRect(st.rect, 27f, 27f, st.fill)
        st.stroke.color = withAlphaF(d.pal.primary, 0.35f + d.bass * 0.45f)
        st.stroke.strokeWidth = 1.6f
        canvas.drawRoundRect(st.rect, 27f, 27f, st.stroke)

        val leftR = 30f - d.progress * 8f
        val rightR = 20f + d.progress * 9f
        val spY = wy + wh * 0.5f
        val leftX = wx + 40f
        val rightX = wx + ww - 40f
        canvas.save()
        st.path.reset()
        st.path.addRoundRect(st.rect, 27f, 27f, Path.Direction.CW)
        canvas.clipPath(st.path)
        st.fill.color = 0xFF261D2E.toInt()
        canvas.drawCircle(leftX, spY, leftR, st.fill)
        canvas.drawCircle(rightX, spY, rightR, st.fill)
        for ((hx, spd) in listOf(leftX to 1.35f, rightX to 1.08f)) {
            canvas.save()
            canvas.translate(hx, spY)
            canvas.rotate((-d.t * spd * 180.0 / PI).toFloat())
            st.fill.color = 0xFFF8FAFC.toInt()
            canvas.drawCircle(0f, 0f, 14f, st.fill)
            st.fill.color = 0xFF110F1A.toInt()
            canvas.drawCircle(0f, 0f, 9.5f, st.fill)
            st.fill.color = 0xFFF8FAFC.toInt()
            for (k in 0 until 6) {
                canvas.save()
                canvas.rotate(k * 60f)
                canvas.drawRect(-1.5f, -10.5f, 1.5f, -6f, st.fill)
                canvas.restore()
            }
            canvas.restore()
        }
        canvas.restore()

        st.fill.color = 0xFF191625.toInt()
        st.path.reset()
        st.path.moveTo(cx + 46f, cy + ch)
        st.path.lineTo(cx + 62f, cy + ch - 34f)
        st.path.lineTo(cx + cw - 62f, cy + ch - 34f)
        st.path.lineTo(cx + cw - 46f, cy + ch)
        st.path.close()
        canvas.drawPath(st.path, st.fill)
        st.stroke.color = withAlphaF(Color.WHITE, 0.12f)
        st.stroke.strokeWidth = 1f
        canvas.drawPath(st.path, st.stroke)

        val eqX = 32f
        val eqY = 368f
        val eqW = w - 64f
        val eqH = 88f
        st.fill.color = withAlphaF(0xFF0A0911.toInt(), 0.72f)
        st.rect.set(eqX, eqY, eqX + eqW, eqY + eqH)
        canvas.drawRoundRect(st.rect, 12f, 12f, st.fill)
        st.stroke.color = withAlphaF(Color.WHITE, 0.1f)
        canvas.drawRoundRect(st.rect, 12f, 12f, st.stroke)

        val step = (eqW - 24f) / 28f
        for (i in 0 until 28) {
            val bh = max(5f, d.bins[i] * (eqH - 24f))
            val gx = eqX + 12f + i * step
            val gy = eqY + eqH - 12f - bh
            st.fill.shader = LinearGradient(gx, gy, gx, eqY + eqH - 12f, intArrayOf(d.pal.accent, d.pal.primary, d.pal.secondary), null, Shader.TileMode.CLAMP)
            st.rect.set(gx, gy, gx + max(3f, step - 3f), eqY + eqH - 12f)
            canvas.drawRoundRect(st.rect, 2f, 2f, st.fill)
        }
        st.fill.shader = null

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = withAlphaF(Color.WHITE, 0.96f)
        setFont(st.text, 22f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, w - 56f), w * 0.5f, 502f, st.text)
        st.text.color = withAlphaF(d.pal.accent, 0.88f)
        setFont(st.text, 10.5f, bold = true, mono = true)
        canvas.drawText(SUBTITLE, w * 0.5f, 524f, st.text)
        drawProgressBar(canvas, st, 48f, 548f, w - 96f, 5f, d.progress, d.pal)
    }

    private fun drawJewel(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val cdCx = w * 0.58f
        val cdCy = 296f
        val cdR = 104f * (1f + d.bass * 0.025f)

        st.fill.shader = null
        st.fill.color = withAlphaF(Color.BLACK, 0.45f)
        canvas.drawCircle(cdCx, cdCy + 8f, cdR + 2f, st.fill)
        st.fill.shader = RadialGradient(
            cdCx, cdCy, cdR,
            intArrayOf(0xFFCBD5E1.toInt(), 0xFF94A3B8.toInt(), 0xFFE2E8F0.toInt(), 0xFF64748B.toInt()),
            floatArrayOf(0f, 0.32f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cdCx, cdCy, cdR, st.fill)
        st.fill.shader = null

        canvas.save()
        canvas.translate(cdCx, cdCy)
        canvas.rotate((d.t * 1.15f * 180.0 / PI).toFloat())
        val hiEnergy = (d.bins[18] + d.bins[22] + d.bins[25]) / 3f
        val wr = cdR - 2f
        st.rect.set(-wr, -wr, wr, wr)
        val wedges = listOf(
            Triple(0f, 25.8f, withAlphaF(d.pal.primary, 0.34f + hiEnergy * 0.35f)),
            Triple(25.8f, 22.9f, withAlphaF(d.pal.accent, 0.3f + hiEnergy * 0.3f)),
            Triple(180f, 25.8f, withAlphaF(d.pal.secondary, 0.36f + hiEnergy * 0.35f)),
            Triple(205.8f, 25.8f, withAlphaF(d.pal.accent, 0.28f + hiEnergy * 0.28f)),
        )
        for ((start, sweep, col) in wedges) {
            st.fill.color = col
            canvas.drawArc(st.rect, start, sweep, true, st.fill)
        }
        st.fill.color = withAlphaF(Color.WHITE, 0.32f)
        canvas.drawCircle(0f, 0f, cdR * 0.32f, st.fill)
        st.fill.color = 0xFF0C0B14.toInt()
        canvas.drawCircle(0f, 0f, cdR * 0.14f, st.fill)
        canvas.restore()

        val jx = 40f
        val jy = 94f
        val jw = 224f
        val jh = 204f
        drawShadowCard(canvas, st, jx, jy, jw, jh, 8f, withAlphaF(0xFF1A1826.toInt(), 0.92f))
        st.fill.color = withAlphaF(Color.WHITE, 0.08f)
        st.rect.set(jx, jy, jx + 24f, jy + jh)
        canvas.drawRoundRect(st.rect, 6f, 6f, st.fill)
        st.fill.color = withAlphaF(Color.WHITE, 0.14f)
        var sy = jy + 8f
        while (sy < jy + jh - 6f) {
            canvas.drawRect(jx + 4f, sy, jx + 20f, sy + 1.5f, st.fill)
            sy += 6f
        }
        drawCoverTile(canvas, st, jx + 28f, jy + 8f, jw - 36f, 4f, d.pal, d.art)
        st.stroke.color = withAlphaF(Color.WHITE, 0.34f)
        st.stroke.strokeWidth = 1.6f
        st.rect.set(jx, jy, jx + jw, jy + jh)
        canvas.drawRoundRect(st.rect, 8f, 8f, st.stroke)

        val rx = 40f
        val ry = 434f
        val rw = w - 80f
        val step = rw / 28f
        for (i in 0 until 28) {
            val amp = 4f + d.bins[i] * 26f
            st.fill.color = if (i % 2 == 0) d.pal.primary else d.pal.accent
            st.rect.set(rx + i * step, ry - amp * 0.5f, rx + i * step + max(2.5f, step - 3.5f), ry + amp * 0.5f)
            canvas.drawRoundRect(st.rect, 2f, 2f, st.fill)
        }

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = withAlphaF(Color.WHITE, 0.96f)
        setFont(st.text, 22f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, w - 56f), w * 0.5f, 504f, st.text)
        st.text.color = withAlphaF(d.pal.accent, 0.88f)
        setFont(st.text, 10.5f, bold = true, mono = true)
        canvas.drawText("DIGITAL AUDIO  /  $SUBTITLE", w * 0.5f, 526f, st.text)
        drawProgressBar(canvas, st, 52f, 550f, w - 104f, 4f, d.progress, d.pal)
    }

    private fun drawPolaroid(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        st.fill.shader = RadialGradient(
            w * 0.5f, 260f, 175f + d.bass * 24f,
            intArrayOf(withAlphaF(d.pal.primary, 0.28f + d.bass * 0.2f), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 60f, w, 460f, st.fill)
        st.fill.shader = null

        drawVinylDisc(canvas, st, w * 0.72f, 162f, 68f, d.t * 1.05f, d.pal, d.art, labelRatio = 0.38f, grooves = 8)

        canvas.save()
        canvas.translate(w * 0.46f, 268f)
        canvas.rotate((-0.11 * 180.0 / PI).toFloat())
        drawShadowCard(canvas, st, -116f, -142f, 232f, 286f, 6f, 0xFFDDD6CA.toInt())
        st.fill.color = 0xFF1B1826.toInt()
        canvas.drawRect(-102f, -128f, 102f, 76f, st.fill)
        canvas.restore()

        canvas.save()
        canvas.translate(w * 0.5f, 278f)
        canvas.rotate((0.035 * 180.0 / PI).toFloat())
        drawShadowCard(canvas, st, -122f, -150f, 244f, 304f, 6f, 0xFFF6F2EA.toInt())
        drawCoverTile(canvas, st, -108f, -136f, 216f, 2f, d.pal, d.art)

        st.stroke.color = d.pal.secondary
        st.stroke.strokeWidth = 2.2f
        st.path.reset()
        for (i in 0 until 28) {
            val x = -96f + (i / 27f) * 192f
            val dir = if (i % 2 == 0) -1f else 1f
            val y = 104f + dir * (2f + d.bins[i] * 14f)
            if (i == 0) st.path.moveTo(x, y) else st.path.lineTo(x, y)
        }
        canvas.drawPath(st.path, st.stroke)

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = 0xFF181520.toInt()
        setFont(st.text, 18f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, 206f), 0f, 136f, st.text)
        canvas.restore()

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = withAlphaF(d.pal.accent, 0.9f)
        setFont(st.text, 10.5f, bold = true, mono = true)
        canvas.drawText(SUBTITLE, w * 0.5f, 514f, st.text)
        drawProgressBar(canvas, st, 64f, 538f, w - 128f, 5f, d.progress, d.pal)
    }

    private fun drawFloating(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val cx = w * 0.5f
        val cy = 256f
        val discR = 112f * (1f + d.bass * 0.028f)

        st.fill.shader = RadialGradient(
            cx, cy, discR + 58f + d.bass * 22f,
            intArrayOf(withAlphaF(d.pal.primary, 0.32f + d.bass * 0.25f), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, discR + 68f, st.fill)
        st.fill.shader = null

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate((-d.t * 0.14f * 180.0 / PI).toFloat())
        val pts = 56
        st.path.reset()
        for (i in 0..pts) {
            val idx = i % pts
            val ang = (idx.toDouble() / pts) * PI * 2.0
            val bi = if (idx < 28) idx else 55 - idx
            val rr = discR + 18f + d.bins[bi] * 28f
            val px = cos(ang).toFloat() * rr
            val py = sin(ang).toFloat() * rr
            if (i == 0) st.path.moveTo(px, py) else st.path.lineTo(px, py)
        }
        st.path.close()
        st.stroke.color = withAlphaF(d.pal.accent, 0.85f)
        st.stroke.strokeWidth = 2.2f
        canvas.drawPath(st.path, st.stroke)
        canvas.restore()

        drawVinylDisc(canvas, st, cx, cy, discR, d.t * 0.78f, d.pal, d.art, labelRatio = 0.46f, useArtLabel = true, grooves = 16)

        val ringR = discR + 9f
        st.stroke.color = withAlphaF(Color.WHITE, 0.14f)
        st.stroke.strokeWidth = 2.5f
        canvas.drawCircle(cx, cy, ringR, st.stroke)

        st.stroke.color = d.pal.primary
        st.stroke.strokeWidth = 2.8f
        st.rect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
        canvas.drawArc(st.rect, -90f, d.progress * 360f, false, st.stroke)

        val endA = -PI / 2.0 + d.progress * PI * 2.0
        val dotX = cx + cos(endA).toFloat() * ringR
        val dotY = cy + sin(endA).toFloat() * ringR
        st.fill.color = withAlphaF(d.pal.accent, 0.35f)
        canvas.drawCircle(dotX, dotY, 8f, st.fill)
        st.fill.color = d.pal.accent
        canvas.drawCircle(dotX, dotY, 4.2f, st.fill)

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = withAlphaF(Color.WHITE, 0.96f)
        setFont(st.text, 26f, bold = false, thin = true)
        canvas.drawText(fitTitle(st.text, d.title, w - 52f), w * 0.5f, 478f, st.text)
        st.text.color = withAlphaF(d.pal.accent, 0.78f)
        setFont(st.text, 10f, bold = true, mono = true)
        canvas.drawText("$SUBTITLE  /  ${formatTime(d.pos)}", w * 0.5f, 506f, st.text)
    }

    private fun drawJukebox(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val cx = w * 0.5f
        val archCy = 232f
        val archR = 148f

        fun drawArch(r: Float, bottom: Float, color: Int, width: Float) {
            st.path.reset()
            st.rect.set(cx - r, archCy - r, cx + r, archCy + r)
            st.path.arcTo(st.rect, 180f, 180f, true)
            st.path.lineTo(cx + r, bottom)
            st.path.lineTo(cx - r, bottom)
            st.path.close()
            st.stroke.color = color
            st.stroke.strokeWidth = width
            canvas.drawPath(st.path, st.stroke)
        }

        drawArch(archR, 492f, withAlphaF(d.pal.primary, 0.25f), 11f)
        drawArch(archR, 492f, d.pal.primary, 5f)
        drawArch(archR - 10f, 482f, withAlphaF(d.pal.accent, 0.7f), 1.8f)

        for (i in 0 until 28) {
            val ang = PI + (i / 27.0) * PI
            val tiers = max(1, (d.bins[i] * 6f).roundToInt())
            for (k in 0 until 6) {
                val rr = 96f + k * 7f
                st.fill.color = when {
                    k < tiers -> if (k >= 4) d.pal.accent else if (k >= 2) d.pal.primary else d.pal.secondary
                    else -> withAlphaF(Color.WHITE, 0.08f)
                }
                canvas.drawCircle(cx + cos(ang).toFloat() * rr, archCy + sin(ang).toFloat() * rr, 2.3f, st.fill)
            }
        }

        drawVinylDisc(canvas, st, cx, archCy + 14f, 82f, d.t * 1.1f, d.pal, d.art, labelRatio = 0.4f, useArtLabel = true, grooves = 10)

        st.fill.color = withAlphaF(0xFF0D0A16.toInt(), 0.9f)
        st.rect.set(cx - 122f, 360f, cx + 122f, 456f)
        canvas.drawRoundRect(st.rect, 12f, 12f, st.fill)
        st.stroke.color = withAlphaF(d.pal.accent, 0.55f)
        st.stroke.strokeWidth = 1.5f
        canvas.drawRoundRect(st.rect, 12f, 12f, st.stroke)

        st.fill.color = 0xFFCBD5E1.toInt()
        for ((rx, ry) in listOf(cx - 112f to 370f, cx + 112f to 370f, cx - 112f to 446f, cx + 112f to 446f)) {
            canvas.drawCircle(rx, ry, 2.5f, st.fill)
        }

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = d.pal.accent
        setFont(st.text, 10f, bold = true, mono = true)
        canvas.drawText("NOW SPINNING  /  $SUBTITLE", cx, 386f, st.text)
        st.text.color = Color.WHITE
        setFont(st.text, 22f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title.uppercase(), 218f), cx, 416f, st.text)
        drawProgressBar(canvas, st, cx - 96f, 434f, 192f, 5f, d.progress, d.pal)

        st.text.color = withAlphaF(Color.WHITE, 0.48f)
        setFont(st.text, 10f, bold = true, mono = true)
        canvas.drawText("STEREO HI-FI  01", cx, 524f, st.text)
    }

    private fun drawMagazine(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float, h: Float) {
        val mx = 22f
        val my = 24f
        val mw = w - 44f
        val mh = h - 48f
        st.stroke.color = withAlphaF(Color.WHITE, 0.24f)
        st.stroke.strokeWidth = 1.2f
        canvas.drawRect(mx, my, mx + mw, my + mh, st.stroke)

        st.text.color = withAlphaF(d.pal.accent, 0.92f)
        setFont(st.text, 10f, bold = true, mono = true)
        st.text.textAlign = Paint.Align.LEFT
        canvas.drawText("SIDE A  /  VOL. 01", mx + 12f, my + 22f, st.text)
        st.text.textAlign = Paint.Align.RIGHT
        canvas.drawText(SUBTITLE, mx + mw - 12f, my + 22f, st.text)

        st.stroke.color = withAlphaF(Color.WHITE, 0.2f)
        canvas.drawLine(mx, my + 34f, mx + mw, my + 34f, st.stroke)

        canvas.save()
        canvas.clipRect(mx, my + 34f, mx + mw, my + 300f)
        drawVinylDisc(canvas, st, mx + mw - 14f, my + 166f, 98f * (1f + d.bass * 0.02f), d.t * 0.9f, d.pal, d.art, labelRatio = 0.34f)
        canvas.restore()

        drawCoverTile(canvas, st, mx + 14f, my + 48f, 210f, 0f, d.pal, d.art)
        st.stroke.color = withAlphaF(Color.WHITE, 0.32f)
        st.stroke.strokeWidth = 1.2f
        canvas.drawRect(mx + 14f, my + 48f, mx + 224f, my + 258f, st.stroke)

        val splitY = my + 274f
        st.stroke.color = withAlphaF(Color.WHITE, 0.2f)
        canvas.drawLine(mx, splitY, mx + mw, splitY, st.stroke)

        val words = d.title.trim().ifEmpty { "SINGCOMFY COVER" }.uppercase().split(Regex("\\s+"))
        val line1 = words.firstOrNull() ?: "SINGCOMFY"
        val line2 = if (words.size > 1) words.drop(1).joinToString(" ") else "COVER"
        st.text.textAlign = Paint.Align.LEFT
        setFont(st.text, 40f, bold = true)
        st.text.color = Color.WHITE
        canvas.drawText(fitTitle(st.text, line1, mw - 36f), mx + 14f, splitY + 48f, st.text)
        st.text.color = d.pal.primary
        canvas.drawText(fitTitle(st.text, line2, mw - 56f), mx + 14f, splitY + 92f, st.text)

        st.fill.shader = null
        st.fill.color = d.pal.accent
        canvas.drawCircle(mx + mw - 24f, splitY + 82f, 6f + d.bass * 4f, st.fill)

        val eqTop = splitY + 124f
        val eqH = 110f
        st.stroke.color = withAlphaF(Color.WHITE, 0.2f)
        canvas.drawLine(mx, eqTop, mx + mw, eqTop, st.stroke)

        val barW = (mw - 28f) / 28f
        for (i in 0 until 28) {
            val bh = max(4f, d.bins[i] * (eqH - 28f))
            st.fill.color = when {
                i % 4 == 0 -> d.pal.accent
                i % 2 == 0 -> d.pal.primary
                else -> withAlphaF(Color.WHITE, 0.72f)
            }
            val bx = mx + 14f + i * barW
            canvas.drawRect(bx, eqTop + eqH - 14f - bh, bx + max(2f, barW - 2.5f), eqTop + eqH - 14f, st.fill)
        }

        drawProgressBar(canvas, st, mx + 14f, my + mh - 28f, mw - 28f, 4f, d.progress, d.pal)
    }

    private fun drawGlass(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float, h: Float) {
        st.fill.shader = RadialGradient(
            w * 0.5f, h * 0.45f, 190f + d.bass * 30f,
            intArrayOf(withAlphaF(d.pal.primary, 0.34f + d.bass * 0.22f), withAlphaF(d.pal.secondary, 0.18f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, st.fill)
        st.fill.shader = null

        val gx = 28f
        val gy = 74f
        val gw = w - 56f
        val gh = 492f
        drawShadowCard(canvas, st, gx, gy, gw, gh, 26f, withAlphaF(0xFF14121E.toInt(), 0.68f))
        st.stroke.color = withAlphaF(Color.WHITE, 0.22f)
        st.stroke.strokeWidth = 1.3f
        st.rect.set(gx, gy, gx + gw, gy + gh)
        canvas.drawRoundRect(st.rect, 26f, 26f, st.stroke)

        drawVinylDisc(canvas, st, gx + gw - 74f, gy + 124f, 72f, d.t * 0.95f, d.pal, d.art, labelRatio = 0.34f, grooves = 8)

        val artSize = 186f
        val artX = gx + 24f
        val artY = gy + 30f
        drawCoverTile(canvas, st, artX, artY, artSize, 18f, d.pal, d.art)
        st.stroke.color = withAlphaF(Color.WHITE, 0.24f)
        st.stroke.strokeWidth = 1.2f
        st.rect.set(artX, artY, artX + artSize, artY + artSize)
        canvas.drawRoundRect(st.rect, 18f, 18f, st.stroke)

        st.text.textAlign = Paint.Align.LEFT
        st.text.color = Color.WHITE
        setFont(st.text, 21f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, gw - 48f), gx + 24f, gy + 252f, st.text)
        st.text.color = withAlphaF(d.pal.accent, 0.88f)
        setFont(st.text, 11f, bold = false, mono = true)
        canvas.drawText(SUBTITLE, gx + 24f, gy + 272f, st.text)

        val eqX = gx + 24f
        val eqY = gy + 294f
        val eqW = gw - 48f
        val eqH = 54f
        st.fill.color = withAlphaF(Color.WHITE, 0.05f)
        st.rect.set(eqX, eqY, eqX + eqW, eqY + eqH)
        canvas.drawRoundRect(st.rect, 12f, 12f, st.fill)
        val step = (eqW - 18f) / 28f
        for (i in 0 until 28) {
            val bh = max(4f, d.bins[i] * (eqH - 16f))
            st.fill.color = if (i % 2 == 0) d.pal.primary else d.pal.accent
            val bx = eqX + 9f + i * step
            val by = eqY + (eqH - bh) * 0.5f
            st.rect.set(bx, by, bx + max(2.5f, step - 3f), by + bh)
            canvas.drawRoundRect(st.rect, 99f, 99f, st.fill)
        }

        val scX = gx + 24f
        val scY = gy + 378f
        val scW = gw - 48f
        drawProgressBar(canvas, st, scX, scY, scW, 5f, d.progress, d.pal)
        st.fill.color = Color.WHITE
        canvas.drawCircle(scX + scW * d.progress, scY + 2.5f, 5.5f, st.fill)

        st.text.color = withAlphaF(Color.WHITE, 0.6f)
        setFont(st.text, 10.5f, bold = true, mono = true)
        canvas.drawText(formatTime(d.pos), scX, scY + 22f, st.text)
        st.text.textAlign = Paint.Align.RIGHT
        canvas.drawText(formatTime(d.dur), scX + scW, scY + 22f, st.text)

        val trY = gy + 440f
        val midX = gx + gw * 0.5f
        st.fill.color = withAlphaF(d.pal.primary, 0.25f)
        canvas.drawCircle(midX, trY, 27f + d.bass * 3f, st.fill)
        st.fill.color = d.pal.primary
        canvas.drawCircle(midX, trY, 22f, st.fill)

        st.fill.color = 0xFF0B0A12.toInt()
        st.rect.set(midX - 6f, trY - 8f, midX - 1.8f, trY + 8f)
        canvas.drawRoundRect(st.rect, 2f, 2f, st.fill)
        st.rect.set(midX + 2f, trY - 8f, midX + 6.2f, trY + 8f)
        canvas.drawRoundRect(st.rect, 2f, 2f, st.fill)

        st.fill.color = withAlphaF(Color.WHITE, 0.78f)
        st.path.reset()
        st.path.moveTo(midX - 58f, trY)
        st.path.lineTo(midX - 46f, trY - 8f)
        st.path.lineTo(midX - 46f, trY + 8f)
        st.path.close()
        canvas.drawPath(st.path, st.fill)
        canvas.drawRect(midX - 61f, trY - 8f, midX - 58.4f, trY + 8f, st.fill)

        st.path.reset()
        st.path.moveTo(midX + 58f, trY)
        st.path.lineTo(midX + 46f, trY - 8f)
        st.path.lineTo(midX + 46f, trY + 8f)
        st.path.close()
        canvas.drawPath(st.path, st.fill)
        canvas.drawRect(midX + 58.4f, trY - 8f, midX + 61f, trY + 8f, st.fill)
    }

    private fun drawReel(canvas: Canvas, st: ThreadState, d: DrawCtx, w: Float) {
        val dx = 22f
        val dy = 48f
        val dw = w - 44f
        val dh = 524f
        st.fill.shader = null
        st.fill.color = withAlphaF(Color.BLACK, 0.5f)
        st.rect.set(dx - 2f, dy + 8f, dx + dw + 2f, dy + dh + 14f)
        canvas.drawRoundRect(st.rect, 20f, 20f, st.fill)
        st.fill.shader = LinearGradient(
            dx, dy, dx, dy + dh,
            intArrayOf(0xFF22202D.toInt(), 0xFF15131D.toInt(), 0xFF100E17.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        st.rect.set(dx, dy, dx + dw, dy + dh)
        canvas.drawRoundRect(st.rect, 18f, 18f, st.fill)
        st.fill.shader = null
        st.stroke.color = withAlphaF(Color.WHITE, 0.16f)
        st.stroke.strokeWidth = 1.4f
        canvas.drawRoundRect(st.rect, 18f, 18f, st.stroke)

        val reelY = dy + 104f
        val leftRx = w * 0.305f
        val rightRx = w * 0.695f
        val reelR = 66f

        st.stroke.color = 0xFF332B3D.toInt()
        st.stroke.strokeWidth = 3f
        st.path.reset()
        st.path.moveTo(leftRx - 44f, reelY + 34f)
        st.path.lineTo(dx + 34f, dy + 224f)
        st.path.lineTo(w * 0.5f, dy + 242f)
        st.path.lineTo(dx + dw - 34f, dy + 224f)
        st.path.lineTo(rightRx + 44f, reelY + 34f)
        canvas.drawPath(st.path, st.stroke)

        for ((rx, spd) in listOf(leftRx to 1.12f, rightRx to 0.96f)) {
            canvas.save()
            canvas.translate(rx, reelY)
            st.fill.color = 0xFF18131F.toInt()
            canvas.drawCircle(0f, 0f, reelR - 6f, st.fill)
            canvas.rotate((d.t * spd * 180.0 / PI).toFloat())
            st.fill.color = 0xFFCBD5E1.toInt()
            canvas.drawCircle(0f, 0f, reelR, st.fill)
            st.fill.color = 0xFF181421.toInt()
            val outerR = reelR * 0.84f
            val innerR = reelR * 0.34f
            for (k in 0 until 3) {
                val baseDeg = k * 120f
                val a1 = baseDeg + 16f
                val sweep = 88f
                st.path.reset()
                st.rect.set(-outerR, -outerR, outerR, outerR)
                st.path.arcTo(st.rect, a1, sweep, true)
                st.rect.set(-innerR, -innerR, innerR, innerR)
                st.path.arcTo(st.rect, a1 + sweep, -sweep, false)
                st.path.close()
                canvas.drawPath(st.path, st.fill)
            }
            st.fill.color = 0xFF1E1B29.toInt()
            canvas.drawCircle(0f, 0f, 17f, st.fill)
            st.stroke.color = d.pal.primary
            st.stroke.strokeWidth = 2.4f
            canvas.drawCircle(0f, 0f, 17f, st.stroke)
            st.fill.color = 0xFFF8FAFC.toInt()
            canvas.drawCircle(0f, 0f, 5f, st.fill)
            canvas.restore()
        }

        for ((tx, ty) in listOf(dx + 34f to dy + 224f, dx + dw - 34f to dy + 224f)) {
            st.fill.color = 0xFF94A3B8.toInt()
            canvas.drawCircle(tx, ty, 9f, st.fill)
            st.fill.color = 0xFF14121C.toInt()
            canvas.drawCircle(tx, ty, 3f, st.fill)
        }
        st.fill.color = 0xFF262336.toInt()
        st.rect.set(w * 0.5f - 48f, dy + 218f, w * 0.5f + 48f, dy + 254f)
        canvas.drawRoundRect(st.rect, 8f, 8f, st.fill)
        st.stroke.color = withAlphaF(Color.WHITE, 0.2f)
        st.stroke.strokeWidth = 1f
        canvas.drawRoundRect(st.rect, 8f, 8f, st.stroke)
        st.text.textAlign = Paint.Align.CENTER
        st.text.color = withAlphaF(Color.WHITE, 0.65f)
        setFont(st.text, 9f, bold = true, mono = true)
        canvas.drawText("MASTER HEAD", w * 0.5f, dy + 239f, st.text)

        val vuY = dy + 276f
        val vuW = (dw - 46f) * 0.5f
        val vuH = 74f
        val leftLvl = (d.bins[1] + d.bins[4] + d.bins[7]) / 3f
        val rightLvl = (d.bins[2] + d.bins[6] + d.bins[11]) / 3f
        for ((vx, lvl, chLbl) in listOf(Triple(dx + 18f, leftLvl, "VU L"), Triple(dx + 28f + vuW, rightLvl, "VU R"))) {
            st.fill.color = withAlphaF(d.pal.accent, 0.12f + d.bass * 0.14f)
            st.rect.set(vx, vuY, vx + vuW, vuY + vuH)
            canvas.drawRoundRect(st.rect, 8f, 8f, st.fill)
            st.stroke.color = withAlphaF(Color.WHITE, 0.22f)
            st.stroke.strokeWidth = 1.2f
            canvas.drawRoundRect(st.rect, 8f, 8f, st.stroke)

            val mCx = vx + vuW * 0.5f
            val mCy = vuY + vuH + 6f
            st.rect.set(mCx - 52f, mCy - 52f, mCx + 52f, mCy + 52f)
            st.stroke.color = withAlphaF(Color.WHITE, 0.45f)
            st.stroke.strokeWidth = 1.5f
            canvas.drawArc(st.rect, 223.2f, 93.6f, false, st.stroke)
            st.stroke.color = d.pal.primary
            canvas.drawArc(st.rect, 291.6f, 25.2f, false, st.stroke)

            val nAng = PI * (1.26 + min(1f, lvl * 1.25f) * 0.48)
            st.stroke.color = d.pal.accent
            st.stroke.strokeWidth = 2f
            canvas.drawLine(mCx, mCy - 6f, mCx + cos(nAng).toFloat() * 56f, mCy + sin(nAng).toFloat() * 56f, st.stroke)

            st.text.textAlign = Paint.Align.LEFT
            st.text.color = withAlphaF(Color.WHITE, 0.65f)
            setFont(st.text, 9f, bold = true, mono = true)
            canvas.drawText(chLbl, vx + 8f, vuY + 14f, st.text)
        }

        val anX = dx + 18f
        val anY = dy + 366f
        val anW = dw - 36f
        val anH = 44f
        st.fill.color = withAlphaF(0xFF07060B.toInt(), 0.88f)
        st.rect.set(anX, anY, anX + anW, anY + anH)
        canvas.drawRoundRect(st.rect, 8f, 8f, st.fill)
        val step = (anW - 14f) / 28f
        for (i in 0 until 28) {
            val bh = max(3f, d.bins[i] * (anH - 12f))
            st.fill.color = if (i > 20) d.pal.primary else d.pal.accent
            val bx = anX + 7f + i * step
            canvas.drawRect(bx, anY + anH - 6f - bh, bx + max(2f, step - 2.5f), anY + anH - 6f, st.fill)
        }

        st.text.textAlign = Paint.Align.CENTER
        st.text.color = Color.WHITE
        setFont(st.text, 21f, bold = true)
        canvas.drawText(fitTitle(st.text, d.title, dw - 48f), w * 0.5f, dy + 448f, st.text)
        st.text.color = withAlphaF(d.pal.accent, 0.88f)
        setFont(st.text, 10f, bold = true, mono = true)
        canvas.drawText("15 IPS MASTER  /  $SUBTITLE", w * 0.5f, dy + 468f, st.text)
        drawProgressBar(canvas, st, dx + 26f, dy + 490f, dw - 52f, 5f, d.progress, d.pal)
    }
}
