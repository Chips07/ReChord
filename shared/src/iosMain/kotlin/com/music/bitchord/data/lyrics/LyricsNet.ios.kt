package com.music.bitchord.data.lyrics

import com.music.bitchord.data.platformHttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64

// The providers call these blocking, from their IO dispatcher, as they called OkHttp.
private val client by lazy {
    platformHttpClient {
        install(HttpTimeout) {
            requestTimeoutMillis = 6_000
            connectTimeoutMillis = 3_000
        }
    }
}
private val extendedClient by lazy {
    platformHttpClient {
        install(HttpTimeout) {
            requestTimeoutMillis = 8_000
            connectTimeoutMillis = 3_000
        }
    }
}
// The JVM's shared client: 20 s to connect, 30 s between reads; and 15 s for the whole call,
// since a blocked call here holds an IO thread that a skipped track's cancellation can't free.
private val plainClient by lazy {
    platformHttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = 20_000
            socketTimeoutMillis = 30_000
            requestTimeoutMillis = 15_000
        }
    }
}

internal actual fun lyricsGet(url: String, extended: Boolean): String? = runCatching {
    runBlocking {
        val response = (if (extended) extendedClient else client).get(url) {
            header("User-Agent", LYRICS_AGENT)
            header("Accept", "application/json")
        }
        if (response.status.isSuccess()) response.bodyAsText() else null
    }
}.getOrNull()

internal actual fun lyricsPost(url: String, json: String, bearer: String?): String? = runCatching {
    runBlocking {
        val response = client.post(url) {
            header("User-Agent", LYRICS_AGENT)
            header("Accept", "application/json")
            bearer?.let { header("Authorization", "Bearer $it") }
            contentType(ContentType.Application.Json)
            setBody(json)
        }
        if (response.status.isSuccess()) response.bodyAsText() else null
    }
}.getOrNull()

internal actual fun plainGet(url: String, agent: String): String? = runCatching {
    runBlocking {
        val response = plainClient.get(url) { header("User-Agent", agent) }
        if (response.status.isSuccess()) response.bodyAsText() else null
    }
}.getOrNull()

internal actual fun timedTextJson3Url(baseUrl: String): String? {
    val url = runCatching { Url(baseUrl) }.getOrNull() ?: return null
    if (url.protocol != URLProtocol.HTTPS || !(url.host == "youtube.com" || url.host.endsWith(".youtube.com")) ||
        url.encodedPath != "/api/timedtext") return null
    return URLBuilder(url).apply { parameters["fmt"] = "json3" }.buildString()
}

/** RFC 3986 unreserved characters stay; everything else is percent-encoded, '+' and spaces included. */
private fun encodeQueryComponent(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt() and 0xff
        val ch = c.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
            append(ch)
        } else {
            append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xf])
        }
    }
}

internal actual fun buildHttpUrl(base: String, query: List<Pair<String, String>>): String {
    if (query.isEmpty()) return base
    val joiner = if ('?' in base) '&' else '?'
    return base + joiner + query.joinToString("&") { (n, v) -> "${encodeQueryComponent(n)}=${encodeQueryComponent(v)}" }
}

internal actual fun decodeBase64(text: String, urlSafe: Boolean): ByteArray =
    (if (urlSafe) Base64.UrlSafe else Base64.Default).withPadding(Base64.PaddingOption.PRESENT_OPTIONAL).decode(text)

// ponytail: no TTML reader on iOS yet (the JVM uses javax XML); NSXMLParser is the upgrade.
// Providers that only offer TTML find nothing here, and the others still answer.
internal actual fun parseTtml(ttml: String): List<LyricLine> = emptyList()

internal actual suspend fun jvmOnlyLyrics(source: LyricsSource, title: String, artist: String): List<LyricLine>? = null

actual enum class UnicodeScript { LATIN, COMMON, INHERITED, UNKNOWN, HAN, HIRAGANA, KATAKANA, HANGUL, DEVANAGARI, GREEK, CYRILLIC, ARABIC, HEBREW, THAI, OTHER }

// ponytail: block ranges for the scripts the ranking tells apart; rarer scripts are OTHER.
internal actual fun unicodeScriptOf(codePoint: Int): UnicodeScript = when (codePoint) {
    in 0x0041..0x005A, in 0x0061..0x007A, in 0x00C0..0x024F, in 0x1E00..0x1EFF, in 0xFF21..0xFF3A, in 0xFF41..0xFF5A -> UnicodeScript.LATIN
    in 0x0370..0x03FF, in 0x1F00..0x1FFF -> UnicodeScript.GREEK
    in 0x0400..0x052F -> UnicodeScript.CYRILLIC
    in 0x0590..0x05FF, in 0xFB1D..0xFB4F -> UnicodeScript.HEBREW
    in 0x0600..0x06FF, in 0x0750..0x077F, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> UnicodeScript.ARABIC
    in 0x0900..0x097F -> UnicodeScript.DEVANAGARI
    in 0x0E00..0x0E7F -> UnicodeScript.THAI
    in 0x1100..0x11FF, in 0x3130..0x318F, in 0xAC00..0xD7AF -> UnicodeScript.HANGUL
    in 0x3041..0x309F -> UnicodeScript.HIRAGANA
    in 0x30A1..0x30FF, in 0x31F0..0x31FF, in 0xFF66..0xFF9D -> UnicodeScript.KATAKANA
    in 0x2E80..0x2FDF, in 0x3400..0x4DBF, in 0x4E00..0x9FFF, in 0xF900..0xFAFF, in 0x20000..0x3134F -> UnicodeScript.HAN
    in 0x0300..0x036F -> UnicodeScript.INHERITED
    in 0x0000..0x0040, in 0x005B..0x0060, in 0x007B..0x00BF, in 0x2000..0x2BFF, in 0x3000..0x3040 -> UnicodeScript.COMMON
    else -> UnicodeScript.OTHER
}

internal actual fun isLetterCodePoint(codePoint: Int): Boolean =
    if (codePoint < 0x10000) codePoint.toChar().isLetter() else unicodeScriptOf(codePoint) != UnicodeScript.OTHER
