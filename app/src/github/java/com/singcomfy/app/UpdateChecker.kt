package com.singcomfy.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.singcomfy.app.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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

/** Checks GitHub Releases for a newer SingComfy version (the app isn't on a store, so it updates itself this way). */
object UpdateChecker {
    private const val PREFS = "updates"
    private const val TIMESTAMP_FILE = "update_last_check.txt"
    private const val MIN_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private val throttleLock = Any()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var autoCheckJob: Job? = null
    private val _availableUpdate = MutableStateFlow<AppUpdate?>(null)
    val availableUpdate: StateFlow<AppUpdate?> = _availableUpdate.asStateFlow()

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
                val res = check(appCtx, force = false)
                if (res is UpdateCheckResult.Available) {
                    _availableUpdate.value = res.update
                }
            }
        }
    }

    fun clearAvailable() {
        _availableUpdate.value = null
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

    fun skip(context: Context, version: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("skipped", version).apply()
        if (_availableUpdate.value?.version == version) {
            _availableUpdate.value = null
        }
    }

    fun openExternalUrl(context: Context, url: String) {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(parsed.toString())).apply {
            if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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
