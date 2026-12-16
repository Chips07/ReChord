package com.music.bitchord.data.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What android.net.Uri gives for the same input (Uri.encode / getQueryParameter / authority). */
class SourceUrisTest {
    @Test
    fun encodesAsUriEncode() {
        assertEquals("a%20b%2Bc%2F%C3%A9%3F%26%3D", uriEncode("a b+c/é?&="))
        assertEquals("AZaz09_-!.~'()*", uriEncode("AZaz09_-!.~'()*"))
        assertEquals("%F0%9F%8E%B5", uriEncode("🎵"))
    }

    @Test
    fun trackUriRoundTrips() {
        val uri = SourceRegistry.trackUri("addon:1 2", "id/with spaces+plus&é🎵")
        assertEquals("bitchord://source?s=addon%3A1%202&t=id%2Fwith%20spaces%2Bplus%26%C3%A9%F0%9F%8E%B5", uri)
        assertEquals("addon:1 2", uriQueryParameter(uri, "s"))
        assertEquals("id/with spaces+plus&é🎵", uriQueryParameter(uri, "t"))
        assertEquals("source", uriAuthority(uri))
    }

    @Test
    fun readsQueriesAsGetQueryParameter() {
        val uri = "bitchord://source?n=Hello+World&a=x%2By&d=200&e=&first=1&first=2#frag"
        assertEquals("Hello World", uriQueryParameter(uri, "n"))
        assertEquals("x+y", uriQueryParameter(uri, "a"))
        assertEquals("", uriQueryParameter(uri, "e"))
        assertEquals("1", uriQueryParameter(uri, "first"))
        assertNull(uriQueryParameter(uri, "missing"))
        assertNull(uriQueryParameter("no-query", "p"))
        assertNull(uriAuthority("no-scheme"))
    }
}
