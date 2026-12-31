package com.singcomfy.app.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.singcomfy.app.dsp.AiStemSeparator
import com.singcomfy.app.dsp.FxOwner
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.dsp.SongMemoryStore
import com.singcomfy.app.net.Http
import com.singcomfy.app.net.SecureLinks
import com.singcomfy.app.ui.formatSemis
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class LocalItem(val uri: Uri, val title: String, val artist: String? = null, val isVideo: Boolean = false)

@UnstableApi
object PlayerHolder {
    sealed interface PendingLaunch {
        data class ViewUri(val intent: Intent) : PendingLaunch
    }

    val processToken: String = UUID.randomUUID().toString()
    val busy = MutableStateFlow<String?>(null)
    val openPlayerEvent = MutableStateFlow(0L)
    val errorEvent = MutableStateFlow<Pair<Long, String>?>(null)
    val currentMediaId = MutableStateFlow<String?>(null)
    val currentMediaUri = MutableStateFlow<Uri?>(null)
    val restoredHint = MutableStateFlow<String?>(null)
    val playerUiVisible = MutableStateFlow(false)
    @Volatile var activePendingLaunch: PendingLaunch? = null
        private set

    private var player: ExoPlayer? = null
    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val isPlayingFlow = MutableStateFlow(false)
    private var loadJob: Job? = null
    private var hintJob: Job? = null
    private var launchSeq = 0L
    private var errorSeq = 0L
    private var activeLocalKey: String? = null
    private var lastSavedSeq = 0L

    @Volatile
    var recorderAudioTap: ((Int, Int, ShortArray, Int, Int, Long) -> Unit)? = null

    /** Anchor position in microseconds for sample-accurate AI stem blending after seeks/transitions. */
    @Volatile
    var stemBasePosUs: Long = 0L

    /** A-B loop points in ms (null = not set). */
    val loopA = MutableStateFlow<Long?>(null)
    val loopB = MutableStateFlow<Long?>(null)

    fun get(context: Context): ExoPlayer {
        player?.let { return it }
        appContext = context.applicationContext
        FxState.init(appContext)
        val renderers = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val fxProcessor = FxAudioProcessor()
                val sonicProcessor = SonicAudioProcessor()
                val chain = object : AudioProcessorChain {
                    private val processors: Array<AudioProcessor> = arrayOf(fxProcessor, sonicProcessor)
                    override fun getAudioProcessors(): Array<AudioProcessor> = processors
                    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
                        sonicProcessor.setSpeed(playbackParameters.speed)
                        sonicProcessor.setPitch(playbackParameters.pitch)
                        return playbackParameters
                    }
                    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean = false
                    override fun getMediaDuration(playoutDuration: Long): Long =
                        sonicProcessor.getMediaDuration(playoutDuration)
                    override fun getSkippedOutputFrameCount(): Long = 0L
                }
                val outputProvider = AudioTrackAudioOutputProvider.Builder(context).build()
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessorChain(chain)
                    .setAudioOutputProvider(object : AudioOutputProvider by outputProvider {
                        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                            val output = outputProvider.getAudioOutput(config)
                            return if (config.encoding == C.ENCODING_PCM_16BIT) {
                                RecorderAudioOutput(output, config.sampleRate, Integer.bitCount(config.channelMask))
                            } else output
                        }
                    })
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(false)
                    .build()
            }
        }.setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(appContext, renderers)
            .setUsePlatformDiagnostics(false)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory()))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = p
        isPlayingFlow.value = p.isPlaying
        SongMemoryStore.init(appContext)
        AiStemSeparator.init(appContext)

        scope.launch {
            FxState.changes.collect { change ->
                val fx = change.params
                p.playbackParameters = PlaybackParameters(fx.tempo, fx.pitchRatio)
                if (!change.isRestore && change.seq != lastSavedSeq && change.owner == FxOwner.LOCAL) {
                    lastSavedSeq = change.seq
                    activeLocalKey?.let { key ->
                        SongMemoryStore.saveMemory(appContext, key, fx)
                    }
                }
            }
        }
        // On-demand A-B loop watcher: runs only while playing with a valid A < B range.
        scope.launch {
            combine(loopA, loopB, isPlayingFlow) { a, b, playing -> Triple(a, b, playing) }
                .collectLatest { (a, b, playing) ->
                    if (!playing || a == null || b == null || b <= a) return@collectLatest
                    while (true) {
                        if (p.isPlaying && p.currentPosition >= b) p.seekTo(a)
                        delay(50)
                    }
                }
        }
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayingFlow.value = isPlaying
                if (isPlaying) activateLocalOwner()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                loopA.value = null; loopB.value = null
                stemBasePosUs = p.currentPosition.coerceAtLeast(0L) * 1000L
                handleMediaItemChanged(mediaItem)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                stemBasePosUs = newPosition.positionMs.coerceAtLeast(0L) * 1000L
            }
        })
        return p
    }

    fun activateLocalOwner() {
        val prev = FxState.setActiveOwner(FxOwner.LOCAL)
        if (prev != FxOwner.LOCAL) {
            activeLocalKey?.let { applySavedMemory(it) }
        }
    }

    fun dismissRestoredHint() {
        hintJob?.cancel()
        hintJob = null
        restoredHint.value = null
    }

    fun refreshActiveStem() {
        if (!::appContext.isInitialized) return
        val id = currentMediaId.value
        StemBlendSource.prepare(appContext, id?.let { AiStemSeparator.getStem(appContext, it) })
    }

    private fun handleMediaItemChanged(mediaItem: MediaItem?, forceRestore: Boolean = false) {
        val id = mediaItem?.mediaId?.takeIf { it.isNotBlank() }
        val uri = mediaItem?.localConfiguration?.uri
        currentMediaId.value = id
        currentMediaUri.value = uri
        if (::appContext.isInitialized) {
            StemBlendSource.prepare(appContext, id?.let { AiStemSeparator.getStem(appContext, it) })
        }
        val newKey = id?.let { SongMemoryStore.localKey(it) }
        val changed = newKey != activeLocalKey
        if (!changed && !forceRestore) return
        activeLocalKey = newKey
        if (changed) dismissRestoredHint()
        if (newKey == null) return
        applySavedMemory(newKey)
    }

    private fun applySavedMemory(key: String) {
        if (FxState.activeOwner != FxOwner.LOCAL || !::appContext.isInitialized) return
        val mem = SongMemoryStore.getMemory(appContext, key) ?: return
        val cur = FxState.current
        if (abs(cur.pitchSemitones - mem.pitchSemitones) > 0.01f ||
            abs(cur.tempo - mem.tempo) > 0.01f ||
            abs(cur.vocalRemoval - mem.vocalRemoval) > 0.01f
        ) {
            FxState.restore {
                it.copy(
                    pitchSemitones = mem.pitchSemitones,
                    tempo = mem.tempo,
                    vocalRemoval = mem.vocalRemoval,
                )
            }
            val desc = buildList {
                if (abs(mem.pitchSemitones) >= 0.01f) add("key ${formatSemis(mem.pitchSemitones)}")
                if (mem.vocalRemoval >= 0.05f) add("vocal ${(mem.vocalRemoval * 100).roundToInt()}%")
                if (abs(mem.tempo - 1f) >= 0.02f) add("speed ${(mem.tempo * 100).roundToInt()}%")
            }.joinToString(" · ")
            if (desc.isNotEmpty()) {
                dismissRestoredHint()
                restoredHint.value = "Restored $desc"
                hintJob = scope.launch {
                    delay(4000)
                    restoredHint.value = null
                }
            }
        }
    }

    private fun httpFactory() = OkHttpDataSource.Factory(Http.client).setUserAgent(Http.USER_AGENT)

    private fun dataSourceFactory() = DefaultDataSource.Factory(appContext, httpFactory())

    private fun meta(title: String, artist: String?, art: String? = null) = MediaMetadata.Builder()
        .setTitle(title).setArtist(artist).apply { art?.let { setArtworkUri(Uri.parse(it)) } }.build()

    private fun cancelPendingLoadLocked() {
        loadJob?.cancel()
        loadJob = null
        launchSeq++
        activePendingLaunch = null
        busy.value = null
    }

    fun cancelPendingLoad() {
        cancelPendingLoadLocked()
    }

    fun playLocal(context: Context, items: List<LocalItem>, start: Int) {
        // Songbook can hold a single bookmarked stream as well as a picked local file.
        val saved = items.singleOrNull()
        if (saved != null && saved.uri.scheme?.lowercase() in setOf("http", "https")) {
            playUrl(context, saved.uri.toString(), saved.title)
            return
        }
        cancelPendingLoadLocked()
        playLocalInternal(context, items, start)
    }

    private fun playLocalInternal(context: Context, items: List<LocalItem>, start: Int) {
        val p = get(context)
        val mediaItems = items.map {
            MediaItem.Builder().setUri(it.uri).setMediaId(it.uri.toString()).setMediaMetadata(meta(it.title, it.artist)).build()
        }
        val switchedOwner = FxState.setActiveOwner(FxOwner.LOCAL) != FxOwner.LOCAL
        p.setMediaItems(mediaItems, start, 0)
        handleMediaItemChanged(mediaItems.getOrNull(start), forceRestore = switchedOwner)
        p.prepare()
        p.play()
    }

    fun playUrl(context: Context, url: String, title: String? = null) {
        val link = SecureLinks.parse(url)
        if (link == null) {
            errorEvent.value = ++errorSeq to "Only secure HTTPS links are supported"
            return
        }
        cancelPendingLoadLocked()
        val p = get(context)
        val item = MediaItem.Builder().setUri(link.toString()).setMediaId(link.toString())
            .setMediaMetadata(meta(title ?: Uri.parse(url).lastPathSegment ?: url, null)).build()
        val switchedOwner = FxState.setActiveOwner(FxOwner.LOCAL) != FxOwner.LOCAL
        // A remote playlist must never resolve segments through the local file/content data sources.
        p.setMediaSource(DefaultMediaSourceFactory(httpFactory()).createMediaSource(item))
        handleMediaItemChanged(item, forceRestore = switchedOwner)
        p.prepare()
        p.play()
    }

    private fun isSupportedMediaMime(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        val normalized = mime.substringBefore(';').trim().lowercase()
        if (normalized == "audio/*" || normalized == "video/*") return false
        return normalized.startsWith("audio/") || normalized.startsWith("video/")
    }

    private fun isInAppPrivateDir(ctx: Context, file: File): Boolean {
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return true
        val privateDirs = listOfNotNull(
            ctx.applicationInfo?.dataDir?.let(::File),
            ctx.filesDir,
            ctx.cacheDir,
            ctx.noBackupFilesDir,
            ctx.codeCacheDir,
            ctx.createDeviceProtectedStorageContext().dataDir,
        ) + ctx.externalCacheDirs.filterNotNull() + ctx.getExternalFilesDirs(null).filterNotNull()
        return privateDirs.any { dir ->
            val dirPath = runCatching { dir.canonicalPath }.getOrNull() ?: return@any false
            canonical == dirPath || canonical.startsWith(dirPath + File.separator)
        }
    }

    private fun isValidMediaStoreItem(ctx: Context, uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY) return false
        val segs = uri.pathSegments
        if (segs.size != 4) return false
        if (segs[1] != "audio" && segs[1] != "video") return false
        if (segs[2] != "media") return false
        if (segs[3].toLongOrNull() == null) return false
        val vol = segs[0]
        if (vol == MediaStore.VOLUME_INTERNAL || vol == MediaStore.VOLUME_EXTERNAL || vol == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
            return true
        }
        val externalVols = runCatching { MediaStore.getExternalVolumeNames(ctx) }.getOrDefault(emptySet())
        return vol in externalVols
    }

    fun loadViewIntent(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        val uri = intent.data ?: return
        val scheme = uri.scheme?.lowercase()
        if (!uri.isHierarchical || (scheme != "content" && scheme != "file")) {
            errorEvent.value = ++errorSeq to "Unsupported media link"
            return
        }
        if (scheme == "file") {
            val rawPath = uri.path
            if (rawPath.isNullOrBlank() || !uri.authority.isNullOrEmpty() || !File(rawPath).isAbsolute) {
                errorEvent.value = ++errorSeq to "Invalid media file path"
                return
            }
            val file = File(rawPath)
            if (isInAppPrivateDir(appCtx, file)) {
                errorEvent.value = ++errorSeq to "Access denied for this file"
                return
            }
            val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: intent.type
            if (!isSupportedMediaMime(mime)) {
                errorEvent.value = ++errorSeq to "Unsupported media format"
                return
            }
            cancelPendingLoadLocked()
            val seq = ++launchSeq
            activePendingLaunch = PendingLaunch.ViewUri(Intent(Intent.ACTION_VIEW).setDataAndType(uri, intent.type))
            loadJob = scope.launch {
                val ok = withContext(Dispatchers.IO) { file.isFile && file.canRead() }
                if (seq != launchSeq) return@launch
                activePendingLaunch = null
                if (!ok) {
                    errorEvent.value = ++errorSeq to "Couldn't open media file"
                    return@launch
                }
                val name = file.name.ifBlank { "Media" }
                playLocalInternal(appCtx, listOf(LocalItem(uri, name, isVideo = mime!!.startsWith("video/", true))), 0)
                openPlayerEvent.value = openPlayerEvent.value + 1
            }
            return
        }

        // content:// URI
        val authority = uri.authority
        if (authority.isNullOrBlank() || authority != uri.encodedAuthority ||
            authority.substringAfterLast('@').startsWith(appCtx.packageName, ignoreCase = true)
        ) {
            errorEvent.value = ++errorSeq to "Permission denied for this media file"
            return
        }
        val hasUriGrant = appCtx.checkUriPermission(
            uri,
            Process.myPid(),
            Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        ) == PackageManager.PERMISSION_GRANTED
        val isMediaStoreItem = isValidMediaStoreItem(appCtx, uri)
        if (!hasUriGrant && !isMediaStoreItem) {
            errorEvent.value = ++errorSeq to "Permission denied for this media file"
            return
        }

        cancelPendingLoadLocked()
        val seq = ++launchSeq
        activePendingLaunch = PendingLaunch.ViewUri(Intent(Intent.ACTION_VIEW).setDataAndType(uri, intent.type))
        val intentType = intent.type
        loadJob = scope.launch {
            val resolved = withContext(Dispatchers.IO) {
                val mime = runCatching { appCtx.contentResolver.getType(uri) }.getOrNull() ?: intentType
                if (!isSupportedMediaMime(mime)) return@withContext null to "Unsupported media format"
                val readable = runCatching {
                    appCtx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                }.getOrDefault(false)
                if (!readable) return@withContext null to "Couldn't open media file"
                val name = runCatching {
                    appCtx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull() ?: (uri.lastPathSegment?.substringAfterLast('/') ?: "Media")
                LocalItem(uri, name, isVideo = mime!!.startsWith("video/", true)) to null
            }
            if (seq != launchSeq) return@launch
            activePendingLaunch = null
            val item = resolved.first
            if (item == null) {
                errorEvent.value = ++errorSeq to (resolved.second ?: "Couldn't open media file")
                return@launch
            }
            playLocalInternal(appCtx, listOf(item), 0)
            openPlayerEvent.value = openPlayerEvent.value + 1
        }
    }

    fun release() {
        cancelPendingLoadLocked()
        StemBlendSource.clear()
        player?.release()
        player = null
        isPlayingFlow.value = false
    }
}

/** Holds post-DSP PCM until the output playback head reaches it. */
@UnstableApi
private class RecorderAudioOutput(
    private val output: AudioOutput,
    private val sampleRate: Int,
    private val channels: Int,
) : AudioOutput by output {
    private data class Chunk(val firstFrame: Long, val samples: ShortArray, var playedFrames: Int = 0)

    private val pending = ArrayDeque<Chunk>()
    private val bytesPerFrame = channels * Short.SIZE_BYTES
    private var writtenFrames = 0L
    private var playing = false
    private var resumeNs = 0L
    private var anchorNs: Long? = null

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        val start = buffer.position()
        val complete = output.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        val frames = (buffer.position() - start) / bytesPerFrame
        if (frames > 0) {
            if (PlayerHolder.recorderAudioTap != null) {
                val samples = ShortArray(frames * channels)
                val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                pcm.position(start)
                pcm.asShortBuffer().get(samples)
                pending.addLast(Chunk(writtenFrames, samples))
            }
            writtenFrames += frames
        }
        if (PlayerHolder.recorderAudioTap == null) pending.clear()
        return complete
    }

    override fun getPositionUs(): Long {
        val positionUs = output.positionUs
        val tap = PlayerHolder.recorderAudioTap
        if (tap == null) pending.clear()
        if (!playing || tap == null || pending.isEmpty() || positionUs < 0) return positionUs

        val played = (positionUs * sampleRate / 1_000_000L).coerceAtMost(writtenFrames)
        val first = pending.first()
        val nextFrame = first.firstFrame + first.playedFrames
        if (played <= nextFrame) return positionUs

        val anchor = anchorNs ?: (System.nanoTime() - frameTimeNs(played))
            .coerceAtLeast(resumeNs - frameTimeNs(nextFrame))
            .also { anchorNs = it }
        while (pending.isNotEmpty()) {
            val chunk = pending.first()
            val end = (played - chunk.firstFrame).coerceAtMost((chunk.samples.size / channels).toLong()).toInt()
            val count = end - chunk.playedFrames
            if (count <= 0) break
            tap(sampleRate, channels, chunk.samples, chunk.playedFrames * channels, count,
                anchor + frameTimeNs(chunk.firstFrame + chunk.playedFrames))
            chunk.playedFrames = end
            if (end * channels < chunk.samples.size) break
            pending.removeFirst()
        }
        return positionUs
    }

    private fun frameTimeNs(frame: Long): Long = frame * 1_000_000_000L / sampleRate

    override fun play() {
        output.play()
        if (!playing) resumeNs = System.nanoTime()
        playing = true
    }

    override fun pause() {
        getPositionUs()
        output.pause()
        playing = false
        anchorNs = null
    }

    override fun flush() {
        getPositionUs()
        output.flush()
        pending.clear()
        writtenFrames = 0L
        anchorNs = null
        resumeNs = System.nanoTime()
    }

    override fun release() {
        pending.clear()
        output.release()
    }
}
