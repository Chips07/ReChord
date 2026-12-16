package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource

class IosPlaybackResolveTest {
    /** A stream look-up that never answers fails the track after its time and one more try. */
    @Test
    fun aResolveThatNeverAnswersFailsInTime() = runBlocking {
        var calls = 0
        IosPlayback.resolveTimeoutMs = 300
        IosPlayback.resolveForTests = { calls++; awaitCancellation() }
        try {
            val started = TimeSource.Monotonic.markNow()
            val result = runCatching { IosPlayback.fetchForTests(Song("dQw4w9WgXcQ", "never", "", null)) }
            val took = started.elapsedNow().inWholeMilliseconds
            assertTrue(result.isFailure, "it played")
            assertEquals("the stream could not be found in time", result.exceptionOrNull()?.message)
            assertEquals(2, calls, "tries")
            // The source look-up's own budget may come first; the two resolves add 600 ms.
            assertTrue(took < 15_000, "took $took ms")
        } finally {
            IosPlayback.resolveForTests = null
            IosPlayback.resolveTimeoutMs = 20_000
        }
    }
}
