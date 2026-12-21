package com.singcomfy.app.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.singcomfy.app.FlavorFeature
import com.singcomfy.app.dsp.SongFxMemory
import com.singcomfy.app.dsp.SongMemoryStore
import com.singcomfy.app.player.LocalItem
import com.singcomfy.app.player.PlayerHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

data class MediaFile(
    val uri: Uri,
    val title: String,
    val subtitle: String,
    val folder: String,
    val durationMs: Long,
    val dateAddedSec: Long,
    val isVideo: Boolean,
)

private enum class LibrarySort(val label: String) {
    RECENT("Newest"),
    TITLE("A–Z"),
    DURATION("Longest"),
}

private data class LibrarySnapshot(val video: Boolean, val accessGen: Int, val items: List<MediaFile>)

private fun queryMediaStore(context: Context, video: Boolean): List<MediaFile> {
    val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val proj = if (video) {
        arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
        )
    } else {
        arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_ADDED,
        )
    }
    val out = ArrayList<MediaFile>()
    val sel = if (video) null else "${MediaStore.Audio.Media.DURATION} >= 15000"
    context.contentResolver.query(collection, proj, sel, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
        while (c.moveToNext()) {
            val id = c.getLong(0)
            val rawTitle = c.getString(1) ?: "Unknown"
            val title = if (video) rawTitle.substringBeforeLast('.').ifBlank { rawTitle } else rawTitle
            val durationMs = c.getLong(2).coerceAtLeast(0L)
            val subtitle: String
            val folder: String
            val dateAdded: Long
            if (video) {
                folder = c.getString(3)?.takeIf { it.isNotBlank() } ?: "Videos"
                subtitle = folder
                dateAdded = c.getLong(4)
            } else {
                subtitle = c.getString(3)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: ""
                folder = c.getString(4)?.takeIf { it.isNotBlank() } ?: "Music"
                dateAdded = c.getLong(5)
            }
            out += MediaFile(
                uri = ContentUris.withAppendedId(collection, id),
                title = title,
                subtitle = subtitle,
                folder = folder,
                durationMs = durationMs,
                dateAddedSec = dateAdded,
                isVideo = video,
            )
        }
    }
    return out
}

private fun fmtDuration(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    return if (s >= 3600L) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}

private fun hasAudioPermission(ctx: Context): Boolean =
    if (Build.VERSION.SDK_INT >= 33) ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
    else ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

private fun hasFullVideoPermission(ctx: Context): Boolean =
    FlavorFeature.hasVideoLibraryPermission &&
        if (Build.VERSION.SDK_INT >= 33) ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
        else ctx.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

private fun hasPartialVideoPermission(ctx: Context): Boolean =
    FlavorFeature.hasVideoLibraryPermission &&
        Build.VERSION.SDK_INT >= 34 &&
        !hasFullVideoPermission(ctx) &&
        ctx.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED

private fun audioPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

private fun videoPermissions(): Array<String> =
    when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun LibraryScreen(
    onPlay: () -> Unit,
    onRecord: (title: String) -> Unit,
    onOpenLink: (String) -> Unit,
    hasLiveFx: Boolean = false,
    onGoLive: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var video by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var selectedFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var sortName by rememberSaveable { mutableStateOf(LibrarySort.RECENT.name) }
    val sort = remember(sortName) { runCatching { LibrarySort.valueOf(sortName) }.getOrDefault(LibrarySort.RECENT) }

    var audioSnapshot by remember { mutableStateOf<LibrarySnapshot?>(null) }
    var videoSnapshot by remember { mutableStateOf<LibrarySnapshot?>(null) }
    var loading by remember { mutableStateOf(false) }
    var queryGen by remember { mutableIntStateOf(0) }
    var accessGen by remember { mutableIntStateOf(0) }
    var showLink by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var askedAudio by rememberSaveable { mutableStateOf(false) }
    var askedVideo by rememberSaveable { mutableStateOf(false) }

    val currentMediaId by PlayerHolder.currentMediaId.collectAsState()
    val memories by SongMemoryStore.memoriesFlow.collectAsState()
    val recentFiles by SongMemoryStore.recentFiles.collectAsState()

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Silent refresh: keep existing list visible while re-querying MediaStore.
            accessGen++
        }
    }

    val audioOk = remember(accessGen) { hasAudioPermission(ctx) }
    val fullVideoOk = remember(accessGen) { hasFullVideoPermission(ctx) }
    val partialVideoOk = remember(accessGen) { hasPartialVideoPermission(ctx) }
    val hasTabAccess = if (video) (fullVideoOk || partialVideoOk) else audioOk

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        accessGen++
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty()
            val isVid = mime.startsWith("video/", ignoreCase = true)
            val displayName = runCatching {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.substringBeforeLast('.')?.ifBlank { null }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
                ?: "File"
            SongMemoryStore.addRecentLocalFile(ctx, uri.toString(), displayName, isVid)
            PlayerHolder.playLocal(ctx, listOf(LocalItem(uri, displayName, isVideo = isVid)), 0)
            onPlay()
        }
    }

    LaunchedEffect(video, hasTabAccess) {
        if (!hasTabAccess) {
            if (!video && !askedAudio) {
                askedAudio = true
                permLauncher.launch(audioPermissions())
            } else if (video && !askedVideo) {
                askedVideo = true
                permLauncher.launch(videoPermissions())
            }
        }
    }

    LaunchedEffect(video, hasTabAccess, accessGen) {
        val targetVideo = video
        val targetAccessGen = accessGen
        val gen = ++queryGen
        if (!hasTabAccess) {
            if (targetVideo) videoSnapshot = null else audioSnapshot = null
            loading = false
            return@LaunchedEffect
        }
        val hadCache = if (targetVideo) videoSnapshot != null else audioSnapshot != null
        if (!hadCache) loading = true
        try {
            val res = withContext(Dispatchers.IO) { runCatching { queryMediaStore(ctx, targetVideo) }.getOrDefault(emptyList()) }
            if (gen == queryGen && video == targetVideo && accessGen == targetAccessGen) {
                val snap = LibrarySnapshot(targetVideo, targetAccessGen, res)
                if (targetVideo) videoSnapshot = snap else audioSnapshot = snap
            }
        } finally {
            if (gen == queryGen) loading = false
        }
    }

    val currentSnap = if (video) videoSnapshot else audioSnapshot
    val validItems = if (hasTabAccess && currentSnap != null && currentSnap.video == video) currentSnap.items else emptyList()

    // Distinct folders ordered by track count for quick filtering
    val folders = remember(validItems) {
        validItems.groupingBy { it.folder }.eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key }
    }
    LaunchedEffect(folders) {
        if (selectedFolder != null && selectedFolder !in folders) selectedFolder = null
    }

    val shown = remember(validItems, filter, selectedFolder, sort) {
        val filtered = validItems.filter { item ->
            (selectedFolder == null || item.folder == selectedFolder) &&
                (filter.isBlank() ||
                    item.title.contains(filter, ignoreCase = true) ||
                    item.subtitle.contains(filter, ignoreCase = true) ||
                    item.folder.contains(filter, ignoreCase = true))
        }
        when (sort) {
            LibrarySort.RECENT -> filtered.sortedByDescending { it.dateAddedSec }
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.DURATION -> filtered.sortedByDescending { it.durationMs }
        }
    }

    fun playFromList(target: MediaFile, startRecorder: Boolean) {
        val idx = shown.indexOfFirst { it.uri == target.uri }
        if (idx < 0) return
        PlayerHolder.playLocal(
            ctx,
            shown.map { LocalItem(it.uri, it.title, it.subtitle.ifBlank { null }, it.isVideo) },
            idx,
        )
        if (startRecorder) {
            onRecord(target.title)
        } else {
            onPlay()
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // ---- Header
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Library", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = Pink)
                Text(
                    "Local songs & videos · Key, Vocal & Record",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Surface2,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { openDoc.launch(arrayOf("audio/*", "video/*")) },
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Default.FolderOpen, null, tint = Pink, modifier = Modifier.size(16.dp))
                    Text("Open", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Box {
                IconButton(onClick = { showSortMenu = true }, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort")
                }
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    LibrarySort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    s.label,
                                    fontWeight = if (s == sort) FontWeight.Bold else FontWeight.Normal,
                                    color = if (s == sort) Pink else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = {
                                sortName = s.name
                                showSortMenu = false
                            },
                        )
                    }
                }
            }
            Box {
                IconButton(onClick = { showOverflowMenu = true }, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More options")
                }
                DropdownMenu(expanded = showOverflowMenu, onDismissRequest = { showOverflowMenu = false }) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Default.Link, null, modifier = Modifier.size(18.dp)) },
                        text = { Text("Open HTTPS media link") },
                        onClick = {
                            showOverflowMenu = false
                            showLink = true
                        },
                    )
                    if (hasLiveFx) {
                        HorizontalDivider()
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Default.GraphicEq, null, tint = Pink, modifier = Modifier.size(18.dp)) },
                            text = { Text("Live FX (other apps)") },
                            onClick = {
                                showOverflowMenu = false
                                onGoLive()
                            },
                        )
                    }
                }
            }
        }

        // ---- Music / Videos segmented switcher
        if (FlavorFeature.hasVideoLibraryPermission) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !video,
                    onClick = {
                        if (video) {
                            selectedFolder = null
                            video = false
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                    colors = SegmentedButtonDefaults.colors(activeContainerColor = Pink.copy(alpha = 0.25f)),
                ) { Text("Music") }
                SegmentedButton(
                    selected = video,
                    onClick = {
                        if (!video) {
                            selectedFolder = null
                            video = true
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                    colors = SegmentedButtonDefaults.colors(activeContainerColor = Pink.copy(alpha = 0.25f)),
                ) { Text("Videos") }
            }
        } else {
            Text(
                "Tap \"Open\" above to pick local videos or audio files from any folder.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // ---- Search bar
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(19.dp)) },
            trailingIcon = {
                if (filter.isNotEmpty()) {
                    IconButton(onClick = { filter = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(18.dp))
                    }
                }
            },
            placeholder = { Text("Search title, artist, or folder") },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
        )

        // ---- Folder filter chips
        if (folders.size >= 2) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedFolder == null,
                    onClick = { selectedFolder = null },
                    label = { Text("All (${validItems.size})", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Pink.copy(alpha = 0.25f),
                        selectedLabelColor = Color.White,
                    ),
                )
                folders.forEach { folder ->
                    FilterChip(
                        selected = selectedFolder == folder,
                        onClick = { selectedFolder = if (selectedFolder == folder) null else folder },
                        label = { Text(folder, fontSize = 12.sp, maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Pink.copy(alpha = 0.25f),
                            selectedLabelColor = Color.White,
                        ),
                    )
                }
            }
        }

        if (video && partialVideoOk) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Surface2).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Showing selected videos", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { permLauncher.launch(videoPermissions()) }) { Text("Manage") }
            }
            Spacer(Modifier.height(4.dp))
        }

        // ---- Persisted SAF / Opened files strip
        if (recentFiles.isNotEmpty() && filter.isBlank() && selectedFolder == null) {
            Text(
                "OPENED FILES",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 1.1.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                recentFiles.forEach { rec ->
                    val recUri = remember(rec.uri) { Uri.parse(rec.uri) }
                    val thumb = rememberMediaThumbnail(recUri, 128)
                    val mem = memories[SongMemoryStore.localKey(rec.uri)]
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Surface1,
                        modifier = Modifier
                            .width(176.dp)
                            .border(
                                1.dp,
                                if (currentMediaId == rec.uri) Pink.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.08f),
                                RoundedCornerShape(12.dp),
                            )
                            .clickable {
                                PlayerHolder.playLocal(ctx, listOf(LocalItem(recUri, rec.title, isVideo = rec.isVideo)), 0)
                                onPlay()
                            },
                    ) {
                        Row(
                            Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MediaThumbBox(thumb = thumb, isVideo = rec.isVideo, size = 36.dp)
                            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                Text(rec.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    buildString {
                                        append(if (rec.isVideo) "Video" else "Audio")
                                        if (mem != null && abs(mem.pitchSemitones) >= 0.01f) {
                                            append(" · ${formatSemis(mem.pitchSemitones)}")
                                        }
                                    },
                                    fontSize = 10.sp,
                                    color = if (mem != null && abs(mem.pitchSemitones) >= 0.01f) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Remove recent",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { SongMemoryStore.removeRecentLocalFile(ctx, rec.uri) },
                            )
                        }
                    }
                }
            }
        }

        // ---- Main Library List
        if (!hasTabAccess) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Allow access to your ${if (video) "videos" else "music"} to see them here.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = { permLauncher.launch(if (video) videoPermissions() else audioPermissions()) }) {
                    Text("Allow access")
                }
            }
        } else if (loading && currentSnap == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Pink)
            }
        } else if (shown.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    if (validItems.isEmpty()) "No ${if (video) "videos" else "music"} found on this device."
                    else "No matches for your filter.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = { openDoc.launch(arrayOf("audio/*", "video/*")) }) {
                    Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open a file manually")
                }
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(shown, key = { _, f -> f.uri.toString() }) { _, f ->
                    val uriStr = f.uri.toString()
                    val isPlayingNow = currentMediaId == uriStr
                    val mem = memories[SongMemoryStore.localKey(uriStr)]
                    LibraryTrackRow(
                        file = f,
                        isPlayingNow = isPlayingNow,
                        memory = mem,
                        onPlay = { playFromList(f, startRecorder = false) },
                        onRecord = { playFromList(f, startRecorder = true) },
                    )
                }
            }
        }
    }

    if (showLink) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showLink = false },
            title = { Text("Open a link") },
            text = {
                Column {
                    Text(
                        "Direct audio/video links (mp3, mp4, m3u8…) open in the player. YouTube and other websites open in the Sing browser.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.LightGray,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(url, { url = it }, singleLine = true, placeholder = { Text("https://…") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = url.trim()
                    showLink = false
                    if (trimmed.isNotEmpty()) {
                        val u = if (
                            trimmed.startsWith("http://", ignoreCase = true) ||
                            trimmed.startsWith("https://", ignoreCase = true)
                        ) {
                            trimmed
                        } else {
                            "https://$trimmed"
                        }
                        onOpenLink(u)
                    }
                }) { Text("Open") }
            },
            dismissButton = { TextButton(onClick = { showLink = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun MediaThumbBox(
    thumb: android.graphics.Bitmap?,
    isVideo: Boolean,
    size: androidx.compose.ui.unit.Dp = 46.dp,
) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.linearGradient(
                    if (isVideo) listOf(Color(0xFF2D1F4B), Color(0xFF1D1533))
                    else listOf(Color(0xFF3A1835), Color(0xFF1E1731)),
                ),
            ),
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
            Icon(
                if (isVideo) Icons.Default.Movie else Icons.Default.MusicNote,
                contentDescription = null,
                tint = if (isVideo) Violet else Pink,
                modifier = Modifier.size(size * 0.48f),
            )
        }
    }
}

@Composable
private fun LibraryTrackRow(
    file: MediaFile,
    isPlayingNow: Boolean,
    memory: SongFxMemory?,
    onPlay: () -> Unit,
    onRecord: () -> Unit,
) {
    val thumb = rememberMediaThumbnail(file.uri, 160)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isPlayingNow) Pink.copy(alpha = 0.14f) else Surface1.copy(alpha = 0.6f))
            .border(
                width = if (isPlayingNow) 1.dp else 0.5.dp,
                color = if (isPlayingNow) Pink.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.05f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onPlay)
            .padding(start = 8.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaThumbBox(thumb = thumb, isVideo = file.isVideo, size = 46.dp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (isPlayingNow) Dot(Pink)
                Text(
                    file.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = if (isPlayingNow) FontWeight.Bold else FontWeight.Medium,
                    color = if (isPlayingNow) Color.White else MaterialTheme.colorScheme.onSurface,
                )
            }
            val subText = buildString {
                if (file.subtitle.isNotBlank() && file.subtitle != file.folder) {
                    append(file.subtitle)
                    append(" · ")
                }
                append(file.folder)
                if (file.durationMs > 0L) {
                    append(" · ")
                    append(fmtDuration(file.durationMs))
                }
            }
            Text(
                subText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (memory != null && abs(memory.pitchSemitones) >= 0.01f) {
            Box(
                Modifier
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Pink.copy(alpha = 0.2f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    formatSemis(memory.pitchSemitones),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = Pink,
                )
            }
        }
        Surface(
            shape = CircleShape,
            color = RecordRed.copy(alpha = 0.16f),
            modifier = Modifier
                .size(34.dp)
                .border(1.dp, RecordRed.copy(alpha = 0.45f), CircleShape)
                .clickable(onClick = onRecord),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.FiberManualRecord,
                    contentDescription = "Record ${file.title}",
                    tint = RecordRed,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}
