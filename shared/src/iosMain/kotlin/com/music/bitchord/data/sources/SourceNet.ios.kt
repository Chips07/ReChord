package com.music.bitchord.data.sources

import com.music.bitchord.data.TrackLog
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.request.headers
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.utils.io.readRemaining
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.runBlocking
import kotlinx.io.readByteArray
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.kCCAlgorithmDES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.posix.size_tVar
import kotlin.io.encoding.Base64

/** The three clients, with the JVM's timeouts and redirect rules. */
private val addonClient by lazy {
    HttpClient(Darwin) {
        followRedirects = false // each hop is checked by the caller
        install(HttpTimeout) {
            connectTimeoutMillis = 20_000
            requestTimeoutMillis = 45_000
            socketTimeoutMillis = 60_000
        }
    }
}
private val transportClient by lazy {
    HttpClient(Darwin) {
        install(HttpTimeout) {
            connectTimeoutMillis = 20_000
            socketTimeoutMillis = 30_000
        }
    }
}
private val probeClient by lazy {
    HttpClient(Darwin) {
        install(HttpTimeout) { requestTimeoutMillis = 4_000 }
    }
}

internal actual fun sourceHop(
    url: String,
    headers: List<Pair<String, String>>,
    client: SourceClient,
    readBody: Boolean,
    maxBytes: Long?,
): SourceHop = runBlocking {
    val http = when (client) {
        SourceClient.ADDON -> addonClient
        SourceClient.TRANSPORT -> transportClient
        SourceClient.PROBE -> probeClient
    }
    // Streamed, not buffered: the body is read only as far as it is wanted, and leaving
    // the block drops the rest, as closing an unread OkHttp response does.
    http.prepareGet(url) {
        // A later header of the same name replaces an earlier one, as OkHttp's header() does.
        headers { headers.forEach { (name, value) -> set(name, value) } }
    }.execute { response ->
        val body = if (readBody && response.status.isSuccess()) {
            val channel = response.bodyAsChannel()
            if (maxBytes == null) {
                channel.readRemaining().readByteArray().decodeToString()
            } else {
                val bytes = channel.readRemaining(maxBytes + 1).readByteArray()
                if (bytes.size > maxBytes) throw IllegalStateException("Response exceeded the $maxBytes byte limit")
                bytes.decodeToString()
            }
        } else {
            null
        }
        SourceHop(
            code = response.status.value,
            location = response.headers["Location"],
            retryAfter = response.headers["Retry-After"],
            contentRange = response.headers["Content-Range"],
            contentLength = response.headers["Content-Length"],
            body = body,
        )
    }
}

internal actual fun parseHttpUrl(url: String): ParsedHttpUrl? {
    val trimmed = url.trim()
    val scheme = trimmed.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return null
    val parsed = runCatching { URLBuilder(trimmed).build() }.getOrNull() ?: return null
    if (parsed.host.isEmpty()) return null
    val beforeFragment = trimmed.substringBefore('#')
    return ParsedHttpUrl(
        scheme = scheme,
        host = parsed.host.lowercase(),
        port = parsed.port,
        encodedPath = parsed.encodedPath.ifEmpty { "/" },
        encodedQuery = if ('?' in beforeFragment) beforeFragment.substringAfter('?') else null,
    )
}

internal actual fun resolveHttpUrl(base: String, location: String): String? {
    parseHttpUrl(base) ?: return null
    val resolved = runCatching { URLBuilder(base).takeFrom(location).buildString() }.getOrNull() ?: return null
    return resolved.takeIf { parseHttpUrl(it) != null }
}

internal actual fun httpEndpoint(base: String, segments: List<String>, params: Map<String, String>): String? {
    parseHttpUrl(base) ?: return null
    return runCatching {
        URLBuilder(base).apply {
            // As HttpUrl.Builder.addPathSegment: a trailing slash's one empty segment is the one replaced.
            val kept = if (pathSegments.lastOrNull() == "") pathSegments.dropLast(1) else pathSegments
            pathSegments = kept + segments
            params.forEach { (key, value) -> parameters.append(key, value) }
            if (protocol != URLProtocol.HTTP && protocol != URLProtocol.HTTPS) error("not http")
        }.buildString()
    }.getOrNull()
}

/** JioSaavn's DES/ECB/PKCS5 decrypt with its published key, on CommonCrypto. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun saavnDecrypt(encryptedUrl: String): String {
    return try {
        // Android's Base64.DEFAULT: any character outside the alphabet is skipped, padding optional.
        val clean = encryptedUrl.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' }
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        val data = Base64.decode(padded)
        val key = "38346591".encodeToByteArray() // DES 8-byte key
        val out = ByteArray(data.size + 8)
        val written = memScoped {
            val moved = alloc<size_tVar>()
            val status = key.usePinned { k ->
                data.usePinned { d ->
                    out.usePinned { o ->
                        CCCrypt(
                            kCCDecrypt, kCCAlgorithmDES, kCCOptionPKCS7Padding or kCCOptionECBMode,
                            k.addressOf(0), key.size.toULong(), null,
                            d.addressOf(0), data.size.toULong(),
                            o.addressOf(0), out.size.toULong(), moved.ptr,
                        )
                    }
                }
            }
            if (status != kCCSuccess) error("CCCrypt status $status")
            moved.value.toInt()
        }
        out.copyOf(written).decodeToString().trim()
    } catch (e: Exception) {
        TrackLog.e("BitChord", "JioSaavn URL decryption failed", e)
        ""
    }
}

internal actual fun platformHostOf(url: String): String? = parseHttpUrl(url)?.host

internal actual fun freshHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(Darwin, block)

/** iOS plays YouTube through IosPlayback's own resolver; as a source it answers nothing. */
internal actual suspend fun youTubeStreamUrl(trackId: String): String =
    throw UnsupportedOperationException("YouTube streams on iOS come from the player, not a source")
