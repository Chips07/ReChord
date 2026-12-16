package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.posix.getenv
import kotlin.test.AfterTest
import kotlin.test.Test
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CoroutineScope
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import platform.Foundation.NSTemporaryDirectory
import kotlin.test.assertFails
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.io.Buffer
import kotlin.time.TimeSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A track that will not load is tried again, then skipped; never left waiting on Play. */
@OptIn(ExperimentalForeignApi::class)
class IosPlaybackRecoveryTest {
    private val dir = getenv("RECHORD_FIXTURES")?.toKString() ?: error("RECHORD_FIXTURES is not set")

    /** Nothing a test started outlives it (no stand-in left for the real network to take over). */
    @AfterTest
    fun tearDown() {
        IosPlayback.resetForTests()
        IosPlayback.radioForTests = null
        IosPlayback.httpForTests = null
        IosPlayback.stallMs = 30_000L
        IosDownloads.onlineForTests = null
    }

    /** An output that refuses one file and plays the rest; its engine may refuse to start; a load may be held. */
    private class FakeOutput(private val refused: String, var engineStarts: Boolean = true) : IosAudioOutput {
        val loads = mutableListOf<String>()
        var plays = 0
        var gate: CompletableDeferred<Unit>? = null
        private var loaded = false
        override suspend fun load(path: String, song: Song): Boolean {
            loads += path
            gate?.await()
            loaded = path != refused
            return loaded
        }
        var prepared = 0
        override suspend fun prepareNext(path: String, song: Song): Boolean { prepared++; return true }
        override fun clearNext() {}
        override fun play(): Boolean { plays++; return loaded && engineStarts }
        override fun isLoaded() = loaded
        override fun pause() {}
        override fun stop() {}
        override fun seekTo(seconds: Double) {}
        override fun positionSeconds() = 0.0
        override fun durationSeconds() = 1.0
        override fun setCrossfadeSeconds(seconds: Double) {}
        override fun setAutomix(enabled: Boolean) {}
        override fun setPhraseBars(bars: Int) {}
        var mixes = 0
        override fun mixNow(id: String, seconds: Double): Boolean { mixes++; return true }
        override fun route() = IosOutputRoute("", false, false, false, 0, 0, 0, "", 0, 0, 0.0, false)
        override fun endSession() {}
        override fun setTransport(hasNext: Boolean, hasPrevious: Boolean) {}
        override fun setEqualizer(enabled: Boolean, kinds: List<Int>, frequenciesHz: List<Float>, gainsDb: List<Float>, qs: List<Float>, preampDb: Float) {}
    }

    /** The main run loop turns (IosPlayback works on Main) until [done] or [seconds] pass. */
    private fun pumpUntil(seconds: Double, done: () -> Boolean) {
        val started = TimeSource.Monotonic.markNow()
        while (!done() && started.elapsedNow().inWholeMilliseconds < seconds * 1000) {
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.05))
        }
    }

    private fun local(name: String, title: String) =
        Song(videoId = "local:$title", title = title, artist = "", thumbnailUrl = null, localPath = "$dir/$name")

    @Test
    fun aTrackThatWillNotLoadIsTriedAgainThenSkipped() {
        val bad = "$dir/chirp.mp3"
        val output = FakeOutput(refused = bad)
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.mp3", "broken"), local("chirp.webm", "fine")), 0)
        pumpUntil(10.0) { IosPlayback.state.value.current == 1 && !IosPlayback.state.value.loading }
        val s = IosPlayback.state.value
        assertEquals(2, output.loads.count { it == bad }, "loads of the broken track (one try, one retry)")
        assertEquals(1, s.current, "moved on to the next track")
        assertTrue(s.playing, "the next track plays")
        assertTrue(s.status.startsWith("Playing") || "Skipped" in s.status, "status ${s.status}")
    }

    @Test
    fun aLastTrackThatWillNotLoadStopsAndPlayTriesItAgain() {
        val bad = "$dir/chirp.mp3"
        val output = FakeOutput(refused = bad)
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.mp3", "broken")), 0)
        pumpUntil(10.0) { output.loads.size >= 2 && !IosPlayback.state.value.loading }
        assertEquals(2, output.loads.size, "one try and one retry")
        assertTrue("Couldn't play" in IosPlayback.state.value.status, "status ${IosPlayback.state.value.status}")
        // Play on the failed track loads it again rather than doing nothing.
        assertTrue(IosPlayback.resume(), "Play did nothing")
        pumpUntil(10.0) { output.loads.size >= 3 }
        assertTrue(output.loads.size >= 3, "Play did not load the track again")
    }

    @Test
    fun fourTracksInARowThatWillNotLoadStopThePlayback() {
        val bad = "$dir/chirp.mp3"
        val output = FakeOutput(refused = bad)
        IosPlayback.install(output)
        val broken = (1..5).map { local("chirp.mp3", "broken $it") }
        IosPlayback.play(broken + local("chirp.webm", "fine"), 0)
        pumpUntil(30.0) { "Couldn't play broken 4" in IosPlayback.state.value.status }
        val s = IosPlayback.state.value
        assertTrue("Couldn't play broken 4" in s.status, "status ${s.status}")
        assertEquals(3, s.current, "stopped at the fourth")
        assertEquals(8, output.loads.size, "two loads for each of four tracks, none after")
        assertTrue(!s.playing)
    }

    /** iOS refusing the audio (a call) is not the track's fault: it stays, loaded and paused. */
    @Test
    fun anEngineThatWillNotStartSkipsNothing() {
        val output = FakeOutput(refused = "none", engineStarts = false)
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one"), local("chirp.m4a", "two")), 0)
        pumpUntil(10.0) { !IosPlayback.state.value.loading && output.plays > 0 }
        pumpUntil(2.0) { false }
        val s = IosPlayback.state.value
        assertEquals(0, s.current, "moved on")
        assertEquals(1, output.loads.size, "loaded again")
        assertTrue(!s.playing)
        assertTrue("could not start" in s.status, "status ${s.status}")
        // Play once iOS gives the audio back: the loaded track starts, not reloaded.
        output.engineStarts = true
        assertTrue(IosPlayback.resume())
        assertEquals(1, output.loads.size, "Play reloaded a loaded track")
        assertTrue(IosPlayback.state.value.playing)
    }

    /** Pause (or headphones out) while a track loads: it loads, and stays paused. */
    @Test
    fun aPauseDuringALoadIsKept() {
        val output = FakeOutput(refused = "none")
        output.gate = CompletableDeferred()
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { output.loads.isNotEmpty() }
        IosPlayback.pause()
        output.gate?.complete(Unit)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        assertEquals(0, output.plays, "it started anyway")
        assertTrue(!IosPlayback.state.value.playing)
        assertTrue(output.isLoaded(), "not loaded")
    }

    /** A download that keeps coming, however slowly, is not cut off; one that stops is. */
    @Test
    fun onlyAStalledDownloadFails() = runBlocking {
        val slow = IosPlayback.stallGuard(300) { progress ->
            repeat(10) { delay(100); progress() } // a second in all, never 300 ms without news
            "done"
        }
        assertEquals("done", slow)
        val error = assertFails { IosPlayback.stallGuard(300) { _ -> delay(2_000); "never" } }
        assertTrue("no data" in (error.message ?: ""), "failed with ${error.message}")
    }

    /** A song with a YouTube-style id (AutoPlay asks about it) whose file is a fixture. */
    private fun tube(id: String, name: String = "chirp.webm") =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, localPath = "$dir/$name")

    /** The shown play state is the wish during a load, and toggling acts on what it shows. */
    @Test
    fun theGlyphAndAToggleAgreeDuringALoad() {
        val output = FakeOutput(refused = "none")
        output.gate = CompletableDeferred()
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { output.loads.isNotEmpty() }
        assertTrue(IosPlayback.state.value.loading)
        assertTrue(IosPlayback.state.value.playing, "a load asked to play shows Pause")
        IosPlayback.toggle() // the glyph says Pause: it pauses
        assertTrue(!IosPlayback.state.value.playing, "the toggle did not pause")
        output.gate?.complete(Unit)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        assertEquals(0, output.plays, "it started although paused")
        assertTrue(!IosPlayback.state.value.playing)
    }

    /** Pause during a load, then Play: it starts once loaded. */
    @Test
    fun playAfterAPauseDuringALoadStartsItOnceLoaded() {
        val output = FakeOutput(refused = "none")
        output.gate = CompletableDeferred()
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { output.loads.isNotEmpty() }
        IosPlayback.toggle()
        IosPlayback.toggle()
        assertTrue(IosPlayback.state.value.playing, "Play during the load not shown")
        output.gate?.complete(Unit)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        assertEquals(1, output.plays, "not started once loaded")
        assertTrue(IosPlayback.state.value.playing)
    }

    /** After the engine refused a start, the track was readied all the same: its next is prepared. */
    @Test
    fun anEngineRefusalStillPreparesTheNextTrack() {
        val output = FakeOutput(refused = "none", engineStarts = false)
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one"), local("chirp.m4a", "two")), 0)
        pumpUntil(10.0) { !IosPlayback.state.value.loading && output.prepared > 0 }
        assertTrue(output.prepared > 0, "the next track was not prepared")
        output.engineStarts = true
        assertTrue(IosPlayback.resume())
        assertTrue(IosPlayback.state.value.playing)
    }

    /** AutoPlay that failed offline asks again once the network is back. */
    @Test
    fun autoPlayAsksAgainWhenTheNetworkIsBack() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosDownloads.onlineForTests = false
        IosPlayback.radioForTests = { null }
        try {
            IosPlayback.play(listOf(tube("seedSong01")), 0)
            pumpUntil(5.0) { !IosPlayback.state.value.loading }
            pumpUntil(0.5) { false }
            assertEquals(1, IosPlayback.state.value.queue.size, "added while offline")
            assertEquals(0, IosPlayback.autoplayRetriesForTests, "a look-up offline counted as a try")
            IosDownloads.onlineForTests = true
            IosPlayback.radioForTests = { listOf(tube("radioSong01"), tube("radioSong02")) }
            IosPlayback.networkBack()
            pumpUntil(5.0) { IosPlayback.state.value.queue.size > 1 }
            assertEquals(3, IosPlayback.state.value.queue.size, "AutoPlay did not ask again")
        } finally {
            IosDownloads.onlineForTests = null
            IosPlayback.radioForTests = null
        }
    }

    /** Pause during AutoPlay's wait at the end, then Play: the new track plays, not the old one again. */
    @Test
    fun playAfterAPausedAutoPlayWaitPlaysTheNewTrack() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        val answer = CompletableDeferred<List<Song>>()
        IosPlayback.radioForTests = { answer.await() }
        try {
            IosPlayback.play(listOf(tube("seedSong02")), 0)
            pumpUntil(5.0) { !IosPlayback.state.value.loading }
            IosPlayback.onEnded() // the track ended while AutoPlay is still asking
            IosPlayback.pause()
            answer.complete(listOf(tube("radioSong03", "chirp.m4a")))
            pumpUntil(5.0) { IosPlayback.state.value.current == 1 && !IosPlayback.state.value.loading }
            assertEquals(1, IosPlayback.state.value.current, "the new track was not readied")
            assertTrue(!IosPlayback.state.value.playing, "it started although paused")
            val plays = output.plays
            assertTrue(IosPlayback.resume())
            assertEquals(1, IosPlayback.state.value.current, "Play went back to the old track")
            assertTrue(output.plays > plays)
            assertTrue(output.loads.last().endsWith("chirp.m4a"), "the new track is not the one loaded")
        } finally {
            IosPlayback.radioForTests = null
        }
    }

    /** The download's copy counts every few bytes as progress: a slow stream outlives the stall guard. */
    @Test
    fun aSlowStreamKeepsTheStallGuardQuiet() = runBlocking {
        val channel = ByteChannel()
        val out = Buffer()
        coroutineScope {
            launch {
                repeat(10) { delay(100); channel.writeFully(ByteArray(1024)); channel.flush() } // 1 KiB a tenth of a second
                channel.flushAndClose()
            }
            val got = IosPlayback.stallGuard(300) { progress -> IosPlayback.copyBody(channel, out, ByteArray(16 * 1024), progress) }
            assertEquals(10 * 1024L, got)
        }
    }

    /** Paused, Next with Mix on skip loads the next track; it does not start a blend nobody hears. */
    @Test
    fun nextWhilePausedLoadsRatherThanMixes() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        val mixOnSkip = IosPlayback.state.value.mixOnSkip
        if (!mixOnSkip) IosPlayback.toggleMixOnSkip()
        try {
            IosPlayback.play(listOf(local("chirp.webm", "one"), local("chirp.m4a", "two")), 0)
            pumpUntil(5.0) { !IosPlayback.state.value.loading && output.prepared > 0 }
            pumpUntil(0.5) { false }
            IosPlayback.pause()
            assertTrue(IosPlayback.next())
            pumpUntil(5.0) { IosPlayback.state.value.current == 1 && !IosPlayback.state.value.loading }
            assertEquals(0, output.mixes, "a blend started while paused")
            assertEquals(1, IosPlayback.state.value.current)
            assertTrue(output.loads.last().endsWith("chirp.m4a"), "the next track was not loaded")
            assertTrue(IosPlayback.state.value.playing)
        } finally {
            if (IosPlayback.state.value.mixOnSkip != mixOnSkip) IosPlayback.toggleMixOnSkip()
        }
    }

    @Test
    fun aCallWhilePlayingResumesAfterIt() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        val plays = output.plays
        IosPlayback.interruptionBegan()
        // During the call the glyph shows that sound comes back after it (invariant 6).
        assertTrue(IosPlayback.state.value.playing, "the glyph should show it comes back")
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(IosPlayback.state.value.playing, "not resumed")
        assertTrue(output.plays > plays)
    }

    @Test
    fun aCallWhilePausedStaysPaused() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        IosPlayback.pause()
        val plays = output.plays
        IosPlayback.interruptionBegan()
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(!IosPlayback.state.value.playing, "resumed although paused before the call")
        assertEquals(plays, output.plays)
    }

    @Test
    fun aCallDuringALoadResumesOnceItEnds() {
        val output = FakeOutput(refused = "none")
        output.gate = CompletableDeferred()
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { output.loads.isNotEmpty() }
        IosPlayback.interruptionBegan()
        output.gate?.complete(Unit)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        assertEquals(0, output.plays, "played during the call")
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(IosPlayback.state.value.playing, "not resumed after the call")
        assertEquals(1, output.plays)
    }

    @Test
    fun playDuringACallPlaysAfterIt() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        IosPlayback.pause()
        IosPlayback.interruptionBegan()
        output.engineStarts = false // the call holds the audio
        IosPlayback.resume()
        assertTrue(IosPlayback.state.value.playing, "the glyph should show it plays after the call")
        output.engineStarts = true
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(IosPlayback.state.value.playing, "the Play during the call was lost")
    }

    /** Play during the paused end-of-queue wait leaves it to the wait: the ended track does not start over. */
    @Test
    fun playDuringTheEndWaitWaitsForAutoPlay() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        val answer = CompletableDeferred<List<Song>>()
        IosPlayback.radioForTests = { answer.await() }
        IosPlayback.play(listOf(tube("seedSong04")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        IosPlayback.onEnded()
        IosPlayback.pause()
        val plays = output.plays
        assertTrue(IosPlayback.resume())
        assertEquals(plays, output.plays, "the ended track started over")
        answer.complete(listOf(tube("radioSong05", "chirp.m4a")))
        pumpUntil(5.0) { IosPlayback.state.value.current == 1 && !IosPlayback.state.value.loading }
        assertTrue(output.loads.last().endsWith("chirp.m4a"))
        assertTrue(output.plays > plays, "the new track did not play")
    }

    /** A fake media server: [bytes] in 1 KiB pieces [every] ms apart, optionally silent for [stall] ms halfway. */
    private class Trickle(val bytes: ByteArray, val every: Long, val stall: Long = 0) : HttpClientEngineBase("trickle") {
        override val config = HttpClientEngineConfig()

        @OptIn(InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
            val (from, to) = data.headers["Range"]!!.removePrefix("bytes=").split("-").map(String::toInt)
            val end = minOf(to, bytes.size - 1)
            val body = io.ktor.utils.io.ByteChannel()
            val context = callContext()
            CoroutineScope(context).launch {
                var at = from
                while (at <= end) {
                    if (stall > 0 && at >= bytes.size / 2 && at - 1024 < bytes.size / 2) delay(stall)
                    delay(every)
                    val n = minOf(1024, end - at + 1)
                    body.writeFully(bytes, at, at + n)
                    body.flush()
                    at += n
                }
                body.flushAndClose()
            }
            return HttpResponseData(
                HttpStatusCode.PartialContent, GMTDate(), headersOf("Content-Range", "bytes $from-$end/${bytes.size}"),
                HttpProtocolVersion.HTTP_1_1, body, context,
            )
        }
    }

    /** Through download() itself: a stream that keeps coming is fetched whole; one that goes silent fails. */
    @Test
    fun downloadFailsOnlyOnAStall() = runBlocking {
        val bytes = ByteArray(20 * 1024) { (it * 31).toByte() }
        val dest = NSTemporaryDirectory() + "rechord-trickle.bin"
        SystemFileSystem.delete(Path(dest), mustExist = false)
        IosPlayback.stallMs = 300
        IosPlayback.httpForTests = HttpClient(Trickle(bytes, every = 100)) // 2 s in all, never 300 ms silent
        IosPlayback.download("https://media.invalid/a", emptyMap(), dest)
        val got = SystemFileSystem.source(Path(dest)).buffered().use { it.readByteArray() }
        assertTrue(got.contentEquals(bytes), "the file is not what was sent")
        IosPlayback.httpForTests = HttpClient(Trickle(bytes, every = 20, stall = 1_000))
        val error = assertFails { IosPlayback.download("https://media.invalid/b", emptyMap(), dest + ".2") }
        assertTrue("no data" in (error.message ?: ""), "failed with ${error.message}")
    }

    /** A song picked during a call (iOS refuses the start) plays once the call ends. */
    @Test
    fun aPickDuringACallPlaysAfterIt() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one"), local("chirp.m4a", "two")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        IosPlayback.pause() // paused when the call comes: only the pick during it asks for sound after
        IosPlayback.interruptionBegan()
        output.engineStarts = false
        IosPlayback.jumpTo(1)
        pumpUntil(5.0) { IosPlayback.state.value.current == 1 && !IosPlayback.state.value.loading }
        assertTrue(IosPlayback.state.value.playing, "the glyph should say it plays after the call")
        val plays = output.plays
        output.engineStarts = true
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(IosPlayback.state.value.playing)
        assertTrue(output.plays > plays, "the pick did not play after the call")
        assertEquals(1, IosPlayback.state.value.current)
    }

    /** A retry of the second copy of a song queued twice retries that copy, not the first. */
    @Test
    fun aRetryKeepsToTheCopyThatFailed() {
        val bad = "$dir/chirp.mp3"
        val output = FakeOutput(refused = bad)
        IosPlayback.install(output)
        val a = local("chirp.mp3", "twice")
        IosPlayback.play(listOf(a, local("chirp.webm", "b"), local("chirp.m4a", "c"), a), 1)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        val before = output.loads.size
        IosPlayback.jumpTo(3)
        pumpUntil(10.0) { "Couldn't play" in IosPlayback.state.value.status }
        val after = output.loads.drop(before)
        assertEquals(listOf(bad, bad), after, "loads after the pick")
        assertEquals(3, IosPlayback.state.value.current, "the retry went to the other copy")
    }

    /** Two interruptions before the end of the first keep the resume the first recorded. */
    @Test
    fun aSecondInterruptionKeepsTheResume() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        IosPlayback.interruptionBegan()
        IosPlayback.interruptionBegan()
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(IosPlayback.state.value.playing, "the second began lost the resume")
    }

    /** During a call the glyph shows whether sound comes back, and a tap on it cancels that. */
    @Test
    fun aTapDuringACallCancelsTheResume() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        IosPlayback.play(listOf(local("chirp.webm", "one")), 0)
        pumpUntil(5.0) { !IosPlayback.state.value.loading }
        IosPlayback.interruptionBegan()
        assertTrue(IosPlayback.state.value.playing, "the glyph should show it comes back")
        IosPlayback.toggle()
        assertTrue(!IosPlayback.state.value.playing)
        val plays = output.plays
        IosPlayback.interruptionEnded(shouldResume = true)
        assertTrue(!IosPlayback.state.value.playing, "resumed after the listener cancelled it")
        assertEquals(plays, output.plays)
    }

    /** Next during a call (Mix on skip, the next track prepared) loads rather than blends into silence. */
    @Test
    fun nextDuringACallDoesNotBlend() {
        val output = FakeOutput(refused = "none")
        IosPlayback.install(output)
        val mixOnSkip = IosPlayback.state.value.mixOnSkip
        if (!mixOnSkip) IosPlayback.toggleMixOnSkip()
        try {
            IosPlayback.play(listOf(local("chirp.webm", "one"), local("chirp.m4a", "two")), 0)
            pumpUntil(5.0) { !IosPlayback.state.value.loading && output.prepared > 0 }
            pumpUntil(0.5) { false }
            IosPlayback.interruptionBegan()
            output.engineStarts = false // the call holds the audio
            assertTrue(IosPlayback.next())
            pumpUntil(5.0) { IosPlayback.state.value.current == 1 && !IosPlayback.state.value.loading }
            assertEquals(0, output.mixes, "a blend started during the call")
            IosPlayback.interruptionEnded(shouldResume = false)
            val s = IosPlayback.state.value
            assertTrue(!s.playing, "Pause shown with no sound after the call")
            assertTrue("Playing" !in s.status, "status ${s.status}")
        } finally {
            if (IosPlayback.state.value.mixOnSkip != mixOnSkip) IosPlayback.toggleMixOnSkip()
        }
    }
}
