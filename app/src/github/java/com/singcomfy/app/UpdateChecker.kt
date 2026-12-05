package com.singcomfy.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.singcomfy.app.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class AppUpdate(val version: String, val pageUrl: String, val apkUrl: String?, val notes: String)

sealed interface UpdateCheckResult {
    data class Available(val update: AppUpdate) : UpdateCheckResult
    data object UpToDate : UpdateCheckResult
    data object Skipped : UpdateCheckResult
    data object Throttled : UpdateCheckResult
    data class Failed(val message: String) : UpdateCheckResult
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data class Available(val update: AppUpdate, val dialogVisible: Boolean = true) : UpdateState
    data class Downloading(val update: AppUpdate, val bytesDownloaded: Long, val totalBytes: Long) : UpdateState
    data class ReadyToInstall(
        val update: AppUpdate,
        val apkFile: File,
        val dialogVisible: Boolean = true,
        val waitingForInstallPermission: Boolean = false
    ) : UpdateState
    data class Error(val update: AppUpdate?, val message: String) : UpdateState
}

/** Checks GitHub Releases for a newer SingComfy version (the app isn't on a store, so it updates itself this way). */
object UpdateChecker {
    private const val PREFS = "updates"
    private const val PENDING_INSTALL_PERMISSION_VERSION = "pending_install_permission_version"
    private const val TIMESTAMP_FILE = "update_last_check.txt"
    private const val MIN_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private val throttleLock = Any()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var autoCheckJob: Job? = null
    private val downloadLock = Mutex()
    private var downloadJob: Job? = null
    private var downloadCall: Call? = null
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val repoParts = BuildConfig.GITHUB_REPO.split('/')
    private val repoOwner = repoParts.getOrElse(0) { "" }
    private val repoName = repoParts.getOrElse(1) { "" }

    private val httpsClient: OkHttpClient by lazy {
        Http.client.newBuilder()
            .followSslRedirects(false)
            .build()
    }

    private fun timestampFile(context: Context) = File(context.noBackupFilesDir, TIMESTAMP_FILE)

    private fun readLastCheckTimestamp(context: Context): Long {
        val f = timestampFile(context)
        if (!f.exists()) return 0L
        return runCatching { f.readText(Charsets.UTF_8).trim().toLong() }.getOrDefault(0L)
    }

    private fun writeLastCheckTimestamp(context: Context, now: Long): Boolean = runCatching {
        context.noBackupFilesDir.mkdirs()
        val target = timestampFile(context)
        val tmp = File(context.noBackupFilesDir, "$TIMESTAMP_FILE.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(now.toString().toByteArray(Charsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        true
    }.getOrDefault(false)

    private fun isSafeTag(rawTag: String): Boolean =
        rawTag.isNotBlank() &&
            rawTag != "." &&
            rawTag != ".." &&
            !rawTag.any { it == '/' || it == '\\' || it == '?' || it == '#' || it.isWhitespace() }

    private fun canonicalReleaseAssetUrl(raw: String, rawTag: String): String? {
        val u = raw.toHttpUrlOrNull() ?: return null
        if (!u.isHttps || !u.host.equals("github.com", ignoreCase = true) || u.port != 443) return null
        if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null) return null
        val segs = u.pathSegments
        if (segs.size != 6) return null
        if (!segs[0].equals(repoOwner, ignoreCase = true) || !segs[1].equals(repoName, ignoreCase = true)) return null
        if (segs[2] != "releases" || segs[3] != "download" || segs[4] != rawTag || segs[5] != "SingComfy.apk") return null
        return u.toString()
    }

    private fun canonicalReleasePageUrl(raw: String, rawTag: String): String {
        val u = raw.toHttpUrlOrNull()
        val valid = u != null &&
            u.isHttps &&
            u.host.equals("github.com", ignoreCase = true) &&
            u.port == 443 &&
            u.username.isEmpty() &&
            u.password.isEmpty() &&
            u.query == null &&
            u.fragment == null &&
            u.pathSegments.size == 5 &&
            u.pathSegments[0].equals(repoOwner, ignoreCase = true) &&
            u.pathSegments[1].equals(repoName, ignoreCase = true) &&
            u.pathSegments[2] == "releases" &&
            u.pathSegments[3] == "tag" &&
            u.pathSegments[4] == rawTag
        return if (valid) u!!.toString() else "https://github.com/${BuildConfig.GITHUB_REPO}/releases/latest"
    }

    fun startAutoCheck(context: Context) {
        val appCtx = context.applicationContext
        synchronized(this) {
            if (autoCheckJob?.isActive == true) return
            autoCheckJob = scope.launch {
                restoreCachedUpdate(appCtx)
                val res = check(appCtx, force = false)
                if (res is UpdateCheckResult.Available) {
                    synchronized(this@UpdateChecker) {
                        val canShow = when (val current = _state.value) {
                            UpdateState.Idle -> true
                            is UpdateState.ReadyToInstall -> !current.waitingForInstallPermission &&
                                isNewer(res.update.version, current.update.version)
                            else -> false
                        }
                        if (canShow && appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                                .getString("skipped", null) != res.update.version) {
                            _state.value = UpdateState.Available(res.update)
                        }
                    }
                }
            }
        }
    }

    private fun restoreCachedUpdate(context: Context) {
        if (!downloadLock.tryLock()) return
        try {
            var newestVersion = BuildConfig.VERSION_NAME
            var newestApk: File? = null
            File(context.cacheDir, "updates").listFiles()?.forEach { file ->
                if (!file.isFile || !file.name.startsWith("SingComfy-")) return@forEach
                if (file.name.endsWith(".apk.part")) {
                    file.delete()
                } else if (file.name.endsWith(".apk")) {
                    val version = file.name.removePrefix("SingComfy-").removeSuffix(".apk")
                    if (!isSafeTag(version) || !isNewer(version, BuildConfig.VERSION_NAME) ||
                        file.length() == 0L ||
                        runCatching { archivePackageName(context, file) }.getOrNull() != BuildConfig.APPLICATION_ID
                    ) {
                        file.delete()
                    } else if (isNewer(version, newestVersion)) {
                        newestVersion = version
                        newestApk = file
                    }
                }
            }
            synchronized(this) {
                if (_state.value != UpdateState.Idle) return
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val pendingVersion = prefs.getString(PENDING_INSTALL_PERMISSION_VERSION, null)
                val apk = newestApk
                if (pendingVersion != null && (apk == null || pendingVersion != newestVersion)) {
                    prefs.edit().remove(PENDING_INSTALL_PERMISSION_VERSION).apply()
                }
                if (apk == null) return
                val hasMetadata = prefs.getString("cached_version", null) == newestVersion
                val update = AppUpdate(
                    version = newestVersion,
                    pageUrl = (if (hasMetadata) prefs.getString("cached_page_url", null) else null)
                        ?: "https://github.com/${BuildConfig.GITHUB_REPO}/releases/latest",
                    apkUrl = if (hasMetadata) prefs.getString("cached_apk_url", null) else null,
                    notes = if (hasMetadata) prefs.getString("cached_notes", "").orEmpty() else ""
                )
                _state.value = UpdateState.ReadyToInstall(
                    update, apk, waitingForInstallPermission = pendingVersion == newestVersion
                )
            }
        } finally {
            downloadLock.unlock()
        }
    }

    @Synchronized
    fun showAvailable(update: AppUpdate) {
        when (val current = _state.value) {
            is UpdateState.Downloading -> Unit
            is UpdateState.ReadyToInstall -> {
                if (current.apkFile.isFile &&
                    (current.waitingForInstallPermission || !isNewer(update.version, current.update.version))
                ) {
                    _state.value = current.copy(dialogVisible = true)
                } else {
                    _state.value = UpdateState.Available(update)
                }
            }
            else -> _state.value = UpdateState.Available(update)
        }
    }

    @Synchronized
    fun dismissDialog(context: Context) {
        _state.value = when (val current = _state.value) {
            is UpdateState.Available -> current.copy(dialogVisible = false)
            is UpdateState.ReadyToInstall -> {
                clearPendingInstallPermission(context)
                current.copy(dialogVisible = false, waitingForInstallPermission = false)
            }
            is UpdateState.Error -> UpdateState.Idle
            else -> current
        }
    }

    @Synchronized
    fun reopenDialog() {
        _state.value = when (val current = _state.value) {
            is UpdateState.Available -> current.copy(dialogVisible = true)
            is UpdateState.ReadyToInstall -> current.copy(dialogVisible = true)
            else -> current
        }
    }

    @Synchronized
    fun startDownload(context: Context, update: AppUpdate) {
        val url = update.apkUrl?.toHttpUrlOrNull()
        val tag = url?.pathSegments?.getOrNull(4)
        if (url == null || tag == null || !isSafeTag(tag) || tag.removePrefix("v") != update.version ||
            canonicalReleaseAssetUrl(url.toString(), tag) == null
        ) {
            if (_state.value !is UpdateState.Downloading) {
                _state.value = UpdateState.Error(update, "Invalid GitHub APK download link.")
            }
            return
        }

        cancelDownload()
        val appCtx = context.applicationContext
        val call = httpsClient.newCall(Request.Builder().url(url).build())
        downloadCall = call
        _state.value = UpdateState.Downloading(update, 0, -1)
        val job = scope.launch {
            try {
                // A cancelled job cleans up its part file before a replacement opens the same path.
                downloadLock.withLock {
                    val dir = File(appCtx.cacheDir, "updates")
                    val apkFile = File(dir, "SingComfy-${update.version}.apk")
                    val partFile = File(dir, "${apkFile.name}.part")
                    try {
                        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't create the update directory.")
                        downloadApk(call, partFile) { bytesDownloaded, totalBytes ->
                            ensureActive()
                            publishDownloadState(call, UpdateState.Downloading(update, bytesDownloaded, totalBytes))
                        }
                        if (partFile.length() == 0L || archivePackageName(appCtx, partFile) != BuildConfig.APPLICATION_ID) {
                            throw IOException("The downloaded APK is invalid or belongs to another app.")
                        }
                        synchronized(this@UpdateChecker) {
                            ensureActive()
                            Files.move(
                                partFile.toPath(), apkFile.toPath(),
                                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
                            )
                            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                .putString("cached_version", update.version)
                                .putString("cached_page_url", update.pageUrl)
                                .putString("cached_apk_url", update.apkUrl)
                                .putString("cached_notes", update.notes)
                                .apply()
                            publishDownloadState(call, UpdateState.ReadyToInstall(update, apkFile))
                        }
                    } finally {
                        partFile.delete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                publishDownloadState(call, UpdateState.Error(update, e.message ?: "Couldn't download the update."))
            }
        }
        downloadJob = job
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                if (downloadCall === call) {
                    if (cause is CancellationException && _state.value is UpdateState.Downloading) {
                        _state.value = UpdateState.Available(update, dialogVisible = false)
                    }
                    downloadJob = null
                    downloadCall = null
                }
            }
        }
    }

    private fun downloadApk(call: Call, partFile: File, onProgress: (Long, Long) -> Unit) {
        call.execute().use { response ->
            if (!response.request.url.isHttps) throw IOException("The APK download must use HTTPS.")
            if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code}).")
            val body = response.body ?: throw IOException("The APK download was empty.")
            val totalBytes = body.contentLength()
            var bytesDownloaded = 0L
            var lastProgress = SystemClock.elapsedRealtime()
            onProgress(bytesDownloaded, totalBytes)
            body.byteStream().use { input ->
                partFile.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        bytesDownloaded += count
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastProgress >= 100L) {
                            onProgress(bytesDownloaded, totalBytes)
                            lastProgress = now
                        }
                    }
                }
            }
            onProgress(bytesDownloaded, totalBytes)
        }
    }

    @Suppress("DEPRECATION")
    private fun archivePackageName(context: Context, file: File): String? {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0))?.packageName
        } else {
            pm.getPackageArchiveInfo(file.absolutePath, 0)?.packageName
        }
    }

    @Synchronized
    private fun publishDownloadState(call: Call, next: UpdateState) {
        if (downloadCall === call && !call.isCanceled()) _state.value = next
    }

    @Synchronized
    fun cancelDownload() {
        downloadJob?.cancel()
        downloadCall?.cancel()
    }

    private fun clearPendingInstallPermission(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(PENDING_INSTALL_PERMISSION_VERSION)) {
            prefs.edit().remove(PENDING_INSTALL_PERMISSION_VERSION).commit()
        }
    }

    @Synchronized
    fun installUpdate(activity: Activity) {
        val current = _state.value as? UpdateState.ReadyToInstall ?: return
        if (!current.apkFile.isFile) {
            clearPendingInstallPermission(activity)
            _state.value = UpdateState.Error(current.update, "The downloaded APK is missing. Download the update again.")
            return
        }
        if (!activity.packageManager.canRequestPackageInstalls()) {
            // Persist the user's request before Settings can stop or restart the process.
            val saved = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(PENDING_INSTALL_PERMISSION_VERSION, current.update.version).commit()
            if (!saved) {
                clearPendingInstallPermission(activity)
                _state.value = current.copy(waitingForInstallPermission = false)
                Toast.makeText(activity, "Couldn't save the install request", Toast.LENGTH_SHORT).show()
                return
            }
            _state.value = current.copy(waitingForInstallPermission = true)
            try {
                activity.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                )
            } catch (_: ActivityNotFoundException) {
                clearPendingInstallPermission(activity)
                _state.value = current.copy(waitingForInstallPermission = false)
                Toast.makeText(activity, "Couldn't open Install unknown apps settings", Toast.LENGTH_SHORT).show()
            }
            return
        }

        clearPendingInstallPermission(activity)
        _state.value = current.copy(waitingForInstallPermission = false)
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.updateprovider", current.apkFile)
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No app found to install the update", Toast.LENGTH_SHORT).show()
        }
    }

    @Synchronized
    fun refreshInstallPermission(activity: Activity) {
        val current = _state.value as? UpdateState.ReadyToInstall ?: return
        if (current.waitingForInstallPermission && activity.packageManager.canRequestPackageInstalls()) {
            installUpdate(activity)
        }
    }

    suspend fun check(context: Context, force: Boolean = false): UpdateCheckResult = runInterruptible(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!force) {
            val reservationError = synchronized(throttleLock) {
                val now = System.currentTimeMillis()
                val last = readLastCheckTimestamp(context)
                val elapsed = now - last
                when {
                    last > 0L && elapsed in 0 until MIN_INTERVAL_MS -> UpdateCheckResult.Throttled
                    !writeLastCheckTimestamp(context, now) ->
                        UpdateCheckResult.Failed("Failed to save update check timestamp")
                    else -> null
                }
            }
            if (reservationError != null) return@runInterruptible reservationError
        }
        try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .build()
            httpsClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@runInterruptible UpdateCheckResult.Failed("HTTP ${resp.code}")
                }
                val bodyStr = resp.body?.string()
                    ?: return@runInterruptible UpdateCheckResult.Failed("Empty response")
                val json = JSONObject(bodyStr)
                val rawTag = json.optString("tag_name")
                if (!isSafeTag(rawTag)) {
                    return@runInterruptible UpdateCheckResult.Failed("Missing or invalid release tag")
                }
                val tag = rawTag.removePrefix("v")
                if (tag.isBlank()) {
                    return@runInterruptible UpdateCheckResult.Failed("Missing release tag")
                }
                if (!isNewer(tag, BuildConfig.VERSION_NAME)) {
                    return@runInterruptible UpdateCheckResult.UpToDate
                }
                if (!force && prefs.getString("skipped", null) == tag) {
                    return@runInterruptible UpdateCheckResult.Skipped
                }
                val assets = json.optJSONArray("assets")
                var apk: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name") == "SingComfy.apk") {
                            apk = canonicalReleaseAssetUrl(a.optString("browser_download_url"), rawTag)
                            break
                        }
                    }
                }
                val pageUrl = canonicalReleasePageUrl(json.optString("html_url"), rawTag)
                UpdateCheckResult.Available(
                    AppUpdate(tag, pageUrl, apk, json.optString("body").take(600))
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UpdateCheckResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    @Synchronized
    fun skip(context: Context, version: String) {
        clearPendingInstallPermission(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("skipped", version).apply()
        if ((_state.value as? UpdateState.Available)?.update?.version == version) {
            _state.value = UpdateState.Idle
        }
    }

    fun openExternalUrl(context: Context, url: String) {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(parsed.toString())).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser app found to open link", Toast.LENGTH_SHORT).show()
        }
    }

    /** Compares dotted version strings numerically, e.g. 1.10.0 > 1.9.3. */
    fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val a = parts(candidate); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
