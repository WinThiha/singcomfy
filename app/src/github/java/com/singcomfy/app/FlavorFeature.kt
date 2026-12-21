package com.singcomfy.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.live.LiveFx
import com.singcomfy.app.live.LiveFxPrefs
import com.singcomfy.app.ui.LiveScreen
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@UnstableApi
object FlavorFeature {
    const val hasLiveFx = true
    const val hasUpdateChecker = true
    const val hasVideoLibraryPermission = true

    fun onAppCreate(app: Application) {
        // Never leave the phone's media volume muted if we crashed during Live FX.
        LiveFxPrefs.recoverAudio(app)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { LiveFxPrefs.recoverAudio(app) }
            previous?.uncaughtException(t, e)
        }
    }

    fun startAutoUpdateCheck(activity: Activity) {
        UpdateChecker.startAutoCheck(activity)
    }

    fun openExternalUrl(context: Context, url: String) {
        UpdateChecker.openExternalUrl(context, url)
    }

    fun stopLiveFxIfRunning(context: Context): Boolean {
        if (!FxState.liveRunning.value) return false
        LiveFx.stop(context)
        return true
    }

    @Composable
    fun LiveTabContent(onClose: () -> Unit = {}) {
        LiveScreen(onClose = onClose)
    }

    @Composable
    fun UpdateDialogHost(activity: Activity) {
        val state by UpdateChecker.state.collectAsState()
        val lifecycleOwner = LocalLifecycleOwner.current
        val waitingForInstallPermission = (state as? UpdateState.ReadyToInstall)?.waitingForInstallPermission == true
        // Register again if cache restoration finishes after the activity has already resumed.
        DisposableEffect(lifecycleOwner, activity, waitingForInstallPermission) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    UpdateChecker.refreshInstallPermission(activity)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        when (val current = state) {
            UpdateState.Idle -> Unit
            is UpdateState.Available -> if (current.dialogVisible) {
                val u = current.update
                AlertDialog(
                    onDismissRequest = { UpdateChecker.dismissDialog(activity) },
                    title = { Text("Update available: ${u.version}") },
                    text = {
                        Text(
                            ("A new version of SingComfy is on GitHub (you have ${BuildConfig.VERSION_NAME}).\n\n" + u.notes).trim(),
                            modifier = Modifier.verticalScroll(rememberScrollState())
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            if (u.apkUrl != null) {
                                UpdateChecker.startDownload(activity, u)
                            } else {
                                UpdateChecker.dismissDialog(activity)
                                UpdateChecker.openExternalUrl(activity, u.pageUrl)
                            }
                        }) { Text("Download") }
                    },
                    dismissButton = {
                        Row {
                            TextButton(onClick = { UpdateChecker.skip(activity, u.version) }) { Text("Skip") }
                            TextButton(onClick = { UpdateChecker.dismissDialog(activity) }) { Text("Later") }
                        }
                    }
                )
            }
            is UpdateState.Downloading -> {
                val downloadedMb = current.bytesDownloaded / 1_000_000.0
                AlertDialog(
                    onDismissRequest = UpdateChecker::cancelDownload,
                    title = { Text("Downloading ${current.update.version}") },
                    text = {
                        Column {
                            if (current.totalBytes > 0) {
                                val progress = (current.bytesDownloaded.toDouble() / current.totalBytes).toFloat().coerceIn(0f, 1f)
                                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                                Text("%.1f / %.1f MB (%d%%)".format(
                                    downloadedMb, current.totalBytes / 1_000_000.0, (progress * 100).roundToInt()
                                ))
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text("%.1f MB downloaded".format(downloadedMb))
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = UpdateChecker::cancelDownload) { Text("Cancel") }
                    }
                )
            }
            is UpdateState.ReadyToInstall -> if (current.dialogVisible) {
                AlertDialog(
                    onDismissRequest = { UpdateChecker.dismissDialog(activity) },
                    title = { Text("Update ${current.update.version} is ready") },
                    text = {
                        val message = if (activity.packageManager.canRequestPackageInstalls()) {
                            "The update is downloaded and ready to install."
                        } else {
                            "The update is downloaded. Allow SingComfy to install unknown apps in Android settings to continue."
                        }
                        Text(message)
                    },
                    confirmButton = {
                        TextButton(onClick = { UpdateChecker.installUpdate(activity) }) { Text("Install now") }
                    },
                    dismissButton = {
                        TextButton(onClick = { UpdateChecker.dismissDialog(activity) }) { Text("Later") }
                    }
                )
            }
            is UpdateState.Error -> AlertDialog(
                onDismissRequest = { UpdateChecker.dismissDialog(activity) },
                title = { Text("Update failed") },
                text = { Text(current.message) },
                confirmButton = {
                    current.update?.let { update ->
                        TextButton(onClick = { UpdateChecker.startDownload(activity, update) }) { Text("Retry") }
                    }
                },
                dismissButton = {
                    Row {
                        current.update?.let { update ->
                            TextButton(onClick = {
                                UpdateChecker.dismissDialog(activity)
                                UpdateChecker.openExternalUrl(activity, update.pageUrl)
                            }) { Text("Open on GitHub") }
                        }
                        TextButton(onClick = { UpdateChecker.dismissDialog(activity) }) { Text("Dismiss") }
                    }
                }
            )
        }
    }

    @Composable
    fun DonateMenuItem(onCloseMenu: () -> Unit) {}

    @Composable
    fun DonateDialogHost() {
    }

    @Composable
    fun AboutDialogExtra(onDismiss: () -> Unit) {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        val state by UpdateChecker.state.collectAsState()
        var checking by remember { mutableStateOf(false) }

        when (val current = state) {
            is UpdateState.ReadyToInstall -> TextButton(onClick = {
                onDismiss()
                UpdateChecker.reopenDialog()
            }) { Text("Install update (${current.update.version})") }
            is UpdateState.Downloading ->
                TextButton(onClick = onDismiss) { Text("Downloading update…") }
            else -> TextButton(enabled = !checking, onClick = {
                checking = true
                scope.launch {
                    try {
                        when (val res = UpdateChecker.check(ctx, force = true)) {
                            is UpdateCheckResult.Available -> {
                                onDismiss()
                                UpdateChecker.showAvailable(res.update)
                            }
                            UpdateCheckResult.UpToDate,
                            UpdateCheckResult.Skipped,
                            UpdateCheckResult.Throttled ->
                                Toast.makeText(ctx, "You have the latest version", Toast.LENGTH_SHORT).show()
                            is UpdateCheckResult.Failed ->
                                Toast.makeText(ctx, "Couldn't check for updates", Toast.LENGTH_SHORT).show()
                        }
                    } finally {
                        checking = false
                    }
                }
            }) { Text(if (checking) "Checking…" else "Check for updates") }
        }
    }
}
