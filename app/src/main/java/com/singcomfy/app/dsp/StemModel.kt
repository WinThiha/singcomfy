package com.singcomfy.app.dsp

import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** The same check protects new downloads and files left by earlier versions of the app. */
internal class StemModel(val bytes: Long, private val sha256: String) {
    suspend fun verify(file: File) {
        if (!file.isFile || file.length() != bytes) throw IOException("Incorrect model size")
        file.inputStream().use { checkStream(it, null) {} }
    }

    suspend fun install(input: InputStream, length: Long, target: File, progress: (Long) -> Unit) {
        val part = File(target.parentFile, "${target.name}.part")
        try {
            if (length != -1L && length != bytes) throw IOException("Incorrect model size")
            part.outputStream().use { checkStream(input, it, progress) }
            coroutineContext.ensureActive()
            // Same-directory rename leaves the previous file intact on failure.
            if (!part.renameTo(target)) throw IOException("Could not save the model")
        } finally {
            part.delete()
        }
    }

    private suspend fun checkStream(input: InputStream, output: OutputStream?, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var count = 0L
        while (true) {
            coroutineContext.ensureActive()
            val n = input.read(buffer)
            if (n == -1) break
            count += n
            if (count > bytes) throw IOException("Incorrect model size")
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            progress(count)
        }
        if (count != bytes || digest.digest().joinToString("") { "%02x".format(it) } != sha256) {
            throw IOException("Model verification failed")
        }
    }

    companion object {
        const val FILENAME = "UVR-MDX-NET-Inst_HQ_3.onnx"
        const val URL = "https://huggingface.co/seanghay/uvr_models/resolve/" +
            "6f4fc0cfb0717c9033ffed12471a53008f145b20/$FILENAME"
        val UVR = StemModel(66_759_214L, "317554b07fe1ea5279a77f2b1520a41ea4b93432560c4ffd08792c30fddf9adc")
    }
}
