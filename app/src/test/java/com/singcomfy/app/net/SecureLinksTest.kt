package com.singcomfy.app.net

import org.junit.Assert.*
import org.junit.Test

class SecureLinksTest {
    @Test fun preservesKaraokeSitesAndCanonicalizesOrigins() {
        assertEquals("https://m.youtube.com", SecureLinks.origin("HTTPS://M.YouTube.com:443/watch?v=abc&t=42"))
        assertEquals("https://example.org:8443", SecureLinks.origin("https://example.org:8443/path?q=သီချင်း"))
        assertEquals("https://[::1]", SecureLinks.origin("https://[::1]/watch#start"))
        assertEquals("https://xn--bcher-kva.test", SecureLinks.origin("https://bücher.test"))
        assertNotEquals(SecureLinks.origin("https://example.org"), SecureLinks.origin("https://example.org:8443"))
        assertEquals("https://youtu.be/id?t=10", SecureLinks.fromShare("Try https://youtu.be/id?t=10 today"))
        assertNotNull(SecureLinks.parse("https://example.org/@channel/live?value=1%202"))
    }

    @Test fun rejectsInvalidAuthoritiesCredentialsAndNonWebSchemes() {
        for (url in listOf("http://example.org/", "file:///path", "content://example.org/test",
            "intent://example.org", "javascript:void(0)", "https:example.org", "https:///example.org",
            "https://bad\n.example.org", "https://@example.org", "https://user:pass@example.org",
            "https://one.example\\@two.test", "https://example.org:", "https://bad%40example.org",
            "https://example.org:65536")
        ) assertNull(url, SecureLinks.parse(url))
        assertNull(SecureLinks.fromShare("nothttps://example.org"))
        assertNull(SecureLinks.fromShare("x".repeat(65536) + " https://example.org"))
    }
}
