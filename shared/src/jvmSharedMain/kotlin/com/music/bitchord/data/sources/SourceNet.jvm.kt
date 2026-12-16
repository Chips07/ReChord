package com.music.bitchord.data.sources

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.addon.client
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** StreamLengthProbe's client: a size question gets a size question's time; it runs before the first note. */
private val probeClient: OkHttpClient by lazy {
    Http.transportClient.newBuilder()
        .callTimeout(4L, TimeUnit.SECONDS)
        .build()
}

internal actual fun sourceHop(
    url: String,
    headers: List<Pair<String, String>>,
    client: SourceClient,
    readBody: Boolean,
    maxBytes: Long?,
): SourceHop {
    val request = Request.Builder().url(url)
        .apply { headers.forEach { (name, value) -> header(name, value) } }
        .get()
        .build()
    val okhttp = when (client) {
        SourceClient.ADDON -> AddonClient.client
        SourceClient.TRANSPORT -> Http.transportClient
        SourceClient.PROBE -> probeClient
    }
    okhttp.newCall(request).execute().use { response ->
        val body = if (readBody && response.isSuccessful) {
            val raw = response.body
            when {
                raw == null -> null
                maxBytes != null -> raw.byteStream().use { readBounded(it, maxBytes) }.decodeToString()
                else -> raw.string()
            }
        } else {
            null
        }
        return SourceHop(
            code = response.code,
            location = response.header("Location"),
            retryAfter = response.header("Retry-After"),
            contentRange = response.header("Content-Range"),
            contentLength = response.header("Content-Length"),
            body = body,
        )
    }
}

internal actual fun parseHttpUrl(url: String): ParsedHttpUrl? =
    url.toHttpUrlOrNull()?.let { ParsedHttpUrl(it.scheme, it.host, it.port, it.encodedPath, it.encodedQuery) }

internal actual fun resolveHttpUrl(base: String, location: String): String? =
    base.toHttpUrlOrNull()?.resolve(location)?.toString()

internal actual fun httpEndpoint(base: String, segments: List<String>, params: Map<String, String>): String? {
    val builder = base.toHttpUrlOrNull()?.newBuilder() ?: return null
    segments.forEach(builder::addPathSegment)
    params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
    return builder.build().toString()
}

internal actual fun saavnDecrypt(encryptedUrl: String): String =
    try {
        val key = "38346591" // DES 8-byte key
        val secretKey = SecretKeySpec(key.encodeToByteArray(), "DES")
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey)
        val decodedBytes = java.util.Base64.getMimeDecoder().decode(encryptedUrl) // Android's Base64.DEFAULT: line breaks and missing padding allowed
        val decryptedBytes = cipher.doFinal(decodedBytes)
        String(decryptedBytes, Charsets.UTF_8).trim()
    } catch (e: Exception) {
        TrackLog.e("BitChord", "JioSaavn URL decryption failed", e)
        ""
    }

internal actual fun platformHostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()

internal actual fun freshHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(OkHttp, block)

internal actual suspend fun youTubeStreamUrl(trackId: String): String = StreamResolver.resolve(trackId)
