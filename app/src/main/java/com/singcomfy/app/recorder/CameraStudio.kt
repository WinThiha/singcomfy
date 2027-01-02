package com.singcomfy.app.recorder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class CameraScene { None, Blur, Replace }

internal data class CameraSettings(
    val look: CameraLook = CameraLook.Original,
    val strength: Float = .8f,
    val light: Float = 0f,
    val scene: CameraScene = CameraScene.None,
    val media: Uri? = null,
    val backdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
    val backdropZoom: Float = 1f,
) {
    val active get() = look != CameraLook.Original || light > 0f || scene != CameraScene.None
}

/**
 * Real-time GPU camera effects processor shared by live preview and offline export.
 * Person segmentation (selfie_segmenter at native 256 px) runs on a worker with GPU/CPU fallback,
 * while joint-bilateral matte refinement, bokeh, fill light, and 3D LUT grading run in GLES 3.0.
 */
internal class CameraStudio(private val context: Context) : Closeable {
    private val glRenderer = CameraGlRenderer()
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var fallbackBmp: Bitmap? = null

    private val personDelegate = lazy { createImageSegmenter() }
    private val person by personDelegate

    private val inferenceExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SingComfy-CameraVision").apply { isDaemon = true }
    }
    private val backdropExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SingComfy-BackdropVideo").apply { isDaemon = true }
    }
    private val inferenceBusy = AtomicBoolean(false)
    private val backdropDecodeBusy = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val inferenceError = AtomicReference<Throwable?>(null)
    private val latestSegMask = AtomicReference<CameraGlRenderer.SegMaskFrame?>(null)
    private val latestVideoBackdrop = AtomicReference<Bitmap?>(null)
    private val maskGen = AtomicLong(0L)

    // Double-buffered direct ByteBuffers for temporally smoothed segmentation confidence masks
    private var smoothScores = FloatArray(0)
    private val segBuffers = arrayOfNulls<ByteBuffer>(2)
    private var segBufIdx = 0
    private var maskW = 0
    private var maskH = 0
    private var lastInferenceTime = 0L

    @Volatile private var picture: Bitmap? = null
    @Volatile private var movie: MediaMetadataRetriever? = null
    @Volatile private var lastMovieDecodeMs = 0L
    @Volatile private var uri: Uri? = null
    @Volatile private var duration = 0L
    @Volatile private var started = 0L

    private fun baseOptions(asset: String, gpu: Boolean): BaseOptions {
        val builder = BaseOptions.builder().setModelAssetPath("vision/$asset")
        if (gpu) builder.setDelegate(Delegate.GPU)
        return builder.build()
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
            uri = value
            val prevMovie = movie
            movie = null
            latestVideoBackdrop.set(null)
            picture = null
            lastMovieDecodeMs = 0L
            backdropDecodeBusy.set(true)
            backdropExecutor.execute {
                try {
                    runCatching { prevMovie?.release() }
                    if (closed.get() || uri != value) return@execute
                    val resolver = context.contentResolver
                    if (resolver.getType(value)?.startsWith("video/") == true) {
                        val reader = MediaMetadataRetriever()
                        reader.setDataSource(context, value)
                        val dur = (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1L).coerceAtLeast(1L)
                        movie = reader
                        duration = dur
                        started = SystemClock.uptimeMillis()
                        val first = reader.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
                        if (first != null && uri == value) {
                            latestVideoBackdrop.set(first)
                            lastMovieDecodeMs = SystemClock.uptimeMillis()
                        }
                    } else {
                        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, value)) { decoder, info, _ ->
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                            decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / 960))
                        }
                        if (uri == value) picture = decoded
                    }
                } catch (e: Throwable) {
                    Log.w("CameraStudio", "Backdrop load failed", e)
                } finally {
                    backdropDecodeBusy.set(false)
                }
            }
            return null
        }
        picture?.let { return it }
        val reader = movie ?: return null
        if (!closed.get() && (latestVideoBackdrop.get() == null || now - lastMovieDecodeMs >= 66L) &&
            backdropDecodeBusy.compareAndSet(false, true)
        ) {
            val activeUri = value
            val timeUs = ((now - started).coerceAtLeast(0L) % duration.coerceAtLeast(1L)) * 1000L
            backdropExecutor.execute {
                try {
                    if (closed.get() || uri != activeUri || movie !== reader) return@execute
                    val next = reader.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)
                        ?: reader.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, 640, 640)
                    if (next != null && uri == activeUri) {
                        latestVideoBackdrop.set(next)
                        lastMovieDecodeMs = SystemClock.uptimeMillis()
                    }
                } catch (_: Throwable) {
                    // Keep last good backdrop frame.
                } finally {
                    backdropDecodeBusy.set(false)
                }
            }
        }
        return latestVideoBackdrop.get()
    }

    private fun updateSegMask(image: MPImage, timestampMs: Long) {
        val result = person.segmentForVideo(image, timestampMs)
        val masks = result.confidenceMasks().orElse(null) ?: return
        if (masks.isEmpty()) return
        try {
            val matte = masks.first()
            val mw = matte.width
            val mh = matte.height
            val count = mw * mh
            val scores = ByteBufferExtractor.extract(matte)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            if (maskW != mw || maskH != mh) {
                maskW = mw
                maskH = mh
                smoothScores = FloatArray(count) { scores.get(it) }
                segBuffers[0] = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
                segBuffers[1] = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
            } else {
                // Desktop-parity adaptive EMA: snappy on motion, steady on static edges
                for (i in 0 until count) {
                    val cur = scores.get(i)
                    val prev = smoothScores[i]
                    val alpha = if (abs(cur - prev) > 0.25f) 0.85f else 0.65f
                    smoothScores[i] = prev + (cur - prev) * alpha
                }
            }
            segBufIdx = (segBufIdx + 1) and 1
            val dst = segBuffers[segBufIdx]!!
            synchronized(dst) {
                dst.rewind()
                for (i in 0 until count) {
                    val a = (smoothScores[i].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                    dst.put(0)
                    dst.put(0)
                    dst.put(0)
                    dst.put(a)
                }
                dst.rewind()
            }
            latestSegMask.set(
                CameraGlRenderer.SegMaskFrame(
                    buffer = dst,
                    width = mw,
                    height = mh,
                    generation = maskGen.incrementAndGet(),
                ),
            )
        } finally {
            masks.forEach { it.close() }
        }
    }

    fun resetTemporalState() {
        latestSegMask.set(null)
        maskW = 0
        maskH = 0
        smoothScores = FloatArray(0)
        // Keep lastInferenceTime strictly monotonic for MediaPipe VIDEO mode!
    }

    fun currentVideoBackdrop(value: Uri, now: Long): Bitmap? = backdrop(value, now)

    /** Submits a small RGBA frame (<= 256 px) to the single-flight MediaPipe worker. */
    fun submitAsyncMask(sample: Bitmap, onReady: (() -> Unit)? = null) {
        if (closed.get() || inferenceError.get() != null) {
            runCatching { sample.recycle() }
            return
        }
        if (!inferenceBusy.compareAndSet(false, true)) {
            runCatching { sample.recycle() }
            return
        }
        try {
            inferenceExecutor.execute {
                var image: MPImage? = null
                try {
                    if (closed.get()) return@execute
                    image = BitmapImageBuilder(sample).build()
                    val now = max(lastInferenceTime + 1L, SystemClock.uptimeMillis())
                    lastInferenceTime = now
                    updateSegMask(image, now)
                    onReady?.invoke()
                } catch (error: Throwable) {
                    Log.e("CameraStudio", "Async camera inference failed", error)
                    if (!closed.get()) inferenceError.compareAndSet(null, error)
                } finally {
                    image?.close()
                    runCatching { sample.recycle() }
                    inferenceBusy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            runCatching { sample.recycle() }
            inferenceBusy.set(false)
        }
    }

    fun currentSegMask(): CameraGlRenderer.SegMaskFrame? = latestSegMask.get()

    private fun scheduleInference(frame: Bitmap) {
        if (closed.get() || inferenceError.get() != null) return
        if (!inferenceBusy.compareAndSet(false, true)) return
        val w = frame.width
        val h = frame.height
        // selfie_segmenter operates at 256x256; avoid scaling larger than native input
        val scale = min(1f, 256f / max(w, h))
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
                    updateSegMask(image, now)
                } catch (error: Throwable) {
                    Log.e("CameraStudio", "Async camera inference failed", error)
                    if (!closed.get()) inferenceError.compareAndSet(null, error)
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

    /** Deterministic single-frame segmentation for offline MP4 export. */
    fun segmentSync(frame: Bitmap, timestampMs: Long) {
        if (closed.get() || inferenceError.get() != null) return
        val w = frame.width
        val h = frame.height
        val sample = if (max(w, h) > 256) {
            val scale = 256f / max(w, h)
            Bitmap.createScaledBitmap(
                frame,
                (w * scale).roundToInt().coerceAtLeast(1),
                (h * scale).roundToInt().coerceAtLeast(1),
                true,
            )
        } else {
            frame
        }
        var image: MPImage? = null
        try {
            image = BitmapImageBuilder(sample).build()
            val ts = max(lastInferenceTime + 1L, timestampMs)
            lastInferenceTime = ts
            updateSegMask(image, ts)
        } finally {
            image?.close()
            if (sample !== frame) sample.recycle()
        }
    }

    private fun renderFallback(frame: Bitmap, fx: CameraSettings): Bitmap {
        val w = frame.width
        val h = frame.height
        val dest = fallbackBmp?.takeIf { !it.isRecycled && it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { fallbackBmp = it }
        val canvas = Canvas(dest)
        val m = ColorMatrix()
        if (fx.look == CameraLook.MoodyNoir) {
            m.setSaturation(1f - fx.strength)
        }
        if (fx.light > 0.001f) {
            val gain = 1f + fx.light * 0.18f
            val lift = fx.light * 16f
            m.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        gain, 0f, 0f, 0f, lift,
                        0f, gain, 0f, 0f, lift,
                        0f, 0f, gain, 0f, lift,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        fallbackPaint.colorFilter = ColorMatrixColorFilter(m)
        canvas.drawBitmap(frame, 0f, 0f, fallbackPaint)
        fallbackPaint.colorFilter = null
        return dest
    }

    fun render(
        frame: Bitmap,
        fx: CameraSettings,
        backdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
        backdropOverride: Bitmap? = null,
        deterministicExport: Boolean = false,
        timestampMs: Long = SystemClock.uptimeMillis(),
        skipSegmentation: Boolean = false,
    ): Bitmap {
        inferenceError.get()?.let { throw it }
        val needScene = fx.scene != CameraScene.None

        if (needScene && !skipSegmentation) {
            if (deterministicExport) segmentSync(frame, timestampMs)
            else scheduleInference(frame)
        }

        val bg = backdropOverride ?: if (fx.scene == CameraScene.Replace && fx.media != null) {
            backdrop(fx.media, timestampMs)
        } else {
            null
        }

        if (glRenderer.available) {
            val rendered = glRenderer.render(
                frame = frame,
                fx = fx,
                segMask = if (needScene) latestSegMask.get() else null,
                backdrop = bg,
                backdropFocus = backdropFocus,
                backdropZoom = fx.backdropZoom,
            )
            if (rendered != null) return rendered
        }
        return renderFallback(frame, fx)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            inferenceExecutor.execute {
                if (personDelegate.isInitialized()) runCatching { person.close() }
            }
        }
        inferenceExecutor.shutdown()
        runCatching {
            backdropExecutor.execute {
                runCatching { movie?.release() }
                movie = null
            }
        }
        backdropExecutor.shutdown()
        glRenderer.close()
        latestVideoBackdrop.set(null)
        picture = null
        fallbackBmp = null
    }
}
