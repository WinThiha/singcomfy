package com.singcomfy.app.recorder

import java.io.File
import java.util.concurrent.TimeUnit

/** Saved covers live in MediaStore. Only a completed Share copy goes under FileProvider. */
internal class RecordingCache(cacheDir: File) {
    private val work = File(cacheDir, "recording-work")
    private val shared = File(cacheDir, "shared-recordings")

    fun workingDirectory() = work.apply { mkdirs() }

    fun newExport() = File.createTempFile("export_", ".mp4", workingDirectory())

    fun createShare(render: (File) -> Unit): File {
        val temp = newExport()
        try {
            render(temp)
            check(temp.length() > 0) { "Export was empty" }
            shared.mkdirs()
            val ready = File(shared, temp.name)
            check(temp.renameTo(ready)) { "Could not prepare share copy" }
            return ready
        } finally {
            temp.delete()
        }
    }

    // Called once at process start. The export queue and review are in-memory only.
    fun expireTemporaryFiles(now: Long = System.currentTimeMillis()) {
        val cutoff = now - TimeUnit.DAYS.toMillis(1)
        for (directory in listOf(work, shared)) {
            directory.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() in 1..cutoff &&
                    (file.extension == "mp4" || (directory == work && file.extension == "pcm"))
                ) {
                    file.delete()
                }
            }
        }
    }
}
