package com.singcomfy.app.recorder

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val cache get() = RecordingCache(folder.root)

    @Test fun onlyCompletedRendersReachShareDirectory() {
        val shared = File(folder.root, "shared-recordings")
        assertThrows(IOException::class.java) {
            cache.createShare {
                it.writeText("partial")
                throw IOException("interrupted")
            }
        }
        assertThrows(IllegalStateException::class.java) { cache.createShare {} }
        assertFalse(shared.exists())
        assertTrue(cache.workingDirectory().listFiles()!!.isEmpty())
        val ready = cache.createShare {
            assertEquals(cache.workingDirectory(), it.parentFile)
            it.writeText("complete")
        }
        assertEquals(shared, ready.parentFile)
        assertEquals("complete", ready.readText())
    }

    @Test fun expiryIsLimitedToOldAppTemporaryFiles() {
        val legacy = File(folder.newFolder("recordings"), "camera_1.mp4")
        val saved = File(folder.newFolder("Movies", "SingComfy"), "cover.mp4")
        val unrelated = File(cache.workingDirectory(), "keep.txt")
        val raw = File(cache.workingDirectory(), "vocal_1.pcm")
        val old = cache.createShare { it.writeText("export") }
        val fresh = cache.newExport()
        val now = System.currentTimeMillis()
        for (file in listOf(legacy, saved, unrelated, raw, old)) {
            file.writeText("old")
            assertTrue(file.setLastModified(now - TimeUnit.DAYS.toMillis(2)))
        }
        cache.expireTemporaryFiles(now)
        assertFalse(old.exists())
        assertFalse(raw.exists())
        for (file in listOf(legacy, saved, unrelated, fresh)) assertTrue(file.exists())
    }
}
