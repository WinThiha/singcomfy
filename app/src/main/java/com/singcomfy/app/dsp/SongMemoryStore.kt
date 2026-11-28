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

/** Stores per-song karaoke settings (key/tempo/vocal) and saved web song bookmarks in private prefs. */
object SongMemoryStore {
    private const val PREFS = "song_memory"
    private const val KEY_MEMORIES = "memories_json"
    private const val KEY_BOOKMARKS = "bookmarks_json"
    private const val MAX_MEMORIES = 200
    private const val MAX_BOOKMARKS = 100

    private val lock = Any()
    private var prefs: SharedPreferences? = null
    private val memories = LinkedHashMap<String, SongFxMemory>()
    private val _bookmarks = MutableStateFlow<List<WebBookmark>>(emptyList())
    val bookmarks: StateFlow<List<WebBookmark>> = _bookmarks.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            loadMemoriesLocked(p.getString(KEY_MEMORIES, null))
            loadBookmarksLocked(p.getString(KEY_BOOKMARKS, null))
        }
    }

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
                if (memories.remove(key) != null) persistMemoriesLocked()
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
            persistMemoriesLocked()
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
}
