package com.music.bitchord.ios

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.timeIntervalSince1970

/**
 * The size cap on the played-tracks cache (Caches/media), least recently used
 * out first, as the desktop's media cache trims. A file's modification date
 * marks its last use: APFS does not keep access times, so a reused file is
 * touched. Trimmed after each write, the only moment it can be over the cap.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosMediaCache {
    private val steps = listOf(512, 1024, 2048, 4096, 8192)
    val MIN_LIMIT_MB = steps.first()
    val MAX_LIMIT_MB = steps.last()
    private val _limitMb = MutableStateFlow(IosPrefs.int("cacheLimitMb", 2048))
    val limitMb: StateFlow<Int> = _limitMb.asStateFlow()

    private val files get() = NSFileManager.defaultManager

    /** One step up or down the sizes, stopping at either end rather than wrapping round. Main thread. */
    fun step(up: Boolean) {
        val at = steps.indexOf(_limitMb.value).takeIf { it >= 0 } ?: steps.indexOf(2048)
        val next = steps[(at + if (up) 1 else -1).coerceIn(0, steps.lastIndex)]
        _limitMb.value = next
        IosPrefs.putInt("cacheLimitMb", next)
    }

    /** Marks [path] as just used. */
    fun touch(path: String) {
        files.setAttributes(mapOf(NSFileModificationDate to NSDate()), ofItemAtPath = path, error = null)
    }

    fun sizeBytes(dir: String): Long = entries(dir).sumOf { it.size }

    /** A file of a kept track: any file named "<id>.", whatever its suffix. */
    private fun kept(path: String, keep: Set<String>) =
        path.endsWith(".part") || path.substringAfterLast('/').substringBefore('.') in keep

    /** Drops the least recently used files until the cache fits, never one of a [keep] id (playing, prepared, fetching). */
    fun trim(dir: String, keep: Set<String>) {
        val all = entries(dir)
        var total = all.sumOf { it.size }
        val limit = _limitMb.value.toLong() * 1024 * 1024
        if (total <= limit) return
        for (entry in all.sortedBy { it.usedAt }) {
            if (total <= limit) break
            if (kept(entry.path, keep)) continue
            if (files.removeItemAtPath(entry.path, error = null)) total -= entry.size
        }
    }

    /** Everything but [keep] thrown away; returns the bytes freed. */
    fun clear(dir: String, keep: Set<String>): Long {
        var freed = 0L
        for (entry in entries(dir)) {
            if (kept(entry.path, keep)) continue
            if (files.removeItemAtPath(entry.path, error = null)) freed += entry.size
        }
        return freed
    }

    private class Entry(val path: String, val size: Long, val usedAt: Double)

    private fun entries(dir: String): List<Entry> =
        (files.contentsOfDirectoryAtPath(dir, error = null) ?: emptyList<Any>()).mapNotNull { name ->
            val path = "$dir/$name"
            val attributes = files.attributesOfItemAtPath(path, error = null) ?: return@mapNotNull null
            val size = (attributes[NSFileSize] as? NSNumber)?.longLongValue ?: 0L
            val usedAt = (attributes[NSFileModificationDate] as? NSDate)?.timeIntervalSince1970 ?: 0.0
            Entry(path, size, usedAt)
        }
}
