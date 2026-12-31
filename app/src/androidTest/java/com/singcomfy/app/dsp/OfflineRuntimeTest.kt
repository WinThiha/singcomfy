package com.singcomfy.app.dsp

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.FloatBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class OfflineRuntimeTest {
    @Test fun loadsJniAndOptsOutOfDiagnostics() {
        val env = OrtEnvironment.getEnvironment()
        env.setTelemetry(false)
        assertEquals("1.28.0", env.version)
    }

    @Test fun verifiedLocalModelProcessesSilence() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "models/${StemModel.FILENAME}")
        assumeTrue("Requires an already downloaded model. This test never downloads it.", file.isFile)
        runBlocking { StemModel.UVR.verify(file) }
        val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
        val size = 4 * 3072 * 256
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            env.createSession(file.absolutePath, options).use { session ->
                OnnxTensor.createTensor(env, FloatBuffer.allocate(size), longArrayOf(1, 4, 3072, 256)).use { input ->
                    session.run(mapOf(session.inputNames.single() to input)).use { output ->
                        val data = (output[0] as OnnxTensor).floatBuffer
                        assertEquals(size, data.remaining())
                        while (data.hasRemaining()) assertTrue(data.get().isFinite())
                    }
                }
            }
        }
    }
}
