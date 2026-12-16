package com.music.bitchord.data

import kotlinx.coroutines.asContextElement
import java.security.MessageDigest
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import kotlin.coroutines.CoroutineContext

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun systemLanguageTag(): String = Locale.getDefault().toLanguageTag()

actual fun languageOfTag(tag: String): String = Locale.forLanguageTag(tag).language

actual fun normalizeNfd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

actual fun normalizeNfkd(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD)

actual fun normalizeNfkc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)

actual fun isLatinScript(codePoint: Int): Boolean =
    Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN

actual fun isNonSpacingMark(c: Char): Boolean = Character.getType(c) == Character.NON_SPACING_MARK.toInt()

actual fun randomUuid(): String = UUID.randomUUID().toString()

actual fun sha1(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(bytes)

actual fun urlDecode(text: String): String = java.net.URLDecoder.decode(text, "UTF-8")

private val CLOCK = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
}

actual fun clockText(epochMs: Long): String = CLOCK.get()!!.format(Date(epochMs))

actual fun <K, V> concurrentMapOf(): MutableMap<K, V> = ConcurrentHashMap()

actual fun <K, V> MutableMap<K, V>.putIfAbsentAtomic(key: K, value: V): V? = putIfAbsent(key, value)

actual fun <K, V> MutableMap<K, V>.getOrPutAtomic(key: K, make: (K) -> V): V =
    if (this is ConcurrentMap<K, V>) computeIfAbsent(key, make) else getOrPut(key) { make(key) }

actual fun <K, V> MutableMap<K, V>.removeAtomic(key: K, value: V): Boolean = remove(key, value)

internal actual object WorkingTrack {
    private val working = ThreadLocal<String?>()
    actual fun current(): String? = working.get()
    actual fun element(id: String?): CoroutineContext = working.asContextElement(id)
}

actual fun platformHttpClient(block: io.ktor.client.HttpClientConfig<*>.() -> Unit): io.ktor.client.HttpClient =
    io.ktor.client.HttpClient(io.ktor.client.engine.okhttp.OkHttp) {
        engine { preconfigured = Http.client }
        block()
    }

actual fun <T> concurrentSetOf(): MutableSet<T> = ConcurrentHashMap.newKeySet()

actual fun <K> MutableMap<K, Int>.addAtomic(key: K, delta: Int): Int = merge(key, delta, Int::plus) ?: delta

actual fun <T> List<T>.unmodifiable(): List<T> = java.util.Collections.unmodifiableList(this)

actual fun languageDisplayName(code: String, inLanguageTag: String): String =
    Locale.forLanguageTag(code).getDisplayName(Locale.forLanguageTag(inLanguageTag))

actual fun Char.titlecaseIn(languageTag: String): String = titlecase(Locale.forLanguageTag(languageTag))

actual fun monotonicNanos(): Long = System.nanoTime()

actual fun <K, V> identityMapOf(): MutableMap<K, V> = java.util.IdentityHashMap()

actual fun String.uppercaseIn(languageTag: String): String = uppercase(Locale.forLanguageTag(languageTag))
