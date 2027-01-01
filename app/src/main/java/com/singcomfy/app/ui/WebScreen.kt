package com.singcomfy.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.singcomfy.app.BuildConfig
import com.singcomfy.app.FlavorFeature
import com.singcomfy.app.dsp.FxOwner
import com.singcomfy.app.dsp.FxParams
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.dsp.SongMemoryStore
import com.singcomfy.app.net.SecureLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keeps one WebView alive across tab switches within an Activity lifetime and bridges Web Audio DSP. */
object WebHolder {
    private const val KEY_WEB_STATE = "web_state"
    private const val KEY_WEB_URL = "web_url"
    private const val WORKLET_PATH = "/__singcomfy_worklet_v1.js"
    const val HOME = "https://m.youtube.com"

    private var web: WebView? = null
    private var wrapper: MutableContextWrapper? = null
    private var ownerActivity: WeakReference<Activity>? = null
    private var savedWebState: Bundle? = null
    private var appContext: Context? = null
    private var workletBytes: ByteArray? = null
    private var bridgeJs: String? = null
    private val bridge = BrowserPort()
    private var document = 0L
    private var resumed = false
    private var pageVisible = true
    private val hostPaused get() = !resumed || !pageVisible
    private var videoFocus = false
    private var videoFill = false
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var pending: String? = null
    private var observingFx = false
    private var activeVideoKey: String? = null
    private var lastSavedSeq = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val clearHintRunnable = Runnable { restoredHint.value = null }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val url = mutableStateOf("")
    val title = mutableStateOf("")
    val progress = mutableStateOf(100)
    val canGoBack = mutableStateOf(false)
    val customView = mutableStateOf<View?>(null)
    val crashed = mutableStateOf(false)
    val mediaPlaying = mutableStateOf(false)
    val hasMedia = mutableStateOf(false)
    val currentTimeSec = mutableStateOf(0.0)
    val durationSec = mutableStateOf(0.0)
    val dspMode = mutableStateOf("idle")
    val loopASec = mutableStateOf<Double?>(null)
    val loopBSec = mutableStateOf<Double?>(null)
    val restoredHint = mutableStateOf<String?>(null)
    val currentVideoKey = mutableStateOf<String?>(null)
    val recordVideoRect = mutableStateOf<android.graphics.RectF?>(null)
    @Volatile var recordAudioTap: ((sampleRate: Int, pcm16: ShortArray, firstFrameMs: Double) -> Unit)? = null

    fun currentWebView(): WebView? = web

    fun setRecordTap(active: Boolean) {
        val js = "window.__singcomfyApi && window.__singcomfyApi.setRecordTap($active);"
        pushMessageOrEval(JSONObject().put("type", "recordTap").put("active", active), js)
        if (!active) recordVideoRect.value = null
    }

    fun setVideoFocus(active: Boolean, fill: Boolean) {
        videoFocus = active
        videoFill = fill
        val js = "window.__singcomfyApi && window.__singcomfyApi.setVideoFocus($active, $fill);"
        pushMessageOrEval(JSONObject().put("type", "videoFocus").put("active", active).put("fill", fill), js)
    }

    fun togglePlay() {
        val js = "window.__singcomfyApi && window.__singcomfyApi.togglePlay();"
        pushMessageOrEval(JSONObject().put("type", "togglePlay"), js)
    }

    fun pauseAll() {
        val js = "window.__singcomfyApi && window.__singcomfyApi.pauseAll();"
        pushMessageOrEval(JSONObject().put("type", "pauseAll"), js)
    }

    private tailrec fun findActivity(c: Context): Activity? = when (c) {
        is Activity -> c
        is ContextWrapper -> findActivity(c.baseContext)
        else -> null
    }

    private fun ensureAssetsAndObserver(context: Context) {
        val appCtx = appContext ?: context.applicationContext.also {
            appContext = it
            SongMemoryStore.init(it)
            workletBytes = runCatching { it.assets.open("web_dsp_worklet.js").use { s -> s.readBytes() } }
                .getOrElse { ByteArray(0) }
            bridgeJs = runCatching { it.assets.open("web_dsp_bridge.js").bufferedReader().use { r -> r.readText() } }
                .getOrNull()
        }
        if (!observingFx) {
            observingFx = true
            scope.launch {
                FxState.changes.collect { change ->
                    val fx = change.params
                    if (!change.isRestore && change.seq != lastSavedSeq && change.owner == FxOwner.WEB) {
                        lastSavedSeq = change.seq
                        activeVideoKey?.let { key ->
                            SongMemoryStore.saveMemory(appCtx, key, fx)
                        }
                    }
                    pushFxToWeb(fx)
                }
            }
        }
    }

    fun activateWebOwner() {
        val prev = FxState.setActiveOwner(FxOwner.WEB)
        if (prev != FxOwner.WEB) {
            activeVideoKey?.let { applySavedMemory(it) }
        }
    }

    fun saveState(activity: Activity, outState: Bundle) {
        outState.putString(KEY_WEB_URL, url.value)
        val activeWeb = if (ownerActivity?.get() === activity) web else null
        if (activeWeb != null) {
            val b = Bundle()
            activeWeb.saveState(b)
            outState.putBundle(KEY_WEB_STATE, b)
        } else {
            savedWebState?.let { pendingBundle ->
                outState.putBundle(KEY_WEB_STATE, Bundle(pendingBundle))
            }
        }
    }

    fun restoreState(savedInstanceState: Bundle?) {
        savedInstanceState ?: return
        savedWebState = savedInstanceState.getBundle(KEY_WEB_STATE)
        savedInstanceState.getString(KEY_WEB_URL)?.takeIf { it.isNotBlank() && isHttpsUrl(it) }?.let {
            url.value = it
            handleUrlChanged(it)
        }
    }

    private fun isHttpsUrl(u: String): Boolean = SecureLinks.parse(u) != null

    private fun handleUrlChanged(newUrl: String, forceRestore: Boolean = false) {
        if (!isHttpsUrl(newUrl)) return
        val newKey = SongMemoryStore.extractVideoKey(newUrl)
        val changed = newKey != activeVideoKey
        if (!changed && !forceRestore) return
        activeVideoKey = newKey
        currentVideoKey.value = newKey
        if (changed) {
            loopASec.value = null
            loopBSec.value = null
            pushLoopToWeb(null, null)
            mainHandler.removeCallbacks(clearHintRunnable)
            restoredHint.value = null
        }
        if (newKey != null) applySavedMemory(newKey)
    }

    private fun applySavedMemory(key: String) {
        if (FxState.activeOwner != FxOwner.WEB) return
        val ctx = appContext ?: return
        val mem = SongMemoryStore.getMemory(ctx, key) ?: return
        val cur = FxState.current
        if (abs(cur.pitchSemitones - mem.pitchSemitones) > 0.01f ||
            abs(cur.tempo - mem.tempo) > 0.01f ||
            abs(cur.vocalRemoval - mem.vocalRemoval) > 0.01f
        ) {
            FxState.restore {
                it.copy(
                    pitchSemitones = mem.pitchSemitones,
                    tempo = mem.tempo,
                    vocalRemoval = mem.vocalRemoval,
                )
            }
            val desc = buildList {
                if (abs(mem.pitchSemitones) >= 0.01f) add("key ${formatSemis(mem.pitchSemitones)}")
                if (mem.vocalRemoval >= 0.05f) add("vocal ${(mem.vocalRemoval * 100).roundToInt()}%")
                if (abs(mem.tempo - 1f) >= 0.02f) add("speed ${(mem.tempo * 100).roundToInt()}%")
            }.joinToString(" · ")
            if (desc.isNotEmpty()) {
                mainHandler.removeCallbacks(clearHintRunnable)
                restoredHint.value = "Restored $desc"
                mainHandler.postDelayed(clearHintRunnable, 4000)
            }
        }
    }

    private fun fxJson(fx: FxParams): JSONObject {
        val eqArr = JSONArray()
        fx.eqGains.forEach { eqArr.put(it.toDouble()) }
        return JSONObject()
            .put("pitchSemitones", fx.pitchSemitones.toDouble())
            .put("tempo", fx.tempo.toDouble())
            .put("vocalRemoval", fx.vocalRemoval.toDouble())
            .put("eqEnabled", fx.eqEnabled)
            .put("eqGains", eqArr)
            .put("gainDb", fx.gainDb.toDouble())
            .put("balance", fx.balance.toDouble())
            .put("bypass", false)
    }

    private fun pushMessageOrEval(payload: JSONObject, fallbackJs: String) {
        val view = web ?: return
        if (bridge.send(view, payload.toString())) return
        val page = document
        mainHandler.post {
            if (web === view && document == page && SecureLinks.parse(view.url) != null) {
                view.evaluateJavascript(fallbackJs, null)
            }
        }
    }

    private fun resetDocument() {
        document++
        bridge.close()
        mediaPlaying.value = false
        hasMedia.value = false
        currentTimeSec.value = 0.0
        durationSec.value = 0.0
        dspMode.value = "idle"
        recordVideoRect.value = null
    }

    private fun receive(view: WebView, raw: String) {
        if (web !== view || hostPaused) return
        val tap = recordAudioTap
        when (val message = BrowserMessage.parse(raw, recording = tap != null)) {
            is BrowserMessage.Audio -> tap?.invoke(message.rate, message.samples, message.firstFrameMs)
            is BrowserMessage.Crop -> recordVideoRect.value =
                android.graphics.RectF(message.x, message.y, message.right, message.bottom)
            BrowserMessage.ClearCrop -> recordVideoRect.value = null
            is BrowserMessage.Playback -> {
                // Only the browser may supply the navigation or bookmark identity.
                view.url?.takeIf { it != url.value && isHttpsUrl(it) }?.let {
                    url.value = it
                    handleUrlChanged(it)
                }
                if (!mediaPlaying.value && message.playing) activateWebOwner()
                mediaPlaying.value = message.playing
                hasMedia.value = message.hasMedia
                currentTimeSec.value = message.current
                durationSec.value = message.duration
                dspMode.value = message.mode
                canGoBack.value = view.canGoBack()
            }
            null -> Unit
        }
    }

    private fun attachBridge(view: WebView, pageUrl: String) {
        if (view !== web || !isHttpsUrl(pageUrl)) return
        val page = document
        // Also covers WebViews without document-start injection. The script is idempotent.
        view.evaluateJavascript(bridgeJs ?: return) {
            if (page != document || view !== web) return@evaluateJavascript
            if (!bridge.connect(view, pageUrl) { receive(view, it) }) return@evaluateJavascript
            pushFxToWeb()
            pushLoopToWeb(loopASec.value, loopBSec.value)
            updateVisibility()
            if (!hostPaused && recordAudioTap != null) setRecordTap(true)
            if (videoFocus) setVideoFocus(true, videoFill)
        }
    }

    private fun pushFxToWeb(fx: FxParams = FxState.current) {
        val cfg = fxJson(fx)
        val payload = JSONObject().put("type", "fx").put("cfg", cfg)
        val js = "window.__singcomfyApi && window.__singcomfyApi.applyFx($cfg);"
        pushMessageOrEval(payload, js)
    }

    private fun pushLoopToWeb(a: Double?, b: Double?) {
        val payload = JSONObject().put("type", "loop").put("a", a ?: JSONObject.NULL).put("b", b ?: JSONObject.NULL)
        val aJs = a?.toString() ?: "null"
        val bJs = b?.toString() ?: "null"
        val js = "window.__singcomfyApi && window.__singcomfyApi.setLoop($aJs, $bJs);"
        pushMessageOrEval(payload, js)
    }

    fun setLoopA(sec: Double = currentTimeSec.value) {
        loopASec.value = sec.coerceAtLeast(0.0)
        loopBSec.value = null
        pushLoopToWeb(loopASec.value, null)
    }

    fun setLoopB(sec: Double = currentTimeSec.value) {
        val a = loopASec.value ?: return
        if (sec > a + 0.25) {
            loopBSec.value = sec
            pushLoopToWeb(a, sec)
            val js = "window.__singcomfyApi && window.__singcomfyApi.seekTo($a);"
            pushMessageOrEval(JSONObject().put("type", "seek").put("sec", a), js)
        }
    }

    fun clearLoop() {
        loopASec.value = null
        loopBSec.value = null
        pushLoopToWeb(null, null)
    }

    fun dismissRestoredHint() {
        mainHandler.removeCallbacks(clearHintRunnable)
        restoredHint.value = null
    }

    private fun updateVisibility() {
        val paused = hostPaused
        if (paused) mediaPlaying.value = false
        pushMessageOrEval(
            JSONObject().put("type", "hostPaused").put("paused", paused),
            "window.__singcomfyApi && window.__singcomfyApi.setHostPaused($paused);",
        )
    }

    fun setPageVisible(visible: Boolean) {
        if (pageVisible == visible) return
        pageVisible = visible
        updateVisibility()
    }

    fun onHostPause() {
        resumed = false
        updateVisibility()
        runCatching { CookieManager.getInstance().flush() }
        runCatching { web?.onPause() }
    }

    fun onHostResume() {
        resumed = true
        runCatching { web?.onResume() }
        updateVisibility()
    }

    @Suppress("DEPRECATION")
    private fun restrictAccess(settings: WebSettings) {
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.allowFileAccessFromFileURLs = false
        settings.allowUniversalAccessFromFileURLs = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun get(context: Context): WebView {
        ensureAssetsAndObserver(context)
        val act = findActivity(context)
        web?.let { w ->
            wrapper?.baseContext = act ?: context
            if (act != null) ownerActivity = WeakReference(act)
            return w
        }
        ownerActivity = act?.let { WeakReference(it) }
        val wr = MutableContextWrapper(act ?: context)
        wrapper = wr
        resetDocument()

        val w = WebView(wr).apply {
            val webView = this
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Bg.toArgb())

            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webView, true)
            }

            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.setSupportZoom(false)
            restrictAccess(settings)
            settings.setSupportMultipleWindows(true)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, true)
            }

            val script = bridgeJs
            if (script != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                // Open browsing requires dynamic hosts. The bootstrap returns immediately for
                // subframes and non-HTTPS pages. It exposes no native object or messaging port.
                WebViewCompat.addDocumentStartJavaScript(this, script, setOf("*"))
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.isForMainFrame && !isHttpsUrl(request.url.toString())) {
                        return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
                            "Only secure HTTPS pages are supported.".byteInputStream())
                    }
                    if (!request.isForMainFrame && request.method.equals("GET", ignoreCase = true) &&
                        request.url.scheme.equals("https", ignoreCase = true) &&
                        request.url.path == WORKLET_PATH
                    ) {
                        val bytes = workletBytes ?: return null
                        return WebResourceResponse(
                            "application/javascript",
                            "UTF-8",
                            200,
                            "OK",
                            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                            ByteArrayInputStream(bytes),
                        )
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme?.lowercase()
                    val isHttps = isHttpsUrl(request.url.toString())
                    if (!isHttps && request.isForMainFrame && scheme == "http") {
                        Toast.makeText(view.context.applicationContext, "Only secure HTTPS links are supported", Toast.LENGTH_SHORT).show()
                    }
                    return !isHttps // Silently swallow intent://, vnd.youtube:, market:, etc.
                }

                override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
                    if (view !== web) return
                    resetDocument()
                    val parsed = SecureLinks.parse(u)
                    if (parsed == null) {
                        view.stopLoading()
                        return
                    }
                    WebHolder.title.value = parsed.host
                    WebHolder.canGoBack.value = view.canGoBack()
                    WebHolder.url.value = u
                    handleUrlChanged(u)
                }

                override fun doUpdateVisitedHistory(view: WebView, u: String, isReload: Boolean) {
                    if (view !== web) return
                    WebHolder.canGoBack.value = view.canGoBack()
                    if (isHttpsUrl(u)) {
                        WebHolder.url.value = u
                        handleUrlChanged(u)
                    }
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    attachBridge(view, url)
                }

                override fun onPageFinished(view: WebView, u: String) {
                    if (view !== web) return
                    WebHolder.canGoBack.value = view.canGoBack()
                    attachBridge(view, u)
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (view === web) {
                        resetDocument()
                        customView.value = null
                        customCallback = null
                        (view.parent as? ViewGroup)?.removeView(view)
                        runCatching { view.destroy() }
                        web = null
                        wrapper = null
                        crashed.value = true
                    }
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    WebHolder.progress.value = newProgress
                }

                override fun onReceivedTitle(view: WebView, pageTitle: String?) {
                    if (view !== web || SecureLinks.parse(view.url) == null) return
                    val cleaned = pageTitle?.take(512)?.let { SongMemoryStore.cleanTitle(it) }
                    if (!cleaned.isNullOrBlank()) WebHolder.title.value = cleaned
                }

                override fun onCreateWindow(
                    view: WebView,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    if (!isUserGesture || view !== web || hostPaused) return false
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val page = document
                    val temp = WebView(view.context)
                    restrictAccess(temp.settings)
                    temp.settings.blockNetworkLoads = true
                    val dispose = Runnable { temp.destroy() }
                    mainHandler.postDelayed(dispose, 5000)
                    temp.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                            val target = SecureLinks.parse(req.url.toString())
                            if (target != null && req.isForMainFrame && page == document && view === web && !hostPaused) {
                                view.loadUrl(target.toString())
                            }
                            mainHandler.removeCallbacks(dispose)
                            mainHandler.post(dispose)
                            return true
                        }
                    }
                    transport.webView = temp
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    customCallback = callback
                    customView.value = view
                }

                override fun onHideCustomView() {
                    customView.value = null
                    customCallback = null
                }
            }

            val nextPending = pending
            val stateToRestore = savedWebState
            pending = null
            savedWebState = null
            val restored = stateToRestore?.let { restoreState(it) }
            val fallbackUrl = WebHolder.url.value.takeIf { isHttpsUrl(it) } ?: HOME
            when {
                nextPending != null -> loadUrl(nextPending)
                restored == null -> loadUrl(fallbackUrl)
            }
        }
        crashed.value = false
        web = w
        return w
    }

    fun load(context: Context, u: String) {
        ensureAssetsAndObserver(context)
        val target = SecureLinks.parse(u)?.toString()
        if (target == null) {
            Toast.makeText(context.applicationContext, "Only secure HTTPS links are supported", Toast.LENGTH_SHORT).show()
            return
        }
        crashed.value = false
        val switchedOwner = FxState.setActiveOwner(FxOwner.WEB) != FxOwner.WEB
        val w = web
        if (w == null) pending = target else w.loadUrl(target)
        url.value = target
        handleUrlChanged(target, forceRestore = switchedOwner)
    }

    fun reloadAfterCrash(context: Context) {
        crashed.value = false
        savedWebState = null
        pending = url.value.takeIf { isHttpsUrl(it) } ?: HOME
        get(context)
    }

    fun exitFullscreen() {
        customCallback?.onCustomViewHidden()
        customView.value = null
        customCallback = null
    }

    fun destroyForActivity(activity: Activity) {
        if (ownerActivity?.get() !== activity) return
        ownerActivity = null
        resetDocument()
        exitFullscreen()
        val w = web
        web = null
        wrapper = null
        if (w != null) {
            (w.parent as? ViewGroup)?.removeView(w)
            runCatching { w.stopLoading() }
            runCatching { w.onPause() }
            runCatching { w.webChromeClient = null }
            runCatching { w.webViewClient = WebViewClient() }
            runCatching { w.destroy() }
        }
    }
}

private fun fmtSec(sec: Double): String {
    val s = sec.toInt().coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebScreen(
    recorderActive: Boolean = false,
    onOpenRecorder: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val focus = LocalFocusManager.current
    val isCrashed by WebHolder.crashed
    val currentUrl by WebHolder.url
    val hasPage = currentUrl.isNotBlank()
    val web = if (!isCrashed && hasPage) WebHolder.get(ctx) else null
    val pageTitle by WebHolder.title
    val progress by WebHolder.progress
    val canGoBack by WebHolder.canGoBack
    val custom by WebHolder.customView
    val dspMode by WebHolder.dspMode
    val hasMedia by WebHolder.hasMedia
    val curTime by WebHolder.currentTimeSec
    val loopA by WebHolder.loopASec
    val loopB by WebHolder.loopBSec
    val restoredHint by WebHolder.restoredHint
    val activeVideoKey by WebHolder.currentVideoKey
    val fx by FxState.params.collectAsState()
    val bookmarks by SongMemoryStore.bookmarks.collectAsState()

    var showSearchSheet by remember { mutableStateOf(false) }
    var showFxSheet by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var fsControlsExpanded by remember { mutableStateOf(false) }

    val isBookmarked = remember(currentUrl, bookmarks) {
        SongMemoryStore.isBookmarked(ctx, currentUrl)
    }

    val isFullscreen = custom != null
    DisposableEffect(isFullscreen, activity) {
        if (activity != null) {
            val ctl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            if (isFullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctl.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ctl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (activity != null && isFullscreen) {
                val ctl = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                ctl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler(enabled = showFxSheet || showSearchSheet || custom != null || canGoBack || web?.canGoBack() == true) {
        when {
            showFxSheet -> showFxSheet = false
            showSearchSheet -> showSearchSheet = false
            custom != null -> WebHolder.exitFullscreen()
            web?.canGoBack() == true -> web.goBack()
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (custom != null) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(
                    factory = { (custom!!.parent as? ViewGroup)?.removeView(custom); custom!! },
                    modifier = Modifier.fillMaxSize(),
                )
                // Compact floating key overlay in landscape fullscreen.
                Surface(
                    color = Color(0xCC1A1526),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 14.dp, end = 14.dp)
                        .border(1.dp, Pink.copy(alpha = 0.45f), RoundedCornerShape(20.dp)),
                ) {
                    if (!fsControlsExpanded) {
                        Row(
                            Modifier
                                .clickable { fsControlsExpanded = true }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Dot(if (abs(fx.pitchSemitones) > 0.01f || fx.vocalRemoval > 0.05f) Pink else Color.Gray)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "KEY ${formatSemis(fx.pitchSemitones)}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                            )
                        }
                    } else {
                        Row(
                            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { FxState.update { it.copy(pitchSemitones = (it.pitchSemitones - 1f).coerceAtLeast(-12f)) } },
                                modifier = Modifier.size(34.dp),
                            ) { Icon(Icons.Default.Remove, "Key down", tint = Color.White, modifier = Modifier.size(18.dp)) }
                            Text(
                                formatSemis(fx.pitchSemitones),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Black,
                                color = if (abs(fx.pitchSemitones) > 0.01f) Pink else Color.White,
                                modifier = Modifier
                                    .clickable { FxState.update { it.copy(pitchSemitones = 0f) } }
                                    .padding(horizontal = 6.dp),
                            )
                            IconButton(
                                onClick = { FxState.update { it.copy(pitchSemitones = (it.pitchSemitones + 1f).coerceAtMost(12f)) } },
                                modifier = Modifier.size(34.dp),
                            ) { Icon(Icons.Default.Add, "Key up", tint = Color.White, modifier = Modifier.size(18.dp)) }
                            TextButton(
                                onClick = { FxState.update { it.copy(vocalRemoval = if (it.vocalRemoval > 0.05f) 0f else 0.85f) } },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text(
                                    "Vocal",
                                    fontSize = 12.sp,
                                    color = if (fx.vocalRemoval > 0.05f) Pink else Color.White,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            TextButton(
                                onClick = { showFxSheet = true },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text("FX", fontSize = 12.sp, color = Gold, fontWeight = FontWeight.Bold)
                            }
                            IconButton(
                                onClick = { fsControlsExpanded = false },
                                modifier = Modifier.size(32.dp),
                            ) { Icon(Icons.Default.Close, "Collapse", tint = Color.White, modifier = Modifier.size(16.dp)) }
                        }
                    }
                }
            }
        } else if (hasPage || isCrashed) {
            Column(Modifier.fillMaxSize().background(Bg)) {
                // Slim 48 dp top app bar
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .background(Surface1)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { if (web?.canGoBack() == true) web.goBack() },
                        enabled = canGoBack,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = if (canGoBack) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        )
                    }

                    Row(
                        Modifier
                            .weight(1f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Surface2)
                            .clickable { showSearchSheet = true }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = pageTitle.ifBlank { "Search songs or paste link" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Spacer(Modifier.width(6.dp))
                    RecordPillButton(
                        onClick = onOpenRecorder,
                        label = "Rec",
                        compact = true,
                    )
                    Spacer(Modifier.width(2.dp))

                    IconButton(
                        onClick = {
                            val added = SongMemoryStore.toggleBookmark(ctx, currentUrl, pageTitle)
                            Toast.makeText(
                                ctx,
                                if (added) "Saved to Songs" else "Removed from Saved Songs",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            if (isBookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                            contentDescription = "Bookmark song",
                            tint = if (isBookmarked) Gold else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Reload page") },
                                onClick = {
                                    showMenu = false
                                    if (isCrashed || web == null) WebHolder.reloadAfterCrash(ctx) else web.reload()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("YouTube Home") },
                                onClick = {
                                    showMenu = false
                                    WebHolder.load(ctx, WebHolder.HOME)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Saved songs (${bookmarks.size})") },
                                onClick = {
                                    showMenu = false
                                    showSearchSheet = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Share link") },
                                onClick = {
                                    showMenu = false
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, currentUrl)
                                    }
                                    runCatching { ctx.startActivity(Intent.createChooser(share, "Share link")) }
                                },
                            )
                            HorizontalDivider()
                            FlavorFeature.DonateMenuItem(onCloseMenu = { showMenu = false })
                            DropdownMenuItem(
                                text = { Text("About SingComfy") },
                                onClick = {
                                    showMenu = false
                                    showAbout = true
                                },
                            )
                        }
                    }
                }

                if (!isCrashed && progress < 100) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        color = Pink,
                        trackColor = Surface1,
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                    )
                }

                // Full-bleed WebView
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (isCrashed || web == null) {
                        Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text("The web page stopped unexpectedly.", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(12.dp))
                            Button(onClick = { WebHolder.reloadAfterCrash(ctx) }) { Text("Reload") }
                        }
                    } else if (!recorderActive) {
                        AndroidView(
                            factory = { (web.parent as? ViewGroup)?.removeView(web); web },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    // Transient pill for restored per-song key memory or unsupported cross-origin audio
                    val infoPillText = when {
                        restoredHint != null -> restoredHint
                        dspMode == "cors_unsupported" -> "This stream blocks browser audio FX"
                        dspMode == "unsupported" -> "Web audio effects unsupported on this device"
                        else -> null
                    }
                    if (infoPillText != null) {
                        Surface(
                            color = Color(0xE6241D35),
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 10.dp)
                                .border(1.dp, Pink.copy(alpha = 0.4f), RoundedCornerShape(20.dp)),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(infoPillText, fontSize = 12.sp, color = Color.White)
                                if (restoredHint != null) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Reset",
                                        fontSize = 12.sp,
                                        color = Pink,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.clickable {
                                            FxState.update { it.copy(pitchSemitones = 0f, tempo = 1f, vocalRemoval = 0f) }
                                            WebHolder.dismissRestoredHint()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Docked compact Karaoke Controls Bar
                val dotColor = when {
                    dspMode == "loading" -> Gold
                    dspMode == "worklet" || dspMode == "fallback" || dspMode == "web_basic" -> Pink
                    else -> Color.Gray
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Surface1)
                        .border(0.5.dp, Color(0x22FFFFFF))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Dot(dotColor)
                    Spacer(Modifier.width(8.dp))

                    FilledTonalIconButton(
                        onClick = { FxState.update { it.copy(pitchSemitones = (it.pitchSemitones - 1f).coerceAtLeast(-12f)) } },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Surface2),
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(Icons.Default.Remove, "Key down", modifier = Modifier.size(18.dp))
                    }

                    Box(
                        Modifier
                            .padding(horizontal = 6.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (abs(fx.pitchSemitones) > 0.01f) Pink.copy(alpha = 0.2f) else Surface2)
                            .clickable { showFxSheet = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            "KEY ${formatSemis(fx.pitchSemitones)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (abs(fx.pitchSemitones) > 0.01f) Pink else MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    FilledTonalIconButton(
                        onClick = { FxState.update { it.copy(pitchSemitones = (it.pitchSemitones + 1f).coerceAtMost(12f)) } },
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Surface2),
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(Icons.Default.Add, "Key up", modifier = Modifier.size(18.dp))
                    }

                    Spacer(Modifier.width(8.dp))
                    val vocalActive = fx.vocalRemoval > 0.05f
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (vocalActive) Pink.copy(alpha = 0.22f) else Surface2)
                            .clickable {
                                FxState.update { it.copy(vocalRemoval = if (it.vocalRemoval > 0.05f) 0f else 0.85f) }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            if (vocalActive) "Vocal ${(fx.vocalRemoval * 100).roundToInt()}%" else "Vocal",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (vocalActive) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    Row(
                        Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Pink.copy(alpha = 0.18f))
                            .clickable { showFxSheet = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = null, tint = Pink, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("FX", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Pink)
                    }
                }
            }
        }

        // Fullscreen Search & Songbook Overlay (also serves as the offline start screen before any page loads)
        if (((!hasPage && !isCrashed) || showSearchSheet) && custom == null) {
            SearchSongbookOverlay(
                initialText = "",
                bookmarks = bookmarks,
                showBack = hasPage,
                autoFocus = showSearchSheet,
                onDismiss = {
                    focus.clearFocus()
                    showSearchSheet = false
                },
                onNavigate = { targetUrl ->
                    focus.clearFocus()
                    showSearchSheet = false
                    WebHolder.load(ctx, targetUrl)
                },
                onRemoveBookmark = { targetUrl ->
                    SongMemoryStore.removeBookmark(ctx, targetUrl)
                },
                onShowAbout = { showAbout = true },
            )
        }
    }

    // FX Studio Modal Bottom Sheet
    if (showFxSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val dspBadge = when {
            dspMode == "worklet" -> "Web Audio Worklet active"
            dspMode == "fallback" -> "Web Audio compat engine active"
            dspMode == "cors_unsupported" -> "External stream blocks Web Audio"
            hasMedia -> "Web Audio ready"
            else -> "Play a video to engage audio FX"
        }
        ModalBottomSheet(
            onDismissRequest = { showFxSheet = false },
            sheetState = sheetState,
            containerColor = Surface1,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            pageTitle.ifBlank { "Browser Audio FX" },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            dspBadge + if (activeVideoKey != null) " · Key auto-saved" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Pill("KEY ${formatSemis(fx.pitchSemitones)}")
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Repeat, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    AssistChip(
                        onClick = { WebHolder.setLoopA(curTime) },
                        enabled = hasMedia,
                        label = { Text(loopA?.let { "A ${fmtSec(it)}" } ?: "Set A") },
                        colors = AssistChipDefaults.assistChipColors(labelColor = if (loopA != null) Pink else MaterialTheme.colorScheme.onSurface),
                    )
                    AssistChip(
                        onClick = { WebHolder.setLoopB(curTime) },
                        enabled = hasMedia && loopA != null,
                        label = { Text(loopB?.let { "B ${fmtSec(it)}" } ?: "Set B") },
                        colors = AssistChipDefaults.assistChipColors(labelColor = if (loopB != null) Pink else MaterialTheme.colorScheme.onSurface),
                    )
                    if (loopA != null) {
                        AssistChip(onClick = { WebHolder.clearLoop() }, label = { Text("Clear") })
                    }
                }

                FxPanel(fx, compact = false, showTempo = true)
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // About Dialog
    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text("SingComfy ${BuildConfig.VERSION_NAME}") },
            text = {
                Column {
                    Text(
                        "Real-time karaoke key changer, vocal remover, and 10-band EQ. Free and open source (GPL-3.0).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row {
                        TextButton(onClick = {
                            FlavorFeature.openExternalUrl(ctx, "https://singcomfy.winthiha.com/privacy.html")
                        }) { Text("Privacy policy") }
                        TextButton(onClick = {
                            FlavorFeature.openExternalUrl(ctx, "https://github.com/${BuildConfig.GITHUB_REPO}")
                        }) { Text("GitHub") }
                    }
                    LibraryNotices()
                    FlavorFeature.AboutDialogExtra(onDismiss = { showAbout = false })
                }
            },
            confirmButton = {
                TextButton(onClick = { showAbout = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun SearchSongbookOverlay(
    initialText: String,
    bookmarks: List<com.singcomfy.app.dsp.WebBookmark>,
    showBack: Boolean = true,
    autoFocus: Boolean = true,
    onDismiss: () -> Unit,
    onNavigate: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onShowAbout: () -> Unit = {},
) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf(initialText) }
    var showMenu by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(autoFocus) {
        if (autoFocus) runCatching { focusRequester.requestFocus() }
    }

    fun submit(karaokeSuffix: Boolean) {
        val t = query.trim()
        if (t.isEmpty()) return
        if (!karaokeSuffix && (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true))) {
            if (SecureLinks.parse(t) == null) {
                Toast.makeText(ctx, "Only secure HTTPS links are supported", Toast.LENGTH_SHORT).show()
                return
            }
            onNavigate(t)
            return
        }
        if (!karaokeSuffix && t.contains('.') && !t.contains(' ')) {
            val candidate = "https://$t"
            if (SecureLinks.parse(candidate) != null) {
                onNavigate(candidate)
                return
            }
        }
        val fullQuery = if (karaokeSuffix && !t.contains("karaoke", ignoreCase = true)) "$t karaoke" else t
        val ytUrl = "https://m.youtube.com/results?search_query=" + URLEncoder.encode(fullQuery, "UTF-8")
        onNavigate(ytUrl)
    }

    Surface(
        color = Bg,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (showBack) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close search")
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search songs or paste https:// URL") },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear")
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit(karaokeSuffix = false) }),
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                )
                if (!showBack) {
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            FlavorFeature.DonateMenuItem(onCloseMenu = { showMenu = false })
                            DropdownMenuItem(
                                text = { Text("About SingComfy") },
                                onClick = {
                                    showMenu = false
                                    onShowAbout()
                                },
                            )
                        }
                    }
                }
            }

            if (query.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { submit(karaokeSuffix = false) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Search") }
                    OutlinedButton(
                        onClick = { submit(karaokeSuffix = true) },
                        modifier = Modifier.weight(1f),
                    ) { Text("+ Karaoke") }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "YouTube" to "https://m.youtube.com",
                    "Karaoke Picks" to "https://m.youtube.com/results?search_query=karaoke+lyrics",
                    "YouTube Music" to "https://music.youtube.com",
                    "SoundCloud" to "https://soundcloud.com",
                ).forEach { (label, dest) ->
                    FilterChip(
                        selected = false,
                        onClick = { onNavigate(dest) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(containerColor = Surface1),
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                "SAVED SONGS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 1.2.sp,
            )
            Spacer(Modifier.height(6.dp))

            if (bookmarks.isEmpty()) {
                Text(
                    "Tap the star icon on any song to bookmark it here along with your saved key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(bookmarks, key = { it.url }) { b ->
                        val mem = remember(b.videoKey) {
                            b.videoKey?.let { SongMemoryStore.getMemory(ctx, it) }
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onNavigate(b.url) }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(Surface2),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null, tint = Pink, modifier = Modifier.size(20.dp))
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                Text(b.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                                val sub = buildString {
                                    append(b.url.toHttpUrlOrNull()?.host ?: b.url)
                                    if (mem != null && abs(mem.pitchSemitones) >= 0.01f) {
                                        append(" · Key ${formatSemis(mem.pitchSemitones)}")
                                    }
                                }
                                Text(
                                    sub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (mem != null && abs(mem.pitchSemitones) >= 0.01f) Pink else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { onRemoveBookmark(b.url) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove bookmark", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
