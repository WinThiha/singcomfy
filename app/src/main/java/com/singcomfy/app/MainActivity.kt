package com.singcomfy.app

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.singcomfy.app.dsp.FxOwner
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.dsp.SongMemoryStore
import com.singcomfy.app.player.PlaybackService
import com.singcomfy.app.player.PlayerHolder
import com.singcomfy.app.recorder.RecorderOverlay
import com.singcomfy.app.recorder.RecorderSource
import com.singcomfy.app.ui.Bg
import com.singcomfy.app.ui.Dot
import com.singcomfy.app.ui.LibraryScreen
import com.singcomfy.app.ui.MiniPlayer
import com.singcomfy.app.ui.Pink
import com.singcomfy.app.ui.PlayerScreen
import com.singcomfy.app.ui.SingTheme
import com.singcomfy.app.ui.SongbookScreen
import com.singcomfy.app.ui.Surface1
import com.singcomfy.app.ui.WebHolder
import com.singcomfy.app.ui.WebScreen
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class Tab(val label: String, val icon: ImageVector) {
    BROWSER("Sing", Icons.Default.SmartDisplay),
    LIBRARY("Library", Icons.Default.LibraryMusic),
    SONGBOOK("Songbook", Icons.Default.Bookmarks),
}

@UnstableApi
class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_OPEN_LIVE = "com.singcomfy.app.OPEN_LIVE"
        const val ACTION_OPEN_PLAYER = "com.singcomfy.app.OPEN_PLAYER"
        private const val KEY_TAB = "state_tab"
        private const val KEY_PLAYER_OPEN = "state_player_open"
        private const val KEY_LIVE_OPEN = "state_live_open"
        private const val KEY_LAST_OPEN_EVENT = "state_last_open_event"
        private const val KEY_LAST_ERROR_ID = "state_last_error_id"
        private const val KEY_PROCESS_TOKEN = "state_process_token"
        private const val KEY_PENDING_VIEW_INTENT = "state_pending_view_intent"
    }

    private val tab = mutableStateOf(Tab.BROWSER)
    private val playerOpen = mutableStateOf(false)
    private val liveFxOpen = mutableStateOf(false)
    private val recorderRequest = mutableStateOf<Pair<RecorderSource, String>?>(null)
    private var lastHandledOpenEvent = PlayerHolder.openPlayerEvent.value
    private var lastHandledErrorId = PlayerHolder.errorEvent.value?.first ?: 0L
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so always use light status/navigation bar icons.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        FxState.init(this)
        SongMemoryStore.init(this)
        PlayerHolder.get(this)
        if (savedInstanceState != null) {
            savedInstanceState.getString(KEY_TAB)?.let { name ->
                val restoredTab = Tab.entries.firstOrNull { it.name == name }
                tab.value = restoredTab ?: Tab.BROWSER
            }
            playerOpen.value = savedInstanceState.getBoolean(KEY_PLAYER_OPEN, false)
            liveFxOpen.value = FlavorFeature.hasLiveFx && savedInstanceState.getBoolean(KEY_LIVE_OPEN, false)
            lastHandledOpenEvent = savedInstanceState.getLong(KEY_LAST_OPEN_EVENT, lastHandledOpenEvent)
            lastHandledErrorId = savedInstanceState.getLong(KEY_LAST_ERROR_ID, lastHandledErrorId)
            WebHolder.restoreState(savedInstanceState)

            // Only replay a saved pending launch after true process death (no surviving PlayerHolder owner).
            val sameProcess = savedInstanceState.getString(KEY_PROCESS_TOKEN) == PlayerHolder.processToken
            if (!sameProcess) {
                val savedViewIntent = if (Build.VERSION.SDK_INT >= 33) {
                    savedInstanceState.getParcelable(KEY_PENDING_VIEW_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    savedInstanceState.getParcelable(KEY_PENDING_VIEW_INTENT)
                }
                if (savedViewIntent != null) {
                    PlayerHolder.loadViewIntent(this, savedViewIntent)
                }
            }
        }
        setContent { SingTheme { Root() } }
        if (savedInstanceState == null) handleIntent(intent)
        FlavorFeature.startAutoUpdateCheck(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_TAB, tab.value.name)
        outState.putBoolean(KEY_PLAYER_OPEN, playerOpen.value)
        outState.putBoolean(KEY_LIVE_OPEN, liveFxOpen.value)
        outState.putLong(KEY_LAST_OPEN_EVENT, lastHandledOpenEvent)
        outState.putLong(KEY_LAST_ERROR_ID, lastHandledErrorId)
        outState.putString(KEY_PROCESS_TOKEN, PlayerHolder.processToken)
        when (val pending = PlayerHolder.activePendingLaunch) {
            is PlayerHolder.PendingLaunch.ViewUri -> outState.putParcelable(KEY_PENDING_VIEW_INTENT, pending.intent)
            null -> {}
        }
        WebHolder.saveState(this, outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        // Binding a controller keeps the background-playback service (and its notification) alive.
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
    }

    override fun onResume() {
        super.onResume()
        WebHolder.onHostResume()
    }

    override fun onPause() {
        WebHolder.onHostPause()
        super.onPause()
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
        WebHolder.destroyForActivity(this)
        super.onDestroy()
    }

    fun openPlayer() { playerOpen.value = true }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        if (FlavorFeature.hasLiveFx && (intent.action == ACTION_OPEN_LIVE || intent.getStringExtra("tab") == "live")) {
            liveFxOpen.value = true
        }
        if (intent.action == ACTION_OPEN_PLAYER || intent.getBooleanExtra("openPlayer", false)) {
            playerOpen.value = true
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> PlayerHolder.loadViewIntent(this, intent)
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val url = Regex("https?://\\S+").find(text)?.value ?: return
                openLink(url)
            }
        }
    }

    private fun launchRecorder(source: RecorderSource, title: String) {
        if (FlavorFeature.stopLiveFxIfRunning(this)) {
            Toast.makeText(this, "Paused Live FX so backing key & EQ record cleanly", Toast.LENGTH_SHORT).show()
        }
        liveFxOpen.value = false
        recorderRequest.value = source to title
    }

    /** Route any link: direct media -> ExoPlayer, web & YouTube links -> FX-enabled Sing browser. */
    fun openLink(url: String) {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !parsed.isHttps) {
            Toast.makeText(this, "Only secure HTTPS links are supported", Toast.LENGTH_SHORT).show()
            return
        }
        val isDirectMedia = Regex(
            "\\.(mp3|m4a|aac|wav|flac|ogg|opus|mp4|mkv|webm|m3u8|mpd)(\\?.*)?$",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(parsed.encodedPath)
        if (isDirectMedia) {
            PlayerHolder.playUrl(this, parsed.toString())
            playerOpen.value = true
        } else {
            PlayerHolder.cancelPendingLoad()
            PlayerHolder.get(this).pause()
            WebHolder.load(this, parsed.toString())
            tab.value = Tab.BROWSER
            playerOpen.value = false
        }
    }

    @Composable
    private fun Root() {
        val current = tab.value
        val showPlayer = playerOpen.value
        val showLiveFx = FlavorFeature.hasLiveFx && liveFxOpen.value
        val liveOn by FxState.liveRunning.collectAsState()
        val busyText by PlayerHolder.busy.collectAsState()
        val openEvent by PlayerHolder.openPlayerEvent.collectAsState()
        val errEvent by PlayerHolder.errorEvent.collectAsState()
        val isWebFullscreen = WebHolder.customView.value != null
        val webPlaying by WebHolder.mediaPlaying
        val activeRecorder = recorderRequest.value

        LaunchedEffect(current, showPlayer, showLiveFx, activeRecorder) {
            PlayerHolder.playerUiVisible.value = showPlayer || activeRecorder?.first == RecorderSource.LIBRARY
            when {
                showLiveFx -> FxState.setActiveOwner(FxOwner.LIVE)
                showPlayer || activeRecorder?.first == RecorderSource.LIBRARY -> PlayerHolder.activateLocalOwner()
                current == Tab.BROWSER || activeRecorder?.first == RecorderSource.WEB -> WebHolder.activateWebOwner()
            }
        }
        DisposableEffect(Unit) {
            onDispose {
                PlayerHolder.playerUiVisible.value = false
            }
        }

        DisposableEffect(isWebFullscreen, webPlaying, activeRecorder) {
            val keepOn = isWebFullscreen || webPlaying || activeRecorder != null
            if (keepOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        LaunchedEffect(openEvent) {
            if (openEvent > lastHandledOpenEvent) {
                lastHandledOpenEvent = openEvent
                playerOpen.value = true
            }
        }
        LaunchedEffect(errEvent) {
            val e = errEvent ?: return@LaunchedEffect
            if (e.first > lastHandledErrorId) {
                lastHandledErrorId = e.first
                Toast.makeText(this@MainActivity, e.second, Toast.LENGTH_LONG).show()
            }
        }

        BackHandler(enabled = showLiveFx) { liveFxOpen.value = false }
        BackHandler(enabled = showPlayer && !showLiveFx) { playerOpen.value = false }
        val visibleTabs = listOf(Tab.BROWSER, Tab.LIBRARY, Tab.SONGBOOK)
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = Bg,
                bottomBar = {
                    if (!isWebFullscreen) {
                        Column {
                            if (FlavorFeature.hasLiveFx && liveOn) {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(Pink.copy(alpha = 0.22f))
                                        .clickable { liveFxOpen.value = true }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Dot(Pink)
                                    Icon(Icons.Default.GraphicEq, null, tint = Pink, modifier = Modifier.size(16.dp))
                                    Text(
                                        "Live FX is active for other apps",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "Manage",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Pink,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            MiniPlayer(
                                onOpen = { playerOpen.value = true },
                                onRecord = { title -> launchRecorder(RecorderSource.LIBRARY, title) },
                            )
                            NavigationBar(containerColor = Surface1) {
                                visibleTabs.forEach { t ->
                                    NavigationBarItem(
                                        selected = current == t,
                                        onClick = { tab.value = t },
                                        icon = { Icon(t.icon, t.label) },
                                        label = { Text(t.label) },
                                        colors = NavigationBarItemDefaults.colors(indicatorColor = Pink.copy(alpha = 0.22f))
                                    )
                                }
                            }
                        }
                    }
                }
            ) { pad ->
                Box(Modifier.padding(pad).fillMaxSize()) {
                    when (current) {
                        Tab.BROWSER -> WebScreen(
                            hasLiveFx = FlavorFeature.hasLiveFx,
                            onGoLive = { liveFxOpen.value = true },
                            recorderActive = activeRecorder != null,
                            onOpenRecorder = { launchRecorder(RecorderSource.WEB, WebHolder.title.value) },
                        )
                        Tab.LIBRARY -> LibraryScreen(
                            onPlay = { playerOpen.value = true },
                            onRecord = { title -> launchRecorder(RecorderSource.LIBRARY, title) },
                            onOpenLink = ::openLink,
                            hasLiveFx = FlavorFeature.hasLiveFx,
                            onGoLive = { liveFxOpen.value = true },
                        )
                        Tab.SONGBOOK -> SongbookScreen(
                            onOpenWeb = { targetUrl ->
                                PlayerHolder.get(this@MainActivity).pause()
                                WebHolder.load(this@MainActivity, targetUrl)
                                tab.value = Tab.BROWSER
                                playerOpen.value = false
                            },
                            onPlayLocal = { playerOpen.value = true },
                            onRecordLocal = { title -> launchRecorder(RecorderSource.LIBRARY, title) },
                            hasLiveFx = FlavorFeature.hasLiveFx,
                            onGoLive = { liveFxOpen.value = true },
                        )
                    }
                }
            }
            if (showPlayer) {
                PlayerScreen(
                    onClose = { playerOpen.value = false },
                    recorderActive = activeRecorder?.first == RecorderSource.LIBRARY,
                    onOpenRecorder = { title -> launchRecorder(RecorderSource.LIBRARY, title) },
                )
            }
            if (showLiveFx) {
                FlavorFeature.LiveTabContent(onClose = { liveFxOpen.value = false })
            }
            activeRecorder?.let { (source, title) ->
                RecorderOverlay(
                    source = source,
                    songTitle = title,
                    onClose = { recorderRequest.value = null },
                )
            }
            busyText?.let { com.singcomfy.app.ui.BusyOverlay(it) }
            FlavorFeature.UpdateDialogHost(this@MainActivity)
            FlavorFeature.DonateDialogHost()
        }
    }
}
