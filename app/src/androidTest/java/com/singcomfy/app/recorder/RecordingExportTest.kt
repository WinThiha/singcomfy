package com.singcomfy.app.recorder

import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RecordingExportTest {
    @Suppress("DEPRECATION") // setIncludePending also works on API 29.
    @Test fun cancelledCopyRemovesPendingMovieAndKeepsItsSource() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val title = "SingComfy-test-${UUID.randomUUID()}"
        val source = File.createTempFile("export", ".mp4", context.cacheDir)
        try {
            source.writeBytes(ByteArray(256 * 1024))
            var checks = 0
            assertThrows(CancellationException::class.java) {
                VideoRecorderEngine.saveMp4ToGallery(context, source, title) {
                    if (++checks == 2) throw CancellationException("Stop this save")
                }
            }
            assertEquals(256 * 1024L, source.length())
            val collection = MediaStore.setIncludePending(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            context.contentResolver.query(
                collection, arrayOf(MediaStore.Video.Media._ID),
                "${MediaStore.Video.Media.DISPLAY_NAME} = ?", arrayOf("$title.mp4"), null,
            )!!.use { assertEquals(0, it.count) }
        } finally {
            source.delete()
        }
    }
}
