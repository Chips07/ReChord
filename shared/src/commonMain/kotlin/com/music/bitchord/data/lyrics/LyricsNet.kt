package com.music.bitchord.data.lyrics

import kotlinx.serialization.json.Json

/*
 * What the lyrics providers need from the platform. The JVM actuals are the
 * OkHttp, java.util.Base64, javax XML and Character.UnicodeScript code the
 * providers used before they became common, so Android and the desktop fetch,
 * decode and rank exactly as they did.
 */

internal const val LYRICS_AGENT = "BitChord (https://github.com/bitchord)"

val lyricsJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** A GET with the lyrics User-Agent and deadline (8 s when [extended], else 6 s); null on any failure. */
internal expect fun lyricsGet(url: String, extended: Boolean = false): String?

/** A JSON POST, optionally with a bearer token; null on any failure. */
internal expect fun lyricsPost(url: String, json: String, bearer: String? = null): String?

/** A GET with [agent] on the shared client, no lyrics deadline: what LrcLib always did. */
internal expect fun plainGet(url: String, agent: String): String?

/**
 * A YouTube timed-text [baseUrl] asking for json3, or null unless it is https on youtube.com's
 * /api/timedtext — the check the caption fetch made with OkHttp's HttpUrl.
 */
internal expect fun timedTextJson3Url(baseUrl: String): String?

/** [base] with [query] appended, encoded as OkHttp's HttpUrl.Builder.addQueryParameter does. */
internal expect fun buildHttpUrl(base: String, query: List<Pair<String, String>>): String

/** The few HttpUrl.Builder calls the providers make, with the same names. */
class UrlQuery(private val base: String) {
    private val query = ArrayList<Pair<String, String>>()
    fun addQueryParameter(name: String, value: String): UrlQuery = apply { query += name to value }
    fun build(): String = buildHttpUrl(base, query)
}

/** `java.util.Base64`'s basic (or URL-safe) decoder; throws on malformed input, as it does. */
internal expect fun decodeBase64(text: String, urlSafe: Boolean = false): ByteArray

/** TTML lyrics, or empty when the platform cannot read them. */
internal expect fun parseTtml(ttml: String): List<LyricLine>

/** Providers only the JVM has (Genius, Megalobiz: jsoup); null elsewhere. */
internal expect suspend fun jvmOnlyLyrics(source: LyricsSource, title: String, artist: String): List<LyricLine>?

/** The Unicode scripts the ranking compares; on the JVM, java.lang.Character.UnicodeScript itself. */
expect enum class UnicodeScript { LATIN, COMMON, INHERITED, UNKNOWN, HAN, HIRAGANA, KATAKANA, HANGUL, DEVANAGARI }

internal expect fun unicodeScriptOf(codePoint: Int): UnicodeScript

internal expect fun isLetterCodePoint(codePoint: Int): Boolean
