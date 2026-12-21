package com.singcomfy.app

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object FlavorFeature {
    const val hasLiveFx = false
    const val hasUpdateChecker = false
    const val hasVideoLibraryPermission = false

    fun onAppCreate(app: Application) {}

    fun startAutoUpdateCheck(activity: Activity) {}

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

    fun stopLiveFxIfRunning(context: Context): Boolean = false

    @Composable
    fun LiveTabContent(onClose: () -> Unit = {}) {}

    @Composable
    fun UpdateDialogHost(activity: Activity) {}

    @Composable
    fun DonateMenuItem(onCloseMenu: () -> Unit) {}

    @Composable
    fun DonateDialogHost() {}

    @Composable
    fun AboutDialogExtra(onDismiss: () -> Unit) {}
}
