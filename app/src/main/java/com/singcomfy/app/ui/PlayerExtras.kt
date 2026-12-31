package com.singcomfy.app.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.dsp.AiStemSeparator
import com.singcomfy.app.dsp.StemJobState
import com.singcomfy.app.lyrics.LyricsStore
import com.singcomfy.app.lyrics.TrackLyrics
import com.singcomfy.app.player.PlayerHolder
import kotlinx.coroutines.launch
import java.io.IOException

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun AiStemCard(
    mediaId: String?,
    mediaUri: Uri?,
    trackTitle: String,
) {
    if (mediaId == null || mediaUri == null) return
    val scheme = mediaUri.scheme?.lowercase()
    if (scheme != "content" && scheme != "file") return

    val ctx = LocalContext.current
    val stems by AiStemSeparator.savedStems.collectAsState()
    val jobState by AiStemSeparator.jobState.collectAsState()
    val saved = stems[mediaId]
    var showDownload by remember(mediaId) { mutableStateOf(false) }
    var showRemove by remember { mutableStateOf(false) }
    var modelPresent by remember { mutableStateOf(AiStemSeparator.hasModelFile(ctx)) }
    LaunchedEffect(jobState is StemJobState.DownloadingModel) {
        modelPresent = AiStemSeparator.hasModelFile(ctx)
    }
    fun separate(allowDownload: Boolean) {
        AiStemSeparator.startSeparation(ctx, mediaId, mediaUri, allowDownload) {
            PlayerHolder.refreshActiveStem()
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/mp4"),
    ) { destUri ->
        if (destUri != null) {
            val ok = AiStemSeparator.exportStemToUri(ctx, mediaId, destUri)
            Toast.makeText(
                ctx,
                if (ok) "Exported instrumental (.m4a)" else "Could not export instrumental",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    LaunchedEffect(Unit) { AiStemSeparator.init(ctx) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Surface1,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Offline AI Vocal Separation", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        if (saved != null) {
                            "AI Stem Active (%.1f MB) · Vocal slider = 0-100%% guide-vocal fader".format(
                                saved.sizeBytes / 1_000_000.0,
                            )
                        } else {
                            "Create and save an instrumental on this device"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (saved != null) Color(0xFF6EE7B7) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            when (val job = jobState) {
                is StemJobState.DownloadingModel -> {
                    val dlMb = job.bytes / 1_000_000.0
                    val totalMb = job.totalBytes / 1_000_000.0
                    if (job.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { (job.bytes.toFloat() / job.totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = Pink,
                        )
                        Text(
                            "Downloading AI model (%.1f / %.1f MB)...".format(dlMb, totalMb),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Pink)
                        Text(
                            "Downloading AI model (%.1f MB)...".format(dlMb),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { AiStemSeparator.cancel() }) { Text("Cancel") }
                }

                is StemJobState.Separating -> {
                    LinearProgressIndicator(
                        progress = { job.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = Pink,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(job.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { AiStemSeparator.cancel() }) { Text("Cancel") }
                    }
                }

                else -> {
                    if (job is StemJobState.Error && job.mediaId == mediaId) {
                        Text(job.message, color = Color(0xFFFF6B6B), style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(4.dp))
                    }
                    if (saved != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AssistChip(
                                onClick = {
                                    val safe = trackTitle.replace(Regex("[\\\\/:*?\"<>|]+"), "_").ifBlank { "instrumental" }
                                    exportLauncher.launch("$safe (Instrumental).m4a")
                                },
                                label = { Text("Export Instrumental") },
                            )
                            AssistChip(
                                onClick = {
                                    val deleted = AiStemSeparator.deleteStem(ctx, mediaId)
                                    if (deleted) PlayerHolder.refreshActiveStem()
                                    Toast.makeText(
                                        ctx,
                                        if (deleted) "Deleted saved instrumental" else "Could not delete instrumental",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                label = { Text("Delete Stem") },
                            )
                        }
                    } else {
                        AssistChip(
                            onClick = {
                                if (modelPresent) separate(allowDownload = false) else showDownload = true
                            },
                            label = {
                                Text(if (modelPresent) "Separate vocals offline" else "Get AI model (67 MB)")
                            },
                        )
                    }
                    if (modelPresent) {
                        TextButton(onClick = { showRemove = true }) { Text("Remove AI model") }
                    }
                }
            }
        }
    }

    if (showDownload) {
        AlertDialog(
            onDismissRequest = { showDownload = false },
            title = { Text("Download the AI model?") },
            text = {
                Text(
                    "SingComfy will download the 67 MB UVR-MDX-NET Inst HQ 3 model by the " +
                        "Ultimate Vocal Remover team from Hugging Face, then separate this song on your device. " +
                        "The host receives your IP address and download request. Your audio stays on this device.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDownload = false
                    separate(allowDownload = true)
                }) { Text("Download and separate") }
            },
            dismissButton = { TextButton(onClick = { showDownload = false }) { Text("Cancel") } },
        )
    }
    if (showRemove) {
        AlertDialog(
            onDismissRequest = { showRemove = false },
            title = { Text("Remove the AI model?") },
            text = { Text("Your saved instrumentals will stay. To separate another song, download the model again.") },
            confirmButton = {
                TextButton(onClick = {
                    showRemove = false
                    if (AiStemSeparator.removeModel(ctx)) modelPresent = false
                    else Toast.makeText(ctx, "Could not remove the AI model", Toast.LENGTH_SHORT).show()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { showRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun LocalLyricsCard(
    mediaId: String?,
    mediaUri: Uri?,
    trackTitle: String,
    trackArtist: String,
    positionMs: Long,
    durationMs: Long,
    onSeekMs: (Long) -> Unit,
) {
    if (mediaId == null) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var lyrics by remember(mediaId) { mutableStateOf<TrackLyrics?>(null) }
    var loading by remember(mediaId) { mutableStateOf(true) }
    var fetchingOnline by remember(mediaId) { mutableStateOf(false) }
    var showSearch by remember(mediaId, trackTitle, trackArtist) { mutableStateOf(false) }
    var showPasteDialog by remember(mediaId) { mutableStateOf(false) }
    var pasteDraft by remember(mediaId) { mutableStateOf("") }

    fun changeLyrics(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (_: IOException) {
                Toast.makeText(ctx, "Could not update saved lyrics", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val listState = rememberLazyListState()

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { pickedUri ->
        if (pickedUri != null) {
            changeLyrics {
                val imported = LyricsStore.importFromUri(ctx, mediaId, pickedUri)
                if (imported != null) {
                    lyrics = imported
                    Toast.makeText(ctx, "Imported lyrics", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, "Could not read lyrics file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(mediaId, mediaUri) {
        loading = true
        lyrics = LyricsStore.load(ctx, mediaId, mediaUri)
        loading = false
    }

    val activeIdx = remember(lyrics, positionMs) {
        val cur = lyrics
        if (cur == null || !cur.synced) -1
        else LyricsStore.findActiveIndex(cur.lines, positionMs, cur.offsetMs)
    }

    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0) {
            runCatching { listState.animateScrollToItem((activeIdx - 1).coerceAtLeast(0)) }
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Surface1,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp)),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Lyrics", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    lyrics?.let { cur ->
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${if (cur.synced) "Synced" else "Plain"} · ${cur.source}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                lyrics?.takeIf { it.synced }?.let { cur ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "-0.5s",
                            fontSize = 11.sp,
                            color = Pink,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Surface2)
                                .clickable {
                                    val next = cur.offsetMs - 500L
                                    lyrics = cur.copy(offsetMs = next)
                                    scope.launch { LyricsStore.setOffset(ctx, mediaId, next) }
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                        Text(
                            "%+.1fs".format(cur.offsetMs / 1000.0),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp),
                        )
                        Text(
                            "+0.5s",
                            fontSize = 11.sp,
                            color = Pink,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Surface2)
                                .clickable {
                                    val next = cur.offsetMs + 500L
                                    lyrics = cur.copy(offsetMs = next)
                                    scope.launch { LyricsStore.setOffset(ctx, mediaId, next) }
                                }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(
                    onClick = {
                        pasteDraft = lyrics?.rawText.orEmpty()
                        showPasteDialog = true
                    },
                    label = { Text("Paste", fontSize = 12.sp) },
                )
                AssistChip(
                    onClick = { importLauncher.launch(arrayOf("text/*", "application/octet-stream")) },
                    label = { Text("Import .lrc", fontSize = 12.sp) },
                )
                AssistChip(
                    enabled = !fetchingOnline && trackTitle.isNotBlank(),
                    onClick = { showSearch = true },
                    label = { Text(if (fetchingOnline) "Searching..." else "LRCLIB", fontSize = 12.sp) },
                )
            }

            Spacer(Modifier.height(6.dp))
            val cur = lyrics
            when {
                loading -> Text("Loading lyrics...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                cur != null && cur.lines.isNotEmpty() -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 210.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(cur.lines) { idx, line ->
                            val isActive = idx == activeIdx
                            Text(
                                text = line.text,
                                fontSize = if (isActive) 15.sp else 13.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                                color = if (isActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isActive) Pink.copy(alpha = 0.16f) else Color.Transparent)
                                    .clickable(enabled = line.timeMs >= 0L) {
                                        onSeekMs((line.timeMs - cur.offsetMs).coerceAtLeast(0L))
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                else -> Text(
                    "No .lrc sidecar or embedded lyrics found. Paste Burmese/English lyrics, import .lrc, or try LRCLIB.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showSearch) {
        val seconds = (durationMs / 1000L).takeIf { it in 1L..3600L && trackArtist.isNotBlank() }
        val details = listOfNotNull(
            trackTitle.trim(),
            trackArtist.trim().takeIf { it.isNotEmpty() },
            seconds?.let { "$it s" },
        ).joinToString(" · ")
        AlertDialog(
            onDismissRequest = { showSearch = false },
            title = { Text("Search LRCLIB for lyrics?") },
            text = {
                Text(
                    "SingComfy will send these track details to LRCLIB for a lyrics search. " +
                        "Search terms may become public.\n\n$details\n\n" +
                        "A match replaces saved lyrics for this track on this device.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showSearch = false
                    fetchingOnline = true
                    scope.launch {
                        val message = try {
                            val found = LyricsStore.fetchLrclib(ctx, mediaId, trackTitle, trackArtist, durationMs)
                            if (found == null) "Not found on LRCLIB. Try Paste or Import .lrc."
                            else {
                                lyrics = found
                                "Saved lyrics from LRCLIB"
                            }
                        } catch (_: LyricsStore.LrcLibBusy) {
                            "LRCLIB is busy. Please try again later."
                        } catch (_: IOException) {
                            "Could not load or save lyrics from LRCLIB"
                        } finally {
                            fetchingOnline = false
                        }
                        Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Search and save") }
            },
            dismissButton = { TextButton(onClick = { showSearch = false }) { Text("Cancel") } },
        )
    }

    if (showPasteDialog) {
        AlertDialog(
            onDismissRequest = { showPasteDialog = false },
            title = { Text("Paste / Edit Lyrics") },
            text = {
                OutlinedTextField(
                    value = pasteDraft,
                    onValueChange = { pasteDraft = it },
                    placeholder = { Text("Paste .lrc timestamped or plain lyrics...") },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = pasteDraft.trim()
                    if (trimmed.isNotEmpty()) {
                        changeLyrics {
                            lyrics = LyricsStore.save(ctx, mediaId, trimmed, lyrics?.offsetMs)
                            showPasteDialog = false
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    if (lyrics != null && (lyrics?.source == "saved" || lyrics?.source == "lrclib")) {
                        TextButton(onClick = {
                            changeLyrics {
                                LyricsStore.clear(ctx, mediaId)
                                lyrics = LyricsStore.load(ctx, mediaId, mediaUri)
                                showPasteDialog = false
                            }
                        }) { Text("Clear") }
                    }
                    TextButton(onClick = { showPasteDialog = false }) { Text("Cancel") }
                }
            },
        )
    }
}
