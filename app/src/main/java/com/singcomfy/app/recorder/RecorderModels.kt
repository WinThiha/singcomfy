package com.singcomfy.app.recorder

import android.net.Uri
import java.io.File

enum class RecorderSource { WEB, LIBRARY }

enum class RecorderLayout(val label: String) {
    SPLIT("Split"),
    FLOATING_CARD("Card"),
    CORNER_PIP("PiP"),
    CAMERA("Selfie"),
    VISUALIZER("Audio"),
    VINYL_CARD("Vinyl"),
}

data class NormalizedPoint(val x: Float, val y: Float) {
    companion object {
        val CENTER = NormalizedPoint(0.5f, 0.5f)
    }
}

enum class VinylStyle(val label: String, val short: String) {
    CLASSIC("Classic Sleeve", "Classic"),
    TURNTABLE("Studio Turntable", "Deck"),
    CASSETTE("Retro Cassette", "Tape"),
    JEWEL("CD Jewel Case", "CD"),
    POLAROID("Polaroid Stack", "Polaroid"),
    FLOATING("Floating Vinyl", "Minimal"),
    JUKEBOX("Neon Jukebox", "Jukebox"),
    MAGAZINE("Editorial Poster", "Poster"),
    GLASS("Frosted Player", "Glass"),
    REEL("Studio Reel-to-Reel", "Reel"),
}

data class CameraEffectsSnapshot(
    val look: CameraLook = CameraLook.Original,
    val strength: Float = 0.8f,
    val light: Float = 0f,
    val scene: CameraScene = CameraScene.None,
    val backdropZoom: Float = 1f,
) {
    val active: Boolean
        get() = look != CameraLook.Original || light > 0.001f || scene != CameraScene.None
}

enum class PipCorner(val label: String) {
    BOTTOM_RIGHT("Bottom right"),
    BOTTOM_LEFT("Bottom left"),
    TOP_RIGHT("Top right"),
    TOP_LEFT("Top left"),
}

enum class ExportAspect(val label: String, val width: Int, val height: Int) {
    PORTRAIT_9_16("9:16", 720, 1280),
    PORTRAIT_4_5("4:5", 720, 900),
    SQUARE_1_1("1:1", 720, 720),
    LANDSCAPE_16_9("16:9", 1280, 720),
}

enum class VisualizerPalette(val label: String) {
    NEON("Neon"),
    CYAN("Cyan"),
    GOLD("Gold"),
    SUNSET("Sunset"),
    MONO("Mono"),
}

enum class ListeningMode(val label: String) {
    HEADPHONES("Headphones"),
    SPEAKERS("Speakers"),
}

enum class BackdropMediaType { NONE, IMAGE, VIDEO }

enum class VisualizerStyle(val label: String, val short: String = label) {
    BARS("Neon Bars", "Bars"),
    MIRROR("Mirror Spectrum", "Mirror"),
    CIRCLE("Radial Halo", "Halo"),
    WAVE("Ribbon Wave", "Wave"),
    ORB("Pulse Orb", "Orb"),
    DOTS("LED Matrix", "Dots"),
    DNA("Dual Helix", "Helix"),
    PEAKS("Mountain Peaks", "Peaks"),
    RING("Neon Ring", "Ring"),
    FIREFLIES("Starfield Pulse", "Stars"),
    BLOCKS("Retro Equalizer", "Blocks"),
    HORIZON("Synthwave Horizon", "Horizon"),
    OFF("Off (None)", "Off"),
}

enum class ReverbSpace(
    val id: String,
    val label: String,
    val preDelaySec: Float,
    val feedback: Float,
    val damp: Float,
    val width: Float,
    val lpfHz: Float,
    val hpfHz: Float,
    val combScale: Float,
) {
    Room("room", "Studio Room", 0.014f, 0.72f, 0.42f, 0.68f, 6800f, 260f, 0.78f),
    Plate("plate", "Vocal Plate", 0.024f, 0.80f, 0.28f, 0.96f, 8200f, 300f, 0.96f),
    Hall("hall", "Concert Hall", 0.034f, 0.86f, 0.36f, 1.00f, 6200f, 280f, 1.18f),
    Arena("arena", "Live Arena", 0.046f, 0.90f, 0.44f, 1.00f, 5200f, 320f, 1.38f);

    companion object {
        fun fromId(id: String?): ReverbSpace = entries.firstOrNull { it.id == id } ?: Plate
    }
}

enum class DelayStyle(
    val id: String,
    val label: String,
    val timeSec: Float,
    val feedback: Float,
) {
    Slap("slap", "Slap · 115ms", 0.115f, 0.18f),
    Eighth("eighth", "1/8 · 220ms", 0.220f, 0.30f),
    Quarter("quarter", "1/4 · 340ms", 0.340f, 0.36f),
    Ballad("ballad", "Ballad · 460ms", 0.460f, 0.42f);

    companion object {
        fun fromId(id: String?): DelayStyle = entries.firstOrNull { it.id == id } ?: Eighth
    }
}

data class MixCurves(
    /** Phrase/syllable gain rider (dB) every 40 ms. */
    val voice: FloatArray = FloatArray(0),
    /** 0..1 vocal activity envelope every 20 ms (1 = singing, 0 = room silence). */
    val gate: FloatArray = FloatArray(0),
    /** 0..1 sibilance detector every 20 ms (1 = harsh S/SH/T). */
    val deess: FloatArray = FloatArray(0),
    /** 0..1 backing ducking & center-pocket envelope every 50 ms. */
    val duck: FloatArray = FloatArray(0),
    /** 0..1 vocal density envelope every 50 ms for ducking reverb/delay sends. */
    val fxDuck: FloatArray = FloatArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MixCurves) return false
        return voice.contentEquals(other.voice) &&
            gate.contentEquals(other.gate) &&
            deess.contentEquals(other.deess) &&
            duck.contentEquals(other.duck) &&
            fxDuck.contentEquals(other.fxDuck)
    }

    override fun hashCode(): Int {
        var r = voice.contentHashCode()
        r = 31 * r + gate.contentHashCode()
        r = 31 * r + deess.contentHashCode()
        r = 31 * r + duck.contentHashCode()
        r = 31 * r + fxDuck.contentHashCode()
        return r
    }
}

/**
 * Full 26-parameter Studio Vocal Mix settings (parity with Desktop v0.8.0 mixEngine.ts).
 */
data class MixSettings(
    val inputGain: Float = 1.0f,
    val vocalVolume: Float = 1.0f,
    val musicVolume: Float = 1.0f,
    val syncOffsetMs: Int = 0,
    val audioOffsetMs: Int = 0,
    val roomMode: Boolean = false,
    val gate: Float = 0f,
    val deess: Float = 0f,
    val highpass: Float = 0f,
    val hum: Float = 0f,
    val mudCut: Float = 0f,
    val warmth: Float = 0f,
    val clarity: Float = 0f,
    val air: Float = 0f,
    val saturation: Float = 0f,
    val leveling: Float = 0f,
    val compression: Float = 0f,
    val reverbSpace: ReverbSpace = ReverbSpace.Plate,
    val reverb: Float = 0f,
    val delayStyle: DelayStyle = DelayStyle.Eighth,
    val delay: Float = 0f,
    val doubler: Float = 0f,
    val ducking: Float = 0f,
    val pocket: Float = 0f,
    val bass: Float = 0f,
    val masterGlue: Float = 0f,
    val output: Float = 1.0f,
    val curves: MixCurves? = null,
)

enum class VocalStyle(val label: String, val subtitle: String) {
    StudioPop("Studio Pop", "Crisp plate & silky air"),
    SmoothBallad("Smooth Ballad", "Warm vocal & lush hall"),
    WarmRnB("Warm R&B", "Silky tube & wide stereo"),
    Natural("Natural", "Clean, subtle room polish"),
    LiveConcert("Live Concert", "Big arena bloom"),
    Raw("Raw", "Original unprocessed stems");

    fun preset(mode: ListeningMode): MixSettings {
        val room = mode == ListeningMode.SPEAKERS
        val raw = MixSettings(roomMode = room, musicVolume = if (room) 0f else 1.0f)
        if (this == Raw) return raw

        val colored = when (this) {
            StudioPop -> raw.copy(
                gate = 50f, deess = 42f, highpass = 95f, mudCut = 42f,
                warmth = 22f, clarity = 42f, air = 46f, saturation = 30f,
                leveling = 52f, compression = 54f,
                reverbSpace = ReverbSpace.Plate, reverb = 34f,
                delayStyle = DelayStyle.Eighth, delay = 22f, doubler = 28f,
                ducking = 38f, pocket = 62f, bass = 14f, masterGlue = 50f,
            )
            SmoothBallad -> raw.copy(
                gate = 48f, deess = 46f, highpass = 85f, mudCut = 36f,
                warmth = 36f, clarity = 30f, air = 42f, saturation = 24f,
                leveling = 58f, compression = 44f,
                reverbSpace = ReverbSpace.Hall, reverb = 50f,
                delayStyle = DelayStyle.Ballad, delay = 26f, doubler = 20f,
                ducking = 42f, pocket = 56f, bass = 18f, masterGlue = 44f,
            )
            WarmRnB -> raw.copy(
                gate = 50f, deess = 44f, highpass = 85f, mudCut = 38f,
                warmth = 48f, clarity = 26f, air = 36f, saturation = 40f,
                leveling = 55f, compression = 52f,
                reverbSpace = ReverbSpace.Plate, reverb = 38f,
                delayStyle = DelayStyle.Quarter, delay = 24f, doubler = 34f,
                ducking = 40f, pocket = 60f, bass = 24f, masterGlue = 52f,
            )
            Natural -> raw.copy(
                gate = 36f, deess = 32f, highpass = 80f, mudCut = 28f,
                warmth = 18f, clarity = 24f, air = 26f, saturation = 14f,
                leveling = 38f, compression = 32f,
                reverbSpace = ReverbSpace.Room, reverb = 24f,
                delayStyle = DelayStyle.Slap, delay = 10f, doubler = 10f,
                ducking = 28f, pocket = 42f, bass = 8f, masterGlue = 34f,
            )
            LiveConcert -> raw.copy(
                gate = 45f, deess = 38f, highpass = 95f, mudCut = 40f,
                warmth = 28f, clarity = 38f, air = 40f, saturation = 26f,
                leveling = 50f, compression = 48f,
                reverbSpace = ReverbSpace.Arena, reverb = 56f,
                delayStyle = DelayStyle.Quarter, delay = 30f, doubler = 24f,
                ducking = 36f, pocket = 55f, bass = 20f, masterGlue = 48f,
            )
            Raw -> raw
        }

        return if (room) {
            colored.copy(
                musicVolume = 0f,
                gate = 0f,
                leveling = 0f,
                reverb = 0f,
                delay = 0f,
                doubler = 0f,
                ducking = 0f,
                pocket = 0f,
                compression = 28f,
                masterGlue = 42f,
            )
        } else {
            colored.copy(musicVolume = 0.88f)
        }
    }
}

sealed interface StyleSelection {
    data class BuiltIn(val style: VocalStyle) : StyleSelection
    data class Custom(val id: String) : StyleSelection

    val isRaw: Boolean get() = this is BuiltIn && style == VocalStyle.Raw

    companion object {
        val Default: StyleSelection = BuiltIn(VocalStyle.StudioPop)
    }
}

data class CropTransform(
    /** Normalized pan offsets in [-1f, 1f] of available overflow along each axis. */
    val panX: Float = 0f,
    val panY: Float = 0f,
    val zoom: Float = 1f,
    val rotationDeg: Int = 0,
) {
    val normalizedRotation: Int get() = ((rotationDeg % 360) + 360) % 360
}

data class AudioOutputConfig(
    val visualizerStyle: VisualizerStyle = VisualizerStyle.BARS,
    val visualizerPalette: VisualizerPalette = VisualizerPalette.NEON,
    val vinylStyle: VinylStyle = VinylStyle.CLASSIC,
    val aspect: ExportAspect = ExportAspect.PORTRAIT_9_16,
    val pipCorner: PipCorner = PipCorner.BOTTOM_RIGHT,
    val swapLayers: Boolean = false,
    val cardX: Float = 0.5f,
    val cardY: Float = 0.24f,
    val pipX: Float = 0.78f,
    val pipY: Float = 0.74f,
    val cardPos: NormalizedPoint? = null,
    val pipPos: NormalizedPoint? = null,
    val backdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
    val showWatermark: Boolean = true,
    val showTitle: Boolean = false,
    val songTitle: String = "",
    val backdropUri: Uri? = null,
    val backdropType: BackdropMediaType = BackdropMediaType.NONE,
    val backdropCrop: CropTransform = CropTransform(),
    val cameraEffects: CameraEffectsSnapshot = CameraEffectsSnapshot(),
)

data class RecordedTake(
    val setup: CaptureSetup? = null,
    val style: StyleSelection = StyleSelection.Default,
    val checkedGain: Float? = null,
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
    val preferCameraLayout: Boolean = false,
    val karaokeVideoFile: File? = null,
    val initialLayout: RecorderLayout? = null,
    val initialVisualizerStyle: VisualizerStyle = VisualizerStyle.BARS,
    val initialVinylStyle: VinylStyle = VinylStyle.CLASSIC,
    val initialPalette: VisualizerPalette = VisualizerPalette.NEON,
    val initialPipCorner: PipCorner = PipCorner.BOTTOM_RIGHT,
    val initialCardPos: NormalizedPoint? = null,
    val initialPipPos: NormalizedPoint? = null,
    val initialBackdropFocus: NormalizedPoint = NormalizedPoint.CENTER,
    val initialAspect: ExportAspect = ExportAspect.PORTRAIT_9_16,
    val initialCameraEffects: CameraEffectsSnapshot = CameraEffectsSnapshot(),
    val initialBackdropUri: Uri? = null,
    val initialBackdropType: BackdropMediaType = BackdropMediaType.NONE,
) {
    val hasSplitVideo: Boolean
        get() = splitVideoFile != null && splitVideoFile.exists() && splitVideoFile.length() > 0L

    val hasCameraVideo: Boolean
        get() = cameraVideoFile != null && cameraVideoFile.exists() && cameraVideoFile.length() > 0L

    val hasKaraokeVideo: Boolean
        get() = karaokeVideoFile != null && karaokeVideoFile.exists() && karaokeVideoFile.length() > 0L

    val defaultOutputLayout: RecorderLayout
        get() = when {
            initialLayout != null -> initialLayout
            preferCameraLayout && hasCameraVideo -> RecorderLayout.CAMERA
            hasSplitVideo -> RecorderLayout.SPLIT
            hasCameraVideo -> RecorderLayout.CAMERA
            else -> RecorderLayout.VISUALIZER
        }

    fun cleanupTempFiles() {
        runCatching { splitVideoFile?.delete() }
        runCatching { cameraVideoFile?.delete() }
        runCatching { karaokeVideoFile?.delete() }
        runCatching { vocalPcmFile?.delete() }
        runCatching { backingPcmFile?.delete() }
    }
}
