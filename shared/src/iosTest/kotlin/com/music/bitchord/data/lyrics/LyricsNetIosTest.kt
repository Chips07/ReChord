package com.music.bitchord.data.lyrics

import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LyricsNetIosTest {
    @Test
    fun queryValuesSurviveEncoding() {
        val tricky = "Tulus + Hati & Jiwa/ é?#=%~*日本"
        val url = Url(UrlQuery("https://example.org/a?x=1").addQueryParameter("q", tricky).addQueryParameter("n", "").build())
        assertEquals("1", url.parameters["x"])
        assertEquals(tricky, url.parameters["q"])
        assertEquals("", url.parameters["n"])
    }

    @Test
    fun timedTextOnlyFromYouTube() {
        assertEquals("json3", Url(timedTextJson3Url("https://www.youtube.com/api/timedtext?v=x&fmt=srv3")!!).parameters["fmt"])
        assertNull(timedTextJson3Url("http://www.youtube.com/api/timedtext?v=x"))
        assertNull(timedTextJson3Url("https://evil.com/api/timedtext?v=x"))
        assertNull(timedTextJson3Url("https://www.youtube.com/other"))
    }

    @Test
    fun scriptsTheRankingCompares() {
        assertEquals(UnicodeScript.KATAKANA, unicodeScriptOf('カ'.code))
        assertEquals(UnicodeScript.HAN, unicodeScriptOf('日'.code))
        assertEquals(UnicodeScript.HANGUL, unicodeScriptOf('한'.code))
        assertEquals(UnicodeScript.DEVANAGARI, unicodeScriptOf('क'.code))
        assertEquals(UnicodeScript.LATIN, unicodeScriptOf('é'.code))
    }
}
