package com.singcomfy.app.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.widget.Toast
import com.singcomfy.app.MainActivity
import com.singcomfy.app.R
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RecordingExport(
    val take: RecordedTake,
    val layout: RecorderLayout,
    val mix: MixSettings,
    val config: AudioOutputConfig,
    val icon: Bitmap?,
    val sharedFile: File?,
)

// The queue and the service run in the app process. Only the main thread changes ownership.
class RecordingExportService : Service() {
    companion object {
        private const val CHANNEL = "recording_exports"
        private const val PROGRESS = 401
        private const val CANCEL_SAVE = "com.singcomfy.app.CANCEL_SAVE"
        private val pending = ArrayDeque<RecordingExport>()

        internal fun enqueue(context: Context, job: RecordingExport) {
            val intent = Intent(context, RecordingExportService::class.java)
            job.config.backdropUri?.let { uri ->
                intent.clipData = ClipData.newRawUri("Recording backdrop", uri)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            checkNotNull(context.startForegroundService(intent))
            pending.addLast(job)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val returnToApp by lazy { activityIntent(Intent(this, MainActivity::class.java)) }
    private var running = false
    private var latestStart = 0
    private var currentSave: String? = null
    @Volatile private var cancelledSave: String? = null

    override fun onBind(intent: Intent?) = null

    private fun activityIntent(intent: Intent) =
        PendingIntent.getActivity(this, PROGRESS, intent, PendingIntent.FLAG_IMMUTABLE)

    private fun notice(title: String, text: String) = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_mic)
        .setContentTitle(title)
        .setContentText(text)
        .setContentIntent(returnToApp)
        .setOnlyAlertOnce(true)

    private fun progressNotice(id: String, title: String, percent: Int): Notification {
        val cancel = Intent(this, RecordingExportService::class.java)
            .setAction(CANCEL_SAVE).setIdentifier(id)
        val pendingCancel = PendingIntent.getService(this, PROGRESS, cancel, PendingIntent.FLAG_IMMUTABLE)
        return notice("Exporting recording · $percent%", title)
            .setOngoing(true).setProgress(100, percent, false)
            .addAction(Notification.Action.Builder(null, "Cancel this save", pendingCancel).build())
            .build()
    }

    private fun savedNotice(message: String, title: String, uri: Uri): Notification {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // PendingIntent identity ignores extras, including the chooser's nested send intent.
        val chooser = Intent.createChooser(send, "Share recording").setIdentifier(uri.toString())
        return notice(message, title)
            .setContentIntent(activityIntent(view))
            .addAction(Notification.Action.Builder(null, "Share", activityIntent(chooser)).build())
            .setAutoCancel(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        if (intent?.action == CANCEL_SAVE) {
            // A delayed tap on the previous notification must never cancel the next take.
            if (running && intent.identifier == currentSave) cancelledSave = currentSave
            if (!running) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Recording exports", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        startForeground(PROGRESS, notice("Exporting recording", "Preparing MP4").setOngoing(true).build(), type)
        running = true
        scope.launch {
            try {
                while (pending.isNotEmpty()) {
                    val job = pending.removeFirst()
                    val title = job.take.songTitle
                    val id = UUID.randomUUID().toString()
                    currentSave = id
                    notifications.notify(PROGRESS, progressNotice(id, title, 0))
                    val uri = try {
                        withContext(Dispatchers.IO) { save(job, id) }
                    } catch (cancelled: CancellationException) {
                        scope.ensureActive()
                        if (cancelledSave != id) throw cancelled
                        notifications.notify(402, notice("Save cancelled", title).setAutoCancel(true).build())
                        continue
                    } catch (error: Exception) {
                        android.util.Log.e("RecordingExport", "Could not save recording", error)
                        null
                    } finally {
                        currentSave = null
                        cancelledSave = null
                    }
                    val message = if (uri != null) "Saved to Movies/SingComfy" else "Could not save recording"
                    Toast.makeText(this@RecordingExportService, "$message · $title", Toast.LENGTH_LONG).show()
                    if (uri != null) {
                        notifications.notify(uri.toString(), 402, savedNotice(message, title, uri))
                    } else {
                        notifications.notify(402, notice(message, title).setAutoCancel(true).build())
                    }
                }
            } finally {
                running = false
                stopSelfResult(latestStart)
            }
        }
        return START_NOT_STICKY
    }

    private fun save(job: RecordingExport, id: String): Uri {
        fun checkActive() {
            scope.ensureActive()
            if (cancelledSave == id) throw CancellationException("Save cancelled")
        }
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SingComfy:RecordingExport")
        wakeLock.acquire(6 * 60 * 60 * 1000L)
        val existing = job.sharedFile?.takeIf { it.exists() }
        var output: File? = null
        try {
            val file = existing ?: RecordingCache(cacheDir).newExport()
            output = file
            if (existing == null) {
                var lastPercent = 0
                OutputVideoExporter.export(this, job.take, job.layout, job.mix, job.config, job.icon, file) { p ->
                    checkActive()
                    val percent = (p * 100).toInt().coerceIn(0, 99)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        notifications.notify(PROGRESS, progressNotice(id, job.take.songTitle, percent))
                    }
                }
            }
            checkActive()
            val uri = VideoRecorderEngine.saveMp4ToGallery(this, file, "${job.take.songTitle} - SingComfy", ::checkActive)
            job.take.cleanupTempFiles()
            return uri
        } finally {
            if (existing == null) output?.delete()
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        notifications.notify(402, notice("Export interrupted", "Android reached its background processing limit.").build())
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
