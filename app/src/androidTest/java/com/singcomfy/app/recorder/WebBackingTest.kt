package com.singcomfy.app.recorder

import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import com.singcomfy.app.ui.BrowserMessage
import com.singcomfy.app.ui.BrowserPort
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class WebBackingTest {
    @Test fun renderClockSurvivesBusyPage() = exercise(false)
    @Test fun bufferedFallbackCapturesAudio() = exercise(true)

    @SuppressLint("SetJavaScriptEnabled")
    private fun exercise(fallback: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val bridge = context.assets.open("web_dsp_bridge.js").bufferedReader().use { it.readText() }
        val wav = ByteBuffer.allocate(48044).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(48036).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(48000).putInt(96000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(48000)
            repeat(24000) { putShort(if (it % 96 < 48) 5000 else -5000) }
        }
        val tone = Base64.encodeToString(wav.array(), Base64.NO_WRAP)
        val ready = CountDownLatch(1)
        val stamps = mutableListOf<Double>()
        var signal = false
        var rate = 0
        var mode = ""
        val port = BrowserPort()
        lateinit var view: WebView
        instrumentation.runOnMainSync {
            view = WebView(context)
            view.settings.javaScriptEnabled = true
            view.settings.mediaPlaybackRequiresUserGesture = false
            val html = """
                <audio loop src="data:audio/wav;base64,$tone"></audio>
                <script>$bridge</script>
                <script>
                document.querySelector('audio').play();
                setTimeout(() => window.__singcomfyApi.setRecordTap(true), 900);
                setTimeout(() => { const until = performance.now() + 260; while (performance.now() < until) {} }, 1500);
                </script>
            """.trimIndent()
            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    port.connect(view, "https://test.invalid/") { raw ->
                        when (val data = BrowserMessage.parse(raw, recording = true)) {
                            is BrowserMessage.Playback -> mode = data.mode
                            is BrowserMessage.Audio -> if (stamps.size < 42) {
                                rate = data.rate
                                stamps += data.firstFrameMs
                                if (data.samples.any { it.toInt() != 0 }) signal = true
                                if (stamps.size == 42) ready.countDown()
                            }
                            else -> Unit
                        }
                    }
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.isForMainFrame) return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                    if (request.url.path != "/__singcomfy_worklet_v1.js") return null
                    val script = if (fallback) "".byteInputStream() else context.assets.open("web_dsp_worklet.js")
                    return WebResourceResponse("application/javascript", "UTF-8", if (fallback) 404 else 200,
                        if (fallback) "Blocked" else "OK", emptyMap(), script)
                }
            }
            view.loadUrl("https://test.invalid/")
        }
        try {
            val complete = ready.await(15, TimeUnit.SECONDS)
            assertTrue("mode=$mode blocks=${stamps.size}", complete)
            assertEquals(if (fallback) "fallback" else "worklet", mode)
            assertTrue(signal)
            assertTrue(stamps.all { it.isFinite() && kotlin.math.abs(it - System.currentTimeMillis()) < 6000 })
            if (!fallback) stamps.zipWithNext().forEach { (a, b) ->
                assertEquals(2048000.0 / rate, b - a, 0.5)
            }
        } finally {
            instrumentation.runOnMainSync {
                port.close()
                view.destroy()
            }
        }
    }
}
