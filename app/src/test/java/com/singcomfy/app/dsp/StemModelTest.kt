package com.singcomfy.app.dsp

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StemModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val model = StemModel(9, "ef78c333edf8a77f4db87e29b87acf6cbdc88b0ea98926f6799ecb3796119b9b")
    private val target get() = File(folder.root, "test.onnx")
    private val partial get() = File(folder.root, "test.onnx.part")

    @Test
    fun verifiesChunkedDownloadAndRechecksCachedBytes() {
        partial.writeText("left by an interrupted download")
        runBlocking {
            model.install("singcomfy".byteInputStream(), -1, target) {}
            model.verify(target)
        }
        assertFalse(partial.exists())
        target.writeText("singcomfX")
        assertThrows(IOException::class.java) { runBlocking { model.verify(target) } }
    }

    @Test
    fun rejectsWrongLengthTruncationExtraBytesAndWrongDigestWithoutReplacingFile() {
        target.writeText("original")
        for ((body, length) in listOf("singcomfy" to 8L, "sing" to 9L, "singcomfy!" to -1L, "singcomfX" to 9L)) {
            assertThrows(IOException::class.java) {
                runBlocking { model.install(body.byteInputStream(), length, target) {} }
            }
            assertFalse(partial.exists())
            assertEquals("original", target.readText())
        }
    }

    @Test
    fun cancellationBeforeRenameLeavesNoPartialModel() = runBlocking {
        val job = launch {
            model.install("singcomfy".byteInputStream(), 9, target) { cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(target.exists())
        assertFalse(partial.exists())
    }
}
