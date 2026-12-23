package com.singcomfy.app.recorder

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.Surface2
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class MixParam(val label: String) {
    VOCAL_VOLUME("Voice"),
    MUSIC_VOLUME("Music"),
    WARMTH("Warmth"),
    CLARITY("Clarity"),
    LEVELING("Vocal leveling"),
    COMPRESSION("Compression"),
    HIGHPASS("Low cut"),
    HUM("Hum filter"),
    REVERB("Reverb"),
    DELAY("Delay"),
    DUCKING("Music ducking"),
    BASS("Music bass"),
    OUTPUT("Output"),
    SYNC_OFFSET("Vocal sync"),
    AUDIO_OFFSET("Audio/video sync");

    val isTiming: Boolean get() = this == SYNC_OFFSET || this == AUDIO_OFFSET
}

private enum class MixGroup(val label: String, val params: List<MixParam>) {
    VOICE("Voice", listOf(MixParam.VOCAL_VOLUME, MixParam.WARMTH, MixParam.CLARITY, MixParam.LEVELING, MixParam.COMPRESSION, MixParam.HIGHPASS, MixParam.HUM)),
    SPACE("Space", listOf(MixParam.REVERB, MixParam.DELAY)),
    MUSIC("Music", listOf(MixParam.MUSIC_VOLUME, MixParam.DUCKING, MixParam.BASS, MixParam.OUTPUT)),
    TIMING("Timing", listOf(MixParam.SYNC_OFFSET, MixParam.AUDIO_OFFSET)),
}

private val BASIC_PARAMS = listOf(
    MixParam.VOCAL_VOLUME,
    MixParam.MUSIC_VOLUME,
    MixParam.WARMTH,
    MixParam.CLARITY,
    MixParam.REVERB,
)

private fun MixSettings.getParam(p: MixParam): Float = when (p) {
    MixParam.VOCAL_VOLUME -> vocalVolume
    MixParam.MUSIC_VOLUME -> musicVolume
    MixParam.WARMTH -> warmth
    MixParam.CLARITY -> clarity
    MixParam.LEVELING -> leveling
    MixParam.COMPRESSION -> compression
    MixParam.HIGHPASS -> highpass
    MixParam.HUM -> hum
    MixParam.REVERB -> reverb
    MixParam.DELAY -> delay
    MixParam.DUCKING -> ducking
    MixParam.BASS -> bass
    MixParam.OUTPUT -> output
    MixParam.SYNC_OFFSET -> syncOffsetMs.toFloat()
    MixParam.AUDIO_OFFSET -> audioOffsetMs.toFloat()
}

private fun MixSettings.withParam(p: MixParam, v: Float): MixSettings = when (p) {
    MixParam.VOCAL_VOLUME -> copy(vocalVolume = v.coerceIn(0f, 4f))
    MixParam.MUSIC_VOLUME -> copy(musicVolume = v.coerceIn(0f, 2f))
    MixParam.WARMTH -> copy(warmth = v.coerceIn(0f, 100f))
    MixParam.CLARITY -> copy(clarity = v.coerceIn(0f, 100f))
    MixParam.LEVELING -> copy(leveling = v.coerceIn(0f, 100f))
    MixParam.COMPRESSION -> copy(compression = v.coerceIn(0f, 100f))
    MixParam.HIGHPASS -> copy(highpass = v.coerceIn(0f, 180f))
    MixParam.HUM -> copy(hum = if (v == 50f || v == 60f) v else 0f)
    MixParam.REVERB -> copy(reverb = v.coerceIn(0f, 100f))
    MixParam.DELAY -> copy(delay = v.coerceIn(0f, 100f))
    MixParam.DUCKING -> copy(ducking = v.coerceIn(0f, 100f))
    MixParam.BASS -> copy(bass = v.coerceIn(0f, 100f))
    MixParam.OUTPUT -> copy(output = v.coerceIn(0.5f, 1f))
    MixParam.SYNC_OFFSET -> copy(syncOffsetMs = v.roundToInt().coerceIn(-VOCAL_SYNC_LIMIT_MS, VOCAL_SYNC_LIMIT_MS))
    MixParam.AUDIO_OFFSET -> copy(audioOffsetMs = v.roundToInt().coerceIn(-1000, 1000))
}

private fun displayParam(p: MixParam, v: Float): String = when (p) {
    MixParam.VOCAL_VOLUME -> voiceLabel(v)
    MixParam.MUSIC_VOLUME, MixParam.OUTPUT -> "${(v * 100f).roundToInt()}%"
    MixParam.HIGHPASS, MixParam.HUM -> if (v > 0.5f) "${v.roundToInt()} Hz" else "Off"
    MixParam.SYNC_OFFSET, MixParam.AUDIO_OFFSET -> {
        val ms = v.roundToInt()
        "${if (ms > 0) "+" else ""}$ms ms"
    }
    else -> "${v.roundToInt()}%"
}

private fun formatTimeMs(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    return "%02d:%02d".format(sec / 60, sec % 60)
}

/**
 * Pre-record audio studio controls (inserted AFTER Listening Mode in the options sheet):
 * - Vocal style (editable after recording)
 * - 5-second Smart Sound Check using live mic peak
 * - Optional headphone voice monitoring
 */
@Composable
internal fun PreRecordAudioSection(
    listeningMode: ListeningMode,
    style: VocalStyle,
    onStyleChange: (VocalStyle) -> Unit,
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
            "Vocal Style · editable after recording",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VocalStyle.entries.forEach { s ->
                FilterChip(
                    selected = style == s,
                    onClick = { if (!checking && !isRecording) onStyleChange(s) },
                    enabled = !checking && !isRecording,
                    label = { Text(s.name) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Pink.copy(alpha = 0.25f),
                        selectedLabelColor = Color.White,
                    ),
                )
            }
        }

        if (style != VocalStyle.Raw) {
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
                Text(if (checking) "Cancel check" else "✦ Smart Sound Check · 5s")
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
 * Dual-stem waveform timeline (voice + music) with tap/drag seek, playhead, and transport (-5s / Loop / +5s).
 */
@Composable
internal fun StemWaveformTimeline(
    analysis: StudioAnalysis?,
    mix: MixSettings,
    durationMs: Long,
    currentPosMs: Long,
    playing: Boolean,
    loop: Boolean,
    enabled: Boolean,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleLoop: () -> Unit,
) {
    val safeDur = durationMs.coerceAtLeast(100L)
    val progress = (currentPosMs.toFloat() / safeDur).coerceIn(0f, 1f)
    val voiceWave = analysis?.voice?.wave
    val musicWave = analysis?.music?.wave

    Surface(shape = RoundedCornerShape(14.dp), color = Surface1) {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(68.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Surface2)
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
                Canvas(Modifier.fillMaxWidth().height(68.dp)) {
                    val w = size.width
                    val h = size.height
                    val halfH = h * 0.5f

                    fun drawLane(wave: FloatArray?, centerY: Float, color: Color, offsetMs: Int) {
                        if (wave == null || wave.isEmpty()) return
                        val step = w / wave.size
                        val shift = w * offsetMs / safeDur
                        val maxAmp = (halfH * 0.42f)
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

                    // Subtle lane divider
                    drawLine(
                        color = Color.White.copy(alpha = 0.08f),
                        start = Offset(0f, halfH),
                        end = Offset(w, halfH),
                        strokeWidth = 1f,
                    )
                    drawLane(voiceWave, halfH * 0.5f, Pink.copy(alpha = 0.85f), mix.syncOffsetMs + mix.audioOffsetMs)
                    drawLane(musicWave, halfH * 1.5f, Color(0xFF8B5CF6).copy(alpha = 0.75f), mix.audioOffsetMs)

                    // Playhead
                    val px = progress * w
                    drawLine(
                        color = Color.White,
                        start = Offset(px, 0f),
                        end = Offset(px, h),
                        strokeWidth = 2.5f,
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(onClick = onTogglePlay, enabled = enabled) {
                    Icon(
                        if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (playing) "Pause preview" else "Play preview",
                        tint = Color.White,
                    )
                }
                Text(formatTimeMs(currentPosMs), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Slider(
                    value = progress,
                    onValueChange = { onSeek((it * safeDur).toLong()) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = Pink, activeTrackColor = Pink),
                )
                Text(formatTimeMs(safeDur), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onSeek((currentPosMs - 5000L).coerceAtLeast(0L)) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                ) { Text("−5s", fontSize = 12.sp) }

                FilterChip(
                    selected = loop,
                    onClick = onToggleLoop,
                    enabled = enabled,
                    leadingIcon = { Icon(Icons.Default.Repeat, null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Loop take", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Pink.copy(alpha = 0.25f),
                        selectedLabelColor = Color.White,
                    ),
                )

                OutlinedButton(
                    onClick = { onSeek((currentPosMs + 5000L).coerceAtMost(safeDur)) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                ) { Text("+5s", fontSize = 12.sp) }
            }
        }
    }
}

/**
 * Full post-recording Studio Mixer:
 * Smart Mix + styles, Basic / Advanced grouped controls, per-control locks,
 * Undo mix, Reset all, Compare original, sync offsets, dB voice display, and warnings.
 */
@Composable
internal fun StudioMixerPanel(
    take: RecordedTake,
    analysis: StudioAnalysis?,
    mix: MixSettings,
    original: Boolean,
    enabled: Boolean,
    onMixChange: (MixSettings) -> Unit,
    onToggleCompare: () -> Unit,
    profiles: Profiles? = null,
) {
    var style by remember(take) { mutableStateOf(take.style) }
    var advanced by remember(take) { mutableStateOf(false) }
    var group by remember(take) { mutableStateOf(MixGroup.VOICE) }
    var locked by remember(take) { mutableStateOf(setOf<MixParam>()) }
    var changes by remember(take) { mutableStateOf<List<String>>(emptyList()) }
    var showChanges by remember(take) { mutableStateOf(false) }
    var before by remember(take) { mutableStateOf<MixSettings?>(null) }
    var message by remember(take) { mutableStateOf("") }

    val room = take.listeningMode == ListeningMode.SPEAKERS

    val timing = remember(take) { take.setup?.let { ReviewTiming(it, profiles?.previous(it)) } }

    fun applySmartMix() {
        val a = analysis
        if (a == null) {
            message = "Analyzing tracks…"
            return
        }
        if (style != VocalStyle.Raw && a.voice.active <= -50f) {
            message = "No clear mic signal. Your mix is unchanged."
            return
        }
        val heldVoice = if (MixParam.VOCAL_VOLUME in locked) mix.vocalVolume else null
        val heldMusic = if (MixParam.MUSIC_VOLUME in locked) mix.musicVolume else null
        val autoSync = timing?.base?.vocal == null && timing?.voice == null && !room && style != VocalStyle.Raw && MixParam.SYNC_OFFSET !in locked
        val sync = if (autoSync) a.vocalSyncMs ?: mix.syncOffsetMs else mix.syncOffsetMs
        var next = a.suggest(style, take.listeningMode, sync, heldVoice, heldMusic)
        next = next.copy(syncOffsetMs = sync, audioOffsetMs = mix.audioOffsetMs)
        for (p in locked) {
            next = next.withParam(p, mix.getParam(p))
        }
        val diffs = MixParam.entries.filter { p ->
            displayParam(p, mix.getParam(p)) != displayParam(p, next.getParam(p))
        }
        changes = diffs.map { p -> "${p.label} ${displayParam(p, mix.getParam(p))} → ${displayParam(p, next.getParam(p))}" }
        if (diffs.isNotEmpty()) before = mix
        onMixChange(next)
        message = if (diffs.isNotEmpty()) {
            "${style.name} · ${diffs.size} settings changed"
        } else {
            "Your settings already match."
        }
        if (autoSync) message += if (a.vocalSyncMs == null) " No reliable timing match. Vocal sync unchanged."
            else " Vocal sync ${displayParam(MixParam.SYNC_OFFSET, sync.toFloat())}."
    }

    Surface(shape = RoundedCornerShape(14.dp), color = Surface1) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header + Compare Original
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (room) "Speaker mix" else "Headphone mix",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                FilterChip(
                    selected = original,
                    onClick = onToggleCompare,
                    enabled = enabled,
                    label = { Text(if (original) "Return to mix" else "Compare original", fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Pink.copy(alpha = 0.25f),
                        selectedLabelColor = Color.White,
                    ),
                )
            }
            if (original) {
                Text(
                    "Original audio · Save MP4 uses your edited mix.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Pink,
                )
            }

            // Smart Mix Card
            Surface(shape = RoundedCornerShape(12.dp), color = Surface2) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("✦ Smart Mix", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Button(
                            onClick = { applySmartMix() },
                            enabled = enabled && analysis != null,
                            colors = ButtonDefaults.buttonColors(containerColor = Pink),
                        ) {
                            Text(if (analysis == null) "Analyzing…" else "Apply", color = Color.White, fontSize = 12.sp)
                        }
                    }

                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VocalStyle.entries.forEach { s ->
                            FilterChip(
                                selected = style == s,
                                onClick = { style = s },
                                enabled = enabled,
                                label = { Text(s.name, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Pink.copy(alpha = 0.25f),
                                    selectedLabelColor = Color.White,
                                ),
                            )
                        }
                    }

                    Text(
                        message.ifEmpty { "Balance the original tracks on this device. Adjust anything afterwards." },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (changes.isNotEmpty()) {
                        Text(
                            if (showChanges) "Hide changes ▲" else "What changed? (${changes.size}) ▼",
                            style = MaterialTheme.typography.labelMedium,
                            color = Pink,
                            modifier = Modifier.clickable { showChanges = !showChanges },
                        )
                        if (showChanges) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                changes.forEach { line ->
                                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }

                    if (mix.ducking > 0f && !room) {
                        Text(
                            "Music dips while you sing and returns during breaks. Adjust in Advanced → Music.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    analysis?.voice?.warnings?.forEach { warn ->
                        Text(warn, style = MaterialTheme.typography.bodySmall, color = Pink)
                    }
                }
            }

            if (take.vocalPcmFile == null) Text("No microphone audio was captured.", color = Pink, style = MaterialTheme.typography.bodySmall)
            if (take.backingPcmFile == null) Text("No separate music track was captured.", color = Pink, style = MaterialTheme.typography.bodySmall)

            // Basic / Advanced Tabs
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !advanced,
                    onClick = { advanced = false },
                    label = { Text("Basic") },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pink.copy(alpha = 0.25f), selectedLabelColor = Color.White),
                )
                FilterChip(
                    selected = advanced,
                    onClick = { advanced = true },
                    label = { Text("Advanced") },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pink.copy(alpha = 0.25f), selectedLabelColor = Color.White),
                )
            }

            // Advanced Group Tabs
            if (advanced) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MixGroup.entries.forEach { g ->
                        FilterChip(
                            selected = group == g,
                            onClick = { group = g },
                            label = { Text(g.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Pink.copy(alpha = 0.25f), selectedLabelColor = Color.White),
                        )
                    }
                }
            }

            // Parameter Controls
            if (advanced && group == MixGroup.TIMING && timing != null && profiles != null) {
                RememberTiming(timing, mix, profiles)
            }
            val visibleParams = if (advanced) group.params else BASIC_PARAMS
            visibleParams.forEach { param ->
                ParamControlRow(
                    param = param,
                    value = mix.getParam(param),
                    showLock = advanced && param != MixParam.AUDIO_OFFSET,
                    isLocked = param in locked,
                    enabled = enabled,
                    onToggleLock = {
                        locked = if (param in locked) locked - param else locked + param
                    },
                    onValueChange = { v ->
                        if (param == MixParam.SYNC_OFFSET) locked = locked + param
                        val updated = mix.withParam(param, v)
                        if (param == MixParam.SYNC_OFFSET) timing?.voice = updated.syncOffsetMs
                        if (param == MixParam.AUDIO_OFFSET) timing?.picture = updated.audioOffsetMs
                        onMixChange(updated)
                    },
                )
            }

            if (advanced) {
                Text(
                    if (group == MixGroup.TIMING) {
                        "Voice late? Move Vocal sync left. Voice early? Move it right. Unlock for Smart Mix. Audio/video moves both tracks together."
                    } else {
                        "Lock a setting to keep it when you apply Smart Mix."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Footer: Locked count + Undo mix + Reset all
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (locked.isNotEmpty()) "${locked.size} locked" else "Original tracks kept",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (before != null) {
                    OutlinedButton(
                        onClick = {
                            val prev = before ?: return@OutlinedButton
                            val sync = if (MixParam.SYNC_OFFSET in locked) mix.syncOffsetMs else prev.syncOffsetMs
                            onMixChange(prev.copy(syncOffsetMs = sync, audioOffsetMs = mix.audioOffsetMs))
                            before = null
                            changes = emptyList()
                            message = "Smart Mix undone."
                        },
                        enabled = enabled,
                    ) { Text("Undo mix", fontSize = 12.sp) }
                }
                OutlinedButton(
                    onClick = {
                        locked = emptySet()
                        before = null
                        changes = emptyList()
                        style = VocalStyle.Raw
                        message = "Reset to original."
                        timing?.voice = null
                        timing?.picture = null
                        onMixChange(VocalStyle.Raw.preset(take.listeningMode).copy(curves = analysis?.curves))
                    },
                    enabled = enabled,
                ) { Text("Reset all", fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun ParamControlRow(
    param: MixParam,
    value: Float,
    showLock: Boolean,
    isLocked: Boolean,
    enabled: Boolean,
    onToggleLock: () -> Unit,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(param.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(displayParam(param, value), style = MaterialTheme.typography.bodySmall, color = Pink)
                if (showLock) {
                    IconButton(onClick = onToggleLock, enabled = enabled, modifier = Modifier.size(28.dp)) {
                        Icon(
                            if (isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = if (isLocked) "Unlock ${param.label}" else "Lock ${param.label}",
                            tint = if (isLocked) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        if (param == MixParam.HUM) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0f, 50f, 60f).forEach { hz ->
                    FilterChip(
                        selected = value.roundToInt() == hz.roundToInt(),
                        onClick = { onValueChange(hz) },
                        enabled = enabled,
                        label = { Text(if (hz == 0f) "Off" else "${hz.roundToInt()} Hz", fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Pink.copy(alpha = 0.25f),
                            selectedLabelColor = Color.White,
                        ),
                    )
                }
            }
        } else {
            val range = when (param) {
                MixParam.VOCAL_VOLUME -> 0f..4f
                MixParam.MUSIC_VOLUME -> 0f..2f
                MixParam.HIGHPASS -> 0f..180f
                MixParam.OUTPUT -> 0.5f..1f
                MixParam.SYNC_OFFSET -> -VOCAL_SYNC_LIMIT_MS.toFloat()..VOCAL_SYNC_LIMIT_MS.toFloat()
                MixParam.AUDIO_OFFSET -> -1000f..1000f
                else -> 0f..100f
            }
            Slider(
                modifier = Modifier.semantics { contentDescription = param.label },
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = { raw ->
                    val snapped = when {
                        param.isTiming -> (raw / 5f).roundToInt() * 5f
                        param == MixParam.VOCAL_VOLUME || param == MixParam.MUSIC_VOLUME || param == MixParam.OUTPUT ->
                            (raw * 100f).roundToInt() / 100f
                        else -> raw.roundToInt().toFloat()
                    }
                    onValueChange(snapped)
                },
                valueRange = range,
                enabled = enabled,
                colors = SliderDefaults.colors(thumbColor = Pink, activeTrackColor = Pink),
            )
            if (param.isTiming) {
                val limit = if (param == MixParam.SYNC_OFFSET) VOCAL_SYNC_LIMIT_MS else 1000
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (step in listOf(-20, 0, 20)) {
                        OutlinedButton(
                            onClick = {
                                val next = if (step == 0) 0 else (value.roundToInt() + step).coerceIn(-limit, limit)
                                onValueChange(next.toFloat())
                            },
                            enabled = enabled,
                        ) {
                            Text(if (step == 0) "Reset" else "${if (step > 0) "+" else ""}$step ms", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}
