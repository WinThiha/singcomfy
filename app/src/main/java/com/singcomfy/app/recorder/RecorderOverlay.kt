package com.singcomfy.app.recorder

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.PixelCopy
import android.view.TextureView
import android.view.ViewGroup
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.ZoomInMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.R
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.player.PlayerHolder
import com.singcomfy.app.ui.Bg
import com.singcomfy.app.ui.FxPanel
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import com.singcomfy.app.ui.WebHolder
import com.singcomfy.app.ui.rememberMediaThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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

    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    val recorderPrefs = remember(ctx) { ctx.getSharedPreferences("recorder_prefs", Context.MODE_PRIVATE) }
    var hasMicPermission by remember { mutableStateOf(granted(Manifest.permission.RECORD_AUDIO)) }
    var hasCameraPermission by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    var previewAccepted by remember { mutableStateOf(recorderPrefs.getBoolean("setup_accepted", false)) }
    var cameraEnabled by remember { mutableStateOf(recorderPrefs.getBoolean("last_camera_enabled", false) && hasCameraPermission) }
    var micProblem by remember { mutableStateOf<String?>(null) }

    fun refreshPermissions() {
        hasMicPermission = granted(Manifest.permission.RECORD_AUDIO)
        hasCameraPermission = granted(Manifest.permission.CAMERA)
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshPermissions()
        if (!hasMicPermission) {
            previewAccepted = false
            micProblem = "Microphone access is off. If Android stops asking, allow it in app settings."
        } else if (cameraEnabled && !hasCameraPermission) {
            cameraEnabled = false
            Toast.makeText(ctx, "Camera access is off. You can still record audio.", Toast.LENGTH_LONG).show()
        }
    }

    fun choosePreview(withCamera: Boolean) {
        refreshPermissions()
        micProblem = null
        previewAccepted = true
        cameraEnabled = withCamera
        recorderPrefs.edit()
            .putBoolean("setup_accepted", true)
            .putBoolean("last_camera_enabled", withCamera)
            .apply()
        val missing = buildList {
            if (!hasMicPermission) add(Manifest.permission.RECORD_AUDIO)
            if (withCamera && !hasCameraPermission) add(Manifest.permission.CAMERA)
        }
        if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray())
    }

    var useFrontCamera by remember { mutableStateOf(true) }
    val presetStore = remember(ctx) { MixPresetStore(ctx) }
    var customPresets by remember(ctx) { mutableStateOf(presetStore.loadAll()) }
    var vocalStyle by remember { mutableStateOf<StyleSelection>(StyleSelection.Default) }
    var checkedGain by remember { mutableStateOf<Float?>(null) }
    var monitorVoice by remember { mutableStateOf(false) }
    var showWatermark by remember { mutableStateOf(true) }
    var useCountdown by remember { mutableStateOf(true) }
    var showOptionsSheet by remember { mutableStateOf(false) }
    var showCameraFxPanel by remember { mutableStateOf(false) }
    var videoFocusEnabled by remember { mutableStateOf(true) }
    var videoFillZoom by remember { mutableStateOf(false) }
    var liveVisualizerStyle by remember { mutableStateOf(VisualizerStyle.BARS) }
    var liveVinylStyle by remember { mutableStateOf(VinylStyle.CLASSIC) }
    var liveVisualizerPalette by remember { mutableStateOf(VisualizerPalette.NEON) }
    var showLiveVinylPicker by remember { mutableStateOf(false) }
    var showLiveVizPicker by remember { mutableStateOf(false) }

    val engine = remember(ctx) { VideoRecorderEngine(ctx.applicationContext) }
    val brandIcon = remember(ctx) {
        runCatching { BitmapFactory.decodeResource(ctx.resources, R.mipmap.ic_launcher) }.getOrNull()
    }

    var isRecording by remember { mutableStateOf(false) }
    var isFinishing by remember { mutableStateOf(false) }
    var countdown by remember { mutableStateOf<Int?>(null) }
    var countdownJob by remember { mutableStateOf<Job?>(null) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var micLevel by remember { mutableFloatStateOf(0f) }
    var mediaPlaying by remember { mutableStateOf(false) }
    var libraryHasVideo by remember { mutableStateOf(false) }
    var libraryPosMs by remember { mutableLongStateOf(0L) }
    var libraryDurMs by remember { mutableLongStateOf(0L) }
    var libraryScrubMs by remember { mutableStateOf<Long?>(null) }
    var recordedTake by remember { mutableStateOf<RecordedTake?>(null) }
    var frameTick by remember { mutableIntStateOf(0) }

    val currentLibraryUri by PlayerHolder.currentMediaUri.collectAsState()
    val libraryArtBmp = if (source == RecorderSource.LIBRARY) rememberMediaThumbnail(currentLibraryUri, 512) else null

    val cameraPreviewRef = remember { AtomicReference<PreviewView?>(null) }
    val latestRawCameraBmp = remember { AtomicReference<Bitmap?>(null) }
    val latestEffectSourceBmp = remember { AtomicReference<Bitmap?>(null) }
    val libraryTextureRef = remember { AtomicReference<TextureView?>(null) }
    val latestCameraBmp = remember { AtomicReference<Bitmap?>(null) }
    var cameraFx by remember { mutableStateOf(CameraSettings()) }
    var backdropHintDismissed by remember { mutableStateOf(false) }
    var cameraPreviewSize by remember { mutableStateOf(IntSize.Zero) }
    var processed by remember { mutableStateOf<Bitmap?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var cameraRetryGen by remember { mutableIntStateOf(0) }
    val currentCameraFx by rememberUpdatedState(cameraFx)
    val cameraBackdropPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            if (cameraError != null) {
                cameraError = null
                cameraRetryGen++
            }
            cameraFx = cameraFx.copy(
                scene = CameraScene.Replace,
                media = uri,
                backdropFocus = NormalizedPoint.CENTER,
                backdropZoom = 1f,
            )
        }
    }
    var resumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val latestKaraokeBmp = remember { AtomicReference<Bitmap?>(null) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val previewActive = previewAccepted && hasMicPermission && recordedTake == null && !isFinishing
    val effectiveCameraOn = previewActive && resumed && cameraEnabled && hasCameraPermission
    val profiles = remember { Profiles(ctx) }
    var route by remember { mutableStateOf(currentRoute(ctx, engine.activeMic)) }
    var choose by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<DeviceProfile?>(null) }
    var snapshot by remember { mutableStateOf<CaptureSetup?>(null) }
    val cameraKey = if (effectiveCameraOn) "$useFrontCamera/$cameraFx" else null
    val selected = profiles.selected?.takeIf { it.route.key == route.key }
    var fallbackMode by remember(route.key) { mutableStateOf(recommendedMode(mediaOutput(ctx)?.type)) }
    val listeningMode = selected?.mode ?: fallbackMode
    LaunchedEffect(engine) {
        while (true) {
            delay(200)
            val next = currentRoute(ctx, engine.activeMic)
            if (next.key != route.key) {
                monitorVoice = false
                engine.monitorEnabled = false
                if (isRecording) snapshot = snapshot?.copy(changed = true)
                if (countdown != null) {
                    countdownJob?.cancel()
                    countdown = null
                    choose = true
                }
                route = next
            }
        }
    }
    val cameraFxPanelOpen = showCameraFxPanel && effectiveCameraOn && !isRecording && countdown == null
    val cameraPipelineActive = cameraFx.active
    val needCameraFrames = cameraPipelineActive || draft != null || isRecording || countdown != null
    LaunchedEffect(needCameraFrames) {
        if (!needCameraFrames) latestRawCameraBmp.set(null)
    }

    // Render camera effects off Main from ImageAnalysis frames
    // and publish each frame atomically to both the preview and the video encoders.
    LaunchedEffect(effectiveCameraOn, useFrontCamera, recordedTake, cameraPipelineActive, cameraRetryGen) {
        processed = null
        latestCameraBmp.set(null)
        latestEffectSourceBmp.set(null)
        cameraError = null
        if (!effectiveCameraOn || recordedTake != null || !cameraPipelineActive) return@LaunchedEffect
        val studio = CameraStudio(ctx.applicationContext)
        var lastFrame: Bitmap? = null
        var lastFx: CameraSettings? = null
        try {
            while (true) {
                val start = android.os.SystemClock.uptimeMillis()
                val fx = cameraFx
                val rawAnalysis = latestRawCameraBmp.get()
                val frame = rawAnalysis ?: cameraPreviewRef.get()?.bitmap
                if (rawAnalysis == null && frame != null) latestEffectSourceBmp.set(frame)
                if (frame != null && (frame !== lastFrame || fx != lastFx)) {
                    val next = withContext(Dispatchers.Default) {
                        val scale = minOf(1f, 720f / maxOf(frame.width, frame.height))
                        val scaled = if (scale < 0.999f) {
                            Bitmap.createScaledBitmap(
                                frame,
                                (frame.width * scale).roundToInt().coerceAtLeast(1),
                                (frame.height * scale).roundToInt().coerceAtLeast(1),
                                true,
                            )
                        } else {
                            frame
                        }
                        studio.render(scaled, fx, backdropFocus = fx.backdropFocus)
                    }
                    lastFrame = frame
                    lastFx = fx
                    if (fx.active == cameraFx.active && fx.scene == cameraFx.scene && fx.media == cameraFx.media) {
                        processed = next
                        latestCameraBmp.set(next)
                    }
                }
                delay((33L - (android.os.SystemClock.uptimeMillis() - start)).coerceAtLeast(1L))
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (error: Exception) {
            android.util.Log.e("CameraStudio", "Camera effect failed", error)
            processed = null
            latestCameraBmp.set(null)
            cameraError = "Camera effect unavailable. Change the effect or reset camera effects."
        } catch (error: LinkageError) {
            android.util.Log.e("CameraStudio", "Camera processing linkage error", error)
            processed = null
            latestCameraBmp.set(null)
            cameraError = "Camera processing is unavailable on this device. Reset camera effects."
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Default) { studio.close() }
        }
    }

    // Pre-arm the tap only for an active recorder preview.
    DisposableEffect(source, engine, previewActive, resumed) {
        if (!previewActive || !resumed) return@DisposableEffect onDispose {}
        if (source == RecorderSource.LIBRARY) {
            PlayerHolder.recorderAudioTap = { rate, channels, pcm, offset, count, ns ->
                if (!engine.checking) engine.pushBackingPcm(rate, channels, pcm, offset, count, ns)
            }
        } else {
            WebHolder.recordAudioTap = { rate, pcm, ms -> if (!engine.checking) engine.pushWebBackingPcm(rate, pcm, ms) }
            WebHolder.setRecordTap(true)
        }
        onDispose {
            if (source == RecorderSource.LIBRARY) {
                PlayerHolder.recorderAudioTap = null
            } else {
                WebHolder.recordAudioTap = null
                WebHolder.setRecordTap(false)
            }
        }
    }

    // Apply Auto Video Focus (cinema fill) on YouTube/web so lyrics are large & uncluttered
    LaunchedEffect(source, videoFocusEnabled, videoFillZoom, previewActive) {
        if (source == RecorderSource.WEB) {
            val active = previewActive && videoFocusEnabled
            WebHolder.setVideoFocus(active, videoFillZoom)
        }
    }

    // Ensure active recording encoders & mic monitor always stop if Activity/overlay is disposed
    DisposableEffect(engine) {
        engine.onMonitorAutoDisabled = {
            mainHandler.post { monitorVoice = false }
        }
        onDispose {
            engine.onMonitorAutoDisabled = null
            if (source == RecorderSource.WEB) WebHolder.setVideoFocus(false, false)
            libraryTextureRef.get()?.let { tv ->
                runCatching { PlayerHolder.get(ctx).clearVideoTextureView(tv) }
            }
            engine.cancelRecording()
            engine.stopMicMonitor()
        }
    }

    // Never allow live voice monitoring on Speakers or while reviewing a take
    LaunchedEffect(listeningMode, recordedTake) {
        if (listeningMode != ListeningMode.HEADPHONES || recordedTake != null) {
            monitorVoice = false
            engine.monitorEnabled = false
        }
    }

    // Reset sound-check gain only when listening mode actually changes
    var lastCheckedMode by remember { mutableStateOf(listeningMode) }
    LaunchedEffect(listeningMode) {
        if (listeningMode != lastCheckedMode) {
            lastCheckedMode = listeningMode
            checkedGain = null
            engine.monitorGain = 1f
        }
    }

    // Reload custom presets whenever returning from Review & Mix
    LaunchedEffect(recordedTake) {
        if (recordedTake == null) {
            customPresets = presetStore.loadAll()
            if (vocalStyle is StyleSelection.Custom && presetStore.find(vocalStyle) == null) {
                vocalStyle = StyleSelection.Default
            }
            engine.monitorStyle = vocalStyle
            engine.monitorMix = presetStore.staticPreset(vocalStyle, ListeningMode.HEADPHONES)
        }
    }

    // Periodic UI + frame bitmap capture loop (runs on Main so PreviewView.bitmap / PixelCopy work safely)
    LaunchedEffect(previewActive, resumed, isRecording, effectiveCameraOn, source) {
        if (!previewActive || !resumed) return@LaunchedEffect
        val activity = ctx.findActivity()
        while (true) {
            if (isRecording) {
                micLevel = engine.micLevel
            }
            mediaPlaying = if (source == RecorderSource.LIBRARY) {
                val p = PlayerHolder.get(ctx)
                libraryHasVideo = p.currentTracks.containsType(C.TRACK_TYPE_VIDEO) || p.videoSize.width > 0
                libraryPosMs = p.currentPosition.coerceAtLeast(0L)
                libraryDurMs = p.duration.coerceAtLeast(0L)
                p.isPlaying
            } else {
                WebHolder.mediaPlaying.value
            }
            if (!effectiveCameraOn || (source == RecorderSource.LIBRARY && !libraryHasVideo)) {
                frameTick++
            }
            if (isRecording && effectiveCameraOn) {
                if (!cameraPipelineActive) (latestRawCameraBmp.get() ?: cameraPreviewRef.get()?.bitmap)?.let { latestCameraBmp.set(it) }
                if (source == RecorderSource.LIBRARY) {
                    if (libraryHasVideo) {
                        libraryTextureRef.get()?.bitmap?.let { latestKaraokeBmp.set(it) }
                    } else {
                        latestKaraokeBmp.set(null)
                    }
                } else if (activity != null) {
                    val wv = WebHolder.currentWebView()
                    if (wv != null && wv.isShown && wv.width > 16 && wv.height > 16) {
                        val loc = IntArray(2)
                        wv.getLocationInWindow(loc)
                        val norm = WebHolder.recordVideoRect.value
                        // PixelCopy reads the activity window. Round edges independently and
                        // intersect with the WebView to exclude pixels outside its bounds.
                        val crop = Rect(
                            loc[0] + ((norm?.left ?: 0f) * wv.width).roundToInt(),
                            loc[1] + ((norm?.top ?: 0f) * wv.height).roundToInt(),
                            loc[0] + ((norm?.right ?: 1f) * wv.width).roundToInt(),
                            loc[1] + ((norm?.bottom ?: 1f) * wv.height).roundToInt(),
                        )
                        if (crop.intersect(loc[0], loc[1], loc[0] + wv.width, loc[1] + wv.height) &&
                            crop.width() > 16 && crop.height() > 16
                        ) {
                            val bmp = Bitmap.createBitmap(crop.width().coerceAtMost(720), crop.height().coerceAtMost(720), Bitmap.Config.ARGB_8888)
                            runCatching {
                                PixelCopy.request(
                                    activity.window,
                                    crop,
                                    bmp,
                                    { res ->
                                        if (res == PixelCopy.SUCCESS && isRecording && resumed && wv === WebHolder.currentWebView()) {
                                            latestKaraokeBmp.set(bmp)
                                        }
                                    },
                                    mainHandler,
                                )
                            }
                        }
                    }
                }
            }
            delay(if (isRecording || !effectiveCameraOn) 33L else 250L)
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
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !previewAccepted || !granted(Manifest.permission.RECORD_AUDIO) || !engine.micReady
        ) {
            Toast.makeText(ctx, "Microphone not ready. Try again.", Toast.LENGTH_SHORT).show()
            return
        }
        val rawTitle = songTitle.trim()
        val audioOnlyLibrary = source == RecorderSource.LIBRARY && !libraryHasVideo
        if (audioOnlyLibrary) latestKaraokeBmp.set(null)
        val active = currentRoute(ctx, engine.activeMic)
        if (active.key != route.key) {
            route = active
            choose = true
            return
        }
        val profile = selected
        snapshot = CaptureSetup(profile ?: DeviceProfile(active, listeningMode), cameraKey, activeRoute = active)
        engine.startRecording(
            cameraEnabled = effectiveCameraOn,
            listeningMode = listeningMode,
            songTitle = rawTitle.ifEmpty { "SingComfy Cover" },
            showWatermark = showWatermark,
            style = vocalStyle,
            checkedGain = checkedGain,
            preferCameraLayout = audioOnlyLibrary,
            initialLayout = null,
            initialVisualizerStyle = liveVisualizerStyle,
            initialVinylStyle = liveVinylStyle,
            initialPalette = liveVisualizerPalette,
            initialCameraEffects = CameraEffectsSnapshot(
                look = cameraFx.look,
                strength = cameraFx.strength,
                light = cameraFx.light,
                scene = cameraFx.scene,
                backdropZoom = cameraFx.backdropZoom,
            ),
            initialBackdropFocus = cameraFx.backdropFocus,
            initialBackdropUri = cameraFx.media,
            initialBackdropType = cameraFx.media?.let { fxMedia ->
                if (runCatching { ctx.contentResolver.getType(fxMedia) }.getOrNull()?.startsWith("video/") == true) {
                    BackdropMediaType.VIDEO
                } else {
                    BackdropMediaType.IMAGE
                }
            } ?: BackdropMediaType.NONE,
        ) {
            VideoRecorderEngine.FrameSnapshot(
                showWatermark = showWatermark,
                cameraBitmap = if (effectiveCameraOn) latestCameraBmp.get() else null,
                rawCameraBitmap = if (effectiveCameraOn) {
                    latestRawCameraBmp.get() ?: if (cameraPipelineActive) latestEffectSourceBmp.get() else latestCameraBmp.get()
                } else null,
                // CameraX PreviewView already mirrors the front camera.
                mirrorCamera = false,
                karaokeBitmap = if (effectiveCameraOn && !audioOnlyLibrary) latestKaraokeBmp.get() else null,
                brandIcon = brandIcon,
                artworkBitmap = if (audioOnlyLibrary) libraryArtBmp else null,
                songTitle = rawTitle,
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
                    recordedTake = take.copy(setup = snapshot)
                } else {
                    Toast.makeText(ctx, "Recording was too short or failed to encode.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun interruptCapture() {
        countdownJob?.cancel()
        countdown = null
        monitorVoice = false
        engine.monitorEnabled = false
        if (engine.checking) engine.cancelRecording()
        draft = null
        if (isRecording) stopCapture()
    }

    val interrupt by rememberUpdatedState(::interruptCapture)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    refreshPermissions()
                    resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    interrupt()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LifecycleResumeEffect(engine, previewActive) {
        var listening = previewActive && granted(Manifest.permission.RECORD_AUDIO)
        if (listening) {
            engine.startMicMonitor {
                mainHandler.post {
                    if (listening) {
                        interrupt()
                        previewAccepted = false
                        micProblem = "Microphone unavailable. Check microphone privacy controls and other apps, then try again."
                    }
                }
            }
        }
        onPauseOrDispose {
            listening = false
            monitorVoice = false
            engine.monitorEnabled = false
            engine.stopMicMonitor()
        }
    }

    BackHandler {
        if (recordedTake != null) {
            recordedTake?.cleanupTempFiles()
            recordedTake = null
        } else if (showCameraFxPanel) {
            showCameraFxPanel = false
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
            profiles = profiles,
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

    if (!previewAccepted || !hasMicPermission) {
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("Set up your recording") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("The microphone starts in preview for live levels, sound checks and optional headphone monitoring. Only takes and checks create temporary recordings. Leaving the app stops capture.")
                    Text("You can turn the camera on or off anytime inside Recorder. Backgrounds and hand tracking for clap checks run on this device.")
                    micProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosePreview(withCamera = true) }) { Text("Mic and camera") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = onClose) { Text("Cancel") }
                    TextButton(onClick = { choosePreview(withCamera = false) }) { Text("Mic only") }
                }
            },
        )
        return
    }

    // Unified Option A ("Reels Native") Split View Recording Stage
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF09080E))
            .then(if (cameraFxPanelOpen) Modifier else Modifier.statusBarsPadding()),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) {},
        )
        Column(Modifier.fillMaxSize()) {
            // Top 44%: live karaoke video (collapses to 0.dp while live Camera Effects panel is open
            // so WebView/TextureView stays attached without reloading while camera fills top half)
            Box(
                if (cameraFxPanelOpen) {
                    Modifier.fillMaxWidth().requiredHeight(0.dp).clipToBounds()
                } else {
                    Modifier.fillMaxWidth().weight(0.44f).background(Color.Black).clipToBounds()
                },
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
                    if (!libraryHasVideo) {
                        // Styled Audio-Only Stage instead of a dead black TextureView box
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color(0xFF1A1128), Color(0xFF0E0B16)),
                                    ),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            val art = libraryArtBmp
                            if (art != null && !art.isRecycled) {
                                androidx.compose.foundation.Image(
                                    bitmap = art.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                    alpha = 0.22f,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(horizontal = 24.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(104.dp)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(Brush.linearGradient(listOf(Pink.copy(alpha = 0.7f), Color(0xFF8B5CF6))))
                                        .border(1.5.dp, Pink.copy(alpha = 0.55f), RoundedCornerShape(20.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (art != null && !art.isRecycled) {
                                        androidx.compose.foundation.Image(
                                            bitmap = art.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.MusicNote,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(44.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    songTitle.ifBlank { "Local Track" },
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (isRecording) "Recording audio track" else "Audio track · Selfie & Audio ready",
                                    color = Color.White.copy(alpha = 0.65f),
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }

                // 1-tap Fit / Fill Zoom pill at top-right of video pane (mirrors top-left X button)
                if (source == RecorderSource.WEB && videoFocusEnabled && !isRecording && countdown == null && !cameraFxPanelOpen) {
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
            if (!cameraFxPanelOpen) {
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
            }

            // Bottom 56% (or top 55% while editing Camera Effects): live camera OR audio-only studio preview
            val canAdjustBackdrop = cameraFxPanelOpen && cameraFx.scene == CameraScene.Replace && cameraFx.media != null
            val bgAdjusted = canAdjustBackdrop && (
                cameraFx.backdropZoom > 1.01f ||
                    kotlin.math.abs(cameraFx.backdropFocus.x - 0.5f) > 0.01f ||
                    kotlin.math.abs(cameraFx.backdropFocus.y - 0.5f) > 0.01f
                )
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(if (cameraFxPanelOpen) 0.55f else 0.56f)
                    .background(Color(0xFF0C0A14))
                    .clipToBounds()
                    .onSizeChanged { cameraPreviewSize = it }
                    .pointerInput(canAdjustBackdrop) {
                        if (!canAdjustBackdrop) return@pointerInput
                        detectTransformGestures { _, pan, zoom, _ ->
                            val w = cameraPreviewSize.width.coerceAtLeast(1).toFloat()
                            val h = cameraPreviewSize.height.coerceAtLeast(1).toFloat()
                            val fxNow = currentCameraFx
                            val newZoom = (fxNow.backdropZoom * zoom).coerceIn(1f, 3f)
                            val newFx = (fxNow.backdropFocus.x - (pan.x / w) / newZoom).coerceIn(0f, 1f)
                            val newFy = (fxNow.backdropFocus.y - (pan.y / h) / newZoom).coerceIn(0f, 1f)
                            backdropHintDismissed = true
                            cameraFx = fxNow.copy(
                                backdropZoom = newZoom,
                                backdropFocus = NormalizedPoint(newFx, newFy),
                            )
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (effectiveCameraOn) {
                    CameraPreviewBox(
                        useFrontCamera = useFrontCamera,
                        enableAnalysis = cameraPipelineActive || draft != null || isRecording || countdown != null,
                        lifecycleOwner = lifecycleOwner,
                        onViewReady = { cameraPreviewRef.set(it) },
                        onViewDisposed = { pv ->
                            cameraPreviewRef.compareAndSet(pv, null)
                            latestRawCameraBmp.set(null)
                            latestEffectSourceBmp.set(null)
                        },
                        onFrame = { bmp ->
                            latestRawCameraBmp.set(bmp)
                            if (!cameraPipelineActive && (isRecording || draft != null)) {
                                latestCameraBmp.set(bmp)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (cameraPipelineActive) {
                        processed?.let {
                            androidx.compose.foundation.Image(
                                it.asImageBitmap(),
                                null,
                                Modifier.fillMaxSize(),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            )
                        }
                        if (processed == null || cameraError != null) {
                            Surface(
                                shape = RoundedCornerShape(99.dp),
                                color = Color(0xCC0C0A14),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                Text(
                                    cameraError ?: "Applying effect...",
                                    color = if (cameraError != null) Pink else Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                    if (canAdjustBackdrop && !backdropHintDismissed) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0xB80C0A14),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 8.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(99.dp)),
                        ) {
                            Text(
                                "Pinch to zoom · Drag to move",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            )
                        }
                    }
                    if (bgAdjusted) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0xCC0C0A14),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 12.dp, bottom = 12.dp)
                                .border(1.dp, Pink.copy(alpha = 0.55f), RoundedCornerShape(99.dp))
                                .clickable {
                                    cameraFx = cameraFx.copy(
                                        backdropFocus = NormalizedPoint.CENTER,
                                        backdropZoom = 1f,
                                    )
                                },
                        ) {
                            Text(
                                "Reset bg",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                } else {
                    // Clean live visualizer meter when camera is off (respects user's selected style & palette)
                    val tick = frameTick
                    Canvas(Modifier.fillMaxSize()) {
                        val c = drawContext.canvas.nativeCanvas
                        RecorderVisualizers.draw(
                            c,
                            liveVisualizerStyle,
                            engine.visualizerBins,
                            size.width,
                            size.height,
                            tick / 30f,
                            liveVisualizerPalette,
                            engine.visualizerPeaks,
                            engine.bassEnergy,
                        )
                    }
                    if (!isRecording) Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0xAA100E1B),
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                    ) {
                        Text(
                            "Mic on · Audio-only mode",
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

            // Bottom 45%: live Camera Effects studio panel (camera stays unobstructed above!)
            if (cameraFxPanelOpen) {
                Surface(
                    color = Surface1,
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    modifier = Modifier.fillMaxWidth().weight(0.45f),
                ) {
                    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Camera effects", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Button(
                                onClick = { showCameraFxPanel = false },
                                colors = ButtonDefaults.buttonColors(containerColor = Pink),
                            ) {
                                Text("Done", color = Color.White)
                            }
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CameraStudioControls(
                                fx = cameraFx,
                                onPickBackground = { cameraBackdropPicker.launch(arrayOf("image/*", "video/*")) },
                            ) {
                                if (cameraError != null) {
                                    cameraError = null
                                    cameraRetryGen++
                                }
                                cameraFx = it
                            }
                            cameraError?.let { Text(it, color = Pink, style = MaterialTheme.typography.bodySmall) }
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
        }

        // Top-left floating Close button (hidden while recording or in Camera Effects panel)
        if (!isRecording && countdown == null && !cameraFxPanelOpen) {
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
        if (!isRecording && countdown == null && !cameraFxPanelOpen) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = if (source == RecorderSource.LIBRARY) 156.dp else 112.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RailActionButton(
                    icon = if (effectiveCameraOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                    label = if (effectiveCameraOn) "Cam" else "Off",
                    active = effectiveCameraOn,
                    onClick = {
                        choosePreview(withCamera = !effectiveCameraOn)
                    },
                )
                if (effectiveCameraOn) {
                    RailActionButton(
                        icon = Icons.Default.Cameraswitch,
                        label = "Flip",
                        active = false,
                        onClick = { useFrontCamera = !useFrontCamera },
                    )
                    RailActionButton(
                        icon = Icons.Default.AutoAwesome,
                        label = "FX",
                        active = cameraFx.active,
                        onClick = { showCameraFxPanel = true },
                    )
                }
                val railFx by FxState.params.collectAsState()
                val vocalCutOn = railFx.vocalRemoval > 0.05f
                RailActionButton(
                    icon = Icons.Default.MusicNote,
                    label = if (vocalCutOn) "No Voc" else "Vocals",
                    active = vocalCutOn,
                    onClick = {
                        FxState.update { it.copy(vocalRemoval = if (it.vocalRemoval > 0.05f) 0f else 0.85f) }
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

        // Bottom Reels-style shutter + Play/Pause bar (hidden while editing Camera Effects)
        if (!cameraFxPanelOpen) Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xBB09080E), Color(0xF009080E)),
                    ),
                )
                .navigationBarsPadding()
                .padding(top = 24.dp, bottom = 14.dp, start = 20.dp, end = 20.dp),
        ) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!isRecording && countdown == null) {
                    Column(Modifier.fillMaxWidth().padding(end = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProfileSelector(profiles, selected, listeningMode, route, cameraKey, choose,
                            { choose = it }, { fallbackMode = it }, {
                                pausePlayback()
                                monitorVoice = false
                                engine.monitorEnabled = false
                                draft = it
                            })
                    }
                    draft?.let { initial ->
                        ProfileSetup(initial, profiles, route, cameraKey, hasMicPermission && engine.micReady, engine,
                            { latestCameraBmp.get() }, { draft = null })
                    }
                }
                if (source == RecorderSource.LIBRARY && !isRecording && countdown == null && libraryDurMs > 0L) {
                    val displayPos = (libraryScrubMs ?: libraryPosMs).coerceIn(0L, libraryDurMs)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0x33FFFFFF),
                            modifier = Modifier
                                .size(32.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .clickable {
                                    PlayerHolder.get(ctx).seekTo(0L)
                                    libraryPosMs = 0L
                                },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Replay, "Restart track", tint = Color.White, modifier = Modifier.size(17.dp))
                            }
                        }
                        Text(formatElapsed(displayPos), color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Slider(
                            value = displayPos.toFloat(),
                            onValueChange = { libraryScrubMs = it.toLong() },
                            onValueChangeFinished = {
                                libraryScrubMs?.let { pos ->
                                    PlayerHolder.get(ctx).seekTo(pos)
                                    libraryPosMs = pos
                                }
                                libraryScrubMs = null
                            },
                            valueRange = 0f..libraryDurMs.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = Pink,
                                activeTrackColor = Pink,
                                inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                            ),
                            modifier = Modifier.weight(1f).height(26.dp),
                        )
                        Text(formatElapsed(libraryDurMs), color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp)
                    }
                }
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

                    if (!isRecording && countdown == null) {
                        ProfileButton(selected, listeningMode, profiles.all.isEmpty(), Modifier.align(Alignment.CenterEnd)) {
                            choose = true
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
                            .clickable(enabled = !isFinishing && countdown == null &&
                                (isRecording || !effectiveCameraOn || !cameraPipelineActive || (processed != null && cameraError == null))) {
                                if (isRecording) {
                                    stopCapture()
                                } else if (useCountdown) {
                                    countdownJob = scope.launch {
                                        for (n in 3 downTo 1) {
                                            countdown = n
                                            delay(900L)
                                            if (countdown == null) return@launch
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
                        isFinishing -> "Preparing Review & Mix..."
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
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text("Recorder Options", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (effectiveCameraOn) {
                        OutlinedButton(
                            onClick = {
                                showOptionsSheet = false
                                showCameraFxPanel = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (cameraFx.active) "Camera effects · Active (Live preview)" else "Camera effects (Live preview)",
                            )
                        }
                        cameraError?.let { Text(it, color = Pink) }
                    }

                    OutlinedButton(onClick = { showOptionsSheet = false; choose = true }) {
                        Text("Device profile · ${selected?.name ?: listeningMode.label}")
                    }
                    if (source == RecorderSource.WEB) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Focus mode (hide browser chrome)", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = videoFocusEnabled,
                                onCheckedChange = { videoFocusEnabled = it },
                            )
                        }
                    }
                    Text(
                        if (listeningMode == ListeningMode.HEADPHONES) {
                            "Headphones: mixes your isolated vocal + karaoke track with your chosen Vocal Style."
                        } else {
                            "Speakers / Room: defaults Music to 0% to prevent speaker echo and uses a clean room mix."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    PreRecordAudioSection(
                        listeningMode = listeningMode,
                        style = vocalStyle,
                        customPresets = customPresets,
                        onStyleChange = {
                            vocalStyle = it
                            engine.monitorStyle = it
                            engine.monitorMix = presetStore.staticPreset(it, ListeningMode.HEADPHONES)
                        },
                        checkedGain = checkedGain,
                        onCheckedGainChange = {
                            checkedGain = it
                            engine.monitorGain = it ?: 1f
                        },
                        monitorEnabled = monitorVoice,
                        onMonitorChange = { enabled ->
                            val hasHeadphones = VideoRecorderEngine.hasHeadphoneOutputRoute(ctx)
                            val allow = enabled && listeningMode == ListeningMode.HEADPHONES && recordedTake == null && hasHeadphones
                            if (enabled && !hasHeadphones) {
                                Toast.makeText(ctx, "Connect headphones to use live voice monitoring.", Toast.LENGTH_SHORT).show()
                            }
                            monitorVoice = allow
                            engine.monitorStyle = vocalStyle
                            engine.monitorMix = presetStore.staticPreset(vocalStyle, ListeningMode.HEADPHONES)
                            engine.monitorGain = checkedGain ?: 1f
                            engine.monitorEnabled = allow
                        },
                        hasMicPermission = hasMicPermission,
                        isRecording = isRecording,
                        micPeakProvider = { engine.micPeakLevel },
                    )

                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    Text("Song Key & EQ", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    val songFx by FxState.params.collectAsState()
                    Surface(shape = RoundedCornerShape(14.dp), color = Surface2) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            FxPanel(songFx, compact = true, showTempo = true)
                        }
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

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

                    Text("Visualizer & Vinyl Style", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    ActiveStyleRow(
                        label = "Visualizer",
                        valueLabel = liveVisualizerStyle.label,
                        palette = liveVisualizerPalette,
                        visualizerStyle = liveVisualizerStyle,
                        onClick = { showLiveVizPicker = true },
                    )
                    ActiveStyleRow(
                        label = "Vinyl Card",
                        valueLabel = liveVinylStyle.label,
                        palette = liveVisualizerPalette,
                        vinylStyle = liveVinylStyle,
                        onClick = { showLiveVinylPicker = true },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        VisualizerPalette.entries.forEach { pal ->
                            val colors = RecorderVisualizers.colorsFor(pal)
                            val active = liveVisualizerPalette == pal
                            Box(
                                Modifier
                                    .size(if (active) 28.dp else 24.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(Color(colors.accent), Color(colors.primary), Color(colors.secondary))))
                                    .border(if (active) 2.dp else 1.dp, if (active) Color.White else Color.White.copy(alpha = 0.25f), CircleShape)
                                    .clickable { liveVisualizerPalette = pal },
                            )
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
    if (showLiveVinylPicker) {
        VinylStylePickerDialog(
            selected = liveVinylStyle,
            palette = liveVisualizerPalette,
            songTitle = songTitle,
            backdrop = if (source == RecorderSource.LIBRARY && !libraryHasVideo) libraryArtBmp else null,
            backdropFocus = NormalizedPoint.CENTER,
            onSelect = { liveVinylStyle = it },
            onPaletteChange = { liveVisualizerPalette = it },
            onDismiss = { showLiveVinylPicker = false },
        )
    }
    if (showLiveVizPicker) {
        VisualizerStylePickerDialog(
            selected = liveVisualizerStyle,
            palette = liveVisualizerPalette,
            onSelect = { liveVisualizerStyle = it },
            onPaletteChange = { liveVisualizerPalette = it },
            onDismiss = { showLiveVizPicker = false },
        )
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
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) { onClick() },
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
    enableAnalysis: Boolean,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onViewReady: (PreviewView) -> Unit,
    onViewDisposed: (PreviewView) -> Unit,
    onFrame: (Bitmap) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    val latestOnFrame by rememberUpdatedState(onFrame)

    DisposableEffect(previewView) {
        val pv = previewView ?: return@DisposableEffect onDispose {}
        onDispose { onViewDisposed(pv) }
    }

    LifecycleResumeEffect(previewView, useFrontCamera, enableAnalysis, lifecycleOwner = lifecycleOwner) {
        val pv = previewView ?: return@LifecycleResumeEffect onPauseOrDispose {}
        val disposed = AtomicBoolean(false)
        val future = ProcessCameraProvider.getInstance(ctx)
        val executor = ContextCompat.getMainExecutor(ctx)
        val analysisExecutor = if (enableAnalysis) Executors.newSingleThreadExecutor() else null
        future.addListener({
            if (disposed.get()) return@addListener
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build(),
                )
                .build()
                .also {
                    it.surfaceProvider = pv.surfaceProvider
                }
            val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            if (enableAnalysis && analysisExecutor != null) {
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(960, 720),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                                ),
                            )
                            .build(),
                    )
                    .build()
                    .also { ia ->
                        ia.setAnalyzer(analysisExecutor) { imageProxy ->
                            try {
                                val raw = imageProxy.toBitmap()
                                val rot = imageProxy.imageInfo.rotationDegrees
                                val oriented = if (rot != 0 || useFrontCamera) {
                                    val m = Matrix()
                                    if (rot != 0) m.postRotate(rot.toFloat())
                                    if (useFrontCamera) m.postScale(-1f, 1f)
                                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also {
                                        if (it !== raw) raw.recycle()
                                    }
                                } else {
                                    raw
                                }
                                if (!disposed.get()) latestOnFrame(oriented)
                            } catch (_: Exception) {
                            } finally {
                                imageProxy.close()
                            }
                        }
                    }
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                }.onFailure {
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, selector, preview)
                    }
                }
            } else {
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, preview)
                }
            }
        }, executor)
        onPauseOrDispose {
            disposed.set(true)
            if (future.isDone) runCatching { future.get().unbindAll() }
            analysisExecutor?.shutdown()
        }
    }

    AndroidView(
        factory = { c ->
            PreviewView(c).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                clipChildren = true
                clipToPadding = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                        outline.setRect(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
                previewView = this
                onViewReady(this)
            }
        },
        modifier = modifier.clipToBounds(),
    )
}

@Composable
internal fun RecorderReviewScreen(
    take: RecordedTake,
    brandIcon: Bitmap?,
    onQueued: () -> Unit,
    onRetake: () -> Unit,
    onDone: () -> Unit,
    profiles: Profiles? = null,
    checkResult: ((MixSettings) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val presetStore = remember(ctx) { MixPresetStore(ctx) }
    var customPresets by remember(take) { mutableStateOf(presetStore.loadAll()) }
    var activeStyle by remember(take) {
        val raw = take.style
        val resolved = if (raw is StyleSelection.Custom && presetStore.find(raw) == null) {
            StyleSelection.Default
        } else raw
        mutableStateOf(resolved)
    }
    var outputLayout by remember(take) { mutableStateOf(take.defaultOutputLayout) }
    var mix by remember(take) {
        val base = presetStore.staticPreset(activeStyle, take.listeningMode)
        val initial = take.setup?.apply(base) ?: base
        mutableStateOf(
            if (take.checkedGain != null && checkResult == null) initial.copy(vocalVolume = take.checkedGain) else initial,
        )
    }
    var analysis by remember(take) { mutableStateOf<StudioAnalysis?>(null) }
    var original by remember(take) { mutableStateOf(false) }
    var loop by remember(take) { mutableStateOf(checkResult != null) }
    var currentPosMs by remember(take) { mutableLongStateOf(0L) }
    var locked by remember(take) { mutableStateOf(setOf<MixParam>()) }
    var beforeMix by remember(take) { mutableStateOf<MixSettings?>(null) }
    var mixChanges by remember(take) { mutableStateOf<List<String>>(emptyList()) }
    var mixMessage by remember(take) { mutableStateOf("") }
    var activeDockTab by remember(take) { mutableStateOf<ReviewDockTab?>(ReviewDockTab.STYLE) }
    var fineTuneOpen by remember(take) { mutableStateOf(false) }
    var fineTuneGroup by remember(take) { mutableStateOf(MixGroup.CLEAN) }
    val timing = remember(take) { take.setup?.let { ReviewTiming(it, profiles?.previous(it)) } }
    var audioConfig by remember(take) {
        mutableStateOf(
            AudioOutputConfig(
                visualizerStyle = take.initialVisualizerStyle,
                visualizerPalette = take.initialPalette,
                vinylStyle = take.initialVinylStyle,
                aspect = take.initialAspect,
                pipCorner = take.initialPipCorner,
                cardPos = take.initialCardPos,
                pipPos = take.initialPipPos,
                backdropFocus = take.initialBackdropFocus,
                showWatermark = take.showWatermark,
                showTitle = take.initialLayout == RecorderLayout.VINYL_CARD,
                songTitle = take.songTitle,
                backdropUri = take.initialBackdropUri,
                backdropType = take.initialBackdropType,
                cameraEffects = take.initialCameraEffects,
            ),
        )
    }
    var rawBackdropBmp by remember(take) { mutableStateOf<Bitmap?>(null) }
    var previewImageBmp by remember(take) { mutableStateOf<Bitmap?>(null) }
    var pendingCropBmp by remember(take) { mutableStateOf<Bitmap?>(null) }
    var pendingCropUri by remember(take) { mutableStateOf<Uri?>(null) }
    var pendingCropInitial by remember(take) { mutableStateOf(CropTransform()) }

    val activeCropAspect = if (outputLayout == RecorderLayout.VINYL_CARD) {
        1f
    } else {
        audioConfig.aspect.width.toFloat() / audioConfig.aspect.height.toFloat()
    }
    LaunchedEffect(take.initialBackdropUri, take.initialBackdropType) {
        if (take.initialBackdropUri != null && take.initialBackdropType == BackdropMediaType.IMAGE) {
            rawBackdropBmp = withContext(Dispatchers.IO) {
                OutputVideoExporter.decodeScaledImage(ctx, take.initialBackdropUri, 1600)
            }
        }
    }
    LaunchedEffect(rawBackdropBmp, activeCropAspect, audioConfig.backdropCrop) {
        val raw = rawBackdropBmp ?: return@LaunchedEffect
        if (raw.isRecycled) return@LaunchedEffect
        val baked = withContext(Dispatchers.Default) {
            ImageCropper.renderCropped(raw, activeCropAspect, audioConfig.backdropCrop, 960)
        }
        previewImageBmp = baked
    }

    var playing by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportedFile by remember { mutableStateOf<File?>(null) }
    var vizTick by remember { mutableIntStateOf(0) }

    val isOverlayLayout = outputLayout == RecorderLayout.FLOATING_CARD || outputLayout == RecorderLayout.CORNER_PIP
    val isEditableSplit = outputLayout == RecorderLayout.SPLIT &&
        (audioConfig.cameraEffects.active || take.initialCameraEffects.active) &&
        take.hasCameraVideo &&
        take.hasKaraokeVideo
    val activeVideoFile = when (outputLayout) {
        RecorderLayout.SPLIT -> if (isEditableSplit) take.cameraVideoFile else take.splitVideoFile?.takeIf { take.hasSplitVideo }
        RecorderLayout.CAMERA -> take.cameraVideoFile?.takeIf { take.hasCameraVideo }
        RecorderLayout.FLOATING_CARD, RecorderLayout.CORNER_PIP -> take.cameraVideoFile?.takeIf { take.hasCameraVideo }
        else -> null
    }
    val overlaySecondaryFile = if (isOverlayLayout || isEditableSplit) {
        take.karaokeVideoFile?.takeIf { take.hasKaraokeVideo }
    } else null
    var video by remember(activeVideoFile?.absolutePath) { mutableStateOf<android.media.MediaPlayer?>(null) }
    var fgVideo by remember(overlaySecondaryFile?.absolutePath) { mutableStateOf<android.media.MediaPlayer?>(null) }
    var reviewGlUnsupported by remember(take) { mutableStateOf(false) }
    var isDraggingOverlay by remember(outputLayout) { mutableStateOf(false) }
    var slow by remember { mutableStateOf(false) }
    var seeking by remember { mutableStateOf(false) }
    var target by remember { mutableLongStateOf(0L) }
    var request by remember { mutableLongStateOf(0L) }
    val bgVideoViewRef = remember { AtomicReference<VideoView?>(null) }
    var bgVideoDurationMs by remember(take, audioConfig.backdropUri) { mutableIntStateOf(0) }
    val latestPosMs by rememberUpdatedState(currentPosMs)
    val latestPlaying by rememberUpdatedState(playing)
    // Sync optional looping background video immediately when layout switches or while paused.
    LaunchedEffect(outputLayout, currentPosMs, bgVideoDurationMs, audioConfig.backdropUri, audioConfig.backdropType) {
        if (audioConfig.backdropType == BackdropMediaType.VIDEO &&
            (outputLayout == RecorderLayout.VISUALIZER || outputLayout == RecorderLayout.VINYL_CARD)
        ) {
            bgVideoViewRef.get()?.let { vv ->
                runCatching {
                    val dur = bgVideoDurationMs
                    val targetMs = if (dur > 0) (currentPosMs % dur).toInt().coerceAtLeast(1) else 1
                    if (!playing && kotlin.math.abs(vv.currentPosition - targetMs) > 120) {
                        vv.seekTo(targetMs)
                    }
                }
            }
        }
    }
    val stemPlayer = remember(take) { AudioStemMixer.LiveStemPreviewPlayer(take, calibration = checkResult != null) }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // A backdrop is only needed for this review and its in-process export.
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val isVideo = mime.startsWith("video/")
        exportedFile = null
        if (isVideo) {
            rawBackdropBmp = null
            previewImageBmp = null
            audioConfig = audioConfig.copy(
                backdropUri = uri,
                backdropType = BackdropMediaType.VIDEO,
                backdropCrop = CropTransform(),
                backdropFocus = NormalizedPoint.CENTER,
            )
        } else {
            scope.launch(Dispatchers.IO) {
                val bmp = OutputVideoExporter.decodeScaledImage(ctx, uri, 1600)
                withContext(Dispatchers.Main) {
                    if (bmp != null) {
                        if (outputLayout == RecorderLayout.VINYL_CARD || outputLayout == RecorderLayout.VISUALIZER) {
                            pendingCropBmp = bmp
                            pendingCropUri = uri
                            pendingCropInitial = CropTransform()
                        } else {
                            rawBackdropBmp = bmp
                            audioConfig = audioConfig.copy(
                                backdropUri = uri,
                                backdropType = BackdropMediaType.IMAGE,
                                backdropCrop = CropTransform(),
                                backdropFocus = NormalizedPoint.CENTER,
                            )
                        }
                    } else {
                        Toast.makeText(ctx, "Could not load selected image.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val playbackGen = remember(take) { AtomicLong(0L) }
    val currentLoop by rememberUpdatedState(loop)

    DisposableEffect(stemPlayer) {
        onDispose {
            playbackGen.incrementAndGet()
            stemPlayer.onComplete = null
            stemPlayer.stop()
        }
    }

    // Analyze stems off the UI thread (streaming from disk) and auto-apply Studio Vocal Mix on open
    LaunchedEffect(take) {
        if (checkResult != null) return@LaunchedEffect
        val result = withContext(Dispatchers.IO) { analyze(take) }
        analysis = result
        val room = take.listeningMode == ListeningMode.SPEAKERS
        if (!activeStyle.isRaw && result.voice.active > -52f) {
            val profileVocal = take.setup?.profile?.vocal?.ms
            val autoSync = profileVocal == null && !room
            val sync = profileVocal ?: if (autoSync) result.vocalSyncMs ?: mix.syncOffsetMs else mix.syncOffsetMs
            val custom = presetStore.find(activeStyle)
            val computed = if (custom != null) {
                result.applyCustomPreset(custom, take.listeningMode, sync)
            } else {
                val builtIn = (activeStyle as? StyleSelection.BuiltIn)?.style ?: VocalStyle.StudioPop
                result.suggest(builtIn, take.listeningMode, sync)
            }.copy(syncOffsetMs = sync, audioOffsetMs = mix.audioOffsetMs)
            mix = computed
            mixMessage = if (custom != null) {
                "Adaptive · ${if (custom.leadDb >= 0f) "+" else ""}${"%.1f".format(custom.leadDb)} dB lead auto-applied"
            } else {
                "Auto-applied · gate, de-ess, dual comp & -14 LUFS"
            }
        } else {
            mix = mix.copy(curves = result.curves)
        }
        if (!original) stemPlayer.settings = mix
    }

    // Drive animated canvas preview smoothly for Visualizer, Vinyl Card, Floating Card & Corner PiP
    val usesCanvasPreview = outputLayout == RecorderLayout.VISUALIZER ||
        outputLayout == RecorderLayout.VINYL_CARD ||
        outputLayout == RecorderLayout.FLOATING_CARD ||
        outputLayout == RecorderLayout.CORNER_PIP
    LaunchedEffect(outputLayout, playing) {
        if (checkResult != null || !usesCanvasPreview) return@LaunchedEffect
        while (true) {
            vizTick++
            delay(33L)
        }
    }

    fun activeAuditionMix(): MixSettings =
        if (original) {
            VocalStyle.Raw.preset(take.listeningMode).copy(
                syncOffsetMs = mix.syncOffsetMs,
                audioOffsetMs = mix.audioOffsetMs,
                curves = analysis?.curves,
            )
        } else mix

    fun stopPreview() {
        playbackGen.incrementAndGet()
        video?.let { mp -> runCatching { if (mp.isPlaying) mp.pause() } }
        fgVideo?.let { mp -> runCatching { if (mp.isPlaying) mp.pause() } }
        seeking = false
        bgVideoViewRef.get()?.let { view -> runCatching { view.pause() } }
        stemPlayer.stop()
        playing = false
    }

    DisposableEffect(lifecycleOwner, stemPlayer, video, fgVideo) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                stopPreview()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun transport(ms: Long, resume: Boolean) {
        stopPreview()
        target = ms.coerceIn(0L, take.durationMs)
        currentPosMs = target
        playing = resume
        seeking = true
        request++
    }

    fun seekPreview(ms: Long) = transport(ms, playing)

    // Serialize MediaPlayer seeks across 1 or 2 active video tracks (Card / PiP dual-layer).
    LaunchedEffect(video, fgVideo, activeVideoFile?.absolutePath, overlaySecondaryFile?.absolutePath) {
        val mp = video
        val mp2 = fgVideo
        if ((activeVideoFile != null && mp == null) || (overlaySecondaryFile != null && mp2 == null)) {
            return@LaunchedEffect
        }
        val players = listOfNotNull(mp, mp2).distinct()
        if (!seeking) transport(currentPosMs, playing)
        androidx.compose.runtime.snapshotFlow { request }.collect {
            if (!seeking) return@collect
            val gen = playbackGen.get()
            if (players.isNotEmpty()) {
                val results = kotlinx.coroutines.coroutineScope {
                    players.map { p ->
                        async {
                            val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
                            val seekStarted = runCatching {
                                p.setOnSeekCompleteListener { ready.complete(Unit) }
                                p.seekTo(target, android.media.MediaPlayer.SEEK_CLOSEST)
                            }.isSuccess
                            if (!seekStarted) {
                                return@async -1
                            }
                            if (kotlinx.coroutines.withTimeoutOrNull(5000) { ready.await() } == null) 0 else 1
                        }
                    }.map { it.await() }
                }
                if (results.any { it == -1 }) {
                    if (video === mp && mp != null && results.getOrNull(players.indexOf(mp)) == -1) video = null
                    if (fgVideo === mp2 && mp2 != null && results.getOrNull(players.indexOf(mp2)) == -1) fgVideo = null
                    if (gen == playbackGen.get()) stopPreview()
                    return@collect
                }
                if (results.any { it == 0 }) {
                    if (gen == playbackGen.get()) {
                        stopPreview()
                        Toast.makeText(ctx, "Video seek timed out. Tap play to retry.", Toast.LENGTH_SHORT).show()
                    }
                    return@collect
                }
            }
            if (gen != playbackGen.get()) return@collect
            seeking = false
            if (!playing) return@collect
            stemPlayer.onComplete = {
                mainHandler.post {
                    if (playbackGen.get() == gen) transport(0L, currentLoop)
                }
            }
            stemPlayer.start(target, activeAuditionMix(), if (slow) .5f else 1f)
            if (players.isEmpty()) bgVideoViewRef.get()?.let { view -> runCatching { view.start() } }
        }
    }

    LaunchedEffect(playing, seeking, video, fgVideo, request) {
        if (!playing || seeking) return@LaunchedEffect
        val players = listOfNotNull(video, fgVideo).distinct()
        val speed = if (slow) .5f else 1f
        val applied = FloatArray(players.size)
        val nextCorrection = LongArray(players.size) { target + 400 }
        while (playing && !seeking) {
            currentPosMs = stemPlayer.currentPositionMs.coerceIn(0L, take.durationMs)
            players.forEachIndexed { idx, mp ->
                val ok = runCatching {
                    if (currentPosMs > target && currentPosMs < mp.duration - 50) {
                        // Audio owns the clock. Starting a new AudioTrack to correct video drift
                        // repeats the device's startup latency and can trap playback in a seek loop.
                        if (applied[idx] == 0f) {
                            mp.playbackParams = mp.playbackParams.setSpeed(speed)
                            mp.start()
                            applied[idx] = speed
                        } else if (currentPosMs >= nextCorrection[idx] && mp.isPlaying) {
                            val drift = mp.currentPosition - currentPosMs
                            val adjusted = when {
                                kotlin.math.abs(drift) < 35 -> speed
                                drift > 0 -> speed * .95f
                                else -> speed * 1.05f
                            }
                            if (adjusted != applied[idx]) {
                                mp.playbackParams = mp.playbackParams.setSpeed(adjusted)
                                applied[idx] = adjusted
                            }
                            nextCorrection[idx] = currentPosMs + 250
                        }
                    }
                }.isSuccess
                if (!ok) {
                    if (video === mp) video = null
                    if (fgVideo === mp) fgVideo = null
                }
            }
            delay(20)
        }
    }

    fun togglePreview() {
        if (playing) {
            stopPreview()
            return
        }
        val startPos = currentPosMs.let { if (it >= take.durationMs - 200L) 0L else it }
        transport(startPos, true)
    }

    fun updateMix(next: MixSettings) {
        if (exporting) return
        val withCurves = if (next.curves == null && analysis != null) next.copy(curves = analysis?.curves) else next
        mix = withCurves
        original = false
        exportedFile = null
        // The audio thread reads all parameters and offsets for each chunk without restarting AudioTrack.
        stemPlayer.settings = withCurves
    }

    fun toggleCompare() {
        if (exporting) return
        original = !original
        stemPlayer.settings = activeAuditionMix()
    }

    fun switchOutputLayout(next: RecorderLayout) {
        if (next == outputLayout) return
        transport(currentPosMs, playing)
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
        val layout = outputLayout
        scope.launch(Dispatchers.IO) {
            val outFile = runCatching {
                RecordingCache(ctx.cacheDir).createShare { temp ->
                    OutputVideoExporter.export(
                        context = ctx,
                        take = take,
                        layout = layout,
                        mix = settings,
                        audioConfig = config,
                        brandIcon = brandIcon,
                        outputMp4 = temp,
                        onProgress = { p -> exportProgress = p },
                    )
                }
            }.getOrNull()
            withContext(Dispatchers.Main) {
                exporting = false
                exportProgress = 0f
                if (outFile != null) {
                    if (mix == settings && audioConfig == config && outputLayout == layout) exportedFile = outFile
                    andThen(outFile)
                } else {
                    Toast.makeText(ctx, "Could not export MP4.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @Composable
    fun CameraPlayback() {
        val bgPhoto = if (audioConfig.backdropType == BackdropMediaType.IMAGE) rawBackdropBmp else null
        val bgVideo = if (audioConfig.backdropType == BackdropMediaType.VIDEO) audioConfig.backdropUri else null
        if (isEditableSplit) {
            val camFile = take.cameraVideoFile
            val karFile = take.karaokeVideoFile
            val pal = RecorderVisualizers.colorsFor(audioConfig.visualizerPalette)
            if (camFile != null && karFile != null) {
                Column(Modifier.fillMaxSize()) {
                    key("split-kar-${karFile.absolutePath}") {
                        TextureVideoSurface(
                            file = karFile,
                            cropToFill = false,
                            modifier = Modifier.fillMaxWidth().weight(0.44f).background(Color.Black).clipToBounds(),
                            onPlayerReady = { fgVideo = it },
                            onPlayerReleased = { mp -> if (fgVideo === mp) fgVideo = null },
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(Color(pal.primary)),
                    )
                    key("split-cam-${camFile.absolutePath}") {
                        if (reviewGlUnsupported) {
                            TextureVideoSurface(
                                file = camFile,
                                cropToFill = true,
                                modifier = Modifier.fillMaxWidth().weight(0.56f).clipToBounds(),
                                onPlayerReady = { video = it },
                                onPlayerReleased = { mp -> if (video === mp) video = null },
                            )
                        } else {
                            ReviewCameraSurface(
                                file = camFile,
                                cameraEffects = audioConfig.cameraEffects,
                                backdropFocus = audioConfig.backdropFocus,
                                backdropBitmap = bgPhoto,
                                backdropVideoUri = bgVideo,
                                cropToFill = true,
                                modifier = Modifier.fillMaxWidth().weight(0.56f).clipToBounds(),
                                onPlayerReady = { video = it },
                                onPlayerReleased = { mp -> if (video === mp) video = null },
                                onUnsupported = { reviewGlUnsupported = true },
                            )
                        }
                    }
                }
                return
            }
        }
        val videoFile = activeVideoFile
        if (videoFile != null && outputLayout == RecorderLayout.CAMERA && take.hasCameraVideo) {
            key("fx-cam-${videoFile.absolutePath}") {
                if (reviewGlUnsupported) {
                    TextureVideoSurface(
                        file = videoFile,
                        cropToFill = true,
                        modifier = Modifier.fillMaxSize().clipToBounds(),
                        onPlayerReady = { video = it },
                        onPlayerReleased = { mp -> if (video === mp) video = null },
                    )
                } else {
                    ReviewCameraSurface(
                        file = videoFile,
                        cameraEffects = audioConfig.cameraEffects,
                        backdropFocus = audioConfig.backdropFocus,
                        backdropBitmap = bgPhoto,
                        backdropVideoUri = bgVideo,
                        cropToFill = true,
                        modifier = Modifier.fillMaxSize().clipToBounds(),
                        onPlayerReady = { video = it },
                        onPlayerReleased = { mp -> if (video === mp) video = null },
                        onUnsupported = { reviewGlUnsupported = true },
                    )
                }
            }
            return
        }
        if (videoFile != null) {
            key(videoFile.absolutePath) {
                AndroidView(
                    factory = { c ->
                        VideoView(c).apply {
                            holder.addCallback(object : android.view.SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: android.view.SurfaceHolder) = Unit
                                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                                    val mp = tag as? android.media.MediaPlayer
                                    if (mp != null && video === mp) video = null
                                }
                            })
                            setVideoPath(videoFile.absolutePath)
                            setOnPreparedListener { mp ->
                                if (tag === "released") return@setOnPreparedListener
                                tag = mp
                                runCatching {
                                    mp.setVolume(0f, 0f)
                                    mp.isLooping = false
                                }
                                video = mp
                            }
                            setOnCompletionListener {
                                // Audio stemPlayer is the master clock for completion/loop restart
                            }
                        }
                    },
                    onRelease = { view ->
                        val mp = view.tag as? android.media.MediaPlayer
                        if (mp != null && video === mp) video = null
                        view.tag = "released"
                        runCatching { view.stopPlayback() }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    if (checkResult != null) {
        var scrub by remember { mutableStateOf<Float?>(null) }
        Column(Modifier.fillMaxSize().background(Bg).safeDrawingPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Review timing", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onDone) { Icon(Icons.Default.Close, "Close") }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (take.hasCameraVideo) {
                    val height = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
                    Box(Modifier.align(Alignment.CenterHorizontally)
                        .height((height * .32f).coerceIn(148f, 310f).dp).aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(14.dp)).background(Color.Black)
                        .clickable { togglePreview() }) {
                        CameraPlayback()
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(::togglePreview) {
                        Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (playing) "Pause preview" else "Play preview", tint = SetupAccent)
                    }
                    Slider(scrub ?: currentPosMs.toFloat(), { scrub = it }, Modifier.weight(1f),
                        valueRange = 0f..take.durationMs.toFloat(), onValueChangeFinished = {
                            scrub?.let { seekPreview(it.toLong()) }
                            scrub = null
                        })
                    Text(formatElapsed(scrub?.toLong() ?: currentPosMs), style = MaterialTheme.typography.labelMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(loop, { loop = !loop }, { Text("Loop") })
                    if (take.hasCameraVideo) FilterChip(slow, {
                        slow = !slow
                        seekPreview(currentPosMs)
                    }, { Text(if (slow) "Slow motion · 0.5x" else "Normal speed · 1x") })
                }
                CheckControls(take, mix, ::updateMix)
            }
            HorizontalDivider(color = Color.White.copy(alpha = .12f))
            SetupActions("Use timing", { stopPreview(); checkResult(mix) },
                skipLabel = "Retry", skip = { stopPreview(); onRetake() })
        }
        return
    }

    val room = take.listeningMode == ListeningMode.SPEAKERS

    fun applyStyleSelection(target: StyleSelection, customOverride: CustomMixPreset? = null) {
        activeStyle = target
        val a = analysis
        if (a == null) {
            val base = customOverride?.toStaticMix(take.listeningMode) ?: presetStore.staticPreset(target, take.listeningMode)
            var next = base.copy(syncOffsetMs = mix.syncOffsetMs, audioOffsetMs = mix.audioOffsetMs)
            for (p in locked) next = next.copyParamFrom(mix, p)
            updateMix(next)
            return
        }
        if (!target.isRaw && a.voice.active <= -52f) {
            mixMessage = "No clear mic signal. Your mix is unchanged."
            return
        }
        val heldVoice = if (MixParam.VOCAL_VOLUME in locked) mix.vocalVolume else null
        val heldMusic = if (MixParam.MUSIC_VOLUME in locked) mix.musicVolume else null
        val autoSync = timing?.base?.vocal == null && timing?.voice == null && !room && !target.isRaw && MixParam.SYNC_OFFSET !in locked
        val sync = if (autoSync) a.vocalSyncMs ?: mix.syncOffsetMs else mix.syncOffsetMs
        val custom = customOverride ?: presetStore.find(target)
        var computed = if (custom != null) {
            a.applyCustomPreset(custom, take.listeningMode, sync, heldVoice, heldMusic)
        } else {
            val builtIn = (target as? StyleSelection.BuiltIn)?.style ?: VocalStyle.StudioPop
            a.suggest(builtIn, take.listeningMode, sync, heldVoice, heldMusic)
        }.copy(syncOffsetMs = sync, audioOffsetMs = mix.audioOffsetMs)
        for (p in locked) {
            computed = computed.copyParamFrom(mix, p)
        }
        val diffs = MixParam.entries.filter { p -> mix.displayParam(p) != computed.displayParam(p) }
        mixChanges = diffs.map { p -> "${p.label} ${mix.displayParam(p)} -> ${computed.displayParam(p)}" }
        if (diffs.isNotEmpty()) beforeMix = mix
        updateMix(computed)
        val syncNote = if (!autoSync || a.vocalSyncMs == null) "" else " · Sync ${computed.displayParam(MixParam.SYNC_OFFSET)}"
        mixMessage = when {
            custom != null -> "Adaptive · ${if (custom.leadDb >= 0f) "+" else ""}${"%.1f".format(custom.leadDb)} dB lead$syncNote"
            target.isRaw -> "Raw capture (timing offsets kept)"
            else -> "${(target as? StyleSelection.BuiltIn)?.style?.label ?: "Studio Pop"} · ${diffs.size} tuned$syncNote"
        }
    }

    fun applyParamChange(param: MixParam, value: Float) {
        if (param == MixParam.SYNC_OFFSET) locked = locked + param
        val updated = mix.withNumericParam(param, value)
        if (param == MixParam.SYNC_OFFSET) timing?.voice = updated.syncOffsetMs
        if (param == MixParam.AUDIO_OFFSET) timing?.picture = updated.audioOffsetMs
        updateMix(updated)
    }

    fun handleSavePreset(name: String, updateExisting: Boolean) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val existingId = if (updateExisting) (activeStyle as? StyleSelection.Custom)?.id else null
        val captured = captureCustomPreset(
            name = trimmed,
            mix = mix,
            mode = take.listeningMode,
            voice = analysis?.voice,
            music = analysis?.music,
            syncOffsetMs = mix.syncOffsetMs,
            existingId = existingId,
        )
        val saved = presetStore.save(captured)
        customPresets = presetStore.loadAll()
        activeStyle = StyleSelection.Custom(saved.id)
        mixMessage = "${if (existingId != null) "Updated" else "Saved"} \"${saved.name}\" · ${if (saved.leadDb >= 0f) "+" else ""}${"%.1f".format(saved.leadDb)} dB adaptive"
    }

    fun handleDeletePreset(target: CustomMixPreset) {
        presetStore.delete(target.id)
        customPresets = presetStore.loadAll()
        if (activeStyle == StyleSelection.Custom(target.id)) {
            activeStyle = StyleSelection.Default
        }
        mixMessage = "Deleted preset \"${target.name}\""
    }

    fun handleUndo() {
        val prev = beforeMix ?: return
        val sync = if (MixParam.SYNC_OFFSET in locked) mix.syncOffsetMs else prev.syncOffsetMs
        updateMix(prev.copy(syncOffsetMs = sync, audioOffsetMs = mix.audioOffsetMs))
        beforeMix = null
        mixChanges = emptyList()
        mixMessage = "Auto Mix undone"
    }

    fun handleResetRaw() {
        locked = emptySet()
        beforeMix = null
        mixChanges = emptyList()
        activeStyle = StyleSelection.BuiltIn(VocalStyle.Raw)
        timing?.voice = null
        timing?.picture = null
        val base = VocalStyle.Raw.preset(take.listeningMode).copy(curves = analysis?.curves)
        val withProfile = take.setup?.apply(base) ?: base
        updateMix(withProfile)
        mixMessage = "Reset to raw capture"
    }

    val warnings = buildList {
        if (take.vocalPcmFile == null) add("No microphone audio was captured.")
        if (take.backingPcmFile == null) add("No separate music track was captured.")
        analysis?.voice?.warnings?.let { addAll(it) }
    }

    // 4A Studio Gloss Review & Mix Layout (fixed viewport - preview never scrolls off-screen)
    Box(Modifier.fillMaxSize()) {
    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) {},
    )
    Column(
        Modifier
            .fillMaxSize()
            .background(Bg)
            .safeDrawingPadding(),
    ) {
        // Clean Top Bar: Close (x), Retake, Song Title, Share (share), Save
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(onClick = onDone, enabled = !exporting, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Close, "Close", tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Text(
                "Retake",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !exporting) { onRetake() }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            )
            Text(
                take.songTitle.ifBlank { "SingComfy Cover" },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
            IconButton(
                onClick = {
                    val existing = exportedFile
                    val shareFile: (File) -> Unit = { file ->
                        val shareUri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "video/mp4"
                            putExtra(Intent.EXTRA_STREAM, shareUri)
                            clipData = android.content.ClipData.newRawUri("SingComfy cover", shareUri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { ctx.startActivity(Intent.createChooser(intent, "Share SingComfy Cover")) }
                            .onFailure { Toast.makeText(ctx, "Could not open sharing.", Toast.LENGTH_SHORT).show() }
                    }
                    if (existing != null && existing.exists()) shareFile(existing) else ensureExported(shareFile)
                },
                enabled = !exporting,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Icons.Default.Share, "Share", tint = Color.White, modifier = Modifier.size(19.dp))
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
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp),
            ) {
                if (exporting) {
                    CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                } else {
                    Text("Save", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (exporting) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    if (outputLayout == RecorderLayout.VISUALIZER || outputLayout == RecorderLayout.VINYL_CARD ||
                        outputLayout == RecorderLayout.FLOATING_CARD || outputLayout == RecorderLayout.CORNER_PIP ||
                        audioConfig.aspect != ExportAspect.PORTRAIT_9_16) {
                        "Rendering ${outputLayout.label} (${audioConfig.aspect.label})... ${(exportProgress * 100).roundToInt()}%"
                    } else {
                        "Exporting MP4..."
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

        if (original) {
            Surface(
                color = Pink.copy(alpha = 0.16f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 2.dp)
                    .border(1.dp, Pink.copy(alpha = 0.45f), RoundedCornerShape(8.dp)),
            ) {
                Text(
                    "Hearing raw original audio (timing kept) · Save uses your studio mix",
                    fontSize = 11.sp,
                    color = Color(0xFFFFD6E8),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .aspectRatio(audioConfig.aspect.width.toFloat() / audioConfig.aspect.height)
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                    .background(Color(0xFF0C0A12))
                    .clickable(enabled = !exporting) { togglePreview() },
                contentAlignment = Alignment.Center,
            ) {
                    if (outputLayout == RecorderLayout.VISUALIZER || outputLayout == RecorderLayout.VINYL_CARD) {
                        // Optional looping uploaded video behind visualizer / vinyl
                        if (audioConfig.backdropType == BackdropMediaType.VIDEO && audioConfig.backdropUri != null) {
                            key(audioConfig.backdropUri) {
                                AndroidView(
                                    factory = { c ->
                                        VideoView(c).apply {
                                            setVideoURI(audioConfig.backdropUri)
                                            setOnPreparedListener { mp ->
                                                mp.setVolume(0f, 0f)
                                                mp.isLooping = true
                                                val dur = mp.duration.coerceAtLeast(0)
                                                bgVideoDurationMs = dur
                                                val targetMs = if (dur > 0) (latestPosMs % dur).toInt().coerceAtLeast(1) else 1
                                                seekTo(targetMs)
                                                if (latestPlaying) start()
                                            }
                                            bgVideoViewRef.set(this)
                                        }
                                    },
                                    onRelease = { view ->
                                        bgVideoViewRef.compareAndSet(view, null)
                                        runCatching { view.stopPlayback() }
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
                            if (outputLayout == RecorderLayout.VINYL_CARD) {
                                VinylStyles.draw(
                                    c, cfg.vinylStyle, w, h,
                                    if (cfg.backdropType == BackdropMediaType.IMAGE) bmp else null,
                                    stemPlayer.visualizerBins,
                                    stemPlayer.bassEnergy,
                                    (currentPosMs / 1000f).coerceAtLeast(tick / 30f),
                                    take.durationMs / 1000f,
                                    cfg.songTitle.ifBlank { take.songTitle },
                                    cfg.visualizerPalette,
                                    progressSec = currentPosMs / 1000f,
                                )
                            } else {
                                if (cfg.backdropType == BackdropMediaType.IMAGE && bmp != null && !bmp.isRecycled) {
                                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
                                    VideoRecorderEngine.drawCover(c, bmp, 0f, 0f, w, h, false, paint)
                                    c.drawColor(android.graphics.Color.argb(104, 10, 8, 16))
                                } else if (cfg.backdropType == BackdropMediaType.VIDEO) {
                                    c.drawColor(android.graphics.Color.argb(104, 10, 8, 16))
                                }
                                RecorderVisualizers.draw(
                                    c, cfg.visualizerStyle, stemPlayer.visualizerBins, w, h, tick / 30f,
                                    cfg.visualizerPalette, stemPlayer.visualizerPeaks, stemPlayer.bassEnergy,
                                )
                                OutputVideoExporter.drawTitle(c, cfg, w, h, titlePaint)
                            }
                            if (cfg.showWatermark) {
                                VideoRecorderEngine.drawWatermark(c, w, brandIcon)
                            }
                        }
                    } else if (outputLayout == RecorderLayout.FLOATING_CARD || outputLayout == RecorderLayout.CORNER_PIP) {
                        val tick = vizTick
                        val cfg = audioConfig
                        val pal = RecorderVisualizers.colorsFor(cfg.visualizerPalette)
                        val isCard = outputLayout == RecorderLayout.FLOATING_CARD
                        val cameraIsFg = if (isCard) cfg.swapLayers else !cfg.swapLayers
                        val camFile = take.cameraVideoFile?.takeIf { take.hasCameraVideo }
                        val karFile = take.karaokeVideoFile?.takeIf { take.hasKaraokeVideo }
                        val density = LocalDensity.current

                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val stageW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                            val stageH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
                            val scale = minOf(stageW, stageH) / 1080f

                            // Base gradient behind videos (matches export base)
                            Canvas(Modifier.fillMaxSize().zIndex(0f)) {
                                RecordingStyles.drawBaseBackground(drawContext.canvas.nativeCanvas, size.width, size.height)
                            }

                            val fgRect = if (isCard) {
                                RecordingStyles.floatingCardBounds(stageW, stageH, cfg.cardX, cfg.cardY)
                            } else {
                                val (cx, cy, r) = RecordingStyles.pipCircleParams(stageW, stageH, cfg.pipX, cfg.pipY)
                                android.graphics.RectF(cx - r, cy - r, cx + r, cy + r)
                            }
                            val fgCorner = with(density) { if (isCard) (28f * scale).toDp() else (fgRect.width() * 0.5f).toDp() }
                            val fgShape = if (isCard) RoundedCornerShape(fgCorner) else CircleShape
                            val fgModifier = Modifier
                                .zIndex(2f)
                                .offset { IntOffset(fgRect.left.roundToInt(), fgRect.top.roundToInt()) }
                                .size(with(density) { fgRect.width().toDp() }, with(density) { fgRect.height().toDp() })
                                .clip(fgShape)
                                .background(Color(0xFF14111D))
                                .border(
                                    width = if (isDraggingOverlay) 2.5.dp else 1.8.dp,
                                    color = if (isDraggingOverlay) Color.White else Color(pal.primary).copy(alpha = 0.85f),
                                    shape = fgShape,
                                )
                                .pointerInput(outputLayout, exporting, stageW, stageH) {
                                    if (exporting) return@pointerInput
                                    detectDragGestures(
                                        onDragStart = { isDraggingOverlay = true },
                                        onDragEnd = {
                                            isDraggingOverlay = false
                                            exportedFile = null
                                        },
                                        onDragCancel = { isDraggingOverlay = false },
                                    ) { change, dragAmount ->
                                        change.consume()
                                        val dx = dragAmount.x / stageW
                                        val dy = dragAmount.y / stageH
                                        audioConfig = if (isCard) {
                                            val halfW = (fgRect.width() * 0.5f) / stageW
                                            val halfH = (fgRect.height() * 0.5f) / stageH
                                            val mx = 0.03f
                                            val my = 0.03f
                                            audioConfig.copy(
                                                cardX = (audioConfig.cardX + dx).coerceIn(mx + halfW, (1f - mx - halfW).coerceAtLeast(mx + halfW)),
                                                cardY = (audioConfig.cardY + dy).coerceIn(my + halfH, (1f - my - halfH).coerceAtLeast(my + halfH)),
                                            )
                                        } else {
                                            val halfW = (fgRect.width() * 0.5f) / stageW
                                            val halfH = (fgRect.height() * 0.5f) / stageH
                                            val m = 0.03f
                                            audioConfig.copy(
                                                pipX = (audioConfig.pipX + dx).coerceIn(m + halfW, (1f - m - halfW).coerceAtLeast(m + halfW)),
                                                pipY = (audioConfig.pipY + dy).coerceIn(m + halfH, (1f - m - halfH).coerceAtLeast(m + halfH)),
                                            )
                                        }
                                    }
                                }

                            val bgModifier = Modifier.fillMaxSize().zIndex(1f)

                            // Fixed surface nodes so Swap flips layers in 1 frame with zero reload
                            if (camFile != null) {
                                val bgPhoto = if (cfg.backdropType == BackdropMediaType.IMAGE) rawBackdropBmp else null
                                val bgVideo = if (cfg.backdropType == BackdropMediaType.VIDEO) cfg.backdropUri else null
                                key("cam-${camFile.absolutePath}") {
                                    if (reviewGlUnsupported) {
                                        TextureVideoSurface(
                                            file = camFile,
                                            cropToFill = true,
                                            modifier = if (cameraIsFg) fgModifier else bgModifier,
                                            onPlayerReady = { video = it },
                                            onPlayerReleased = { mp -> if (video === mp) video = null },
                                        )
                                    } else {
                                        ReviewCameraSurface(
                                            file = camFile,
                                            cameraEffects = cfg.cameraEffects,
                                            backdropFocus = cfg.backdropFocus,
                                            backdropBitmap = bgPhoto,
                                            backdropVideoUri = bgVideo,
                                            cropToFill = true,
                                            modifier = if (cameraIsFg) fgModifier else bgModifier,
                                            onPlayerReady = { video = it },
                                            onPlayerReleased = { mp -> if (video === mp) video = null },
                                            onUnsupported = { reviewGlUnsupported = true },
                                        )
                                    }
                                }
                            } else if (cameraIsFg) {
                                Box(fgModifier, contentAlignment = Alignment.Center) {
                                    Text("CAM", color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            if (karFile != null) {
                                key("kar-${karFile.absolutePath}") {
                                    TextureVideoSurface(
                                        file = karFile,
                                        cropToFill = !isCard && cameraIsFg,
                                        modifier = if (cameraIsFg) bgModifier else fgModifier,
                                        onPlayerReady = { fgVideo = it },
                                        onPlayerReleased = { mp -> if (fgVideo === mp) fgVideo = null },
                                    )
                                }
                            } else if (!cameraIsFg) {
                                Box(fgModifier, contentAlignment = Alignment.Center) {
                                    Text(
                                        cfg.songTitle.ifBlank { "Karaoke Card" },
                                        color = Color.White.copy(alpha = 0.72f),
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                    )
                                }
                            }

                            // Chrome overlay (EQ ribbon / waveform / song pill / watermark) drawn above videos
                            Canvas(Modifier.fillMaxSize().zIndex(3f)) {
                                val c = drawContext.canvas.nativeCanvas
                                val w = size.width
                                val h = size.height
                                val s = minOf(w, h) / 1080f
                                if (isCard) {
                                    val eqW = minOf(w * 0.72f, 680f * s)
                                    val eqH = 62f * s
                                    RecorderVisualizers.drawSlimEqRibbon(
                                        c, stemPlayer.visualizerBins, (w - eqW) * 0.5f, h - eqH - 76f * s, eqW, eqH, cfg.visualizerPalette,
                                    )
                                    val cleanTitle = cfg.songTitle.ifBlank { take.songTitle }
                                    if (cfg.showTitle && cleanTitle.isNotBlank()) {
                                        val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                            textSize = 28f * s
                                            textAlign = android.graphics.Paint.Align.CENTER
                                            color = android.graphics.Color.argb(235, 255, 255, 255)
                                            isFakeBoldText = true
                                        }
                                        val display = if (cleanTitle.length > 36) "${cleanTitle.take(34)}…" else cleanTitle
                                        c.drawText(display, w * 0.5f, h - 38f * s, tp)
                                    }
                                } else {
                                    val cleanTitle = cfg.songTitle.ifBlank { take.songTitle }
                                    if (cleanTitle.isNotBlank()) {
                                        RecordingStyles.drawSongPill(c, cleanTitle, w, h, cfg.showWatermark)
                                    }
                                    val wfW = minOf(w * 0.78f, 760f * s)
                                    val wfH = 62f * s
                                    RecorderVisualizers.drawSlimWaveform(
                                        c, stemPlayer.visualizerBins, (w - wfW) * 0.5f, h - wfH - 36f * s, wfW, wfH, tick / 30f, cfg.visualizerPalette,
                                    )
                                }
                                if (cfg.showWatermark) {
                                    VideoRecorderEngine.drawWatermark(c, w, brandIcon)
                                }
                            }
                        }
                } else if (!(fineTuneOpen && fineTuneGroup == MixGroup.TIMING)) {
                    CameraPlayback()
                }

                if (!playing) {
                    Surface(shape = CircleShape, color = Color(0xAA0C0A12)) {
                        Icon(
                            Icons.Default.PlayArrow,
                            "Play preview",
                            tint = Color.White,
                            modifier = Modifier.padding(12.dp).size(30.dp),
                        )
                    }
                }
            }

            SlimWaveformScrubBar(
                analysis = analysis,
                durationMs = take.durationMs,
                currentPosMs = currentPosMs,
                playing = playing,
                original = original,
                loop = loop,
                enabled = !exporting,
                onTogglePlay = { togglePreview() },
                onSeek = { seekPreview(it) },
                onToggleCompare = { toggleCompare() },
                onToggleLoop = { loop = !loop },
            )
        }

        // Single Collapsible Bottom Tray (Style / Levels / Layout)
        if (activeDockTab != null) {
            Surface(
                color = Surface1,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                when (activeDockTab) {
                    ReviewDockTab.STYLE -> StudioStyleTray(
                        style = activeStyle,
                        customPresets = customPresets,
                        statusMessage = mixMessage,
                        warnings = warnings,
                        enabled = !exporting,
                        analyzing = analysis == null,
                        onSelectStyle = { applyStyleSelection(it) },
                        onReanalyze = { applyStyleSelection(activeStyle) },
                        onSavePreset = ::handleSavePreset,
                        onDeletePreset = ::handleDeletePreset,
                    )

                    ReviewDockTab.LEVELS -> StudioLevelsTray(
                        listeningMode = take.listeningMode,
                        mix = mix,
                        enabled = !exporting,
                        onParamChange = ::applyParamChange,
                    )

                    ReviewDockTab.LAYOUT -> StudioLayoutTray(
                        outputLayout = outputLayout,
                        take = take,
                        audioConfig = audioConfig,
                        previewImageBmp = previewImageBmp,
                        rawBackdropBmp = rawBackdropBmp,
                        previewTimeMs = currentPosMs,
                        enabled = !exporting,
                        onSelectLayout = { switchOutputLayout(it) },
                        onSelectVisualizer = { vis ->
                            exportedFile = null
                            audioConfig = audioConfig.copy(visualizerStyle = vis)
                        },
                        onSelectVinylStyle = { vinyl ->
                            exportedFile = null
                            audioConfig = audioConfig.copy(vinylStyle = vinyl)
                        },
                        onSelectPalette = { pal ->
                            exportedFile = null
                            audioConfig = audioConfig.copy(visualizerPalette = pal)
                        },
                        onSwapLayers = {
                            exportedFile = null
                            audioConfig = audioConfig.copy(swapLayers = !audioConfig.swapLayers)
                        },
                        onResetPosition = {
                            exportedFile = null
                            audioConfig = if (outputLayout == RecorderLayout.FLOATING_CARD) {
                                audioConfig.copy(cardX = 0.5f, cardY = 0.24f, cardPos = null)
                            } else {
                                audioConfig.copy(pipX = 0.78f, pipY = 0.74f, pipPos = null)
                            }
                        },
                        onPickBackdrop = { mediaPicker.launch(arrayOf("image/*", "video/*")) },
                        onAdjustCrop = {
                            val raw = rawBackdropBmp
                            val uri = audioConfig.backdropUri
                            if (raw != null && !raw.isRecycled && uri != null) {
                                pendingCropBmp = raw
                                pendingCropUri = uri
                                pendingCropInitial = audioConfig.backdropCrop
                            }
                        },
                        onClearBackdrop = {
                            rawBackdropBmp = null
                            previewImageBmp = null
                            exportedFile = null
                            audioConfig = audioConfig.copy(
                                backdropUri = null,
                                backdropType = BackdropMediaType.NONE,
                                backdropCrop = CropTransform(),
                                backdropFocus = NormalizedPoint.CENTER,
                            )
                        },
                        onConfigChange = { nextCfg ->
                            exportedFile = null
                            audioConfig = nextCfg
                        },
                    )

                    ReviewDockTab.FINE_TUNE, null -> Unit
                }
            }
        }

        // 4-Item Bottom Editor Dock
        StudioDockBar(
            activeTab = activeDockTab,
            fineTuneOpen = fineTuneOpen,
            enabled = !exporting,
            onSelect = { tab ->
                if (tab == ReviewDockTab.FINE_TUNE) {
                    fineTuneOpen = true
                } else {
                    activeDockTab = if (activeDockTab == tab) null else tab
                }
            },
        )
    }

    // Option A - Tall 85% Studio Fine-tune ModalBottomSheet (all 6 DSP groups / 26 controls + live Timing)
    if (fineTuneOpen) {
        StudioFineTuneSheet(
            take = take,
            style = activeStyle,
            customPresets = customPresets,
            analysis = analysis,
            mix = mix,
            original = original,
            playing = playing,
            loop = loop,
            currentPosMs = currentPosMs,
            locked = locked,
            changes = mixChanges,
            canUndo = beforeMix != null,
            enabled = !exporting,
            timing = timing,
            profiles = profiles,
            initialGroup = fineTuneGroup,
            onGroupChange = { fineTuneGroup = it },
            onDismiss = { fineTuneOpen = false },
            onTogglePlay = { togglePreview() },
            onSeek = { seekPreview(it) },
            onToggleCompare = { toggleCompare() },
            onToggleLoop = { loop = !loop },
            onParamChange = ::applyParamChange,
            onReverbSpaceChange = { updateMix(mix.copy(reverbSpace = it)) },
            onDelayStyleChange = { updateMix(mix.copy(delayStyle = it)) },
            onToggleLock = { p -> locked = if (p in locked) locked - p else locked + p },
            onReanalyze = { applyStyleSelection(activeStyle) },
            onUndo = ::handleUndo,
            onResetRaw = ::handleResetRaw,
            onSavePreset = ::handleSavePreset,
            timingVideoPreview = { CameraPlayback() },
        )
    }

    val cropSrc = pendingCropBmp
    val cropUri = pendingCropUri
    if (cropSrc != null && !cropSrc.isRecycled && cropUri != null) {
        val isVinyl = outputLayout == RecorderLayout.VINYL_CARD
        ImageCropDialog(
            source = cropSrc,
            isVinyl = isVinyl,
            aspectLabel = if (isVinyl) "Vinyl 1:1" else "Audio ${audioConfig.aspect.label}",
            targetAspect = activeCropAspect,
            initial = pendingCropInitial,
            onApply = { crop ->
                rawBackdropBmp = cropSrc
                exportedFile = null
                audioConfig = audioConfig.copy(
                    backdropUri = cropUri,
                    backdropType = BackdropMediaType.IMAGE,
                    backdropCrop = crop,
                )
                pendingCropBmp = null
                pendingCropUri = null
            },
            onCancel = {
                pendingCropBmp = null
                pendingCropUri = null
            },
        )
    }
    }
}



