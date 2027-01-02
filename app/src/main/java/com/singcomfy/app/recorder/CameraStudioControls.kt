package com.singcomfy.app.recorder

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun CameraStudioControls(
    fx: CameraSettings,
    onPickBackground: () -> Unit,
    change: (CameraSettings) -> Unit,
) {
    @Composable fun amount(label: String, value: Float, set: (Float) -> CameraSettings) {
        Column {
            Text(label + " · " + (value * 100).roundToInt() + "%", style = MaterialTheme.typography.labelLarge)
            Slider(value = value, onValueChange = { change(set(it)) })
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CameraLook.entries.forEach { look ->
            FilterChip(fx.look == look, { change(fx.copy(look = look)) }, { Text(look.label) })
        }
    }
    if (fx.look != CameraLook.Original) amount("Filter strength", fx.strength) { fx.copy(strength = it) }
    amount("Fill light", fx.light) { fx.copy(light = it) }
    Text("Background", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CameraScene.entries.forEach { scene ->
            FilterChip(fx.scene == scene, { change(fx.copy(scene = scene)) }, { Text(scene.name) })
        }
    }
    if (fx.scene == CameraScene.Replace) {
        OutlinedButton(onClick = onPickBackground) {
            Text(if (fx.media == null) "Choose image or video" else "Change background")
        }
        if (fx.media == null) {
            Text("Using portrait bokeh until you choose a background.", style = MaterialTheme.typography.bodySmall)
        }
    }
    Text("Camera effects are included in Split and Selfie recordings.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = { change(CameraSettings()) }) { Text("Reset camera effects") }
}
