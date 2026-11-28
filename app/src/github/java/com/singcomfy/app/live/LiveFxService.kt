package com.singcomfy.app.live

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.BuildConfig
import com.singcomfy.app.MainActivity
import com.singcomfy.app.R
import com.singcomfy.app.dsp.DspChain
import com.singcomfy.app.dsp.FxState
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.pow

/** How the processed audio is played so that the original (muted) media stream stays silent. */
enum class OutputRoute(val label: String) {
    ACCESSIBILITY("Accessibility stream"),
    ALARM("Alarm stream"),
    MEDIA("Media stream (original not muted)"),
}

object LiveFx {
    val status = MutableStateFlow("Stopped")
    val route = MutableStateFlow<OutputRoute?>(null)
    /** Output level 0..1 controlled by the volume keys / overlay while Live FX runs. */
    val outputLevel = MutableStateFlow(0.7f)
    val overlayVisible = MutableStateFlow(false)
    /** True briefly after a volume-button press, so the bubble can show the level. */
    val volumeHud = MutableStateFlow(false)
    private val hudHandler = Handler(Looper.getMainLooper())
    private val hideHud = Runnable { volumeHud.value = false }
    const val VOLUME_STEPS = 15

    /** Volume buttons while Live FX runs: change the karaoke output level in 1/15 steps. */
    fun nudgeVolume(direction: Int) {
        val step = (outputLevel.value * VOLUME_STEPS).let { kotlin.math.round(it) } + direction
        outputLevel.value = (step / VOLUME_STEPS).coerceIn(0f, 1f)
        volumeHud.value = true
        hudHandler.removeCallbacks(hideHud)
        hudHandler.postDelayed(hideHud, 1500)
    }

    /** Whether volume buttons should be redirected to the karaoke output right now. */
    fun interceptsVolumeKeys(): Boolean =
        FxState.liveRunning.value && route.value != null && route.value != OutputRoute.MEDIA

    fun stop(context: Context) {
        context.startService(Intent(context, LiveFxService::class.java).setAction(LiveFxService.ACTION_STOP))
    }
}

@UnstableApi
class LiveFxService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_TOGGLE_OVERLAY = "overlay"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "live_fx"
        private const val NOTIF_ID = 42
        private const val REQ_OPEN = 100
        private const val REQ_STOP = 101
        private const val REQ_OVERLAY = 102
        private const val SR = 48000
        private const val TAG = "LiveFx"
        private const val MAX_EMPTY_WRITE_RETRIES = 20
        private const val MAX_TRANSIENT_READ_ERRORS = 3
    }

    private class Session(val id: Long) {
        val stopped = AtomicBoolean(false)
        val audioLock = Any()
        val resourcesReleased = AtomicBoolean(false)
        var projection: MediaProjection? = null
        var projectionCallback: MediaProjection.Callback? = null
        var record: AudioRecord? = null
        var track: AudioTrack? = null
        var worker: Thread? = null
        @Volatile var workerStarted = false
        var route: OutputRoute? = null
        var volumesModified = false
        var savedMusicMuted = false
        var savedOutStreamVol = -1
        var outStream = -1
        var volumeReceiver: BroadcastReceiver? = null
        var a11yDisconnectListener: (() -> Unit)? = null
    }

    private var activeSession: Session? = null
    private var retiringSession: Session? = null
    private var pendingStart: Pair<Int, Intent>? = null
    private var stopAfterRetire = false
    private var latestStartId = -1
    private var serviceDestroyed = false
    private var nextSessionId = 0L
    private lateinit var am: AudioManager
    private var overlay: OverlayController? = null
    private val main = Handler(Looper.getMainLooper())
    private val teardownExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "LiveFxTeardown") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        am = getSystemService(AUDIO_SERVICE) as AudioManager
        FxState.init(this)
    }

    private fun stopServiceScoped(startId: Int) {
        if (startId > 0 && stopSelfResult(startId)) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                pendingStart = null
                val active = activeSession
                if (active != null) {
                    shutdownSession(active, errorStatus = null, stopService = true)
                } else if (retiringSession != null) {
                    stopAfterRetire = true
                } else {
                    stopServiceScoped(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_OVERLAY -> {
                if (activeSession != null) {
                    toggleOverlay()
                } else if (retiringSession == null) {
                    stopServiceScoped(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (activeSession != null) return START_NOT_STICKY
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
                if (data == null) {
                    if (retiringSession == null) stopServiceScoped(startId)
                    return START_NOT_STICKY
                }
                if (retiringSession != null) {
                    try {
                        startAsForeground()
                    } catch (e: Throwable) {
                        Log.e(TAG, "foreground start failed during teardown", e)
                        LiveFx.status.value = "Error: ${e.message ?: e.javaClass.simpleName}"
                        stopAfterRetire = true
                        return START_NOT_STICKY
                    }
                    pendingStart = code to data
                    stopAfterRetire = false
                    LiveFx.status.value = "Starting…"
                    return START_NOT_STICKY
                }
                startSessionNow(code, data)
            }
        }
        return START_NOT_STICKY
    }

    private fun startSessionNow(code: Int, data: Intent) {
        val session = Session(++nextSessionId)
        activeSession = session
        try {
            startAsForeground()
            start(session, code, data)
        } catch (e: Throwable) {
            Log.e(TAG, "start failed", e)
            val msg = "Error: ${e.message ?: e.javaClass.simpleName}"
            shutdownSession(session, errorStatus = msg, stopService = true)
        }
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Live FX", NotificationManager.IMPORTANCE_LOW))
        val openIntent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_LIVE)
            .putExtra("tab", "live")
        val piFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, REQ_OPEN, openIntent, piFlags)
        val stop = PendingIntent.getService(this, REQ_STOP, Intent(this, LiveFxService::class.java).setAction(ACTION_STOP), piFlags)
        val ov = PendingIntent.getService(this, REQ_OVERLAY, Intent(this, LiveFxService::class.java).setAction(ACTION_TOGGLE_OVERLAY), piFlags)
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("SingComfy Live is on")
            .setContentText("Pitch & EQ applied to audio from other apps")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Controls", ov)
            .addAction(0, "Stop", stop)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else startForeground(NOTIF_ID, n)
    }

    private fun chooseRoute(): OutputRoute = when {
        VolumeA11yService.isActive(this) -> OutputRoute.ACCESSIBILITY
        else -> OutputRoute.ALARM
    }

    @SuppressLint("MissingPermission")
    private fun start(session: Session, code: Int, data: Intent) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("Microphone/recording permission missing")
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("Screen-capture permission denied")
        session.projection = proj
        val projCb = object : MediaProjection.Callback() {
            override fun onStop() {
                main.post {
                    if (activeSession?.id == session.id) shutdownSession(session, errorStatus = null, stopService = true)
                }
            }
        }
        session.projectionCallback = projCb
        proj.registerCallback(projCb, main)

        val forced = LiveFxPrefs.forcedRoute(this)
        if (forced == OutputRoute.ACCESSIBILITY && !VolumeA11yService.isActive(this)) {
            throw IllegalStateException("Accessibility route selected, but \"SingComfy audio output\" is not active")
        }
        val route = forced ?: chooseRoute()
        session.route = route

        val captureCfg = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val inFormat = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val minIn = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(SR / 10 * 4)
        val record = AudioRecord.Builder()
            .setAudioFormat(inFormat)
            .setBufferSizeInBytes(maxOf(minIn * 2, SR / 10 * 4))
            .setAudioPlaybackCaptureConfig(captureCfg)
            .build()
        session.record = record
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException("Audio capture failed to initialize")
        }

        val usage = when (route) {
            OutputRoute.ACCESSIBILITY -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
            OutputRoute.ALARM -> AudioAttributes.USAGE_ALARM
            OutputRoute.MEDIA -> AudioAttributes.USAGE_MEDIA
        }
        val outStream = when (route) {
            OutputRoute.ACCESSIBILITY -> AudioManager.STREAM_ACCESSIBILITY
            OutputRoute.ALARM -> AudioManager.STREAM_ALARM
            OutputRoute.MEDIA -> AudioManager.STREAM_MUSIC
        }
        session.outStream = outStream

        val outFormat = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val minOut = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(SR / 20 * 4)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_SYSTEM)
                    .build()
            )
            .setAudioFormat(outFormat)
            .setBufferSizeInBytes(maxOf(minOut * 2, SR / 20 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        session.track = t
        if (t.state != AudioTrack.STATE_INITIALIZED) {
            throw IllegalStateException("Audio output failed to initialize")
        }

        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("Audio capture failed to start")
        }
        t.play()
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
            throw IllegalStateException("Audio output failed to start")
        }

        setupVolumes(session, route)

        if (route == OutputRoute.ACCESSIBILITY) {
            val disc: () -> Unit = {
                main.post {
                    if (activeSession?.id == session.id) {
                        shutdownSession(session, errorStatus = "Error: \"SingComfy audio output\" turned off", stopService = true)
                    }
                }
            }
            session.a11yDisconnectListener = disc
            VolumeA11yService.onDisconnected = disc
        }

        LiveFx.route.value = route
        FxState.liveRunning.value = true
        LiveFx.status.value = "Running"

        val w = Thread({
            try {
                loop(session, record, t)
            } catch (e: Throwable) {
                if (!session.stopped.get()) {
                    Log.e(TAG, "audio loop crashed", e)
                    val msg = "Error: ${e.message ?: e.javaClass.simpleName}"
                    main.post {
                        if (activeSession?.id == session.id) {
                            shutdownSession(session, errorStatus = msg, stopService = true)
                        }
                    }
                }
            } finally {
                releaseAudio(session)
            }
        }, "LiveFx-${session.id}").apply {
            priority = Thread.MAX_PRIORITY
        }
        w.start()
        session.worker = w
        session.workerStarted = true
        if (Settings.canDrawOverlays(this)) showOverlay()
    }

    private fun levelFromMusicIndex(idx: Int): Float {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (idx.toFloat() / max).coerceIn(0f, 1f)
    }

    /** Perceptual curve: 0..1 slider -> linear gain (about 45 dB range). */
    private fun levelToGain(level: Float): Float = if (level <= 0f) 0f else 10f.pow((level - 1f) * 45f / 20f)

    private fun setupVolumes(session: Session, route: OutputRoute) {
        if (LiveFxPrefs.hasPendingRecovery(this)) {
            LiveFxPrefs.recoverAudio(this)
        }
        if (route == OutputRoute.MEDIA) {
            LiveFx.outputLevel.value = 1f
            return
        }
        if (LiveFxPrefs.hasPendingRecovery(this)) {
            throw IllegalStateException("Previous audio state has not been restored yet")
        }

        val musicIdx = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        LiveFx.outputLevel.value = levelFromMusicIndex(if (musicIdx == 0) am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2 else musicIdx)
        session.savedMusicMuted = am.isStreamMute(AudioManager.STREAM_MUSIC)

        val needUnmute = !session.savedMusicMuted
        session.savedOutStreamVol = -1

        if (!LiveFxPrefs.saveRecovery(this, needUnmute, -1, -1)) {
            throw IllegalStateException("Failed to persist audio recovery state")
        }
        session.volumesModified = true
        muteMusic()

        // Volume keys normally change (and un-mute) the media stream. Turn that into our output level.
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (session.stopped.get() || activeSession?.id != session.id) return
                val stream = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
                if (stream != AudioManager.STREAM_MUSIC && stream != -1) return
                if (i.action == "android.media.VOLUME_CHANGED_ACTION" && stream == AudioManager.STREAM_MUSIC) {
                    val idx = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                    val prev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
                    if (BuildConfig.DEBUG) Log.d(TAG, "media volume $prev -> $idx")
                    if (idx > 0 && idx != prev) LiveFx.outputLevel.value = levelFromMusicIndex(idx)
                }
                if (!am.isStreamMute(AudioManager.STREAM_MUSIC)) muteMusic()
            }
        }
        session.volumeReceiver = r
        val f = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
        }
        ContextCompat.registerReceiver(this, r, f, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun muteMusic() {
        try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        } catch (e: Exception) { Log.w(TAG, "mute", e) }
    }

    private fun restoreVolumes(session: Session) {
        if (session.route == OutputRoute.MEDIA) return
        LiveFxPrefs.restoreFrom(this, !session.savedMusicMuted, -1, -1)
        session.savedOutStreamVol = -1
    }

    private fun writeAll(t: AudioTrack, buf: ShortArray, count: Int, session: Session) {
        var written = 0
        var zeroWrites = 0
        while (written < count && !session.stopped.get()) {
            val w = t.write(buf, written, count - written, AudioTrack.WRITE_BLOCKING)
            when {
                w > 0 -> {
                    written += w
                    zeroWrites = 0
                }
                w == 0 -> {
                    if (++zeroWrites >= MAX_EMPTY_WRITE_RETRIES) throw IllegalStateException("Audio output stalled")
                    Thread.sleep(2)
                }
                else -> {
                    if (session.stopped.get()) return
                    throw IllegalStateException("Audio output failed ($w)")
                }
            }
        }
    }

    private fun loop(session: Session, record: AudioRecord, t: AudioTrack) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val frames = SR / 100 // 10 ms
        val inBytes = ByteArray(frames * 4)
        val inBuf = ByteBuffer.allocateDirect(frames * 4 * 2).order(ByteOrder.LITTLE_ENDIAN)
        var floats = FloatArray(frames * 2 * 4)
        var shorts = ShortArray(frames * 2 * 4)
        val chain = DspChain().apply { configure(SR, 2) }
        val sonic = SonicAudioProcessor()
        val fmt = AudioProcessor.AudioFormat(SR, 2, C.ENCODING_PCM_16BIT)
        var sonicPitch = 1f
        var sonicOn = false
        var lastGain = -1f
        var peak = 0f
        var blocks = 0
        var readErrors = 0

        try {
            // Small pre-roll of silence to absorb capture jitter.
            val preroll = ShortArray(SR / 50 * 2)
            writeAll(t, preroll, preroll.size, session)

            while (!session.stopped.get()) {
                val n = record.read(inBytes, 0, inBytes.size, AudioRecord.READ_BLOCKING)
                if (n < 0) {
                    if (session.stopped.get()) break
                    if (n == AudioRecord.ERROR_DEAD_OBJECT || n == AudioRecord.ERROR_INVALID_OPERATION || n == AudioRecord.ERROR_BAD_VALUE) {
                        throw IllegalStateException("Audio capture failed ($n)")
                    }
                    if (++readErrors >= MAX_TRANSIENT_READ_ERRORS) {
                        throw IllegalStateException("Audio capture failed ($n)")
                    }
                    Thread.sleep(5)
                    continue
                }
                if (n == 0) continue
                readErrors = 0

                val p = FxState.current
                val ratio = p.pitchRatio
                if (abs(ratio - sonicPitch) > 1e-4f) {
                    sonicPitch = ratio
                    sonic.setPitch(ratio)
                    sonic.configure(fmt)
                    sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)
                    sonicOn = sonic.isActive
                }

                val gain = levelToGain(LiveFx.outputLevel.value)
                if (gain != lastGain) { t.setVolume(gain); lastGain = gain }

                var outCount: Int // in samples (shorts)
                if (sonicOn) {
                    inBuf.clear(); inBuf.put(inBytes, 0, n); inBuf.flip()
                    sonic.queueInput(inBuf)
                    val out = sonic.output.order(ByteOrder.LITTLE_ENDIAN)
                    outCount = out.remaining() / 2
                    if (outCount == 0) continue
                    if (floats.size < outCount) { floats = FloatArray(outCount * 2); shorts = ShortArray(outCount * 2) }
                    val base = out.position()
                    for (i in 0 until outCount) floats[i] = out.getShort(base + (i shl 1)) / 32768f
                    out.position(base + (outCount shl 1))
                } else {
                    outCount = n / 2
                    if (floats.size < outCount) { floats = FloatArray(outCount * 2); shorts = ShortArray(outCount * 2) }
                    for (i in 0 until outCount) {
                        val lo = inBytes[i * 2].toInt() and 0xff
                        val hi = inBytes[i * 2 + 1].toInt()
                        floats[i] = ((hi shl 8) or lo).toShort() / 32768f
                    }
                }

                chain.process(floats, outCount / 2, p)
                if (BuildConfig.DEBUG) {
                    for (i in 0 until outCount) { val a = abs(floats[i]); if (a > peak) peak = a }
                    if (++blocks % 300 == 0) {
                        val pPeak = peak
                        val pPitch = sonicPitch
                        val pUnderruns = t.underrunCount
                        peak = 0f
                        main.post { Log.d(TAG, "level peak=%.3f pitch=%.2f underruns=%d".format(pPeak, pPitch, pUnderruns)) }
                    }
                }
                for (i in 0 until outCount) shorts[i] = (floats[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                writeAll(t, shorts, outCount, session)
            }
        } finally {
            runCatching { sonic.reset() }
        }
    }

    private fun unblockAudio(session: Session) {
        synchronized(session.audioLock) {
            if (session.resourcesReleased.get()) return
            session.record?.let { r -> runCatching { r.stop() } }
            session.track?.let { t ->
                runCatching { t.pause() }
                runCatching { t.flush() }
                runCatching { t.stop() }
            }
        }
    }

    private fun releaseAudio(session: Session) {
        synchronized(session.audioLock) {
            if (!session.resourcesReleased.compareAndSet(false, true)) return
            session.record?.let { r ->
                runCatching { r.stop() }
                runCatching { r.release() }
            }
            session.record = null
            session.track?.let { t ->
                runCatching { t.stop() }
                runCatching { t.release() }
            }
            session.track = null
        }
    }

    private fun showOverlay() {
        if (overlay == null) overlay = OverlayController(this)
        LiveFx.overlayVisible.value = overlay?.show() == true
    }

    private fun toggleOverlay() {
        if (overlay?.isShowing == true) {
            overlay?.hide(); LiveFx.overlayVisible.value = false
        } else if (Settings.canDrawOverlays(this)) {
            showOverlay()
        } else {
            LiveFx.overlayVisible.value = false
        }
    }

    private fun shutdownSession(session: Session, errorStatus: String?, stopService: Boolean) {
        if (!session.stopped.compareAndSet(false, true)) return
        if (activeSession?.id == session.id) activeSession = null
        if (VolumeA11yService.onDisconnected === session.a11yDisconnectListener) {
            VolumeA11yService.onDisconnected = null
        }

        session.volumeReceiver?.let { runCatching { unregisterReceiver(it) } }
        session.volumeReceiver = null
        if (session.volumesModified) {
            restoreVolumes(session)
            session.volumesModified = false
        }

        val cb = session.projectionCallback
        val proj = session.projection
        session.projectionCallback = null
        session.projection = null
        if (proj != null) {
            if (cb != null) runCatching { proj.unregisterCallback(cb) }
            runCatching { proj.stop() }
        }

        overlay?.destroy(); overlay = null
        LiveFx.overlayVisible.value = false
        FxState.liveRunning.value = false
        LiveFx.route.value = null
        if (errorStatus != null) {
            LiveFx.status.value = errorStatus
        } else if (!LiveFx.status.value.startsWith("Error")) {
            LiveFx.status.value = "Stopped"
        }

        retiringSession = session
        if (stopService) stopAfterRetire = true
        val cleanup = Runnable {
            unblockAudio(session)
            if (session.workerStarted) {
                val w = session.worker
                runCatching { w?.join(2000) }
                if (w?.isAlive == true) {
                    main.post {
                        if (retiringSession?.id == session.id) {
                            val hadPending = pendingStart != null
                            pendingStart = null
                            if (activeSession == null && !serviceDestroyed) {
                                stopAfterRetire = true
                            }
                            if (hadPending || !LiveFx.status.value.startsWith("Error")) {
                                LiveFx.status.value = "Error: Previous audio session is still stopping"
                            }
                        }
                    }
                    while (w.isAlive) {
                        unblockAudio(session)
                        runCatching { w.join(1000) }
                    }
                }
                releaseAudio(session)
            } else {
                releaseAudio(session)
            }
            main.post {
                if (retiringSession?.id == session.id) retiringSession = null
                if (serviceDestroyed) return@post
                val next = pendingStart
                if (next != null && activeSession == null && retiringSession == null) {
                    pendingStart = null
                    stopAfterRetire = false
                    startSessionNow(next.first, next.second)
                } else if (stopAfterRetire && activeSession == null && retiringSession == null) {
                    stopAfterRetire = false
                    stopServiceScoped(latestStartId)
                }
            }
        }
        try {
            teardownExecutor.execute(cleanup)
        } catch (_: RejectedExecutionException) {
            Thread(cleanup, "LiveFxTeardownFallback").apply { isDaemon = true }.start()
        }
    }

    override fun onDestroy() {
        serviceDestroyed = true
        pendingStart = null
        activeSession?.let { shutdownSession(it, errorStatus = null, stopService = false) }
        teardownExecutor.shutdown()
        super.onDestroy()
    }
}

object LiveFxPrefs {
    private const val RECOVERY_FILE = "live_audio_recovery.properties"

    private fun p(c: Context) = c.getSharedPreferences("live", Context.MODE_PRIVATE)
    private fun recoveryFile(c: Context) = File(c.noBackupFilesDir, RECOVERY_FILE)
    private fun recoveryTempFile(c: Context) = File(c.noBackupFilesDir, "$RECOVERY_FILE.tmp")

    fun hasPendingRecovery(c: Context): Boolean = recoveryFile(c).exists()

    fun saveRecovery(c: Context, needUnmuteMusic: Boolean, outStream: Int, outVol: Int): Boolean {
        val hasStream = outStream >= 0 && outVol >= 0
        val target = recoveryFile(c)
        if (!needUnmuteMusic && !hasStream) {
            return (!target.exists() || target.delete())
        }
        return runCatching {
            c.noBackupFilesDir.mkdirs()
            val tmp = recoveryTempFile(c)
            val props = Properties().apply {
                setProperty("needUnmuteMusic", needUnmuteMusic.toString())
                setProperty("outStream", (if (hasStream) outStream else -1).toString())
                setProperty("outVol", (if (hasStream) outVol else -1).toString())
            }
            FileOutputStream(tmp).use { fos ->
                props.store(fos, null)
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        }.getOrElse { e ->
            Log.w("LiveFxPrefs", "saveRecovery failed", e)
            false
        }
    }

    fun restoreFrom(c: Context, needUnmuteMusic: Boolean, outStream: Int, outVol: Int): Boolean {
        val am = c.getSystemService(AudioManager::class.java)
        var remUnmute = needUnmuteMusic
        if (needUnmuteMusic) {
            runCatching {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }.onSuccess { remUnmute = false }.onFailure { Log.w("LiveFxPrefs", "restore unmute failed", it) }
        }
        var remStream = if (outStream >= 0 && outVol >= 0) outStream else -1
        var remVol = if (outStream >= 0 && outVol >= 0) outVol else -1
        if (remStream >= 0 && remVol >= 0) {
            runCatching {
                am.setStreamVolume(remStream, remVol, 0)
            }.onSuccess {
                remStream = -1
                remVol = -1
            }.onFailure { Log.w("LiveFxPrefs", "restore stream vol failed", it) }
        }
        saveRecovery(c, remUnmute, remStream, remVol)
        return !remUnmute && remStream < 0
    }

    /** If the app died while Live FX had the media stream muted, put the volumes back. */
    fun recoverAudio(c: Context) {
        val f = recoveryFile(c)
        if (f.exists()) {
            runCatching {
                val props = Properties()
                FileInputStream(f).use { props.load(it) }
                val needUnmute = props.getProperty("needUnmuteMusic")?.toBooleanStrictOrNull() ?: false
                val os = props.getProperty("outStream")?.toIntOrNull() ?: -1
                val ov = props.getProperty("outVol")?.toIntOrNull() ?: -1
                restoreFrom(c, needUnmute, os, ov)
            }.onFailure { Log.w("LiveFxPrefs", "recoverAudio file failed", it) }
        }

        // Remove legacy transient keys from backed-up live.xml without applying unverified volume state.
        val prefs = p(c)
        val legacyKeys = arrayOf("mutedByUs", "musicWasMuted", "outStream", "outVol")
        if (legacyKeys.any { prefs.contains(it) }) {
            prefs.edit().apply { legacyKeys.forEach { remove(it) } }.commit()
        }
    }

    fun forcedRoute(c: Context): OutputRoute? = p(c).getString("route", null)?.let { runCatching { OutputRoute.valueOf(it) }.getOrNull() }
    fun setForcedRoute(c: Context, r: OutputRoute?) = p(c).edit().putString("route", r?.name).apply()
}
