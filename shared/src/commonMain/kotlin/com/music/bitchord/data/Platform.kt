package com.music.bitchord.data

import kotlin.coroutines.CoroutineContext

/*
 * The few things the shared code needs from the platform. The JVM actuals
 * (jvmSharedMain) are the exact java.* calls this code made before it became
 * common, so Android and the desktop behave as they did; iOS has its own.
 */

/** Wall-clock milliseconds since the epoch, as `System.currentTimeMillis()`. */
expect fun currentTimeMillis(): Long

/** The device's language as a BCP 47 tag, as `Locale.getDefault().toLanguageTag()`. */
expect fun systemLanguageTag(): String

/** The language subtag of [tag] as the platform parses it; "" when it has none. */
expect fun languageOfTag(tag: String): String

/** Unicode canonical decomposition (NFD). */
expect fun normalizeNfd(text: String): String

/** Unicode compatibility decomposition (NFKD). */
expect fun normalizeNfkd(text: String): String

/** Unicode compatibility composition (NFKC). */
expect fun normalizeNfkc(text: String): String

/** Whether [codePoint] belongs to the Latin script. */
expect fun isLatinScript(codePoint: Int): Boolean

/** Whether [c] is a non-spacing combining mark (general category Mn). */
expect fun isNonSpacingMark(c: Char): Boolean

/** A random UUID in its usual lowercase text form. */
expect fun randomUuid(): String

/** SHA-1 of [bytes]. */
expect fun sha1(bytes: ByteArray): ByteArray

/** `application/x-www-form-urlencoded` decoding as UTF-8 ('+' is a space). */
expect fun urlDecode(text: String): String

/** [epochMs] as local `HH:mm:ss.SSS`, for log lines. */
expect fun clockText(epochMs: Long): String

/** A map safe to use from several threads at once. */
expect fun <K, V> concurrentMapOf(): MutableMap<K, V>

/** Atomic on a map from [concurrentMapOf]: puts [value] unless [key] is present, and returns what was there. */
expect fun <K, V> MutableMap<K, V>.putIfAbsentAtomic(key: K, value: V): V?

/** Atomic on a map from [concurrentMapOf]: the value for [key], made by [make] once if missing. */
expect fun <K, V> MutableMap<K, V>.getOrPutAtomic(key: K, make: (K) -> V): V

/** `ConcurrentMap.remove(key, value)`: removes [key] only while it still maps to [value]. */
expect fun <K, V> MutableMap<K, V>.removeAtomic(key: K, value: V): Boolean

/** The track id a coroutine's work is filed against in [TrackLog]: a thread local carried across thread hops. */
internal expect object WorkingTrack {
    fun current(): String?
    fun element(id: String?): CoroutineContext
}

/**
 * A Ktor client on the platform's engine: on the JVM the OkHttp instance
 * ExoPlayer streams through ([Http.client]), on iOS NSURLSession.
 */
expect fun platformHttpClient(block: io.ktor.client.HttpClientConfig<*>.() -> Unit = {}): io.ktor.client.HttpClient

/** A set safe to use from several threads at once, as `ConcurrentHashMap.newKeySet()`. */
expect fun <T> concurrentSetOf(): MutableSet<T>

/** Atomic on a map from [concurrentMapOf]: adds [delta] to the count for [key] and returns the new count. */
expect fun <K> MutableMap<K, Int>.addAtomic(key: K, delta: Int): Int

/** [this] wrapped so nothing can change it, as `Collections.unmodifiableList`. */
expect fun <T> List<T>.unmodifiable(): List<T>

/** [code]'s language name written in [inLanguageTag]'s language; [code] itself or "" when unknown. */
expect fun languageDisplayName(code: String, inLanguageTag: String): String

/** [this] in title case under [languageTag]'s rules, as `Char.titlecase(Locale)`. */
expect fun Char.titlecaseIn(languageTag: String): String

/** A monotonic nanosecond reading; on the JVM exactly `System.nanoTime()`, which Android's player stamps beats with. */
expect fun monotonicNanos(): Long

/** A map that compares keys by identity, as `java.util.IdentityHashMap`. */
expect fun <K, V> identityMapOf(): MutableMap<K, V>

/** [this] in upper case under [languageTag]'s rules, as `uppercase(Locale)`. */
expect fun String.uppercaseIn(languageTag: String): String
