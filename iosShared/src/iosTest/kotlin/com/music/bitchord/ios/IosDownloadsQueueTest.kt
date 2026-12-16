package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CompletableDeferred
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "Download all" queues: a few at a time, the rest waiting, and Stop ends them all. */
class IosDownloadsQueueTest {
    private val songs = (1..5).map { Song("queuetest0$it", "Song $it", "Artist", null) }

    @AfterTest
    fun tearDown() {
        IosDownloads.stop(songs.map { it.videoId })
        IosDownloads.fetchForTests = null
        IosDownloads.copyHookForTests = null
        IosDownloads.tasks = null
        IosDownloads.onForeground() // no pause left over for the next test (nothing of these is pending)
        pump()
    }

    /** Runs the main loop a while: the downloads' scope lives on it. */
    private fun pump(seconds: Double = 0.3) {
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(seconds))
    }

    @Test
    fun aLongListRunsAFewAtATimeAndStopEndsQueuedAndRunning() {
        var running = 0
        var most = 0
        val started = mutableListOf<String>()
        val hold = CompletableDeferred<Unit>()
        IosDownloads.fetchForTests = { song ->
            started += song.videoId
            running++
            most = maxOf(most, running)
            try {
                hold.await()
                error("never reached")
            } finally {
                running--
            }
        }
        songs.forEach(IosDownloads::download)
        pump()
        // All five are taken (busy), but only MAX_PARALLEL fetch; the rest wait their turn.
        assertEquals(songs.map { it.videoId }.toSet(), IosDownloads.busy.value.filter { it.startsWith("queuetest") }.toSet())
        assertEquals(IosDownloads.MAX_PARALLEL, started.size, "only the first ones started: $started")
        assertEquals(IosDownloads.MAX_PARALLEL, most)

        IosDownloads.stop(songs.map { it.videoId })
        pump()
        // Stopped: nothing busy, nothing running, and the waiting ones never started.
        assertTrue(IosDownloads.busy.value.none { it.startsWith("queuetest") }, "still busy: ${IosDownloads.busy.value}")
        assertEquals(0, running)
        assertEquals(IosDownloads.MAX_PARALLEL, started.size)
    }

    @Test
    fun stopThenDownloadAgainKeepsTheNewDownloadBusy() {
        val song = songs.first()
        IosDownloads.fetchForTests = { kotlinx.coroutines.awaitCancellation() }
        IosDownloads.download(song)
        pump()
        IosDownloads.stop(listOf(song.videoId))
        IosDownloads.download(song) // at once: the stopped one is still unwinding
        pump()
        // The stopped download's end must not take the new one's busy mark.
        assertTrue(song.videoId in IosDownloads.busy.value, "the new download lost its busy mark")
    }

    @Test
    fun theNextWaitingOneStartsWhenOneEnds() {
        val started = mutableListOf<String>()
        val gates = songs.associate { it.videoId to CompletableDeferred<Unit>() }
        IosDownloads.fetchForTests = { song ->
            started += song.videoId
            gates.getValue(song.videoId).await()
            error("the copy is not under test")
        }
        songs.take(3).forEach(IosDownloads::download)
        pump()
        assertEquals(2, started.size)
        gates.getValue(started.first()).complete(Unit) // the first ends (as a failed try)
        pump()
        assertEquals(3, started.size, "the third took the freed place: $started")
    }

    @Test
    fun outOfBackgroundTimeTheWaitingOnesWaitForTheReturnToTheApp() {
        val started = mutableListOf<String>()
        val expire = mutableMapOf<String, () -> Unit>()
        IosDownloads.tasks = object : IosBackgroundTasks {
            override fun begin(name: String, onExpired: () -> Unit): Long {
                expire[name.removePrefix("download ")] = onExpired
                return expire.size.toLong()
            }
            override fun end(id: Long) {}
        }
        IosDownloads.isAppActive = { true }
        IosDownloads.fetchForTests = { song -> started += song.videoId; kotlinx.coroutines.awaitCancellation() }
        try {
            songs.take(3).forEach(IosDownloads::download)
            pump()
            assertEquals(2, started.size)
            // iOS's time runs out for the first: it stops, and neither it nor the waiting third
            // takes the freed place (they would start with no time left).
            expire.getValue(started.first()).invoke()
            pump()
            assertEquals(2, started.size, "started with no background time: $started")
            assertEquals(setOf(started[1]), IosDownloads.busy.value.filter { it.startsWith("queuetest") }.toSet())
            // Back in front: what waited goes on, as many as there is room for.
            IosDownloads.onForeground()
            pump()
            assertEquals(3, started.size, "nothing resumed: $started")
        } finally {
            IosDownloads.isAppActive = { platform.UIKit.UIApplication.sharedApplication.applicationState == platform.UIKit.UIApplicationState.UIApplicationStateActive }
        }
    }

    @Test
    fun aPinHeldTwiceStaysUntilBothLetGo() {
        // A stopped download still copying and a new one for the same id each pin it: the first
        // to finish must not unpin the other's file.
        val id = "queuetest-pin"
        IosPlayback.pin(id)
        IosPlayback.pin(id)
        IosPlayback.unpin(id)
        assertTrue(IosPlayback.isPinned(id), "one pin left")
        IosPlayback.unpin(id)
        assertTrue(!IosPlayback.isPinned(id), "none left")
        IosPlayback.unpin(id) // one too many: nothing to undo, and no harm
        assertTrue(!IosPlayback.isPinned(id))
    }

    @Test
    @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
    fun aStoppedRunFinishingAfterANewOneLeavesTheDownloadInPlace() {
        val song = songs.first()
        val id = song.videoId
        val fm = platform.Foundation.NSFileManager.defaultManager
        // The source file a fetch would have left in the cache.
        val source = platform.Foundation.NSTemporaryDirectory() + "queuetest-source.m4a"
        fm.createFileAtPath(source, contents = null, attributes = null)
        val paused = CompletableDeferred<Unit>()
        var copies = 0
        IosDownloads.fetchForTests = { source }
        // Run A stops between its copy and putting it in place; later runs go straight through.
        IosDownloads.copyHookForTests = { if (++copies == 1) paused.await() }
        try {
            IosDownloads.download(song)
            pump()
            assertEquals(1, copies, "run A has copied and waits")
            IosDownloads.stop(listOf(id)) // can't stop that step
            IosDownloads.download(song) // run B, while A still holds its copy
            pump()
            assertEquals(2, copies, "run B copied")
            val placed = IosDownloads.fileFor(id)
            assertTrue(placed != null && fm.fileExistsAtPath(placed), "run B's download is in place")
            paused.complete(Unit) // run A goes on
            pump()
            // Run A must not take run B's file away: the index names a file that is there.
            val after = IosDownloads.fileFor(id)
            assertTrue(after != null && fm.fileExistsAtPath(after), "the indexed file is gone: $after")
            assertTrue(!IosPlayback.isPinned(id), "left pinned")
            assertTrue(id !in IosDownloads.busy.value, "left busy")
        } finally {
            paused.complete(Unit) // a failed check must not leave run A holding a place and a pin
            pump()
            IosDownloads.remove(id)
            fm.removeItemAtPath(source, error = null)
            pump()
        }
    }
}
