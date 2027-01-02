package com.singcomfy.app.recorder

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

private fun applyTextureScale(tv: TextureView, vw: Int, vh: Int, crop: Boolean) {
    val tw = tv.width.toFloat()
    val th = tv.height.toFloat()
    if (tw <= 0f || th <= 0f || vw <= 0 || vh <= 0) {
        tv.setTransform(null)
        return
    }
    val sx = tw / vw.toFloat()
    val sy = th / vh.toFloat()
    val scale = if (crop) maxOf(sx, sy) else minOf(sx, sy)
    val m = Matrix()
    m.setScale((vw * scale) / tw, (vh * scale) / th, tw * 0.5f, th * 0.5f)
    tv.setTransform(m)
}

private class TexturePlayerHolder(
    var player: MediaPlayer? = null,
    var surface: Surface? = null,
    var videoW: Int = 0,
    var videoH: Int = 0,
    var crop: Boolean = true,
    var released: Boolean = false,
) {
    fun release(onReleased: (MediaPlayer) -> Unit) {
        val mp = player
        player = null
        if (mp != null) {
            onReleased(mp)
            runCatching { mp.setOnPreparedListener(null) }
            runCatching { mp.setOnSeekCompleteListener(null) }
            runCatching { mp.setOnVideoSizeChangedListener(null) }
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
        val surf = surface
        surface = null
        runCatching { surf?.release() }
    }
}

/**
 * Hardware-decoded TextureView + MediaPlayer that clips cleanly to rounded cards and circles
 * inside Jetpack Compose, and switches between center-crop and fit-center without reloading.
 */
@Composable
internal fun TextureVideoSurface(
    file: File,
    cropToFill: Boolean,
    modifier: Modifier = Modifier,
    onPlayerReady: (MediaPlayer) -> Unit,
    onPlayerReleased: (MediaPlayer) -> Unit,
) {
    val latestOnReady by rememberUpdatedState(onPlayerReady)
    val latestOnReleased by rememberUpdatedState(onPlayerReleased)

    AndroidView(
        factory = { ctx ->
            val holder = TexturePlayerHolder(crop = cropToFill)
            TextureView(ctx).apply {
                isOpaque = false
                tag = holder
                addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                    val h = v.tag as? TexturePlayerHolder ?: return@addOnLayoutChangeListener
                    applyTextureScale(v as TextureView, h.videoW, h.videoH, h.crop)
                }
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        if (holder.released) return
                        holder.release { latestOnReleased(it) }
                        val surf = Surface(st)
                        holder.surface = surf
                        val mp = MediaPlayer()
                        holder.player = mp
                        runCatching {
                            mp.setDataSource(file.absolutePath)
                            mp.setSurface(surf)
                            mp.setVolume(0f, 0f)
                            mp.isLooping = false
                            mp.setOnVideoSizeChangedListener { _, vw, vh ->
                                holder.videoW = vw
                                holder.videoH = vh
                                post { applyTextureScale(this@apply, vw, vh, holder.crop) }
                            }
                            mp.setOnPreparedListener { prepared ->
                                if (holder.released || holder.player !== prepared) return@setOnPreparedListener
                                holder.videoW = prepared.videoWidth
                                holder.videoH = prepared.videoHeight
                                applyTextureScale(this@apply, holder.videoW, holder.videoH, holder.crop)
                                latestOnReady(prepared)
                            }
                            mp.prepareAsync()
                        }.onFailure {
                            holder.release { latestOnReleased(it) }
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        applyTextureScale(this@apply, holder.videoW, holder.videoH, holder.crop)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        holder.release { latestOnReleased(it) }
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        update = { tv ->
            val holder = tv.tag as? TexturePlayerHolder ?: return@AndroidView
            if (holder.crop != cropToFill) {
                holder.crop = cropToFill
                applyTextureScale(tv, holder.videoW, holder.videoH, holder.crop)
            }
        },
        onRelease = { tv ->
            val holder = tv.tag as? TexturePlayerHolder ?: return@AndroidView
            holder.released = true
            holder.release { latestOnReleased(it) }
            tv.surfaceTextureListener = null
            tv.tag = null
        },
        modifier = modifier,
    )
}
