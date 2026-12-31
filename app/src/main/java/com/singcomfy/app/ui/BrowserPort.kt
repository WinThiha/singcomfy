package com.singcomfy.app.ui

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebMessagePortCompat
import androidx.webkit.WebViewCompat
import com.singcomfy.app.net.SecureLinks
import java.util.UUID

/** One channel per committed document, transferred to its main frame at an exact HTTPS origin. */
internal class BrowserPort {
    private var local: WebMessagePortCompat? = null
    private var origin: String? = null

    fun close() {
        val old = local
        local = null
        origin = null
        old?.close()
    }

    fun connect(view: WebView, page: String, receive: (String) -> Unit): Boolean {
        val target = SecureLinks.origin(page) ?: return false
        if (target != SecureLinks.origin(view.url)) return false
        if (local != null && target == origin) return false
        close()
        // All message channel operations have framework support since API 23.
        val (native, remote) = WebViewCompat.createWebMessageChannel(view)
        native.setWebMessageCallback(object : WebMessagePortCompat.WebMessageCallbackCompat() {
            override fun onMessage(port: WebMessagePortCompat, message: WebMessageCompat?) {
                if (message == null) return
                val transferred = message.ports
                if (!transferred.isNullOrEmpty()) {
                    transferred.forEach { it.close() }
                    return
                }
                if (local !== native || message.type != WebMessageCompat.TYPE_STRING ||
                    target != SecureLinks.origin(view.url)
                ) return
                message.data?.let(receive)
            }
        })
        local = native
        origin = target
        // Pair the transfer with a one-use value in the top frame. An unrelated iframe can
        // post window messages too, but cannot replace the page's port by guessing a label.
        val id = UUID.randomUUID()
        view.evaluateJavascript("window.__singcomfyApi && window.__singcomfyApi.expectPort('$id');") {
            if (local === native && target == SecureLinks.origin(view.url)) {
                WebViewCompat.postWebMessage(view, WebMessageCompat(id.toString(), arrayOf(remote)), Uri.parse(target))
            } else {
                remote.close()
            }
        }
        return true
    }

    fun send(view: WebView, payload: String): Boolean {
        val port = local ?: return false
        if (origin != SecureLinks.origin(view.url)) return false
        return try {
            port.postMessage(WebMessageCompat(payload))
            true
        } catch (_: IllegalStateException) {
            close()
            false
        }
    }
}
