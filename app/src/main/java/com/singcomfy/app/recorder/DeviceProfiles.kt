package com.singcomfy.app.recorder

import android.content.Context
import android.media.*
import android.os.Build
import android.util.AtomicFile
import androidx.compose.runtime.*
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Timing(val ms: Int, val automatic: Boolean = false)
data class Route(val output: String, val mic: String, val key: String)
data class DeviceProfile(
    val route: Route,
    val mode: ListeningMode,
    val name: String = route.output,
    val id: String = UUID.randomUUID().toString(),
    val vocal: Timing? = null,
    val cameras: Map<String, Timing> = emptyMap(),
    val revision: Int = 0,
    val icon: String? = null,
)

data class CaptureSetup(
    val profile: DeviceProfile,
    val camera: String?,
    val changed: Boolean = false,
    val activeRoute: Route = profile.route,
) {
    val picture get() = profile.cameras[camera]
    fun apply(mix: MixSettings) = mix.copy(syncOffsetMs = profile.vocal?.ms ?: 0, audioOffsetMs = picture?.ms ?: 0)
}

internal fun recommendedMode(outputType: Int?) = when (outputType) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
    AudioDeviceInfo.TYPE_BLE_SPEAKER -> ListeningMode.SPEAKERS
    else -> ListeningMode.HEADPHONES
}

internal fun mediaOutput(context: Context): AudioDeviceInfo? {
    val am = context.getSystemService(AudioManager::class.java)
    return if (Build.VERSION.SDK_INT >= 33) runCatching {
        am.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).singleOrNull()
    }.getOrNull() else null
}

private fun AudioDeviceInfo?.description() = when (this?.type) {
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone mic"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Cable · 3.5 mm"
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB · $productName"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth · $productName"
    else -> this?.productName?.toString() ?: "System default"
}

internal fun currentRoute(ctx: Context, mic: AudioDeviceInfo?): Route {
    val am = ctx.getSystemService(AudioManager::class.java)
    val out = mediaOutput(ctx)
    fun AudioDeviceInfo?.identity() = this?.let { "${it.type}/${it.address}/${it.productName}" }.orEmpty()
    val devices = out?.identity() ?: am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.identity() }.sorted().joinToString()
    return Route(out.description(), mic.description(), "$devices|${mic.identity()}|${am.mode}")
}

private fun Timing.json() = JSONObject().put("ms", ms).put("automatic", automatic)
private fun JSONObject.timing() = Timing(getInt("ms"), getBoolean("automatic"))
private fun DeviceProfile.json() = JSONObject().put("name", name).put("mode", mode.name)
    .put("output", route.output).put("mic", route.mic).put("key", route.key)
    .put("icon", icon).put("revision", revision).put("vocal", vocal?.json())
    .put("cameras", JSONObject().also { obj -> cameras.forEach { (key, value) -> obj.put(key, value.json()) } })

private fun JSONObject.profile(id: String): DeviceProfile {
    val cams = getJSONObject("cameras")
    return DeviceProfile(Route(getString("output"), getString("mic"), getString("key")),
        ListeningMode.valueOf(getString("mode")), getString("name"), id, optJSONObject("vocal")?.timing(),
        cams.keys().asSequence().associateWith { cams.getJSONObject(it).timing() }, getInt("revision"), optString("icon").ifBlank { null })
}

internal class Profiles(private val file: AtomicFile) {
    constructor(ctx: Context) : this(AtomicFile(File(ctx.noBackupFilesDir, "recorder-profiles.json")))
    // Session-only hints. A timing edit never writes to disk.
    private val recent = mutableMapOf<String, Pair<Int?, Int?>>()
    fun previous(setup: CaptureSetup) = recent[setup.profile.route.key + "/" + setup.camera]
    fun note(setup: CaptureSetup, voice: Int?, picture: Int?) {
        recent[setup.profile.route.key + "/" + setup.camera] = voice to picture
    }
    private fun read() = if (file.baseFile.exists()) JSONObject(String(file.readFully())) else JSONObject()
    private var data by mutableStateOf(runCatching { read() }.getOrDefault(JSONObject()))
    val all get() = data.optJSONObject("profiles")?.let { rows ->
        rows.keys().asSequence().map { rows.getJSONObject(it).profile(it) }.toList()
    }.orEmpty()
    val selected get() = all.find { it.id == data.optString("selected") }
    val invite get() = !data.optBoolean("dismissed") && all.isEmpty()

    private fun change(edit: (JSONObject) -> Unit): Boolean = synchronized(Profiles::class.java) {
        runCatching {
            val next = read()
            if (next.toString() != data.toString()) {
                data = next
                return false
            }
            edit(next)
            val out = file.startWrite()
            try {
                out.write(next.toString().toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
            data = next
            true
        }.getOrDefault(false)
    }
    fun dismiss() = change { it.put("dismissed", true) }
    fun select(p: DeviceProfile?) = change { it.put("selected", p?.id) }
    fun remove(p: DeviceProfile) = change {
        val rows = it.getJSONObject("profiles")
        check(rows.getJSONObject(p.id).profile(p.id) == p)
        rows.remove(p.id)
        if (it.optString("selected") == p.id) it.remove("selected")
    }
    fun save(p: DeviceProfile) = change {
        require(p.name.isNotBlank())
        val rows = it.optJSONObject("profiles") ?: JSONObject()
        check((rows.optJSONObject(p.id)?.getInt("revision") ?: 0) == p.revision)
        rows.put(p.id, p.copy(revision = p.revision + 1).json())
        it.put("profiles", rows).put("selected", p.id).put("dismissed", true)
    }
}
