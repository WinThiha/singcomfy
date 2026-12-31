package com.singcomfy.app.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object SecureLinks {
    private val sharedLink = Regex("""(?<![\w+.-])https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    fun fromShare(text: String): String? {
        if (text.length > 65536) return null
        return sharedLink.find(text)?.value
    }

    fun parse(raw: String?): HttpUrl? {
        if (raw == null || raw.length > 32768 || !raw.startsWith("https://", ignoreCase = true)) return null
        // Reject ambiguous delimiters before OkHttp or the browser can normalize them differently.
        if (raw.any { it <= ' ' || it == '\\' || it == '\u007f' }) return null
        val end = raw.indexOfAny(charArrayOf('/', '?', '#'), startIndex = 8).let { if (it == -1) raw.length else it }
        val authority = raw.substring(8, end)
        if (authority.isEmpty() || '@' in authority || '%' in authority || authority.endsWith(':')) return null
        return raw.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
    }

    fun origin(raw: String?): String? {
        val parsed = parse(raw) ?: return null
        val host = if (':' in parsed.host) "[${parsed.host}]" else parsed.host
        val port = if (parsed.port == 443) "" else ":${parsed.port}"
        return "https://$host$port"
    }
}
