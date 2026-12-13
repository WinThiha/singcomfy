package com.singcomfy.app.recorder

import android.content.Context
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.io.Closeable
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

internal enum class CameraLook { Original, Golden, Soft, Neon, Noir }
internal enum class CameraScene { None, Blur, Replace }
internal data class CameraSettings(
    val look: CameraLook = CameraLook.Original,
    val strength: Float = .8f,
    val light: Float = 0f,
    val beauty: Float = 0f,
    val smooth: Float = .65f,
    val tone: Float = .45f,
    val lighting: Float = .55f,
    val eyes: Float = .5f,
    val glow: Float = .3f,
    val scene: CameraScene = CameraScene.None,
    val media: Uri? = null,
) {
    val active get() = look != CameraLook.Original || light > 0 || beauty > 0 || scene != CameraScene.None
}

/**
 * Real-time camera effects processor shared by preview and both video encoders.
 * MediaPipe inference (GPU delegate with CPU fallback) runs asynchronously on a dedicated
 * worker so preview/recording stays smooth while reusing the latest smoothed mask & landmarks.
 */
internal class CameraStudio(private val context: Context) : Closeable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstInPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    private val faceDelegate = lazy { createFaceLandmarker() }
    private val personDelegate = lazy { createImageSegmenter() }
    private val face by faceDelegate
    private val person by personDelegate

    private val inferenceExecutor = Executors.newSingleThreadExecutor()
    private val inferenceBusy = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val inferenceError = AtomicReference<Throwable?>(null)
    private val latestLandmarks = AtomicReference<List<NormalizedLandmark>?>(null)
    private val latestMask = AtomicReference<Bitmap?>(null)

    private var smoothScores = FloatArray(0)
    private var maskAlpha = IntArray(0)
    private var maskAlphaTmp = IntArray(0)
    private var maskW = 0
    private var maskH = 0
    private var lastInferenceTime = 0L

    private var layerBmp: Bitmap? = null
    private var blurPixels = IntArray(0)
    private var blurTmp = IntArray(0)

    private var picture: Bitmap? = null
    private var movie: MediaMetadataRetriever? = null
    private var movieFrame: Bitmap? = null
    private var lastMovieDecodeMs = 0L
    private var uri: Uri? = null
    private var duration = 0L
    private var started = 0L

    private fun baseOptions(asset: String, gpu: Boolean): BaseOptions {
        val builder = BaseOptions.builder().setModelAssetPath("vision/$asset")
        if (gpu) builder.setDelegate(Delegate.GPU)
        return builder.build()
    }

    private fun createFaceLandmarker(): FaceLandmarker = runCatching {
        FaceLandmarker.createFromOptions(
            context,
            FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions("face_landmarker.task", gpu = true))
                .setRunningMode(RunningMode.VIDEO)
                .build(),
        )
    }.getOrElse {
        Log.w("CameraStudio", "FaceLandmarker GPU unavailable, falling back to CPU", it)
        FaceLandmarker.createFromOptions(
            context,
            FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions("face_landmarker.task", gpu = false))
                .setRunningMode(RunningMode.VIDEO)
                .build(),
        )
    }

    private fun createImageSegmenter(): ImageSegmenter = runCatching {
        ImageSegmenter.createFromOptions(
            context,
            ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(baseOptions("selfie_segmenter.tflite", gpu = true))
                .setRunningMode(RunningMode.VIDEO)
                .setOutputConfidenceMasks(true)
                .setOutputCategoryMask(false)
                .build(),
        )
    }.getOrElse {
        Log.w("CameraStudio", "ImageSegmenter GPU unavailable, falling back to CPU", it)
        ImageSegmenter.createFromOptions(
            context,
            ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(baseOptions("selfie_segmenter.tflite", gpu = false))
                .setRunningMode(RunningMode.VIDEO)
                .setOutputConfidenceMasks(true)
                .setOutputCategoryMask(false)
                .build(),
        )
    }

    private fun backdrop(value: Uri, now: Long): Bitmap? {
        if (value != uri) {
            runCatching { movie?.release() }
            movie = null
            movieFrame = null
            picture = null
            lastMovieDecodeMs = 0L
            val resolver = context.contentResolver
            if (resolver.getType(value)?.startsWith("video/") == true) {
                val reader = MediaMetadataRetriever()
                movie = reader
                reader.setDataSource(context, value)
                duration = (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                started = now
            } else {
                picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, value)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / 1080))
                }
            }
            uri = value
        }
        picture?.let { return it }
        val reader = movie ?: return null
        // Decode video backdrop at ~15 fps using fast sync frames so Replace never stalls the camera.
        if (movieFrame == null || now - lastMovieDecodeMs >= 66L) {
            val timeUs = ((now - started) % duration) * 1000L
            val next = reader.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
                ?: reader.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, 720, 720)
            if (next != null) {
                movieFrame = next
                lastMovieDecodeMs = now
            }
        }
        return movieFrame
    }

    private fun drawCover(canvas: Canvas, image: Bitmap) {
        val scale = max(canvas.width.toFloat() / image.width, canvas.height.toFloat() / image.height)
        val dx = (canvas.width - image.width * scale) / 2f
        val dy = (canvas.height - image.height * scale) / 2f
        canvas.drawBitmap(image, null, RectF(dx, dy, canvas.width - dx, canvas.height - dy), paint)
    }

    /** Fast 2-pass separable box blur on a downscaled copy for smooth optical bokeh (no blocky mosaic). */
    private fun blurredBackground(frame: Bitmap): Bitmap {
        val bw = (frame.width / 8).coerceIn(48, 120)
        val bh = (frame.height / 8).coerceIn(64, 160)
        val small = Bitmap.createScaledBitmap(frame, bw, bh, true)
        val count = bw * bh
        if (blurPixels.size != count) {
            blurPixels = IntArray(count)
            blurTmp = IntArray(count)
        }
        small.getPixels(blurPixels, 0, bw, 0, 0, bw, bh)
        val radius = 3
        val div = radius * 2 + 1
        repeat(2) {
            // Horizontal pass
            for (y in 0 until bh) {
                val row = y * bw
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (dx in -radius..radius) {
                    val p = blurPixels[row + dx.coerceIn(0, bw - 1)]
                    rSum += (p shr 16) and 0xFF
                    gSum += (p shr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (x in 0 until bw) {
                    blurTmp[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (x - radius).coerceAtLeast(0)
                    val inIdx = (x + radius + 1).coerceAtMost(bw - 1)
                    val pOut = blurPixels[row + outIdx]
                    val pIn = blurPixels[row + inIdx]
                    rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                    gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
            // Vertical pass
            for (x in 0 until bw) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (dy in -radius..radius) {
                    val p = blurTmp[dy.coerceIn(0, bh - 1) * bw + x]
                    rSum += (p shr 16) and 0xFF
                    gSum += (p shr 8) and 0xFF
                    bSum += p and 0xFF
                }
                for (y in 0 until bh) {
                    blurPixels[y * bw + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val outIdx = (y - radius).coerceAtLeast(0)
                    val inIdx = (y + radius + 1).coerceAtMost(bh - 1)
                    val pOut = blurTmp[outIdx * bw + x]
                    val pIn = blurTmp[inIdx * bw + x]
                    rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                    gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }
        small.setPixels(blurPixels, 0, bw, 0, 0, bw, bh)
        return small
    }

    private fun grade(fx: CameraSettings): ColorMatrixColorFilter {
        val p = fx.strength
        val m = ColorMatrix()
        when (fx.look) {
            CameraLook.Golden -> {
                // Warm golden-hour glow without orange/muddy skin clipping
                m.setSaturation(1f + 0.14f * p)
                val c = 1f + 0.05f * p
                val t = -6f * p
                m.postConcat(ColorMatrix(floatArrayOf(
                    c * (1f + 0.08f * p), 0f, 0f, 0f, t + 5f * p,
                    0f, c * (1f + 0.03f * p), 0f, 0f, t + 2f * p,
                    0f, 0f, c * (1f - 0.07f * p), 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                )))
            }
            CameraLook.Soft -> {
                // Filmic pastel lift without milky gray haze
                m.setSaturation(1f - 0.12f * p)
                val c = 1f - 0.06f * p
                val lift = 10f * p
                m.postConcat(ColorMatrix(floatArrayOf(
                    c * (1f + 0.02f * p), 0f, 0f, 0f, lift + 2f * p,
                    0f, c, 0f, 0f, lift,
                    0f, 0f, c * (1f + 0.03f * p), 0f, lift + 3f * p,
                    0f, 0f, 0f, 1f, 0f,
                )))
            }
            CameraLook.Neon -> {
                // Crisp stage pop with controlled magenta/cyan bias
                m.setSaturation(1f + 0.32f * p)
                val c = 1f + 0.10f * p
                val t = -10f * p
                m.postConcat(ColorMatrix(floatArrayOf(
                    c * (1f + 0.09f * p), 0f, 0f, 0f, t + 4f * p,
                    0f, c * (1f - 0.05f * p), 0f, 0f, t,
                    0f, 0f, c * (1f + 0.12f * p), 0f, t + 6f * p,
                    0f, 0f, 0f, 1f, 0f,
                )))
            }
            CameraLook.Noir -> {
                m.setSaturation(1f - p)
                val c = 1f + 0.14f * p
                val t = -14f * p
                m.postConcat(ColorMatrix(floatArrayOf(
                    c, 0f, 0f, 0f, t,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t,
                    0f, 0f, 0f, 1f, 0f,
                )))
            }
            CameraLook.Original -> Unit
        }
        if (fx.light > 0.001f) {
            // Gentle shadow lift + moderate gain so Fill light brightens faces without blowing out highlights
            val gain = 1f + fx.light * 0.22f
            val lift = fx.light * 18f
            m.postConcat(ColorMatrix(floatArrayOf(
                gain, 0f, 0f, 0f, lift,
                0f, gain, 0f, 0f, lift,
                0f, 0f, gain, 0f, lift,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
        return ColorMatrixColorFilter(m)
    }

    private fun beauty(output: Bitmap, points: List<NormalizedLandmark>, fx: CameraSettings) {
        val w = output.width
        val h = output.height
        fun x(i: Int) = points[i].x() * w
        fun y(i: Int) = points[i].y() * h
        fun path(vararg indices: Int) = Path().apply {
            moveTo(x(indices[0]), y(indices[0]))
            for (i in 1 until indices.size) lineTo(x(indices[i]), y(indices[i]))
            close()
        }
        val outline = path(
            10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377,
            152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
        )
        val eyes = path(33, 160, 158, 133, 153, 144).apply { addPath(path(362, 385, 387, 263, 373, 380)) }
        val lips = path(61, 39, 0, 269, 291, 405, 17, 181)
        val faceWidth = abs(x(454) - x(234))
        val feather = max(4f, faceWidth * 0.11f)
        val featurePad = max(2f, faceWidth * 0.035f)
        val bounds = RectF()
        outline.computeBounds(bounds, true)
        val pad = ceil(feather * 1.5f).toInt()
        val left = (bounds.left.toInt() - pad).coerceAtLeast(0)
        val top = (bounds.top.toInt() - pad).coerceAtLeast(0)
        val width = min(w, bounds.right.toInt() + pad) - left
        val height = min(h, bounds.bottom.toInt() + pad) - top
        if (width < 12 || height < 12) return
        val region = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(region)
        canvas.translate(-left.toFloat(), -top.toFloat())
        // Inset the face oval slightly and use a wide NORMAL blur so the mask fades invisibly into neck/hairline
        val inset = Matrix().apply {
            setScale(0.92f, 0.92f, bounds.centerX(), bounds.centerY())
        }
        outline.transform(inset)
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            maskFilter = BlurMaskFilter(feather, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawPath(outline, brush)
        brush.style = Paint.Style.FILL_AND_STROKE
        brush.strokeWidth = featurePad * 1.4f
        brush.maskFilter = BlurMaskFilter(featurePad * 0.8f, BlurMaskFilter.Blur.NORMAL)
        brush.color = Color.BLACK
        canvas.drawPath(lips, brush)
        canvas.drawPath(eyes, brush)
        brush.style = Paint.Style.FILL
        brush.maskFilter = BlurMaskFilter(featurePad * 0.4f, BlurMaskFilter.Blur.NORMAL)
        brush.color = Color.GREEN
        canvas.drawPath(eyes, brush)
        val weights = IntArray(width * height)
        region.getPixels(weights, 0, width, 0, 0, width, height)
        val pixels = IntArray(weights.size)
        output.getPixels(pixels, 0, width, left, top, width, height)
        region.setPixels(pixels, 0, width, 0, 0, width, height)
        val small = Bitmap.createScaledBitmap(region, 56, 70, true)
        val blur = Bitmap.createScaledBitmap(small, width, height, true)
        val low = IntArray(weights.size)
        blur.getPixels(low, 0, width, 0, 0, width, height)
        small.recycle()
        blur.recycle()
        region.recycle()
        for (i in pixels.indices) {
            val weight = weights[i]
            val rawSkin = Color.red(weight) * Color.alpha(weight) / 65025f
            val skin = rawSkin * rawSkin * (3f - 2f * rawSkin)
            val eye = Color.green(weight) / 255f
            if (skin <= 0.002f && eye <= 0.002f) continue
            val src = pixels[i]
            val base = low[i]
            val light = (Color.red(src) + 2 * Color.green(src) + Color.blue(src)) / 4f
            val avg = (Color.red(base) + 2 * Color.green(base) + Color.blue(base)) / 4f
            val diff = (light - avg) / 16f
            val exposure = light * (255f - light) / 16256f
            val lift = exposure * (fx.lighting * 5f + fx.glow * avg / 64f)
            fun channel(a: Int, b: Int): Int {
                val delta = b - a
                val smooth = delta * fx.smooth * 0.55f + (delta + light - avg) * fx.tone * 0.22f
                val detail = (8f * exposure - 0.35f * delta) * fx.eyes
                return (a + fx.beauty * (skin * (smooth + lift) / (1f + diff * diff) + eye * detail)).roundToInt().coerceIn(0, 255)
            }
            pixels[i] = Color.rgb(
                channel(Color.red(src), Color.red(base)),
                channel(Color.green(src), Color.green(base)),
                channel(Color.blue(src), Color.blue(base)),
            )
        }
        output.setPixels(pixels, 0, width, left, top, width, height)
    }

    private fun scheduleInference(frame: Bitmap, needFace: Boolean, needPerson: Boolean) {
        if (closed.get() || inferenceError.get() != null || (!needFace && !needPerson)) return
        if (!inferenceBusy.compareAndSet(false, true)) return
        val w = frame.width
        val h = frame.height
        val scale = min(1f, 320f / max(w, h))
        val sample = Bitmap.createScaledBitmap(
            frame,
            (w * scale).roundToInt().coerceAtLeast(1),
            (h * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        try {
            inferenceExecutor.execute {
                var image: MPImage? = null
                try {
                    if (closed.get()) return@execute
                    image = BitmapImageBuilder(sample).build()
                    val now = max(lastInferenceTime + 1L, SystemClock.uptimeMillis())
                    lastInferenceTime = now
                    if (needFace) {
                        latestLandmarks.set(face.detectForVideo(image, now).faceLandmarks().firstOrNull())
                    }
                    if (needPerson) {
                        val result = person.segmentForVideo(image, now)
                        val masks = result.confidenceMasks().orElse(null)
                        if (!masks.isNullOrEmpty()) {
                            try {
                                val matte = masks.first()
                                val mw = matte.width
                                val mh = matte.height
                                val count = mw * mh
                                if (maskW != mw || maskH != mh) {
                                    maskW = mw
                                    maskH = mh
                                    smoothScores = FloatArray(count)
                                    maskAlpha = IntArray(count)
                                    maskAlphaTmp = IntArray(count)
                                }
                                val scores = ByteBufferExtractor.extract(matte).order(ByteOrder.nativeOrder()).asFloatBuffer()
                                // Temporal smoothing + smoothstep feathering kills jagged shimmering edges
                                for (i in 0 until count) {
                                    val s = smoothScores[i] * 0.35f + scores.get(i) * 0.65f
                                    smoothScores[i] = s
                                    val t = ((s - 0.32f) / 0.40f).coerceIn(0f, 1f)
                                    val eased = t * t * (3f - 2f * t)
                                    maskAlphaTmp[i] = (eased * 255f).roundToInt()
                                }
                                // 1-pass 3x3 spatial feather on alpha mask for natural hair/shoulder edges
                                for (y in 0 until mh) {
                                    val y0 = (y - 1).coerceAtLeast(0) * mw
                                    val y1 = y * mw
                                    val y2 = (y + 1).coerceAtMost(mh - 1) * mw
                                    for (x in 0 until mw) {
                                        val xm = (x - 1).coerceAtLeast(0)
                                        val xp = (x + 1).coerceAtMost(mw - 1)
                                        val avg = (
                                            maskAlphaTmp[y0 + xm] + maskAlphaTmp[y0 + x] + maskAlphaTmp[y0 + xp] +
                                                maskAlphaTmp[y1 + xm] + maskAlphaTmp[y1 + x] * 2 + maskAlphaTmp[y1 + xp] +
                                                maskAlphaTmp[y2 + xm] + maskAlphaTmp[y2 + x] + maskAlphaTmp[y2 + xp]
                                            ) / 10
                                        maskAlpha[y1 + x] = avg shl 24
                                    }
                                }
                                val nextMask = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888)
                                nextMask.setPixels(maskAlpha, 0, mw, 0, 0, mw, mh)
                                latestMask.set(nextMask)
                            } finally {
                                masks.forEach { it.close() }
                            }
                        }
                    }
                } catch (error: Throwable) {
                    Log.e("CameraStudio", "Async camera inference failed", error)
                    if (!closed.get()) {
                        inferenceError.compareAndSet(null, error)
                    }
                } finally {
                    image?.close()
                    if (sample !== frame) sample.recycle()
                    inferenceBusy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            if (sample !== frame) sample.recycle()
            inferenceBusy.set(false)
        }
    }

    fun render(frame: Bitmap, fx: CameraSettings): Bitmap {
        inferenceError.get()?.let { throw it }
        val now = SystemClock.uptimeMillis()
        val w = frame.width
        val h = frame.height
        val dest = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dest)
        val needScene = fx.scene != CameraScene.None
        val needFace = fx.beauty > 0f

        if (needFace || needScene) {
            scheduleInference(frame, needFace, needScene)
        }

        val layer = if (needScene) {
            val reused = layerBmp
            if (reused != null && reused.width == w && reused.height == h && !reused.isRecycled) {
                reused.eraseColor(0)
                reused
            } else {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { layerBmp = it }
            }
        } else {
            dest
        }
        val fg = Canvas(layer)
        paint.colorFilter = grade(fx)
        fg.drawBitmap(frame, 0f, 0f, paint)
        paint.colorFilter = null

        if (needFace) {
            latestLandmarks.get()?.let { beauty(layer, it, fx) }
        }
        if (!needScene) return dest

        val matte = latestMask.get()
        if (matte != null && !matte.isRecycled) {
            fg.drawBitmap(matte, null, Rect(0, 0, w, h), dstInPaint)
            val bg = if (fx.scene == CameraScene.Replace && fx.media != null) {
                backdrop(fx.media, now)
            } else {
                null
            }
            if (bg != null) {
                drawCover(canvas, bg)
            } else {
                val blurred = blurredBackground(frame)
                drawCover(canvas, blurred)
                blurred.recycle()
            }
            canvas.drawBitmap(layer, 0f, 0f, paint)
        } else {
            // Until the first segmentation mask arrives (~1 frame), show the graded live frame
            canvas.drawBitmap(layer, 0f, 0f, paint)
        }
        return dest
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            inferenceExecutor.execute {
                if (faceDelegate.isInitialized()) runCatching { face.close() }
                if (personDelegate.isInitialized()) runCatching { person.close() }
            }
        }
        inferenceExecutor.shutdown()
        runCatching { movie?.release() }
        movie = null
        movieFrame = null
        layerBmp?.recycle()
        layerBmp = null
    }
}
