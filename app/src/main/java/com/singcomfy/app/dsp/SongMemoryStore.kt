package com.singcomfy.app.dsp

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class SongFxMemory(
    val pitchSemitones: Float,
    val tempo: Float,
    val vocalRemoval: Float,
    val updatedAt: Long = 0L,
)

data class WebBookmark(
    val url: String,
    val title: String,
    val videoKey: String?,
    val savedAt: Long,
)

data class LocalBookmark(
    val uri: String,
    val title: String,
    val subtitle: String,
    val isVideo: Boolean,
    val durationMs: Long,
    val savedAt: Long,
)

data class RecentLocalFile(
    val uri: String,
    val title: String,
    val isVideo: Boolean,
    val openedAt: Long,
)

/** Stores per-song karaoke settings (key/tempo/vocal), web & local bookmarks, and picked files in private prefs. */
object SongMemoryStore {
    private const val PREFS = "song_memory"
    private const val KEY_MEMORIES = "memories_json"
    private const val KEY_BOOKMARKS = "bookmarks_json"
    private const val KEY_LOCAL_BOOKMARKS = "local_bookmarks_json"
    private const val KEY_RECENTS = "recent_local_json"
    private const val MAX_MEMORIES = 200
    private const val MAX_BOOKMARKS = 100
    private const val MAX_RECENTS = 20

    private val lock = Any()
    private var prefs: SharedPreferences? = null
    private val memories = LinkedHashMap<String, SongFxMemory>()
    private val _memoriesFlow = MutableStateFlow<Map<String, SongFxMemory>>(emptyMap())
    val memoriesFlow: StateFlow<Map<String, SongFxMemory>> = _memoriesFlow.asStateFlow()
    private val _bookmarks = MutableStateFlow<List<WebBookmark>>(emptyList())
    val bookmarks: StateFlow<List<WebBookmark>> = _bookmarks.asStateFlow()
    private val _localBookmarks = MutableStateFlow<List<LocalBookmark>>(emptyList())
    val localBookmarks: StateFlow<List<LocalBookmark>> = _localBookmarks.asStateFlow()
    private val _recentFiles = MutableStateFlow<List<RecentLocalFile>>(emptyList())
    val recentFiles: StateFlow<List<RecentLocalFile>> = _recentFiles.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            loadMemoriesLocked(p.getString(KEY_MEMORIES, null))
            loadBookmarksLocked(p.getString(KEY_BOOKMARKS, null))
            loadLocalBookmarksLocked(p.getString(KEY_LOCAL_BOOKMARKS, null))
            loadRecentsLocked(p.getString(KEY_RECENTS, null))
        }
    }

    fun localKey(uri: String): String = "local:$uri"

    fun extractVideoKey(rawUrl: String): String? {
        val u = rawUrl.toHttpUrlOrNull() ?: return null
        if (!u.isHttps) return null
        val host = u.host.lowercase()
        val segs = u.pathSegments.filter { it.isNotBlank() }

        if (host == "youtu.be") {
            val id = segs.firstOrNull() ?: return null
            return "yt:$id"
        }
        if (host == "youtube.com" || host.endsWith(".youtube.com")) {
            val v = u.queryParameter("v")?.trim()
            if (!v.isNullOrBlank()) return "yt:$v"
            if (segs.size >= 2 && segs[0] in setOf("shorts", "live", "embed", "v")) {
                return "yt:${segs[1]}"
            }
            return null
        }
        if (host == "google.com" || host.startsWith("www.google.")) return null
        val path = u.encodedPath
        if (path.length <= 1) return null
        return "web:$host$path"
    }

    fun getMemory(context: Context, key: String): SongFxMemory? {
        init(context)
        synchronized(lock) {
            return memories[key]
        }
    }

    fun saveMemory(context: Context, key: String, params: FxParams) {
        init(context)
        val isDefault = abs(params.pitchSemitones) < 0.01f &&
            abs(params.tempo - 1f) < 0.01f &&
            params.vocalRemoval < 0.01f
        synchronized(lock) {
            if (isDefault) {
                if (memories.remove(key) != null) {
                    _memoriesFlow.value = HashMap(memories)
                    persistMemoriesLocked()
                }
                return
            }
            memories.remove(key)
            memories[key] = SongFxMemory(
                pitchSemitones = params.pitchSemitones,
                tempo = params.tempo,
                vocalRemoval = params.vocalRemoval,
                updatedAt = System.currentTimeMillis(),
            )
            while (memories.size > MAX_MEMORIES) {
                val eldestKey = memories.entries.firstOrNull()?.key ?: break
                memories.remove(eldestKey)
            }
            _memoriesFlow.value = HashMap(memories)
            persistMemoriesLocked()
        }
    }

    fun isLocalBookmarked(context: Context, uri: String): Boolean {
        init(context)
        synchronized(lock) {
            return _localBookmarks.value.any { it.uri == uri }
        }
    }

    fun toggleLocalBookmark(
        context: Context,
        uri: String,
        title: String,
        subtitle: String = "",
        isVideo: Boolean = false,
        durationMs: Long = 0L,
    ): Boolean {
        if (uri.isBlank()) return false
        init(context)
        val clean = title.trim().ifBlank { "Track" }
        synchronized(lock) {
            val current = _localBookmarks.value
            val existing = current.any { it.uri == uri }
            val updated = if (existing) {
                current.filterNot { it.uri == uri }
            } else {
                (listOf(LocalBookmark(uri, clean, subtitle.trim(), isVideo, durationMs, System.currentTimeMillis())) + current)
                    .take(MAX_BOOKMARKS)
            }
            _localBookmarks.value = updated
            persistLocalBookmarksLocked(updated)
            return !existing
        }
    }

    fun removeLocalBookmark(context: Context, uri: String) {
        init(context)
        synchronized(lock) {
            val updated = _localBookmarks.value.filterNot { it.uri == uri }
            if (updated.size != _localBookmarks.value.size) {
                _localBookmarks.value = updated
                persistLocalBookmarksLocked(updated)
            }
        }
    }

    fun addRecentLocalFile(context: Context, uri: String, title: String, isVideo: Boolean) {
        if (uri.isBlank()) return
        init(context)
        val clean = title.trim().ifBlank { "File" }
        synchronized(lock) {
            val updated = (listOf(RecentLocalFile(uri, clean, isVideo, System.currentTimeMillis())) +
                _recentFiles.value.filterNot { it.uri == uri })
                .take(MAX_RECENTS)
            _recentFiles.value = updated
            persistRecentsLocked(updated)
        }
    }

    fun removeRecentLocalFile(context: Context, uri: String) {
        init(context)
        synchronized(lock) {
            val updated = _recentFiles.value.filterNot { it.uri == uri }
            if (updated.size != _recentFiles.value.size) {
                _recentFiles.value = updated
                persistRecentsLocked(updated)
            }
        }
    }

    fun isBookmarked(context: Context, rawUrl: String): Boolean {
        init(context)
        val key = extractVideoKey(rawUrl)
        synchronized(lock) {
            return _bookmarks.value.any { it.url == rawUrl || (key != null && it.videoKey == key) }
        }
    }

    fun toggleBookmark(context: Context, rawUrl: String, title: String): Boolean {
        val parsed = rawUrl.toHttpUrlOrNull() ?: return false
        if (!parsed.isHttps) return false
        init(context)
        val canonicalUrl = parsed.toString()
        val vKey = extractVideoKey(canonicalUrl)
        val cleanTitle = cleanTitle(title).ifBlank { parsed.host }

        synchronized(lock) {
            val current = _bookmarks.value
            val existing = current.any { it.url == canonicalUrl || (vKey != null && it.videoKey == vKey) }
            val updated = if (existing) {
                current.filterNot { it.url == canonicalUrl || (vKey != null && it.videoKey == vKey) }
            } else {
                (listOf(WebBookmark(canonicalUrl, cleanTitle, vKey, System.currentTimeMillis())) + current)
                    .take(MAX_BOOKMARKS)
            }
            _bookmarks.value = updated
            persistBookmarksLocked(updated)
            return !existing
        }
    }

    fun removeBookmark(context: Context, rawUrl: String) {
        init(context)
        val vKey = extractVideoKey(rawUrl)
        synchronized(lock) {
            val updated = _bookmarks.value.filterNot { it.url == rawUrl || (vKey != null && it.videoKey == vKey) }
            if (updated.size != _bookmarks.value.size) {
                _bookmarks.value = updated
                persistBookmarksLocked(updated)
            }
        }
    }

    fun cleanTitle(raw: String): String =
        raw.trim()
            .removeSuffix(" - YouTube")
            .removeSuffix(" — YouTube")
            .trim()

    private fun loadMemoriesLocked(rawJson: String?) {
        memories.clear()
        if (rawJson.isNullOrBlank()) return
        runCatching {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("k").takeIf { it.isNotBlank() } ?: continue
                memories[key] = SongFxMemory(
                    pitchSemitones = obj.optDouble("p", 0.0).toFloat().coerceIn(-12f, 12f),
                    tempo = obj.optDouble("t", 1.0).toFloat().coerceIn(0.5f, 1.5f),
                    vocalRemoval = obj.optDouble("v", 0.0).toFloat().coerceIn(0f, 1f),
                    updatedAt = obj.optLong("u", 0L),
                )
            }
        }
        _memoriesFlow.value = HashMap(memories)
    }

    private fun persistMemoriesLocked() {
        val arr = JSONArray()
        memories.forEach { (key, m) ->
            arr.put(
                JSONObject()
                    .put("k", key)
                    .put("p", m.pitchSemitones.toDouble())
                    .put("t", m.tempo.toDouble())
                    .put("v", m.vocalRemoval.toDouble())
                    .put("u", m.updatedAt)
            )
        }
        prefs?.edit()?.putString(KEY_MEMORIES, arr.toString())?.apply()
    }

    private fun loadBookmarksLocked(rawJson: String?) {
        if (rawJson.isNullOrBlank()) {
            _bookmarks.value = emptyList()
            return
        }
        val list = ArrayList<WebBookmark>()
        runCatching {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val u = obj.optString("u").takeIf { it.toHttpUrlOrNull()?.isHttps == true } ?: continue
                val t = obj.optString("t").ifBlank { u }
                val k = obj.optString("k").takeIf { it.isNotBlank() } ?: extractVideoKey(u)
                val ts = obj.optLong("ts", 0L)
                list += WebBookmark(u, t, k, ts)
            }
        }
        _bookmarks.value = list
    }

    private fun persistBookmarksLocked(list: List<WebBookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(
                JSONObject()
                    .put("u", b.url)
                    .put("t", b.title)
                    .put("k", b.videoKey ?: "")
                    .put("ts", b.savedAt)
            )
        }
        prefs?.edit()?.putString(KEY_BOOKMARKS, arr.toString())?.apply()
    }

    private fun loadLocalBookmarksLocked(rawJson: String?) {
        if (rawJson.isNullOrBlank()) {
            _localBookmarks.value = emptyList()
            return
        }
        val list = ArrayList<LocalBookmark>()
        runCatching {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val u = obj.optString("u").takeIf { it.isNotBlank() } ?: continue
                list += LocalBookmark(
                    uri = u,
                    title = obj.optString("t").ifBlank { "Track" },
                    subtitle = obj.optString("s", ""),
                    isVideo = obj.optBoolean("v", false),
                    durationMs = obj.optLong("d", 0L).coerceAtLeast(0L),
                    savedAt = obj.optLong("ts", 0L),
                )
            }
        }
        _localBookmarks.value = list
    }

    private fun persistLocalBookmarksLocked(list: List<LocalBookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(
                JSONObject()
                    .put("u", b.uri)
                    .put("t", b.title)
                    .put("s", b.subtitle)
                    .put("v", b.isVideo)
                    .put("d", b.durationMs)
                    .put("ts", b.savedAt)
            )
        }
        prefs?.edit()?.putString(KEY_LOCAL_BOOKMARKS, arr.toString())?.apply()
    }

    private fun loadRecentsLocked(rawJson: String?) {
        if (rawJson.isNullOrBlank()) {
            _recentFiles.value = emptyList()
            return
        }
        val list = ArrayList<RecentLocalFile>()
        runCatching {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val u = obj.optString("u").takeIf { it.isNotBlank() } ?: continue
                list += RecentLocalFile(
                    uri = u,
                    title = obj.optString("t").ifBlank { "File" },
                    isVideo = obj.optBoolean("v", false),
                    openedAt = obj.optLong("ts", 0L),
                )
            }
        }
        _recentFiles.value = list
    }

    private fun persistRecentsLocked(list: List<RecentLocalFile>) {
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject()
                    .put("u", r.uri)
                    .put("t", r.title)
                    .put("v", r.isVideo)
                    .put("ts", r.openedAt)
            )
        }
        prefs?.edit()?.putString(KEY_RECENTS, arr.toString())?.apply()
    }
}
