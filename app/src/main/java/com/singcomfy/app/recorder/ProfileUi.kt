package com.singcomfy.app.recorder

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val SetupMuted = Color(0xFFBAB7C4)
internal val SetupAccent = Color(0xFFFF5599)
private val Control = Color(0xFF292830)
private val ControlShape = RoundedCornerShape(15.dp)

private enum class ProfileIcon(val label: String, val image: ImageVector) {
    Headphones("Headphones", Icons.Rounded.Headphones),
    Earbuds("Earbuds", Icons.Rounded.Earbuds),
    Speaker("Speaker", Icons.Rounded.Speaker),
    Phone("Phone", Icons.Rounded.PhoneAndroid),
    Microphone("Microphone", Icons.Rounded.Mic),
    Home("Home", Icons.Rounded.Home),
    Studio("Studio", Icons.Rounded.GraphicEq),
    Music("Music", Icons.Rounded.MusicNote),
    Heart("Heart", Icons.Rounded.Favorite),
    Star("Star", Icons.Rounded.Star),
}

private fun ListeningMode.symbol() =
    if (this == ListeningMode.HEADPHONES) ProfileIcon.Headphones else ProfileIcon.Speaker

private fun DeviceProfile.symbol() = ProfileIcon.entries.find { it.name == icon } ?: mode.symbol()

@Composable
internal fun ProfileButton(profile: DeviceProfile?, mode: ListeningMode, first: Boolean,
    modifier: Modifier = Modifier, open: () -> Unit) {
    Box(modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = open)
        .semantics {
            contentDescription = "Device profile · " + (profile?.name ?: "No profile selected")
            stateDescription = mode.label + if (first) " · Device setup available" else ""
        }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(44.dp).background(Color(0x55000000), CircleShape)
            .border(1.dp, Color.White.copy(alpha = .24f), CircleShape), contentAlignment = Alignment.Center) {
            Icon((profile?.symbol() ?: mode.symbol()).image, null, tint = Color.White, modifier = Modifier.size(22.dp))
            if (first) Box(Modifier.align(Alignment.TopEnd).offset((-2).dp, 2.dp)
                .size(9.dp).background(SetupAccent, CircleShape).border(1.dp, Control, CircleShape))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SetupSheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF17161D), contentColor = Color.White,
        scrimColor = Color.Black.copy(alpha = .65f), dragHandle = null, content = content)
}

@Composable
internal fun SetupPanel(close: () -> Unit, step: Int = 0, total: Int = 0,
    content: @Composable ColumnScope.() -> Unit) {
    SetupSheet(close) {
        key(step) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (total > 0) "Device setup  ·  $step of $total" else "Recorder",
                        Modifier.weight(1f), color = SetupMuted, style = MaterialTheme.typography.labelLarge)
                    IconButton(close, modifier = Modifier.offset(x = 12.dp)) {
                        Icon(Icons.Rounded.Close, "Close", tint = SetupMuted, modifier = Modifier.size(21.dp))
                    }
                }
                if (total > 0) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    repeat(total) { index ->
                        Box(Modifier.weight(1f).height(3.dp).background(
                            if (index < step) SetupAccent else Color(0xFF393740), CircleShape))
                    }
                }
                content()
            }
        }
    }
}

@Composable
internal fun SetupTitle(title: String, description: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp)
        if (description != null) Text(description, color = SetupMuted, fontSize = 15.sp, lineHeight = 21.sp)
    }
}

@Composable
internal fun SetupActions(label: String, action: () -> Unit, enabled: Boolean = true,
    skipLabel: String = "Skip", skip: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (skip != null) TextButton(skip) { Text(skipLabel, color = SetupMuted) }
        Button(action, enabled = enabled, shape = ControlShape,
            colors = ButtonDefaults.buttonColors(containerColor = SetupAccent, contentColor = Color(0xFF240A17)),
            modifier = Modifier.weight(1f).heightIn(min = 50.dp)) {
            Text(label, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun ModeChoice(mode: ListeningMode, select: (ListeningMode) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Control, ControlShape).padding(4.dp)) {
        ListeningMode.entries.forEach { m ->
            val active = m == mode
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                .background(if (active) Color(0xFF484652) else Color.Transparent)
                .clickable { select(m) }.semantics { selected = active }.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                val tint = if (active) Color.White else SetupMuted
                Icon(m.symbol().image, null, Modifier.size(18.dp), tint = tint)
                Spacer(Modifier.width(6.dp))
                Text(m.label, color = tint, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun SetupDetail(icon: ImageVector, label: String, value: String, edit: ((String) -> Unit)? = null) {
    var editing by remember { mutableStateOf(false) }
    if (editing && edit != null) {
        OutlinedTextField(value, edit, label = { Text(label) }, singleLine = true, shape = ControlShape,
            modifier = Modifier.fillMaxWidth(), trailingIcon = {
                IconButton({ editing = false }) { Icon(Icons.Rounded.Check, "Done") }
            })
    } else {
        val tap = if (edit == null) Modifier else Modifier.clickable { editing = true }
        Row(Modifier.fillMaxWidth().then(tap).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(20.dp), tint = SetupMuted)
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text(value, Modifier.widthIn(max = 145.dp), color = SetupMuted, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (edit != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = SetupMuted)
        }
    }
}

@Composable
internal fun ProfileIdentity(profile: DeviceProfile, update: (DeviceProfile) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val icon = profile.symbol()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        IconButton({ picking = !picking }, Modifier.size(54.dp).background(Control, ControlShape)) {
            Icon(icon.image, "Change profile icon · ${icon.label}", tint = SetupAccent, modifier = Modifier.size(28.dp))
        }
        OutlinedTextField(profile.name, { update(profile.copy(name = it)) }, label = { Text("Profile name") },
            singleLine = true, modifier = Modifier.weight(1f), shape = ControlShape)
    }
    if (picking) {
        ProfileIcon.entries.chunked(5).forEach { icons ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                icons.forEach { choice ->
                    IconButton({
                        update(profile.copy(icon = choice.name))
                        picking = false
                    }, Modifier.background(if (icon == choice) Control else Color.Transparent, CircleShape)) {
                        Icon(choice.image, "Use ${choice.label} icon", tint = if (icon == choice) SetupAccent else Color.White)
                    }
                }
            }
        }
    }
    val presets = if (profile.mode == ListeningMode.SPEAKERS) {
        listOf("Phone speaker" to ProfileIcon.Phone, "Living room" to ProfileIcon.Home, "Studio" to ProfileIcon.Studio)
    } else {
        listOf("Earbuds" to ProfileIcon.Earbuds, "Headphones" to ProfileIcon.Headphones, "Studio" to ProfileIcon.Studio)
    }
    Column {
        Text("Suggested presets", color = SetupMuted, style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { (name, symbol) ->
                FilterChip(profile.name == name && profile.symbol() == symbol,
                    { update(profile.copy(name = name, icon = symbol.name)) }, { Text(name) },
                    leadingIcon = { Icon(symbol.image, null, Modifier.size(16.dp)) })
            }
        }
    }
}

@Composable
internal fun ProfileSelector(store: Profiles, selected: DeviceProfile?, mode: ListeningMode,
    route: Route, camera: String?, open: Boolean, show: (Boolean) -> Unit,
    setMode: (ListeningMode) -> Unit, setup: (DeviceProfile) -> Unit) {
    val rows = store.all
    val first = rows.isEmpty()
    val matches = rows.filter { it.route.key == route.key }
    var removing by remember { mutableStateOf<DeviceProfile?>(null) }
    var error by remember { mutableStateOf(false) }
    var withoutProfile by remember(open, mode) { mutableStateOf(mode) }
    fun create() {
        show(false)
        setup(DeviceProfile(route, mode))
    }
    if (store.invite) {
        Surface(color = Color(0xEE17161D), contentColor = Color.White, shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Get better timing for your recordings", fontWeight = FontWeight.SemiBold)
                Text("Check your mic and camera once, then reuse your timing.",
                    color = SetupMuted, style = MaterialTheme.typography.bodySmall)
                Column {
                    TextButton(::create) { Text("Set up my device", color = SetupAccent) }
                    TextButton({ error = !store.dismiss() }) { Text("Maybe later", color = SetupMuted) }
                }
                if (error) Text("Couldn’t save. Try again.")
            }
        }
    }
    if (open) SetupPanel({ show(false) }) {
        SetupTitle("Device profile", "${route.output} · ${route.mic}")
        if (!first && matches.isEmpty()) Text("New audio setup", color = SetupMuted)
        for (p in rows.sortedByDescending { it in matches }) {
            val available = p in matches
            val active = selected?.id == p.id
            val hint = when {
                !available -> "Reconnect to use"
                active && camera != null && camera !in p.cameras -> "Camera unchecked"
                active -> "Selected"
                selected == null && matches.size == 1 -> "Suggested"
                else -> p.route.mic
            }
            Row(Modifier.fillMaxWidth().background(Control, ControlShape).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(enabled = available) {
                    error = !store.select(p)
                    if (!error) show(false)
                }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(p.symbol().image, null, tint = if (active) SetupAccent else SetupMuted)
                    Column(Modifier.padding(start = 10.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold)
                        Text("${p.mode.label} · $hint", style = MaterialTheme.typography.bodySmall, color = SetupMuted)
                    }
                }
                if (available) IconButton({ show(false); setup(p) }) {
                    Icon(Icons.Rounded.Edit, "Edit & check ${p.name}", Modifier.size(19.dp))
                }
                IconButton({ removing = p }) {
                    Icon(Icons.Rounded.DeleteOutline, "Remove ${p.name}", Modifier.size(19.dp), tint = SetupMuted)
                }
            }
        }
        SetupActions(if (first) "Create your first profile" else "New profile", ::create)
        HorizontalDivider(color = Control)
        Text("No profile", fontWeight = FontWeight.SemiBold)
        ModeChoice(withoutProfile) { withoutProfile = it }
        OutlinedButton({
            error = !store.select(null)
            if (!error) { setMode(withoutProfile); show(false) }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = ControlShape) {
            Text("Use without a profile", color = Color.White)
        }
        if (error) Text("Couldn’t save. Try again.")
    }
    removing?.let { p ->
        AlertDialog({ removing = null }, title = { Text("Remove ${p.name}?") },
            confirmButton = { TextButton({ error = !store.remove(p); removing = null }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } })
    }
}

internal class ReviewTiming(val setup: CaptureSetup, val previous: Pair<Int?, Int?>?) {
    var base by mutableStateOf(setup.profile)
    var voice by mutableStateOf<Int?>(null)
    var picture by mutableStateOf<Int?>(null)
    var dismissed by mutableStateOf(false)
    fun proposed(mix: MixSettings): DeviceProfile {
        val camera = setup.camera
        val v = voice?.takeIf { it == mix.syncOffsetMs && it != (base.vocal?.ms ?: 0) }
        val a = picture?.takeIf { it == mix.audioOffsetMs && it != (base.cameras[camera]?.ms ?: 0) }
        return base.copy(vocal = v?.let { Timing(it) } ?: base.vocal,
            cameras = if (a != null && camera != null) base.cameras + (camera to Timing(a)) else base.cameras)
    }
}

@Composable
internal fun RememberTiming(state: ReviewTiming, mix: MixSettings, store: Profiles) {
    val p = state.base
    val camera = state.setup.camera
    val next = state.proposed(mix)
    val stale = p.revision > 0 && p !in store.all
    val create = stale || p.revision == 0
    val action = if (create) "Create profile" else "Update profile"
    var confirm by remember { mutableStateOf(false) }
    var identity by remember(p, confirm) { mutableStateOf(p) }
    var failed by remember { mutableStateOf(false) }
    Text(if (p.revision == 0) "No profile" else p.name, fontWeight = FontWeight.Bold)
    if (state.setup.changed) {
        Text("Audio device changed. Run a fresh check in Recorder before saving timing.")
        return
    }
    if (next == p) return
    val values = next.vocal?.ms to next.cameras[camera]?.ms
    val repeated = state.previous == values
    LaunchedEffect(state, values) {
        kotlinx.coroutines.delay(600)
        store.note(state.setup, values.first, values.second)
    }
    if (repeated && !state.dismissed) Text("You’ve used this adjustment before. Consider checking your setup again.")
    if (!state.dismissed) Text(if (create) "Keep this timing for next time?" else "Remember these timing changes for ${p.name}?")
    Row {
        Button({ confirm = true }) { Text(action) }
        if (!state.dismissed) TextButton({ state.dismissed = true }) { Text("This take only") }
    }
    if (confirm) SetupPanel({ confirm = false }) {
        Text(action, style = MaterialTheme.typography.titleLarge)
        if (stale) Text("The original profile changed. Save a separate copy.")
        if (create) ProfileIdentity(identity) { identity = it }
        else Text(p.name)
        if (next.vocal != p.vocal) Text("Vocal sync  ${p.vocal?.ms ?: 0} → ${next.vocal?.ms} ms")
        if (next.cameras != p.cameras) Text("Audio/video sync  ${p.cameras[camera]?.ms ?: 0} → ${next.cameras[camera]?.ms} ms")
        if (failed) Text("Couldn’t save. Your take is safe. Try again.")
        Button({
            val value = if (stale) next.copy(id = java.util.UUID.randomUUID().toString(), revision = 0) else next
            failed = !store.save(value.copy(name = identity.name.trim(), icon = identity.icon))
            if (!failed) {
                state.base = store.selected!!
                state.voice = null
                state.picture = null
                confirm = false
            }
        }, enabled = identity.name.isNotBlank()) { Text(if (failed) "Retry" else "Save profile") }
        TextButton({ confirm = false }) { Text("Cancel") }
    }
}
