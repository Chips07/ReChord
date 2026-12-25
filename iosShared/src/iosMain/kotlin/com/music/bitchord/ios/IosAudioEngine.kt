@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.music.bitchord.ios

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.SmartAnalysis
import com.music.bitchord.data.settings.TrackAnalysisState
import com.music.bitchord.data.settings.TransitionWindow
import com.music.bitchord.playback.smart.TransitionStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.music.bitchord.playback.RateConverter
import com.music.bitchord.playback.automix.TempoBuffer
import com.music.bitchord.playback.smart.CrossfadeMode
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionTrackInfo
import com.music.bitchord.playback.smart.planTransition
import kotlin.math.ceil
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.Volatile
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The Swift output: one AVAudioPlayerNode, then the EQ, then the speaker. It plays interleaved
 * stereo float at the rate it was last configured for; iOS's mixer converts to the hardware's.
 */
interface IosPcmSink {
    /** Reconnects for [sampleRate] and asks iOS for that rate; drops anything queued, counters to 0. */
    fun configure(sampleRate: Int)
    /** Queues [frames] interleaved stereo frames. Audio thread. */
    fun write(samples: CPointer<FloatVar>, frames: Int)
    /** Frames written and not yet played back. */
    fun queuedFrames(): Long
    /** Frames heard since the last configure or flush. */
    fun playedFrames(): Long
    /** Starts or resumes output; false when the engine would not start. Main thread. */
    fun start(): Boolean
    fun pause()
    /** Drops everything queued; the counters start again from 0. */
    fun flush()
    /** Bumped by every flush, configure or reset iOS forced: which stream the counters count. */
    fun epoch(): Long
    fun endSession()
    fun setEqualizer(enabled: Boolean, kinds: List<Int>, frequenciesHz: List<Float>, gainsDb: List<Float>, qs: List<Float>, preampDb: Float)
    /** The route, with the source fields left for the engine to fill. */
    fun route(): IosOutputRoute
    /** Lock screen and Control Center. Main thread. */
    /** [playing]: sound is coming; iOS shows the lock screen's glyph and runs its clock from that rate. */
    fun nowPlaying(title: String, artist: String, artworkUrl: String?, durationSeconds: Double, elapsedSeconds: Double, playing: Boolean)
    /** Whether the lock screen's Next and Previous have anything to do. Main thread. */
    fun transport(hasNext: Boolean, hasPrevious: Boolean)
}

/**
 * ReChord's iOS player: files decoded by librempeg ([IosDecoder]) on an audio thread of its own,
 * mixed there, and written ahead to [IosPcmSink].
 *
 * - Gapless: the next track's frames follow the current one's in the same stream, sample-exact,
 *   when both have the same rate. A different rate drains the stream and reconfigures it: a short
 *   gap, as on the desktop.
 * - Transitions: the shared planner ([planTransition]) decides when and how the next track comes
 *   in, as on the desktop: a plain crossfade of `crossfadeSeconds`, or with Automix a mix cued,
 *   beat-matched and shaped from [IosTrackAnalyzer]'s analysis, mixed by [IosTransitionMix]. A
 *   track of another rate is converted to the stream's. The player switches to the incoming
 *   track at the plan's handoff (halfway by default).
 * - The listener hears what was written about [AHEAD_SECONDS] earlier; track changes and the end
 *   are reported to [IosPlayback] when they are heard, on the main thread.
 *
 * [IosPlayback] drives it through [IosAudioOutput] on the main thread.
 */
@OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
object IosAudioEngine : IosAudioOutput {
    private const val TAG = "IosAudio"
    private const val BLOCK_FRAMES = 4_096
    /** How far the stream is written ahead of the listener, in seconds. */
    private const val AHEAD_SECONDS = 0.4
    /** A plain crossfade's planner input when Automix has no length of the user's to go by (desktop). */
    private const val AUTOMIX_FALLBACK_SECONDS = 6.0
    /** A promoted beatmatch stretch eases back by at most this much each beat (desktop). */
    private const val TEMPO_STEP_PER_BEAT = 0.0075
    private const val EASE_FALLBACK_SECONDS = 0.5

    private class Track(val decoder: IosDecoder, val path: String, val song: Song) {
        val id get() = song.videoId
        val title get() = song.title
        val rate get() = decoder.sampleRate
        val durationSeconds get() = decoder.durationSeconds
        /** Where its analysis is kept: a source's copy is not YouTube's recording. */
        val key = IosTrackAnalyzer.keyFor(song.videoId, path)
        val info get() = TransitionTrackInfo(
            id = key,
            durationMs = (durationSeconds * 1000).toLong(),
            title = song.title,
            artist = song.artist,
            album = song.albumName.orEmpty(),
            albumId = song.albumId.orEmpty(),
        )
        /** The track frame the next frame written for it plays: what positions are measured from. */
        var played = 0.0
        /** A beat-matching stretch, and the rest of what it holds once it eases back to 1x. */
        var tempo: TempoBuffer? = null
        var tempoRate = 1.0
        var tempoDrained = false
        /** The file ended under the stretch: what it holds plays out, at the rate it was stretched to. */
        var tempoFinished = false
        var tempoEaseStep = 0.0
        var tempoEaseEvery = 0L
        var tempoEaseNext = Long.MAX_VALUE
        var tempoOutput = 0L
        /** The next frame the decoder gives, in the track's own frames. */
        var readFrame = 0L
        var ended = false
        /** Brings the track to the stream's rate, when the two differ. */
        var converter: RateConverter? = null
        /** Converted frames not yet mixed: a converter does not give one block for each block in. */
        var held = FloatArray(0)
        var heldFrames = 0
        /** The converter has given up its last frames (at the end of the file). */
        var flushed = false

        /** Track frames per stream frame. */
        fun ratio(streamRate: Int) = rate.toDouble() / streamRate * (if (tempo != null && !tempoDrained) tempoRate else 1.0)

        /** Where a pre-cue put it, ready for its blend; -1 when not pre-cued. */
        var cuedTo = -1L
        var cueReady = false
        var cueFailed = -1L

        /** False, and nothing changed, when the file cannot seek there. */
        fun seek(frame: Long): Boolean {
            if (!decoder.seek(frame)) return false
            cuedTo = -1L
            converter = null
            heldFrames = 0
            flushed = false
            ended = false
            readFrame = frame
            played = frame.toDouble()
            dropTempo()
            return true
        }

        fun dropTempo() {
            tempo = null
            tempoRate = 1.0
            tempoDrained = false
            tempoFinished = false
            tempoEaseStep = 0.0
            tempoEaseNext = Long.MAX_VALUE
            tempoOutput = 0
        }

        /** Back to the start; a decoder nothing has read yet is left alone (encoder-delay trimming). */
        fun rewind(): Boolean =
            if (readFrame != 0L || ended || flushed || heldFrames > 0 || tempo != null) seek(0) else true
    }

    /** From stream frame [frame] on, the listener hears [track] at [trackFrame], [ratio] track frames per stream frame. */
    private class Segment(val frame: Long, val track: Track, val trackFrame: Long, val ratio: Double)

    private sealed interface Command {
        class Load(val track: Track, val generation: Int, val hold: Hold) : Command
        class PrepareNext(val track: Track) : Command
        data object ClearNext : Command
        data object Resume : Command
        data object Pause : Command
        class Stop(val generation: Int) : Command
        class Seek(val seconds: Double, val hold: Hold) : Command
        /** An analysis finished: the player's Automix line and marker are worked out again. */
        data object Refresh : Command
        /** A skip that mixes: into the next track [id], now, over [seconds]. */
        class MixNow(val id: String, val seconds: Double) : Command
        /** iOS dropped what was queued in stream [epoch]; [played] is what had been heard of it. */
        class Reset(val played: Long, val epoch: Long) : Command
    }

    private lateinit var sink: IosPcmSink
    private val audio = newSingleThreadContext("ReChord-Audio")
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val commands = Channel<Command>(Channel.UNLIMITED)

    @Volatile private var crossfadeSeconds = 0.0
    @Volatile private var automix = false
    /** Automix's phrase length in bars: 0 leaves the planner adaptive, 8 or 16 fixes it. */
    @Volatile private var phraseBars = 0
    /** The id of the prepared next track, for a skip deciding whether it can mix. */
    @Volatile private var nextId: String? = null

    private val _analysis = MutableStateFlow(SmartAnalysis())
    /** Both tracks' analysis, for the player's Automix line. */
    val analysis: StateFlow<SmartAnalysis> = _analysis.asStateFlow()
    private val _window = MutableStateFlow<TransitionWindow?>(null)
    /** Where the planned Automix transition sits on the current track, for the scrubber's marker. */
    val transitionWindow: StateFlow<TransitionWindow?> = _window.asStateFlow()
    private val _mixing = MutableStateFlow(false)
    /** An analysed Automix transition is mixing two tracks right now. */
    val mixing: StateFlow<Boolean> = _mixing.asStateFlow()

    /** What the listener hears, by stream frame; read on main for the position. */
    private val heardSegments = AtomicReference<List<Segment>>(emptyList())

    // Main-thread state.
    private var playing = false
    private var loaded: Track? = null
    /** Bumped by every load and stop, so an event from before one is not taken for now. */
    private var generation = 0

    /** A load or seek the audio thread has not reached yet: the position until it has. */
    private class Hold(val track: Track, val seconds: Double)
    private val hold = AtomicReference<Hold?>(null)

    // Audio-thread state.
    private var current: Track? = null
    private var next: Track? = null

    /** A transition under way: [incoming] mixed into the current track by [mix]. */
    private class Blend(val incoming: Track, val mix: IosTransitionMix) {
        var handedOff = false
        /** An outgoing block already read while the incoming side was still seeking: mixed next time. */
        var carried = FloatArray(0)
        var carriedFrames = 0
    }
    @Volatile private var blend: Blend? = null
    private val incoming: Track? get() = blend?.incoming
    /** The generation of the load the stream is playing. */
    private var streamGeneration = 0
    /** Every track whose decoder is open: each is closed exactly once, by [closeIfUnused] or [closeAll]. */
    private val open = HashSet<Track>()
    private val openCount = kotlin.concurrent.atomics.AtomicInt(0)

    /** The engine's own open decoders (not the analyser's or a scan's); safe from any thread. */
    internal val openTracks: Int get() = openCount.load()
    /** The sink's [IosPcmSink.epoch] since the stream last started. */
    private var streamEpoch = 0L
    private var paused = true
    private var streamRate = 0
    private var written = 0L
    /** The stream ran out with nothing after it: heard at this frame, the queue has ended. */
    private var endsAt = -1L
    /** A next track of another rate, waiting for the stream to drain before it is configured. */
    private var drainInto: Track? = null
    private var announced: Track? = null
    private val block = FloatArray(BLOCK_FRAMES * 2)
    private val mixed = FloatArray(BLOCK_FRAMES * 2)
    private val out = FloatArray(BLOCK_FRAMES * 2)
    /** Decoder output on its way into a stretch. */
    private val stage = FloatArray(BLOCK_FRAMES * 2)

    /** Swift calls this once at launch, before [IosPlayback.install]. */
    fun install(sink: IosPcmSink) {
        val first = !this::sink.isInitialized
        this.sink = sink
        if (first) main.launch(audio) { run() }
    }


    // ---- IosAudioOutput, main thread -------------------------------------

    override suspend fun load(path: String, song: Song): Boolean {
        val track = openOffMain(path, song) ?: return false
        playing = false
        loaded = track
        val h = Hold(track, 0.0)
        hold.store(h)
        commands.trySend(Command.Load(track, ++generation, h))
        publish(track, 0.0)
        return true
    }

    override suspend fun prepareNext(path: String, song: Song): Boolean {
        // False means only that the file does not decode: IosPlayback drops a cache file for it.
        // (A next track sent before a load is closed by that load.)
        val track = openOffMain(path, song) ?: return false
        commands.trySend(Command.PrepareNext(track))
        return true
    }

    override fun clearNext() {
        commands.trySend(Command.ClearNext)
    }

    override fun play(): Boolean {
        if (loaded == null) return false
        if (!sink.start()) {
            // Swift takes back its own wish when the start fails (under its graph lock).
            TrackLog.w(TAG, "the audio engine did not start")
            return false
        }
        playing = true
        commands.trySend(Command.Resume)
        publishHeard()
        return true
    }

    override fun pause() {
        sink.pause()
        playing = false
        commands.trySend(Command.Pause)
        publishHeard()
    }

    override fun stop() {
        playing = false
        loaded = null
        hold.store(null)
        commands.trySend(Command.Stop(++generation))
        // Paused first: a flushed node that still wants to play would play the next stray block.
        sink.pause()
        sink.flush()
        sink.nowPlaying("", "", null, 0.0, 0.0, false)
    }

    override fun seekTo(seconds: Double) {
        if (loaded == null) return
        val track = hold.load()?.track ?: heard()?.track ?: return
        val h = Hold(track, seconds.coerceAtLeast(0.0))
        hold.store(h)
        commands.trySend(Command.Seek(seconds, h))
        publish(track, seconds)
    }

    override fun positionSeconds(): Double {
        if (loaded == null) return 0.0
        hold.load()?.let { return clampTo(it.track, it.seconds) }
        val segment = heard() ?: return 0.0
        val played = sink.playedFrames()
        val frame = segment.trackFrame + (played - segment.frame).coerceAtLeast(0) * segment.ratio
        return clampTo(segment.track, frame / segment.track.rate)
    }

    private fun clampTo(track: Track, seconds: Double): Double {
        val duration = track.durationSeconds
        return if (duration > 0) seconds.coerceIn(0.0, duration) else seconds.coerceAtLeast(0.0)
    }

    override fun durationSeconds(): Double =
        if (loaded == null) 0.0 else (hold.load()?.track ?: heard()?.track ?: loaded)?.durationSeconds ?: 0.0

    override fun setCrossfadeSeconds(seconds: Double) {
        crossfadeSeconds = seconds.coerceAtLeast(0.0)
    }

    override fun setAutomix(enabled: Boolean) {
        automix = enabled
    }

    override fun setPhraseBars(bars: Int) {
        phraseBars = bars
    }

    override fun mixNow(id: String, seconds: Double): Boolean {
        if (loaded == null || nextId != id || blend != null) return false
        commands.trySend(Command.MixNow(id, seconds))
        return true
    }

    override fun route(): IosOutputRoute {
        val base = sink.route()
        if (loaded == null) return base
        val d = (hold.load()?.track ?: heard()?.track ?: loaded)?.decoder ?: return base
        return base.copy(
            sourceBits = d.bits,
            sourceCodec = codecLabel(d.codec),
            sourceRateHz = d.sampleRate,
            sourceChannels = d.sourceChannels,
            fading = incoming != null,
        )
    }

    override fun endSession() = sink.endSession()

    override fun setTransport(hasNext: Boolean, hasPrevious: Boolean) = sink.transport(hasNext, hasPrevious)

    /** The same main-thread record play() goes by (the audio thread's open count lags it). */
    override fun isLoaded(): Boolean = loaded != null

    override fun setEqualizer(enabled: Boolean, kinds: List<Int>, frequenciesHz: List<Float>, gainsDb: List<Float>, qs: List<Float>, preampDb: Float) =
        sink.setEqualizer(enabled, kinds, frequenciesHz, gainsDb, qs, preampDb)

    /** IosTrackAnalyzer: an analysis finished or failed, which the paused player shows too. */
    internal fun analysisChanged() {
        commands.trySend(Command.Refresh)
    }

    /** Swift: iOS stopped the engine or dropped its queue (interruption, route or configuration change). */
    fun outputReset(played: Long, epoch: Long) {
        commands.trySend(Command.Reset(played, epoch))
    }

    /**
     * Opening reads the file's headers (a slow disk, a cloud placeholder): never on the main
     * thread. A caller cancelled meanwhile gets nothing, and the decoder it would have had is closed.
     */
    private suspend fun openOffMain(path: String, song: Song): Track? {
        // Held out here: a withContext that switches threads throws on return once its caller is
        // cancelled, and drops what the block returned with it.
        var track: Track? = null
        try {
            withContext(NonCancellable + Dispatchers.IO) { track = open(path, song) }
            currentCoroutineContext().ensureActive()
            return track
        } catch (e: CancellationException) {
            track?.decoder?.close()
            throw e
        }
    }

    /** Tests stretch an open out so it can be cancelled midway. */
    @Volatile internal var openDelayForTests = 0L

    /** Tests reshape the transition plans (a beat-matching stretch without analysed files). */
    @Volatile internal var planForTests: ((TransitionPlan) -> TransitionPlan)? = null

    /** How many blends found their incoming track already at its cue (no second seek). */
    @Volatile internal var reusedCuesForTests = 0

    /** How many next tracks were sought all the way to their cue ahead of their blend. */
    @Volatile internal var precuesForTests = 0

    /** Tests have a blend's incoming side report a seek still under way this many more times. */
    @Volatile internal var pendingIncomingForTests = 0

    /** The playing track's tempo, for tests. */
    internal val currentTempoForTests: Double get() = current?.tempoRate ?: 0.0

    private fun open(path: String, song: Song): Track? {
        if (openDelayForTests > 0) platform.posix.usleep((openDelayForTests * 1000).toUInt())
        return openNow(path, song)
    }

    private fun openNow(path: String, song: Song): Track? =
        IosDecoder.open(path).fold(
            onSuccess = { Track(it, path, song) },
            onFailure = {
                TrackLog.w(TAG, "cannot open ${path.substringAfterLast('/')}: ${it.message}")
                null
            },
        )

    private fun heard(): Segment? {
        val segments = heardSegments.load()
        if (segments.isEmpty()) return null
        val played = sink.playedFrames()
        return segments.lastOrNull { it.frame <= played } ?: segments.first()
    }

    private fun publishHeard() {
        // Stopped: the audio thread may not have dropped the old track's segments yet.
        if (loaded == null) return
        val track = hold.load()?.track ?: heard()?.track ?: return
        publish(track, positionSeconds())
    }

    private fun publish(track: Track, elapsed: Double) {
        val artist = sungLine?.takeIf { it.first == track.song.videoId }?.second ?: track.song.artist
        sink.nowPlaying(track.song.title, artist, track.song.thumbnailUrl, track.durationSeconds, elapsed, playing)
    }

    /** The song being sung and its line, which iOS's music card shows in the artist's place. Main thread. */
    private var sungLine: Pair<String, String>? = null

    /** [line] of song [videoId] is being sung; null gives the artist back. Another song never shows it. */
    internal fun setSungLine(videoId: String, line: String?) {
        val next = line?.let { videoId to it }
        if (next == sungLine) return
        sungLine = next
        publishHeard()
    }

    // ---- the audio thread ------------------------------------------------

    private suspend fun run() {
        while (true) {
            runCatching { step() }.onFailure {
                TrackLog.w(TAG, "audio thread recovered from: ${it.message}")
                idle()
            }
        }
    }

    private suspend fun step() {
        while (true) apply(commands.tryReceive().getOrNull() ?: break)
        noticeHeard()
        // Paused, or nothing loaded: nothing moves until a command says so, so wait for one.
        if (paused || (current == null && drainInto == null)) {
            apply(commands.receive())
            return
        }
        drainInto?.let { waiting ->
            if (sink.queuedFrames() > 0) return idle()
            drainInto = null
            startStream(waiting, 0, announce = true)
            return
        }
        val track = current
        val ahead = (streamRate * AHEAD_SECONDS).toLong()
        if (track == null || paused || (track.ended && incoming == null)) return idle()
        if (sink.queuedFrames() >= ahead) {
            // The next track's cue is sought while the queue is full (a counted seek can take many
            // reads), not with only the 0.4 s ahead in hand once its blend starts. Between shares
            // of that work the commands get their turn; then the usual wait.
            while (precue()) if (!commands.isEmpty) return
            idle()
            return
        }
        fill(track)
    }

    /**
     * Waits for a command, or for the sink to need more. A select, not withTimeoutOrNull around
     * receive: that can take a command off the channel and then time out, losing it.
     */
    private suspend fun idle() {
        select {
            commands.onReceive { apply(it) }
            onTimeout(10) {}
        }
    }

    private fun apply(command: Command) {
        when (command) {
            is Command.Load -> {
                closeAll()
                open += command.track
                openCount.store(open.size)
                streamGeneration = command.generation
                paused = true
                startStream(command.track, 0)
                hold.compareAndSet(command.hold, null)
            }
            is Command.PrepareNext -> {
                open += command.track
                openCount.store(open.size)
                val previous = next
                next = command.track
                previous?.let(::closeIfUnused)
                // The stream already ran out waiting for one: it follows on from there.
                val c = current
                if (c != null && c.ended && incoming == null && drainInto == null && endsAt >= 0) trackEnded(c)
            }
            Command.ClearNext -> {
                val cleared = next
                next = null
                cleared?.let(::closeIfUnused)
                // A next track already written behind the heard one, or a fade not heard yet, is taken
                // back out. IosPlayback clears after every advance too: a fade already heard stays.
                val heard = heardNow() ?: return
                val fading = incoming
                val ahead = if (fading != null) heard.track !== fading else heard.track !== current
                if (ahead) restart(heard.track, heardFrame(heard), keepAhead = false)
            }
            Command.Resume -> {
                paused = false
                // Played to its end with nothing after it: from the top again.
                val c = current
                if (c != null && c.ended && incoming == null && drainInto == null && endsAt < 0) restart(c, 0)
            }
            Command.Pause -> paused = true
            is Command.Stop -> {
                closeAll()
                sink.flush()
                streamGeneration = command.generation
                paused = true
            }
            is Command.Seek -> {
                val heard = heardNow()
                if (heard != null) {
                    // A seek is kept short of the very end, so it lands on something to play.
                    val track = heard.track
                    val duration = (track.durationSeconds * track.rate).toLong()
                    val frame = (command.seconds * track.rate).toLong()
                    restart(track, if (duration > 0) frame.coerceAtMost(maxOf(0, duration - track.rate / 20)) else frame)
                }
                hold.compareAndSet(command.hold, null)
            }
            Command.Refresh -> current?.takeIf { blend == null }?.let { publishPlan(it, makePlan(it)) }
            is Command.MixNow -> {
                val into = next
                val heard = heardNow()
                if (into == null || into.id != command.id || blend != null || heard == null) {
                    // Gone meanwhile: the skip still happens, as a cut.
                    main.launch { IosPlayback.next(mix = false) }
                    return
                }
                // From what the listener hears now, not the 0.4 s already written past it.
                restart(heard.track, heardFrame(heard))
                val outgoing = current ?: return
                val n = next ?: return
                val left = (outgoing.durationSeconds - outgoing.readFrame.toDouble() / outgoing.rate).takeIf { outgoing.durationSeconds > 0 } ?: command.seconds
                val fade = command.seconds.coerceAtMost(left).coerceAtMost(n.durationSeconds.takeIf { it > 0 } ?: command.seconds).coerceAtLeast(2.0)
                val now = outgoing.readFrame.toDouble() / outgoing.rate
                TrackLog.d(TAG, "skip-mix into ${n.title}: ${fade}s")
                startBlend(outgoing, n, TransitionPlan(shouldStart = true, transitionStart = now, transitionEnd = now + fade, fadeSeconds = fade, transitionStyle = TransitionStyle.EQUAL_POWER))
            }
            is Command.Reset -> {
                // From a stream this engine has since replaced: that flush already dropped it all.
                if (command.epoch != streamEpoch) return
                val segments = heardSegments.load()
                val heard = segments.lastOrNull { it.frame <= command.played } ?: segments.firstOrNull() ?: return
                val frame = heard.trackFrame + ((command.played - heard.frame).coerceAtLeast(0) * heard.ratio).toLong()
                // iOS already stopped the output: it has to start again, from wherever it can.
                restart(heard.track, frame, mustRestart = true)
            }
        }
    }

    /**
     * [track] from [frame], alone: anything written after it is dropped. A next track already
     * written behind it, or fading in, goes back to being the next one when [keepAhead].
     */
    private fun restart(track: Track, frame: Long, keepAhead: Boolean = true, mustRestart: Boolean = false) {
        // Seeked first: a file that will not seek there carries on as it is, unchanged; unless the
        // output already stopped (an iOS reset), when it starts again from where the track's
        // decoding stands.
        var target = frame.coerceAtLeast(0)
        val beatSeconds = blend?.mix?.plan?.beatSeconds ?: 0.0
        var refused = false
        if (!track.seek(target)) {
            if (!mustRestart) {
                TrackLog.w(TAG, "seek to $target failed in ${track.title}; playing on")
                return
            }
            TrackLog.w(TAG, "seek to $target failed in ${track.title}; going on from ${track.played.toLong()}")
            target = track.played.toLong()
            refused = true
        }
        val before = current
        val fadingIn = incoming
        blend = null
        _mixing.value = false
        drainInto = null
        // What was written after the heard track: a fade's incoming side, or a gapless next.
        val ahead = fadingIn?.takeIf { it !== track } ?: before?.takeIf { it !== track && fadingIn == null }
        // The outgoing side of a fade the listener had already moved past.
        val behind = before?.takeIf { it !== track && fadingIn === track }
        // Kept before the stream restarts, which closes whatever its old segments alone still held.
        if (ahead != null && keepAhead && next == null) next = ahead
        // A track the listener reached before the stream said so is still news to IosPlayback.
        // A track that would not seek goes on through what its converter and stretch already hold,
        // which are at the stream's rate: the stream keeps it.
        startStream(track, target, announce = track !== announced, keepRate = refused)
        // The incoming side of a stretched blend, kept going without its blend (it would not
        // seek): it eases back to 1x as a finished transition would, not at the beat-match speed
        // to the end.
        if (refused) startEase(track, beatSeconds)
        if (ahead != null) {
            // One that will not go back to its start is dropped: the queue opens it afresh.
            if (next !== ahead || !ahead.rewind()) {
                if (next === ahead) next = null
                closeIfUnused(ahead)
            }
        }
        behind?.let(::closeIfUnused)
    }

    /**
     * Flushes the stream and starts it again with [track] at [frame], at the track's rate. Only a
     * track the stream moved into by itself is [announce]d; a load or a seek is not news.
     */
    private fun startStream(track: Track, frame: Long, announce: Boolean = false, keepRate: Boolean = false) {
        sink.flush()
        if (streamRate != track.rate && !keepRate) {
            sink.configure(track.rate)
            streamRate = track.rate
        }
        streamEpoch = sink.epoch()
        written = 0
        endsAt = -1
        val replaced = heardSegments.load()
        track.played = frame.toDouble()
        heardSegments.store(listOf(Segment(0, track, frame, track.ratio(streamRate))))
        current = track
        if (!announce) announced = track
        replaced.forEach { closeIfUnused(it.track) }
    }

    private fun fill(track: Track) {
        val running = blend
        if (running != null) return fillBlend(track, running)
        val plan = planFor(track)
        if (plan != null && plan.shouldStart && !plan.blocked && plan.fadeSeconds > 0) {
            next?.let { startBlend(track, it, plan) }
            return
        }
        val n = if (track.ended) 0 else readCurrent(track, block, framesBefore(track, plan))
        // A seek still under way: back to the commands, and on with it next time round.
        if (n == IosDecoder.PENDING) return
        if (n == 0) {
            track.ended = true
            return trackEnded(track)
        }
        write(track, block, n)
    }

    /**
     * What the shared planner makes of the current track and the next, as the desktop asks it; null
     * when there is no next track or neither Automix nor a crossfade is on (a gapless join).
     */
    private fun planFor(track: Track): TransitionPlan? {
        val plan = makePlan(track)
        publishPlan(track, plan)
        lastPlan = plan
        lastPlanFor = track
        lastPlanNext = next
        return plan
    }

    /** The last plan made, and for which current and next track: what a pre-cue goes by. */
    private var lastPlan: TransitionPlan? = null
    private var lastPlanFor: Track? = null
    private var lastPlanNext: Track? = null

    /**
     * Seeks the next track to where the coming transition enters it, a share of the work at a
     * time, before the transition starts: its blend then finds it there. True while there is more
     * to do. A plan that changes in between only costs a seek; one that drops the blend leaves the
     * track to [trackEnded], which rewinds it.
     */
    private fun precue(): Boolean {
        if (blend != null) return false
        val track = current ?: return false
        val n = next ?: return false
        val plan = lastPlan ?: return false
        if (lastPlanFor !== track || lastPlanNext !== n) return false
        if (plan.blocked || plan.fadeSeconds <= 0 || plan.incomingCueTime <= 0) return false
        val cue = (plan.incomingCueTime * n.rate).toLong()
        if (n.cuedTo != cue) {
            // One that would not seek there is not asked again for this cue (the blend tries once more).
            if (n.cueFailed == cue) return false
            if (!n.seek(cue)) {
                n.cueFailed = cue
                return false
            }
            n.cuedTo = cue
            n.cueReady = false
        }
        if (n.cueReady) return false
        if (!n.decoder.prepare()) return true
        n.cueReady = true
        precuesForTests++
        return false
    }

    private fun makePlan(track: Track): TransitionPlan? {
        val n = next ?: return null
        val smart = automix
        val manual = crossfadeSeconds
        if (!smart && manual <= 0) return null
        val duration = track.durationSeconds
        if (duration <= 0) return null
        if (smart) {
            IosTrackAnalyzer.request(track.key, track.path, track.title)
            IosTrackAnalyzer.request(n.key, n.path, n.title)
        }
        return planTransition(
            analysis = IosTrackAnalyzer.analysisFor(track.key),
            nextAnalysis = IosTrackAnalyzer.analysisFor(n.key),
            currentTrack = track.info,
            nextTrack = n.info,
            currentTime = track.readFrame.toDouble() / track.rate,
            duration = duration,
            fadeSeconds = if (manual > 0) manual else AUTOMIX_FALLBACK_SECONDS,
            mode = if (smart) CrossfadeMode.SMART else CrossfadeMode.STANDARD,
            advanced = smart,
            // A fixed phrase length only means anything under Automix.
            phraseBars = if (smart) phraseBars else 0,
            // The last/first 30 s window, as the desktop asks for it.
            mixWindow = true,
        ).let { plan -> planForTests?.invoke(plan) ?: plan }
    }

    /**
     * The player's Automix line and the scrubber's marker, as the desktop publishes them: the
     * marker only for a plan made on both tracks' analysis.
     */
    private fun publishPlan(track: Track, plan: TransitionPlan?) {
        val n = next
        nextId = n?.id
        if (!automix) {
            _window.value = null
            return
        }
        val status = SmartAnalysis(
            current = IosTrackAnalyzer.stateFor(track.key),
            next = n?.let { IosTrackAnalyzer.stateFor(it.key) } ?: TrackAnalysisState.WAITING,
        )
        if (_analysis.value != status) _analysis.value = status
        val duration = track.durationSeconds
        val markable = plan != null && !plan.blocked && plan.markerVisible && duration > 0 &&
            status.current == TrackAnalysisState.ANALYSED &&
            (status.next == TrackAnalysisState.ANALYSED || status.next == TrackAnalysisState.REFINING)
        val window = if (markable) {
            TransitionWindow(
                start = (plan!!.transitionStart / duration).toFloat().coerceIn(0f, 1f),
                end = (plan.transitionEnd / duration).toFloat().coerceIn(0f, 1f),
            )
        } else {
            null
        }
        if (_window.value != window) _window.value = window
    }

    /** A block, or less so a transition starts on its own frame rather than the next block's. */
    private fun framesBefore(track: Track, plan: TransitionPlan?): Int {
        if (plan == null || plan.blocked || plan.fadeSeconds <= 0 || track.tempo != null) return BLOCK_FRAMES
        // Rounded up, so the frame it stops on already counts as the start for the planner.
        val until = ceil(plan.transitionStart * track.rate).toLong() - track.readFrame
        val stream = until * streamRate / track.rate
        return if (stream in 1 until BLOCK_FRAMES) stream.toInt() else BLOCK_FRAMES
    }

    /** Arms [plan]: the incoming track cued where the plan enters it, at its beat-matching tempo. */
    private fun startBlend(outgoing: Track, into: Track, plan: TransitionPlan) {
        next = null
        val cue = (plan.incomingCueTime * into.rate).toLong()
        // Pre-cued there (and nothing read since: a read or seek clears it): the decoder holds
        // the cue's first frames, which a seek again would throw away.
        val cued = cue > 0 && into.cuedTo == cue
        if (cued) reusedCuesForTests++
        if (!cued && !(cue > 0 && into.seek(cue)) && !into.rewind()) {
            // Neither its cue nor its start: no mix, and the queue opens it afresh at the end.
            TrackLog.w(TAG, "${into.title} will not seek; no transition into it")
            closeIfUnused(into)
            return
        }
        into.tempoRate = plan.incomingPlaybackRate.coerceAtLeast(1.0)
        // Always through a stretch buffer, at 1x a plain FIFO, so every mix block is filled whole.
        into.tempo = TempoBuffer(2, streamRate).also { it.speed = into.tempoRate.toFloat() }
        blend = Blend(into, IosTransitionMix(plan, streamRate))
        nextId = null
        // As the desktop counts it: an analysed mix (a DJ style, a cue, a stretch), not a crossfade.
        _mixing.value = automix && (
            plan.transitionStyle == TransitionStyle.DJ_BLEND || plan.transitionStyle == TransitionStyle.DJ_FILTER ||
                plan.incomingCueTime > 0.0 || plan.incomingPlaybackRate != 1.0
            )
        TrackLog.d(
            TAG,
            "transition into ${into.title}: ${plan.fadeSeconds}s ${plan.transitionStyle}" +
                (if (plan.transitionBeats > 0) ", ${plan.transitionBeats} beats" else "") +
                (if (cue > 0) ", cued at ${plan.incomingCueTime}s" else "") +
                (if (into.tempoRate > 1.0) ", at ${into.tempoRate}x" else ""),
        )
    }

    private fun fillBlend(track: Track, running: Blend) {
        val into = running.incoming
        // No further than the transition goes: the last block ends where it does.
        val limit = running.mix.remaining.coerceIn(1, BLOCK_FRAMES.toLong()).toInt()
        var n = if (running.carriedFrames > 0) {
            running.carried.copyInto(block, 0, 0, running.carriedFrames * 2)
            running.carriedFrames.also { running.carriedFrames = 0 }
        } else if (track.ended) {
            0
        } else {
            readCurrent(track, block, limit)
        }
        if (n == IosDecoder.PENDING) return
        if (n == 0 && !track.ended) track.ended = true
        // The outgoing track ran out before the transition did: silence under the rest of it.
        if (n == 0) {
            n = limit
            block.fill(0f, 0, n * 2)
        }
        var got = readIncoming(into, mixed, n)
        if (got == IosDecoder.PENDING) {
            // The incoming side is still seeking to its cue: the outgoing block is kept for the
            // next round and the commands get their turn meanwhile.
            if (running.carried.size < n * 2) running.carried = FloatArray(n * 2)
            block.copyInto(running.carried, 0, 0, n * 2)
            running.carriedFrames = n
            return
        }
        if (got < n) mixed.fill(0f, got * 2, n * 2)
        val mix = running.mix
        val before = mix.progress
        mix.mix(block, mixed, n, out)
        // Positions: the outgoing side is shown until the handoff, the incoming one after it.
        if (!running.handedOff && mix.progress >= mix.handoffAt) {
            running.handedOff = true
            appendSegment(Segment(written, into, into.played.toLong(), into.ratio(streamRate)))
        }
        sink.write(out, n)
        if (!track.ended) track.played += n * track.ratio(streamRate)
        into.played += got * into.ratio(streamRate)
        written += n
        if (mix.finished || (got == 0 && before >= 1f)) promote(track, running)
    }

    /** The transition is over: the incoming track carries on, easing any stretch back to 1x. */
    private fun promote(outgoing: Track, done: Blend) {
        val into = done.incoming
        blend = null
        _mixing.value = false
        _window.value = null
        if (!done.handedOff) appendSegment(Segment(written, into, into.played.toLong(), into.ratio(streamRate)))
        current = into
        startEase(into, done.mix.plan.beatSeconds)
        closeIfUnused(outgoing, keep = into)
    }

    /** A beat-matching stretch the track keeps after its transition eases back to 1x a step a beat. */
    private fun startEase(track: Track, beatSeconds: Double) {
        if (track.tempo == null || track.tempoRate <= 1.0 || track.tempoEaseStep > 0.0) return
        val steps = ceil((track.tempoRate - 1.0) / TEMPO_STEP_PER_BEAT).toInt().coerceAtLeast(1)
        track.tempoEaseStep = (track.tempoRate - 1.0) / steps
        track.tempoEaseEvery = ((beatSeconds.takeIf { it > 0.0 } ?: EASE_FALLBACK_SECONDS) * streamRate)
            .toLong().coerceAtLeast(1)
        track.tempoEaseNext = track.tempoOutput + track.tempoEaseEvery
    }

    /** The current track's next frames: from its stretch while one is easing back, then the decoder. */
    private fun readCurrent(track: Track, into: FloatArray, frames: Int): Int {
        val tempo = track.tempo
        if (tempo == null || ((track.tempoDrained || track.tempoFinished) && tempo.available == 0)) {
            if (tempo != null) {
                track.tempo = null
                track.tempoDrained = false
                appendSegment(Segment(written, track, track.played.toLong(), track.ratio(streamRate)))
            }
            return read(track, into, frames)
        }
        val ratio = track.ratio(streamRate)
        val n = readStretched(track, tempo, into, frames)
        if (n == IosDecoder.PENDING) return n
        advanceTempoEase(track, n)
        if (track.tempoRate <= 1.0 && !track.tempoDrained && !track.tempoFinished) {
            // Nothing more is pushed: what it holds plays out unstretched, then the decoder takes over.
            tempo.finish()
            track.tempoDrained = true
        }
        if (track.ratio(streamRate) != ratio) {
            appendSegment(Segment(written + n, track, (track.played + n * ratio).toLong(), track.ratio(streamRate)))
        }
        return n
    }

    /** The incoming track's next frames, always through its stretch buffer. */
    private fun readIncoming(track: Track, into: FloatArray, frames: Int): Int {
        if (pendingIncomingForTests > 0) {
            pendingIncomingForTests--
            return IosDecoder.PENDING
        }
        val tempo = track.tempo ?: return read(track, into, frames)
        return readStretched(track, tempo, into, frames)
    }

    private fun readStretched(track: Track, tempo: TempoBuffer, into: FloatArray, frames: Int): Int {
        while (tempo.available < frames * 2 && !track.tempoDrained && !track.tempoFinished) {
            val n = pullStretch(track, tempo)
            if (n == IosDecoder.PENDING) {
                if (tempo.available == 0) return IosDecoder.PENDING
                break
            }
            if (n == 0) break
        }
        if (tempo.available == 0) return 0
        val taken = tempo.take(frames * 2)
        val count = tempo.outputCount
        taken.copyInto(into, 0, 0, count)
        return count / 2
    }

    /** One block of [track] into its stretch: frames read, 0 at its end, or [IosDecoder.PENDING]. */
    private fun pullStretch(track: Track, tempo: TempoBuffer): Int {
        val n = read(track, stage, BLOCK_FRAMES)
        if (n == IosDecoder.PENDING) return n
        if (n == 0) {
            // The end of the file: what the stretcher still holds plays out too.
            tempo.finish()
            track.tempoFinished = true
            return 0
        }
        tempo.speed = track.tempoRate.toFloat()
        tempo.push(stage, n * 2)
        return n
    }

    /** Eases a promoted beatmatch stretch back by at most [TEMPO_STEP_PER_BEAT] each beat. */
    private fun advanceTempoEase(track: Track, frames: Int) {
        // Once the file has ended under the stretch, its tail plays at the speed the stretcher
        // holds: the rate (and so the positions) stays with it.
        if (track.tempoEaseStep <= 0.0 || frames <= 0 || track.tempoFinished) return
        track.tempoOutput += frames
        while (track.tempoOutput >= track.tempoEaseNext && track.tempoRate > 1.0) {
            track.tempoRate = (track.tempoRate - track.tempoEaseStep).coerceAtLeast(1.0)
            track.tempoEaseNext += track.tempoEaseEvery
        }
        if (track.tempoRate <= 1.0001) track.tempoRate = 1.0
    }

    /**
     * Up to [frames] of [track] at the stream's rate into [into]: fewer only at its end, or
     * [IosDecoder.PENDING] while a seek in it is still being worked toward.
     */
    private fun read(track: Track, into: FloatArray, frames: Int): Int = try {
        readOrThrow(track, into, frames)
    } catch (e: IosDecoder.DecodeError) {
        // A file that stops decoding ends there, rather than being asked again every block.
        TrackLog.w(TAG, "${track.title} stopped decoding at ${track.readFrame}: ${e.message}")
        0
    }

    private fun readOrThrow(track: Track, into: FloatArray, frames: Int): Int {
        if (track.rate == streamRate) {
            val n = track.decoder.readSome(into, frames)
            if (n == IosDecoder.PENDING) return n
            track.readFrame += n
            return n
        }
        val converter = track.converter ?: RateConverter(track.rate, streamRate, 2).also { track.converter = it }
        while (track.heldFrames < frames) {
            val n = track.decoder.readSome(source, BLOCK_FRAMES)
            if (n == IosDecoder.PENDING) {
                if (track.heldFrames == 0) return n
                break
            }
            val out: FloatArray
            if (n == 0) {
                // The end of the file: the converter's last frames, so the track is whole.
                if (track.flushed) break
                track.flushed = true
                out = converter.flush()
                if (converter.outputCount == 0) break
            } else {
                track.readFrame += n
                out = converter.process(source, n * 2)
            }
            val count = converter.outputCount
            val need = track.heldFrames * 2 + count
            if (track.held.size < need) track.held = track.held.copyOf(maxOf(need, BLOCK_FRAMES * 4))
            out.copyInto(track.held, track.heldFrames * 2, 0, count)
            track.heldFrames += count / 2
        }
        val n = minOf(frames, track.heldFrames)
        track.held.copyInto(into, 0, 0, n * 2)
        track.held.copyInto(track.held, 0, n * 2, track.heldFrames * 2)
        track.heldFrames -= n
        return n
    }

    /** Decoder output on its way through a converter. */
    private val source = FloatArray(BLOCK_FRAMES * 2)

    /** [track] ran out with no fade: the next one follows, gapless where the rate allows. */
    private fun trackEnded(track: Track) {
        val n = next
        if (n == null) {
            endsAt = written
            return
        }
        next = null
        if (!n.rewind()) {
            closeIfUnused(n)
            endsAt = written
            return
        }
        endsAt = -1
        if (n.rate == streamRate) {
            appendSegment(Segment(written, n, n.played.toLong(), n.ratio(streamRate)))
            current = n
        } else {
            current = n
            drainInto = n
        }
    }

    /** [frames] of [track] alone. */
    private fun write(track: Track, samples: FloatArray, frames: Int) {
        if (frames <= 0) return
        sink.write(samples, frames)
        track.played += frames * track.ratio(streamRate)
        written += frames
    }

    private fun IosPcmSink.write(samples: FloatArray, frames: Int) {
        if (frames > 0) samples.usePinned { write(it.addressOf(0), frames) }
    }

    private fun appendSegment(segment: Segment) {
        heardSegments.store(heardSegments.load() + segment)
    }

    private fun heardNow(): Segment? {
        val segments = heardSegments.load()
        val played = sink.playedFrames()
        return segments.lastOrNull { it.frame <= played } ?: segments.firstOrNull()
    }

    private fun heardFrame(segment: Segment): Long =
        segment.trackFrame + ((sink.playedFrames() - segment.frame).coerceAtLeast(0) * segment.ratio).toLong()

    /** Tells [IosPlayback] what the listener has reached, and lets go of tracks nobody hears. */
    private fun noticeHeard() {
        val segments = heardSegments.load()
        if (segments.isEmpty()) return
        val played = sink.playedFrames()
        val index = segments.indexOfLast { it.frame <= played }.coerceAtLeast(0)
        if (index > 0) {
            heardSegments.store(segments.drop(index))
            segments.take(index).forEach { closeIfUnused(it.track) }
        }
        val heard = segments[index].track
        val gen = streamGeneration
        if (heard !== announced) {
            announced = heard
            main.launch {
                if (gen != generation) return@launch // a load or stop came after it
                loaded = heard
                IosPlayback.onAdvanced(heard.id)
                publish(heard, positionSeconds())
            }
        }
        if (endsAt >= 0 && played >= endsAt && sink.queuedFrames() == 0L) {
            endsAt = -1
            // Nothing more to write: the thread waits for a command, as when paused.
            paused = true
            main.launch {
                if (gen != generation) return@launch
                playing = false
                publishHeard()
                IosPlayback.onEnded()
            }
        }
    }

    private fun closeIfUnused(track: Track, keep: Track? = null) {
        if (track === keep || track === current || track === next || track === incoming || track === drainInto) return
        if (heardSegments.load().any { it.track === track }) return
        if (open.remove(track)) {
            release(track)
            openCount.store(open.size)
        }
    }

    /** Closes [track]'s decoder and lets go of its buffers and of every plan made with it. */
    private fun release(track: Track) {
        track.decoder.close()
        track.tempo = null
        track.converter = null
        track.held = FloatArray(0)
        track.heldFrames = 0
        if (lastPlanFor === track || lastPlanNext === track) {
            lastPlan = null
            lastPlanFor = null
            lastPlanNext = null
        }
    }

    private fun closeAll() {
        current = null
        next = null
        nextId = null
        _window.value = null
        blend = null
        _mixing.value = false
        drainInto = null
        endsAt = -1
        heardSegments.store(emptyList())
        open.forEach(::release)
        open.clear()
        lastPlan = null
        lastPlanFor = null
        lastPlanNext = null
        openCount.store(0)
    }

    /** librempeg's codec names as the Fidelity readout shows them. */
    private fun codecLabel(codec: String): String = when (codec) {
        "aac", "aac_latm" -> "AAC"
        "opus" -> "Opus"
        "vorbis" -> "Vorbis"
        "flac" -> "FLAC"
        "alac" -> "ALAC"
        "mp3", "mp3float" -> "MP3"
        "ac3" -> "AC-3"
        "eac3" -> "E-AC-3"
        "ac4" -> "AC-4"
        "truehd" -> "TrueHD"
        "dca" -> "DTS"
        "ape" -> "APE"
        "wavpack" -> "WavPack"
        else -> if (codec.startsWith("pcm_")) "PCM" else codec.uppercase()
    }
}
