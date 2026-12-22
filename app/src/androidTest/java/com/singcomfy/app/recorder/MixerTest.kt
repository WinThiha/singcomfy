package com.singcomfy.app.recorder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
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

    private fun take(lag: Int = 720, independent: Boolean = false): RecordedTake {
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
            return File(dir, name).apply { writeBytes(buf.array()) }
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
        .performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    private fun slide(label: String, value: Float) = ui.onNodeWithContentDescription(label)
        .performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(value) }

    @Test fun reviewAndPreview() {
        val take = take()
        ui.setContent { RecorderReviewScreen(take, null, {}, {}, {}) }
        ui.waitUntil(30000) { ui.onAllNodesWithText("Apply").fetchSemanticsNodes().isNotEmpty() }
        click("Apply")
        click("Advanced")
        click("Timing")
        ui.onNodeWithText("-720 ms").assertExists()
        ui.onAllNodesWithContentDescription("Play preview").onLast().performScrollTo().performClick()
        click("Loop take")
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).onFirst()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(.24f) }
        click("+5s")
        click("−5s")
        slide("Vocal sync", -820f)
        click("+20 ms")
        ui.onNodeWithText("-800 ms").assertExists()
        click("-20 ms")
        slide("Audio/video sync", 120f)
        click("Apply")
        ui.onNodeWithText("-820 ms").assertExists()
        ui.onNodeWithText("+120 ms").assertExists()
        click("Compare original")
        click("Return to mix")
        ui.onAllNodesWithContentDescription("Pause preview").onLast().performScrollTo().performClick()
        click("Reset")
        ui.onNodeWithContentDescription("Unlock Vocal sync").performScrollTo().performClick()
        click("Apply")
        ui.onNodeWithText("-720 ms").assertExists()
        click("Undo mix")
        ui.onNodeWithText("0 ms").assertExists()
        click("Reset all")
        ui.onAllNodesWithText("0 ms").assertCountEquals(2)
        for (style in VocalStyle.entries) {
            click(style.name)
            click("Apply")
        }
    }

    @Test fun controlToMp4() {
        val take = take()
        val analysis = runBlocking { analyze(take) }
        val base = VocalStyle.Raw.preset(take.listeningMode).copy(curves = analysis.curves)
        val state = mutableStateOf(base)
        val player = AudioStemMixer.LiveStemPreviewPlayer(take)
        ui.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                StudioMixerPanel(take, analysis, state.value, false, true,
                    { state.value = it; player.settings = it }, {})
            }
        }
        val clip = take.copy(durationMs = 2200)
        val video = File(dir, "base.mp4")
        OutputVideoExporter.export(context, clip, RecorderLayout.VISUALIZER, base, AudioOutputConfig(), null, video)
        val seen = mutableSetOf<MixParam>()
        player.loop = true
        player.start(0, base)
        try {
            fun exercise(p: MixParam) {
                ui.runOnIdle { state.value = base; player.settings = base }
                if (p == MixParam.HUM) {
                    click("60 Hz")
                    assertEquals(60f, player.settings.hum)
                    click("Off")
                    assertEquals(0f, player.settings.hum)
                    click("50 Hz")
                } else slide(p.label, when (p) {
                    MixParam.VOCAL_VOLUME, MixParam.MUSIC_VOLUME, MixParam.OUTPUT -> .55f
                    MixParam.SYNC_OFFSET -> -720f
                    MixParam.AUDIO_OFFSET -> 310f
                    else -> 95f
                })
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
            for (p in listOf(MixParam.VOCAL_VOLUME, MixParam.MUSIC_VOLUME, MixParam.WARMTH,
                MixParam.CLARITY, MixParam.REVERB)) exercise(p)
            click("Advanced")
            for ((tab, params) in mapOf(
                "Voice" to listOf(MixParam.VOCAL_VOLUME, MixParam.WARMTH, MixParam.CLARITY, MixParam.LEVELING,
                    MixParam.COMPRESSION, MixParam.HIGHPASS, MixParam.HUM),
                "Space" to listOf(MixParam.REVERB, MixParam.DELAY),
                "Music" to listOf(MixParam.MUSIC_VOLUME, MixParam.DUCKING, MixParam.BASS, MixParam.OUTPUT),
                "Timing" to listOf(MixParam.SYNC_OFFSET, MixParam.AUDIO_OFFSET),
            )) {
                click(tab)
                for (p in params) {
                    exercise(p)
                    if (!p.isTiming) {
                        ui.onNodeWithContentDescription("Lock ${p.label}").performScrollTo().performClick()
                        ui.onNodeWithContentDescription("Unlock ${p.label}").performClick()
                    }
                }
            }
            assertEquals(MixParam.entries.toSet(), seen)
        } finally { player.stop() }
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
