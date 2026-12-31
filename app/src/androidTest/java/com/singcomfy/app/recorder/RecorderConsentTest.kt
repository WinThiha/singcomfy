package com.singcomfy.app.recorder

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.singcomfy.app.player.PlayerHolder
import com.singcomfy.app.ui.WebHolder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class RecorderConsentTest {
    @get:Rule val ui = createComposeRule()

    @Test fun librarySetupCanBeDismissedBeforePreview() = checkSetup(RecorderSource.LIBRARY)
    @Test fun webSetupCanBeDismissedBeforePreview() = checkSetup(RecorderSource.WEB)

    private fun checkSetup(source: RecorderSource) {
        val visible = mutableStateOf(true)
        ui.setContent {
            if (visible.value) RecorderOverlay(source, "Consent test") { visible.value = false }
        }
        ui.onNodeWithText("Mic only").assertExists()
        ui.onNodeWithText("Mic and camera").assertExists()
        ui.runOnIdle {
            assertNull(PlayerHolder.recorderAudioTap)
            assertNull(WebHolder.recordAudioTap)
        }
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle {
            assertFalse(visible.value)
            assertNull(PlayerHolder.recorderAudioTap)
            assertNull(WebHolder.recordAudioTap)
        }
    }
}
