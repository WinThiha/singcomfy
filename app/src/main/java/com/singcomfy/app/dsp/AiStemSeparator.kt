package com.singcomfy.app.dsp

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.singcomfy.app.net.Http
import com.singcomfy.app.recorder.AacDelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class SavedStemMeta(
    val mediaId: String,
    val filePath: String,
    val sampleRate: Int,
    val primingSamples: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAt: Long,
)

sealed interface StemJobState {
    data object Idle : StemJobState
    data class DownloadingModel(val mediaId: String, val bytes: Long, val totalBytes: Long) : StemJobState
    data class Separating(val mediaId: String, val progress: Float, val message: String) : StemJobState
    data class Error(val mediaId: String, val message: String) : StemJobState
}

/**
 * On-device offline AI vocal separation using an on-demand downloadable MDX-Net ONNX model
 * (UVR-MDX-NET-Inst_HQ_3.onnx). Saves separated instrumentals persistently as compressed
 * AAC-LC .m4a files in filesDir/stems/ with measured AAC priming delay.
 */
object AiStemSeparator {
    private const val SAMPLE_RATE = 44100
    private const val N_FFT = 6144
    private const val M_FFT = 2048 // 3 * 2048 = 6144
    private const val HOP = 1024
    private const val DIM_F = 3072
    private const val DIM_T = 256
    private const val COMPENSATE = 1.035
    private val SQRT3_2 = sqrt(3.0) / 2.0

    val savedStems = MutableStateFlow<Map<String, SavedStemMeta>>(emptyMap())
    val jobState = MutableStateFlow<StemJobState>(StemJobState.Idle)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    @Volatile private var downloadCall: Call? = null
    private var initialized = false

    private fun stemsDir(ctx: Context): File = File(ctx.filesDir, "stems").apply { mkdirs() }
    private fun modelsDir(ctx: Context): File = File(ctx.filesDir, "models").apply { mkdirs() }
    private fun modelFile(ctx: Context): File = File(modelsDir(ctx), StemModel.FILENAME)
    private fun manifestFile(ctx: Context): File = File(stemsDir(ctx), "manifest.json")

    fun hasModelFile(ctx: Context): Boolean = modelFile(ctx).isFile

    @Synchronized
    fun removeModel(ctx: Context): Boolean {
        if (activeJob?.isCompleted == false) return false
        val file = modelFile(ctx)
        val part = File(file.parentFile, "${file.name}.part")
        return (!part.exists() || part.delete()) && (!file.exists() || file.delete())
    }

    @Synchronized
    fun init(ctx: Context) {
        if (initialized) return
        initialized = true
        val appCtx = ctx.applicationContext
        // Previous versions left the last decoded stem and interrupted downloads in app storage.
        File(appCtx.cacheDir, "active_stem_blend.pcm").delete()
        File(modelsDir(appCtx), "${StemModel.FILENAME}.part").delete()
        val f = manifestFile(appCtx)
        if (!f.isFile) return
        val loaded = mutableMapOf<String, SavedStemMeta>()
        runCatching {
            val root = JSONObject(f.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val obj = root.optJSONObject(id) ?: continue
                val path = obj.optString("filePath")
                if (path.isBlank() || !File(path).isFile) continue
                loaded[id] = SavedStemMeta(
                    mediaId = id,
                    filePath = path,
                    sampleRate = obj.optInt("sampleRate", SAMPLE_RATE),
                    primingSamples = obj.optInt("primingSamples", 1024),
                    durationMs = obj.optLong("durationMs", 0L),
                    sizeBytes = obj.optLong("sizeBytes", File(path).length()),
                    createdAt = obj.optLong("createdAt", 0L),
                )
            }
        }
        savedStems.value = loaded
    }

    @Synchronized
    private fun persistManifest(ctx: Context, map: Map<String, SavedStemMeta>) {
        val root = JSONObject()
        for ((id, meta) in map) {
            root.put(
                id,
                JSONObject().apply {
                    put("filePath", meta.filePath)
                    put("sampleRate", meta.sampleRate)
                    put("primingSamples", meta.primingSamples)
                    put("durationMs", meta.durationMs)
                    put("sizeBytes", meta.sizeBytes)
                    put("createdAt", meta.createdAt)
                },
            )
        }
        val target = manifestFile(ctx)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(target)
    }

    fun getStem(ctx: Context, mediaId: String): SavedStemMeta? {
        init(ctx)
        return savedStems.value[mediaId]?.takeIf { File(it.filePath).isFile }
    }

    fun deleteStem(ctx: Context, mediaId: String): Boolean {
        init(ctx)
        val appCtx = ctx.applicationContext
        val existing = savedStems.value[mediaId] ?: return false
        val file = File(existing.filePath)
        if (file.exists() && !file.delete()) return false
        val next = savedStems.value.toMutableMap().apply { remove(mediaId) }
        savedStems.value = next
        persistManifest(appCtx, next)
        return true
    }

    fun exportStemToUri(ctx: Context, mediaId: String, destUri: Uri): Boolean {
        val meta = getStem(ctx, mediaId) ?: return false
        val src = File(meta.filePath)
        if (!src.isFile) return false
        return runCatching {
            ctx.contentResolver.openOutputStream(destUri)?.use { out ->
                src.inputStream().use { input -> input.copyTo(out) }
            } ?: return false
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun cancel() {
        // Let the worker close its files before a second job can reuse them.
        activeJob?.cancel()
        downloadCall?.cancel()
    }

    @Synchronized
    fun startSeparation(
        ctx: Context,
        mediaId: String,
        sourceUri: Uri,
        allowDownload: Boolean,
        onCompleted: (SavedStemMeta) -> Unit = {},
    ) {
        init(ctx)
        if (activeJob?.isCompleted == false) return
        val appCtx = ctx.applicationContext
        activeJob = scope.launch {
            try {
                jobState.value = StemJobState.Separating(mediaId, 0f, "Checking AI model...")
                val model = ensureModelDownloaded(appCtx, mediaId, allowDownload)
                coroutineContext.ensureActive()

                jobState.value = StemJobState.Separating(mediaId, 0.05f, "Decoding audio...")
                val stereo = decodeTo44kStereo(appCtx, sourceUri)
                coroutineContext.ensureActive()

                val separated = runMdxInference(model, stereo.first, stereo.second, mediaId)
                coroutineContext.ensureActive()

                jobState.value = StemJobState.Separating(mediaId, 0.90f, "Compressing instrumental...")
                val hash = sha256Hex(mediaId).take(20)
                val outFile = File(stemsDir(appCtx), "$hash.m4a")
                val tmpFile = File(stemsDir(appCtx), "$hash.m4a.tmp")
                val primingSamples = try {
                    val delay = encodeToAacM4a(separated.first, separated.second, SAMPLE_RATE, tmpFile)
                    coroutineContext.ensureActive()
                    if (!tmpFile.renameTo(outFile)) error("Could not save the instrumental")
                    delay
                } finally {
                    tmpFile.delete()
                }

                val meta = SavedStemMeta(
                    mediaId = mediaId,
                    filePath = outFile.absolutePath,
                    sampleRate = SAMPLE_RATE,
                    primingSamples = primingSamples,
                    durationMs = (separated.first.size.toLong() * 1000L) / SAMPLE_RATE,
                    sizeBytes = outFile.length(),
                    createdAt = System.currentTimeMillis(),
                )
                val next = savedStems.value.toMutableMap().apply { put(mediaId, meta) }
                savedStems.value = next
                persistManifest(appCtx, next)
                jobState.value = StemJobState.Idle
                onCompleted(meta)
            } catch (_: CancellationException) {
                jobState.value = StemJobState.Idle
            } catch (e: Throwable) {
                jobState.value = if (coroutineContext[Job]?.isCancelled == true) StemJobState.Idle
                else StemJobState.Error(mediaId, e.message ?: "AI vocal separation failed")
            }
        }
    }

    private suspend fun ensureModelDownloaded(ctx: Context, mediaId: String, allowDownload: Boolean): File {
        val target = modelFile(ctx)
        val model = StemModel.UVR
        if (target.isFile) {
            try {
                model.verify(target)
            } catch (_: IOException) {
                error("Cannot verify the saved AI model. Remove the model and download it again.")
            }
            return target
        }
        check(allowDownload) { "Model missing. Choose Download to get it again." }
        check(target.parentFile!!.usableSpace >= model.bytes) { "Free up at least 67 MB for the AI model." }

        jobState.value = StemJobState.DownloadingModel(mediaId, 0L, model.bytes)
        val request = Request.Builder().url(StemModel.URL).header("User-Agent", Http.APP_USER_AGENT).build()
        val call = Http.client.newCall(request)
        downloadCall = call
        try {
            coroutineContext.ensureActive()
            call.execute().use { response ->
                check(response.code == 200 && response.request.url.isHttps) {
                    "Model download failed (HTTP ${response.code})"
                }
                val body = response.body ?: error("Empty model response")
                var lastEmit = 0L
                model.install(body.byteStream(), body.contentLength(), target) { downloaded ->
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 120L) {
                        lastEmit = now
                        jobState.value = StemJobState.DownloadingModel(mediaId, downloaded, model.bytes)
                    }
                }
            }
            return target
        } catch (_: IOException) {
            coroutineContext.ensureActive()
            error("Could not download and verify the AI model. Check your connection and storage, then retry.")
        } finally {
            downloadCall = null
        }
    }

    private suspend fun decodeTo44kStereo(ctx: Context, uri: Uri): Pair<FloatArray, FloatArray> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(ctx, uri, null)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            if (audioTrack < 0 || format == null) error("No audio track found in file")
            extractor.selectTrack(audioTrack)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var srcSr = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcCh = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            val codec = MediaCodec.createDecoderByType(mime)
            val chunksL = mutableListOf<FloatArray>()
            val chunksR = mutableListOf<FloatArray>()
            var totalFrames = 0
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcSr = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcCh = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                        }
                        outIdx >= 0 -> {
                            if (info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)!!.duplicate()
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val shortCount = info.size / 2
                                val frames = shortCount / srcCh.coerceAtLeast(1)
                                if (frames > 0) {
                                    val l = FloatArray(frames)
                                    val r = FloatArray(frames)
                                    val sb = outBuf.asShortBuffer()
                                    for (f in 0 until frames) {
                                        val s0 = sb.get() / 32768f
                                        val s1 = if (srcCh >= 2) sb.get() / 32768f else s0
                                        for (extra in 2 until srcCh) sb.get()
                                        l[f] = s0
                                        r[f] = s1
                                    }
                                    chunksL.add(l)
                                    chunksR.add(r)
                                    totalFrames += frames
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }

            if (totalFrames == 0) error("Decoded audio is empty")
            val rawL = FloatArray(totalFrames)
            val rawR = FloatArray(totalFrames)
            var pos = 0
            for (i in chunksL.indices) {
                chunksL[i].copyInto(rawL, pos)
                chunksR[i].copyInto(rawR, pos)
                pos += chunksL[i].size
            }
            if (srcSr == SAMPLE_RATE) return rawL to rawR

            val ratio = srcSr.toDouble() / SAMPLE_RATE.toDouble()
            val outLen = ((totalFrames.toDouble() / ratio).toInt()).coerceAtLeast(1)
            val resL = FloatArray(outLen)
            val resR = FloatArray(outLen)
            for (i in 0 until outLen) {
                val srcPos = i * ratio
                val i0 = srcPos.toInt().coerceIn(0, totalFrames - 1)
                val i1 = (i0 + 1).coerceAtMost(totalFrames - 1)
                val frac = (srcPos - i0).toFloat()
                resL[i] = rawL[i0] + frac * (rawL[i1] - rawL[i0])
                resR[i] = rawR[i0] + frac * (rawR[i1] - rawR[i0])
            }
            return resL to resR
        } finally {
            extractor.release()
        }
    }

    private suspend fun runMdxInference(
        modelFile: File,
        left: FloatArray,
        right: FloatArray,
        mediaId: String,
    ): Pair<FloatArray, FloatArray> {
        jobState.value = StemJobState.Separating(mediaId, 0.10f, "Loading AI model...")
        val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val session = env.createSession(modelFile.absolutePath, opts)
        try {
            val totalSamples = left.size
            val chunkSamples = (DIM_T - 1) * HOP
            val stepSamples = chunkSamples / 2
            val padHalf = N_FFT / 2

            val fft = Fft6144()
            val win = DoubleArray(N_FFT) { i -> 0.5 * (1.0 - cos(2.0 * PI * i / N_FFT)) }
            val outL = FloatArray(totalSamples)
            val outR = FloatArray(totalSamples)
            val weightSum = FloatArray(totalSamples)

            val re = DoubleArray(N_FFT)
            val im = DoubleArray(N_FFT)
            val inputData = FloatArray(4 * DIM_F * DIM_T)
            val chunkOutL = DoubleArray(chunkSamples + N_FFT)
            val chunkOutR = DoubleArray(chunkSamples + N_FFT)
            val olaNorm = DoubleArray(chunkSamples + N_FFT)

            val inputName = session.inputNames.first()
            val shape = longArrayOf(1L, 4L, DIM_F.toLong(), DIM_T.toLong())
            val numChunks = (((totalSamples - chunkSamples).coerceAtLeast(0) + stepSamples - 1) / stepSamples + 1).coerceAtLeast(1)

            for (c in 0 until numChunks) {
                coroutineContext.ensureActive()
                val start = min(c * stepSamples, (totalSamples - chunkSamples).coerceAtLeast(0))

                for (t in 0 until DIM_T) {
                    val center = start + t * HOP
                    for (i in 0 until N_FFT) {
                        val idx = center + i - padHalf
                        val w = win[i]
                        if (idx in 0 until totalSamples) {
                            re[i] = left[idx] * w
                            im[i] = right[idx] * w
                        } else {
                            re[i] = 0.0
                            im[i] = 0.0
                        }
                    }
                    fft.transform(re, im, inverse = false)

                    inputData[t] = re[0].toFloat()
                    inputData[DIM_F * DIM_T + t] = 0f
                    inputData[2 * DIM_F * DIM_T + t] = im[0].toFloat()
                    inputData[3 * DIM_F * DIM_T + t] = 0f

                    for (k in 1 until DIM_F) {
                        val nk = N_FFT - k
                        val aRe = re[k]; val aIm = im[k]
                        val bRe = re[nk]; val bIm = im[nk]
                        val lRe = 0.5 * (aRe + bRe)
                        val lIm = 0.5 * (aIm - bIm)
                        val rRe = 0.5 * (aIm + bIm)
                        val rIm = 0.5 * (bRe - aRe)
                        val base = k * DIM_T + t
                        inputData[base] = lRe.toFloat()
                        inputData[DIM_F * DIM_T + base] = lIm.toFloat()
                        inputData[2 * DIM_F * DIM_T + base] = rRe.toFloat()
                        inputData[3 * DIM_F * DIM_T + base] = rIm.toFloat()
                    }
                }

                val spec: FloatArray
                OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { inTensor ->
                    session.run(mapOf(inputName to inTensor)).use { result ->
                        val outTensor = result[0] as OnnxTensor
                        val fb = outTensor.floatBuffer
                        spec = FloatArray(fb.remaining())
                        fb.get(spec)
                    }
                }

                chunkOutL.fill(0.0)
                chunkOutR.fill(0.0)
                olaNorm.fill(0.0)

                for (t in 0 until DIM_T) {
                    re.fill(0.0)
                    im.fill(0.0)
                    re[0] = spec[t].toDouble()
                    im[0] = spec[2 * DIM_F * DIM_T + t].toDouble()
                    for (k in 1 until DIM_F) {
                        val base = k * DIM_T + t
                        val lRe = spec[base].toDouble()
                        val lIm = spec[DIM_F * DIM_T + base].toDouble()
                        val rRe = spec[2 * DIM_F * DIM_T + base].toDouble()
                        val rIm = spec[3 * DIM_F * DIM_T + base].toDouble()
                        val nk = N_FFT - k
                        re[k] = lRe - rIm
                        im[k] = lIm + rRe
                        re[nk] = lRe + rIm
                        im[nk] = rRe - lIm
                    }
                    fft.transform(re, im, inverse = true)

                    val frameStart = t * HOP
                    for (i in 0 until N_FFT) {
                        val w = win[i]
                        val pos = frameStart + i
                        if (pos < chunkOutL.size) {
                            chunkOutL[pos] += re[i] * w
                            chunkOutR[pos] += im[i] * w
                            olaNorm[pos] += w * w
                        }
                    }
                }

                val validLen = min(chunkSamples, totalSamples - start)
                val fadeLen = min(stepSamples / 2, validLen / 4)
                for (i in 0 until validLen) {
                    val olaPos = i + padHalf
                    val norm = if (olaNorm[olaPos] > 1e-8) 1.0 / olaNorm[olaPos] else 0.0
                    val edge = min(i, validLen - 1 - i)
                    val blendW = if (fadeLen > 0 && edge < fadeLen) {
                        0.5 * (1.0 - cos(PI * edge / fadeLen)) + 1e-3
                    } else 1.0
                    val gIdx = start + i
                    outL[gIdx] += (chunkOutL[olaPos] * norm * COMPENSATE * blendW).toFloat()
                    outR[gIdx] += (chunkOutR[olaPos] * norm * COMPENSATE * blendW).toFloat()
                    weightSum[gIdx] += blendW.toFloat()
                }

                val frac = (c + 1).toFloat() / numChunks.toFloat()
                jobState.value = StemJobState.Separating(
                    mediaId,
                    0.12f + frac * 0.76f,
                    "Separating vocals (${(frac * 100).toInt()}%)...",
                )
            }

            for (i in 0 until totalSamples) {
                val invW = if (weightSum[i] > 1e-6f) 1f / weightSum[i] else 0f
                outL[i] = (outL[i] * invW).coerceIn(-1f, 1f)
                outR[i] = (outR[i] * invW).coerceIn(-1f, 1f)
            }
            return outL to outR
        } finally {
            session.close()
            opts.close()
        }
    }

    private suspend fun encodeToAacM4a(
        left: FloatArray,
        right: FloatArray,
        sampleRate: Int,
        outFile: File,
    ): Int {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val codecName = encoder.name
        val primingPackets = runCatching { AacDelay.packets(codecName, format) }.getOrDefault(1)
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIndex = -1
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val info = MediaCodec.BufferInfo()
            val totalFrames = left.size
            var framePos = 0
            var inputDone = false
            var outputDone = false
            val pcmBlock = ByteArray(1024 * 4)

            while (!outputDone) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val inIdx = encoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        if (framePos >= totalFrames) {
                            encoder.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                framePos * 1_000_000L / sampleRate,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val count = min(1024, totalFrames - framePos)
                            val bb = ByteBuffer.wrap(pcmBlock).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until count) {
                                val sL = (left[framePos + i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                                val sR = (right[framePos + i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                                bb.putShort(sL)
                                bb.putShort(sR)
                            }
                            val inBuf = encoder.getInputBuffer(inIdx)!!
                            inBuf.clear()
                            inBuf.put(pcmBlock, 0, count * 4)
                            encoder.queueInputBuffer(inIdx, 0, count * 4, framePos * 1_000_000L / sampleRate, 0)
                            framePos += count
                        }
                    }
                }
                val outIdx = encoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxerStarted) {
                            val outBuf = encoder.getOutputBuffer(outIdx)!!
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { encoder.stop() }
            encoder.release()
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        return primingPackets * 1024
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private class Fft6144 {
        private val bitRev = IntArray(M_FFT)
        private val cos2048 = DoubleArray(M_FFT / 2)
        private val sin2048 = DoubleArray(M_FFT / 2)
        private val tw1Re = DoubleArray(M_FFT)
        private val tw1Im = DoubleArray(M_FFT)
        private val tw2Re = DoubleArray(M_FFT)
        private val tw2Im = DoubleArray(M_FFT)
        private val r0 = DoubleArray(M_FFT); private val i0 = DoubleArray(M_FFT)
        private val r1 = DoubleArray(M_FFT); private val i1 = DoubleArray(M_FFT)
        private val r2 = DoubleArray(M_FFT); private val i2 = DoubleArray(M_FFT)

        init {
            for (i in 0 until M_FFT) {
                var rev = 0; var v = i
                for (b in 0 until 11) { rev = (rev shl 1) or (v and 1); v = v ushr 1 }
                bitRev[i] = rev
            }
            for (i in 0 until M_FFT / 2) {
                val a = -2.0 * PI * i / M_FFT
                cos2048[i] = cos(a); sin2048[i] = sin(a)
            }
            for (k in 0 until M_FFT) {
                val a1 = -2.0 * PI * k / N_FFT
                tw1Re[k] = cos(a1); tw1Im[k] = sin(a1)
                val a2 = -4.0 * PI * k / N_FFT
                tw2Re[k] = cos(a2); tw2Im[k] = sin(a2)
            }
        }

        private fun fft2048(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
            for (i in 0 until M_FFT) {
                val j = bitRev[i]
                if (j > i) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
            var len = 2
            while (len <= M_FFT) {
                val half = len ushr 1
                val step = M_FFT / len
                var i = 0
                while (i < M_FFT) {
                    var t = 0
                    for (j in 0 until half) {
                        val wr = cos2048[t]
                        val wi = if (inverse) -sin2048[t] else sin2048[t]
                        t += step
                        val u = i + j; val v = u + half
                        val vr = re[v] * wr - im[v] * wi
                        val vi = re[v] * wi + im[v] * wr
                        re[v] = re[u] - vr; im[v] = im[u] - vi
                        re[u] += vr; im[u] += vi
                    }
                    i += len
                }
                len = len shl 1
            }
        }

        fun transform(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
            for (m in 0 until M_FFT) {
                val p = m * 3
                r0[m] = re[p]; i0[m] = im[p]
                r1[m] = re[p + 1]; i1[m] = im[p + 1]
                r2[m] = re[p + 2]; i2[m] = im[p + 2]
            }
            fft2048(r0, i0, inverse)
            fft2048(r1, i1, inverse)
            fft2048(r2, i2, inverse)

            val sSign = if (inverse) -SQRT3_2 else SQRT3_2
            for (k in 0 until M_FFT) {
                val ar = r0[k]; val ai = i0[k]
                val w1r = tw1Re[k]; val w1i = if (inverse) -tw1Im[k] else tw1Im[k]
                val w2r = tw2Re[k]; val w2i = if (inverse) -tw2Im[k] else tw2Im[k]

                val br = r1[k] * w1r - i1[k] * w1i
                val bi = r1[k] * w1i + i1[k] * w1r
                val cr = r2[k] * w2r - i2[k] * w2i
                val ci = r2[k] * w2i + i2[k] * w2r

                val sumR = br + cr; val sumI = bi + ci
                val difR = br - cr; val difI = bi - ci

                re[k] = ar + sumR; im[k] = ai + sumI
                val halfR = ar - 0.5 * sumR; val halfI = ai - 0.5 * sumI
                val rotR = sSign * difI; val rotI = -sSign * difR

                re[k + M_FFT] = halfR + rotR; im[k + M_FFT] = halfI + rotI
                re[k + 2 * M_FFT] = halfR - rotR; im[k + 2 * M_FFT] = halfI - rotI
            }
            if (inverse) {
                val invN = 1.0 / N_FFT
                for (i in 0 until N_FFT) {
                    re[i] *= invN; im[i] *= invN
                }
            }
        }
    }
}
