package com.singcomfy.app.recorder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MixerTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "mixer-test").apply { mkdirs() }

    private fun take(lag: Int = 720, independent: Boolean = false, prefix: String = ""): RecordedTake {
        val rng = Random(132)
        val music = ShortArray(48000 * 10) { i ->
            (rng.nextInt(-11500, 11500) + 2000 * sin(i * 2 * PI * 90 / 48000)).toInt().toShort()
        }
        val voice = ShortArray(music.size) { i ->
            val gain = if (i / 24000 % 2 == 0) 1.0 else .22
            val sound = if (independent) rng.nextInt(-11000, 11000)
                else music.getOrNull(i - lag * 48)?.toInt() ?: 0
            (gain * (sound + 4000 * sin(i * 2 * PI * 50 / 48000) +
                3600 * sin(i * 2 * PI * 3300 / 48000))).toInt().toShort()
        }
        fun stem(name: String, samples: ShortArray): File {
            val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buf.asShortBuffer().put(samples)
            return File(dir, prefix + name).apply { writeBytes(buf.array()) }
        }
        return RecordedTake(splitVideoFile = null, cameraVideoFile = null, vocalPcmFile = stem("voice", voice),
            vocalSampleRate = 48000, backingPcmFile = stem("music", music), backingSampleRate = 48000,
            backingChannels = 1, durationMs = 10000, listeningMode = ListeningMode.HEADPHONES, songTitle = "Mixer test")
    }

    @Test fun syncConfidenceAndDirection() = runBlocking {
        assertEquals(-720, estimateVocalSync(take()))
        assertEquals(380, estimateVocalSync(take(-380)))
        assertEquals(0, estimateVocalSync(take(0)))
        assertNull(estimateVocalSync(take(independent = true)))
        assertNull(estimateVocalSync(take().copy(listeningMode = ListeningMode.SPEAKERS)))
        assertNull(estimateVocalSync(take().copy(backingPcmFile = null)))
    }

    @Test fun delayedWebCallbacksPreserveSourceTime() {
        val engine = VideoRecorderEngine(context)
        engine.startRecording(false, ListeningMode.HEADPHONES, "Test", false) { error("No camera") }
        val start = System.currentTimeMillis().toDouble() + 10
        val block = ShortArray(9600) { 321 }
        engine.pushWebBackingPcm(48000, block, start)
        Thread.sleep(460)
        engine.pushWebBackingPcm(48000, block, start + 100)
        engine.pushWebBackingPcm(48000, block, start + 100) // duplicate
        engine.pushWebBackingPcm(48000, block, start + 300) // actual gap
        val take = requireNotNull(engine.stopRecording())
        val pcm = ByteBuffer.wrap(take.backingPcmFile!!.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val first = (0 until pcm.limit()).first { pcm[it].toInt() == 321 }
        assertEquals(4 * block.size, pcm.limit() - first)
        for (i in 0 until 4 * block.size) {
            assertEquals(if (i / block.size == 2) 0 else 321, pcm[first + i].toInt())
        }
        take.cleanupTempFiles()
    }

    @Test fun libraryTapClipsOverlapAndResamplesMono() {
        val engine = VideoRecorderEngine(context)
        engine.startRecording(false, ListeningMode.HEADPHONES, "Test", false) { error("No camera") }
        val start = System.nanoTime() + 10_000_000L
        val pcm = ShortArray(4800) { (it + 1).toShort() }
        engine.pushBackingPcm(48000, 2, pcm, 400, 1200, start)
        engine.pushBackingPcm(48000, 2, pcm, 400, 1200, start + 12_500_000L)
        engine.pushBackingPcm(44100, 1, pcm, 0, 4410, start + 50_000_000L)
        val take = requireNotNull(engine.stopRecording())
        val data = ByteBuffer.wrap(take.backingPcmFile!!.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val first = (0 until data.limit()).first { data[it].toInt() != 0 }
        assertEquals(401, data[first].toInt())
        assertEquals(1601, data[first + 2400].toInt())
        assertEquals(14400, data.limit() - first)
        assertEquals(1, data[first + 4800].toInt())
        assertEquals(data[first + 4802], data[first + 4803])
        take.cleanupTempFiles()
    }

    private fun click(text: String) = ui.onAllNodes(hasText(text) and hasClickAction()).onFirst()
        .performSemanticsAction(SemanticsActions.OnClick)
    private fun slide(label: String, value: Float) = ui.onNodeWithContentDescription(label)
        .performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(value) }

    @Test fun profileConsent() {
        val store = Profiles(android.util.AtomicFile(File(dir, java.util.UUID.randomUUID().toString())))
        val route = Route("USB", "Headset", "usb")
        val setup = CaptureSetup(DeviceProfile(route, ListeningMode.HEADPHONES), "front")
        val t = take().copy(setup = setup)
        ui.setContent { RecorderReviewScreen(t, null, {}, {}, {}, store) }
        click("Fine-tune")
        click("Timing")
        slide("Vocal sync", -80f)
        slide("Audio/video", 100f)
        click("This take only")
        ui.runOnIdle { assertTrue(store.all.isEmpty()) }
        click("Create profile")
        click("Save profile")
        ui.runOnIdle {
            val saved = store.all.single()
            assertEquals(Timing(-80), saved.vocal)
            assertEquals(Timing(100), saved.cameras["front"])
            assertNull(setup.profile.vocal)
        }
        slide("Vocal sync", -60f)
        click("Update profile")
        click("Save profile")
        ui.runOnIdle {
            val saved = store.all.single()
            assertEquals(Timing(-60), saved.vocal)
            assertEquals(Timing(100), saved.cameras["front"])
            assertNull(CaptureSetup(saved, "rear").picture)
            assertFalse(store.save(saved.copy(revision = 1)))
        }
    }

    @Test fun threeClapsNeedVisibleContact() = runBlocking {
        val pcm = ShortArray(48000 * 4)
        val contacts = listOf(1000, 2000, 3000).flatMap { time ->
            pcm[time * 48] = 12000
            listOf(time - 60 to 1.4f, time + 20 to .35f, time + 110 to 1.5f)
        }
        assertEquals(100, clapAdjustment(pcm, contacts, -80).offset)
        assertEquals(ClapResult.Obscured, clapAdjustment(pcm, contacts.drop(3), -80))
        assertEquals(ClapResult.Faint, clapAdjustment(ShortArray(pcm.size), contacts, -80))
        val blank = android.graphics.Bitmap.createBitmap(180, 320, android.graphics.Bitmap.Config.ARGB_8888)
        assertEquals(ClapResult.Obscured, checkHands(context, listOf(0 to blank), pcm, 0))
    }

    @Test fun quietClapsOverRoomNoise() {
        val pcm = ShortArray(48000 * 5) { 170 }
        val contacts = listOf(850, 2400, 3900).flatMap { time ->
            pcm[(time - 40) * 48] = 610
            pcm[time * 48] = 1100
            listOf(time - 60 to 1.6f, time + 30 to .4f, time + 150 to 1.5f)
        }
        assertEquals(30, clapAdjustment(pcm, contacts, 0).offset)
        assertEquals(ClapResult.Faint, clapAdjustment(ShortArray(pcm.size) { 900 }, contacts, 0))
        assertEquals(ClapResult.Obscured, clapAdjustment(pcm, emptyList(), 0))
    }

    @Test fun extraClapsAndHeldPalms() {
        val pcm = ShortArray(48000 * 6)
        fun contacts(vararg offsets: Int) = offsets.flatMapIndexed { index, offset ->
            val sound = 600 + index * 850
            pcm[sound * 48] = if (index == 0) 30000 else 3000
            val touch = sound + offset
            listOf(touch - 60 to 1.4f, touch to .6f, touch + 150 to .25f, touch + 350 to 1.5f)
        }
        assertEquals(100, clapAdjustment(pcm, contacts(-10, 20, 50), -80).offset)
        assertEquals(20, clapAdjustment(pcm, contacts(20, 20, 20, 20, 20, 20), 0).offset)
        assertEquals(20, clapAdjustment(pcm, contacts(20, 20, 20, 180), 0).offset)
        assertEquals(ClapResult.Inconsistent, clapAdjustment(pcm, contacts(0, 0, 0, 120, 120, 120), 0))
        assertEquals(ClapResult.Inconsistent, clapAdjustment(pcm, contacts(-110, 0, 120), 0))
        assertEquals(ClapResult.Obscured, clapAdjustment(pcm, listOf(500 to 1.5f, 600 to .3f, 710 to 1.5f), 0))
    }

    @Test fun cameraCheckPrompts() {
        val phase = mutableStateOf(CameraPhase.Countdown)
        val frame = android.graphics.Bitmap.createBitmap(180, 320, android.graphics.Bitmap.Config.ARGB_8888)
        ui.setContent { Column { CameraPrompt(phase.value, 3, frame) } }
        ui.onNodeWithText("Get ready · 3").assertExists()
        ui.runOnIdle { phase.value = CameraPhase.Clap }
        ui.onNodeWithText("Clap now · 3 of 3").assertExists()
        ui.onNodeWithContentDescription("Live camera").assertExists()
        ui.runOnIdle { phase.value = CameraPhase.Checking }
        ui.onNodeWithText("Recording stopped").assertExists()
        ui.onNodeWithText("Checking your timing…").assertExists()
        ui.onNodeWithText("Clap now", substring = true).assertDoesNotExist()
        ui.onNodeWithContentDescription("Live camera").assertDoesNotExist()
        ui.onNodeWithText("Listening…").assertDoesNotExist()
    }

    @Test fun cameraSetupSequence() {
        val store = Profiles(android.util.AtomicFile(File(dir, java.util.UUID.randomUUID().toString())))
        val route = Route("USB", "Phone", "usb")
        val engine = VideoRecorderEngine(context)
        val frame = android.graphics.Bitmap.createBitmap(360, 640, android.graphics.Bitmap.Config.ARGB_8888)
        ui.setContent {
            ProfileSetup(DeviceProfile(route, ListeningMode.HEADPHONES), store, route, "front", true, engine, { frame }, {})
        }
        click("Check timing")
        click("Skip")
        ui.mainClock.autoAdvance = false
        try {
            click("Start check")
            ui.mainClock.advanceTimeBy(150)
            ui.onNodeWithText("Get ready · 3").assertExists()
            ui.mainClock.advanceTimeBy(3300)
            for (i in 1..3) {
                ui.onNodeWithText("Clap now · $i of 3").assertExists()
                ui.onNodeWithText("Listening…").assertDoesNotExist()
                ui.mainClock.advanceTimeBy(1650)
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        // No microphone is attached to this test engine. The user must be able to retry.
        ui.waitUntil(15000) { ui.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
        ui.mainClock.autoAdvance = false
        try {
            click("Retry")
            ui.waitUntil(timeoutMillis = 3000) {
                ui.mainClock.advanceTimeByFrame()
                ui.onAllNodesWithText("Get ready · 3").fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        assertTrue(store.all.isEmpty())
    }

    @Test fun referenceConfidence() {
        fun recording(offsets: List<Int>) = ShortArray(48 * 4400).also { mic ->
            pulseTimes.zip(offsets).forEach { (time, lag) ->
                for (i in 0 until 1440) mic[(time + lag) * 48 + i] = pulse(i)
            }
        }
        assertEquals(-80, residual(recording(List(5) { 80 }), 0))
        assertNull(residual(recording(emptyList()), 0))
        assertNull(residual(recording(listOf(10, 40, 80, 45, 10)), 0))
    }

    @Test fun profilePresetsAndIcons() {
        assertEquals(ListeningMode.SPEAKERS, recommendedMode(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        val file = android.util.AtomicFile(File(dir, java.util.UUID.randomUUID().toString()))
        val store = Profiles(file)
        val route = Route("Phone speaker", "Phone mic", "local")
        val initial = DeviceProfile(route, ListeningMode.SPEAKERS, vocal = Timing(-80, true),
            cameras = mapOf("front" to Timing(100)))
        val profile = mutableStateOf(initial)
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ProfileIdentity(profile.value) { profile.value = it }
            }
        }
        click("Living room")
        ui.onNodeWithContentDescription("Change profile icon · Home").performClick()
        ui.onNodeWithContentDescription("Use Star icon").performClick()
        ui.runOnIdle {
            assertTrue(store.save(profile.value))
            assertEquals(initial.copy(revision = 1, name = "Living room", icon = "Star"), Profiles(file).selected)
        }
    }

    @Test fun onboarding() {
        val file = android.util.AtomicFile(File(dir, java.util.UUID.randomUUID().toString()))
        val store = Profiles(file)
        val open = mutableStateOf(false)
        val route = Route("USB", "Phone", "usb")
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ProfileButton(store.selected, ListeningMode.HEADPHONES, store.all.isEmpty(), Modifier) { open.value = true }
                ProfileSelector(store, store.selected, ListeningMode.HEADPHONES, route, null, open.value,
                    { open.value = it }, {}, {})
            }
        }
        click("Maybe later")
        assertFalse(Profiles(file).invite)
        ui.onNodeWithContentDescription("Device profile · No profile selected").performClick()
        ui.onNodeWithText("Create your first profile").assertExists()
        ui.runOnIdle {
            open.value = false
            assertTrue(store.save(DeviceProfile(route, ListeningMode.SPEAKERS)))
        }
        ui.onNode(hasStateDescription("Headphones · Device setup available")).assertDoesNotExist()
        ui.runOnIdle { assertTrue(store.remove(store.all.single())) }
        ui.onNode(hasStateDescription("Headphones · Device setup available")).assertExists()
        ui.onNodeWithText("Maybe later").assertDoesNotExist()
    }

    @Test fun seekThroughCameraLayouts() {
        val source = take().copy(durationMs = 6500)
        val clip = File(dir, "seek.mp4")
        OutputVideoExporter.export(context, source, RecorderLayout.VISUALIZER, MixSettings(), AudioOutputConfig(), null, clip)
        val other = clip.copyTo(File(dir, "other.mp4"), overwrite = true)
        val t = source.copy(splitVideoFile = clip, cameraVideoFile = other)
        ui.setContent { RecorderReviewScreen(t, null, {}, {}, {}) }
        fun playPause(label: String) = ui.onAllNodesWithContentDescription(label).onLast().performClick()
        val timeline = ui.onNodeWithContentDescription("Preview position")
        fun seek(fraction: Float) = timeline.performSemanticsAction(SemanticsActions.SetProgress) { it(fraction) }
        click("Layout")
        seek(5000f / t.durationMs)
        seek(0f)
        playPause("Play preview")
        repeat(10) { i ->
            seek(((i * 37) % 63) / 100f)
            if (i == 3) click("Selfie")
            if (i == 6) click("Split")
        }
        seek(0f)
        ui.waitUntil(10000) {
            timeline.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current >= 1000f / t.durationMs
        }
        playPause("Pause preview")
        seek(0f)
        ui.onAllNodesWithContentDescription("Play preview").onLast().assertExists()
    }

    @Test fun reviewAndPreview() {
        val take = take()
        ui.setContent { RecorderReviewScreen(take, null, {}, {}, {}) }
        ui.waitUntil(30000) { ui.onAllNodesWithText("Auto-applied", substring = true).fetchSemanticsNodes().isNotEmpty() }
        click("Fine-tune")
        click("Timing")
        ui.onNodeWithText("-720 ms").assertExists()
        slide("Vocal sync", -820f)
        click("+20 ms")
        ui.onNodeWithText("-800 ms").assertExists()
        click("-20 ms")
        slide("Audio/video", 120f)
        click("Re-analyze")
        ui.onNodeWithText("-820 ms").assertExists()
        ui.onNodeWithText("+120 ms").assertExists()
        click("Reset")
        ui.onNodeWithContentDescription("Unlock Vocal sync").performScrollTo().performClick()
        click("Re-analyze")
        ui.onNodeWithText("-720 ms").assertExists()
        click("Undo")
        ui.onNodeWithText("0 ms").assertExists()
        click("Reset raw")
        ui.onAllNodesWithText("0 ms").assertCountEquals(2)
        click("Done")
        for (style in VocalStyle.entries) {
            click(style.label)
        }
    }

    @Test fun controlToMp4() {
        val take = take()
        val analysis = runBlocking { analyze(take) }
        val base = VocalStyle.Raw.preset(take.listeningMode).copy(curves = analysis.curves)
        val state = mutableStateOf(base)
        val locked = mutableStateOf(setOf<MixParam>())
        val player = AudioStemMixer.LiveStemPreviewPlayer(take)
        ui.setContent {
            StudioFineTuneSheet(
                take = take,
                style = StyleSelection.BuiltIn(VocalStyle.Raw),
                customPresets = emptyList(),
                analysis = analysis,
                mix = state.value,
                original = false,
                playing = false,
                loop = false,
                currentPosMs = 0L,
                locked = locked.value,
                changes = emptyList(),
                canUndo = false,
                enabled = true,
                timing = null,
                profiles = null,
                initialGroup = MixGroup.CLEAN,
                onGroupChange = {},
                onDismiss = {},
                onTogglePlay = {},
                onSeek = {},
                onToggleCompare = {},
                onToggleLoop = {},
                onParamChange = { p, v ->
                    val next = state.value.withNumericParam(p, v)
                    state.value = next
                    player.settings = next
                },
                onReverbSpaceChange = { sp ->
                    val next = state.value.copy(reverbSpace = sp)
                    state.value = next
                    player.settings = next
                },
                onDelayStyleChange = { ds ->
                    val next = state.value.copy(delayStyle = ds)
                    state.value = next
                    player.settings = next
                },
                onToggleLock = { p -> locked.value = if (p in locked.value) locked.value - p else locked.value + p },
                onReanalyze = {},
                onUndo = {},
                onResetRaw = {},
                onSavePreset = { _, _ -> },
                timingVideoPreview = {},
            )
        }
        val clip = take.copy(durationMs = 2200)
        val video = File(dir, "base.mp4")
        OutputVideoExporter.export(context, clip, RecorderLayout.VISUALIZER, base, AudioOutputConfig(), null, video)
        val seen = mutableSetOf<MixParam>()
        player.start(0, base)
        try {
            fun exercise(p: MixParam) {
                ui.runOnIdle { state.value = base; player.settings = base }
                when (p) {
                    MixParam.HUM -> {
                        click("60 Hz")
                        assertEquals(60f, player.settings.hum)
                        click("50 Hz")
                    }
                    MixParam.REVERB_SPACE -> {
                        ui.runOnIdle { state.value = base.copy(reverb = 45f); player.settings = state.value }
                        click(ReverbSpace.Arena.label)
                        assertEquals(ReverbSpace.Arena, player.settings.reverbSpace)
                    }
                    MixParam.DELAY_STYLE -> {
                        ui.runOnIdle { state.value = base.copy(delay = 45f); player.settings = state.value }
                        click(DelayStyle.Ballad.label)
                        assertEquals(DelayStyle.Ballad, player.settings.delayStyle)
                    }
                    else -> slide(
                        p.label,
                        when (p) {
                            MixParam.INPUT_GAIN, MixParam.VOCAL_VOLUME, MixParam.MUSIC_VOLUME, MixParam.OUTPUT -> 0.55f
                            MixParam.SYNC_OFFSET -> -720f
                            MixParam.AUDIO_OFFSET -> 310f
                            else -> 95f
                        },
                    )
                }
                ui.waitForIdle()
                assertNotEquals(p.name, base, player.settings)
                assertEquals(state.value, player.settings)
                if (seen.add(p)) {
                    val out = File(dir, "${p.name}.mp4")
                    AudioStemMixer.exportMixedMp4(video, clip, player.settings, out) {}
                    assertTrue(p.name, out.length() > 1000)
                    assertFalse(p.name, audioPackets(out).contentEquals(audioPackets(video)))
                }
            }
            for (g in MixGroup.entries) {
                click(g.label)
                for (p in g.params) {
                    exercise(p)
                    if (!p.isTiming) {
                        ui.onNodeWithContentDescription("Lock ${p.label}").performScrollTo().performClick()
                        ui.onNodeWithContentDescription("Unlock ${p.label}").performClick()
                    }
                }
            }
            assertEquals(MixParam.entries.toSet(), seen)
        } finally { player.onComplete = null; player.stop() }
    }

    private fun audioPackets(file: File): ByteArray {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            extractor.selectTrack(track)
            val data = java.io.ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(16384)
            while (true) {
                buffer.clear()
                val bytes = extractor.readSampleData(buffer, 0)
                if (bytes < 0) break
                data.write(buffer.array(), 0, bytes)
                extractor.advance()
            }
            assertTrue(data.size() > 0)
            return data.toByteArray()
        } finally { extractor.release() }
    }
}
