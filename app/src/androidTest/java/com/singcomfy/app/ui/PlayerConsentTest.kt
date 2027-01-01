package com.singcomfy.app.ui

import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.singcomfy.app.dsp.AiStemSeparator
import com.singcomfy.app.dsp.StemJobState
import com.singcomfy.app.lyrics.LyricsStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

class PlayerConsentTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "test-${UUID.randomUUID()}"

    @Test fun decliningDownloadLeavesTheModelAbsent() {
        assumeFalse("Requires a fresh install without a model", AiStemSeparator.hasModelFile(context))
        ui.setContent { AiStemCard(id, Uri.parse("content://test.invalid/$id"), "Test file") }
        ui.onNodeWithText("Get AI model (67 MB)").performClick()
        ui.onNodeWithText("Hugging Face", substring = true).assertExists()
        ui.onNodeWithText("Download and separate").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Download and separate").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(StemJobState.Idle, AiStemSeparator.jobState.value)
            assertFalse(AiStemSeparator.hasModelFile(context))
        }
    }

    @Test fun searchShowsMetadataAndCanBeCancelled() {
        ui.setContent { LocalLyricsCard(id, null, "test-name.flac", "Test artist", 0, 123_456) {} }
        ui.onNodeWithText("LRCLIB").performClick()
        ui.onNodeWithText("test-name.flac · Test artist · 123 s", substring = true).assertExists()
        ui.onNodeWithText("Search and save").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Search and save").assertDoesNotExist()
        assertNull(runBlocking { LyricsStore.load(context, id, null) })
    }

    @Test fun cachedSourceAndTimingAreClearedTogether() = runBlocking {
        // Simulate a response locally. Never contact the provider during tests.
        val cue = "[00:01.00]က"
        try {
            LyricsStore.save(context, id, cue, 500L, fromLrclib = true)
            val cached = checkNotNull(LyricsStore.load(context, id, null))
            assertEquals("lrclib", cached.source)
            assertEquals(500L, cached.offsetMs)
            assertEquals("က", cached.lines.single().text)
            LyricsStore.clear(context, id)
            assertNull(LyricsStore.load(context, id, null))
            val replacement = LyricsStore.save(context, id, cue)
            assertEquals("saved", replacement.source)
            assertEquals(0L, replacement.offsetMs)
        } finally {
            LyricsStore.clear(context, id)
        }
    }
}
