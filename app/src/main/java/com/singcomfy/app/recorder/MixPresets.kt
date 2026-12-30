package com.singcomfy.app.recorder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Artistic FX signature stored in a Custom Adaptive Preset.
 * Excludes take-dependent calibration (inputGain, vocalVolume, musicVolume, output, hum, timing offsets).
 */
data class CustomMixFx(
    val gate: Float = 0f,
    val deess: Float = 0f,
    val highpass: Float = 85f,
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
)

data class CustomMixPreset(
    val id: String,
    val name: String,
    /** Relative vocal-over-backing lead preference in dB (adapted per take to each song's loudness). */
    val leadDb: Float,
    val fx: CustomMixFx,
)

internal fun MixSettings.extractCustomFx(): CustomMixFx = CustomMixFx(
    gate = gate,
    deess = deess,
    highpass = highpass,
    mudCut = mudCut,
    warmth = warmth,
    clarity = clarity,
    air = air,
    saturation = saturation,
    leveling = leveling,
    compression = compression,
    reverbSpace = reverbSpace,
    reverb = reverb,
    delayStyle = delayStyle,
    delay = delay,
    doubler = doubler,
    ducking = ducking,
    pocket = pocket,
    bass = bass,
    masterGlue = masterGlue,
)

internal fun CustomMixPreset.toStaticMix(mode: ListeningMode): MixSettings {
    val room = mode == ListeningMode.SPEAKERS
    return MixSettings(
        roomMode = room,
        musicVolume = if (room) 0f else 0.88f,
        gate = fx.gate,
        deess = fx.deess,
        highpass = fx.highpass,
        mudCut = fx.mudCut,
        warmth = fx.warmth,
        clarity = fx.clarity,
        air = fx.air,
        saturation = fx.saturation,
        leveling = fx.leveling,
        compression = fx.compression,
        reverbSpace = fx.reverbSpace,
        reverb = fx.reverb,
        delayStyle = fx.delayStyle,
        delay = fx.delay,
        doubler = fx.doubler,
        ducking = if (room) 0f else fx.ducking,
        pocket = if (room) 0f else fx.pocket,
        bass = fx.bass,
        masterGlue = fx.masterGlue,
    )
}

internal fun captureCustomPreset(
    name: String,
    mix: MixSettings,
    mode: ListeningMode,
    voice: StemLevels?,
    music: StemLevels?,
    syncOffsetMs: Int,
    existingId: String? = null,
): CustomMixPreset {
    var leadDb = 2.0f
    if (
        mode == ListeningMode.HEADPHONES &&
        voice != null &&
        music != null &&
        voice.active > -52f &&
        music.active > -52f &&
        mix.vocalVolume > 0.001f &&
        mix.musicVolume > 0.001f
    ) {
        val overlapBacking = measureOverlapBacking(voice, music, syncOffsetMs)
        val toDb = { v: Float -> 20f * log10(max(1e-5f, v)) }
        val bedAtVocalDb = overlapBacking + toDb(mix.musicVolume)
        val postFxVocalDb = voice.active + toDb(mix.inputGain) + mix.compression * 0.033f + toDb(mix.vocalVolume)
        leadDb = ((postFxVocalDb - bedAtVocalDb).coerceIn(-4f, 7f) * 10f).roundToInt() / 10f
    }
    return CustomMixPreset(
        id = existingId ?: UUID.randomUUID().toString(),
        name = name.trim(),
        leadDb = leadDb,
        fx = mix.extractCustomFx(),
    )
}

/** Persistent store for Custom Adaptive Presets backed by SharedPreferences JSON. */
internal class MixPresetStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadAll(): List<CustomMixPreset> {
        val raw = prefs.getString(KEY_PRESETS, null) ?: return emptyList()
        return runCatching { decodePresets(raw) }.getOrDefault(emptyList())
    }

    fun find(id: String): CustomMixPreset? = loadAll().firstOrNull { it.id == id }

    fun find(selection: StyleSelection): CustomMixPreset? = when (selection) {
        is StyleSelection.Custom -> find(selection.id)
        is StyleSelection.BuiltIn -> null
    }

    fun save(preset: CustomMixPreset): CustomMixPreset {
        val trimmed = preset.name.trim()
        require(trimmed.isNotEmpty()) { "Preset name cannot be empty." }
        val clean = preset.copy(name = trimmed)
        val existing = loadAll()
        val idx = existing.indexOfFirst { it.id == clean.id }
        val next = if (idx >= 0) {
            existing.mapIndexed { i, item -> if (i == idx) clean else item }
        } else {
            existing + clean
        }
        prefs.edit().putString(KEY_PRESETS, encodePresets(next)).apply()
        return clean
    }

    fun delete(id: String) {
        val next = loadAll().filterNot { it.id == id }
        prefs.edit().putString(KEY_PRESETS, encodePresets(next)).apply()
    }

    fun staticPreset(selection: StyleSelection, mode: ListeningMode): MixSettings = when (selection) {
        is StyleSelection.BuiltIn -> selection.style.preset(mode)
        is StyleSelection.Custom -> find(selection.id)?.toStaticMix(mode) ?: VocalStyle.StudioPop.preset(mode)
    }

    companion object {
        private const val PREFS_NAME = "singcomfy_mix_presets"
        private const val KEY_PRESETS = "presets_v1"

        internal fun encodePresets(rows: List<CustomMixPreset>): String {
            val arr = JSONArray()
            for (p in rows) {
                val fx = JSONObject().apply {
                    put("gate", p.fx.gate.toDouble())
                    put("deess", p.fx.deess.toDouble())
                    put("highpass", p.fx.highpass.toDouble())
                    put("mudCut", p.fx.mudCut.toDouble())
                    put("warmth", p.fx.warmth.toDouble())
                    put("clarity", p.fx.clarity.toDouble())
                    put("air", p.fx.air.toDouble())
                    put("saturation", p.fx.saturation.toDouble())
                    put("leveling", p.fx.leveling.toDouble())
                    put("compression", p.fx.compression.toDouble())
                    put("reverbSpace", p.fx.reverbSpace.id)
                    put("reverb", p.fx.reverb.toDouble())
                    put("delayStyle", p.fx.delayStyle.id)
                    put("delay", p.fx.delay.toDouble())
                    put("doubler", p.fx.doubler.toDouble())
                    put("ducking", p.fx.ducking.toDouble())
                    put("pocket", p.fx.pocket.toDouble())
                    put("bass", p.fx.bass.toDouble())
                    put("masterGlue", p.fx.masterGlue.toDouble())
                }
                arr.put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("leadDb", p.leadDb.toDouble())
                        put("fx", fx)
                    },
                )
            }
            return arr.toString()
        }

        internal fun decodePresets(raw: String): List<CustomMixPreset> {
            val arr = JSONArray(raw)
            val result = ArrayList<CustomMixPreset>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: continue
                val name = obj.optString("name", "").takeIf { it.isNotBlank() } ?: continue
                val fxObj = obj.optJSONObject("fx") ?: continue
                val fx = CustomMixFx(
                    gate = fxObj.optDouble("gate", 0.0).toFloat(),
                    deess = fxObj.optDouble("deess", 0.0).toFloat(),
                    highpass = fxObj.optDouble("highpass", 85.0).toFloat(),
                    mudCut = fxObj.optDouble("mudCut", 0.0).toFloat(),
                    warmth = fxObj.optDouble("warmth", 0.0).toFloat(),
                    clarity = fxObj.optDouble("clarity", 0.0).toFloat(),
                    air = fxObj.optDouble("air", 0.0).toFloat(),
                    saturation = fxObj.optDouble("saturation", 0.0).toFloat(),
                    leveling = fxObj.optDouble("leveling", 0.0).toFloat(),
                    compression = fxObj.optDouble("compression", 0.0).toFloat(),
                    reverbSpace = ReverbSpace.fromId(fxObj.optString("reverbSpace", "plate")),
                    reverb = fxObj.optDouble("reverb", 0.0).toFloat(),
                    delayStyle = DelayStyle.fromId(fxObj.optString("delayStyle", "eighth")),
                    delay = fxObj.optDouble("delay", 0.0).toFloat(),
                    doubler = fxObj.optDouble("doubler", 0.0).toFloat(),
                    ducking = fxObj.optDouble("ducking", 0.0).toFloat(),
                    pocket = fxObj.optDouble("pocket", 0.0).toFloat(),
                    bass = fxObj.optDouble("bass", 0.0).toFloat(),
                    masterGlue = fxObj.optDouble("masterGlue", 0.0).toFloat(),
                )
                result += CustomMixPreset(
                    id = id,
                    name = name,
                    leadDb = obj.optDouble("leadDb", 2.0).toFloat(),
                    fx = fx,
                )
            }
            return result
        }
    }
}
