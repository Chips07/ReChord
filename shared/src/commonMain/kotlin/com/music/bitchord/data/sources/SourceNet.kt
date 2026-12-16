package com.music.bitchord.data.sources

/*
 * What the music sources need from the platform's network and crypto. The JVM
 * actuals are the OkHttp, HttpUrl and javax.crypto code the sources ran when
 * they lived in :app, moved verbatim, so the phone and the desktop behave as
 * before. iOS answers on Ktor Darwin and CommonCrypto.
 */

/** Which client a call goes out on; each has its own timeouts and redirect rule. */
enum class SourceClient {
    /** An addon call: redirects not followed (each hop is checked), 45 s for the whole call. */
    ADDON,

    /** The shared transport, as plain as it gets (identifying an addon before it is configured). */
    TRANSPORT,

    /** A one-byte ranged GET to measure a stream: 4 s for the whole call. */
    PROBE,
}

/** One HTTP hop, and only the parts of the answer the sources read. */
class SourceHop(
    val code: Int,
    val location: String?,
    val retryAfter: String?,
    val contentRange: String?,
    val contentLength: String?,
    /** The body as text, read only for a 2xx and only when asked for. */
    val body: String?,
)

/**
 * One blocking request on [client]. With [readBody] the body of a 2xx is read
 * whole, or through readBounded when [maxBytes] is set (which throws past it).
 * Callers run it on Dispatchers.IO, as they ran OkHttp's execute().
 */
internal expect fun sourceHop(
    url: String,
    headers: List<Pair<String, String>>,
    client: SourceClient,
    readBody: Boolean,
    maxBytes: Long? = null,
): SourceHop

/** The parts of an http(s) URL the sources compare, as OkHttp's HttpUrl reads them; null when it won't parse. */
class ParsedHttpUrl(
    val scheme: String,
    val host: String,
    val port: Int,
    val encodedPath: String,
    val encodedQuery: String?,
)

internal expect fun parseHttpUrl(url: String): ParsedHttpUrl?

/** [location] resolved against [base] (HttpUrl.resolve); null when unusable. */
internal expect fun resolveHttpUrl(base: String, location: String): String?

/** [base] plus path [segments] and query [params], each encoded (HttpUrl.Builder); null when [base] won't parse. */
internal expect fun httpEndpoint(base: String, segments: List<String>, params: Map<String, String>): String?

/** JioSaavn's encrypted media URL, decrypted (DES/ECB with its published key); "" (logged) when it won't decrypt. */
internal expect fun saavnDecrypt(encryptedUrl: String): String

/** [url]'s host for display, where no app has installed its own reader: java.net.URI's on the JVM. */
internal expect fun platformHostOf(url: String): String?

/** A client on a fresh engine of its own, none of the app's shared client setup: what JioSaavn always used. */
internal expect fun freshHttpClient(block: io.ktor.client.HttpClientConfig<*>.() -> Unit): io.ktor.client.HttpClient

/** The YouTube stream for [trackId], from the platform's own resolver. */
internal expect suspend fun youTubeStreamUrl(trackId: String): String
