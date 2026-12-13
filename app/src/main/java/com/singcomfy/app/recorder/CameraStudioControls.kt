package com.singcomfy.app.recorder

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun CameraStudioControls(fx: CameraSettings, change: (CameraSettings) -> Unit) {
    var fine by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) change(fx.copy(scene = CameraScene.Replace, media = uri))
    }
    @Composable fun amount(label: String, value: Float, set: (Float) -> CameraSettings) {
        Column {
            Text(label + " · " + (value * 100).roundToInt() + "%", style = MaterialTheme.typography.labelLarge)
            Slider(value = value, onValueChange = { change(set(it)) })
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CameraLook.entries.forEach { look ->
            FilterChip(fx.look == look, { change(fx.copy(look = look)) }, { Text(look.name) })
        }
    }
    if (fx.look != CameraLook.Original) amount("Filter strength", fx.strength) { fx.copy(strength = it) }
    amount("Beautify", fx.beauty) { fx.copy(beauty = it) }
    if (fx.beauty > 0) {
        TextButton(onClick = { fine = !fine }) { Text(if (fine) "Hide fine tuning" else "Fine-tune Beautify") }
        if (fine) {
            amount("Skin smoothing", fx.smooth) { fx.copy(smooth = it) }
            amount("Skin tone", fx.tone) { fx.copy(tone = it) }
            amount("Face lighting", fx.lighting) { fx.copy(lighting = it) }
            amount("Eye detail", fx.eyes) { fx.copy(eyes = it) }
            amount("Soft glow", fx.glow) { fx.copy(glow = it) }
        }
    }
    amount("Fill light", fx.light) { fx.copy(light = it) }
    Text("Background", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CameraScene.entries.forEach { scene ->
            FilterChip(fx.scene == scene, { change(fx.copy(scene = scene)) }, { Text(scene.name) })
        }
    }
    if (fx.scene == CameraScene.Replace) {
        OutlinedButton(onClick = { pick.launch(arrayOf("image/*", "video/*")) }) {
            Text(if (fx.media == null) "Choose image or video" else "Change background")
        }
        if (fx.media == null) Text("Using blur until you choose a background.")
    }
    Text("Camera effects are included in Split and Selfie recordings.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { change(CameraSettings()) }) { Text("Reset camera effects") }
}
