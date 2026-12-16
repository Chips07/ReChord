package com.music.bitchord.data.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The platform seams agree with what OkHttp's HttpUrl and javax.crypto gave
 * the phone. Runs on the JVM (where they are that code) and on iOS (where they
 * must match it).
 */
class SourceNetTest {
    @Test
    fun decryptsJioSaavnUrls() {
        // Made with javax.crypto DES/ECB/PKCS5Padding, key 38346591, MIME base64 with line breaks.
        val encrypted = "ID2ieOjCrwfgWvL5\nsXl4B1ImC5QfbsDy\nQd+aqn5Yzr2U+Kew\nMUhPxQ=="
        assertEquals("https://aac.saavncdn.com/123/abc_96.mp4", saavnDecrypt(encrypted))
        assertEquals("", saavnDecrypt("not base64 at all!!"))
    }

    @Test
    fun parsesAsHttpUrl() {
        val url = parseHttpUrl("HTTPS://Addon.Example.com:8443/tok/en/?a=1&b=2#frag")!!
        assertEquals("https", url.scheme)
        assertEquals("addon.example.com", url.host)
        assertEquals(8443, url.port)
        assertEquals("/tok/en/", url.encodedPath)
        assertEquals("a=1&b=2", url.encodedQuery)
        val bare = parseHttpUrl("http://example.com")!!
        assertEquals(80, bare.port)
        assertEquals("/", bare.encodedPath)
        assertNull(bare.encodedQuery)
        assertNull(parseHttpUrl("ftp://example.com/x"))
        assertNull(parseHttpUrl("example.com/x"))
        assertNull(parseHttpUrl("not a url"))
    }

    @Test
    fun resolvesRedirects() {
        assertEquals("https://a.example/b/c", resolveHttpUrl("https://a.example/b/x", "c"))
        assertEquals("https://a.example/c", resolveHttpUrl("https://a.example/b/x", "/c"))
        assertEquals("https://other.example/d", resolveHttpUrl("https://a.example/b", "https://other.example/d"))
        assertNull(resolveHttpUrl("nonsense", "/c"))
    }

    @Test
    fun buildsEndpoints() {
        val url = httpEndpoint("https://addon.example/tok/", listOf("search"), mapOf("q" to "Tulus & Hati", "limit" to "5"))!!
        val parsed = parseHttpUrl(url)!!
        assertEquals("/tok/search", parsed.encodedPath)
        assertTrue(parsed.encodedQuery!!.startsWith("q=Tulus"))
        assertTrue("limit=5" in parsed.encodedQuery!!)
        assertFalse(" " in url)
        assertEquals("/a/b%2Fc", parseHttpUrl(httpEndpoint("https://h.example/a", listOf("b/c"), emptyMap())!!)!!.encodedPath)
        assertEquals("/a//x", parseHttpUrl(httpEndpoint("https://h.example/a//", listOf("x"), emptyMap())!!)!!.encodedPath)
        assertTrue("q=a%2Bb" in httpEndpoint("https://h.example/", listOf("s"), mapOf("q" to "a+b"))!!)
        assertNull(httpEndpoint("nonsense", listOf("x"), emptyMap()))
    }

    @Test
    fun redactsTokensInsideErrorMessages() {
        val ktor = "Request timeout has expired [url=https://addon.example/SECRET123/stream/abc?x=1, request_timeout=45000 ms]"
        val darwin = "Error Domain=NSURLErrorDomain Code=-1001 UserInfo={NSErrorFailingURLStringKey=https://addon.example/SECRET123/search, NSLocalizedDescription=The request timed out.}"
        for (message in listOf(ktor, darwin)) {
            val shown = com.music.bitchord.data.sources.addon.AddonClient.redactMessage(message)
            assertFalse("SECRET123" in shown, shown)
            assertTrue("https://addon.example/***" in shown, shown)
        }
        assertEquals("", com.music.bitchord.data.sources.addon.AddonClient.redactMessage(null))
    }
}
