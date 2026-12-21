package com.singcomfy.app.ui

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.dsp.LocalBookmark
import com.singcomfy.app.dsp.SongFxMemory
import com.singcomfy.app.dsp.SongMemoryStore
import com.singcomfy.app.dsp.WebBookmark
import com.singcomfy.app.player.LocalItem
import com.singcomfy.app.player.PlayerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

private data class SavedRecording(
    val uri: Uri,
    val title: String,
    val durationMs: Long,
    val dateAddedSec: Long,
    val sizeBytes: Long,
)

private fun querySingComfyRecordings(context: Context): List<SavedRecording> {
    val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val proj = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.DATE_ADDED,
        MediaStore.Video.Media.SIZE,
    )
    val relPath = "${Environment.DIRECTORY_MOVIES}/SingComfy%"
    val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
    val out = ArrayList<SavedRecording>()
    context.contentResolver.query(
        collection,
        proj,
        selection,
        arrayOf(relPath),
        "${MediaStore.Video.Media.DATE_ADDED} DESC",
    )?.use { c ->
        while (c.moveToNext()) {
            val id = c.getLong(0)
            val rawName = c.getString(1) ?: "SingComfy Cover"
            val title = rawName.substringBeforeLast('.').ifBlank { rawName }
            out += SavedRecording(
                uri = ContentUris.withAppendedId(collection, id),
                title = title,
                durationMs = c.getLong(2).coerceAtLeast(0L),
                dateAddedSec = c.getLong(3).coerceAtLeast(0L),
                sizeBytes = c.getLong(4).coerceAtLeast(0L),
            )
        }
    }
    return out
}

private fun fmtRecDuration(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(s / 60, s % 60)
}

private fun fmtFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) "%.1f MB".format(mb) else "${(bytes / 1024L).coerceAtLeast(1L)} KB"
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun SongbookScreen(
    onOpenWeb: (url: String) -> Unit,
    onPlayLocal: () -> Unit,
    onRecordLocal: (title: String) -> Unit,
    hasLiveFx: Boolean = false,
    onGoLive: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var showRecordings by rememberSaveable { mutableStateOf(false) }
    var recordings by remember { mutableStateOf<List<SavedRecording>?>(null) }
    var refreshGen by remember { mutableIntStateOf(0) }
    var showOverflow by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SavedRecording?>(null) }

    val webBookmarks by SongMemoryStore.bookmarks.collectAsState()
    val localBookmarks by SongMemoryStore.localBookmarks.collectAsState()
    val memories by SongMemoryStore.memoriesFlow.collectAsState()
    val savedCount = webBookmarks.size + localBookmarks.size

    val deleteConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            refreshGen++
            Toast.makeText(ctx, "Recording deleted", Toast.LENGTH_SHORT).show()
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refreshGen++
        }
    }

    LaunchedEffect(refreshGen) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { querySingComfyRecordings(ctx) }.getOrDefault(emptyList())
        }
        recordings = loaded
    }

    fun deleteRecording(rec: SavedRecording) {
        try {
            val deleted = ctx.contentResolver.delete(rec.uri, null, null)
            if (deleted > 0) {
                Toast.makeText(ctx, "Recording deleted", Toast.LENGTH_SHORT).show()
                refreshGen++
            } else {
                Toast.makeText(ctx, "Could not delete recording", Toast.LENGTH_SHORT).show()
            }
        } catch (sec: RecoverableSecurityException) {
            deleteConsentLauncher.launch(IntentSenderRequest.Builder(sec.userAction.actionIntent.intentSender).build())
        } catch (_: Throwable) {
            Toast.makeText(ctx, "Could not delete recording", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareRecording(rec: SavedRecording) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, rec.uri)
            putExtra(Intent.EXTRA_SUBJECT, rec.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { ctx.startActivity(Intent.createChooser(intent, "Share cover")) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // ---- Header
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Songbook", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = Pink)
                Text(
                    "Saved songs, key memories & your covers",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (showRecordings) {
                IconButton(onClick = { refreshGen++ }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh recordings")
                }
            }
            if (hasLiveFx) {
                Box {
                    IconButton(onClick = { showOverflow = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "More options")
                    }
                    DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.GraphicEq, null, tint = Pink, modifier = Modifier.size(18.dp)) },
                            text = { Text("Live FX (other apps)") },
                            onClick = {
                                showOverflow = false
                                onGoLive()
                            },
                        )
                    }
                }
            }
        }

        // ---- Segment Switcher: Saved Songs | My Recordings
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = !showRecordings,
                onClick = { showRecordings = false },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                colors = SegmentedButtonDefaults.colors(activeContainerColor = Pink.copy(alpha = 0.25f)),
            ) {
                Text(if (savedCount > 0) "Saved ($savedCount)" else "Saved")
            }
            SegmentedButton(
                selected = showRecordings,
                onClick = { showRecordings = true },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                colors = SegmentedButtonDefaults.colors(activeContainerColor = Pink.copy(alpha = 0.25f)),
            ) {
                val recCount = recordings?.size ?: 0
                Text(if (recCount > 0) "Recordings ($recCount)" else "Recordings")
            }
        }

        Spacer(Modifier.height(10.dp))

        if (!showRecordings) {
            if (savedCount == 0) {
                EmptySongbookCard(
                    icon = Icons.Default.Star,
                    title = "No saved songs yet",
                    body = "Tap the star icon on any YouTube song or local track to save it here alongside your preferred key.",
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (localBookmarks.isNotEmpty()) {
                        item(key = "header_local") {
                            Text(
                                "LOCAL TRACKS",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                letterSpacing = 1.1.sp,
                                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                            )
                        }
                        items(localBookmarks, key = { "local:${it.uri}" }) { item ->
                            val mem = memories[SongMemoryStore.localKey(item.uri)]
                            LocalSavedRow(
                                bookmark = item,
                                memory = mem,
                                onPlay = {
                                    PlayerHolder.playLocal(
                                        ctx,
                                        listOf(LocalItem(Uri.parse(item.uri), item.title, item.subtitle.ifBlank { null }, item.isVideo)),
                                        0,
                                    )
                                    onPlayLocal()
                                },
                                onRecord = {
                                    PlayerHolder.playLocal(
                                        ctx,
                                        listOf(LocalItem(Uri.parse(item.uri), item.title, item.subtitle.ifBlank { null }, item.isVideo)),
                                        0,
                                    )
                                    onRecordLocal(item.title)
                                },
                                onRemove = { SongMemoryStore.removeLocalBookmark(ctx, item.uri) },
                            )
                        }
                    }

                    if (webBookmarks.isNotEmpty()) {
                        item(key = "header_web") {
                            Text(
                                "WEB & YOUTUBE SONGS",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                letterSpacing = 1.1.sp,
                                modifier = Modifier.padding(top = if (localBookmarks.isNotEmpty()) 10.dp else 2.dp, bottom = 2.dp),
                            )
                        }
                        items(webBookmarks, key = { "web:${it.url}" }) { item ->
                            val mem = item.videoKey?.let { memories[it] }
                            WebSavedRow(
                                bookmark = item,
                                memory = mem,
                                onOpen = { onOpenWeb(item.url) },
                                onRemove = { SongMemoryStore.removeBookmark(ctx, item.url) },
                            )
                        }
                    }
                }
            }
        } else {
            val list = recordings
            if (list == null) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Pink)
                }
            } else if (list.isEmpty()) {
                EmptySongbookCard(
                    icon = Icons.Default.Videocam,
                    title = "No saved recordings yet",
                    body = "Tap Rec in Sing or Library to record a 9:16 karaoke cover. Covers saved to Movies/SingComfy appear here.",
                )
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(list, key = { it.uri.toString() }) { rec ->
                        RecordingRow(
                            recording = rec,
                            onPlay = {
                                PlayerHolder.playLocal(
                                    ctx,
                                    list.map { LocalItem(it.uri, it.title, "SingComfy Cover", isVideo = true) },
                                    list.indexOfFirst { it.uri == rec.uri }.coerceAtLeast(0),
                                )
                                onPlayLocal()
                            },
                            onShare = { shareRecording(rec) },
                            onDelete = { pendingDelete = rec },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { rec ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete recording?") },
            text = { Text("\"${rec.title}\" will be permanently removed from Movies/SingComfy.") },
            confirmButton = {
                TextButton(onClick = {
                    val target = rec
                    pendingDelete = null
                    deleteRecording(target)
                }) { Text("Delete", color = RecordRed) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptySongbookCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Surface1,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(18.dp)),
    ) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Pink.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = Pink, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.height(12.dp))
            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LocalSavedRow(
    bookmark: LocalBookmark,
    memory: SongFxMemory?,
    onPlay: () -> Unit,
    onRecord: () -> Unit,
    onRemove: () -> Unit,
) {
    val uri = remember(bookmark.uri) { Uri.parse(bookmark.uri) }
    val thumb = rememberMediaThumbnail(uri, 160)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Surface1)
            .border(0.5.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .clickable(onClick = onPlay)
            .padding(start = 8.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaThumbBox(thumb = thumb, isVideo = bookmark.isVideo, size = 44.dp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(bookmark.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            val meta = buildString {
                if (bookmark.subtitle.isNotBlank()) append(bookmark.subtitle)
                else append(if (bookmark.isVideo) "Local video" else "Local audio")
                if (memory != null) {
                    if (abs(memory.pitchSemitones) >= 0.01f) append(" · Key ${formatSemis(memory.pitchSemitones)}")
                    if (memory.vocalRemoval >= 0.05f) append(" · Vocal ${(memory.vocalRemoval * 100).roundToInt()}%")
                }
            }
            Text(
                meta,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (memory != null && abs(memory.pitchSemitones) >= 0.01f) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            shape = CircleShape,
            color = RecordRed.copy(alpha = 0.16f),
            modifier = Modifier
                .size(32.dp)
                .border(1.dp, RecordRed.copy(alpha = 0.45f), CircleShape)
                .clickable(onClick = onRecord),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.FiberManualRecord, "Record", tint = RecordRed, modifier = Modifier.size(13.dp))
            }
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun WebSavedRow(
    bookmark: WebBookmark,
    memory: SongFxMemory?,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Surface1)
            .border(0.5.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen)
            .padding(start = 8.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF3E183A), Color(0xFF23193F)))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Language, contentDescription = null, tint = Pink, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(bookmark.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            val sub = buildString {
                append(bookmark.url.toHttpUrlOrNull()?.host ?: bookmark.url)
                if (memory != null) {
                    if (abs(memory.pitchSemitones) >= 0.01f) append(" · Key ${formatSemis(memory.pitchSemitones)}")
                    if (memory.vocalRemoval >= 0.05f) append(" · Vocal ${(memory.vocalRemoval * 100).roundToInt()}%")
                }
            }
            Text(
                sub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (memory != null && abs(memory.pitchSemitones) >= 0.01f) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
private fun RecordingRow(
    recording: SavedRecording,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val thumb = rememberMediaThumbnail(recording.uri, 240)
    val dateLabel = remember(recording.dateAddedSec) {
        if (recording.dateAddedSec > 0L) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(recording.dateAddedSec * 1000L))
        else ""
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Surface1)
            .border(0.5.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .clickable(onClick = onPlay)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(52.dp)
                .height(72.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Surface2),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null && !thumb.isRecycled) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Icons.Default.Videocam, null, tint = Pink, modifier = Modifier.size(22.dp))
            }
            Box(
                Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(recording.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(3.dp))
            val details = buildList {
                if (recording.durationMs > 0L) add(fmtRecDuration(recording.durationMs))
                val sz = fmtFileSize(recording.sizeBytes)
                if (sz.isNotEmpty()) add(sz)
                if (dateLabel.isNotEmpty()) add(dateLabel)
            }.joinToString(" · ")
            if (details.isNotEmpty()) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        IconButton(onClick = onShare, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Default.Share, "Share recording", tint = Pink, modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Default.DeleteOutline, "Delete recording", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}
