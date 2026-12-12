package com.singcomfy.app.recorder

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.TextureView
import android.view.ViewGroup
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.ZoomInMap
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.R
import com.singcomfy.app.player.PlayerHolder
import com.singcomfy.app.ui.Bg
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import com.singcomfy.app.ui.WebHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatElapsed(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    return "%02d:%02d".format(sec / 60, sec % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun RecorderOverlay(
    source: RecorderSource,
    songTitle: String,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        hasMicPermission = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        hasCameraPermission = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        if (!hasMicPermission || !hasCameraPermission) {
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    var cameraEnabled by remember { mutableStateOf(true) }
    var useFrontCamera by remember { mutableStateOf(true) }
    var listeningMode by remember { mutableStateOf(ListeningMode.HEADPHONES) }
    var showWatermark by remember { mutableStateOf(true) }
    var useCountdown by remember { mutableStateOf(true) }
    var showOptionsSheet by remember { mutableStateOf(false) }
    var videoFocusEnabled by remember { mutableStateOf(true) }
    var videoFillZoom by remember { mutableStateOf(false) }

    val engine = remember(ctx) { VideoRecorderEngine(ctx.applicationContext) }
    val brandIcon = remember(ctx) {
        runCatching { BitmapFactory.decodeResource(ctx.resources, R.mipmap.ic_launcher) }.getOrNull()
    }

    var isRecording by remember { mutableStateOf(false) }
    var isFinishing by remember { mutableStateOf(false) }
    var countdown by remember { mutableStateOf<Int?>(null) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var micLevel by remember { mutableFloatStateOf(0f) }
    var mediaPlaying by remember { mutableStateOf(false) }
    var recordedTake by remember { mutableStateOf<RecordedTake?>(null) }
    var frameTick by remember { mutableIntStateOf(0) }

    val cameraPreviewRef = remember { AtomicReference<PreviewView?>(null) }
    val libraryTextureRef = remember { AtomicReference<TextureView?>(null) }
    val latestCameraBmp = remember { AtomicReference<Bitmap?>(null) }
    val latestKaraokeBmp = remember { AtomicReference<Bitmap?>(null) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val effectiveCameraOn = cameraEnabled && hasCameraPermission

    // Pre-arm backing audio tap so zero samples are missed at t=0
    DisposableEffect(source, engine) {
        if (source == RecorderSource.LIBRARY) {
            PlayerHolder.recorderAudioTap = engine::pushLibraryBackingPcm
        } else {
            WebHolder.recordAudioTap = { sr, pcm ->
                engine.pushBackingPcm(sr, 2, pcm, pcm.size)
            }
            WebHolder.setRecordTap(true)
        }
        onDispose {
            if (source == RecorderSource.LIBRARY) {
                PlayerHolder.recorderAudioTap = null
                libraryTextureRef.get()?.let { tv ->
                    runCatching { PlayerHolder.get(ctx).clearVideoTextureView(tv) }
                }
            } else {
                WebHolder.recordAudioTap = null
                WebHolder.setRecordTap(false)
                WebHolder.setVideoFocus(false, false)
            }
        }
    }

    // Apply Auto Video Focus (cinema fill) on YouTube/web so lyrics are large & uncluttered
    LaunchedEffect(source, videoFocusEnabled, videoFillZoom, recordedTake) {
        if (source == RecorderSource.WEB) {
            val active = recordedTake == null && videoFocusEnabled
            WebHolder.setVideoFocus(active, videoFillZoom)
        }
    }

    // Ensure active recording encoders & mic monitor always stop if Activity/overlay is disposed
    DisposableEffect(engine) {
        onDispose {
            engine.cancelRecording()
            engine.stopMicMonitor()
        }
    }

    // Start mic monitor once mic permission granted
    DisposableEffect(hasMicPermission, engine) {
        if (hasMicPermission) engine.startMicMonitor()
        onDispose {
            engine.stopMicMonitor()
        }
    }

    // Periodic UI + frame bitmap capture loop (runs on Main so PreviewView.bitmap / PixelCopy work safely)
    LaunchedEffect(hasMicPermission, isRecording, effectiveCameraOn, source, recordedTake) {
        if (recordedTake != null) return@LaunchedEffect
        val activity = ctx.findActivity()
        while (true) {
            micLevel = engine.micLevel
            mediaPlaying = if (source == RecorderSource.LIBRARY) {
                PlayerHolder.get(ctx).isPlaying
            } else {
                WebHolder.mediaPlaying.value
            }
            if (!effectiveCameraOn) {
                frameTick++
            }
            if (isRecording && effectiveCameraOn) {
                cameraPreviewRef.get()?.bitmap?.let { latestCameraBmp.set(it) }
                if (source == RecorderSource.LIBRARY) {
                    libraryTextureRef.get()?.bitmap?.let { latestKaraokeBmp.set(it) }
                } else if (activity != null) {
                    val wv = WebHolder.currentWebView()
                    if (wv != null && wv.width > 16 && wv.height > 16) {
                        val loc = IntArray(2)
                        wv.getLocationInWindow(loc)
                        val norm = WebHolder.recordVideoRect.value
                        val rx = if (norm != null) loc[0] + (norm.left * wv.width).roundToInt() else loc[0]
                        val ry = if (norm != null) loc[1] + (norm.top * wv.height).roundToInt() else loc[1]
                        val rw = if (norm != null) (norm.width() * wv.width).roundToInt() else wv.width
                        val rh = if (norm != null) (norm.height() * wv.height).roundToInt() else wv.height
                        if (rw > 16 && rh > 16) {
                            val bmp = Bitmap.createBitmap(rw.coerceAtMost(720), rh.coerceAtMost(720), Bitmap.Config.ARGB_8888)
                            runCatching {
                                PixelCopy.request(
                                    activity.window,
                                    Rect(rx, ry, rx + rw, ry + rh),
                                    bmp,
                                    { res -> if (res == PixelCopy.SUCCESS) latestKaraokeBmp.set(bmp) },
                                    mainHandler,
                                )
                            }
                        }
                    }
                }
            }
            delay(33L)
        }
    }

    // Elapsed timer while recording
    LaunchedEffect(isRecording) {
        if (!isRecording) return@LaunchedEffect
        val start = System.currentTimeMillis()
        while (isRecording) {
            elapsedMs = System.currentTimeMillis() - start
            delay(200L)
        }
    }

    fun toggleSongPlay() {
        if (source == RecorderSource.LIBRARY) {
            val p = PlayerHolder.get(ctx)
            if (p.isPlaying) p.pause() else p.play()
        } else {
            WebHolder.togglePlay()
        }
    }

    fun startPlaybackIfPaused() {
        if (source == RecorderSource.LIBRARY) {
            val p = PlayerHolder.get(ctx)
            if (!p.isPlaying) p.play()
        } else {
            if (!WebHolder.mediaPlaying.value) WebHolder.togglePlay()
        }
    }

    fun pausePlayback() {
        if (source == RecorderSource.LIBRARY) {
            PlayerHolder.get(ctx).pause()
        } else {
            WebHolder.pauseAll()
        }
    }

    fun beginCapture() {
        val rawTitle = songTitle.trim()
        engine.startRecording(
            cameraEnabled = effectiveCameraOn,
            listeningMode = listeningMode,
            songTitle = rawTitle.ifEmpty { "SingComfy Cover" },
            showWatermark = showWatermark,
        ) {
            VideoRecorderEngine.FrameSnapshot(
                showWatermark = showWatermark,
                cameraBitmap = if (effectiveCameraOn) latestCameraBmp.get() else null,
                mirrorCamera = useFrontCamera,
                karaokeBitmap = if (effectiveCameraOn) latestKaraokeBmp.get() else null,
                brandIcon = brandIcon,
            )
        }
        isRecording = true
        startPlaybackIfPaused()
    }

    fun stopCapture() {
        if (!isRecording || isFinishing) return
        isFinishing = true
        pausePlayback()
        scope.launch(Dispatchers.IO) {
            val take = engine.stopRecording()
            withContext(Dispatchers.Main) {
                isRecording = false
                isFinishing = false
                if (take != null) {
                    recordedTake = take
                } else {
                    Toast.makeText(ctx, "Recording was too short or failed to encode.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    BackHandler {
        if (recordedTake != null) {
            recordedTake?.cleanupTempFiles()
            recordedTake = null
        } else if (isRecording) {
            stopCapture()
        } else {
            onClose()
        }
    }

    // Review & Mix screen once a take finishes
    val currentTake = recordedTake
    if (currentTake != null) {
        RecorderReviewScreen(
            take = currentTake,
            brandIcon = brandIcon,
            onQueued = {
                recordedTake = null
                onClose()
            },
            onRetake = {
                currentTake.cleanupTempFiles()
                recordedTake = null
            },
            onDone = {
                currentTake.cleanupTempFiles()
                recordedTake = null
                onClose()
            },
        )
        return
    }

    // Unified Option A ("Reels Native") Split View Recording Stage
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF09080E))
            .safeDrawingPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            // Top 44%: live karaoke video (always visible for lyrics!)
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(0.44f)
                    .background(Color.Black),
            ) {
                if (source == RecorderSource.WEB) {
                    AndroidView(
                        factory = { c ->
                            val wv = WebHolder.get(c)
                            (wv.parent as? ViewGroup)?.removeView(wv)
                            wv
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    AndroidView(
                        factory = { c ->
                            TextureView(c).also { tv ->
                                libraryTextureRef.set(tv)
                                PlayerHolder.get(c).setVideoTextureView(tv)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 1-tap Fit / Fill Zoom pill at top-right of video pane (mirrors top-left X button)
                if (source == RecorderSource.WEB && videoFocusEnabled && !isRecording && countdown == null) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = if (videoFillZoom) Color(0xCC0284C7) else Color(0x99000000),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .border(
                                1.dp,
                                if (videoFillZoom) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.22f),
                                RoundedCornerShape(99.dp),
                            )
                            .clickable { videoFillZoom = !videoFillZoom },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                if (videoFillZoom) Icons.Default.ZoomInMap else Icons.Default.OpenInFull,
                                if (videoFillZoom) "Fit video" else "Fill zoom",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                if (videoFillZoom) "Fit" else "Fill",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            // Subtle neon divider line
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                Pink.copy(alpha = 0.25f),
                                Pink.copy(alpha = 0.85f),
                                Color(0xFF8B5CF6).copy(alpha = 0.35f),
                            ),
                        ),
                    ),
            )

            // Bottom 56%: live camera OR audio-only studio preview
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(0.56f)
                    .background(Color(0xFF0C0A14)),
                contentAlignment = Alignment.Center,
            ) {
                if (effectiveCameraOn) {
                    CameraPreviewBox(
                        useFrontCamera = useFrontCamera,
                        lifecycleOwner = lifecycleOwner,
                        onViewReady = { cameraPreviewRef.set(it) },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // Clean live visualizer meter when camera is off
                    val tick = frameTick
                    Canvas(Modifier.fillMaxSize()) {
                        val c = drawContext.canvas.nativeCanvas
                        RecorderVisualizers.draw(
                            c,
                            VisualizerStyle.BARS,
                            engine.visualizerBins,
                            size.width,
                            size.height,
                            tick / 30f,
                        )
                    }
                    if (!isRecording) Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0xAA100E1B),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                    ) {
                        Text(
                            if (hasCameraPermission) "Camera off · Audio output ready" else "Audio-only mode",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
                // Keep the timer below the WebView region copied from the window.
                if (isRecording) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0xE6DC2626),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
                            Text(
                                formatElapsed(elapsedMs),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }

        // Top-left floating Close button (hidden while recording)
        if (!isRecording && countdown == null) {
            Surface(
                shape = CircleShape,
                color = Color(0x88000000),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .size(38.dp)
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .clickable { onClose() },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, "Close Recorder", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }

        // Right-side Option A translucent icon rail (anchored inside bottom camera half)
        if (!isRecording && countdown == null) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RailActionButton(
                    icon = if (effectiveCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                    label = if (effectiveCameraOn) "Cam" else "Off",
                    active = effectiveCameraOn,
                    onClick = {
                        if (!hasCameraPermission) {
                            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                        } else {
                            cameraEnabled = !cameraEnabled
                        }
                    },
                )
                if (effectiveCameraOn) {
                    RailActionButton(
                        icon = Icons.Default.Cameraswitch,
                        label = "Flip",
                        active = false,
                        onClick = { useFrontCamera = !useFrontCamera },
                    )
                }
                if (source == RecorderSource.WEB) {
                    RailActionButton(
                        icon = Icons.Default.Language,
                        label = if (videoFocusEnabled) "Web" else "Focus",
                        active = !videoFocusEnabled,
                        onClick = { videoFocusEnabled = !videoFocusEnabled },
                    )
                }
                RailActionButton(
                    icon = if (listeningMode == ListeningMode.HEADPHONES) Icons.Default.Headphones else Icons.Default.VolumeUp,
                    label = if (listeningMode == ListeningMode.HEADPHONES) "Phone" else "Room",
                    active = listeningMode == ListeningMode.SPEAKERS,
                    onClick = {
                        listeningMode = if (listeningMode == ListeningMode.HEADPHONES) {
                            ListeningMode.SPEAKERS
                        } else {
                            ListeningMode.HEADPHONES
                        }
                    },
                )
                RailActionButton(
                    icon = Icons.Default.Timer,
                    label = if (useCountdown) "3s" else "Off",
                    active = useCountdown,
                    onClick = { useCountdown = !useCountdown },
                )
                RailActionButton(
                    icon = Icons.Default.Tune,
                    label = "More",
                    active = false,
                    onClick = { showOptionsSheet = true },
                )
            }
        }

        // Bottom Reels-style shutter + Play/Pause bar
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xBB09080E), Color(0xF009080E)),
                    ),
                )
                .padding(top = 24.dp, bottom = 14.dp, start = 20.dp, end = 20.dp),
        ) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    // Left: song play/pause button
                    Surface(
                        shape = CircleShape,
                        color = Color(0x44FFFFFF),
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .size(44.dp)
                            .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                            .clickable { toggleSongPlay() },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (mediaPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                "Play or Pause Song",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    // Center: Classic circular shutter with subtle mic-level pulse ring
                    val pulseAlpha = if (isRecording) (0.28f + micLevel * 0.55f).coerceIn(0.25f, 0.85f) else 0.15f
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .clip(CircleShape)
                            .background(
                                if (isRecording) Color(0xFFEF4444).copy(alpha = pulseAlpha * 0.45f)
                                else Color.White.copy(alpha = 0.08f),
                            )
                            .border(
                                width = 3.5.dp,
                                color = if (isRecording) Color(0xFFEF4444) else Color.White,
                                shape = CircleShape,
                            )
                            .clickable(enabled = !isFinishing && countdown == null) {
                                if (!hasMicPermission) {
                                    permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                                    return@clickable
                                }
                                if (isRecording) {
                                    stopCapture()
                                } else if (useCountdown) {
                                    scope.launch {
                                        for (n in 3 downTo 1) {
                                            countdown = n
                                            delay(900L)
                                        }
                                        countdown = null
                                        beginCapture()
                                    }
                                } else {
                                    beginCapture()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isFinishing) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                        } else if (isRecording) {
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFFEF4444)),
                            )
                        } else {
                            Box(
                                Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFEF4444)),
                            )
                        }
                    }
                }

                Text(
                    text = when {
                        isFinishing -> "Preparing Review & Mix…"
                        isRecording -> if (listeningMode == ListeningMode.SPEAKERS) "Recording · Speakers Room Mode" else "Recording · Tap stop to mix"
                        effectiveCameraOn -> "Pick Split, Selfie, or Audio after recording"
                        else -> "Audio-only · Pick visualizer or upload media after recording"
                    },
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Countdown overlay
        if (countdown != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x88000000)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    countdown.toString(),
                    color = Color.White,
                    fontSize = 84.sp,
                    fontWeight = FontWeight.Black,
                )
            }
        }

        // Options bottom sheet (More)
        if (showOptionsSheet) {
            ModalBottomSheet(
                onDismissRequest = { showOptionsSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = Surface1,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("Recorder Options", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                    Text("Listening Mode", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListeningMode.entries.forEach { m ->
                            val selected = listeningMode == m
                            FilterChip(
                                selected = selected,
                                onClick = { listeningMode = m },
                                label = {
                                    Text(if (m == ListeningMode.HEADPHONES) "Headphones" else "Speakers (Room)")
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Pink.copy(alpha = 0.25f),
                                    selectedLabelColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        if (listeningMode == ListeningMode.HEADPHONES) {
                            "Headphones: mixes your isolated vocal + karaoke track with studio Vocal Polish."
                        } else {
                            "Speakers / Room: defaults Music to 0% to prevent speaker echo and uses clean Room Polish."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("SingComfy badge (Split & Selfie)")
                        Switch(checked = showWatermark, onCheckedChange = { showWatermark = it })
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("3s countdown")
                        Switch(checked = useCountdown, onCheckedChange = { useCountdown = it })
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun RailActionButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.clickable { onClick() },
    ) {
        Surface(
            shape = CircleShape,
            color = if (active) Pink.copy(alpha = 0.34f) else Color(0x88000000),
            modifier = Modifier
                .size(36.dp)
                .border(
                    1.dp,
                    if (active) Pink else Color.White.copy(alpha = 0.2f),
                    CircleShape,
                ),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, label, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
        Text(
            label,
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun CameraPreviewBox(
    useFrontCamera: Boolean,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onViewReady: (PreviewView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    var previewView by remember { mutableStateOf<PreviewView?>(null) }

    DisposableEffect(previewView, useFrontCamera, lifecycleOwner) {
        val pv = previewView ?: return@DisposableEffect onDispose {}
        val future = ProcessCameraProvider.getInstance(ctx)
        val executor = ContextCompat.getMainExecutor(ctx)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = pv.surfaceProvider
            }
            val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, selector, preview)
            }
        }, executor)
        onDispose {
            runCatching { future.get().unbindAll() }
        }
    }

    AndroidView(
        factory = { c ->
            PreviewView(c).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                previewView = this
                onViewReady(this)
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun RecorderReviewScreen(
    take: RecordedTake,
    brandIcon: Bitmap?,
    onQueued: () -> Unit,
    onRetake: () -> Unit,
    onDone: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var outputLayout by remember(take) { mutableStateOf(take.defaultOutputLayout) }
    var mix by remember(take) {
        mutableStateOf(
            if (take.listeningMode == ListeningMode.SPEAKERS && take.vocalPcmFile != null) {
                MixSettings.DEFAULT_SPEAKERS
            } else MixSettings.DEFAULT_HEADPHONES,
        )
    }
    var audioConfig by remember(take) {
        mutableStateOf(
            AudioOutputConfig(
                visualizerStyle = VisualizerStyle.BARS,
                showWatermark = take.showWatermark,
                showTitle = false,
                songTitle = take.songTitle,
            ),
        )
    }
    var previewImageBmp by remember(take) { mutableStateOf<Bitmap?>(null) }
    var backdropLabel by remember(take) { mutableStateOf<String?>(null) }

    var playing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportedFile by remember { mutableStateOf<File?>(null) }
    var vizTick by remember { mutableIntStateOf(0) }

    val videoViewRef = remember { AtomicReference<VideoView?>(null) }
    val bgVideoViewRef = remember { AtomicReference<VideoView?>(null) }
    val stemPlayer = remember(take) { AudioStemMixer.LiveStemPreviewPlayer(take) }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val mime = ctx.contentResolver.getType(uri).orEmpty()
        val isVideo = mime.startsWith("video/")
        exportedFile = null
        if (isVideo) {
            previewImageBmp = null
            audioConfig = audioConfig.copy(backdropUri = uri, backdropType = BackdropMediaType.VIDEO)
            backdropLabel = "Video background (loops)"
        } else {
            scope.launch(Dispatchers.IO) {
                val bmp = OutputVideoExporter.decodeScaledImage(ctx, uri, 960)
                withContext(Dispatchers.Main) {
                    previewImageBmp = bmp
                    if (bmp != null) {
                        audioConfig = audioConfig.copy(backdropUri = uri, backdropType = BackdropMediaType.IMAGE)
                        backdropLabel = "Image background"
                    } else {
                        Toast.makeText(ctx, "Could not load selected image.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    DisposableEffect(stemPlayer) {
        stemPlayer.onComplete = {
            Handler(Looper.getMainLooper()).post {
                playing = false
                bgVideoViewRef.get()?.pause()
            }
        }
        onDispose {
            stemPlayer.onComplete = null
            stemPlayer.stop()
        }
    }

    // Drive Audio Mode visualizer preview smoothly while playing (and gentle idle motion)
    LaunchedEffect(outputLayout, playing) {
        if (outputLayout != RecorderLayout.VISUALIZER) return@LaunchedEffect
        while (true) {
            vizTick++
            delay(33L)
        }
    }

    fun stopPreview() {
        videoViewRef.get()?.pause()
        bgVideoViewRef.get()?.pause()
        stemPlayer.stop()
        playing = false
    }

    fun togglePreview() {
        if (playing) {
            stopPreview()
            return
        }
        if (outputLayout == RecorderLayout.VISUALIZER) {
            val pos = stemPlayer.currentPositionMs.let { if (it >= take.durationMs - 200L) 0L else it }
            bgVideoViewRef.get()?.start()
            stemPlayer.start(pos, mix)
            playing = true
        } else {
            val vv = videoViewRef.get() ?: return
            val pos = vv.currentPosition.toLong().let { if (it >= take.durationMs - 200L) 0L else it }
            vv.seekTo(pos.toInt())
            vv.start()
            stemPlayer.start(pos, mix)
            playing = true
        }
    }

    fun updateMix(next: MixSettings) {
        if (exporting) return
        mix = next
        exportedFile = null
        // The audio thread reads both offsets for each chunk without restarting AudioTrack.
        stemPlayer.settings = next
    }

    fun switchOutputLayout(next: RecorderLayout) {
        if (next == outputLayout) return
        stopPreview()
        outputLayout = next
        exportedFile = null
    }

    fun queueSave() {
        if (exporting) return
        stopPreview()
        try {
            RecordingExportService.enqueue(ctx, RecordingExport(take, outputLayout, mix, audioConfig, brandIcon, exportedFile))
        } catch (error: Exception) {
            Toast.makeText(ctx, "Could not start export. Try saving again.", Toast.LENGTH_LONG).show()
            return
        }
        exporting = true
        Toast.makeText(ctx, "Saving in background. You can record again.", Toast.LENGTH_SHORT).show()
        onQueued()
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        queueSave()
    }

    BackHandler(enabled = exporting) { /* Keep the source files until Share finishes. */ }

    fun ensureExported(andThen: (File) -> Unit) {
        if (exporting) return
        exporting = true
        exportProgress = 0.05f
        stopPreview()
        val settings = mix
        val config = audioConfig
        scope.launch(Dispatchers.IO) {
            val outDir = File(ctx.cacheDir, "recordings").apply { mkdirs() }
            val outFile = File(outDir, "export_${System.currentTimeMillis()}.mp4")
            val ok = runCatching {
                OutputVideoExporter.export(
                    context = ctx,
                    take = take,
                    layout = outputLayout,
                    mix = settings,
                    audioConfig = config,
                    brandIcon = brandIcon,
                    outputMp4 = outFile,
                    onProgress = { p -> exportProgress = p },
                )
                true
            }.getOrElse { false }
            withContext(Dispatchers.Main) {
                exporting = false
                exportProgress = 0f
                if (ok && outFile.exists()) {
                    if (mix == settings && audioConfig == config) exportedFile = outFile
                    andThen(outFile)
                } else {
                    Toast.makeText(ctx, "Could not export MP4.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Bg)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Review & Mix", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "${take.songTitle.ifBlank { "SingComfy Cover" }} · ${formatElapsed(take.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDone, enabled = !exporting) {
                Icon(Icons.Default.Close, "Close")
            }
        }

        // Output Mode Selector (choose Split / Selfie / Audio after recording!)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RecorderLayout.entries.forEach { mode ->
                val available = when (mode) {
                    RecorderLayout.SPLIT -> take.hasSplitVideo
                    RecorderLayout.CAMERA -> take.hasCameraVideo
                    RecorderLayout.VISUALIZER -> true
                }
                FilterChip(
                    selected = outputLayout == mode,
                    onClick = { if (available) switchOutputLayout(mode) },
                    enabled = available && !exporting,
                    label = {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text(mode.label, fontWeight = if (outputLayout == mode) FontWeight.Bold else FontWeight.Medium)
                        }
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Pink.copy(alpha = 0.28f),
                        selectedLabelColor = Color.White,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 9:16 Live Preview
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .width(196.dp)
                .aspectRatio(9f / 16f)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                .background(Color(0xFF0C0A12))
                .clickable(enabled = !exporting) { togglePreview() },
            contentAlignment = Alignment.Center,
        ) {
            if (outputLayout == RecorderLayout.VISUALIZER) {
                // Optional looping uploaded video behind the visualizer
                if (audioConfig.backdropType == BackdropMediaType.VIDEO && audioConfig.backdropUri != null) {
                    key(audioConfig.backdropUri) {
                        AndroidView(
                            factory = { c ->
                                VideoView(c).apply {
                                    setVideoURI(audioConfig.backdropUri)
                                    setOnPreparedListener { mp ->
                                        mp.setVolume(0f, 0f)
                                        mp.isLooping = true
                                        seekTo(1)
                                        if (playing) start()
                                    }
                                    bgVideoViewRef.set(this)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                val tick = vizTick
                val bmp = previewImageBmp
                val cfg = audioConfig
                val titlePaint = remember { OutputVideoExporter.titlePaint() }
                Canvas(Modifier.fillMaxSize()) {
                    val c = drawContext.canvas.nativeCanvas
                    val w = size.width
                    val h = size.height
                    if (cfg.backdropType == BackdropMediaType.IMAGE && bmp != null && !bmp.isRecycled) {
                        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
                        VideoRecorderEngine.drawCover(c, bmp, 0f, 0f, w, h, false, paint)
                        c.drawColor(android.graphics.Color.argb(104, 10, 8, 16))
                    } else if (cfg.backdropType == BackdropMediaType.VIDEO) {
                        c.drawColor(android.graphics.Color.argb(104, 10, 8, 16))
                    }
                    RecorderVisualizers.draw(c, cfg.visualizerStyle, stemPlayer.visualizerBins, w, h, tick / 30f)
                    OutputVideoExporter.drawTitle(c, cfg, w, h, titlePaint)
                    if (cfg.showWatermark) {
                        VideoRecorderEngine.drawWatermark(c, w, brandIcon)
                    }
                }
            } else {
                val activeVideoFile = if (outputLayout == RecorderLayout.SPLIT) take.splitVideoFile else take.cameraVideoFile
                if (activeVideoFile != null) {
                    key(activeVideoFile.absolutePath) {
                        AndroidView(
                            factory = { c ->
                                VideoView(c).apply {
                                    setVideoPath(activeVideoFile.absolutePath)
                                    setOnPreparedListener { mp ->
                                        mp.setVolume(0f, 0f)
                                        mp.isLooping = false
                                        seekTo(1)
                                    }
                                    setOnCompletionListener {
                                        stemPlayer.stop()
                                        playing = false
                                    }
                                    videoViewRef.set(this)
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            if (!playing) {
                Surface(shape = CircleShape, color = Color(0xAA0C0A12)) {
                    Icon(
                        Icons.Default.PlayArrow,
                        "Play preview",
                        tint = Color.White,
                        modifier = Modifier.padding(12.dp).size(32.dp),
                    )
                }
            }
        }

        // Audio Mode customization (Visualizer + Image/Video Upload + Badge/Title)
        if (outputLayout == RecorderLayout.VISUALIZER) {
            Surface(shape = RoundedCornerShape(14.dp), color = Surface1) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Audio Output Style", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

                    // Image or Video Upload row
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { mediaPicker.launch(arrayOf("image/*", "video/*")) },
                            enabled = !exporting,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(backdropLabel ?: "Upload Image / Video", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (audioConfig.backdropUri != null) {
                            OutlinedButton(
                                onClick = {
                                    previewImageBmp = null
                                    backdropLabel = null
                                    exportedFile = null
                                    audioConfig = audioConfig.copy(backdropUri = null, backdropType = BackdropMediaType.NONE)
                                },
                                enabled = !exporting,
                            ) {
                                Text("Clear")
                            }
                        }
                    }

                    // 12 Visualizers + Off
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VisualizerStyle.entries.forEach { style ->
                            FilterChip(
                                selected = audioConfig.visualizerStyle == style,
                                onClick = {
                                    exportedFile = null
                                    audioConfig = audioConfig.copy(visualizerStyle = style)
                                },
                                label = { Text(style.label, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Pink.copy(alpha = 0.25f),
                                    selectedLabelColor = Color.White,
                                ),
                            )
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("SingComfy badge", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = audioConfig.showWatermark,
                            onCheckedChange = {
                                exportedFile = null
                                audioConfig = audioConfig.copy(showWatermark = it)
                            },
                        )
                    }

                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Show song title", style = MaterialTheme.typography.bodySmall)
                        Switch(
                            checked = audioConfig.showTitle,
                            onCheckedChange = {
                                exportedFile = null
                                audioConfig = audioConfig.copy(showTitle = it)
                            },
                        )
                    }

                    if (audioConfig.showTitle) {
                        OutlinedTextField(
                            value = audioConfig.songTitle,
                            onValueChange = {
                                exportedFile = null
                                audioConfig = audioConfig.copy(songTitle = it)
                            },
                            label = { Text("Song title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // Mix sliders
        Surface(shape = RoundedCornerShape(14.dp), color = Surface1) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { togglePreview() }, enabled = !exporting, modifier = Modifier.fillMaxWidth()) {
                    Text(if (playing) "Pause mix" else "Play mix")
                }
                if (take.vocalPcmFile == null) Text("No microphone audio was captured.", color = Pink)
                if (take.backingPcmFile == null) Text("No separate music track was captured.", color = Pink)
                if (take.listeningMode == ListeningMode.SPEAKERS && take.vocalPcmFile != null) {
                    Text("Room audio includes sound picked up by the mic. Music controls only the separate track.", style = MaterialTheme.typography.bodySmall)
                }
                if (take.vocalPcmFile != null) MixSliderRow("Voice Volume", "${(mix.vocalVolume * 100).roundToInt()}%", mix.vocalVolume, 0f..2f) {
                    updateMix(mix.copy(vocalVolume = it))
                }
                if (take.backingPcmFile != null) MixSliderRow("Music Volume", "${(mix.musicVolume * 100).roundToInt()}%", mix.musicVolume, 0f..2f) {
                    updateMix(mix.copy(musicVolume = it))
                }
                if (take.vocalPcmFile != null && take.backingPcmFile != null) {
                    SyncRow("Vocal Sync", mix.syncOffsetMs, 500) { updateMix(mix.copy(syncOffsetMs = it)) }
                }
                SyncRow("Audio/Video Sync", mix.audioOffsetMs, 1000) { updateMix(mix.copy(audioOffsetMs = it)) }
                Text("Positive values delay audio. Negative values play it earlier.", style = MaterialTheme.typography.bodySmall)
                if (take.vocalPcmFile != null) {
                    MixSliderRow(
                        if (mix.roomMode) "Room Polish (Clarity)" else "Vocal Polish (Reverb & Clarity)",
                        "${(mix.vocalPolish * 100).roundToInt()}%",
                        mix.vocalPolish,
                        0f..1f,
                    ) {
                        updateMix(mix.copy(vocalPolish = it))
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Speaker / Room Mode (no extra reverb)", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = mix.roomMode, onCheckedChange = { updateMix(mix.copy(roomMode = it)) })
                    }
                }
            }
        }

        if (exporting) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (outputLayout == RecorderLayout.VISUALIZER) {
                        "Rendering Audio Reel… ${(exportProgress * 100).roundToInt()}%"
                    } else {
                        "Exporting MP4…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Pink,
                )
                LinearProgressIndicator(
                    progress = { exportProgress.coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(99.dp)),
                    color = Pink,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onRetake,
                enabled = !exporting,
                modifier = Modifier.weight(1f),
            ) {
                Text("Retake")
            }
            Button(
                onClick = {
                    if (android.os.Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else queueSave()
                },
                enabled = !exporting,
                colors = ButtonDefaults.buttonColors(containerColor = Pink),
                modifier = Modifier.weight(1.2f),
            ) {
                if (exporting) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    Icon(Icons.Default.SaveAlt, null, tint = Color.White, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(if (exporting) "Exporting…" else "Save", color = Color.White)
            }
            OutlinedButton(
                onClick = {
                    val existing = exportedFile
                    val shareFile: (File) -> Unit = { file ->
                        val shareUri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, shareUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(intent, "Share SingComfy Cover"))
                    }
                    if (existing != null && existing.exists()) shareFile(existing) else ensureExported(shareFile)
                },
                enabled = !exporting,
            ) {
                Icon(Icons.Default.Share, "Share", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun SyncRow(label: String, offset: Int, limit: Int, onChange: (Int) -> Unit) {
    MixSliderRow(label, "${if (offset > 0) "+" else ""}$offset ms", offset.toFloat(), -limit.toFloat()..limit.toFloat()) {
        onChange((it / 5f).roundToInt() * 5)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (step in listOf(-20, 0, 20)) {
            OutlinedButton(onClick = { onChange(if (step == 0) 0 else (offset + step).coerceIn(-limit, limit)) }) {
                Text(if (step == 0) "Reset" else "${if (step > 0) "+" else ""}$step ms", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun MixSliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(valueLabel, style = MaterialTheme.typography.bodySmall, color = Pink)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = Pink, activeTrackColor = Pink),
        )
    }
}
