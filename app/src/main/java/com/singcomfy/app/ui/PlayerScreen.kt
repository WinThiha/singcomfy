package com.singcomfy.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.dsp.SongMemoryStore
import com.singcomfy.app.player.PlayerHolder
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerUiState(player: Player) {
    var isPlaying by mutableStateOf(player.isPlaying)
    var meta by mutableStateOf(player.mediaMetadata)
    var hasMedia by mutableStateOf(player.mediaItemCount > 0)
    var hasVideo by mutableStateOf(
        (player.videoSize != VideoSize.UNKNOWN && player.videoSize.width > 0) ||
            player.currentTracks.containsType(C.TRACK_TYPE_VIDEO),
    )
    var buffering by mutableStateOf(player.playbackState == Player.STATE_BUFFERING)
    var error by mutableStateOf<String?>(null)
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun rememberPlayerUiState(): PlayerUiState {
    val ctx = LocalContext.current
    val player = remember { PlayerHolder.get(ctx) }
    val state = remember { PlayerUiState(player) }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { state.isPlaying = isPlaying }
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { state.meta = mediaMetadata }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) { state.hasMedia = player.mediaItemCount > 0 }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0) state.hasVideo = true
            }
            override fun onTracksChanged(tracks: Tracks) {
                state.hasVideo = tracks.containsType(C.TRACK_TYPE_VIDEO) ||
                    (player.videoSize != VideoSize.UNKNOWN && player.videoSize.width > 0)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                state.buffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) state.error = null
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                state.error = error.message ?: error.errorCodeName
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                state.hasVideo = player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)
                state.meta = player.mediaMetadata
            }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    return state
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun MiniPlayer(
    onOpen: () -> Unit,
    onRecord: (title: String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val s = rememberPlayerUiState()
    val fx by FxState.params.collectAsState()
    val currentUri by PlayerHolder.currentMediaUri.collectAsState()
    val thumb = rememberMediaThumbnail(currentUri, 128)
    if (!s.hasMedia) return
    val title = s.meta.title?.toString() ?: "Playing"
    Row(
        Modifier
            .fillMaxWidth()
            .background(Surface2)
            .border(0.5.dp, Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaThumbBox(thumb = thumb, isVideo = s.hasVideo, size = 40.dp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(
                "Key ${formatSemis(fx.pitchSemitones)}" + (s.meta.artist?.let { " · $it" } ?: ""),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = if (abs(fx.pitchSemitones) >= 0.01f) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RecordPillButton(
            onClick = { onRecord(title) },
            label = "Rec",
            compact = true,
        )
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = { val p = PlayerHolder.get(ctx); if (p.isPlaying) p.pause() else p.play() }) {
            Icon(if (s.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/pause")
        }
    }
}

@Composable
fun BusyOverlay(text: String) {
    Box(Modifier.fillMaxSize().background(Color(0xAA000000)).clickable(enabled = true, onClick = {}), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(16.dp), color = Surface1) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = Pink, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(14.dp))
                Text(text)
            }
        }
    }
}

private fun fmtTime(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    return if (s >= 3600L) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    onClose: () -> Unit,
    recorderActive: Boolean = false,
    onOpenRecorder: (title: String) -> Unit = {},
) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val player = remember { PlayerHolder.get(ctx) }
    val s = rememberPlayerUiState()
    val fx by FxState.params.collectAsState()
    val liveOn by FxState.liveRunning.collectAsState()
    val loopA by PlayerHolder.loopA.collectAsState()
    val loopB by PlayerHolder.loopB.collectAsState()
    val currentMediaId by PlayerHolder.currentMediaId.collectAsState()
    val currentUri by PlayerHolder.currentMediaUri.collectAsState()
    val restoredHint by PlayerHolder.restoredHint.collectAsState()
    val localBookmarks by SongMemoryStore.localBookmarks.collectAsState()

    var fullscreen by remember { mutableStateOf(false) }
    var showFxSheet by remember { mutableStateOf(false) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var positionMs by remember { mutableLongStateOf(player.currentPosition.coerceAtLeast(0L)) }
    var durationMs by remember { mutableLongStateOf(player.duration.coerceAtLeast(0L)) }
    var scrubbingPos by remember { mutableStateOf<Long?>(null) }

    val thumb = rememberMediaThumbnail(currentUri, 512)
    val trackTitle = s.meta.title?.toString() ?: "Nothing playing"
    val trackArtist = s.meta.artist?.toString().orEmpty()
    val isBookmarked = remember(currentMediaId, localBookmarks) {
        currentMediaId != null && SongMemoryStore.isLocalBookmarked(ctx, currentMediaId!!)
    }

    LaunchedEffect(player, s.isPlaying, s.hasMedia) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            durationMs = player.duration.coerceAtLeast(0L)
            delay(if (s.isPlaying) 250L else 600L)
        }
    }

    // Restore ExoPlayer video surface when returning from Local Library Recorder
    LaunchedEffect(recorderActive, playerViewRef) {
        if (!recorderActive) {
            playerViewRef?.let { pv ->
                pv.player = null
                pv.player = player
            }
        }
    }

    DisposableEffect(fullscreen) {
        val ctl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (fullscreen) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ctl.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (fullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ctl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    androidx.activity.compose.BackHandler(enabled = fullscreen || showFxSheet) {
        when {
            showFxSheet -> showFxSheet = false
            fullscreen -> fullscreen = false
        }
    }

    val playerView = @Composable { mod: Modifier ->
        AndroidView(
            factory = { c ->
                PlayerView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    this.player = player
                    useController = true
                    controllerShowTimeoutMs = 3500
                    setShowNextButton(true)
                    setShowPreviousButton(true)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setBackgroundColor(android.graphics.Color.BLACK)
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    setFullscreenButtonClickListener { fullscreen = it }
                    defaultArtwork = null
                    playerViewRef = this
                }
            },
            update = { it.setFullscreenButtonState(fullscreen) },
            onRelease = {
                if (playerViewRef === it) playerViewRef = null
                it.player = null
            },
            modifier = mod,
        )
    }

    if (fullscreen) {
        Box(Modifier.fillMaxSize().background(Color.Black)) { playerView(Modifier.fillMaxSize()) }
        return
    }

    Column(Modifier.fillMaxSize().background(Bg).safeDrawingPadding()) {
        // ---- Top Header
        Row(
            Modifier
                .fillMaxWidth()
                .background(Surface1)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Default.KeyboardArrowDown, "Close player") }
            Column(Modifier.weight(1f)) {
                Text(trackTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                if (trackArtist.isNotBlank()) {
                    Text(trackArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (currentMediaId != null) {
                IconButton(
                    onClick = {
                        val added = SongMemoryStore.toggleLocalBookmark(
                            ctx,
                            uri = currentMediaId!!,
                            title = trackTitle,
                            subtitle = trackArtist,
                            isVideo = s.hasVideo,
                            durationMs = durationMs,
                        )
                        Toast.makeText(
                            ctx,
                            if (added) "Saved to Songbook" else "Removed from Songbook",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ) {
                    Icon(
                        if (isBookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription = "Save to Songbook",
                        tint = if (isBookmarked) Gold else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            RecordPillButton(
                onClick = { onOpenRecorder(trackTitle) },
                label = "Rec",
            )
            Spacer(Modifier.width(8.dp))
        }

        // ---- Main Stage (scrollable body)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            if (s.hasVideo) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                    playerView(Modifier.fillMaxSize())
                }
            } else {
                // Styled Audio-Only Stage (replaces empty black PlayerView)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(204.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(Brush.linearGradient(listOf(Color(0xFF3E183A), Color(0xFF23193F))))
                            .border(1.5.dp, Pink.copy(alpha = 0.45f), RoundedCornerShape(24.dp)),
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
                                Icons.Default.MusicNote,
                                contentDescription = null,
                                tint = Pink.copy(alpha = 0.85f),
                                modifier = Modifier.size(72.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        trackTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (trackArtist.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            trackArtist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                    val safeDuration = durationMs.coerceAtLeast(1L)
                    val displayPos = (scrubbingPos ?: positionMs).coerceIn(0L, safeDuration)
                    Slider(
                        value = displayPos.toFloat(),
                        onValueChange = { scrubbingPos = it.toLong() },
                        onValueChangeFinished = {
                            scrubbingPos?.let { player.seekTo(it) }
                            scrubbingPos = null
                        },
                        valueRange = 0f..safeDuration.toFloat(),
                        colors = SliderDefaults.colors(thumbColor = Pink, activeTrackColor = Pink, inactiveTrackColor = Surface2),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmtTime(displayPos), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(fmtTime(durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem() else player.seekTo(0) }) {
                            Icon(Icons.Default.SkipPrevious, "Previous", modifier = Modifier.size(28.dp))
                        }
                        IconButton(onClick = { player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L)) }) {
                            Icon(Icons.Default.Replay10, "Back 10s", modifier = Modifier.size(26.dp))
                        }
                        Surface(
                            shape = CircleShape,
                            color = Pink,
                            modifier = Modifier
                                .size(62.dp)
                                .clickable { if (player.isPlaying) player.pause() else player.play() },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    if (s.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Play or pause",
                                    tint = Color.White,
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                        }
                        IconButton(onClick = {
                            val nextPos = player.currentPosition + 10_000L
                            player.seekTo(if (durationMs > 0L) nextPos.coerceAtMost(durationMs) else nextPos)
                        }) {
                            Icon(Icons.Default.Forward10, "Forward 10s", modifier = Modifier.size(26.dp))
                        }
                        IconButton(onClick = { if (player.hasNextMediaItem()) player.seekToNextMediaItem() }) {
                            Icon(Icons.Default.SkipNext, "Next", modifier = Modifier.size(28.dp))
                        }
                    }
                }
            }

            s.error?.let {
                Text("Playback error: $it", color = Color(0xFFFF6B6B), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp, 6.dp))
            }

            if (restoredHint != null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        color = Surface2,
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.border(1.dp, Pink.copy(alpha = 0.45f), RoundedCornerShape(20.dp)),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(restoredHint!!, fontSize = 12.sp, color = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Reset",
                                fontSize = 12.sp,
                                color = Pink,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable {
                                    FxState.update { it.copy(pitchSemitones = 0f, tempo = 1f, vocalRemoval = 0f) }
                                    PlayerHolder.dismissRestoredHint()
                                },
                            )
                        }
                    }
                }
            }

            if (liveOn) {
                Text(
                    "Live FX is on, so effects are applied by Live FX for this player too.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Gold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            // ---- Quick A–B Loop & Record Cover CTA card
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Repeat, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    AssistChip(
                        onClick = { PlayerHolder.loopA.value = player.currentPosition; PlayerHolder.loopB.value = null },
                        label = { Text(loopA?.let { "A ${fmtTime(it)}" } ?: "Set A") },
                        colors = AssistChipDefaults.assistChipColors(labelColor = if (loopA != null) Pink else MaterialTheme.colorScheme.onSurface),
                    )
                    AssistChip(
                        onClick = {
                            val a = loopA
                            if (a != null && player.currentPosition > a) {
                                PlayerHolder.loopB.value = player.currentPosition
                                player.seekTo(a)
                            }
                        },
                        enabled = loopA != null,
                        label = { Text(loopB?.let { "B ${fmtTime(it)}" } ?: "Set B") },
                        colors = AssistChipDefaults.assistChipColors(labelColor = if (loopB != null) Pink else MaterialTheme.colorScheme.onSurface),
                    )
                    if (loopA != null) {
                        AssistChip(onClick = { PlayerHolder.loopA.value = null; PlayerHolder.loopB.value = null }, label = { Text("Clear") })
                    }
                }

                Spacer(Modifier.height(10.dp))
                AiStemCard(
                    mediaId = currentMediaId,
                    mediaUri = currentUri,
                    trackTitle = trackTitle,
                )
                Spacer(Modifier.height(10.dp))
                LocalLyricsCard(
                    mediaId = currentMediaId,
                    mediaUri = currentUri,
                    trackTitle = trackTitle,
                    trackArtist = trackArtist,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onSeekMs = { player.seekTo(it) },
                )
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Surface1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Pink.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                        .clickable { onOpenRecorder(trackTitle) },
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Record a 9:16 Cover", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                "Sing over this track with your current key, camera effects & Studio Mix",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        RecordPillButton(onClick = { onOpenRecorder(trackTitle) }, label = "Record")
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }

        // ---- Docked compact Karaoke Controls Bar (matches Sing browser)
        Row(
            Modifier
                .fillMaxWidth()
                .background(Surface1)
                .border(0.5.dp, Color(0x22FFFFFF))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Dot(if (liveOn) Gold else Pink)
            Spacer(Modifier.width(8.dp))

            FilledTonalIconButton(
                onClick = { FxState.update { it.copy(pitchSemitones = (it.pitchSemitones - 1f).coerceAtLeast(-12f)) } },
                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Surface2),
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.Default.Remove, "Key down", modifier = Modifier.size(18.dp))
            }

            Box(
                Modifier
                    .padding(horizontal = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (abs(fx.pitchSemitones) > 0.01f) Pink.copy(alpha = 0.2f) else Surface2)
                    .clickable { showFxSheet = true }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    "KEY ${formatSemis(fx.pitchSemitones)}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (abs(fx.pitchSemitones) > 0.01f) Pink else MaterialTheme.colorScheme.onSurface,
                )
            }

            FilledTonalIconButton(
                onClick = { FxState.update { it.copy(pitchSemitones = (it.pitchSemitones + 1f).coerceAtMost(12f)) } },
                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Surface2),
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.Default.Add, "Key up", modifier = Modifier.size(18.dp))
            }

            Spacer(Modifier.width(8.dp))
            val vocalActive = fx.vocalRemoval > 0.05f
            Box(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (vocalActive) Pink.copy(alpha = 0.22f) else Surface2)
                    .clickable {
                        FxState.update { it.copy(vocalRemoval = if (it.vocalRemoval > 0.05f) 0f else 0.85f) }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    if (vocalActive) "Vocal ${(fx.vocalRemoval * 100).roundToInt()}%" else "Vocal",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (vocalActive) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.weight(1f))

            Row(
                Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Pink.copy(alpha = 0.18f))
                    .clickable { showFxSheet = true }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = Pink, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("FX", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Pink)
            }
        }
    }

    if (showFxSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFxSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Surface1,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(trackTitle, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (liveOn) "Live FX overriding player audio" else "ExoPlayer PCM DSP · Key auto-saved",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Pill("KEY ${formatSemis(fx.pitchSemitones)}")
                }
                FxPanel(fx, compact = false, showTempo = true)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
