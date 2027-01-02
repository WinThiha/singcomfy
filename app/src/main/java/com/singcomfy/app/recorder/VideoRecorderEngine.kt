package com.singcomfy.app.recorder

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Hardware H.264 9:16 (720x1280 @ 30fps) dual-stream video compositor + dual-stem PCM recorder.
 * Records Split (karaoke + camera) AND Selfie (full-frame camera) simultaneously when camera is on,
 * so the user can choose Split, Selfie, or Audio (Visualizer / Image / Video) after recording.
 */
class VideoRecorderEngine(private val context: Context) {
    @Volatile internal var activeMic: AudioDeviceInfo? = null
    internal val captureStartNs get() = startNs
    @Volatile internal var checking = false

    companion object {
        const val WIDTH = 720
        const val HEIGHT = 1280
        const val FPS = 30
        const val BITRATE = 3_600_000
        const val MIC_SAMPLE_RATE = 48000

        /** True only when a wired, USB, Bluetooth, or hearing-aid headphone output route is active. */
        fun hasHeadphoneOutputRoute(context: Context): Boolean {
            val outputs = listOfNotNull(mediaOutput(context))
            return outputs.any { dev ->
                when (dev.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> true
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> Regex("headphones?|earbuds?|headset|earphones?", RegexOption.IGNORE_CASE)
                        .containsMatchIn(dev.productName)
                    else -> (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && dev.type == AudioDeviceInfo.TYPE_USB_HEADSET) ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dev.type == AudioDeviceInfo.TYPE_HEARING_AID) ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                }
            }
        }

        fun saveMp4ToGallery(context: Context, mp4File: File, displayName: String, checkActive: () -> Unit): Uri {
            val safe = displayName.trim().ifEmpty { "SingComfy_Cover" }
                .replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1f]"), "_")
                .take(72)
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$safe.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/SingComfy")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
            return try {
                checkNotNull(resolver.openOutputStream(uri)).use { out ->
                    FileInputStream(mp4File).use { input ->
                        val bytes = ByteArray(128 * 1024)
                        while (true) {
                            checkActive()
                            val count = input.read(bytes)
                            if (count < 0) break
                            out.write(bytes, 0, count)
                        }
                    }
                }
                checkActive()
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) > 0)
                uri
            } catch (error: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                    .onFailure { error.addSuppressed(it) }
                throw error
            }
        }

        internal fun drawCover(
            canvas: Canvas,
            bmp: Bitmap,
            dx: Float,
            dy: Float,
            dw: Float,
            dh: Float,
            mirror: Boolean,
            paint: Paint,
            focus: NormalizedPoint = NormalizedPoint.CENTER,
        ) {
            val bw = bmp.width.toFloat()
            val bh = bmp.height.toFloat()
            if (bw <= 0f || bh <= 0f) return
            val scale = max(dw / bw, dh / bh)
            val fx = focus.x.coerceIn(0f, 1f)
            val fy = focus.y.coerceIn(0f, 1f)
            val sw = bw * scale
            val sh = bh * scale
            val offX = (dw * 0.5f - sw * fx).coerceIn(min(0f, dw - sw), 0f)
            val offY = (dh * 0.5f - sh * fy).coerceIn(min(0f, dh - sh), 0f)
            val matrix = Matrix().apply {
                if (mirror) {
                    postScale(-scale, scale)
                    postTranslate(dx + sw - offX, dy + offY)
                } else {
                    postScale(scale, scale)
                    postTranslate(dx + offX, dy + offY)
                }
            }
            canvas.save()
            canvas.clipRect(dx, dy, dx + dw, dy + dh)
            canvas.drawBitmap(bmp, matrix, paint)
            canvas.restore()
        }

        internal fun drawWatermark(canvas: Canvas, w: Float, icon: Bitmap?) {
            val s = w / 1080f
            val x = 36f * s
            val y = 44f * s
            val h = 58f * s
            val padX = 20f * s

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(145, 12, 10, 18)
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                color = Color.argb(46, 255, 255, 255)
            }
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(235, 255, 255, 255)
                isFakeBoldText = true
                textSize = 26f * s
            }
            val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            val label = "SingComfy"
            val textW = textPaint.measureText(label)
            val iconSz = if (icon != null && !icon.isRecycled) 32f * s else 0f
            val gap = if (iconSz > 0f) 12f * s else 0f
            val pillW = padX * 2f + iconSz + gap + textW

            val rect = RectF(x, y, x + pillW, y + h)
            canvas.drawRoundRect(rect, h * 0.5f, h * 0.5f, bgPaint)
            canvas.drawRoundRect(rect, h * 0.5f, h * 0.5f, borderPaint)
            if (iconSz > 0f && icon != null) {
                val iy = y + (h - iconSz) * 0.5f
                canvas.drawBitmap(icon, null, RectF(x + padX, iy, x + padX + iconSz, iy + iconSz), bmpPaint)
            }
            val fm = textPaint.fontMetrics
            val ty = y + h * 0.5f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, x + padX + iconSz + gap, ty, textPaint)
        }
    }

    data class FrameSnapshot(
        val showWatermark: Boolean,
        val cameraBitmap: Bitmap?,
        val mirrorCamera: Boolean,
        val karaokeBitmap: Bitmap?,
        val brandIcon: Bitmap?,
        val artworkBitmap: Bitmap? = null,
        val songTitle: String = "",
        val rawCameraBitmap: Bitmap? = cameraBitmap,
    )

    private class SurfaceEncoderSession(val file: File, width: Int, height: Int, bitrate: Int) {
        val encoder: MediaCodec
        val inputSurface: Surface
        val muxer: MediaMuxer
        private var muxerTrack = -1
        private var muxerStarted = false
        private var firstPtsUs = -1L
        private val info = MediaCodec.BufferInfo()

        init {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = encoder.createInputSurface()
            encoder.start()
            muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        fun drawAndSubmit(draw: (Canvas) -> Unit) {
            val canvas = runCatching { inputSurface.lockHardwareCanvas() }
                .getOrElse { inputSurface.lockCanvas(null) }
            try {
                draw(canvas)
            } finally {
                inputSurface.unlockCanvasAndPost(canvas)
            }
            drain(endOfStream = false)
        }

        fun drain(endOfStream: Boolean) {
            if (endOfStream) runCatching { encoder.signalEndOfInputStream() }
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) break
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxerTrack = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val buf = encoder.getOutputBuffer(outIdx)
                        if (buf != null && muxerStarted && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                            if (firstPtsUs < 0L) firstPtsUs = info.presentationTimeUs
                            val normalized = MediaCodec.BufferInfo().apply {
                                set(info.offset, info.size, (info.presentationTimeUs - firstPtsUs).coerceAtLeast(0L), info.flags)
                            }
                            buf.position(normalized.offset)
                            buf.limit(normalized.offset + normalized.size)
                            muxer.writeSampleData(muxerTrack, buf, normalized)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        }

        fun finish() {
            runCatching { drain(endOfStream = true) }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { inputSurface.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private val recording = AtomicBoolean(false)
    private val micLock = Any()
    @Volatile private var micThread: Thread? = null
    @Volatile private var micRecorder: AudioRecord? = null
    internal val micReady: Boolean get() = micRecorder != null
    private var videoThread: Thread? = null

    @Volatile var micLevel: Float = 0f
        private set
    @Volatile var micPeakLevel: Float = 0f
        private set
    @Volatile var monitorEnabled: Boolean = false
    @Volatile var monitorStyle: StyleSelection = StyleSelection.Default
    @Volatile var monitorMix: MixSettings = VocalStyle.Natural.preset(ListeningMode.HEADPHONES)
    @Volatile var monitorGain: Float = 1f
    @Volatile var onMonitorAutoDisabled: (() -> Unit)? = null
    @Volatile private var headphoneRouteConnected: Boolean = false
    val visualizerBins = FloatArray(28)
    val visualizerPeaks = FloatArray(28)
    @Volatile var bassEnergy: Float = 0f
        private set

    private var vocalOut: BufferedOutputStream? = null
    private var backingOut: BufferedOutputStream? = null
    private var vocalFile: File? = null
    private var backingFile: File? = null
    private var splitVideoFile: File? = null
    private var cameraVideoFile: File? = null
    private var karaokeVideoFile: File? = null
    private val backingLock = Any()

    @Volatile private var startNs: Long = 0L
    private var writtenVocalFrames = 0L
    private var startWallMs = 0L
    @Volatile private var hasVocalSignal = false
    private var hasBackingSignal = false
    private var writtenBackingFrames: Long = 0L
    @Volatile private var backingSampleRate = 48000
    @Volatile private var backingChannels = 2
    @Volatile private var activeListeningMode = ListeningMode.HEADPHONES
    @Volatile private var activeSongTitle = ""
    @Volatile private var activeShowWatermark = true
    @Volatile private var activePreferCameraLayout = false
    @Volatile private var activeInitialLayout: RecorderLayout? = null
    @Volatile private var activeVisualizerStyle = VisualizerStyle.BARS
    @Volatile private var activeVinylStyle = VinylStyle.CLASSIC
    @Volatile private var activePalette = VisualizerPalette.NEON
    @Volatile private var activePipCorner = PipCorner.BOTTOM_RIGHT
    @Volatile private var activeCardPos: NormalizedPoint? = null
    @Volatile private var activePipPos: NormalizedPoint? = null
    @Volatile private var activeBackdropFocus: NormalizedPoint = NormalizedPoint.CENTER
    @Volatile private var activeAspect = ExportAspect.PORTRAIT_9_16
    @Volatile private var activeCameraEffects = CameraEffectsSnapshot()
    @Volatile private var activeBackdropUri: android.net.Uri? = null
    @Volatile private var activeBackdropType = BackdropMediaType.NONE
    @Volatile private var activeStyle: StyleSelection = StyleSelection.Default
    @Volatile private var activeCheckedGain: Float? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val blurScratch = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
    private val blurCanvas = Canvas(blurScratch)

    /** Starts lightweight mic monitoring (for live meter & visualizer bins) and optional vocal PCM capture. */
    @SuppressLint("MissingPermission")
    fun startMicMonitor(onUnavailable: () -> Unit) {
        if (micThread?.isAlive == true) return
        val worker = Thread({
            val owner = Thread.currentThread()
            val minBuf = AudioRecord.getMinBufferSize(
                MIC_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            val recorder = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(MIC_SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build(),
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .apply { if (Build.VERSION.SDK_INT >= 30) setPrivacySensitive(true) }
                    .build()
            }.getOrNull()
            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                if (micThread === owner) onUnavailable()
                return@Thread
            }
            val readBuf = ShortArray(512)
            val byteBuf = ByteArray(readBuf.size * 2)
            val monBuf = ShortArray(readBuf.size * 2)
            val monOut = FloatArray(2)
            val monProc = AudioStemMixer.StudioMixProcessor(MIC_SAMPLE_RATE)
            val fftAnalyzer = SpectrumAnalyzer(MIC_SAMPLE_RATE, 1024, 28)
            val fftRing = FloatArray(2048)
            var fftWritePos = 0
            var monTrack: AudioTrack? = null
            fun releaseMonitor() {
                runCatching { monTrack?.stop() }
                runCatching { monTrack?.release() }
                monTrack = null
                monProc.reset()
            }
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            headphoneRouteConnected = hasHeadphoneOutputRoute(context)
            if (monitorEnabled && !headphoneRouteConnected) {
                monitorEnabled = false
                onMonitorAutoDisabled?.invoke()
            }
            val deviceCallback = object : AudioDeviceCallback() {
                private fun refreshRoute() {
                    if (micThread !== owner) return
                    val connected = hasHeadphoneOutputRoute(context)
                    headphoneRouteConnected = connected
                    if (!connected && monitorEnabled) {
                        monitorEnabled = false
                        onMonitorAutoDisabled?.invoke()
                    }
                }
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshRoute()
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshRoute()
            }
            val recordingCallback = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                    if (micThread === owner && configs.any { it.isClientSilenced }) onUnavailable()
                }
            }
            runCatching { audioManager?.registerAudioDeviceCallback(deviceCallback, null) }
            try {
                recorder.registerAudioRecordingCallback(context.mainExecutor, recordingCallback)
                synchronized(micLock) {
                    if (micThread !== owner) return@Thread
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    check(recorder.activeRecordingConfiguration?.isClientSilenced != true)
                    micRecorder = recorder
                }
                val stamp = android.media.AudioTimestamp()
                var readFrames = 0L
                var captureOriginNs: Long? = null
                var nextStamp = 0L
                while (micThread === owner) {
                    val count = recorder.read(readBuf, 0, readBuf.size)
                    if (micThread !== owner) break
                    check(count >= 0) { "Microphone read failed ($count)" }
                    if (count == 0) continue
                    val readEndNs = System.nanoTime()
                    activeMic = recorder.routedDevice
                    val firstFrame = readFrames
                    readFrames += count
                    // AudioRecord's frame counter starts with the monitor, before Record.
                    if (readFrames >= nextStamp) {
                        nextStamp = readFrames + MIC_SAMPLE_RATE / 4
                        if (recorder.getTimestamp(stamp, android.media.AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                            val origin = stamp.nanoTime - stamp.framePosition * 1_000_000_000L / MIC_SAMPLE_RATE
                            val age = readEndNs - (origin + readFrames * 1_000_000_000L / MIC_SAMPLE_RATE)
                            if (age in -5_000_000L..500_000_000L) captureOriginNs = origin
                        }
                    }

                    var sumSq = 0.0
                    var blockPeak = 0f
                    for (i in 0 until count) {
                        val v = readBuf[i] / 32768f
                        val av = abs(v)
                        if (av > blockPeak) blockPeak = av
                        sumSq += v * v
                        fftRing[fftWritePos] = v
                        fftWritePos = (fftWritePos + 1) % fftRing.size
                    }
                    val rms = sqrt(sumSq / count).toFloat()
                    micLevel = (rms * 3.4f).coerceIn(0f, 1f)
                    micPeakLevel = blockPeak
                    fftAnalyzer.analyzeRing(fftRing, fftWritePos, count.toFloat() / MIC_SAMPLE_RATE)
                    System.arraycopy(fftAnalyzer.bins, 0, visualizerBins, 0, visualizerBins.size)
                    System.arraycopy(fftAnalyzer.peaks, 0, visualizerPeaks, 0, visualizerPeaks.size)
                    bassEnergy = fftAnalyzer.bass

                    // Optional low-latency headphone voice monitoring (never allowed on speaker route)
                    if (monitorEnabled && !headphoneRouteConnected) {
                        monitorEnabled = false
                        onMonitorAutoDisabled?.invoke()
                    }
                    if (monitorEnabled && headphoneRouteConnected) {
                        if (monTrack == null) {
                            val monMin = AudioTrack.getMinBufferSize(
                                MIC_SAMPLE_RATE,
                                AudioFormat.CHANNEL_OUT_STEREO,
                                AudioFormat.ENCODING_PCM_16BIT,
                            ).coerceAtLeast(2048)
                            monTrack = runCatching {
                                val builder = AudioTrack.Builder()
                                    .setAudioAttributes(
                                        AudioAttributes.Builder()
                                            .setUsage(AudioAttributes.USAGE_MEDIA)
                                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                            .build(),
                                    )
                                    .setAudioFormat(
                                        AudioFormat.Builder()
                                            .setSampleRate(MIC_SAMPLE_RATE)
                                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                            .build(),
                                    )
                                    .setBufferSizeInBytes(monMin)
                                    .setTransferMode(AudioTrack.MODE_STREAM)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                                }
                                builder.build().apply { play(); write(ShortArray(512), 0, 512, AudioTrack.WRITE_NON_BLOCKING) }
                            }.getOrNull()
                        }
                        val track = monTrack
                        if (track != null && track.routedDevice?.id == mediaOutput(context)?.id && hasHeadphoneOutputRoute(context)) {
                            val monSettings = monitorMix
                                .copy(vocalVolume = monitorGain * 0.6f)
                            for (i in 0 until count) {
                                monProc.processVocalOnly(readBuf[i] / 32768f, monSettings, monOut)
                                monBuf[i * 2] = (monOut[0] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                                monBuf[i * 2 + 1] = (monOut[1] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            }
                            runCatching { track.write(monBuf, 0, count * 2, AudioTrack.WRITE_NON_BLOCKING) }
                        }
                    } else if (monTrack != null) {
                        releaseMonitor()
                    }

                    if (recording.get()) {
                        val out = vocalOut
                        if (out != null) {
                            val start = captureOriginNs?.let {
                                firstFrame + kotlin.math.round((it - startNs) * MIC_SAMPLE_RATE / 1e9).toLong()
                            } ?: if (writtenVocalFrames > 0) writtenVocalFrames
                                else ((readEndNs - startNs) * MIC_SAMPLE_RATE / 1_000_000_000L) - count
                            // A partial first block can precede Record. Ignore small timestamp jitter.
                            val delta = start - writtenVocalFrames
                            val adjust = writtenVocalFrames == 0L || abs(delta) > MIC_SAMPLE_RATE / 100
                            if (adjust && delta > 0) {
                                writeZeroShorts(out, delta.toInt())
                                writtenVocalFrames += delta
                            }
                            val skip = if (adjust && delta < 0) min(-delta, count.toLong()).toInt() else 0
                            if (skip == count) continue
                            if (sumSq > 0f) hasVocalSignal = true
                            ByteBuffer.wrap(byteBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(readBuf, skip, count - skip)
                            runCatching { out.write(byteBuf, 0, (count - skip) * 2) }
                            writtenVocalFrames += count - skip
                        }
                    }
                }
            } catch (error: Exception) {
                if (micThread === owner) {
                    android.util.Log.w("SingComfyMic", "Microphone interrupted", error)
                    onUnavailable()
                }
            } finally {
                synchronized(micLock) {
                    if (micRecorder === recorder) micRecorder = null
                }
                runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
                runCatching { recorder.unregisterAudioRecordingCallback(recordingCallback) }
                releaseMonitor()
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                if (micThread == null || micThread === owner) {
                    visualizerBins.fill(0f)
                    visualizerPeaks.fill(0f)
                    bassEnergy = 0f
                    micLevel = 0f
                    micPeakLevel = 0f
                }
            }
        }, "SingComfyMicCapture")
        worker.priority = Thread.MAX_PRIORITY
        micThread = worker
        worker.start()
    }

    fun stopMicMonitor() {
        val worker = synchronized(micLock) {
            val previous = micThread
            micThread = null
            // Unblock a pending read immediately. A late worker cannot inherit a new session.
            runCatching { micRecorder?.stop() }
            micRecorder = null
            previous
        }
        worker?.join(400)
        activeMic = null
    }

    /** Writes the post-DSP PCM on the output's playout timeline, including pauses. */
    fun pushBackingPcm(
        sampleRate: Int,
        channels: Int,
        pcm: ShortArray,
        sampleOffset: Int,
        frameCount: Int,
        firstFrameNs: Long,
    ) {
        if (!recording.get()) return
        synchronized(backingLock) {
            if (!recording.get()) return
            val out = backingOut ?: return
            // Keep one stereo format in the stem even if the next song has a different format.
            backingSampleRate = MIC_SAMPLE_RATE
            backingChannels = 2
            val startFrame = (firstFrameNs - startNs) * backingSampleRate / 1_000_000_000.0
            val endFrame = kotlin.math.round(startFrame + frameCount.toDouble() * backingSampleRate / sampleRate).toLong()
            val writeFrom = max(writtenBackingFrames, kotlin.math.round(startFrame).toLong())
            if (endFrame <= writeFrom) return
            val silenceFrames = writeFrom - writtenBackingFrames
            if (silenceFrames > 0) writeZeroShorts(out, (silenceFrames * backingChannels).toInt())
            val frames = (endFrame - writeFrom).toInt()
            val bytes = ByteArray(frames * backingChannels * Short.SIZE_BYTES)
            val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            if (channels == backingChannels && sampleRate == backingSampleRate) {
                val skipped = frameCount - frames
                samples.put(pcm, sampleOffset + skipped * channels, frames * channels)
            } else {
                for (frame in 0 until frames) {
                    val sourceFrame = ((writeFrom + frame - startFrame) * sampleRate / backingSampleRate)
                        .toInt().coerceIn(0, frameCount - 1)
                    val index = sampleOffset + sourceFrame * channels
                    samples.put(pcm[index])
                    samples.put(pcm[index + min(1, channels - 1)])
                }
            }
            if (!hasBackingSignal) hasBackingSignal = bytes.any { it.toInt() != 0 }
            runCatching { out.write(bytes) }
            writtenBackingFrames = endFrame
        }
    }

    fun pushWebBackingPcm(sampleRate: Int, pcm: ShortArray, firstFrameMs: Double) {
        if (!recording.get() || pcm.size < 2) return
        // Convert browser epoch time once against the take origin, independent of IPC arrival.
        val firstFrameNs = startNs + ((firstFrameMs - startWallMs) * 1_000_000).toLong()
        if (firstFrameNs - System.nanoTime() !in -10_000_000_000L..1_000_000_000L) return
        pushBackingPcm(sampleRate, 2, pcm, 0, pcm.size / 2, firstFrameNs)
    }

    private fun writeZeroShorts(out: BufferedOutputStream, count: Int) {
        val zeros = ByteArray(4096)
        var remainingBytes = count * 2
        while (remainingBytes > 0) {
            val n = min(zeros.size, remainingBytes)
            runCatching { out.write(zeros, 0, n) }
            remainingBytes -= n
        }
    }

    fun startRecording(
        cameraEnabled: Boolean,
        listeningMode: ListeningMode,
        songTitle: String,
        showWatermark: Boolean,
        style: StyleSelection = StyleSelection.Default,
        checkedGain: Float? = null,
        preferCameraLayout: Boolean = false,
        initialLayout: RecorderLayout? = null,
        initialVisualizerStyle: VisualizerStyle = VisualizerStyle.BARS,
        initialVinylStyle: VinylStyle = VinylStyle.CLASSIC,
        initialPalette: VisualizerPalette = VisualizerPalette.NEON,
        initialPipCorner: PipCorner = PipCorner.BOTTOM_RIGHT,
        initialCardPos: NormalizedPoint? = null,
        initialPipPos: NormalizedPoint? = null,
        initialBackdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
        initialAspect: ExportAspect = ExportAspect.PORTRAIT_9_16,
        initialCameraEffects: CameraEffectsSnapshot = CameraEffectsSnapshot(),
        initialBackdropUri: android.net.Uri? = null,
        initialBackdropType: BackdropMediaType = BackdropMediaType.NONE,
        snapshotProvider: () -> FrameSnapshot,
    ) {
        if (recording.get()) return
        val dir = RecordingCache(context.cacheDir).workingDirectory()
        val stamp = System.currentTimeMillis()
        val vocFile = File(dir, "vocal_$stamp.pcm")
        val bakFile = File(dir, "backing_$stamp.pcm")

        vocalFile = vocFile
        backingFile = bakFile
        splitVideoFile = null
        cameraVideoFile = null
        karaokeVideoFile = null
        activeListeningMode = listeningMode
        activeSongTitle = songTitle
        activeShowWatermark = showWatermark
        activePreferCameraLayout = preferCameraLayout
        activeInitialLayout = initialLayout
        activeVisualizerStyle = initialVisualizerStyle
        activeVinylStyle = initialVinylStyle
        activePalette = initialPalette
        activePipCorner = initialPipCorner
        activeCardPos = initialCardPos
        activePipPos = initialPipPos
        activeBackdropFocus = initialBackdropFocus
        activeAspect = initialAspect
        activeCameraEffects = initialCameraEffects
        activeBackdropUri = initialBackdropUri
        activeBackdropType = initialBackdropType
        activeStyle = style
        activeCheckedGain = checkedGain
        writtenVocalFrames = 0L
        hasVocalSignal = false
        synchronized(backingLock) {
            hasBackingSignal = false
            writtenBackingFrames = 0L
        }

        vocalOut = BufferedOutputStream(FileOutputStream(vocFile), 16384)
        synchronized(backingLock) {
            backingOut = BufferedOutputStream(FileOutputStream(bakFile), 16384)
        }

        // Start hardware video encoders only when camera is enabled.
        val splitSession: SurfaceEncoderSession? = if (cameraEnabled) {
            val f = File(dir, "split_$stamp.mp4")
            runCatching { SurfaceEncoderSession(f, WIDTH, HEIGHT, BITRATE) }
                .onSuccess { splitVideoFile = f }
                .getOrNull()
        } else null

        val cameraSession: SurfaceEncoderSession? = if (cameraEnabled) {
            val f = File(dir, "camera_$stamp.mp4")
            runCatching { SurfaceEncoderSession(f, WIDTH, HEIGHT, BITRATE) }
                .onSuccess { cameraVideoFile = f }
                .getOrNull()
        } else null

        // Lightweight karaoke video stream for post-record Floating Card / Corner PiP / aspect re-compose
        val karaokeSession: SurfaceEncoderSession? = if (cameraEnabled) {
            val f = File(dir, "karaoke_$stamp.mp4")
            runCatching { SurfaceEncoderSession(f, 640, 360, 1_200_000) }
                .onSuccess { karaokeVideoFile = f }
                .getOrNull()
        } else null

        startWallMs = System.currentTimeMillis()
        startNs = System.nanoTime()
        recording.set(true)

        if (splitSession != null || cameraSession != null || karaokeSession != null) {
            var sawKaraokeFrame = false
            videoThread = Thread({
                try {
                    val frameIntervalMs = 1000L / FPS
                    while (recording.get()) {
                        val frameStart = System.currentTimeMillis()
                        val snap = snapshotProvider()
                        splitSession?.drawAndSubmit { canvas -> drawSplitFrame(canvas, snap) }
                        cameraSession?.drawAndSubmit { canvas -> drawCameraFrame(canvas, snap) }
                        if (karaokeSession != null && snap.karaokeBitmap != null && !snap.karaokeBitmap.isRecycled) {
                            sawKaraokeFrame = true
                            karaokeSession.drawAndSubmit { canvas ->
                                RecordingStyles.drawContainWithBackdrop(canvas, snap.karaokeBitmap, 0f, 0f, canvas.width.toFloat(), canvas.height.toFloat())
                            }
                        }
                        val elapsed = System.currentTimeMillis() - frameStart
                        val sleepMs = frameIntervalMs - elapsed
                        if (sleepMs > 2L) Thread.sleep(sleepMs)
                    }
                } finally {
                    splitSession?.finish()
                    cameraSession?.finish()
                    karaokeSession?.finish()
                    if (!sawKaraokeFrame) {
                        runCatching { karaokeVideoFile?.delete() }
                        karaokeVideoFile = null
                    }
                }
            }, "SingComfyDualVideoEncode").apply { start() }
        }
    }

    /** Stops any active recording and deletes in-progress temp files (safe to call on Activity/overlay disposal). */
    fun cancelRecording() {
        if (!recording.getAndSet(false)) return
        videoThread?.join(3000)
        videoThread = null
        runCatching { vocalOut?.flush(); vocalOut?.close() }
        vocalOut = null
        synchronized(backingLock) {
            runCatching { backingOut?.flush(); backingOut?.close() }
            backingOut = null
        }
        runCatching { splitVideoFile?.delete() }
        runCatching { cameraVideoFile?.delete() }
        runCatching { karaokeVideoFile?.delete() }
        runCatching { vocalFile?.delete() }
        runCatching { backingFile?.delete() }
        splitVideoFile = null
        cameraVideoFile = null
        karaokeVideoFile = null
        vocalFile = null
        backingFile = null
    }

    fun stopRecording(): RecordedTake? {
        if (!recording.getAndSet(false)) return null
        val durationMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(300L)
        // Do not expose an MP4 to Review until the muxer has written the index.
        videoThread?.join()
        videoThread = null

        runCatching { vocalOut?.flush(); vocalOut?.close() }
        vocalOut = null
        synchronized(backingLock) {
            runCatching { backingOut?.flush(); backingOut?.close() }
            backingOut = null
        }

        val split = splitVideoFile?.takeIf { it.exists() && it.length() > 0L }
        val cam = cameraVideoFile?.takeIf { it.exists() && it.length() > 0L }
        val kar = karaokeVideoFile?.takeIf { it.exists() && it.length() > 0L }
        val voc = vocalFile?.takeIf { hasVocalSignal && it.length() > 0L }
        val bak = backingFile?.takeIf { hasBackingSignal && it.length() > 0L }
        if (voc == null) vocalFile?.delete()
        if (bak == null) backingFile?.delete()

        if (split == null && cam == null && voc == null && bak == null) return null

        return RecordedTake(
            style = activeStyle,
            checkedGain = activeCheckedGain,
            splitVideoFile = split,
            cameraVideoFile = cam,
            karaokeVideoFile = kar,
            vocalPcmFile = voc,
            vocalSampleRate = MIC_SAMPLE_RATE,
            backingPcmFile = bak,
            backingSampleRate = backingSampleRate,
            backingChannels = backingChannels,
            durationMs = durationMs,
            listeningMode = activeListeningMode,
            songTitle = activeSongTitle,
            showWatermark = activeShowWatermark,
            preferCameraLayout = activePreferCameraLayout,
            initialLayout = activeInitialLayout,
            initialVisualizerStyle = activeVisualizerStyle,
            initialVinylStyle = activeVinylStyle,
            initialPalette = activePalette,
            initialPipCorner = activePipCorner,
            initialCardPos = activeCardPos,
            initialPipPos = activePipPos,
            initialBackdropFocus = activeBackdropFocus,
            initialAspect = activeAspect,
            initialCameraEffects = activeCameraEffects,
            initialBackdropUri = activeBackdropUri,
            initialBackdropType = activeBackdropType,
        )
    }

    private fun drawSplitFrame(canvas: Canvas, snap: FrameSnapshot) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(Color.parseColor("#130D1E"), Color.parseColor("#0C0A12"), Color.parseColor("#160D24")),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        bgPaint.shader = null

        val splitY = h * 0.44f
        if (snap.karaokeBitmap != null && !snap.karaokeBitmap.isRecycled) {
            drawContainWithBackdrop(canvas, snap.karaokeBitmap, 0f, 0f, w, splitY)
        } else {
            drawAudioTopStage(canvas, snap.artworkBitmap, snap.songTitle, w, splitY)
        }
        if (snap.cameraBitmap != null && !snap.cameraBitmap.isRecycled) {
            drawCover(canvas, snap.cameraBitmap, 0f, splitY, w, h - splitY, snap.mirrorCamera, bitmapPaint)
        }
        bgPaint.shader = LinearGradient(
            0f, splitY, w, splitY,
            intArrayOf(Color.argb(40, 255, 61, 139), Color.argb(195, 255, 61, 139), Color.argb(40, 139, 92, 246)),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, splitY - 2f, w, splitY + 2f, bgPaint)
        bgPaint.shader = null

        if (snap.showWatermark) {
            drawWatermark(canvas, w, snap.brandIcon)
        }
    }

    private fun drawCameraFrame(canvas: Canvas, snap: FrameSnapshot) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        canvas.drawColor(Color.parseColor("#0C0A12"))
        val rawCam = snap.rawCameraBitmap
        if (rawCam != null && !rawCam.isRecycled) {
            drawCover(canvas, rawCam, 0f, 0f, w, h, snap.mirrorCamera, bitmapPaint)
        }
        // Keep cameraVideoFile clean (no baked watermark) so Split/Card/PiP/Camera never double-stamp.
    }

    private fun drawContainWithBackdrop(canvas: Canvas, bmp: Bitmap, dx: Float, dy: Float, dw: Float, dh: Float) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        canvas.save()
        canvas.clipRect(dx, dy, dx + dw, dy + dh)

        // Fast downscale-upscale ambient blur
        blurCanvas.drawBitmap(bmp, null, Rect(0, 0, blurScratch.width, blurScratch.height), bitmapPaint)
        canvas.drawBitmap(blurScratch, null, RectF(dx - 12f, dy - 12f, dx + dw + 12f, dy + dh + 12f), bitmapPaint)
        bgPaint.color = Color.argb(132, 8, 7, 13)
        canvas.drawRect(dx, dy, dx + dw, dy + dh, bgPaint)

        val scale = min(dw / bw, dh / bh)
        val rw = bw * scale
        val rh = bh * scale
        val rx = dx + (dw - rw) * 0.5f
        val ry = dy + (dh - rh) * 0.5f
        canvas.drawBitmap(bmp, null, RectF(rx, ry, rx + rw, ry + rh), bitmapPaint)
        canvas.restore()
    }

    private fun drawAudioTopStage(canvas: Canvas, artwork: Bitmap?, title: String, w: Float, h: Float) {
        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        if (artwork != null && !artwork.isRecycled) {
            blurCanvas.drawBitmap(artwork, null, Rect(0, 0, blurScratch.width, blurScratch.height), bitmapPaint)
            canvas.drawBitmap(blurScratch, null, RectF(-12f, -12f, w + 12f, h + 12f), bitmapPaint)
            bgPaint.color = Color.argb(175, 14, 11, 22)
            canvas.drawRect(0f, 0f, w, h, bgPaint)
        }
        val artSize = min(w * 0.34f, h * 0.42f)
        val artLeft = (w - artSize) * 0.5f
        val artTop = h * 0.22f
        val artRect = RectF(artLeft, artTop, artLeft + artSize, artTop + artSize)
        if (artwork != null && !artwork.isRecycled) {
            canvas.save()
            val path = android.graphics.Path().apply { addRoundRect(artRect, 24f, 24f, android.graphics.Path.Direction.CW) }
            canvas.clipPath(path)
            drawCover(canvas, artwork, artRect.left, artRect.top, artRect.width(), artRect.height(), false, bitmapPaint)
            canvas.restore()
        } else {
            bgPaint.shader = LinearGradient(
                artRect.left, artRect.top, artRect.right, artRect.bottom,
                intArrayOf(Color.parseColor("#FF3D8B"), Color.parseColor("#8B5CF6")),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRoundRect(artRect, 28f, 28f, bgPaint)
            bgPaint.shader = null
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(120, 255, 61, 139)
        }
        canvas.drawRoundRect(artRect, 24f, 24f, borderPaint)

        val cleanTitle = title.trim().ifEmpty { "SingComfy Cover" }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            isFakeBoldText = true
            textSize = w * 0.042f
            textAlign = Paint.Align.CENTER
        }
        val maxChars = 34
        val displayTitle = if (cleanTitle.length > maxChars) cleanTitle.take(maxChars - 1) + "…" else cleanTitle
        canvas.drawText(displayTitle, w * 0.5f, artRect.bottom + w * 0.075f, titlePaint)
        canvas.restore()
    }
}
