package com.singcomfy.app.recorder

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.VideoSettings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.singcomfy.app.ui.Bg
import com.singcomfy.app.ui.Gold
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import com.singcomfy.app.ui.Violet
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class MixParam(val label: String) {
    INPUT_GAIN("Input trim"),
    VOCAL_VOLUME("Voice"),
    MUSIC_VOLUME("Music"),
    GATE("Noise gate"),
    DEESS("De-esser"),
    HIGHPASS("Low cut"),
    HUM("Hum filter"),
    MUD_CUT("Mud cut"),
    WARMTH("Warmth"),
    CLARITY("Presence"),
    AIR("Air / shine"),
    SATURATION("Tube warmth"),
    LEVELING("Vocal rider"),
    COMPRESSION("Compression"),
    REVERB_SPACE("Reverb space"),
    REVERB("Reverb"),
    DELAY_STYLE("Delay time"),
    DELAY("Stereo delay"),
    DOUBLER("Stereo width"),
    POCKET("Center pocket"),
    DUCKING("Music duck"),
    BASS("Music bass"),
    MASTER_GLUE("Master glue"),
    OUTPUT("Output trim"),
    SYNC_OFFSET("Vocal sync"),
    AUDIO_OFFSET("Audio/video");

    val isTiming: Boolean get() = this == SYNC_OFFSET || this == AUDIO_OFFSET
    val isLinearGain: Boolean get() = this == VOCAL_VOLUME || this == MUSIC_VOLUME || this == OUTPUT || this == INPUT_GAIN
    val isVioletAccent: Boolean
        get() = this == MUSIC_VOLUME || this == REVERB || this == DELAY || this == DOUBLER ||
            this == POCKET || this == DUCKING || this == BASS
}

internal enum class MixGroup(val label: String, val params: List<MixParam>) {
    CLEAN("Clean", listOf(MixParam.GATE, MixParam.DEESS, MixParam.MUD_CUT, MixParam.HIGHPASS, MixParam.HUM)),
    TONE("Tone", listOf(MixParam.WARMTH, MixParam.CLARITY, MixParam.AIR, MixParam.SATURATION)),
    DYNAMICS("Dynamics", listOf(MixParam.VOCAL_VOLUME, MixParam.INPUT_GAIN, MixParam.LEVELING, MixParam.COMPRESSION)),
    SPACE("Space", listOf(MixParam.REVERB_SPACE, MixParam.REVERB, MixParam.DELAY_STYLE, MixParam.DELAY, MixParam.DOUBLER)),
    MASTER("Master", listOf(MixParam.MUSIC_VOLUME, MixParam.POCKET, MixParam.DUCKING, MixParam.BASS, MixParam.MASTER_GLUE, MixParam.OUTPUT)),
    TIMING("Timing", listOf(MixParam.SYNC_OFFSET, MixParam.AUDIO_OFFSET)),
}

internal val BASIC_HEADPHONES_PARAMS = listOf(
    MixParam.VOCAL_VOLUME,
    MixParam.MUSIC_VOLUME,
    MixParam.REVERB,
    MixParam.GATE,
    MixParam.CLARITY,
    MixParam.AIR,
    MixParam.DOUBLER,
)

internal val BASIC_SPEAKERS_PARAMS = listOf(
    MixParam.VOCAL_VOLUME,
    MixParam.MUD_CUT,
    MixParam.DEESS,
    MixParam.CLARITY,
    MixParam.AIR,
    MixParam.COMPRESSION,
    MixParam.MASTER_GLUE,
)

internal enum class ReviewDockTab(val label: String, val icon: ImageVector) {
    STYLE("Style", Icons.Default.AutoAwesome),
    LEVELS("Levels", Icons.Default.Tune),
    FINE_TUNE("Fine-tune", Icons.Default.VideoSettings),
    LAYOUT("Layout", Icons.Default.ViewCarousel),
}

internal fun MixSettings.getNumericParam(p: MixParam): Float = when (p) {
    MixParam.INPUT_GAIN -> inputGain
    MixParam.VOCAL_VOLUME -> vocalVolume
    MixParam.MUSIC_VOLUME -> musicVolume
    MixParam.GATE -> gate
    MixParam.DEESS -> deess
    MixParam.HIGHPASS -> highpass
    MixParam.HUM -> hum
    MixParam.MUD_CUT -> mudCut
    MixParam.WARMTH -> warmth
    MixParam.CLARITY -> clarity
    MixParam.AIR -> air
    MixParam.SATURATION -> saturation
    MixParam.LEVELING -> leveling
    MixParam.COMPRESSION -> compression
    MixParam.REVERB -> reverb
    MixParam.DELAY -> delay
    MixParam.DOUBLER -> doubler
    MixParam.POCKET -> pocket
    MixParam.DUCKING -> ducking
    MixParam.BASS -> bass
    MixParam.MASTER_GLUE -> masterGlue
    MixParam.OUTPUT -> output
    MixParam.SYNC_OFFSET -> syncOffsetMs.toFloat()
    MixParam.AUDIO_OFFSET -> audioOffsetMs.toFloat()
    MixParam.REVERB_SPACE -> reverbSpace.ordinal.toFloat()
    MixParam.DELAY_STYLE -> delayStyle.ordinal.toFloat()
}

internal fun MixSettings.withNumericParam(p: MixParam, v: Float): MixSettings = when (p) {
    MixParam.INPUT_GAIN -> copy(inputGain = v.coerceIn(0.35f, 6.0f))
    MixParam.VOCAL_VOLUME -> copy(vocalVolume = v.coerceIn(0f, 4.0f))
    MixParam.MUSIC_VOLUME -> copy(musicVolume = v.coerceIn(0f, 2.0f))
    MixParam.GATE -> copy(gate = v.coerceIn(0f, 100f))
    MixParam.DEESS -> copy(deess = v.coerceIn(0f, 100f))
    MixParam.HIGHPASS -> copy(highpass = v.coerceIn(0f, 180f))
    MixParam.HUM -> copy(hum = if (v == 50f || v == 60f) v else 0f)
    MixParam.MUD_CUT -> copy(mudCut = v.coerceIn(0f, 100f))
    MixParam.WARMTH -> copy(warmth = v.coerceIn(0f, 100f))
    MixParam.CLARITY -> copy(clarity = v.coerceIn(0f, 100f))
    MixParam.AIR -> copy(air = v.coerceIn(0f, 100f))
    MixParam.SATURATION -> copy(saturation = v.coerceIn(0f, 100f))
    MixParam.LEVELING -> copy(leveling = v.coerceIn(0f, 100f))
    MixParam.COMPRESSION -> copy(compression = v.coerceIn(0f, 100f))
    MixParam.REVERB -> copy(reverb = v.coerceIn(0f, 100f))
    MixParam.DELAY -> copy(delay = v.coerceIn(0f, 100f))
    MixParam.DOUBLER -> copy(doubler = v.coerceIn(0f, 100f))
    MixParam.POCKET -> copy(pocket = v.coerceIn(0f, 100f))
    MixParam.DUCKING -> copy(ducking = v.coerceIn(0f, 100f))
    MixParam.BASS -> copy(bass = v.coerceIn(0f, 100f))
    MixParam.MASTER_GLUE -> copy(masterGlue = v.coerceIn(0f, 100f))
    MixParam.OUTPUT -> copy(output = v.coerceIn(0.3f, 2.0f))
    MixParam.SYNC_OFFSET -> copy(syncOffsetMs = v.roundToInt().coerceIn(-VOCAL_SYNC_LIMIT_MS, VOCAL_SYNC_LIMIT_MS))
    MixParam.AUDIO_OFFSET -> copy(audioOffsetMs = v.roundToInt().coerceIn(-1000, 1000))
    MixParam.REVERB_SPACE -> copy(reverbSpace = ReverbSpace.entries.getOrElse(v.roundToInt()) { ReverbSpace.Plate })
    MixParam.DELAY_STYLE -> copy(delayStyle = DelayStyle.entries.getOrElse(v.roundToInt()) { DelayStyle.Eighth })
}

internal fun MixSettings.copyParamFrom(other: MixSettings, p: MixParam): MixSettings = when (p) {
    MixParam.REVERB_SPACE -> copy(reverbSpace = other.reverbSpace)
    MixParam.DELAY_STYLE -> copy(delayStyle = other.delayStyle)
    else -> withNumericParam(p, other.getNumericParam(p))
}

internal fun MixSettings.displayParam(p: MixParam): String = when (p) {
    MixParam.REVERB_SPACE -> reverbSpace.label
    MixParam.DELAY_STYLE -> delayStyle.label
    MixParam.VOCAL_VOLUME, MixParam.INPUT_GAIN -> voiceLabel(getNumericParam(p))
    MixParam.MUSIC_VOLUME, MixParam.OUTPUT -> "${(getNumericParam(p) * 100f).roundToInt()}%"
    MixParam.HIGHPASS, MixParam.HUM -> {
        val v = getNumericParam(p)
        if (v > 0.5f) "${v.roundToInt()} Hz" else "Off"
    }
    MixParam.SYNC_OFFSET, MixParam.AUDIO_OFFSET -> {
        val ms = getNumericParam(p).roundToInt()
        "${if (ms > 0) "+" else ""}$ms ms"
    }
    else -> "${getNumericParam(p).roundToInt()}%"
}

internal fun paramRange(p: MixParam): ClosedFloatingPointRange<Float> = when (p) {
    MixParam.INPUT_GAIN -> 0.35f..6.0f
    MixParam.VOCAL_VOLUME -> 0f..4.0f
    MixParam.MUSIC_VOLUME -> 0f..2.0f
    MixParam.HIGHPASS -> 0f..180f
    MixParam.OUTPUT -> 0.3f..2.0f
    MixParam.SYNC_OFFSET -> -VOCAL_SYNC_LIMIT_MS.toFloat()..VOCAL_SYNC_LIMIT_MS.toFloat()
    MixParam.AUDIO_OFFSET -> -1000f..1000f
    else -> 0f..100f
}

private fun snapParam(p: MixParam, raw: Float): Float = when {
    p.isTiming -> (raw / 5f).roundToInt() * 5f
    p.isLinearGain -> (raw * 100f).roundToInt() / 100f
    else -> raw.roundToInt().toFloat()
}

internal fun formatTimeMs(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    return "%02d:%02d".format(sec / 60, sec % 60)
}

/**
 * Pre-record audio studio controls (inside Recorder Options sheet):
 * - 6 Built-in Vocal Styles + saved Custom Adaptive Presets
 * - 5-second Smart Sound Check using live mic peak
 * - Optional headphone voice monitoring
 */
@Composable
internal fun PreRecordAudioSection(
    listeningMode: ListeningMode,
    style: StyleSelection,
    customPresets: List<CustomMixPreset>,
    onStyleChange: (StyleSelection) -> Unit,
    checkedGain: Float?,
    onCheckedGainChange: (Float?) -> Unit,
    monitorEnabled: Boolean,
    onMonitorChange: (Boolean) -> Unit,
    hasMicPermission: Boolean,
    isRecording: Boolean,
    micPeakProvider: () -> Float,
) {
    var checking by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }

    LaunchedEffect(listeningMode) {
        if (listeningMode != ListeningMode.HEADPHONES && monitorEnabled) {
            onMonitorChange(false)
        }
        checking = false
        feedback = ""
    }

    LaunchedEffect(checking) {
        if (!checking) return@LaunchedEffect
        val startMs = System.currentTimeMillis()
        var peak = 0f
        while (checking) {
            peak = max(peak, micPeakProvider())
            val elapsed = System.currentTimeMillis() - startMs
            val remaining = (5 - (elapsed / 1000L).toInt()).coerceAtLeast(0)
            if (remaining > 0) {
                feedback = "Sing your loudest line · ${remaining}s"
                delay(40L)
            } else {
                checking = false
                if (peak < 0.025f || peak > 0.96f) {
                    onCheckedGainChange(null)
                    feedback = if (peak < 0.025f) {
                        "Very quiet. Move closer and retry."
                    } else {
                        "Peaking. Move slightly back from the mic and retry."
                    }
                } else {
                    val gain = (min(1.8f, 0.65f / peak) * 100f).roundToInt() / 100f
                    onCheckedGainChange(gain)
                    feedback = "Starting voice gain ${voiceLabel(gain)}. Your original stays unchanged."
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Vocal Style · auto-applied after recording",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VocalStyle.entries.forEach { s ->
                val sel = StyleSelection.BuiltIn(s)
                FilterChip(
                    selected = style == sel,
                    onClick = { if (!checking && !isRecording) onStyleChange(sel) },
                    enabled = !checking && !isRecording,
                    label = { Text(s.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Pink.copy(alpha = 0.25f),
                        selectedLabelColor = Color.White,
                    ),
                )
            }
            customPresets.forEach { custom ->
                val sel = StyleSelection.Custom(custom.id)
                FilterChip(
                    selected = style == sel,
                    onClick = { if (!checking && !isRecording) onStyleChange(sel) },
                    enabled = !checking && !isRecording,
                    label = { Text("${custom.name}") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Gold.copy(alpha = 0.24f),
                        selectedLabelColor = Color(0xFFFFF6CF),
                        labelColor = Gold,
                    ),
                )
            }
        }

        if (!style.isRaw) {
            OutlinedButton(
                onClick = {
                    if (!hasMicPermission) {
                        feedback = "Grant microphone permission first."
                        return@OutlinedButton
                    }
                    feedback = ""
                    checking = !checking
                },
                enabled = !isRecording,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (checking) "Cancel check" else "Smart Sound Check · 5s")
            }
            if (feedback.isNotEmpty()) {
                Text(
                    feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (checkedGain != null) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (listeningMode == ListeningMode.HEADPHONES) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Hear my voice", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Live headphone monitoring with selected style",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = monitorEnabled,
                    onCheckedChange = {
                        if (hasMicPermission) onMonitorChange(it)
                        else feedback = "Grant microphone permission first."
                    },
                )
            }
        }
    }
}

/**
 * Slim musical waveform scrub bar (4A Studio Gloss):
 * Play/Pause + interactive pink/muted waveform bars + A/B Original toggle + Loop toggle.
 */
@Composable
internal fun SlimWaveformScrubBar(
    analysis: StudioAnalysis?,
    durationMs: Long,
    currentPosMs: Long,
    playing: Boolean,
    original: Boolean,
    loop: Boolean,
    enabled: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleCompare: () -> Unit,
    onToggleLoop: () -> Unit,
) {
    val safeDur = durationMs.coerceAtLeast(100L)
    val progress = (currentPosMs.toFloat() / safeDur).coerceIn(0f, 1f)
    val voiceWave = analysis?.voice?.wave
    val musicWave = analysis?.music?.wave

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = Surface2,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled) { onTogglePlay() },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (playing) "Pause preview" else "Play preview",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        Box(
            Modifier
                .weight(1f)
                .height(32.dp)
                .semantics {
                    contentDescription = "Preview position"
                    progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                    if (enabled) setProgress { fraction ->
                        onSeek((fraction.coerceIn(0f, 1f) * safeDur).toLong())
                        true
                    }
                }
                .pointerInput(safeDur, enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onSeek((frac * safeDur).toLong())
                    }
                }
                .pointerInput(safeDur, enabled) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onSeek((frac * safeDur).toLong())
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val midY = h * 0.5f
                val bars = 44
                val step = w / bars
                val playedX = progress * w

                for (i in 0 until bars) {
                    val x = i * step + step * 0.5f
                    val frac = i.toFloat() / bars
                    val vSample = voiceWave?.let { it[(frac * it.size).toInt().coerceIn(0, it.lastIndex)] } ?: 0f
                    val mSample = musicWave?.let { it[(frac * it.size).toInt().coerceIn(0, it.lastIndex)] } ?: 0f
                    val level = max(vSample, mSample * 0.72f)
                    val amp = if (voiceWave != null || musicWave != null) {
                        max(3f, sqrt(level.coerceIn(0f, 1f)) * (h * 0.44f))
                    } else {
                        // Gentle placeholder pattern while analyzing
                        val fallback = 0.25f + 0.45f * (((i * 7 + 3) % 11) / 10f)
                        fallback * (h * 0.4f)
                    }
                    val color = if (x <= playedX) Pink else Color(0xFF5A4E78)
                    drawLine(
                        color = color,
                        start = Offset(x, midY - amp),
                        end = Offset(x, midY + amp),
                        strokeWidth = max(2.2f, step * 0.42f),
                        cap = StrokeCap.Round,
                    )
                }

                // Crisp playhead line
                drawLine(
                    color = Color.White,
                    start = Offset(playedX, 2f),
                    end = Offset(playedX, h - 2f),
                    strokeWidth = 2.4f,
                    cap = StrokeCap.Round,
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(99.dp),
            color = if (original) Pink.copy(alpha = 0.28f) else Surface2,
            modifier = Modifier
                .border(
                    1.dp,
                    if (original) Pink else Color.White.copy(alpha = 0.12f),
                    RoundedCornerShape(99.dp),
                )
                .clip(RoundedCornerShape(99.dp))
                .clickable(enabled = enabled) { onToggleCompare() },
        ) {
            Text(
                if (original) "Orig" else "A/B",
                color = if (original) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        Surface(
            shape = CircleShape,
            color = if (loop) Pink.copy(alpha = 0.28f) else Surface2,
            modifier = Modifier
                .size(32.dp)
                .border(
                    1.dp,
                    if (loop) Pink else Color.White.copy(alpha = 0.12f),
                    CircleShape,
                )
                .clip(CircleShape)
                .clickable(enabled = enabled) { onToggleLoop() },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Repeat,
                    contentDescription = "Loop take",
                    tint = if (loop) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * Dual-stem voice (pink) + music (violet) alignment waveform used inside Fine-tune -> Timing.
 */
@Composable
internal fun DualStemAlignmentWaveform(
    analysis: StudioAnalysis?,
    mix: MixSettings,
    durationMs: Long,
    currentPosMs: Long,
    enabled: Boolean,
    onSeek: (Long) -> Unit,
) {
    val safeDur = durationMs.coerceAtLeast(100L)
    val progress = (currentPosMs.toFloat() / safeDur).coerceIn(0f, 1f)
    val voiceWave = analysis?.voice?.wave
    val musicWave = analysis?.music?.wave

    Box(
        Modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Surface2)
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .pointerInput(safeDur, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeek((frac * safeDur).toLong())
                }
            }
            .pointerInput(safeDur, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSeek((frac * safeDur).toLong())
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val halfH = h * 0.5f

            fun drawLane(wave: FloatArray?, centerY: Float, color: Color, offsetMs: Int) {
                if (wave == null || wave.isEmpty()) return
                val step = w / wave.size
                val shift = w * offsetMs / safeDur
                val maxAmp = halfH * 0.42f
                for (i in wave.indices) {
                    val amp = max(1.5f, sqrt(wave[i].coerceIn(0f, 1f)) * maxAmp)
                    val x = i * step + step * 0.5f + shift
                    drawLine(
                        color = color,
                        start = Offset(x, centerY - amp),
                        end = Offset(x, centerY + amp),
                        strokeWidth = max(1.5f, step * 0.6f),
                    )
                }
            }

            drawLine(
                color = Color.White.copy(alpha = 0.08f),
                start = Offset(0f, halfH),
                end = Offset(w, halfH),
                strokeWidth = 1f,
            )
            drawLane(voiceWave, halfH * 0.5f, Pink.copy(alpha = 0.9f), mix.syncOffsetMs + mix.audioOffsetMs)
            drawLane(musicWave, halfH * 1.5f, Violet.copy(alpha = 0.8f), mix.audioOffsetMs)

            val px = progress * w
            drawLine(
                color = Color.White,
                start = Offset(px, 0f),
                end = Offset(px, h),
                strokeWidth = 2.2f,
            )
        }
    }
}

/**
 * Tactile 40dp fill-bar fader: drag anywhere on the bar for smooth one-thumb precision.
 */
@Composable
internal fun TactileFillFader(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-5f)
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)

    Box(
        modifier
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Surface2)
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(range.start, range.endInclusive), range)
                setProgress { target ->
                    if (!enabled) false else {
                        onValueChange(target.coerceIn(range.start, range.endInclusive))
                        true
                    }
                }
            }
            .pointerInput(range, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onValueChange(range.start + f * span)
                }
            }
            .pointerInput(range, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val f = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onValueChange(range.start + f * span)
                }
            },
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .background(
                    Brush.horizontalGradient(
                        listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0.56f)),
                    ),
                ),
        )
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(valueText, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

/**
 * Clean 4-item bottom dock for 4A Review & Mix.
 */
@Composable
internal fun StudioDockBar(
    activeTab: ReviewDockTab?,
    fineTuneOpen: Boolean,
    enabled: Boolean,
    onSelect: (ReviewDockTab) -> Unit,
) {
    Surface(color = Color(0xFF130F1E)) {
        Column {
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ReviewDockTab.entries.forEach { tab ->
                    val selected = if (tab == ReviewDockTab.FINE_TUNE) fineTuneOpen else activeTab == tab
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) Pink.copy(alpha = 0.22f) else Color.Transparent)
                            .clickable(enabled = enabled) { onSelect(tab) }
                            .padding(vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                        Text(
                            tab.label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Style Tray (default on open in 4A):
 * 1-tap built-in & custom adaptive presets, Re-analyze, + Save preset inline drawer.
 */
@Composable
internal fun StudioStyleTray(
    style: StyleSelection,
    customPresets: List<CustomMixPreset>,
    statusMessage: String,
    warnings: List<String>,
    enabled: Boolean,
    analyzing: Boolean,
    onSelectStyle: (StyleSelection) -> Unit,
    onReanalyze: () -> Unit,
    onSavePreset: (name: String, updateExisting: Boolean) -> Unit,
    onDeletePreset: (CustomMixPreset) -> Unit,
) {
    val activeCustom = remember(style, customPresets) {
        (style as? StyleSelection.Custom)?.let { sel -> customPresets.firstOrNull { it.id == sel.id } }
    }
    var savingOpen by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }
    var deletingPreset by remember { mutableStateOf<CustomMixPreset?>(null) }

    val titleText = when {
        activeCustom != null -> "${activeCustom.name}"
        style is StyleSelection.BuiltIn -> "${style.style.label}"
        else -> "Natural"
    }
    val subtitleText = when {
        analyzing -> "Analyzing tracks..."
        statusMessage.isNotBlank() -> statusMessage
        activeCustom != null -> "Saved adaptive · ${if (activeCustom.leadDb >= 0f) "+" else ""}${"%.1f".format(activeCustom.leadDb)} dB lead"
        style is StyleSelection.BuiltIn -> style.style.subtitle
        else -> ""
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(titleText, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    subtitleText,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = Surface2,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled && !analyzing) { onReanalyze() },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Re-analyze mix",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = if (savingOpen) Gold.copy(alpha = 0.25f) else Surface2,
                    modifier = Modifier
                        .border(1.dp, Gold.copy(alpha = 0.45f), RoundedCornerShape(99.dp))
                        .clip(RoundedCornerShape(99.dp))
                        .clickable(enabled = enabled) {
                            presetName = activeCustom?.name ?: ""
                            savingOpen = !savingOpen
                        },
                ) {
                    Text(
                        if (activeCustom != null) "Save / Edit" else "+ Save",
                        color = Gold,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VocalStyle.entries.forEach { s ->
                val sel = StyleSelection.BuiltIn(s)
                val selected = style == sel
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = if (selected) Pink else Surface2,
                    modifier = Modifier
                        .border(
                            1.dp,
                            if (selected) Pink else Color.White.copy(alpha = 0.1f),
                            RoundedCornerShape(99.dp),
                        )
                        .clip(RoundedCornerShape(99.dp))
                        .clickable(enabled = enabled) { onSelectStyle(sel) },
                ) {
                    Text(
                        s.label,
                        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                    )
                }
            }

            customPresets.forEach { custom ->
                val sel = StyleSelection.Custom(custom.id)
                val selected = style == sel
                Row(
                    Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (selected) Gold.copy(alpha = 0.24f) else Surface2)
                        .border(
                            1.dp,
                            if (selected) Gold else Gold.copy(alpha = 0.36f),
                            RoundedCornerShape(99.dp),
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${custom.name}",
                        color = if (selected) Color(0xFFFFF7D1) else Gold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clickable(enabled = enabled) { onSelectStyle(sel) }
                            .padding(start = 12.dp, top = 7.dp, bottom = 7.dp, end = 6.dp),
                    )
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Delete preset ${custom.name}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(26.dp)
                            .clickable(enabled = enabled) { deletingPreset = custom }
                            .padding(end = 6.dp, start = 2.dp),
                    )
                }
            }
        }

        if (savingOpen) {
            SaveCustomPresetCard(
                presetName = presetName,
                onNameChange = { presetName = it },
                hasActiveCustom = activeCustom != null,
                onSave = { updateExisting ->
                    onSavePreset(presetName, updateExisting)
                    savingOpen = false
                },
                onCancel = { savingOpen = false },
            )
        }

        warnings.forEach { warn ->
            Text(warn, fontSize = 11.sp, color = Pink)
        }
    }

    deletingPreset?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingPreset = null },
            title = { Text("Delete preset?") },
            text = { Text("Delete custom preset \"${target.name}\"?") },
            confirmButton = {
                TextButton(onClick = {
                    onDeletePreset(target)
                    deletingPreset = null
                }) { Text("Delete", color = Pink) }
            },
            dismissButton = {
                TextButton(onClick = { deletingPreset = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun SaveCustomPresetCard(
    presetName: String,
    onNameChange: (String) -> Unit,
    hasActiveCustom: Boolean,
    onSave: (updateExisting: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Gold.copy(alpha = 0.08f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Gold.copy(alpha = 0.38f), RoundedCornerShape(12.dp)),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = presetName,
                onValueChange = { if (it.length <= 40) onNameChange(it) },
                placeholder = { Text("Preset name (e.g. My Warm Vocal)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Saves your FX & vocal balance. Input trim, hum notch & loudness adapt automatically to each new song.",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = onCancel) { Text("Cancel") }
                if (hasActiveCustom) {
                    OutlinedButton(
                        onClick = { onSave(false) },
                        enabled = presetName.isNotBlank(),
                    ) { Text("Save new", fontSize = 12.sp) }
                    Button(
                        onClick = { onSave(true) },
                        enabled = presetName.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color(0xFF15101F)),
                    ) { Text("Update", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                } else {
                    Button(
                        onClick = { onSave(false) },
                        enabled = presetName.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color(0xFF15101F)),
                    ) { Text("Save", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }
}

/**
 * Levels Tray (Quick Basic Mix):
 * Shows top 3 mode-aware fill-bar sliders immediately, with "+ 4 More" expanding all 7.
 */
@Composable
internal fun StudioLevelsTray(
    listeningMode: ListeningMode,
    mix: MixSettings,
    enabled: Boolean,
    onParamChange: (MixParam, Float) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val params = if (listeningMode == ListeningMode.SPEAKERS) BASIC_SPEAKERS_PARAMS else BASIC_HEADPHONES_PARAMS
    val visible = if (expanded) params else params.take(3)

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 310.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                if (listeningMode == ListeningMode.SPEAKERS) "Quick Levels · Speakers" else "Quick Levels",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Surface(
                shape = RoundedCornerShape(99.dp),
                color = if (expanded) Pink.copy(alpha = 0.24f) else Surface2,
                modifier = Modifier
                    .border(
                        1.dp,
                        if (expanded) Pink else Color.White.copy(alpha = 0.12f),
                        RoundedCornerShape(99.dp),
                    )
                    .clip(RoundedCornerShape(99.dp))
                    .clickable(enabled = enabled) { expanded = !expanded },
            ) {
                Text(
                    if (expanded) "Show 3" else "+ ${params.size - 3} More",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (expanded) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        visible.forEach { p ->
            TactileFillFader(
                label = p.label,
                valueText = mix.displayParam(p),
                value = mix.getNumericParam(p),
                range = paramRange(p),
                accent = if (p.isVioletAccent) Violet else Pink,
                enabled = enabled,
                onValueChange = { onParamChange(p, snapParam(p, it)) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Option A - Tall 85% Studio Fine-tune ModalBottomSheet:
 * Strictly ONE category bar (Clean / Tone / Dynamics / Space / Master / Timing),
 * built-in live playback scrub + A/B, live lip-sync video + dual waveform on Timing,
 * roomy 40dp fill-bars, single-tap Reverb Space / Delay Time / Hum pills, Locks, Undo, Reset, Save Preset.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioFineTuneSheet(
    take: RecordedTake,
    style: StyleSelection,
    customPresets: List<CustomMixPreset>,
    analysis: StudioAnalysis?,
    mix: MixSettings,
    original: Boolean,
    playing: Boolean,
    loop: Boolean,
    currentPosMs: Long,
    locked: Set<MixParam>,
    changes: List<String>,
    canUndo: Boolean,
    enabled: Boolean,
    timing: ReviewTiming?,
    profiles: Profiles?,
    initialGroup: MixGroup,
    onGroupChange: (MixGroup) -> Unit,
    onDismiss: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleCompare: () -> Unit,
    onToggleLoop: () -> Unit,
    onParamChange: (MixParam, Float) -> Unit,
    onReverbSpaceChange: (ReverbSpace) -> Unit,
    onDelayStyleChange: (DelayStyle) -> Unit,
    onToggleLock: (MixParam) -> Unit,
    onReanalyze: () -> Unit,
    onUndo: () -> Unit,
    onResetRaw: () -> Unit,
    onSavePreset: (name: String, updateExisting: Boolean) -> Unit,
    timingVideoPreview: @Composable () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var group by remember { mutableStateOf(initialGroup) }
    var showChanges by remember { mutableStateOf(false) }
    var savingOpen by remember { mutableStateOf(false) }
    val activeCustom = remember(style, customPresets) {
        (style as? StyleSelection.Custom)?.let { sel -> customPresets.firstOrNull { it.id == sel.id } }
    }
    var presetName by remember(activeCustom) { mutableStateOf(activeCustom?.name ?: "") }

    val styleLabel = when {
        activeCustom != null -> "${activeCustom.name}"
        style is StyleSelection.BuiltIn -> style.style.label
        else -> "Natural"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF161122),
        scrimColor = Color.Black.copy(alpha = 0.65f),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            // Sheet Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Studio Fine-tune", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "$styleLabel · ${if (locked.isNotEmpty()) "${locked.size} locked" else "Original stems kept"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = if (savingOpen) Gold.copy(alpha = 0.24f) else Surface2,
                        modifier = Modifier
                            .border(1.dp, Gold.copy(alpha = 0.45f), RoundedCornerShape(99.dp))
                            .clip(RoundedCornerShape(99.dp))
                            .clickable(enabled = enabled) {
                                presetName = activeCustom?.name ?: ""
                                savingOpen = !savingOpen
                            },
                    ) {
                        Text(
                            "+ Save",
                            color = Gold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                        )
                    }
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = Pink),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Done", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (savingOpen) {
                SaveCustomPresetCard(
                    presetName = presetName,
                    onNameChange = { presetName = it },
                    hasActiveCustom = activeCustom != null,
                    onSave = { updateExisting ->
                        onSavePreset(presetName, updateExisting)
                        savingOpen = false
                    },
                    onCancel = { savingOpen = false },
                )
            }

            // Live playback strip (shows compact video + dual-stem waveform on Timing tab!)
            if (group == MixGroup.TIMING) {
                Surface(shape = RoundedCornerShape(14.dp), color = Surface1) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (take.hasSplitVideo || take.hasCameraVideo) {
                            Box(
                                Modifier
                                    .height(104.dp)
                                    .aspectRatio(9f / 16f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.Black)
                                    .clickable(enabled = enabled) { onTogglePlay() },
                                contentAlignment = Alignment.Center,
                            ) {
                                timingVideoPreview()
                                if (!playing) {
                                    Surface(shape = CircleShape, color = Color(0xAA0C0A12)) {
                                        Icon(
                                            Icons.Default.PlayArrow,
                                            "Play",
                                            tint = Color.White,
                                            modifier = Modifier.padding(6.dp).size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Text(
                                "Align voice (pink) with music (violet)",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            DualStemAlignmentWaveform(
                                analysis = analysis,
                                mix = mix,
                                durationMs = take.durationMs,
                                currentPosMs = currentPosMs,
                                enabled = enabled,
                                onSeek = onSeek,
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    onClick = { onSeek((currentPosMs - 5000L).coerceAtLeast(0L)) },
                                    enabled = enabled,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("-5s", fontSize = 11.sp) }
                                FilterChip(
                                    selected = loop,
                                    onClick = onToggleLoop,
                                    enabled = enabled,
                                    label = { Text("Loop", fontSize = 11.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Pink.copy(alpha = 0.25f),
                                        selectedLabelColor = Color.White,
                                    ),
                                )
                                OutlinedButton(
                                    onClick = { onSeek((currentPosMs + 5000L).coerceAtMost(take.durationMs)) },
                                    enabled = enabled,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("+5s", fontSize = 11.sp) }
                            }
                        }
                    }
                }
            } else {
                Surface(shape = RoundedCornerShape(14.dp), color = Surface1) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                        SlimWaveformScrubBar(
                            analysis = analysis,
                            durationMs = take.durationMs,
                            currentPosMs = currentPosMs,
                            playing = playing,
                            original = original,
                            loop = loop,
                            enabled = enabled,
                            onTogglePlay = onTogglePlay,
                            onSeek = onSeek,
                            onToggleCompare = onToggleCompare,
                            onToggleLoop = onToggleLoop,
                        )
                    }
                }
            }

            // Strictly ONE category navigation bar
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                MixGroup.entries.forEach { g ->
                    val selected = group == g
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = if (selected) Violet.copy(alpha = 0.28f) else Surface2,
                        modifier = Modifier
                            .border(
                                1.dp,
                                if (selected) Violet else Color.White.copy(alpha = 0.1f),
                                RoundedCornerShape(99.dp),
                            )
                            .clip(RoundedCornerShape(99.dp))
                            .clickable {
                                group = g
                                onGroupChange(g)
                            },
                    ) {
                        Text(
                            g.label,
                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            // Device Profile "Remember timing" card inside Timing group
            if (group == MixGroup.TIMING && timing != null && profiles != null) {
                Surface(shape = RoundedCornerShape(12.dp), color = Surface1) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RememberTiming(timing, mix, profiles)
                    }
                }
            }

            // Roomy group controls
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                group.params.forEach { param ->
                    FineTuneParamControl(
                        param = param,
                        mix = mix,
                        isLocked = param in locked,
                        enabled = enabled,
                        onToggleLock = { onToggleLock(param) },
                        onNumericChange = { onParamChange(param, it) },
                        onReverbSpaceChange = onReverbSpaceChange,
                        onDelayStyleChange = onDelayStyleChange,
                    )
                }
            }

            // Contextual tip
            Text(
                when (group) {
                    MixGroup.TIMING -> "Voice late? Move Vocal sync left. Voice early? Move it right. Audio/video moves both tracks together."
                    MixGroup.SPACE -> "Reverb & stereo ping-pong delay auto-duck during active lyrics and bloom cleanly on held notes."
                    MixGroup.MASTER -> "Center pocket carves 2.5 kHz out of the middle of the beat while keeping stereo instruments wide."
                    else -> "Lock any control to keep its value when switching presets or re-analyzing."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Expandable "What changed?" diff list
            if (changes.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (showChanges) "Hide changes ^" else "What changed? (${changes.size}) v",
                        style = MaterialTheme.typography.labelMedium,
                        color = Pink,
                        modifier = Modifier.clickable { showChanges = !showChanges },
                    )
                    if (showChanges) {
                        Surface(shape = RoundedCornerShape(10.dp), color = Surface1) {
                            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                changes.forEach { line ->
                                    Text(line, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            // Footer actions: Re-analyze, Undo, Reset raw
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onReanalyze,
                    enabled = enabled && analysis != null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Re-analyze", fontSize = 11.5.sp)
                }
                Spacer(Modifier.weight(1f))
                if (canUndo) {
                    OutlinedButton(
                        onClick = onUndo,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text("Undo", fontSize = 11.5.sp) }
                }
                OutlinedButton(
                    onClick = onResetRaw,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) { Text("Reset raw", fontSize = 11.5.sp) }
            }
        }
    }
}

@Composable
private fun FineTuneParamControl(
    param: MixParam,
    mix: MixSettings,
    isLocked: Boolean,
    enabled: Boolean,
    onToggleLock: () -> Unit,
    onNumericChange: (Float) -> Unit,
    onReverbSpaceChange: (ReverbSpace) -> Unit,
    onDelayStyleChange: (DelayStyle) -> Unit,
) {
    val showLock = param != MixParam.AUDIO_OFFSET

    @Composable
    fun LockButton() {
        if (!showLock) return
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (isLocked) Pink.copy(alpha = 0.24f) else Surface2,
            modifier = Modifier
                .size(40.dp)
                .border(
                    1.dp,
                    if (isLocked) Pink else Color.White.copy(alpha = 0.1f),
                    RoundedCornerShape(10.dp),
                )
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = enabled) { onToggleLock() },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = if (isLocked) "Unlock ${param.label}" else "Lock ${param.label}",
                    tint = if (isLocked) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }

    when (param) {
        MixParam.REVERB_SPACE -> {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(param.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    LockButton()
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    ReverbSpace.entries.forEach { sp ->
                        val selected = mix.reverbSpace == sp
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = if (selected) Pink.copy(alpha = 0.26f) else Surface2,
                            modifier = Modifier
                                .border(1.dp, if (selected) Pink else Color.White.copy(alpha = 0.1f), RoundedCornerShape(99.dp))
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = enabled) { onReverbSpaceChange(sp) },
                        ) {
                            Text(
                                sp.label,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }

        MixParam.DELAY_STYLE -> {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(param.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    LockButton()
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    DelayStyle.entries.forEach { ds ->
                        val selected = mix.delayStyle == ds
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = if (selected) Pink.copy(alpha = 0.26f) else Surface2,
                            modifier = Modifier
                                .border(1.dp, if (selected) Pink else Color.White.copy(alpha = 0.1f), RoundedCornerShape(99.dp))
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = enabled) { onDelayStyleChange(ds) },
                        ) {
                            Text(
                                ds.label,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }

        MixParam.HUM -> {
            val currentHum = mix.hum.roundToInt()
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(param.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    LockButton()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 50, 60).forEach { hz ->
                        val selected = currentHum == hz
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = if (selected) Pink.copy(alpha = 0.26f) else Surface2,
                            modifier = Modifier
                                .border(1.dp, if (selected) Pink else Color.White.copy(alpha = 0.1f), RoundedCornerShape(99.dp))
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = enabled) { onNumericChange(hz.toFloat()) },
                        ) {
                            Text(
                                if (hz == 0) "Off" else "$hz Hz",
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }
        }

        else -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TactileFillFader(
                        label = param.label,
                        valueText = mix.displayParam(param),
                        value = mix.getNumericParam(param),
                        range = paramRange(param),
                        accent = if (param.isVioletAccent) Violet else Pink,
                        enabled = enabled,
                        onValueChange = { onNumericChange(snapParam(param, it)) },
                        modifier = Modifier.weight(1f),
                    )
                    LockButton()
                }
                if (param.isTiming) {
                    val limit = if (param == MixParam.SYNC_OFFSET) VOCAL_SYNC_LIMIT_MS else 1000
                    val current = mix.getNumericParam(param).roundToInt()
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(-20, 0, 20).forEach { step ->
                            OutlinedButton(
                                onClick = {
                                    val next = if (step == 0) 0 else (current + step).coerceIn(-limit, limit)
                                    onNumericChange(next.toFloat())
                                },
                                enabled = enabled,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text(if (step == 0) "Reset" else "${if (step > 0) "+" else ""}$step ms", fontSize = 11.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Inline thumbnail Layout Tray: mini-thumbnail cards for all 6 layouts, horizontal
 * thumbnail strips for all 10 Vinyl styles and all 12+Off Visualizer styles, palette swatches,
 * Swap/Reset controls for draggable Card & PiP modes, media crop dropdown, and Review Camera FX.
 */
@Composable
internal fun StudioLayoutTray(
    outputLayout: RecorderLayout,
    take: RecordedTake,
    audioConfig: AudioOutputConfig,
    previewImageBmp: Bitmap?,
    rawBackdropBmp: Bitmap? = null,
    previewTimeMs: Long = 0L,
    enabled: Boolean,
    onSelectLayout: (RecorderLayout) -> Unit,
    onSelectVisualizer: (VisualizerStyle) -> Unit,
    onSelectVinylStyle: (VinylStyle) -> Unit,
    onSelectPalette: (VisualizerPalette) -> Unit,
    onSwapLayers: () -> Unit,
    onResetPosition: () -> Unit,
    onPickBackdrop: () -> Unit,
    onAdjustCrop: () -> Unit,
    onClearBackdrop: () -> Unit,
    onConfigChange: (AudioOutputConfig) -> Unit,
) {
    var cameraFxSheetOpen by remember { mutableStateOf(false) }
    val supportsCameraFx = take.hasCameraVideo && outputLayout in listOf(
        RecorderLayout.CAMERA,
        RecorderLayout.SPLIT,
        RecorderLayout.FLOATING_CARD,
        RecorderLayout.CORNER_PIP,
    )

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // Row 1: 6 mini Canvas thumbnail layout cards
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            RecorderLayout.entries.forEach { mode ->
                val available = when (mode) {
                    RecorderLayout.SPLIT -> take.hasSplitVideo || (take.hasCameraVideo && take.hasKaraokeVideo)
                    RecorderLayout.FLOATING_CARD, RecorderLayout.CORNER_PIP -> take.hasCameraVideo || take.hasKaraokeVideo
                    RecorderLayout.CAMERA -> take.hasCameraVideo
                    RecorderLayout.VISUALIZER, RecorderLayout.VINYL_CARD -> true
                }
                val selected = outputLayout == mode
                Column(
                    Modifier
                        .width(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) Pink.copy(alpha = 0.2f) else Surface2)
                        .border(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = when {
                                selected -> Pink
                                available -> Color.White.copy(alpha = 0.1f)
                                else -> Color.White.copy(alpha = 0.04f)
                            },
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable(enabled = available && enabled) { onSelectLayout(mode) }
                        .padding(horizontal = 4.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(6.dp)),
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            StyleThumbnails.drawLayoutThumb(
                                drawContext.canvas.nativeCanvas,
                                mode,
                                size.width,
                                size.height,
                                audioConfig.visualizerPalette,
                            )
                        }
                    }
                    Text(
                        mode.label,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = when {
                            selected -> Color.White
                            available -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        },
                    )
                }
            }
        }

        // Row 2: Contextual controls per layout (Vinyl 10-card strip, Viz 13-card strip, or Card/PiP Swap + Drag hint)
        when (outputLayout) {
            RecorderLayout.VINYL_CARD -> {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Vinyl Style", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PaletteSwatchRow(audioConfig.visualizerPalette, enabled, onSelectPalette)
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    VinylStyle.entries.forEach { style ->
                        val selected = audioConfig.vinylStyle == style
                        Column(
                            Modifier
                                .width(78.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) Pink.copy(alpha = 0.22f) else Surface2)
                                .border(
                                    if (selected) 1.5.dp else 1.dp,
                                    if (selected) Pink else Color.White.copy(alpha = 0.1f),
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable(enabled = enabled) { onSelectVinylStyle(style) }
                                .padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(6.dp)),
                            ) {
                                Canvas(Modifier.fillMaxSize()) {
                                    StyleThumbnails.drawVinylThumb(
                                        drawContext.canvas.nativeCanvas,
                                        style,
                                        size.width,
                                        size.height,
                                        audioConfig.visualizerPalette,
                                    )
                                }
                            }
                            Text(
                                style.short,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            RecorderLayout.VISUALIZER -> {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Visualizer", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PaletteSwatchRow(audioConfig.visualizerPalette, enabled, onSelectPalette)
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    VisualizerStyle.entries.forEach { style ->
                        val selected = audioConfig.visualizerStyle == style
                        Column(
                            Modifier
                                .width(78.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) Pink.copy(alpha = 0.22f) else Surface2)
                                .border(
                                    if (selected) 1.5.dp else 1.dp,
                                    if (selected) Pink else Color.White.copy(alpha = 0.1f),
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable(enabled = enabled) { onSelectVisualizer(style) }
                                .padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(6.dp)),
                            ) {
                                Canvas(Modifier.fillMaxSize()) {
                                    StyleThumbnails.drawVizThumb(
                                        drawContext.canvas.nativeCanvas,
                                        style,
                                        size.width,
                                        size.height,
                                        audioConfig.visualizerPalette,
                                    )
                                }
                            }
                            Text(
                                style.short,
                                fontSize = 10.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            RecorderLayout.FLOATING_CARD, RecorderLayout.CORNER_PIP -> {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = if (audioConfig.swapLayers) Pink.copy(alpha = 0.28f) else Surface2,
                            modifier = Modifier
                                .border(
                                    1.dp,
                                    if (audioConfig.swapLayers) Pink else Color.White.copy(alpha = 0.14f),
                                    RoundedCornerShape(99.dp),
                                )
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = enabled && (take.hasCameraVideo || take.hasKaraokeVideo)) { onSwapLayers() },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Default.SwapVert, "Swap layers", tint = Color.White, modifier = Modifier.size(14.dp))
                                Text("Swap", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Surface2,
                            modifier = Modifier
                                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(99.dp))
                                .clip(RoundedCornerShape(99.dp))
                                .clickable(enabled = enabled) { onResetPosition() },
                        ) {
                            Text(
                                "Reset pos",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    PaletteSwatchRow(audioConfig.visualizerPalette, enabled, onSelectPalette)
                }
                Text(
                    "Drag the ${if (outputLayout == RecorderLayout.FLOATING_CARD) "card" else "bubble"} on the preview to position it",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> Unit
        }

        var mediaMenuOpen by remember { mutableStateOf(false) }
        var ratioMenuOpen by remember { mutableStateOf(false) }
        val supportsBackdrop = outputLayout == RecorderLayout.VINYL_CARD || outputLayout == RecorderLayout.VISUALIZER

        // Inline editable title bar (only shown when Title toggle is active)
        AnimatedVisibility(visible = audioConfig.showTitle) {
            OutlinedTextField(
                value = audioConfig.songTitle,
                onValueChange = { onConfigChange(audioConfig.copy(songTitle = it)) },
                placeholder = { Text("Song title", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Compact action bar: Media pill (or Camera FX pill) + Ratio dropdown + Badge + Title
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (supportsBackdrop) {
                Box(Modifier.weight(1f)) {
                    val hasMedia = audioConfig.backdropUri != null
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (hasMedia) Pink.copy(alpha = 0.14f) else Surface2)
                            .border(
                                1.dp,
                                if (hasMedia) Pink.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.12f),
                                RoundedCornerShape(10.dp),
                            )
                            .clickable(enabled = enabled) {
                                if (hasMedia) mediaMenuOpen = true else onPickBackdrop()
                            }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        if (hasMedia && audioConfig.backdropType == BackdropMediaType.IMAGE && previewImageBmp != null && !previewImageBmp.isRecycled) {
                            Image(
                                bitmap = previewImageBmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(5.dp)),
                            )
                        } else {
                            Icon(
                                if (hasMedia && audioConfig.backdropType == BackdropMediaType.VIDEO) Icons.Default.Videocam else Icons.Default.Image,
                                contentDescription = null,
                                tint = if (hasMedia) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            when {
                                !hasMedia -> if (outputLayout == RecorderLayout.VINYL_CARD) "Cover art" else "Backdrop"
                                audioConfig.backdropType == BackdropMediaType.VIDEO -> "Video set"
                                else -> "Cover art"
                            },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (hasMedia) {
                            Icon(
                                Icons.Default.ArrowDropDown,
                                contentDescription = "Media options",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = mediaMenuOpen,
                        onDismissRequest = { mediaMenuOpen = false },
                        containerColor = Color(0xFF1E1830),
                    ) {
                        if (audioConfig.backdropType == BackdropMediaType.IMAGE) {
                            DropdownMenuItem(
                                text = { Text("Adjust crop", color = Color.White, fontSize = 13.sp) },
                                leadingIcon = { Icon(Icons.Default.Crop, null, tint = Color.White, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    mediaMenuOpen = false
                                    onAdjustCrop()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Replace media", color = Color.White, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Image, null, tint = Color.White, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                mediaMenuOpen = false
                                onPickBackdrop()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Remove", color = Pink, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = Pink, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                mediaMenuOpen = false
                                onClearBackdrop()
                            },
                        )
                    }
                }
            } else if (supportsCameraFx) {
                val fxActive = audioConfig.cameraEffects.active
                Row(
                    Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (fxActive) Pink.copy(alpha = 0.14f) else Surface2)
                        .border(
                            1.dp,
                            if (fxActive) Pink.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(10.dp),
                        )
                        .clickable(enabled = enabled) { cameraFxSheetOpen = true }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (fxActive) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        if (fxActive) "Camera FX on" else "Camera FX",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            // Direct ratio selector pill
            Box {
                Row(
                    Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Surface2)
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .clickable(enabled = enabled) { ratioMenuOpen = true }
                        .padding(start = 9.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(Icons.Default.AspectRatio, "Aspect ratio", tint = Color.White, modifier = Modifier.size(15.dp))
                    Text(audioConfig.aspect.label, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(17.dp))
                }

                DropdownMenu(
                    expanded = ratioMenuOpen,
                    onDismissRequest = { ratioMenuOpen = false },
                    containerColor = Color(0xFF1E1830),
                ) {
                    ExportAspect.entries.forEach { aspect ->
                        val active = audioConfig.aspect == aspect
                        DropdownMenuItem(
                            text = {
                                Text(
                                    aspect.label,
                                    color = if (active) Pink else Color.White,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 13.sp,
                                )
                            },
                            trailingIcon = if (active) {
                                { Icon(Icons.Default.Check, null, tint = Pink, modifier = Modifier.size(16.dp)) }
                            } else null,
                            onClick = {
                                ratioMenuOpen = false
                                onConfigChange(audioConfig.copy(aspect = aspect))
                            },
                        )
                    }
                }
            }

            // SingComfy badge icon toggle
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (audioConfig.showWatermark) Pink.copy(alpha = 0.24f) else Surface2)
                    .border(
                        1.dp,
                        if (audioConfig.showWatermark) Pink else Color.White.copy(alpha = 0.12f),
                        RoundedCornerShape(10.dp),
                    )
                    .clickable(enabled = enabled) {
                        onConfigChange(audioConfig.copy(showWatermark = !audioConfig.showWatermark))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Verified,
                    contentDescription = "SingComfy badge",
                    tint = if (audioConfig.showWatermark) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
            }

            // Song title icon toggle
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (audioConfig.showTitle) Pink.copy(alpha = 0.24f) else Surface2)
                    .border(
                        1.dp,
                        if (audioConfig.showTitle) Pink else Color.White.copy(alpha = 0.12f),
                        RoundedCornerShape(10.dp),
                    )
                    .clickable(enabled = enabled) {
                        onConfigChange(audioConfig.copy(showTitle = !audioConfig.showTitle))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Title,
                    contentDescription = "Show song title",
                    tint = if (audioConfig.showTitle) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }

    if (cameraFxSheetOpen && supportsCameraFx) {
        ReviewCameraEffectsSheet(
            cameraVideoFile = take.cameraVideoFile?.takeIf { take.hasCameraVideo },
            rawBackdropBmp = rawBackdropBmp,
            previewTimeMs = previewTimeMs,
            audioConfig = audioConfig,
            enabled = enabled,
            onDismiss = { cameraFxSheetOpen = false },
            onPickBackdrop = onPickBackdrop,
            onClearBackdrop = onClearBackdrop,
            onConfigChange = onConfigChange,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewCameraEffectsSheet(
    cameraVideoFile: java.io.File?,
    rawBackdropBmp: Bitmap?,
    previewTimeMs: Long,
    audioConfig: AudioOutputConfig,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onPickBackdrop: () -> Unit,
    onClearBackdrop: () -> Unit,
    onConfigChange: (AudioOutputConfig) -> Unit,
) {
    val camFx = audioConfig.cameraEffects
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF161122),
        scrimColor = Color.Transparent,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Camera Effects", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = Pink),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) { Text("Done", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
            }
            Text(
                "Updates live on the preview video above · applied to MP4 on Save",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraLook.entries.forEach { look ->
                    FilterChip(
                        selected = camFx.look == look,
                        onClick = { onConfigChange(audioConfig.copy(cameraEffects = camFx.copy(look = look))) },
                        enabled = enabled,
                        label = { Text(look.label, fontSize = 11.sp) },
                    )
                }
            }
            if (camFx.look != CameraLook.Original) {
                Text("Filter strength · ${(camFx.strength * 100).toInt()}%", fontSize = 11.sp)
                Slider(
                    value = camFx.strength,
                    onValueChange = { onConfigChange(audioConfig.copy(cameraEffects = camFx.copy(strength = it))) },
                    enabled = enabled,
                )
            }
            Text("Fill light · ${(camFx.light * 100).toInt()}%", fontSize = 11.sp)
            Slider(
                value = camFx.light,
                onValueChange = { onConfigChange(audioConfig.copy(cameraEffects = camFx.copy(light = it))) },
                enabled = enabled,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraScene.entries.forEach { scene ->
                    FilterChip(
                        selected = camFx.scene == scene,
                        onClick = { onConfigChange(audioConfig.copy(cameraEffects = camFx.copy(scene = scene))) },
                        enabled = enabled,
                        label = { Text(scene.name, fontSize = 11.sp) },
                    )
                }
            }
            if (camFx.scene == CameraScene.Replace) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = onPickBackdrop, enabled = enabled, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Image, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (audioConfig.backdropUri == null) "Choose image or video" else "Change background")
                    }
                    if (audioConfig.backdropUri != null) {
                        OutlinedButton(onClick = onClearBackdrop, enabled = enabled) { Text("Clear") }
                    }
                }
                if (audioConfig.backdropUri == null) {
                    Text(
                        "Uses portrait bokeh until you choose a background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun PaletteSwatchRow(
    selected: VisualizerPalette,
    enabled: Boolean,
    onSelect: (VisualizerPalette) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VisualizerPalette.entries.forEach { pal ->
            val colors = RecorderVisualizers.colorsFor(pal)
            val active = selected == pal
            Box(
                Modifier
                    .size(if (active) 20.dp else 16.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Color(colors.accent), Color(colors.primary), Color(colors.secondary))))
                    .border(if (active) 1.8.dp else 1.dp, if (active) Color.White else Color.White.copy(alpha = 0.25f), CircleShape)
                    .clickable(enabled = enabled) { onSelect(pal) },
            )
        }
    }
}
