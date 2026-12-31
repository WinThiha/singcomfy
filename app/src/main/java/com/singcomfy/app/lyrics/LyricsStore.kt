package com.singcomfy.app.lyrics

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.singcomfy.app.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

data class LyricLine(
    val timeMs: Long, // < 0 means unsynced plain line
    val text: String,
)

data class TrackLyrics(
    val mediaId: String,
    val source: String, // "saved" | "sidecar" | "embedded" | "lrclib"
    val synced: Boolean,
    val lines: List<LyricLine>,
    val rawText: String,
    val offsetMs: Long,
)

object LyricsStore {
    private val TIME_TAG_RE = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET_TAG_RE = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    private val META_TAG_RE = Regex("""^\[[a-z]{2,8}:[^\]]*]$""", RegexOption.IGNORE_CASE)

    private fun lyricsDir(ctx: Context): File = File(ctx.filesDir, "lyrics").apply { mkdirs() }
    private fun lrclibPrefs(ctx: Context) = ctx.getSharedPreferences("lrclib", Context.MODE_PRIVATE)
    private val lrclibLock = Mutex()
    // Keep search metadata on the requested host, even in case of a redirect.
    private val lrclibClient by lazy { Http.client.newBuilder().followRedirects(false).build() }

    private fun offsetsFile(ctx: Context): File = File(lyricsDir(ctx), "offsets.json")

    private fun savedFile(ctx: Context, mediaId: String): File {
        val hash = sha256Hex(mediaId).take(20)
        return File(lyricsDir(ctx), "$hash.lrc")
    }

    fun parseLrc(raw: String): Triple<Boolean, List<LyricLine>, Long> {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        var embeddedOffsetMs = 0L
        val synced = mutableListOf<LyricLine>()
        val plain = mutableListOf<LyricLine>()

        for (rawLine in normalized.split('\n')) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val offMatch = OFFSET_TAG_RE.matchEntire(trimmed)
            if (offMatch != null) {
                embeddedOffsetMs = offMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }

            val matches = TIME_TAG_RE.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                val text = TIME_TAG_RE.replace(trimmed, "").trim()
                if (text.isNotEmpty()) {
                    for (m in matches) {
                        val min = m.groupValues[1].toLongOrNull() ?: 0L
                        val sec = m.groupValues[2].toLongOrNull() ?: 0L
                        val fracStr = m.groupValues[3]
                        val fracMs = when (fracStr.length) {
                            3 -> fracStr.toLongOrNull() ?: 0L
                            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                            else -> 0L
                        }
                        synced.add(LyricLine((min * 60L + sec) * 1000L + fracMs, text))
                    }
                }
                continue
            }

            if (META_TAG_RE.matches(trimmed)) continue
            plain.add(LyricLine(-1L, trimmed))
        }

        return if (synced.isNotEmpty()) {
            synced.sortBy { it.timeMs }
            Triple(true, synced, embeddedOffsetMs)
        } else {
            Triple(false, plain, 0L)
        }
    }

    fun findActiveIndex(lines: List<LyricLine>, positionMs: Long, offsetMs: Long): Int {
        if (lines.isEmpty() || lines[0].timeMs < 0L) return -1
        val t = positionMs + offsetMs
        var lo = 0
        var hi = lines.lastIndex
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= t + 50L) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }

    private fun readOffsets(ctx: Context): MutableMap<String, Long> {
        val f = offsetsFile(ctx)
        val map = mutableMapOf<String, Long>()
        if (!f.isFile) return map
        runCatching {
            val obj = JSONObject(f.readText())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optLong(k, 0L).coerceIn(-30_000L, 30_000L)
            }
        }
        return map
    }

    private fun writeOffsets(ctx: Context, map: Map<String, Long>) {
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        val target = offsetsFile(ctx)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(obj.toString())
        tmp.renameTo(target)
    }

    private fun buildLyrics(ctx: Context, mediaId: String, rawText: String, source: String): TrackLyrics {
        val (synced, lines, embeddedOffset) = parseLrc(rawText)
        val storedOffset = readOffsets(ctx)[mediaId]
        return TrackLyrics(
            mediaId = mediaId,
            source = source,
            synced = synced,
            lines = lines,
            rawText = rawText,
            offsetMs = storedOffset ?: embeddedOffset,
        )
    }

    suspend fun load(ctx: Context, mediaId: String, uri: Uri?): TrackLyrics? = withContext(Dispatchers.IO) {
        val appCtx = ctx.applicationContext

        // 1. User-saved lyrics
        val saved = savedFile(appCtx, mediaId)
        if (saved.isFile) {
            val text = runCatching { saved.readText(StandardCharsets.UTF_8) }.getOrNull()
            if (!text.isNullOrBlank()) {
                val source = if (lrclibPrefs(appCtx).getBoolean(saved.name, false)) "lrclib" else "saved"
                return@withContext buildLyrics(appCtx, mediaId, text, source)
            }
        }

        if (uri != null) {
            // 2. Sidecar .lrc
            val sidecarText = readSidecarLrc(appCtx, uri)
            if (!sidecarText.isNullOrBlank()) {
                return@withContext buildLyrics(appCtx, mediaId, sidecarText, "sidecar")
            }

            // 3. Embedded tags (ID3v2 SYLT / USLT, MP4 ©lyr, Vorbis/FLAC LYRICS)
            val embedded = readEmbeddedLyrics(appCtx, uri)
            if (embedded != null) {
                return@withContext buildLyrics(appCtx, mediaId, embedded, "embedded")
            }
        }
        null
    }

    suspend fun save(
        ctx: Context,
        mediaId: String,
        rawText: String,
        offsetMs: Long? = null,
        fromLrclib: Boolean = false,
    ): TrackLyrics =
        withContext(Dispatchers.IO) {
            val appCtx = ctx.applicationContext
            val target = savedFile(appCtx, mediaId)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            try {
                tmp.writeText(rawText, StandardCharsets.UTF_8)
                if (!tmp.renameTo(target)) throw IOException("Could not save lyrics")
            } finally {
                tmp.delete()
            }
            lrclibPrefs(appCtx).edit().apply {
                if (fromLrclib) putBoolean(target.name, true) else remove(target.name)
            }.apply()
            if (offsetMs != null) {
                val map = readOffsets(appCtx)
                map[mediaId] = offsetMs.coerceIn(-30_000L, 30_000L)
                writeOffsets(appCtx, map)
            }
            buildLyrics(appCtx, mediaId, rawText, if (fromLrclib) "lrclib" else "saved")
        }

    suspend fun setOffset(ctx: Context, mediaId: String, offsetMs: Long) = withContext(Dispatchers.IO) {
        val appCtx = ctx.applicationContext
        val map = readOffsets(appCtx)
        map[mediaId] = offsetMs.coerceIn(-30_000L, 30_000L)
        writeOffsets(appCtx, map)
    }

    suspend fun importFromUri(ctx: Context, mediaId: String, lrcUri: Uri): TrackLyrics? = withContext(Dispatchers.IO) {
        val text = runCatching {
            ctx.contentResolver.openInputStream(lrcUri)?.use { it.bufferedReader(StandardCharsets.UTF_8).readText() }
        }.getOrNull()
        if (text.isNullOrBlank()) return@withContext null
        save(ctx, mediaId, text)
    }

    suspend fun clear(ctx: Context, mediaId: String) = withContext(Dispatchers.IO) {
        val appCtx = ctx.applicationContext
        val saved = savedFile(appCtx, mediaId)
        if (saved.exists() && !saved.delete()) throw IOException("Could not clear lyrics")
        lrclibPrefs(appCtx).edit().remove(saved.name).apply()
        val map = readOffsets(appCtx)
        if (map.remove(mediaId) != null) writeOffsets(appCtx, map)
    }

    class LrcLibBusy : IOException()

    internal fun retryAt(header: String?, now: Long): Long {
        val seconds = header?.trim()?.toLongOrNull()
        if (seconds != null && seconds in 0..(Long.MAX_VALUE - now) / 1000L) return now + seconds * 1000L
        val date = header?.let {
            runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
                .getOrNull()
        }
        return date ?: (now + 60_000L)
    }

    suspend fun fetchLrclib(
        ctx: Context,
        mediaId: String,
        title: String,
        artist: String,
        durationMs: Long,
    ): TrackLyrics? = lrclibLock.withLock {
        withContext(Dispatchers.IO) {
            val text = searchLrclib(ctx, title.trim(), artist.trim(), durationMs) ?: return@withContext null
            save(ctx, mediaId, text, fromLrclib = true)
        }
    }

    private suspend fun searchLrclib(
        ctx: Context,
        cleanTitle: String,
        cleanArtist: String,
        durationMs: Long,
    ): String? {
        if (cleanTitle.isEmpty()) return null
        val prefs = lrclibPrefs(ctx)
        if (System.currentTimeMillis() < prefs.getLong("retryAfter", 0L)) throw LrcLibBusy()

        suspend fun fetchString(url: String): String? {
            coroutineContext.ensureActive()
            val req = Request.Builder().url(url).header("User-Agent", Http.APP_USER_AGENT).build()
            return lrclibClient.newCall(req).execute().use { resp ->
                val retry = resp.header("Retry-After")
                if (resp.code == 429 || resp.code == 503 || (!resp.isSuccessful && retry != null)) {
                    prefs.edit().putLong("retryAfter", retryAt(retry, System.currentTimeMillis())).apply()
                    throw LrcLibBusy()
                }
                if (resp.code == 404) return@use null
                if (!resp.isSuccessful) throw IOException("LRCLIB request failed")
                val body = resp.body ?: return@use null
                if (body.source().request(2 * 1024 * 1024L + 1)) throw IOException("LRCLIB response is too large")
                body.string()
            }
        }

        var rawLrc: String? = null
        if (cleanArtist.isNotEmpty()) {
            val urlBuilder = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", cleanTitle)
                .addQueryParameter("artist_name", cleanArtist)
            if (durationMs / 1000L in 1L..3600L) {
                urlBuilder.addQueryParameter("duration", (durationMs / 1000L).toString())
            }
            val body = fetchString(urlBuilder.build().toString())
            if (!body.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(body)
                    rawLrc = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                        ?: obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
                }
            }
        }

        if (rawLrc.isNullOrBlank()) {
            val q = if (cleanArtist.isNotEmpty()) "$cleanArtist $cleanTitle" else cleanTitle
            val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", q)
                .build()
                .toString()
            val body = fetchString(url)
            if (!body.isNullOrBlank()) {
                runCatching {
                    val arr = JSONArray(body)
                    var plainFallback: String? = null
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                        if (synced != null) {
                            rawLrc = synced
                            break
                        }
                        if (plainFallback == null) {
                            plainFallback = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }
                        }
                    }
                    if (rawLrc == null) rawLrc = plainFallback
                }
            }
        }

        return rawLrc?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun readSidecarLrc(ctx: Context, uri: Uri): String? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return null
            val mediaFile = File(path)
            val lrc = File(mediaFile.parentFile, "${mediaFile.nameWithoutExtension}.lrc")
            if (lrc.isFile && lrc.canRead()) {
                return runCatching { lrc.readText(StandardCharsets.UTF_8) }.getOrNull()
            }
            return null
        }
        if (uri.scheme.equals("content", ignoreCase = true) && uri.authority == MediaStore.AUTHORITY) {
            return runCatching {
                var displayName: String? = null
                var relPath: String? = null
                ctx.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                    null,
                    null,
                    null,
                )?.use { c ->
                    if (c.moveToFirst()) {
                        displayName = c.getString(0)
                        relPath = c.getString(1)
                    }
                }
                val baseName = displayName?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return@runCatching null
                val targetName = "$baseName.lrc"
                val filesUri = MediaStore.Files.getContentUri("external")
                val sel = if (!relPath.isNullOrBlank()) {
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
                } else {
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=?"
                }
                val args = if (!relPath.isNullOrBlank()) arrayOf(targetName, relPath!!) else arrayOf(targetName)
                ctx.contentResolver.query(filesUri, arrayOf(MediaStore.MediaColumns._ID), sel, args, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        val lrcUri = Uri.withAppendedPath(filesUri, id.toString())
                        ctx.contentResolver.openInputStream(lrcUri)?.use { it.bufferedReader(StandardCharsets.UTF_8).readText() }
                    } else null
                }
            }.getOrNull()
        }
        return null
    }

    /** Lightweight embedded tag reader for ID3v2 (SYLT / USLT) and MP4 (©lyr). */
    private fun readEmbeddedLyrics(ctx: Context, uri: Uri): String? {
        return runCatching {
            val header = ByteArray(1024 * 512) // Read first 512 KB for header tags
            val readLen = ctx.contentResolver.openInputStream(uri)?.use { input ->
                var total = 0
                while (total < header.size) {
                    val n = input.read(header, total, header.size - total)
                    if (n <= 0) break
                    total += n
                }
                total
            } ?: return@runCatching null
            if (readLen < 16) return@runCatching null

            // 1. Check ID3v2 header ("ID3")
            if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
                parseId3v2Lyrics(header, readLen)?.let { return@runCatching it }
            }
            // 2. Check MP4 / M4A ("ftyp" at offset 4) for ©lyr atom
            if (header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
            ) {
                parseMp4Lyrics(header, readLen)?.let { return@runCatching it }
            }
            // 3. Check FLAC ("fLaC") Vorbis comment LYRICS=
            if (header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
                header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
            ) {
                parseFlacLyrics(header, readLen)?.let { return@runCatching it }
            }
            null
        }.getOrNull()
    }

    private fun parseId3v2Lyrics(data: ByteArray, len: Int): String? {
        val major = data[3].toInt() and 0xFF
        if (major != 3 && major != 4) return null
        val tagSize = syncsafeInt(data, 6)
        val end = (10 + tagSize).coerceAtMost(len)
        var pos = 10
        var usltFallback: String? = null

        while (pos + 10 <= end) {
            val frameId = String(data, pos, 4, StandardCharsets.ISO_8859_1)
            if (frameId[0] == '\u0000') break
            val frameSize = if (major == 4) syncsafeInt(data, pos + 4) else bigEndianInt(data, pos + 4)
            if (frameSize <= 0 || pos + 10 + frameSize > end) break
            val payloadStart = pos + 10

            if (frameId == "SYLT") {
                parseSylt(data, payloadStart, frameSize)?.let { return it }
            } else if (frameId == "USLT" && usltFallback == null) {
                usltFallback = parseUslt(data, payloadStart, frameSize)
            }
            pos += 10 + frameSize
        }
        return usltFallback
    }

    private fun parseUslt(data: ByteArray, start: Int, size: Int): String? {
        if (size < 5) return null
        val enc = data[start].toInt() and 0xFF
        val charset = id3Charset(enc)
        val nullWidth = if (enc == 1 || enc == 2) 2 else 1
        var p = start + 4 // skip encoding + 3-byte lang
        val end = start + size
        // Skip content descriptor terminated by null
        while (p + nullWidth <= end) {
            val isNull = if (nullWidth == 2) data[p].toInt() == 0 && data[p + 1].toInt() == 0 else data[p].toInt() == 0
            p += nullWidth
            if (isNull) break
        }
        if (p >= end) return null
        return decodeId3Text(data, p, end - p, charset).trim().takeIf { it.isNotEmpty() }
    }

    private fun parseSylt(data: ByteArray, start: Int, size: Int): String? {
        if (size < 7) return null
        val enc = data[start].toInt() and 0xFF
        val timeFormat = data[start + 4].toInt() and 0xFF
        if (timeFormat != 2) return null // 2 = milliseconds
        val charset = id3Charset(enc)
        val nullWidth = if (enc == 1 || enc == 2) 2 else 1
        var p = start + 6 // skip enc(1) + lang(3) + format(1) + contentType(1)
        val end = start + size
        // Skip descriptor
        while (p + nullWidth <= end) {
            val isNull = if (nullWidth == 2) data[p].toInt() == 0 && data[p + 1].toInt() == 0 else data[p].toInt() == 0
            p += nullWidth
            if (isNull) break
        }
        val sb = StringBuilder()
        while (p < end) {
            val textStart = p
            while (p + nullWidth <= end) {
                val isNull = if (nullWidth == 2) data[p].toInt() == 0 && data[p + 1].toInt() == 0 else data[p].toInt() == 0
                if (isNull) break
                p += nullWidth
            }
            val textEnd = p
            p += nullWidth
            if (p + 4 > end) break
            val tsMs = bigEndianInt(data, p).toLong() and 0xFFFFFFFFL
            p += 4
            val text = decodeId3Text(data, textStart, textEnd - textStart, charset).trim()
            if (text.isNotEmpty()) {
                val m = tsMs / 60_000L
                val s = (tsMs % 60_000L) / 1000.0
                sb.append("[%02d:%05.2f]%s\n".format(m, s, text))
            }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun parseMp4Lyrics(data: ByteArray, len: Int): String? {
        // Scan for ©lyr (0xA9, 'l', 'y', 'r') followed by 'data' atom
        for (i in 0 until len - 24) {
            if (data[i] == 0xA9.toByte() && data[i + 1] == 'l'.code.toByte() &&
                data[i + 2] == 'y'.code.toByte() && data[i + 3] == 'r'.code.toByte()
            ) {
                val dataAtomSize = bigEndianInt(data, i + 4)
                if (i + 12 < len &&
                    data[i + 8] == 'd'.code.toByte() && data[i + 9] == 'a'.code.toByte() &&
                    data[i + 10] == 't'.code.toByte() && data[i + 11] == 'a'.code.toByte() &&
                    dataAtomSize > 16 && i + 4 + dataAtomSize <= len
                ) {
                    val strStart = i + 20
                    val strLen = dataAtomSize - 16
                    return String(data, strStart, strLen, StandardCharsets.UTF_8).trim().takeIf { it.isNotEmpty() }
                }
            }
        }
        return null
    }

    private fun parseFlacLyrics(data: ByteArray, len: Int): String? {
        var pos = 4
        while (pos + 4 <= len) {
            val headerByte = data[pos].toInt() and 0xFF
            val isLast = (headerByte and 0x80) != 0
            val blockType = headerByte and 0x7F
            val blockLen = ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or
                (data[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + blockLen > len) break
            if (blockType == 4) { // VORBIS_COMMENT
                var p = pos
                if (p + 4 > pos + blockLen) break
                val vendorLen = littleEndianInt(data, p); p += 4 + vendorLen
                if (p + 4 > pos + blockLen) break
                val count = littleEndianInt(data, p); p += 4
                for (i in 0 until count) {
                    if (p + 4 > pos + blockLen) break
                    val cLen = littleEndianInt(data, p); p += 4
                    if (cLen < 0 || p + cLen > pos + blockLen) break
                    val entry = String(data, p, cLen, StandardCharsets.UTF_8)
                    p += cLen
                    if (entry.startsWith("LYRICS=", ignoreCase = true) ||
                        entry.startsWith("UNSYNCEDLYRICS=", ignoreCase = true)
                    ) {
                        val value = entry.substringAfter('=').trim()
                        if (value.isNotEmpty()) return value
                    }
                }
            }
            pos += blockLen
            if (isLast) break
        }
        return null
    }

    private fun id3Charset(enc: Int): Charset = when (enc) {
        1 -> StandardCharsets.UTF_16
        2 -> StandardCharsets.UTF_16BE
        3 -> StandardCharsets.UTF_8
        else -> StandardCharsets.ISO_8859_1
    }

    private fun decodeId3Text(data: ByteArray, offset: Int, length: Int, charset: Charset): String {
        if (length <= 0) return ""
        return String(data, offset, length, charset).trimStart('\uFEFF')
    }

    private fun syncsafeInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0x7F) shl 21) or
            ((b[off + 1].toInt() and 0x7F) shl 14) or
            ((b[off + 2].toInt() and 0x7F) shl 7) or
            (b[off + 3].toInt() and 0x7F)

    private fun bigEndianInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun littleEndianInt(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
