package com.singcomfy.app.recorder

import android.net.Uri
import java.io.File

enum class RecorderSource { WEB, LIBRARY }

enum class RecorderLayout(val label: String) {
    SPLIT("Split"),
    CAMERA("Selfie"),
    VISUALIZER("Audio"),
}

enum class ListeningMode(val label: String) {
    HEADPHONES("Headphones"),
    SPEAKERS("Speakers"),
}

enum class BackdropMediaType { NONE, IMAGE, VIDEO }

enum class VisualizerStyle(val label: String) {
    BARS("Neon Bars"),
    MIRROR("Mirror Spectrum"),
    CIRCLE("Radial Halo"),
    WAVE("Ribbon Wave"),
    ORB("Pulse Orb"),
    DOTS("LED Matrix"),
    DNA("Dual Helix"),
    PEAKS("Mountain Peaks"),
    RING("Neon Ring"),
    FIREFLIES("Starfield Pulse"),
    BLOCKS("Retro Equalizer"),
    HORIZON("Synthwave Horizon"),
    OFF("Off (None)"),
}

data class MixSettings(
    val vocalVolume: Float = 1.0f,
    val musicVolume: Float = 0.85f,
    val syncOffsetMs: Int = 0,
    val audioOffsetMs: Int = 0,
    val vocalPolish: Float = 0.35f,
    val roomMode: Boolean = false,
) {
    companion object {
        val DEFAULT_HEADPHONES = MixSettings()
        val DEFAULT_SPEAKERS = MixSettings(
            vocalVolume = 1.15f,
            musicVolume = 0f,
            syncOffsetMs = 0,
            vocalPolish = 0.45f,
            roomMode = true,
        )
    }
}

data class AudioOutputConfig(
    val visualizerStyle: VisualizerStyle = VisualizerStyle.BARS,
    val showWatermark: Boolean = true,
    val showTitle: Boolean = false,
    val songTitle: String = "",
    val backdropUri: Uri? = null,
    val backdropType: BackdropMediaType = BackdropMediaType.NONE,
)

data class RecordedTake(
    val splitVideoFile: File?,
    val cameraVideoFile: File?,
    val vocalPcmFile: File?,
    val vocalSampleRate: Int,
    val backingPcmFile: File?,
    val backingSampleRate: Int,
    val backingChannels: Int,
    val durationMs: Long,
    val listeningMode: ListeningMode,
    val songTitle: String,
    val showWatermark: Boolean = true,
) {
    val hasSplitVideo: Boolean
        get() = splitVideoFile != null && splitVideoFile.exists() && splitVideoFile.length() > 0L

    val hasCameraVideo: Boolean
        get() = cameraVideoFile != null && cameraVideoFile.exists() && cameraVideoFile.length() > 0L

    val defaultOutputLayout: RecorderLayout
        get() = when {
            hasSplitVideo -> RecorderLayout.SPLIT
            hasCameraVideo -> RecorderLayout.CAMERA
            else -> RecorderLayout.VISUALIZER
        }

    fun cleanupTempFiles() {
        runCatching { splitVideoFile?.delete() }
        runCatching { cameraVideoFile?.delete() }
        runCatching { vocalPcmFile?.delete() }
        runCatching { backingPcmFile?.delete() }
    }
}
