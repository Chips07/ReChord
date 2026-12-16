package com.music.bitchord.data

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA1
import platform.CoreCrypto.CC_SHA1_DIGEST_LENGTH
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.NSTimeIntervalSince1970
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.languageCode
import platform.Foundation.localizedStringForLanguageCode
import platform.Foundation.precomposedStringWithCompatibilityMapping
import platform.Foundation.preferredLanguages
import platform.Foundation.stringByRemovingPercentEncoding
import platform.Foundation.timeIntervalSince1970
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun systemLanguageTag(): String = (NSLocale.preferredLanguages.firstOrNull() as? String) ?: "en"

actual fun languageOfTag(tag: String): String = NSLocale(localeIdentifier = tag.replace('-', '_')).languageCode

@Suppress("CAST_NEVER_SUCCEEDS")
private fun ns(text: String): NSString = text as NSString

actual fun normalizeNfd(text: String): String = ns(text).decomposedStringWithCanonicalMapping

actual fun normalizeNfkd(text: String): String = ns(text).decomposedStringWithCompatibilityMapping

actual fun normalizeNfkc(text: String): String = ns(text).precomposedStringWithCompatibilityMapping

// ponytail: the Latin blocks Unicode assigns to the Latin script, BMP only like the JVM's per-Char use;
// close to Character.UnicodeScript.LATIN, exact for every letter foldLatin meets in practice.
private val LATIN_RANGES = arrayOf(
    0x0041..0x005A, 0x0061..0x007A, 0x00AA..0x00AA, 0x00BA..0x00BA, 0x00C0..0x00D6, 0x00D8..0x00F6,
    0x00F8..0x02B8, 0x02E0..0x02E4, 0x1D00..0x1D25, 0x1D2C..0x1D5C, 0x1D62..0x1D65, 0x1D6B..0x1D77,
    0x1D79..0x1DBE, 0x1E00..0x1EFF, 0x2071..0x2071, 0x207F..0x207F, 0x2090..0x209C, 0x212A..0x212B,
    0x2132..0x2132, 0x214E..0x214E, 0x2160..0x2188, 0x2C60..0x2C7F, 0xA722..0xA787, 0xA78B..0xA7FF,
    0xAB30..0xAB5A, 0xAB5C..0xAB64, 0xFB00..0xFB06, 0xFF21..0xFF3A, 0xFF41..0xFF5A,
)

actual fun isLatinScript(codePoint: Int): Boolean = LATIN_RANGES.any { codePoint in it }

// ponytail: the combining-mark blocks (Mn); NFD of Latin letters only produces U+0300–U+036F.
actual fun isNonSpacingMark(c: Char): Boolean = c.code.let {
    it in 0x0300..0x036F || it in 0x1AB0..0x1AFF || it in 0x1DC0..0x1DFF || it in 0x20D0..0x20FF || it in 0xFE20..0xFE2F
}

actual fun randomUuid(): String = NSUUID().UUIDString().lowercase()

@OptIn(ExperimentalForeignApi::class)
actual fun sha1(bytes: ByteArray): ByteArray {
    val out = ByteArray(CC_SHA1_DIGEST_LENGTH)
    out.usePinned { o ->
        if (bytes.isEmpty()) {
            CC_SHA1(null, 0u, o.addressOf(0).reinterpretUByte())
        } else {
            bytes.usePinned { b -> CC_SHA1(b.addressOf(0), bytes.size.convert(), o.addressOf(0).reinterpretUByte()) }
        }
    }
    return out
}

@OptIn(ExperimentalForeignApi::class)
private fun CPointer<ByteVar>.reinterpretUByte(): CPointer<UByteVar> = reinterpret()

actual fun urlDecode(text: String): String = ns(text.replace('+', ' ')).stringByRemovingPercentEncoding ?: text

private val CLOCK = NSDateFormatter().apply {
    dateFormat = "HH:mm:ss.SSS"
    locale = NSLocale(localeIdentifier = "en_US_POSIX")
}

actual fun clockText(epochMs: Long): String = synchronized(CLOCK_LOCK) {
    CLOCK.stringFromDate(NSDate(timeIntervalSinceReferenceDate = epochMs / 1000.0 - NSTimeIntervalSince1970))
}

private val CLOCK_LOCK = SynchronizedObject()

/**
 * A map behind one lock. Its views iterate a snapshot, so iterating never races
 * a writer, but removal through them (iterator.remove, removeAll, retainAll)
 * and Entry.setValue write through to the map, as ConcurrentHashMap's views do.
 */
private class LockedMap<K, V> : AbstractMutableMap<K, V>() {
    val lock = SynchronizedObject()
    private val map = HashMap<K, V>()

    override val size: Int get() = synchronized(lock) { map.size }
    override fun isEmpty(): Boolean = synchronized(lock) { map.isEmpty() }
    override fun containsKey(key: K): Boolean = synchronized(lock) { map.containsKey(key) }
    override fun containsValue(value: V): Boolean = synchronized(lock) { map.containsValue(value) }
    override fun get(key: K): V? = synchronized(lock) { map[key] }
    override fun put(key: K, value: V): V? = synchronized(lock) { map.put(key, value) }
    override fun remove(key: K): V? = synchronized(lock) { map.remove(key) }
    override fun putAll(from: Map<out K, V>) = synchronized(lock) { map.putAll(from) }
    override fun clear() = synchronized(lock) { map.clear() }

    private inner class Entry(override val key: K, private var current: V) : MutableMap.MutableEntry<K, V> {
        override val value: V get() = current
        override fun setValue(newValue: V): V = current.also { put(key, newValue); current = newValue }
    }

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() = object : AbstractMutableSet<MutableMap.MutableEntry<K, V>>() {
            override val size: Int get() = this@LockedMap.size
            override fun add(element: MutableMap.MutableEntry<K, V>): Boolean = throw UnsupportedOperationException()
            override fun iterator(): MutableIterator<MutableMap.MutableEntry<K, V>> =
                WriteThrough(synchronized(lock) { map.entries.map { Entry(it.key, it.value) } }) { this@LockedMap.remove(it.key) }
        }
}

/** Iterates [snapshot]; remove() hands the last element to [onRemove]. */
private class WriteThrough<T>(snapshot: List<T>, private val onRemove: (T) -> Unit) : MutableIterator<T> {
    private val items = snapshot.iterator()
    private var last: T? = null
    private var hasLast = false
    override fun hasNext(): Boolean = items.hasNext()
    override fun next(): T = items.next().also { last = it; hasLast = true }
    override fun remove() {
        check(hasLast) { "next() first" }
        @Suppress("UNCHECKED_CAST")
        onRemove(last as T)
        hasLast = false
    }
}

actual fun <K, V> concurrentMapOf(): MutableMap<K, V> = LockedMap()

actual fun <K, V> MutableMap<K, V>.putIfAbsentAtomic(key: K, value: V): V? {
    val locked = this as? LockedMap<K, V> ?: return get(key) ?: run { put(key, value); null }
    return synchronized(locked.lock) { locked.get(key) ?: run { locked.put(key, value); null } }
}

actual fun <K, V> MutableMap<K, V>.getOrPutAtomic(key: K, make: (K) -> V): V {
    val locked = this as? LockedMap<K, V> ?: return getOrPut(key) { make(key) }
    return synchronized(locked.lock) { locked.get(key) ?: make(key).also { locked.put(key, it) } }
}

actual fun <K, V> MutableMap<K, V>.removeAtomic(key: K, value: V): Boolean {
    val locked = this as? LockedMap<K, V>
    fun removeIfSame() = (get(key) == value && (value != null || containsKey(key))).also { if (it) remove(key) }
    return if (locked == null) removeIfSame() else synchronized(locked.lock) { removeIfSame() }
}

internal actual object WorkingTrack {
    // ponytail: no per-track filing of log lines on iOS yet; a CoroutineContext element can do it later.
    actual fun current(): String? = null
    actual fun element(id: String?): CoroutineContext = EmptyCoroutineContext
}

actual fun platformHttpClient(block: io.ktor.client.HttpClientConfig<*>.() -> Unit): io.ktor.client.HttpClient =
    io.ktor.client.HttpClient(io.ktor.client.engine.darwin.Darwin, block)

/** A set behind one lock; iteration walks a snapshot, removal through it writes through. */
private class LockedSet<T> : AbstractMutableSet<T>() {
    private val lock = SynchronizedObject()
    private val set = HashSet<T>()
    override val size: Int get() = synchronized(lock) { set.size }
    override fun contains(element: T): Boolean = synchronized(lock) { element in set }
    override fun add(element: T): Boolean = synchronized(lock) { set.add(element) }
    override fun remove(element: T): Boolean = synchronized(lock) { set.remove(element) }
    override fun clear() = synchronized(lock) { set.clear() }
    override fun iterator(): MutableIterator<T> = WriteThrough(synchronized(lock) { set.toList() }) { remove(it) }
}

actual fun <T> concurrentSetOf(): MutableSet<T> = LockedSet()

actual fun <K> MutableMap<K, Int>.addAtomic(key: K, delta: Int): Int {
    val locked = this as? LockedMap<K, Int> ?: return ((get(key) ?: 0) + delta).also { put(key, it) }
    return synchronized(locked.lock) { ((locked.get(key) ?: 0) + delta).also { locked.put(key, it) } }
}

// Kotlin code cannot mutate a List; callers already hand over a copy.
actual fun <T> List<T>.unmodifiable(): List<T> = this

actual fun languageDisplayName(code: String, inLanguageTag: String): String =
    NSLocale(localeIdentifier = inLanguageTag.replace('-', '_')).localizedStringForLanguageCode(code) ?: ""

// ponytail: no per-language title-casing rules on iOS (Turkish dotted İ, Dutch IJ); upgrade via NSString.capitalizedStringWithLocale.
actual fun Char.titlecaseIn(languageTag: String): String = titlecase()

@OptIn(ExperimentalForeignApi::class)
actual fun monotonicNanos(): Long = platform.posix.clock_gettime_nsec_np(platform.posix.CLOCK_UPTIME_RAW.convert()).toLong()

/**
 * Keys compared by identity. Entries are bucketed by the key's own equality
 * (equal objects share a bucket) and told apart within it by ===.
 */
private class IdentityMap<K, V> : AbstractMutableMap<K, V>() {
    private class Entry<K, V>(override val key: K, override var value: V) : MutableMap.MutableEntry<K, V> {
        override fun setValue(newValue: V): V = value.also { value = newValue }
    }
    private val buckets = HashMap<K, MutableList<Entry<K, V>>>()
    private var count = 0

    private fun find(key: K): Entry<K, V>? = buckets[key]?.firstOrNull { it.key === key }

    override val size: Int get() = count
    override fun get(key: K): V? = find(key)?.value
    override fun containsKey(key: K): Boolean = find(key) != null
    override fun put(key: K, value: V): V? {
        find(key)?.let { return it.setValue(value) }
        buckets.getOrPut(key) { mutableListOf() } += Entry(key, value)
        count++
        return null
    }
    override fun remove(key: K): V? {
        val bucket = buckets[key] ?: return null
        val i = bucket.indexOfFirst { it.key === key }.takeIf { it >= 0 } ?: return null
        val removed = bucket.removeAt(i)
        if (bucket.isEmpty()) buckets.remove(key)
        count--
        return removed.value
    }
    override fun clear() { buckets.clear(); count = 0 }

    // ponytail: a snapshot view (no removal through it); callers only read and put.
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() = buckets.values.flatten().toMutableSet<MutableMap.MutableEntry<K, V>>()
}

actual fun <K, V> identityMapOf(): MutableMap<K, V> = IdentityMap()

// ponytail: no per-language casing rules on iOS (Turkish i); NSString.uppercaseStringWithLocale is the upgrade.
actual fun String.uppercaseIn(languageTag: String): String = uppercase()
