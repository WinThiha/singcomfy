package com.singcomfy.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lightweight LRU-cached loader for MediaStore album art and video thumbnails (API 29+). */
object MediaThumbnails {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) { // ~16 MB in KB
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val missing = java.util.Collections.synchronizedSet(HashSet<String>())

    fun peek(uri: Uri, sizePx: Int = 256): Bitmap? = cache.get("$uri#$sizePx")

    suspend fun load(context: Context, uri: Uri, sizePx: Int = 256): Bitmap? {
        val key = "$uri#$sizePx"
        cache.get(key)?.let { return it }
        if (missing.contains(key)) return null
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            }.getOrNull() ?: loadEmbeddedArtFallback(context, uri)
        }
        if (bmp != null) {
            cache.put(key, bmp)
        } else {
            missing.add(key)
        }
        return bmp
    }

    private fun loadEmbeddedArtFallback(context: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val art = retriever.embeddedPicture
            if (art != null) {
                android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size)
            } else {
                retriever.getFrameAtTime(0)
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}

@Composable
fun rememberMediaThumbnail(uri: Uri?, sizePx: Int = 256): Bitmap? {
    val ctx = LocalContext.current
    var bitmap by remember(uri, sizePx) { mutableStateOf(uri?.let { MediaThumbnails.peek(it, sizePx) }) }
    LaunchedEffect(uri, sizePx) {
        if (uri == null) {
            bitmap = null
        } else if (bitmap == null) {
            bitmap = MediaThumbnails.load(ctx, uri, sizePx)
        }
    }
    return bitmap
}
