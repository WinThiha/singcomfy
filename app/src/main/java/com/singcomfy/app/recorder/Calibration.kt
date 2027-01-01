package com.singcomfy.app.recorder

import android.graphics.Bitmap
import android.media.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

private const val RATE = 48000
internal enum class CameraPhase { Ready, Countdown, Clap, Pause, Checking }
internal val pulseTimes = listOf(550, 1320, 1980, 2820, 3520)
internal fun pulse(i: Int): Short = (7000 * sin(PI * i / 1440) *
    sin(2 * PI * (600 + i * .95) * i / RATE)).toInt().toShort()

// Normalized matched filter at 12 kHz. Require a strong, repeatable return.
internal fun residual(mic: ShortArray, originMs: Int): Int? {
    val ref = DoubleArray(360) { pulse(it * 4).toDouble() }
    val energy = ref.sumOf { it * it }
    val offsets = pulseTimes.mapNotNull { time ->
        var best = .48
        var offset: Int? = null
        for (lag in -1800..6000) {
            val start = (originMs + time) * 48 + lag * 4
            if (start < 0 || start + 1440 > mic.size) continue
            var xy = 0.0
            var xx = 0.0
            for (i in ref.indices) {
                val x = mic[start + i * 4].toDouble()
                xy += x * ref[i]
                xx += x * x
            }
            if (xx < 360 * 80.0 * 80) continue
            val score = abs(xy) / sqrt(xx * energy)
            if (score > best) {
                best = score
                offset = (-lag / 12.0).roundToInt()
            }
        }
        offset
    }.sorted()
    if (offsets.size < 3 || offsets.last() - offsets.first() > 10) return null
    return offsets[offsets.size / 2]
}

private const val BEAT_MS = 750
private val practiceTimes = List(8) { BEAT_MS * (it + 1) }

// A short, repeating four-note phrase. The second pass has the same rhythm and a stronger attack.
private fun practiceNotes(): List<ShortArray> = listOf(523.25, 659.25, 783.99, 659.25).map { hz ->
    ShortArray(RATE / 5) { i ->
        val t = i.toDouble() / RATE
        val angle = 2 * PI * hz * t
        val envelope = min(1.0, t * 1000) * exp(-28 * t) * min(1.0, (.2 - t) * 200)
        (8500 * envelope * (sin(angle) + .25 * sin(2 * angle))).roundToInt().toShort()
    }
}

private suspend fun reference(engine: VideoRecorderEngine, practice: Boolean, tick: (Int) -> Unit): Int? {
    val times = if (practice) practiceTimes else pulseTimes
    val duration = if (practice) times.last() + BEAT_MS else 4000
    val samples = ShortArray(duration * 48)
    if (practice) {
        val notes = practiceNotes()
        for ((index, time) in times.withIndex()) {
            val note = notes[index % notes.size]
            for (i in note.indices) {
                samples[time * 48 + i] = if (index < 4) (note[i] / 2).toShort() else note[i]
            }
        }
    } else {
        for (time in times) for (i in 0 until 1440) samples[time * 48 + i] = pulse(i)
    }
    val track = AudioTrack.Builder().setTransferMode(AudioTrack.MODE_STATIC)
        .setAudioFormat(AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(samples.size * 2).build()
    try {
        check(track.write(samples, 0, samples.size) == samples.size)
        track.play()
        val stamp = AudioTimestamp()
        var anchor: Long? = null
        val deadline = System.nanoTime() + (duration + 1000L) * 1_000_000
        while (System.nanoTime() < deadline) {
            if (practice) withFrameNanos { } else delay(20)
            val head = track.playbackHeadPosition / 48
            if (head >= 500 && (practice || head <= 3300) && track.getTimestamp(stamp) && stamp.framePosition > 0)
                anchor = stamp.nanoTime - stamp.framePosition * 1_000_000_000L / RATE
            val ms = if (practice && anchor != null)
                ((System.nanoTime() - anchor) / 1_000_000L).toInt().coerceIn(0, duration) else head
            tick(ms)
            if (ms >= duration) break
        }
        val start = anchor ?: (System.nanoTime() - track.playbackHeadPosition * 1_000_000_000L / RATE)
        delay(300)
        withContext(Dispatchers.IO) { engine.pushBackingPcm(RATE, 1, samples, 0, samples.size, start) }
        return anchor?.let { ((it - engine.captureStartNs) / 1_000_000.0).roundToInt() }
    } finally {
        track.release()
    }
}

@Composable
internal fun ProfileSetup(initial: DeviceProfile, store: Profiles, route: Route, camera: String?,
    micAvailable: Boolean, engine: VideoRecorderEngine, frame: () -> Bitmap?, close: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val micReady by rememberUpdatedState(micAvailable)
    var draft by remember { mutableStateOf(initial) }
    var includeCamera by remember { mutableStateOf(camera != null) }
    var step by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var phase by remember { mutableStateOf(CameraPhase.Ready) }
    var cue by remember { mutableIntStateOf(3) }
    var manual by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var replay by remember { mutableStateOf<RecordedTake?>(null) }
    var playhead by remember { mutableIntStateOf(-1) }
    val practice = step == 3 || manual
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var invalid by remember { mutableStateOf(false) }
    val key = camera.takeIf { includeCamera }
    val video = key != null && step in 2..3
    fun discard() {
        replay?.cleanupTempFiles()
        replay = null
    }
    fun advance() {
        discard()
        message = ""
        manual = false
        retry = false
        step += if (step == 1 && key == null) 2 else 1
    }
    DisposableEffect(Unit) {
        onDispose { discard() }
    }
    LaunchedEffect(route.key) {
        if (route.key != draft.route.key) {
            invalid = true
            running = false
            discard()
        }
    }
    val showPreview = video && replay == null && !invalid && phase != CameraPhase.Checking
    LaunchedEffect(showPreview) {
        while (showPreview) {
            image = frame()
            delay(60)
        }
    }
    // A quick retry can set running back to true before this scope observes false.
    LaunchedEffect(running, attempt) {
        if (!running) return@LaunchedEffect
        var clip: RecordedTake? = null
        val frames = mutableListOf<Pair<Int, Bitmap>>()
        try {
            message = ""
            retry = true
            if (step == 2) {
                phase = CameraPhase.Countdown
                for (count in 3 downTo 1) {
                    cue = count
                    delay(1000)
                }
            }
            // A pause can arrive during the countdown before the sheet leaves composition.
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !micReady) {
                message = "Microphone unavailable. Retry when ready."
                return@LaunchedEffect
            }
            engine.checking = true
            engine.startRecording(video, draft.mode, if (step == 2) "Camera check" else "Timing check",
                false, StyleSelection.BuiltIn(VocalStyle.Raw), preferCameraLayout = true) {
                val bitmap = if (video) frame() else null
                if (step == 2 && bitmap != null && frames.size < 180) {
                    val ms = ((System.nanoTime() - engine.captureStartNs) / 1_000_000).toInt()
                    val scale = 320f / max(bitmap.width, bitmap.height)
                    frames.add(ms to Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true))
                }
                VideoRecorderEngine.FrameSnapshot(false, bitmap, false, null, null)
            }
            delay(250)
            val origin = if (step == 2) {
                for (number in 1..3) {
                    cue = number
                    phase = CameraPhase.Clap
                    delay(900)
                    phase = CameraPhase.Pause
                    delay(750)
                }
                phase = CameraPhase.Checking
                null
            } else reference(engine, practice) { playhead = it }
            withContext(Dispatchers.IO) { clip = engine.stopRecording() }
            val take = clip
            if (take?.vocalPcmFile == null || (video && !take.hasCameraVideo)) {
                message = "No clear recording. Check your microphone and camera, then retry or skip."
            } else if (step == 2 && key != null) {
                val check = withContext(Dispatchers.Default) {
                    val buffer = ByteBuffer.wrap(take.vocalPcmFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    try {
                        checkHands(context, frames, ShortArray(buffer.remaining()).also { buffer.get(it) }, draft.vocal?.ms ?: 0)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { ClapResult.Unavailable }
                }
                val offset = check.offset
                val result = if (offset == null) draft else draft.copy(cameras = draft.cameras + (key to Timing(offset, true)))
                replay = take.copy(setup = CaptureSetup(result, key), songTitle = check.title)
                clip = null
                message = ""
            } else if (step == 1 && !manual) {
                val value = origin?.let {
                    withContext(Dispatchers.Default) {
                        val buffer = ByteBuffer.wrap(take.vocalPcmFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        residual(ShortArray(buffer.remaining()).also { buffer.get(it) }, origin)
                    }
                }
                if (value == null) message = "The sounds were faint or inconsistent. Retry, adjust manually or skip."
                else {
                    draft = draft.copy(vocal = Timing(value, true))
                    advance()
                    message = "Audio checked automatically."
                }
            } else {
                replay = take.copy(setup = CaptureSetup(draft, key.takeIf { video }))
                clip = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "Check unavailable. Retry or skip."
        } finally {
            clip?.cleanupTempFiles()
            engine.cancelRecording()
            engine.checking = false
            playhead = -1
            phase = CameraPhase.Ready
            running = false
        }
    }
    replay?.let { take ->
        SetupSheet({ discard() }) {
            RecorderReviewScreen(take, null, {}, { discard() }, { discard() }, checkResult = { mix ->
                if (step == 1 || mix.syncOffsetMs != (draft.vocal?.ms ?: 0))
                    draft = draft.copy(vocal = Timing(mix.syncOffsetMs))
                if (video && (step == 2 || mix.audioOffsetMs != (draft.cameras[key]?.ms ?: 0)))
                    draft = draft.copy(cameras = draft.cameras + (key to
                        (take.setup?.picture?.takeIf { take.songTitle == ClapResult.SUCCESS && it.ms == mix.audioOffsetMs }
                            ?: Timing(mix.audioOffsetMs))))
                advance()
            })
        }
        return
    }
    val number = if (key == null && step > 2) step else step + 1
    SetupPanel(close, number, if (key == null) 4 else 5) {
        if (invalid) {
            SetupTitle("Audio device changed", "Restart the checks with your new setup.")
            SetupActions("Restart", {
                draft = DeviceProfile(route, recommendedMode(mediaOutput(context)?.type))
                invalid = false
                step = 0
                message = ""
                manual = false
                retry = false
            })
            return@SetupPanel
        }
        if (step == 0) {
            SetupTitle("Choose your setup", "How will you listen while recording?")
            ModeChoice(draft.mode) { draft = draft.copy(mode = it) }
            Column {
                SetupDetail(Icons.Rounded.Speaker, "Output", draft.route.output) {
                    draft = draft.copy(route = draft.route.copy(output = it))
                }
                HorizontalDivider(color = Color.White.copy(alpha = .08f))
                SetupDetail(Icons.Rounded.Mic, "Microphone", draft.route.mic) {
                    draft = draft.copy(route = draft.route.copy(mic = it))
                }
                HorizontalDivider(color = Color.White.copy(alpha = .08f))
                if (camera != null) {
                    val label = if (camera.startsWith("true")) "Front camera" else "Rear camera"
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.Videocam, null, Modifier.size(20.dp), tint = SetupMuted)
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(includeCamera, { includeCamera = it },
                            Modifier.semantics { contentDescription = "Include camera" })
                    }
                } else SetupDetail(Icons.Rounded.VideocamOff, "Camera", "Audio only")
            }
            if (key != null && initial.revision > 0) TextButton({ step = 2 }) { Text("Check camera only") }
            SetupActions("Check timing", ::advance, skipLabel = "Skip checks", skip = { step = 4 })
        } else if (step == 4) {
            fun status(t: Timing?) = when { t == null -> "Unchecked"; t.automatic -> "Automatic"; else -> "Manual" }
            SetupTitle("Save your setup", "${draft.mode.label} · ${draft.route.mic}")
            ProfileIdentity(draft) { draft = it }
            Column {
                SetupDetail(Icons.Rounded.GraphicEq, "Vocal sync", status(draft.vocal))
                if (key != null) SetupDetail(Icons.Rounded.Videocam, "Audio/video sync", status(draft.cameras[key]))
            }
            if (message.isNotEmpty()) Text(message, color = SetupMuted)
            SetupActions("Save profile", {
                if (store.save(draft.copy(name = draft.name.trim()))) close()
                else message = "Couldn’t save. Retry or reopen your profile."
            }, enabled = draft.name.isNotBlank())
        } else {
            val title = when (step) {
                1 -> if (manual) "Adjust manually" else "Check audio"
                2 -> "Check camera"
                else -> "Try them together"
            }
            if (step == 2) CameraPrompt(phase, cue, image)
            else SetupTitle(title, when {
                practice -> "Listen to the four grey notes. Clap or sing as each pink dot reaches the ring."
                draft.mode == ListeningMode.HEADPHONES -> "Hold one earpiece near your microphone. Listen for five short sounds."
                else -> "We’ll play five short sounds. Keep your phone still and let the mic pick them up."
            })
            val beat = pulseTimes.any { playhead - it in 0..110 }
            if (running && practice) PracticeCue(playhead)
            if (step != 2 && video) CameraPreview(image)
            else if (!video && !(running && practice)) {
                Row(Modifier.fillMaxWidth().height(110.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                    for (h in listOf(6,10,17,30,18,10,24,39,65,39,23,12,7,13,30,54,84,53,32,14,8,15,24,36,25,13,8,5)) {
                        Box(Modifier.width(4.dp).height((if (running && !beat) h / 3 else h).dp)
                            .background(SetupAccent, RoundedCornerShape(2.dp)))
                    }
                }
            }
            if (message.isNotEmpty()) Text(message, color = SetupMuted)
            if (running && step != 2 && !practice) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (beat) "● Beat" else "Listening…", Modifier.align(Alignment.CenterHorizontally))
            } else if (!running) {
                if (!micAvailable) Text("Allow microphone access to check timing.")
                if (step == 1 && !manual) TextButton({
                    manual = true
                    message = ""
                    retry = false
                }, Modifier.align(Alignment.CenterHorizontally)) { Text("Adjust manually", color = Color.White) }
                if (draft.mode == ListeningMode.SPEAKERS && (manual || step == 3)) {
                    Text("Vocal sync moves the whole room recording, including the music.",
                        color = SetupMuted, style = MaterialTheme.typography.bodySmall)
                }
                SetupActions(if (retry) "Retry" else "Start check", { attempt++; running = true },
                    enabled = micAvailable, skip = ::advance)
            }
        }
    }
}

@Composable
private fun PracticeCue(ms: Int) {
    // The target is fixed. The next three notes approach from the right.
    val elapsed = ms - practiceTimes.first()
    val index = if (elapsed < 0) -1 else elapsed / BEAT_MS
    val finished = ms >= practiceTimes.last() + 300
    val label = when {
        finished -> "Done · Preparing replay…"
        index < 0 -> "Get ready"
        index == 3 -> "Clap on pink"
        index < 3 -> "Get ready · ${4 - index}"
        else -> "Clap · ${index - 3} of 4"
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.headlineSmall,
            color = if (index >= 4 && !finished) SetupAccent else Color.White)
        Canvas(Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF24222B))) {
            val target = Offset(size.width * .17f, center.y)
            val spacing = (size.width - target.x) / 3.25f
            drawLine(Color.White.copy(alpha = .16f), Offset(0f, center.y),
                Offset(size.width, center.y), 2.dp.toPx())
            val hit = practiceTimes.indexOfLast { ms - it in 0..150 }
            val accent = if (hit >= 4) SetupAccent else Color.White
            if (hit >= 0) {
                val fade = 1f - (ms - practiceTimes[hit]) / 150f
                drawCircle(accent.copy(alpha = .24f * fade), (30 - 10 * fade).dp.toPx(), target)
            }
            drawCircle(accent, 17.dp.toPx(), target, style = Stroke(2.5.dp.toPx()))
            practiceTimes.forEachIndexed { i, at ->
                val distance = (at - ms.coerceAtLeast(0)).toFloat() / BEAT_MS
                val alpha = min((distance + .4f) / .4f, (3.25f - distance) / .4f).coerceIn(0f, 1f)
                val color = if (i < 4) SetupMuted else SetupAccent
                drawCircle(color.copy(alpha = alpha), if (i < 4) 7.dp.toPx() else 11.dp.toPx(),
                    Offset(target.x + spacing * distance, center.y))
            }
        }
    }
}

@Composable
private fun CameraPreview(preview: Bitmap?) {
    Box(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(18.dp))
        .background(Color.Black), contentAlignment = Alignment.Center) {
        if (preview != null && !preview.isRecycled) {
            Image(preview.asImageBitmap(), "Live camera", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else Text("Starting camera…", color = SetupMuted)
    }
}

@Composable
internal fun CameraPrompt(phase: CameraPhase, cue: Int, image: Bitmap?) {
    when (phase) {
        CameraPhase.Ready -> SetupTitle("Check camera", "Keep both hands in view. After the countdown, clap once at each of the three prompts.")
        CameraPhase.Countdown -> SetupTitle("Get ready · $cue", "Hold your hands apart. Wait for “Clap now”.")
        CameraPhase.Clap -> SetupTitle("Clap now · $cue of 3", "Recording · Clap once, then separate your hands.")
        CameraPhase.Pause -> if (cue == 3) SetupTitle("All done", "No more claps. You can lower your hands.")
            else SetupTitle("Wait · $cue of 3", "Recording · Keep your hands apart.")
        CameraPhase.Checking -> {
            SetupTitle("Recording stopped", "You can lower your hands. No more claps needed.")
            Box(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(18.dp))
                .background(Color.Black), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator(color = SetupAccent)
                    Text("Checking your timing…")
                }
            }
            return
        }
    }
    CameraPreview(image)
    if (phase == CameraPhase.Clap || phase == CameraPhase.Pause) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(3) { i ->
                Box(Modifier.weight(1f).height(6.dp).background(
                    if (i < cue) SetupAccent else Color.DarkGray, RoundedCornerShape(3.dp)))
            }
        }
    }
}

@Composable
internal fun CheckControls(take: RecordedTake, mix: MixSettings, update: (MixSettings) -> Unit) {
    Text(when {
        !take.hasCameraVideo -> "Adjust manually · Compare your voice with the beat."
        take.backingPcmFile != null -> "Compare your voice with the beat and the video."
        take.songTitle == ClapResult.SUCCESS -> "Replay to check that the clap matches your hands."
        else -> "${take.songTitle}. Retry or use slow motion to match the sound to your hands."
    })
    if (take.backingPcmFile != null) {
        Text("Vocal sync · ${mix.syncOffsetMs} ms")
        Slider(mix.syncOffsetMs.toFloat(), { update(mix.copy(syncOffsetMs = it.roundToInt())) }, valueRange = -1000f..1000f)
    }
    if (take.hasCameraVideo) {
        Text("Audio/video sync · ${mix.audioOffsetMs} ms")
        Slider(mix.audioOffsetMs.toFloat(), { update(mix.copy(audioOffsetMs = it.roundToInt())) }, valueRange = -1000f..1000f)
    }
}
