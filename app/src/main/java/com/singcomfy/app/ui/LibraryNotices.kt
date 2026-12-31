package com.singcomfy.app.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LibraryNotices() {
    var selected by remember { mutableStateOf<String?>(null) }
    TextButton(onClick = { selected = "MediaPipe" }) { Text("Camera and AI licenses") }
    val library = selected ?: return
    val assets = LocalContext.current.assets
    val other = if (library == "MediaPipe") "ONNX-Runtime" else "MediaPipe"
    key(library) {
        val sections by produceState<List<String>>(emptyList()) {
            value = withContext(Dispatchers.IO) {
                assets.open("notices/$library.txt").bufferedReader().useLines { lines ->
                    lines.chunked(24) { it.joinToString("\n") }.toList()
                }
            }
        }
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(library.replace('-', ' ')) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(sections) { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            dismissButton = {
                TextButton(onClick = { selected = other }) { Text(other.replace('-', ' ')) }
            },
            confirmButton = {
                TextButton(onClick = { selected = null }) { Text("Close") }
            },
        )
    }
}
