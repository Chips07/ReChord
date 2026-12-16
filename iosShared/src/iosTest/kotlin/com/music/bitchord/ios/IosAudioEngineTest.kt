@file:OptIn(ExperimentalForeignApi::class)

package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.TransitionTrackInfo
import com.music.bitchord.playback.smart.planTransition
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.get
import kotlinx.cinterop.toKString
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSLock
import platform.posix.getenv
import platform.posix.usleep

/**
 * The engine's stream as a sink sees it. The sink plays what it is given either at once ([auto])
 * or only as far as the test lets it ([consumeTo]), so the 0.4 s the engine writes ahead is real:
 * seeks, resets and clears can land inside it, as on a phone.
 */
class IosAudioEngineTest {
    private class ControlledSink : IosPcmSink {
        val rates = ArrayList<Int>()
        private val lock = NSLock()
        private var samples = FloatArray(1 shl 20)
        private var frames = 0
        private var consumed = 0L
        private var epoch = 0L
        var auto = true

        fun take(): FloatArray = locked { samples.copyOf(frames * 2) }
        val written: Int get() = locked { frames }
        fun consumeTo(frame: Long): Unit = locked { consumed = minOf(frame, frames.toLong()) }

        /** As Swift's reset after iOS stopped the engine: the queue gone, counters back to 0. */
        fun dropByIos(): Pair<Long, Long> = locked {
            val report = playedLocked() to epoch
            frames = 0
            consumed = 0
            epoch++
            report
        }

        private fun <T> locked(block: () -> T): T {
            lock.lock()
            try { return block() } finally { lock.unlock() }
        }

        private fun playedLocked() = if (auto) frames.toLong() else consumed

        override fun configure(sampleRate: Int) {
            rates += sampleRate
            flush()
        }
        override fun write(samples: CPointer<FloatVar>, frames: Int): Unit = locked {
            val need = (this.frames + frames) * 2
            if (need > this.samples.size) this.samples = this.samples.copyOf(need * 2)
            for (i in 0 until frames * 2) this.samples[this.frames * 2 + i] = samples[i]
            this.frames += frames
        }
        override fun queuedFrames(): Long = locked { frames - playedLocked() }
        override fun playedFrames(): Long = locked { playedLocked() }
        override fun start(): Boolean = true
        override fun pause() {}
        override fun flush() {
            locked {
                frames = 0
                consumed = 0
                epoch++
            }
        }
        override fun epoch(): Long = locked { epoch }
        override fun endSession() {}
        override fun transport(hasNext: Boolean, hasPrevious: Boolean) {}
        override fun setEqualizer(enabled: Boolean, kinds: List<Int>, frequenciesHz: List<Float>, gainsDb: List<Float>, qs: List<Float>, preampDb: Float) {}
        override fun route() = IosOutputRoute("", false, false, false, 0, 0, 0, "", 0, 0, 0.0, false)
        override fun nowPlaying(title: String, artist: String, artworkUrl: String?, durationSeconds: Double, elapsedSeconds: Double, playing: Boolean) {}
    }

    private companion object {
        /** One engine, one sink: the engine is a singleton with one audio thread. */
        val sink = ControlledSink().also { IosAudioEngine.install(it) }
    }

    private val dir = getenv("RECHORD_FIXTURES")?.toKString() ?: error("RECHORD_FIXTURES is not set")

    private fun decode(name: String): FloatArray {
        val d = IosDecoder.open("$dir/$name").getOrThrow()
        val out = ArrayList<Float>()
        val block = FloatArray(2048)
        while (true) {
            val n = d.read(block, 1024)
            if (n == 0) break
            for (i in 0 until n * 2) out += block[i]
        }
        d.close()
        return out.toFloatArray()
    }

    private fun song(name: String) = Song(videoId = name, title = name, artist = "", thumbnailUrl = null)

    /** Waits until the stream has stopped growing. */
    private fun settle(): FloatArray {
        var last = -1
        var still = 0
        repeat(500) {
            usleep(10_000u)
            val now = sink.written
            if (now == last) { if (++still >= 30) return sink.take() } else still = 0
            last = now
        }
        return sink.take()
    }

    /** Until the engine has restarted the stream (a flush after [epoch]), not a guessed while. */
    private fun awaitFlushAfter(epoch: Long) {
        repeat(500) { if (sink.epoch() <= epoch) usleep(10_000u) }
        assertTrue(sink.epoch() > epoch, "the engine never restarted the stream")
    }

    /** Until the engine's open decoders come to [count]. */
    private fun awaitOpenTracks(count: Int) {
        repeat(500) { if (IosAudioEngine.openTracks != count) usleep(10_000u) }
    }

    /** Lets the sink play up to [frame], a block at a time, so the engine keeps writing ahead. */
    private fun playTo(frame: Long) {
        var at = 0L
        while (at < frame) {
            at = minOf(frame, at + 2_048)
            sink.consumeTo(at)
            usleep(3_000u)
        }
        usleep(50_000u)
    }

    private fun start(first: String, second: String? = null, crossfade: Double = 0.0, auto: Boolean = true) = runBlocking {
        IosAudioEngine.stop()
        settle()
        sink.auto = auto
        IosAudioEngine.setAutomix(false)
        IosAudioEngine.setCrossfadeSeconds(crossfade)
        assertTrue(IosAudioEngine.load("$dir/$first", song(first)))
        if (second != null) assertTrue(IosAudioEngine.prepareNext("$dir/$second", song(second)))
        assertTrue(IosAudioEngine.play())
    }

    private fun assertSame(expected: FloatArray, from: Int, actual: FloatArray, at: Int, frames: Int, what: String) {
        assertTrue(actual.size >= (at + frames) * 2, "$what: only ${actual.size / 2} frames")
        var worst = 0f
        for (i in 0 until frames * 2) worst = maxOf(worst, abs(expected[from * 2 + i] - actual[at * 2 + i]))
        assertTrue(worst < 1e-3f, "$what differs by $worst")
    }

    @Test
    fun gaplessJoinsAreTheTwoDecodesBackToBack() {
        for (name in listOf("sine.webm", "chirp.m4a", "chirp.mp3")) {
            val one = decode(name)
            start(name, name)
            val joined = settle()
            assertEquals(one.size, joined.size / 2, "$name frames")
            assertSame(one, 0, joined, 0, one.size / 2, "$name first copy")
            assertSame(one, 0, joined, one.size / 2, one.size / 2, "$name second copy")
        }
        IosAudioEngine.stop()
    }

    @Test
    fun aCrossfadeIntoAnotherRateIsOneStreamWithoutClicks() {
        // 44.1 kHz Vorbis into 48 kHz Opus: one 44.1 kHz stream, started where the shared planner
        // says (on a one-second track its 1 s minimum fade starts almost at once), then the whole
        // Opus second at 44.1 kHz, the converter's last frames included.
        val stated = IosDecoder.open("$dir/sine.ogg").getOrThrow().let { d -> d.frames.also { d.close() } }
        val plan = planTransition(
            currentTrack = TransitionTrackInfo("sine.ogg", stated * 1000 / 44_100),
            nextTrack = TransitionTrackInfo("sine.webm", 1_000),
            currentTime = 1.0,
            duration = stated / 44_100.0,
            fadeSeconds = 1.0,
            mode = CrossfadeMode.STANDARD,
            mixWindow = true,
        )
        sink.rates.clear()
        start("sine.ogg", "sine.webm", crossfade = 1.0)
        val mixed = settle()
        assertTrue(sink.rates.all { it == 44_100 }, "rates ${sink.rates}")
        val frames = mixed.size / 2
        val expected = ceil(plan.transitionStart * 44_100).toLong() + 44_100
        assertEquals(expected, frames.toLong(), "frames (${plan.transitionStart} s in)")
        var jump = 0f
        var at = 0
        // Up to the last few frames: the test tone itself stops dead at the end of the file.
        for (i in 1 until frames - 64) {
            val step = abs(mixed[i * 2] - mixed[(i - 1) * 2])
            if (step > jump) { jump = step; at = i }
        }
        // Two 440 Hz tones at 0.09 move at most ~0.012 a sample; a dropped block would jump ~0.1.
        assertTrue(jump < 0.03f, "largest step $jump at frame $at of $frames")
        IosAudioEngine.stop()
    }

    @Test
    fun aSeekLandsOnItsSample() {
        val pcm = decode("chirp.webm")
        start("chirp.webm", auto = false)
        playTo(10_000)
        val epoch = sink.epoch()
        IosAudioEngine.seekTo(1.0)
        awaitFlushAfter(epoch)
        playTo(30_000)
        val after = sink.take()
        assertSame(pcm, 48_000, after, 0, 20_000, "the stream after a seek to 1 s")
        IosAudioEngine.stop()
    }

    @Test
    fun aSeekInsideTheWriteAheadKeepsTheNextTrack() {
        // The join into the second copy is written but not heard when the seek comes: the second
        // copy must go back to being next, whole, not be closed under the restart.
        val pcm = decode("chirp.webm")
        start("chirp.webm", "chirp.webm", auto = false)
        playTo(94_000)
        assertTrue(sink.written > 96_000, "the join was written ahead (${sink.written})")
        val epoch = sink.epoch()
        IosAudioEngine.seekTo(1.5)
        awaitFlushAfter(epoch)
        sink.auto = true
        val after = settle()
        assertEquals(24_000 + 96_000, after.size / 2, "frames after the seek")
        assertSame(pcm, 72_000, after, 0, 24_000, "the rest of the first copy")
        assertSame(pcm, 0, after, 24_000, 96_000, "the whole second copy")
        IosAudioEngine.stop()
    }

    @Test
    fun clearNextTakesBackAJoinWrittenAheadAndClosesItsDecoder() {
        val pcm = decode("chirp.webm")
        start("chirp.webm", "chirp.webm", auto = false)
        playTo(94_000)
        val writtenAtClear = sink.written
        val epochAtClear = sink.epoch()
        IosAudioEngine.clearNext()
        // Until the clear is done (the dropped copy's decoder closed), not a guessed while.
        repeat(300) { if (IosAudioEngine.openTracks > 1) usleep(10_000u) }
        sink.auto = true
        val after = settle()
        // Only the first copy, from where it was heard.
        assertEquals(96_000 - 94_000, after.size / 2, "frames after the clear (written $writtenAtClear at the clear, epoch $epochAtClear -> ${sink.epoch()}, open ${IosAudioEngine.openTracks})")
        assertSame(pcm, 94_000, after, 0, 2_000, "the end of the first copy")
        assertEquals(1, IosAudioEngine.openTracks, "decoders still open")
        IosAudioEngine.stop()
        settle()
        assertEquals(0, IosAudioEngine.openTracks, "decoders open after a stop")
    }

    @Test
    fun clearNextAloneClosesTheNextDecoder() {
        start("chirp.webm", "chirp.webm", auto = false)
        playTo(10_000)
        IosAudioEngine.clearNext()
        awaitOpenTracks(1)
        assertEquals(1, IosAudioEngine.openTracks, "decoders still open")
        IosAudioEngine.stop()
    }

    @Test
    fun aResetFromIosPicksUpWhereTheListenerWas() {
        val pcm = decode("chirp.webm")
        start("chirp.webm", auto = false)
        playTo(30_000)
        val (played, epoch) = sink.dropByIos()
        IosAudioEngine.outputReset(played, epoch)
        awaitFlushAfter(epoch + 1)
        playTo(10_000)
        val after = sink.take()
        assertSame(pcm, 30_000, after, 0, 8_000, "the stream after the reset")
        IosAudioEngine.stop()
    }

    /** A load or prepare cancelled while its file is being opened leaves no decoder open. */
    @Test
    fun anOpenCancelledMidwayClosesItsDecoder() = runBlocking {
        IosAudioEngine.stop()
        settle()
        // Counted across the app: nothing else (a background analysis) may be opening meanwhile.
        repeat(200) { if (!IosTrackAnalyzer.idle) usleep(20_000u) }
        val before = IosDecoder.open
        IosAudioEngine.openDelayForTests = 300
        try {
            val load = launch(kotlinx.coroutines.Dispatchers.Default) {
                IosAudioEngine.load("$dir/chirp.webm", song("chirp.webm"))
            }
            usleep(100_000u)
            load.cancel()
            load.join()
            usleep(400_000u)
            assertEquals(before, IosDecoder.open, "decoders open after a cancelled load")
        } finally {
            IosAudioEngine.openDelayForTests = 0
        }
    }

    /** A file that will not seek plays on from where it was: no jump, nothing flushed. */
    @Test
    fun aFailedSeekPlaysOn() {
        val pcm = decode("chirp.webm")
        start("chirp.webm", auto = false)
        playTo(10_000)
        IosDecoder.refuseSeeksForTests = true
        try {
            IosAudioEngine.seekTo(1.5)
            usleep(100_000u)
            playTo(40_000)
            val stream = sink.take()
            assertSame(pcm, 0, stream, 0, 40_000, "the stream, as if no seek had been asked for")
        } finally {
            IosDecoder.refuseSeeksForTests = false
            IosAudioEngine.stop()
        }
    }

    /** Mix on skip: the stream restarts where the listener is and blends straight into the next track. */
    @Test
    fun aSkipMixBlendsFromWhereTheListenerIs() {
        val pcm = decode("chirp.webm")
        start("chirp.webm", "chirp.webm", auto = false)
        playTo(20_000)
        val epoch = sink.epoch()
        // Until the engine has seen its next track (it says so between blocks), then the skip.
        var mixed = false
        repeat(300) { if (!mixed) { mixed = IosAudioEngine.mixNow("chirp.webm", 2.0); if (!mixed) usleep(10_000u) } }
        assertTrue(mixed, "the next track is prepared")
        awaitFlushAfter(epoch)
        sink.auto = true
        val after = settle()
        // A 2 s blend takes the whole one-second incoming track: the stream is exactly its length.
        assertEquals(96_000, after.size / 2, "frames after the skip")
        // It starts on the outgoing side, at full level, where the listener was.
        var worst = 0f
        for (i in 0 until 64 * 2) worst = maxOf(worst, abs(pcm[20_000 * 2 + i] - after[i]))
        assertTrue(worst < 0.05f, "the blend's start differs from the heard frame by $worst")
        IosAudioEngine.stop()
    }

    /** A reset iOS forced on a file that will not seek still starts the output again. */
    @Test
    fun aResetOnAFileThatWillNotSeekStillPlays() {
        val pcm = decode("chirp.webm")
        start("chirp.webm", auto = false)
        playTo(30_000)
        IosDecoder.refuseSeeksForTests = true
        try {
            val (played, epoch) = sink.dropByIos()
            IosAudioEngine.outputReset(played, epoch)
            awaitFlushAfter(epoch + 1)
            playTo(5_000)
            val after = sink.take()
            assertTrue(after.size / 2 >= 5_000, "only ${after.size / 2} frames after the reset")
            // It goes on from where the decoding stood: a stretch of the chirp, not silence.
            val from = (0 until 96_000 - 5_000).minByOrNull { k ->
                (0 until 64).sumOf { i -> abs(pcm[(k + i) * 2] - after[i * 2]).toDouble() }
            } ?: -1
            assertTrue(from >= 30_000, "picked up at $from, before what was heard")
        } finally {
            IosDecoder.refuseSeeksForTests = false
            IosAudioEngine.stop()
        }
    }

    /**
     * A blend whose incoming side is still seeking keeps its outgoing block for the next round:
     * the same crossfade with the incoming side pending for its first thirty reads is the same
     * stream, sample for sample.
     */
    @Test
    fun aBlendWaitingOnItsIncomingSideLosesNothing() {
        start("chirp.webm", "sine.webm", crossfade = 1.0)
        val plain = settle()
        IosAudioEngine.stop()
        try {
            IosAudioEngine.pendingIncomingForTests = 30
            start("chirp.webm", "sine.webm", crossfade = 1.0)
            val waited = settle()
            assertEquals(0, IosAudioEngine.pendingIncomingForTests, "the blend never asked")
            assertEquals(plain.size / 2, waited.size / 2, "frames")
            assertSame(plain, 0, waited, 0, plain.size / 2, "the stream with a pending incoming side")
        } finally {
            IosAudioEngine.pendingIncomingForTests = 0
            IosAudioEngine.stop()
        }
    }

    /**
     * A reset iOS forced while the listener hears the incoming side of a beat-matched blend, on a
     * file that will not seek: it carries on without its blend and eases back to 1x, as a
     * finished transition would, not at the beat-match speed to the end.
     */
    @Test
    fun aResetInAStretchedBlendThatWillNotSeekEasesBack() {
        IosAudioEngine.planForTests = { it.copy(incomingPlaybackRate = 1.06) }
        try {
            start("chirp.webm", "long-vbr-noxing.mp3", crossfade = 1.0, auto = false)
            // Just past the handoff (1.508 s, 72,384 frames in): the listener hears the stretched
            // incoming side, and with 0.4 s written ahead the blend (to 96,384) is still running.
            repeat(1_000) { if (sink.playedFrames() < 73_000) { sink.consumeTo(73_000); usleep(5_000u) } }
            assertEquals(73_000, sink.playedFrames(), "played")
            usleep(100_000u)
            assertTrue(sink.written < 96_384, "the blend already ended (${sink.written} written)")
            assertEquals(1.0, IosAudioEngine.currentTempoForTests, "the outgoing side still current")
            IosDecoder.refuseSeeksForTests = true
            val (played, epoch) = sink.dropByIos()
            IosAudioEngine.outputReset(played, epoch)
            awaitFlushAfter(epoch + 1)
            IosDecoder.refuseSeeksForTests = false
            assertTrue(IosAudioEngine.currentTempoForTests > 1.0, "the incoming side kept its stretch")
            // The stream stays at its rate: the track's converter and stretch hold 48 kHz audio.
            assertEquals(48_000, sink.rates.last(), "the stream's rate after the reset")
            sink.auto = true
            repeat(500) { if (IosAudioEngine.currentTempoForTests > 1.0) usleep(10_000u) }
            assertEquals(1.0, IosAudioEngine.currentTempoForTests, "the tempo after the ease")
            // And what played after the reset is the MP3 going on from where it stood, not a
            // stretch of 48 kHz audio read as 22.05 kHz: its level matches the source's there.
            val after = sink.take()
            assertTrue(after.size / 2 > 96_000, "only ${after.size / 2} frames after the reset")
            var peak = 0f
            for (i in 0 until 96_000 * 2) peak = maxOf(peak, abs(after[i]))
            assertTrue(peak > 0.01f, "silence after the reset (peak $peak)")
        } finally {
            IosDecoder.refuseSeeksForTests = false
            IosAudioEngine.planForTests = null
            IosAudioEngine.stop()
        }
    }

    /**
     * A transition that enters the next track deep in (a counted MP3 cued at 150 s) has that seek
     * done while the queue is full, before the blend starts; and the stream is the one a run that
     * never waits on a full queue (so never pre-cues) gives, sample for sample.
     */
    @Test
    fun aDeepCueIsSoughtWhileTheQueueIsFull() {
        IosAudioEngine.planForTests = { it.copy(incomingCueTime = 150.0) }
        try {
            IosAudioEngine.precuesForTests = 0
            start("chirp.webm", "long-vbr-noxing.mp3", crossfade = 1.0)
            val free = settle()
            IosAudioEngine.stop()
            assertEquals(0, IosAudioEngine.precuesForTests, "pre-cued without a full queue")

            start("chirp.webm", "long-vbr-noxing.mp3", crossfade = 1.0, auto = false)
            // Held short of the transition (1.008 s, 48,384 frames in) with the queue full, the 0.4 s
            // written ahead included: the cue is sought now.
            repeat(1_000) { if (sink.playedFrames() < 24_000) { sink.consumeTo(24_000); usleep(5_000u) } }
            repeat(300) { if (IosAudioEngine.precuesForTests == 0) usleep(10_000u) }
            assertEquals(1, IosAudioEngine.precuesForTests, "the cue sought ahead of the blend")
            assertTrue(sink.written <= 48_384, "the blend had already started (${sink.written} written)")
            sink.auto = true
            val held = settle()
            assertEquals(free.size / 2, held.size / 2, "frames")
            assertSame(free, 0, held, 0, free.size / 2, "the stream with the cue sought ahead")
        } finally {
            IosAudioEngine.planForTests = null
            IosAudioEngine.stop()
        }
    }

    /**
     * The pre-cue for a file that seeks by timestamps (AAC in MP4): the blend finds it at its cue
     * and keeps what the pre-cue decoded, rather than seeking again; the stream is the same as a
     * run that never pre-cues.
     */
    @Test
    fun aPreCueOfATimestampSeekingFileIsKept() {
        IosAudioEngine.planForTests = { it.copy(incomingCueTime = 0.5) }
        try {
            start("chirp.webm", "chirp.m4a", crossfade = 1.0)
            val free = settle()
            IosAudioEngine.stop()
            IosAudioEngine.precuesForTests = 0
            IosAudioEngine.reusedCuesForTests = 0
            start("chirp.webm", "chirp.m4a", crossfade = 1.0, auto = false)
            repeat(1_000) { if (sink.playedFrames() < 24_000) { sink.consumeTo(24_000); usleep(5_000u) } }
            repeat(300) { if (IosAudioEngine.precuesForTests == 0) usleep(10_000u) }
            assertEquals(1, IosAudioEngine.precuesForTests, "the cue sought ahead of the blend")
            sink.auto = true
            val held = settle()
            assertEquals(1, IosAudioEngine.reusedCuesForTests, "the blend sought it again")
            assertEquals(free.size / 2, held.size / 2, "frames")
            assertSame(free, 0, held, 0, free.size / 2, "the stream with the cue kept")
        } finally {
            IosAudioEngine.planForTests = null
            IosAudioEngine.stop()
        }
    }

    /**
     * A next track pre-cued for a blend that is then dropped (the plan blocked) joins gaplessly
     * from its start, Opus pre-skip and all: the two decodes back to back, sample for sample.
     */
    @Test
    fun aDroppedPreCueStillJoinsGaplessly() {
        val pcm = decode("chirp.webm")
        IosAudioEngine.planForTests = { it.copy(incomingCueTime = 0.5) }
        try {
            IosAudioEngine.precuesForTests = 0
            start("chirp.webm", "chirp.webm", crossfade = 1.0, auto = false)
            repeat(1_000) { if (sink.playedFrames() < 24_000) { sink.consumeTo(24_000); usleep(5_000u) } }
            repeat(300) { if (IosAudioEngine.precuesForTests == 0) usleep(10_000u) }
            assertEquals(1, IosAudioEngine.precuesForTests, "pre-cued")
            IosAudioEngine.planForTests = { it.copy(blocked = true) }
            sink.auto = true
            val out = settle()
            assertEquals(pcm.size, out.size / 2, "samples (two copies)")
            assertSame(pcm, 0, out, 0, pcm.size / 2, "the first copy")
            assertSame(pcm, 0, out, pcm.size / 2, pcm.size / 2, "the second copy, from its start")
        } finally {
            IosAudioEngine.planForTests = null
            IosAudioEngine.stop()
        }
    }
}
