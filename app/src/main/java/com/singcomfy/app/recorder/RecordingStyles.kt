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
import kotlin.math.sin

/**
 * Shared Canvas rendering helpers for SingComfy recording styles on Android:
 * Floating Card Split, Corner PiP, Vinyl Card, aspect-aware Split (portrait & 16:9 landscape),
 * song pill, and 10 Vinyl Card styles.
 */
object RecordingStyles {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val rectF = RectF()
    private val clipPath = Path()
    private val blurScratch = Bitmap.createBitmap(48, 36, Bitmap.Config.ARGB_8888)
    private val blurCanvas = Canvas(blurScratch)

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun formatClock(sec: Float): String {
        val s = sec.toInt().coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun drawContainWithBackdrop(
        canvas: Canvas,
        bmp: Bitmap,
        dx: Float,
        dy: Float,
        dw: Float,
        dh: Float,
    ) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        canvas.save()
        canvas.clipRect(dx, dy, dx + dw, dy + dh)

        blurCanvas.drawBitmap(bmp, null, Rect(0, 0, blurScratch.width, blurScratch.height), bmpPaint)
        rectF.set(dx - 14f, dy - 14f, dx + dw + 14f, dy + dh + 14f)
        canvas.drawBitmap(blurScratch, null, rectF, bmpPaint)
        fillPaint.shader = null
        fillPaint.color = Color.argb(132, 8, 7, 13)
        canvas.drawRect(dx, dy, dx + dw, dy + dh, fillPaint)

        val scale = min(dw / bw, dh / bh)
        val rw = bw * scale
        val rh = bh * scale
        val rx = dx + (dw - rw) * 0.5f
        val ry = dy + (dh - rh) * 0.5f
        rectF.set(rx, ry, rx + rw, ry + rh)
        canvas.drawBitmap(bmp, null, rectF, bmpPaint)
        canvas.restore()
    }

    fun drawBaseBackground(canvas: Canvas, w: Float, h: Float) {
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0xFF130D1E.toInt(), 0xFF0C0A12.toInt(), 0xFF160D24.toInt()),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        fillPaint.shader = null
    }

    fun drawSongPill(canvas: Canvas, title: String, w: Float, h: Float, rightSide: Boolean) {
        val clean = title.trim()
        if (clean.isEmpty()) return
        val s = min(w, h) / 1080f
        textPaint.textSize = 22f * s
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.argb(240, 255, 255, 255)
        var text = if (clean.length > 30) "${clean.take(28)}…" else clean
        val maxTextW = w * 0.48f
        while (text.length > 6 && textPaint.measureText(text) > maxTextW) {
            text = "${text.dropLast(2)}…"
        }
        val tw = textPaint.measureText(text)
        val padX = 20f * s
        val pillH = 48f * s
        val pillW = tw + padX * 2f
        val y = 41f * s
        val x = if (rightSide) w - pillW - 34f * s else (w - pillW) * 0.5f
        rectF.set(x, y, x + pillW, y + pillH)
        fillPaint.shader = null
        fillPaint.color = Color.argb(148, 12, 10, 18)
        canvas.drawRoundRect(rectF, pillH * 0.5f, pillH * 0.5f, fillPaint)
        strokePaint.color = Color.argb(44, 255, 255, 255)
        strokePaint.strokeWidth = max(1f, 1.5f * s)
        canvas.drawRoundRect(rectF, pillH * 0.5f, pillH * 0.5f, strokePaint)
        val fm = textPaint.fontMetrics
        canvas.drawText(text, x + pillW * 0.5f, y + pillH * 0.5f - (fm.ascent + fm.descent) * 0.5f, textPaint)
    }

    fun drawSplit(
        canvas: Canvas,
        w: Float,
        h: Float,
        karaoke: Bitmap?,
        camera: Bitmap?,
        mirrorCamera: Boolean,
        palette: VisualizerPalette,
    ) {
        drawBaseBackground(canvas, w, h)
        val pal = RecorderVisualizers.colorsFor(palette)
        val landscape = w > h * 1.15f
        if (landscape) {
            val splitX = w * 0.56f
            if (karaoke != null && !karaoke.isRecycled) {
                drawContainWithBackdrop(canvas, karaoke, 0f, 0f, splitX, h)
            }
            if (camera != null && !camera.isRecycled) {
                VideoRecorderEngine.drawCover(canvas, camera, splitX, 0f, w - splitX, h, mirrorCamera, bmpPaint)
            }
            fillPaint.shader = LinearGradient(
                splitX, 0f, splitX, h,
                intArrayOf(withAlpha(pal.primary, 45), pal.primary, withAlpha(pal.secondary, 45)),
                null, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(splitX - 2f, 0f, splitX + 2f, h, fillPaint)
            fillPaint.shader = null
        } else {
            val splitY = h * 0.44f
            if (karaoke != null && !karaoke.isRecycled) {
                drawContainWithBackdrop(canvas, karaoke, 0f, 0f, w, splitY)
            }
            if (camera != null && !camera.isRecycled) {
                VideoRecorderEngine.drawCover(canvas, camera, 0f, splitY, w, h - splitY, mirrorCamera, bmpPaint)
            }
            fillPaint.shader = LinearGradient(
                0f, splitY, w, splitY,
                intArrayOf(withAlpha(pal.primary, 40), pal.primary, withAlpha(pal.secondary, 40)),
                null, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, splitY - 2f, w, splitY + 2f, fillPaint)
            fillPaint.shader = null
        }
    }

    /** Shared geometry helper for Floating Card so rendering, dragging, and export always agree. */
    fun getFloatingCardRect(
        w: Float,
        h: Float,
        showWatermark: Boolean,
        cardPos: NormalizedPoint? = null,
    ): RectF {
        val s = min(w, h) / 1080f
        val landscape = w > h * 1.15f
        val cardW = if (landscape) w * 0.44f else w * 0.88f
        val cardH = cardW * (9f / 16f)
        val pad = 20f * s
        val defaultX = if (landscape) w * 0.035f else (w - cardW) * 0.5f
        val defaultY = (if (showWatermark) 112f else 48f) * s
        if (cardPos == null) return RectF(defaultX, defaultY, defaultX + cardW, defaultY + cardH)
        val maxX = max(pad, w - cardW - pad)
        val maxY = max(pad, h - cardH - pad)
        val x = (cardPos.x * w - cardW * 0.5f).coerceIn(pad, maxX)
        val y = (cardPos.y * h - cardH * 0.5f).coerceIn(pad, maxY)
        return RectF(x, y, x + cardW, y + cardH)
    }

    /** Shared geometry helper for Corner PiP circle so rendering, dragging, and export always agree. */
    fun getCornerPipCircle(
        w: Float,
        h: Float,
        showWatermark: Boolean,
        corner: PipCorner,
        pipPos: NormalizedPoint? = null,
    ): Triple<Float, Float, Float> {
        val s = min(w, h) / 1080f
        val landscape = w > h * 1.15f
        val r = (if (landscape) h else w) * 0.165f
        val marginX = 48f * s
        val marginTop = (if (showWatermark) 128f else 56f) * s
        val marginBot = 138f * s
        val defaultCx = when (corner) {
            PipCorner.BOTTOM_LEFT, PipCorner.TOP_LEFT -> marginX + r
            PipCorner.BOTTOM_RIGHT, PipCorner.TOP_RIGHT -> w - marginX - r
        }
        val defaultCy = when (corner) {
            PipCorner.TOP_LEFT, PipCorner.TOP_RIGHT -> marginTop + r
            PipCorner.BOTTOM_LEFT, PipCorner.BOTTOM_RIGHT -> h - marginBot - r
        }
        if (pipPos == null) return Triple(defaultCx, defaultCy, r)
        val pad = 16f * s
        val cx = (pipPos.x * w).coerceIn(r + pad, max(r + pad, w - r - pad))
        val cy = (pipPos.y * h).coerceIn(r + pad, max(r + pad, h - r - pad))
        return Triple(cx, cy, r)
    }

    fun floatingCardBounds(w: Float, h: Float, normX: Float, normY: Float): RectF {
        val landscape = w > h * 1.15f
        val cardW = if (landscape) w * 0.44f else w * 0.86f
        val cardH = cardW * (9f / 16f)
        val marginX = w * 0.03f
        val marginY = h * 0.03f
        val cx = (normX * w).coerceIn(marginX + cardW * 0.5f, (w - marginX - cardW * 0.5f).coerceAtLeast(marginX + cardW * 0.5f))
        val cy = (normY * h).coerceIn(marginY + cardH * 0.5f, (h - marginY - cardH * 0.5f).coerceAtLeast(marginY + cardH * 0.5f))
        return RectF(cx - cardW * 0.5f, cy - cardH * 0.5f, cx + cardW * 0.5f, cy + cardH * 0.5f)
    }

    fun pipCircleParams(w: Float, h: Float, normX: Float, normY: Float): Triple<Float, Float, Float> {
        val landscape = w > h * 1.15f
        val pipR = (if (landscape) h else w) * 0.165f
        val margin = min(w, h) * 0.03f
        val cx = (normX * w).coerceIn(margin + pipR, (w - margin - pipR).coerceAtLeast(margin + pipR))
        val cy = (normY * h).coerceIn(margin + pipR, (h - margin - pipR).coerceAtLeast(margin + pipR))
        return Triple(cx, cy, pipR)
    }

    fun drawFloatingCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        camera: Bitmap?,
        mirrorCamera: Boolean,
        karaoke: Bitmap?,
        bins: FloatArray,
        songTitle: String,
        showTitle: Boolean,
        showWatermark: Boolean,
        palette: VisualizerPalette,
        cardPos: NormalizedPoint? = null,
        swapLayers: Boolean = false,
        cardXNorm: Float? = null,
        cardYNorm: Float? = null,
    ) {
        drawBaseBackground(canvas, w, h)
        val pal = RecorderVisualizers.colorsFor(palette)
        val s = min(w, h) / 1080f
        val bgBmp = if (swapLayers) karaoke else camera
        val fgBmp = if (swapLayers) camera else karaoke

        if (bgBmp != null && !bgBmp.isRecycled) {
            if (swapLayers) {
                drawContainWithBackdrop(canvas, bgBmp, 0f, 0f, w, h)
            } else {
                VideoRecorderEngine.drawCover(canvas, bgBmp, 0f, 0f, w, h, mirrorCamera, bmpPaint)
            }
        } else {
            fillPaint.shader = RadialGradient(
                w * 0.5f, h * 0.46f, max(w, h) * 0.56f,
                intArrayOf(withAlpha(pal.primary, 72), withAlpha(pal.secondary, 36), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.shader = null
        }

        // Bottom vignette for EQ ribbon legibility
        fillPaint.shader = LinearGradient(
            0f, h * 0.72f, 0f, h,
            intArrayOf(Color.TRANSPARENT, Color.argb(184, 8, 7, 13)),
            null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, h * 0.72f, w, h, fillPaint)
        fillPaint.shader = null

        val cardRect = if (cardXNorm != null && cardYNorm != null) {
            floatingCardBounds(w, h, cardXNorm, cardYNorm)
        } else {
            getFloatingCardRect(w, h, showWatermark, cardPos)
        }
        val cardX = cardRect.left
        val cardY = cardRect.top
        val cardW = cardRect.width()
        val cardH = cardRect.height()
        val radius = 28f * s

        // Soft drop shadow
        fillPaint.shader = null
        fillPaint.color = Color.argb(120, 0, 0, 0)
        rectF.set(cardX - 4f * s, cardY + 12f * s, cardX + cardW + 4f * s, cardY + cardH + 22f * s)
        canvas.drawRoundRect(rectF, radius * 1.1f, radius * 1.1f, fillPaint)

        rectF.set(cardX, cardY, cardX + cardW, cardY + cardH)
        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rectF, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (fgBmp != null && !fgBmp.isRecycled) {
            if (swapLayers) {
                VideoRecorderEngine.drawCover(canvas, fgBmp, cardX, cardY, cardW, cardH, mirrorCamera, bmpPaint)
            } else {
                drawContainWithBackdrop(canvas, fgBmp, cardX, cardY, cardW, cardH)
            }
        } else {
            fillPaint.color = Color.argb(24, 255, 255, 255)
            canvas.drawRect(rectF, fillPaint)
            textPaint.textSize = 26f * s
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.argb(165, 255, 255, 255)
            canvas.drawText(
                if (swapLayers) "Camera" else songTitle.ifBlank { "Karaoke Card" },
                cardX + cardW * 0.5f,
                cardY + cardH * 0.5f,
                textPaint,
            )
        }
        canvas.restore()

        strokePaint.color = withAlpha(pal.primary, 145)
        strokePaint.strokeWidth = max(2f, 3f * s)
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)

        val eqW = min(w * 0.72f, 680f * s)
        val eqH = 62f * s
        RecorderVisualizers.drawSlimEqRibbon(canvas, bins, (w - eqW) * 0.5f, h - eqH - 76f * s, eqW, eqH, palette)
        if (showTitle && songTitle.isNotBlank()) {
            textPaint.textSize = 28f * s
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.argb(235, 255, 255, 255)
            val display = if (songTitle.length > 36) "${songTitle.take(34)}…" else songTitle
            canvas.drawText(display, w * 0.5f, h - 38f * s, textPaint)
        }
    }

    fun drawCornerPip(
        canvas: Canvas,
        w: Float,
        h: Float,
        karaoke: Bitmap?,
        camera: Bitmap?,
        mirrorCamera: Boolean,
        corner: PipCorner,
        bins: FloatArray,
        bass: Float,
        timeSec: Float,
        songTitle: String,
        showWatermark: Boolean,
        palette: VisualizerPalette,
        pipPos: NormalizedPoint? = null,
        swapLayers: Boolean = false,
        pipXNorm: Float? = null,
        pipYNorm: Float? = null,
    ) {
        drawBaseBackground(canvas, w, h)
        val pal = RecorderVisualizers.colorsFor(palette)
        val s = min(w, h) / 1080f
        val bgBmp = if (swapLayers) camera else karaoke
        val fgBmp = if (swapLayers) karaoke else camera

        if (bgBmp != null && !bgBmp.isRecycled) {
            if (swapLayers) {
                VideoRecorderEngine.drawCover(canvas, bgBmp, 0f, 0f, w, h, mirrorCamera, bmpPaint)
            } else {
                drawContainWithBackdrop(canvas, bgBmp, 0f, 0f, w, h)
            }
        } else {
            fillPaint.shader = RadialGradient(
                w * 0.5f, h * 0.46f, max(w, h) * 0.56f,
                intArrayOf(withAlpha(pal.primary, 68), withAlpha(pal.secondary, 34), Color.TRANSPARENT),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, fillPaint)
            fillPaint.shader = null
        }

        val (cx, cy, pipR) = if (pipXNorm != null && pipYNorm != null) {
            pipCircleParams(w, h, pipXNorm, pipYNorm)
        } else {
            getCornerPipCircle(w, h, showWatermark, corner, pipPos)
        }

        // Glow ring
        strokePaint.color = withAlpha(pal.primary, (110 + bass * 90).toInt())
        strokePaint.strokeWidth = max(8f, (16f + bass * 10f) * s)
        canvas.drawCircle(cx, cy, pipR + 5f * s, strokePaint)
        strokePaint.color = pal.primary
        strokePaint.strokeWidth = max(4f, (6f + bass * 4f) * s)
        canvas.drawCircle(cx, cy, pipR + 4f * s, strokePaint)

        // Circular bubble
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, pipR, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (fgBmp != null && !fgBmp.isRecycled) {
            VideoRecorderEngine.drawCover(
                canvas, fgBmp, cx - pipR, cy - pipR, pipR * 2f, pipR * 2f,
                if (swapLayers) false else mirrorCamera, bmpPaint,
            )
        } else {
            fillPaint.shader = null
            fillPaint.color = 0xFF14111D.toInt()
            canvas.drawCircle(cx, cy, pipR, fillPaint)
            textPaint.textSize = 22f * s
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.argb(140, 255, 255, 255)
            canvas.drawText(if (swapLayers) "SCREEN" else "CAM", cx, cy + 8f * s, textPaint)
        }
        canvas.restore()

        if (songTitle.isNotBlank()) {
            drawSongPill(canvas, songTitle, w, h, showWatermark)
        }

        val wfW = min(w * 0.78f, 760f * s)
        val wfH = 62f * s
        RecorderVisualizers.drawSlimWaveform(canvas, bins, (w - wfW) * 0.5f, h - wfH - 36f * s, wfW, wfH, timeSec, palette)
    }

    fun drawVinylCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        artwork: Bitmap?,
        bins: FloatArray,
        bass: Float,
        timeSec: Float,
        durationSec: Float,
        songTitle: String,
        palette: VisualizerPalette,
        vinylStyle: VinylStyle = VinylStyle.CLASSIC,
        backdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
    ) {
        VinylStyles.draw(
            canvas = canvas,
            style = vinylStyle,
            w = w,
            h = h,
            artwork = artwork,
            bins = bins,
            bass = bass,
            timeSec = timeSec,
            durationSec = durationSec,
            songTitle = songTitle,
            palette = palette,
        )
    }
}
