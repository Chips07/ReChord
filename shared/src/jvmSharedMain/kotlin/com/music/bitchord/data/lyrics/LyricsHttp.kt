package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.util.concurrent.TimeUnit

/**
 * Shared plumbing for the lyric providers.
 *
 * They are all raced against each other by [LyricsRepository], so a provider
 * that hangs holds up the whole lookup. [LYRICS_TIMEOUT_SECONDS] is deliberately
 * far shorter than [Http]'s stream-oriented timeouts: a lyric that arrives
 * after the second chorus is of no use to anyone, and the fallbacks behind it
 * are the better answer.
 */
private const val LYRICS_TIMEOUT_SECONDS = 6L



private val client by lazy {
    // Derived from the shared client, so the connection pool and DNS stay
    // common — only the deadline differs.
    Http.client.newBuilder()
        .callTimeout(LYRICS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(3, TimeUnit.SECONDS)
        .build()
}

private val extendedClient by lazy {
    client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
}

/** Body of a successful GET, or null for any failure at all. */
internal actual fun lyricsGet(url: String, extended: Boolean): String? =
    lyricsExchange(url, if (extended) extendedClient else client)

internal actual fun lyricsPost(url: String, json: String, bearer: String?): String? =
    lyricsExchange(url, client, json, bearer)

private fun lyricsExchange(
    url: String,
    transport: okhttp3.OkHttpClient,
    json: String? = null,
    bearer: String? = null,
): String? = runCatching {
    val request = Request.Builder().url(url)
        .header("User-Agent", LYRICS_AGENT)
        .header("Accept", "application/json")
        .apply {
            if (json != null) post(json.toRequestBody("application/json".toMediaTypeOrNull()))
            if (bearer != null) header("Authorization", "Bearer $bearer")
        }.build()
    transport.newCall(request).execute().use { response ->
        if (response.isSuccessful) response.body?.string() else null
    }
}.getOrNull()

internal actual fun buildHttpUrl(base: String, query: List<Pair<String, String>>): String =
    base.toHttpUrl().newBuilder().apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build().toString()

internal actual fun decodeBase64(text: String, urlSafe: Boolean): ByteArray =
    (if (urlSafe) java.util.Base64.getUrlDecoder() else java.util.Base64.getDecoder()).decode(text)

internal actual fun parseTtml(ttml: String): List<LyricLine> = TtmlLyrics.parse(ttml)

internal actual suspend fun jvmOnlyLyrics(source: LyricsSource, title: String, artist: String): List<LyricLine>? =
    when (source) {
        LyricsSource.MEGALOBIZ -> Megalobiz.lyrics(title, artist)
        LyricsSource.GENIUS -> Genius.lyrics(title, artist)
        else -> null
    }

actual typealias UnicodeScript = java.lang.Character.UnicodeScript

internal actual fun unicodeScriptOf(codePoint: Int): UnicodeScript = java.lang.Character.UnicodeScript.of(codePoint)

internal actual fun isLetterCodePoint(codePoint: Int): Boolean = Character.isLetter(codePoint)

internal actual fun plainGet(url: String, agent: String): String? {
    val request = Request.Builder().url(url).header("User-Agent", agent).build()
    com.music.bitchord.data.Http.client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) return null
        return response.body?.string()
    }
}

internal actual fun timedTextJson3Url(baseUrl: String): String? {
    val url = baseUrl.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || !(url.host == "youtube.com" || url.host.endsWith(".youtube.com")) ||
        url.encodedPath != "/api/timedtext") return null
    return url.newBuilder().setQueryParameter("fmt", "json3").build().toString()
}
