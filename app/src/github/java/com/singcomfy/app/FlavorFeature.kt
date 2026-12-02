package com.singcomfy.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.live.LiveFxPrefs
import com.singcomfy.app.ui.DonateDialog
import com.singcomfy.app.ui.LiveScreen
import kotlinx.coroutines.launch

@UnstableApi
object FlavorFeature {
    const val hasLiveFx = true
    const val hasUpdateChecker = true
    const val hasVideoLibraryPermission = true
    private val showDonateDialog = mutableStateOf(false)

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

    @Composable
    fun LiveTabContent() {
        LiveScreen()
    }

    @Composable
    fun UpdateDialogHost(activity: Activity) {
        val availableUpdate by UpdateChecker.availableUpdate.collectAsState()
        availableUpdate?.let { u ->
            AlertDialog(
                onDismissRequest = { UpdateChecker.clearAvailable() },
                title = { Text("Update available: ${u.version}") },
                text = { Text(("A new version of SingComfy is on GitHub (you have ${BuildConfig.VERSION_NAME}).\n\n" + u.notes).trim()) },
                confirmButton = {
                    TextButton(onClick = {
                        UpdateChecker.clearAvailable()
                        UpdateChecker.openExternalUrl(activity, u.apkUrl ?: u.pageUrl)
                    }) { Text("Download") }
                },
                dismissButton = {
                    TextButton(onClick = { UpdateChecker.skip(activity, u.version) }) { Text("Skip this version") }
                }
            )
        }
    }

    @Composable
    fun DonateMenuItem(onCloseMenu: () -> Unit) {
        DropdownMenuItem(
            text = { Text("Support SingComfy") },
            onClick = {
                onCloseMenu()
                showDonateDialog.value = true
            },
        )
    }

    @Composable
    fun DonateDialogHost() {
        if (showDonateDialog.value) {
            DonateDialog(onDismiss = { showDonateDialog.value = false })
        }
    }

    fun openDonateDialog() {
        showDonateDialog.value = true
    }

    @Composable
    fun AboutDialogExtra(onDismiss: () -> Unit) {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var checking by remember { mutableStateOf(false) }
        var found by remember { mutableStateOf<AppUpdate?>(null) }

        TextButton(onClick = {
            onDismiss()
            showDonateDialog.value = true
        }) { Text("Support SingComfy") }

        TextButton(enabled = !checking, onClick = {
            checking = true
            scope.launch {
                try {
                    when (val res = UpdateChecker.check(ctx, force = true)) {
                        is UpdateCheckResult.Available -> found = res.update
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

        found?.let { u ->
            AlertDialog(
                onDismissRequest = { found = null },
                title = { Text("Update available: ${u.version}") },
                text = { Text(u.notes.ifBlank { "A new version is available on GitHub." }) },
                confirmButton = {
                    TextButton(onClick = {
                        found = null
                        onDismiss()
                        UpdateChecker.openExternalUrl(ctx, u.apkUrl ?: u.pageUrl)
                    }) { Text("Download") }
                },
                dismissButton = { TextButton(onClick = { found = null }) { Text("Later") } }
            )
        }
    }
}
