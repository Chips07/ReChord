package com.music.bitchord.data

import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/**
 * Milliseconds on a monotonic clock. The phone installs
 * `SystemClock.elapsedRealtime`, which keeps counting through deep sleep; the
 * desktop keeps the JVM's own.
 */
object MonotonicClock {
    // On the JVM TimeSource.Monotonic reads System.nanoTime().
    private val origin = TimeSource.Monotonic.markNow()

    @Volatile
    var nowMs: () -> Long = { origin.elapsedNow().inWholeMilliseconds }
}
