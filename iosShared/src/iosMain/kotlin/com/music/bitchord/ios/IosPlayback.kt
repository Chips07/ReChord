package com.music.bitchord.ios

import com.music.bitchord.data.DebugLog
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.YtMusicRepository
import kotlin.native.Platform
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.bitchord.data.innertube.potoken.IosPoTokenWebView
import com.music.bitchord.data.innertube.potoken.PoTokenGenerator
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.platformHttpClient
import com.music.bitchord.playback.EqLayout
import com.music.bitchord.playback.EqualizerPreset
import com.music.bitchord.playback.FilterKind
import com.music.bitchord.playback.manualCurve
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.readAvailable
import kotlinx.io.Sink
import io.ktor.utils.io.ByteReadChannel
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlin.time.TimeSource
import io.ktor.client.request.header
import io.ktor.client.statement.readRawBytes
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.ui.player.RepeatModes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import kotlinx.coroutines.withContext
import kotlinx.coroutines.IO
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Where the sound goes right now, as AVAudioSession and the engine report it. Swift
 * classifies the port against AVAudioSession.Port: [wireless] for Bluetooth and AirPlay,
 * [builtIn] for the speaker and receiver; [spatial] is the port's Spatial Audio.
 */
data class IosOutputRoute(
    val portName: String,
    val wireless: Boolean,
    val builtIn: Boolean,
    val spatial: Boolean,
    /** The source's sample depth (PCM, FLAC, ALAC); 0 for lossy formats. */
    val sourceBits: Int,
    val outputRateHz: Int,
    val outputChannels: Int,
    /** The playing file's codec ("AAC", "FLAC"…), rate and channels; empty and 0 with nothing loaded. */
    val sourceCodec: String,
    val sourceRateHz: Int,
    val sourceChannels: Int,
    val ioBufferMs: Double,
    /** A crossfade is mixing two tracks this moment. */
    val fading: Boolean,
)

/** The Swift audio engine, installed by the app at launch. Called on the main thread. */
interface IosAudioOutput {
    /** Plays nothing yet; false when the file cannot be opened. Drops any prepared next track. */
    suspend fun load(path: String, song: Song): Boolean
    /** Queues the track after the current one (gapless, crossfaded or mixed); false only when it does not decode. */
    suspend fun prepareNext(path: String, song: Song): Boolean
    /** Forgets the prepared next track. */
    fun clearNext()
    /** False when nothing can play: no track loaded, or the engine would not start. */
    fun play(): Boolean
    fun pause()
    fun stop()
    fun seekTo(seconds: Double)
    /** Where the current track is, in seconds. */
    fun positionSeconds(): Double
    fun durationSeconds(): Double
    fun setCrossfadeSeconds(seconds: Double)
    /** Automix: transitions planned from each track's analysis (tempo, key, structure). */
    fun setAutomix(enabled: Boolean)
    /** Automix's phrase length in bars: 0 adaptive, 8 or 16. */
    fun setPhraseBars(bars: Int)
    /** A skip that blends into the prepared next track [id] over [seconds]; false when it can't (then cut). */
    fun mixNow(id: String, seconds: Double): Boolean
    fun route(): IosOutputRoute
    /** The queue ended: stop the engine and let other apps play. */
    fun endSession()
    /** Whether the lock screen's Next and Previous have anything to do. */
    fun setTransport(hasNext: Boolean, hasPrevious: Boolean)
    /** Whether a track is loaded (play() can start it), as opposed to nothing to start. */
    fun isLoaded(): Boolean
    /** One entry per band: kind 0 bell, 1 low shelf, 2 high shelf. */
    fun setEqualizer(
        enabled: Boolean,
        kinds: List<Int>,
        frequenciesHz: List<Float>,
        gainsDb: List<Float>,
        qs: List<Float>,
        preampDb: Float,
    )
}

/**
 * The queue a screen played from, cache-then-play through [IosAudioOutput]:
 * the current track is downloaded, played, and the next one fetched behind it
 * so the engine can join them gaplessly or crossfade. Streams are
 * InnerTubeXResolver's best stream, decoded by librempeg ([IosAudioEngine]).
 */
object IosPlayback {
    data class State(
        /** What plays: the list a track was picked from, as it was then. */
        val queue: List<Song> = emptyList(),
        val current: Int = -1,
        val playing: Boolean = false,
        val status: String = "",
        val equalizer: EqualizerPreset = EqualizerPreset.FLAT,
        val crossfadeSeconds: Int = 0,
        val automix: Boolean = false,
        /** Automix's phrase length: 0 adaptive, 8 or 16 bars. */
        val phraseBars: Int = 0,
        /** Next blends into the prepared track instead of cutting. */
        val mixOnSkip: Boolean = false,
        val durationMs: Long = 0,
        val loading: Boolean = false,
        /** RepeatModes.OFF / ONE / ALL. */
        val repeatMode: Int = 0,
        val shuffle: Boolean = false,
        /** AutoPlay: YouTube's radio for the playing song tops the queue up near its end (on by default, as on the phone). */
        val autoplay: Boolean = true,
    ) {
        val playingId: String? get() = queue.getOrNull(current)?.videoId
        val song: Song? get() = queue.getOrNull(current)
    }

    private const val TAG = "IosPlayback"
    private const val WINDOW = 1L shl 20
    /**
     * [stallMs]: a download may take as long as the file and the link need (a long mix on a slow line), but
     * not sit with no bytes coming for this long: then it fails, and the track is tried again.
     */
    internal var stallMs = 30_000L

    /** Tests stand in for the network the media is fetched over. */
    internal var httpForTests: io.ktor.client.HttpClient? = null

    /**
     * Runs [block], which calls the progress function it is given whenever it gets somewhere;
     * fails with "no data for …" once [stallMs] pass without a call. Only a stall ends it, never
     * the time it takes in all.
     */
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    internal suspend fun <T> stallGuard(stallMs: Long, block: suspend (progress: () -> Unit) -> T): T = coroutineScope {
        val lastMark = kotlin.concurrent.atomics.AtomicReference(TimeSource.Monotonic.markNow())
        var stalled = false
        val work = async { block { lastMark.store(TimeSource.Monotonic.markNow()) } }
        val watch = launch {
            while (true) {
                delay(minOf(1_000L, stallMs / 4).coerceAtLeast(10L))
                if (lastMark.load().elapsedNow().inWholeMilliseconds > stallMs) {
                    stalled = true
                    work.cancel()
                    return@launch
                }
            }
        }
        try {
            work.await()
        } catch (e: CancellationException) {
            if (stalled) error("no data for ${stallMs / 1000} s") else throw e
        } finally {
            watch.cancel()
        }
    }

    /**
     * [channel] into [out], whatever has arrived as it arrives (at most [buffer] at once): any
     * bytes at all count as [progress], for the download's stall guard. The bytes copied.
     */
    internal suspend fun copyBody(channel: ByteReadChannel, out: Sink, buffer: ByteArray, progress: () -> Unit): Long {
        var got = 0L
        while (true) {
            val n = channel.readAvailable(buffer, 0, buffer.size)
            if (n < 0) break
            if (n > 0) {
                out.write(buffer, 0, n)
                got += n
                progress()
            }
        }
        return got
    }

    /** At most this much is read from the network at once on a stream's way to the file. */
    private const val READ_BYTES = 16 * 1024

    /** A track's possible cache files: a source's copy first, then YouTube's (Opus in WebM, or AAC). */
    private val CACHE_SUFFIXES = IosSources.EXTENSIONS.map { "src.$it" } + listOf("webm", "m4a")
    /** How long a track waits for a source's copy before playing YouTube's. */
    private const val SOURCE_BUDGET_MS = 5_000L
    /** How long a source's copy may take to download (a long FLAC on a slow link) before YouTube's is played. */
    private const val SOURCE_DOWNLOAD_MS = 120_000L
    private const val RESTART_THRESHOLD_MS = 3_000L
    /** How long a skip blends, as on the desktop. */
    private const val SKIP_MIX_SECONDS = 15.0
    private const val GOOGLEVIDEO_REFUSED = 403

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The playhead for the shared player, sampled from the engine while it plays. */
    val position = PlaybackPosition()
    /** The output path, refreshed once a second; what the Fidelity readout scores. */
    val route = MutableStateFlow<IosOutputRoute?>(null)
    /** The track the engine was handed as its next one, by video id: queue edits move indices. */
    private var preparedId: String? = null

    private var output: IosAudioOutput? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var nextJob: Job? = null
    private var downloads = 0
    // A stalled connection gives up after 30 s of silence, so a skipped-away fetch can't hang for good.
    private val http by lazy { platformHttpClient { install(HttpTimeout) { socketTimeoutMillis = 30_000 } } }

    private val cacheDir: String by lazy {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String
        "$caches/media".also { dir ->
            SystemFileSystem.createDirectories(Path(dir))
            // Half downloads a crash left behind.
            SystemFileSystem.list(Path(dir)).filter { it.name.endsWith(".part") }
                .forEach { SystemFileSystem.delete(it, mustExist = false) }
        }
    }

    /** InnerTubeX's remote player config, kept between launches. */
    private object ConfigStore : InnerTubeXResolver.ConfigStore {
        private val defaults = NSUserDefaults.standardUserDefaults
        private fun k(key: String) = "innertubex.$key"
        override fun getString(key: String): String? = defaults.stringForKey(k(key))
        override fun getLong(key: String): Long? = defaults.objectForKey(k(key))?.let { defaults.integerForKey(k(key)) }
        override fun putString(key: String, value: String) = defaults.setObject(value, k(key))
        override fun putLong(key: String, value: Long) = defaults.setInteger(value, k(key))
    }

    private class GoogleVideoRefused(val code: Int) : Exception("googlevideo answered $code")

    private var installJobs = emptyList<Job>()

    /** Swift calls this once at launch. */
    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    fun install(output: IosAudioOutput) {
        // Once per app; again only in tests, which then replace the watchers rather than add to them.
        installJobs.forEach { it.cancel() }
        installJobs = emptyList()
        this.output = output
        if (Platform.isDebugBinary) {
            // Debug builds echo the track log to the Xcode console, as the phone's do to logcat.
            TrackLog.echo = { level, tag, message, _ -> println("$level/$tag: $message") }
            DebugLog.sink = DebugLog.Sink { level, tag, message, _ -> println("$level/$tag: $message") }
            InnerTubeXResolver.debugLogging = true
        }
        InnerTubeXResolver.init(
            store = ConfigStore,
            poTokenProvider = PoTokenGenerator(createMinter = { IosPoTokenWebView.create() }).asTokenProvider(),
        )
        // The last EQ preset and crossfade, as the user left them.
        val preset = IosPrefs.string("equalizer")?.let { name -> EqualizerPreset.entries.firstOrNull { it.name == name } }
        _state.update {
            it.copy(
                equalizer = preset ?: EqualizerPreset.FLAT,
                crossfadeSeconds = IosPrefs.int("crossfadeSeconds", 0),
                automix = IosPrefs.int("automix", 0) == 1,
                phraseBars = IosPrefs.int("automixPhraseBars", 0),
                mixOnSkip = IosPrefs.int("automixOnSkip", 0) == 1,
                autoplay = IosPrefs.int("autoplay", 1) == 1,
            )
        }
        applyEqualizer()
        // The lock screen's Next and Previous follow the queue.
        installJobs += scope.launch {
            state.map { (it.current + 1 < it.queue.size || (it.repeatMode == RepeatModes.ALL && it.queue.isNotEmpty())) to (it.current >= 0) }
                .distinctUntilChanged()
                .collect { (next, previous) -> output.setTransport(next, previous) }
        }
        output.setCrossfadeSeconds(_state.value.crossfadeSeconds.toDouble())
        output.setAutomix(_state.value.automix)
        output.setPhraseBars(_state.value.phraseBars)
        installJobs += scope.launch {
            var tick = 0
            while (true) {
                if (!_state.value.playing) {
                    // Paused or stopped: one last reading, then nothing until something plays.
                    samplePosition()
                    route.value = output.route()
                    _state.first { it.playing }
                }
                samplePosition()
                if (tick++ % 4 == 0) route.value = output.route()
                delay(250)
            }
        }
    }

    private fun samplePosition() {
        val out = output ?: return
        val s = _state.value
        // Real sound, not the glyph (a call shows Pause for the resume to come): lyrics run with it.
        position.report((out.positionSeconds() * 1000).toLong(), isPlaying = soundOn)
        val duration = (out.durationSeconds() * 1000).toLong()
        if (duration > 0 && duration != s.durationMs) _state.update { it.copy(durationMs = duration) }
    }

    /**
     * Plays [songs] from [index]; they become the queue (what follows shuffled when Shuffle is on).
     * [source] (a playlist's, an album's, an artist's name) is the player's "Playing from", carried
     * on each song as the phone does.
     */
    fun play(songs: List<Song>, index: Int, source: String? = null) {
        if (index !in songs.indices) return
        listenerPlays()
        val tagged = if (source.isNullOrBlank()) songs else songs.map { it.copy(playbackSource = source) }
        val queue = if (_state.value.shuffle) tagged.take(index + 1) + tagged.drop(index + 1).shuffled() else tagged
        // A new queue: AutoPlay may ask about any of its songs again, from a clean count.
        autoplayJob?.cancel()
        autoplaySeeds.clear()
        resetAutoplayRetries()
        _state.update { it.copy(queue = queue) }
        playQueued(index)
    }

    /** onEnded's wait for AutoPlay; any track picked meanwhile cancels it. */
    private var endedWait: Job? = null

    /**
     * Plays the queue's [index] (or only loads it, when the listener paused meanwhile). A load
     * that fails (no stream in time, a download that stalls, a file that won't open) is tried
     * once more from scratch, then skipped for the next track, as the phone's
     * PlaybackErrorRecovery does; after [MAX_CONSECUTIVE_SKIPS] tracks in a row playback stops
     * with the reason showing, and Play tries the track again. An engine that will not start is
     * not the track's fault: it stays loaded and paused, and nothing is skipped.
     */
    private fun playQueued(index: Int, attempt: Int = 0) {
        val song = _state.value.queue.getOrNull(index) ?: return
        endedWait?.cancel()
        pruneFetches(setOfNotNull(song.videoId, nextIndexAfter(index)?.let { _state.value.queue.getOrNull(it)?.videoId }))
        job?.cancel()
        nextJob?.cancel()
        output?.stop()
        preparedId = null
        _state.update { it.copy(current = index, loading = true, durationMs = 0) }
        showWish()
        position.report(0, isPlaying = false)
        job = scope.launch {
            runCatching {
                val audio = output ?: error("no audio output")
                var path = cached(song, announce = true)
                if (!audio.load(path, song)) {
                    // A cached file the decoder refuses would fail the same way every time;
                    // the user's own files and downloads are never deleted for it.
                    dropIfCached(path)
                    if (!refusedSource(song, path)) error("the audio file could not be opened")
                    path = cached(song, announce = true) // YouTube's copy instead
                    if (!audio.load(path, song)) {
                        dropIfCached(path)
                        error("the audio file could not be opened")
                    }
                }
                // Loaded: it plays unless the listener paused meanwhile.
                if (wantsPlay && !audio.play()) throw EngineDidNotStart()
            }.onSuccess {
                failedInARow = 0
                skipNote = null
                _state.update { it.copy(loading = false) }
                setWantsPlay(wantsPlay) // the status from "Loading…" to "Playing" or "Paused"
                afterLoad()
            }.onFailure {
                if (it is CancellationException) throw it // another track or search took over
                if (it is EngineDidNotStart) {
                    _state.update { s -> s.copy(loading = false) }
                    // The track is fine (loaded, at its start); iOS would not give the audio (a call).
                    // Ready all the same: Play then starts it with its next track prepared.
                    skipNote = null
                    setWantsPlay(false)
                    status("Paused: the audio could not start")
                    TrackLog.w(TAG, "the engine did not start for ${song.title}", about = song.videoId)
                    afterLoad()
                    return@launch
                }
                val reason = it.message ?: it::class.simpleName
                TrackLog.w(TAG, "play failed (try ${attempt + 1}): $reason", about = song.videoId)
                if (attempt == 0) {
                    // Once more (paused or not: playQueued keeps the listener's wish), for a network
                    // that dropped or a stream that went stale. The failed fetch has already ended
                    // and left `fetches`, so the retry fetches afresh. Still loading meanwhile
                    // (invariant 3), and the song found again by id: the queue may have changed.
                    delay(LOAD_RETRY_DELAY_MS)
                    // The same copy if it is still the current one (a song can be queued twice).
                    val q = _state.value
                    val at = q.current.takeIf { q.queue.getOrNull(it)?.videoId == song.videoId }
                        ?: q.queue.indexOfFirst { e -> e.videoId == song.videoId }
                    if (at >= 0) return@launch playQueued(at, attempt = 1)
                    _state.update { s -> s.copy(loading = false) }
                    setWantsPlay(false) // the song left the queue: nothing to play
                    return@launch
                }
                _state.update { s -> s.copy(loading = false) }
                val next = nextIndexAfter(index)?.takeIf { it != index }
                if (wantsPlay && ++failedInARow < MAX_CONSECUTIVE_SKIPS && next != null) {
                    skipNote = "Skipped ${song.title}: $reason"
                    status(skipNote!!)
                    playQueued(next)
                } else {
                    // Nothing more to try by itself (or paused): the reason shows, and Play tries again.
                    failedInARow = 0
                    skipNote = null
                    setWantsPlay(false)
                    status("Couldn't play ${song.title}: $reason")
                }
            }
        }
    }

    /** What follows a load, played or only readied: positions, the next track, AutoPlay, a collection. */
    private fun afterLoad() {
        // History counts what was heard: a track only readied (paused, or the engine refused) waits for its Play.
        if (wantsPlay) _state.value.song?.let(IosHistory::played)
        samplePosition()
        prepareNext()
        topUpAutoplay()
        IosImages.trackChanged()
    }

    /** The engine would not start a track that loaded: not a reason to skip it. */
    private class EngineDidNotStart : Exception("the audio could not start")

    /*
     * The play state, kept by every path here:
     *  1. [wantsPlay] is the listener's wish. `state.playing` (the app's and mini player's
     *     Play/Pause glyph) shows it, during a load too, and toggle() acts on what it shows; only
     *     during a call does it show something else (6). Set through setWantsPlay/showWish only.
     *  2. Sound comes only when wantsPlay is true, no load is under way, no call holds the audio,
     *     the engine has a track loaded (isLoaded) and the engine started: [soundOn] short of the
     *     last two. An engine that will not start, or will not start again after iOS stopped it,
     *     sets wantsPlay false and pauses (the track stays loaded).
     *  3. `state.loading` is true from playQueued until its load ends: loaded, or given up for good
     *     (then wantsPlay goes false, and Play tries the track again).
     *  4. Swift's `wanted` is true only after a start() that succeeded, until the next pause(); a
     *     start iOS refuses is taken back inside start(), as is a restart after a reset.
     *  5. The lock screen's glyph and clock follow real sound: iOS shows them from the playback
     *     rate (playbackState is macOS-only), and the engine sends rate 1 only while it plays.
     *  6. During a call (interruptionBegan until interruptionEnded, a sound that starts again, or a
     *     media-services reset) the glyph shows [resumeAfterCall]: whether sound comes back after
     *     the call. It is the wish when the call began, kept by a second interruption, set by any
     *     listener Play during the call (listenerPlays), cleared only by a listener Pause or
     *     headphones out; toggle() then cancels or asks for that resume.
     * The status line says the actual state (Loading…, Playing, Paused), never only the glyph.
     * A load, a retry, a skip or AutoPlay's wait at the end that finishes after a Pause therefore
     * leaves its track loaded and paused instead of starting it.
     */
    private var wantsPlay = false

    /** Sets the listener's wish and the shown play state together (invariant 1). */
    private fun setWantsPlay(on: Boolean) {
        wantsPlay = on
        showWish()
    }

    /**
     * What the Play/Pause glyph shows: the wish (invariant 1); during a call, whether sound comes
     * back after it (invariant 6), so a tap there cancels or asks for that.
     */
    private fun showWish() {
        val shown = if (interrupted) resumeAfterCall else wantsPlay
        val sound = soundOn
        _state.update {
            it.copy(playing = shown, status = if (it.loading) it.status else if (sound) "Playing" else "Paused")
        }
    }

    /** Sound wanted and nothing in its way that IosPlayback knows of (invariant 2). */
    private val soundOn: Boolean get() = wantsPlay && !interrupted && !_state.value.loading

    /** The last skip's reason, kept in view while the next track loads. */
    private var skipNote: String? = null

    /** A listener's own Play, Next, Previous or pick: sound wanted, a fresh count of failures, no old skip shown. */
    private fun listenerPlays() {
        failedInARow = 0
        skipNote = null
        // Any Play during a call (Play, Next, a pick…) plays once the call ends, whatever iOS does now.
        if (interrupted) resumeAfterCall = true
        setWantsPlay(true)
    }

    /** Tracks in a row that would not play; past [MAX_CONSECUTIVE_SKIPS] the skipping stops. */
    private var failedInARow = 0
    private const val MAX_CONSECUTIVE_SKIPS = 4
    private const val LOAD_RETRY_DELAY_MS = 1_000L

    /** Fetches the track after the current one and hands it to the engine to join on. */
    private fun prepareNext() {
        nextJob?.cancel()
        // The track being loaded prepares its next one once it plays (playQueued).
        if (_state.value.loading) return
        val song = nextIndex()?.let { _state.value.queue.getOrNull(it) }
        if (song?.videoId != preparedId) {
            // What the engine holds is no longer next (queue edit, repeat change, end of queue).
            output?.clearNext()
            preparedId = null
        }
        if (song == null || song.videoId == preparedId) return
        nextJob = scope.launch {
            runCatching { cached(song, announce = false) }
                .onSuccess { path ->
                    val stillNext = nextIndex()?.let { _state.value.queue.getOrNull(it)?.videoId } == song.videoId
                    if (!stillNext || _state.value.loading) return@onSuccess // the queue moved meanwhile
                    if (output?.prepareNext(path, song) == false) {
                        dropIfCached(path)
                        // A source's copy the decoder refuses: YouTube's is fetched when the track is reached.
                        refusedSource(song, path)
                    } else {
                        preparedId = song.videoId
                    }
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    // The engine then stops at the end of the current track and the user is told.
                    TrackLog.w(TAG, "next track not ready: ${it.message}", about = song.videoId)
                }
        }
    }

    /**
     * The cached file for [song], resolved and downloaded first if needed. A
     * client whose URL googlevideo refuses is excluded for this track and the
     * track resolved once more, as the phone's playback does.
     */
    private suspend fun cached(song: Song, announce: Boolean): String {
        song.localPath?.let { path ->
            // A file on this iPhone: played from where it is, never looked up online.
            check(SystemFileSystem.exists(Path(path))) { "the file is no longer on this iPhone" }
            return path
        }
        cachedFile(song.videoId)?.let { if (isCacheFile(it)) IosMediaCache.touch(it); return it }
        // A fetch that finished while the files were being checked (on IO) left its file behind.
        if (song.videoId !in fetches) {
            justFetched[song.videoId]
                ?.takeIf { !(song.videoId in sourceRefused && ".src." in it) && SystemFileSystem.exists(Path(it)) }
                ?.let { return it }
        }
        // One fetch per track, not tied to whoever asked first: Next on a track still being
        // prefetched, or Play during a download, waits for it instead of starting over.
        val fetch = fetches.getOrPut(song.videoId) {
            scope.async {
                fetch(song).also { path ->
                    justFetched[song.videoId] = path
                    if (justFetched.size > 8) justFetched.remove(justFetched.keys.first())
                    // The trim runs after this fetch has left `fetches` and before the next track
                    // is prepared from it: its file is kept by name.
                    trimCache(alsoKeep = song.videoId)
                }
            }.also { d ->
                d.invokeOnCompletion { fetches.remove(song.videoId) }
            }
        }
        if (announce) status(skipNote?.let { "$it · Loading ${song.title}…" } ?: "Loading ${song.title}…")
        return fetch.await()
    }

    /** Fetches nobody will play any more (skipped past) are stopped, not downloaded to the end. */
    private fun pruneFetches(keep: Set<String>) {
        // A download's fetch is pinned: skipping past its track doesn't cancel the download.
        fetches.filterKeys { it !in keep && it !in pinned.keys }.values.forEach { it.cancel() }
    }

    /** In-flight fetches by video id; touched on the main thread only. */
    private val fetches = mutableMapOf<String, Deferred<String>>()

    /** A file already on the device for [id]: a download first, then the cache (a source's copy, then YouTube's). */
    private suspend fun cachedFile(id: String): String? {
        if (!isFileSafeId(id)) return null
        // A downloaded source copy that wouldn't decode this session is passed over for YouTube's.
        val download = IosDownloads.fileFor(id)?.takeUnless { id in sourceRefused && IosDownloads.isSourceCopy(id) }
        val suffixes = if (id in sourceRefused) CACHE_SUFFIXES.filterNot { it.startsWith("src.") } else CACHE_SUFFIXES
        val candidates = listOfNotNull(download) + suffixes.map { "$cacheDir/$id.$it" }
        return withContext(Dispatchers.IO) { candidates.firstOrNull { SystemFileSystem.exists(Path(it)) } }
    }

    /** [song]'s file, fetched as playback would fetch it; for a download to copy. */
    internal suspend fun fileFor(song: Song): String = cached(song, announce = false)

    private suspend fun fetch(song: Song): String {
        check(isFileSafeId(song.videoId)) { "not a playable id" }
        fromSource(song)?.let { return it }
        repeat(2) { attempt ->
            // YouTube's best: Opus in WebM where it has it, else AAC in MP4. librempeg plays both.
            val stream = resolve(song.videoId) ?: error("no audio stream")
            val path = "$cacheDir/${song.videoId}.${if ("webm" in stream.mimeType) "webm" else "m4a"}"
            try {
                download(stream.url, stream.headers, path)
                return path
            } catch (e: GoogleVideoRefused) {
                InnerTubeXResolver.exclude(song.videoId, stream.profileId)
                if (attempt == 1) throw e
            }
        }
        error("unreachable")
    }

    /**
     * YouTube's stream for [id], never waited on for good: a resolve that hangs (a first launch's
     * cold start, a request NSURLSession lets sit for its 60 s) is given [resolveTimeoutMs], then
     * tried once more, warm by then; after that the track fails as any other would.
     */
    private suspend fun resolve(id: String): InnerTubeXResolver.Extracted? {
        repeat(RESOLVE_TRIES) { attempt ->
            val outcome = withTimeoutOrNull(resolveTimeoutMs) { Result.success(resolveForTests?.invoke(id) ?: InnerTubeXResolver.extract(id, maxKbps = Int.MAX_VALUE)) }
            if (outcome != null) return outcome.getOrThrow()
            TrackLog.w(TAG, "finding the stream took over ${resolveTimeoutMs / 1000} s (try ${attempt + 1})", about = id)
        }
        error("the stream could not be found in time")
    }

    private const val RESOLVE_TRIES = 2

    /** How long one look-up of a stream may take; tests shorten it. */
    internal var resolveTimeoutMs = 20_000L

    /** Tests stand in for the resolver (one that never answers). */
    internal var resolveForTests: (suspend (String) -> InnerTubeXResolver.Extracted?)? = null

    /** [song]'s file fetched from YouTube's stream alone, for tests. */
    internal suspend fun fetchForTests(song: Song): String = fetch(song)

    /**
     * A copy from a configured source (JioSaavn, an addon) instead of YouTube's,
     * when one answers within [SOURCE_BUDGET_MS] and the engine can play it: the
     * phone's substituteForYouTube, the same strict match. The budget is a hard
     * limit: the lookup runs beside this call, which stops waiting at the budget
     * and cancels it without joining (its blocking hops finish on their own
     * timeouts); a late answer is simply dropped.
     */
    private suspend fun fromSource(song: Song): String? {
        if (song.isVideo || song.videoId in sourceRefused) return null
        val lookup = scope.async(Dispatchers.Default) {
            runCatching { SourceResolver.substituteForYouTube(TrackMatcher.targetOf(song)) }.getOrNull()
        }
        val stream = try {
            withTimeoutOrNull(SOURCE_BUDGET_MS) { lookup.await() }
        } finally {
            lookup.cancel() // also when this fetch itself is cancelled
        }?.takeIf(IosSources::playable) ?: return null
        val dest = "$cacheDir/${song.videoId}.src.${IosSources.extensionFor(stream)}"
        return try {
            withTimeoutOrNull(SOURCE_DOWNLOAD_MS) { downloadWhole(stream.url, stream.headers, dest) }
                ?: error("the download took longer than ${SOURCE_DOWNLOAD_MS / 1000} s")
            TrackLog.d(TAG, "'${song.title}' from a source: ${stream.format.summary}")
            dest
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "source copy of '${song.title}' failed, playing YouTube's: ${AddonClient.redactMessage(e.message)}")
            null
        }
    }

    /**
     * Ids whose source copy the decoder refused this session: they play YouTube's
     * instead of fetching the same copy again. Touched on the main thread only.
     */
    private val sourceRefused = mutableSetOf<String>()

    /** True, and [song] marked, when [path] was a source's copy; false for YouTube's own file. */
    private fun refusedSource(song: Song, path: String): Boolean {
        // A source's copy, in the cache or kept as a download (which is left in place).
        val isSource = ".src." in path || (path == IosDownloads.fileFor(song.videoId) && IosDownloads.isSourceCopy(song.videoId))
        if (!isSource) return false
        sourceRefused += song.videoId
        justFetched.remove(song.videoId) // that shortcut may hold the refused copy
        TrackLog.w(TAG, "the source copy of '${song.title}' did not open; YouTube's instead", about = song.videoId)
        return true
    }

    /**
     * Ids whose files a trim or a clear never takes: the playing and the prepared track, those
     * being fetched, and those [pin]ned (a download copying its file out). Main thread only.
     */
    private fun inUse(): Set<String> {
        val s = _state.value
        return (listOfNotNull(s.queue.getOrNull(s.current)?.videoId, preparedId) + fetches.keys + pinned.keys).toSet()
    }

    /** Pins by id, counted: a stopped download still copying and a new one for the same id each hold one. */
    private val pinned = mutableMapOf<String, Int>()
    internal fun pin(id: String) { pinned[id] = (pinned[id] ?: 0) + 1 }
    internal fun unpin(id: String) {
        val left = (pinned[id] ?: return) - 1
        if (left > 0) pinned[id] = left else pinned -= id
    }
    internal fun isPinned(id: String) = id in pinned

    /**
     * Before [id]'s file is deleted: the engine lets go of it if it is the prepared next track
     * (its schedule reads the file at the join). The playing file can go: its open handle stays.
     */
    internal fun releaseFile(id: String) {
        if (preparedId == id) {
            output?.clearNext()
            preparedId = null
        }
    }

    /** After a release: the next track prepared again, from whatever file it has now. */
    internal fun prepareAgain() = prepareNext()

    private fun isCacheFile(path: String) = path.startsWith("$cacheDir/")

    /** Deletes [path] only when it is one of the cache's own files. */
    private fun dropIfCached(path: String) {
        if (isCacheFile(path)) SystemFileSystem.delete(Path(path), mustExist = false)
    }

    /**
     * The cache's file work, one run at a time (two trims at once would both count the same
     * files and delete twice the excess). What is in use is read on Main at the start of each
     * run; the run itself is on IO.
     */
    private val cacheWork = Mutex()

    private suspend fun <T> cacheRun(work: (keep: Set<String>) -> T): T = cacheWork.withLock {
        val keep = inUse()
        withContext(Dispatchers.IO) { work(keep) }
    }

    /** The last few fetched files, by id; Main only. */
    private val justFetched = LinkedHashMap<String, String>()

    private fun trimCache(alsoKeep: String? = null) {
        scope.launch { cacheRun { keep -> IosMediaCache.trim(cacheDir, keep + listOfNotNull(alsoKeep)) } }
    }

    /** For Settings: the cache's size, its cap, and clearing it. */
    suspend fun cacheSizeBytes(): Long = withContext(Dispatchers.IO) { IosMediaCache.sizeBytes(cacheDir) }
    suspend fun stepCacheLimit(up: Boolean) {
        IosMediaCache.step(up)
        cacheRun { keep -> IosMediaCache.trim(cacheDir, keep) }
    }
    suspend fun clearCache(): Long {
        sourceRefused.clear()
        justFetched.clear()
        return cacheRun { keep -> IosMediaCache.clear(cacheDir, keep) }
    }

    /** Source copies in the cache, dropped when what may serve them changes (quality, sources). */
    fun forgetSourceCopies() {
        sourceRefused.clear()
        justFetched.clear()
        scope.launch {
            cacheRun { keep ->
                SystemFileSystem.list(Path(cacheDir))
                    .filter { ".src." in it.name && it.name.substringBefore('.') !in keep && !it.name.endsWith(".part") }
                    .forEach { SystemFileSystem.delete(it, mustExist = false) }
            }
        }
    }

    /** One plain GET streamed to disk: a source's CDN, unlike googlevideo, serves the file whole. */
    private suspend fun downloadWhole(url: String, headers: Map<String, String>, dest: String) {
        val tmp = Path("$dest.${++downloads}.part")
        try {
            http.prepareGet(url) {
                headers.forEach { (k, v) -> header(k, v) }
                // Content-Length is then the file's own length, which the check below compares.
                header("Accept-Encoding", "identity")
            }.execute { response ->
                // A whole file only: a 206 from a ranged header would be a fragment of one.
                check(response.status.value == 200) { "source answered ${response.status.value}" }
                val channel = response.bodyAsChannel()
                var total = 0L
                withContext(Dispatchers.IO) {
                    SystemFileSystem.sink(tmp).buffered().use { out ->
                        while (!channel.isClosedForRead) {
                            val chunk = channel.readRemaining(WINDOW)
                            total += out.transferFrom(chunk)
                        }
                    }
                }
                channel.closedCause?.let { throw it } // closed by an error, not by the end of the file
                // Only a whole file goes into the cache: a short one would be reused forever.
                val expected = response.headers["Content-Length"]?.toLongOrNull()
                check(total > 0 && (expected == null || total == expected)) { "download stopped at $total of $expected bytes" }
            }
            SystemFileSystem.atomicMove(tmp, Path(dest))
        } finally {
            SystemFileSystem.delete(tmp, mustExist = false)
        }
    }

    /** The whole file in 1 MiB ranges, as the desktop's DesktopRangeStream reads googlevideo. */
    internal suspend fun download(url: String, headers: Map<String, String>, dest: String) {
        // Unique per call: a cancelled download of the same track may still be closing its own.
        val tmp = Path("$dest.${++downloads}.part")
        try {
            stallGuard(stallMs) { progress ->
            val buffer = ByteArray(READ_BYTES)
            SystemFileSystem.sink(tmp).buffered().use { out ->
                var start = 0L
                var total = Long.MAX_VALUE
                while (start < total) {
                    // Streamed into the file a small chunk at a time: a whole window held in memory
                    // (and copied once more) was megabytes of garbage a track, which the Kotlin heap
                    // grew to hold and kept.
                    (httpForTests ?: http).prepareGet(url) {
                        header("Range", "bytes=$start-${start + WINDOW - 1}")
                        header("Accept-Encoding", "identity")
                        headers.forEach { (k, v) -> header(k, v) }
                    }.execute { response ->
                        if (response.status.value == GOOGLEVIDEO_REFUSED) throw GoogleVideoRefused(response.status.value)
                        check(response.status.value in 200..299) { "googlevideo answered ${response.status.value}" }
                        total = response.headers["Content-Range"]?.substringAfterLast('/')?.trim()?.toLongOrNull()
                            ?: error("googlevideo did not say how long the file is")
                        val channel = response.bodyAsChannel()
                        var got = 0L
                        got = withContext(Dispatchers.IO) { copyBody(channel, out, buffer, progress) }
                        channel.closedCause?.let { throw it }
                        check(got > 0) { "googlevideo sent an empty range at $start" }
                        start += got
                    }
                }
                // Only a whole file goes into the cache: a short one would be reused forever.
                check(start == total) { "download stopped at $start of $total bytes" }
            }
            }
            SystemFileSystem.atomicMove(tmp, Path(dest))
        } finally {
            SystemFileSystem.delete(tmp, mustExist = false)
        }
    }

    fun toggle() {
        val s = _state.value
        if (s.current < 0) return
        when {
            // What the glyph shows (invariants 1 and 6): Pause when sound is wanted (or comes back
            // after a call), Play otherwise; during a load too, where Pause means it only loads.
            s.playing -> pause()
            else -> resume()
        }
    }

    /** The equalizer presets Settings offers (Custom needs the phone's band editor). */
    val equalizerPresets: List<EqualizerPreset> get() = EqualizerPreset.entries.filter { it != EqualizerPreset.CUSTOM }

    fun setEqualizer(preset: EqualizerPreset) {
        _state.update { it.copy(equalizer = preset) }
        IosPrefs.putString("equalizer", preset.name)
        applyEqualizer()
    }

    /** Crossfade in whole seconds, 0 (off) to [MAX_CROSSFADE_SECONDS]. */
    fun setCrossfade(seconds: Int) {
        val clamped = seconds.coerceIn(0, MAX_CROSSFADE_SECONDS)
        _state.update { it.copy(crossfadeSeconds = clamped) }
        IosPrefs.putInt("crossfadeSeconds", clamped)
        output?.setCrossfadeSeconds(clamped.toDouble())
    }

    const val MAX_CROSSFADE_SECONDS = 12

    /** Automix's phrase length: 0 adaptive, 8 or 16 bars. */
    fun choosePhraseBars(bars: Int) {
        _state.update { it.copy(phraseBars = bars) }
        IosPrefs.putInt("automixPhraseBars", bars)
        output?.setPhraseBars(bars)
    }

    /** Cycles the shared presets, the phone's twelve-band curves. */
    fun cycleEqualizer() {
        val presets = EqualizerPreset.entries.filter { it != EqualizerPreset.CUSTOM }
        val nextPreset = presets[(presets.indexOf(_state.value.equalizer) + 1) % presets.size]
        _state.update { it.copy(equalizer = nextPreset) }
        IosPrefs.putString("equalizer", nextPreset.name)
        applyEqualizer()
    }

    private fun applyEqualizer() {
        val preset = _state.value.equalizer
        val curve = manualCurve(preset.bands)
        output?.setEqualizer(
            enabled = preset != EqualizerPreset.FLAT,
            kinds = EqLayout.slots.map {
                when (it.kind) {
                    FilterKind.BELL -> 0
                    FilterKind.LOW_SHELF -> 1
                    FilterKind.HIGH_SHELF -> 2
                }
            },
            frequenciesHz = EqLayout.slots.map { it.frequencyHz },
            gainsDb = curve.gainsDb.toList(),
            qs = curve.qs.toList(),
            preampDb = curve.preampDb,
        )
    }

    /** Off, 3 s, 6 s, 12 s. */
    fun cycleCrossfade() {
        val steps = listOf(0, 3, 6, 12)
        val seconds = steps[(steps.indexOf(_state.value.crossfadeSeconds) + 1) % steps.size]
        _state.update { it.copy(crossfadeSeconds = seconds) }
        IosPrefs.putInt("crossfadeSeconds", seconds)
        output?.setCrossfadeSeconds(seconds.toDouble())
    }

    /** Automix on or off. Its fade length, when the planner has no better one, is Crossfade's (else 6 s). */
    fun toggleAutomix() {
        val on = !_state.value.automix
        _state.update { it.copy(automix = on) }
        IosPrefs.putInt("automix", if (on) 1 else 0)
        output?.setAutomix(on)
    }

    /** Adaptive, 8 bars, 16 bars: how long an Automix transition runs. */
    fun cyclePhraseBars() {
        val steps = listOf(0, 8, 16)
        val bars = steps[(steps.indexOf(_state.value.phraseBars) + 1) % steps.size]
        _state.update { it.copy(phraseBars = bars) }
        IosPrefs.putInt("automixPhraseBars", bars)
        output?.setPhraseBars(bars)
    }

    fun toggleAutoplay() {
        val on = !_state.value.autoplay
        _state.update { it.copy(autoplay = on) }
        IosPrefs.putInt("autoplay", if (on) 1 else 0)
        if (on) topUpAutoplay()
    }

    private var autoplayJob: Job? = null
    /** Seeds already asked: one whose radio gave nothing new is not asked again for this queue. */
    private val autoplaySeeds = mutableSetOf<String>()

    /**
     * Near the end of the queue (the playing track is the last or next to last), with AutoPlay on
     * and not under Repeat All (as the phone), YouTube's radio for the playing song adds up to
     * [MAX_QUEUED_AUTOPLAY] songs ahead: none already queued, none disliked, each carrying the
     * seed's "Playing from". As the phone's AutoPlay, without its taste ranking. A look-up that
     * fails gives its seed back and is tried again after [AUTOPLAY_RETRY_MS], as the phone's
     * watchdog does; a track change while it runs looks again for the new track.
     */
    private fun topUpAutoplay() {
        val s = _state.value
        val seed = s.song ?: return
        // A file on this iPhone has no YouTube id ("local:…" is not one), so no radio to ask.
        if (!s.autoplay || s.repeatMode == RepeatModes.ALL || !isFileSafeId(seed.videoId)) return
        val ahead = s.queue.size - s.current - 1
        if (ahead > 1 || autoplayJob?.isActive == true || seed.videoId in autoplaySeeds) return
        autoplaySeeds += seed.videoId
        autoplayJob = scope.launch {
            val radio = radioForTests.let { stand -> if (stand != null) stand(seed.videoId) else YtMusicRepository.autoplayRadioPage(seed.videoId).getOrNull()?.songs }
            val now = _state.value
            if (now.song?.videoId != seed.videoId) {
                // Moved on meanwhile: this seed's answer is not wanted; the new track is asked.
                autoplaySeeds -= seed.videoId
                scope.launch { topUpAutoplay() }
                return@launch
            }
            if (radio == null) {
                // Offline, or YouTube did not answer: not a seed with nothing to give.
                autoplaySeeds -= seed.videoId
                // Offline: not a try; the network coming back asks again (networkBack).
                if (!IosDownloads.isOnline) return@launch
                // Online and unanswered: asked again later, one timer at a time, further apart each
                // time, a few times at most; a timer that fires while paused leaves it to Play.
                val tries = if (autoplayRetrySeed == seed.videoId) autoplayRetries + 1 else 1
                autoplayRetrySeed = seed.videoId
                autoplayRetries = tries
                autoplayRetry?.cancel()
                if (tries > AUTOPLAY_MAX_RETRIES) return@launch
                autoplayRetry = scope.launch {
                    delay(AUTOPLAY_RETRY_MS shl (tries - 1))
                    if (_state.value.song?.videoId == seed.videoId && wantsPlay && IosDownloads.isOnline) topUpAutoplay()
                }
                return@launch
            }
            // Answered: the retry count starts afresh for whatever fails next.
            resetAutoplayRetries()
            if (!now.autoplay) return@launch
            val queued = now.queue.mapTo(HashSet()) { it.videoId }
            val disliked = LikeState.dislikedIds()
            val room = MAX_QUEUED_AUTOPLAY - (now.queue.size - now.current - 1)
            val added = radio.filter { it.videoId !in queued && it.videoId !in disliked && !it.isVideo }
                .distinctBy { it.videoId }
                .take(room.coerceAtLeast(0))
                // As the phone's AutoPlay: the seed's radio and "Playing from" carry on.
                .map { it.copy(radioName = seed.radioName, playbackSource = seed.playbackSource) }
            if (added.isEmpty()) return@launch
            _state.update { it.copy(queue = it.queue + added) }
            TrackLog.d(TAG, "AutoPlay added ${added.size} after '${seed.title}'", about = seed.videoId)
            prepareNext()
        }
    }

    /** A failed AutoPlay look-up is asked again after this long (doubling), as the phone's watchdog. */
    private const val AUTOPLAY_RETRY_MS = 15_000L
    private const val AUTOPLAY_MAX_RETRIES = 3
    private var autoplayRetry: Job? = null
    private var autoplayRetrySeed: String? = null
    private var autoplayRetries = 0

    internal val autoplayRetriesForTests: Int get() = autoplayRetries

    /** Tests: every job here stopped and the play state back to rest, so nothing outlives a test. */
    internal fun resetForTests() {
        listOfNotNull(job, nextJob, autoplayJob, autoplayRetry, endedWait).forEach { it.cancel() }
        fetches.values.forEach { it.cancel() }
        resetAutoplayRetries()
        autoplaySeeds.clear()
        interrupted = false
        resumeAfterCall = false
        failedInARow = 0
        skipNote = null
        wantsPlay = false
        _state.update { it.copy(loading = false, playing = false) }
    }

    private fun resetAutoplayRetries() {
        autoplayRetry?.cancel()
        autoplayRetry = null
        autoplayRetrySeed = null
        autoplayRetries = 0
    }

    /** Tests stand in for YouTube's radio (null: it did not answer). */
    internal var radioForTests: (suspend (String) -> List<Song>?)? = null

    /** The network is back (IosDownloads' path monitor): AutoPlay asks again if it was waiting on it. */
    internal fun networkBack() = topUpAutoplay()

    /** Most AutoPlay songs queued ahead of the playing one, as on the phone. */
    private const val MAX_QUEUED_AUTOPLAY = 10

    fun toggleMixOnSkip() {
        val on = !_state.value.mixOnSkip
        _state.update { it.copy(mixOnSkip = on) }
        IosPrefs.putInt("automixOnSkip", if (on) 1 else 0)
    }

    /** What follows the current track under the repeat mode, or null at the end. */
    private fun nextIndex(): Int? = nextIndexAfter(_state.value.current)

    private fun nextIndexAfter(current: Int): Int? {
        val s = _state.value
        return when {
            s.repeatMode == RepeatModes.ONE -> current
            current + 1 < s.queue.size -> current + 1
            s.repeatMode == RepeatModes.ALL && s.queue.isNotEmpty() -> 0
            else -> null
        }
    }

    // Swift: remote commands and the engine's track events.
    /**
     * The next track. With Mix on skip, a next track already prepared is blended into over
     * [SKIP_MIX_SECONDS] (the desktop's length); the engine's handoff then moves the queue.
     */
    /** False when there is no next track (the lock screen then says there was nothing to do). */
    fun next(mix: Boolean = true): Boolean {
        val s = _state.value
        val index = if (s.current + 1 < s.queue.size) s.current + 1 else if (s.repeatMode == RepeatModes.ALL) 0 else return false
        // A blend only out of real sound, taken before this Play: paused, loading or in a call,
        // Next loads the next track and plays it from its start.
        val sounding = soundOn
        listenerPlays()
        val upcoming = s.queue.getOrNull(index)?.videoId
        if (mix && sounding && s.mixOnSkip && s.repeatMode != RepeatModes.ONE && upcoming != null &&
            upcoming == preparedId && output?.mixNow(upcoming, SKIP_MIX_SECONDS) == true
        ) {
            return true
        }
        playQueued(index)
        return true
    }

    /** Back to the start when a few seconds in, as every player does; otherwise the track before. */
    fun previous() {
        if (position.positionMs > RESTART_THRESHOLD_MS) return seekTo(0) // a seek, playing or paused as it was
        val index = (_state.value.current - 1).coerceAtLeast(0)
        if (index !in _state.value.queue.indices) return
        listenerPlays()
        playQueued(index)
    }

    /** The engine moved into the next track, [id] (gapless or at a crossfade's start). */
    fun onAdvanced(id: String) {
        preparedId = null
        val s = _state.value
        val index = nextIndex()?.takeIf { s.queue.getOrNull(it)?.videoId == id }
            // From the current track on: an earlier copy of the same song in the queue is not the one that came next.
            ?: (s.current.coerceAtLeast(0) until s.queue.size).firstOrNull { s.queue[it].videoId == id }
            ?: s.queue.indexOfFirst { it.videoId == id }
        if (index < 0) {
            // The engine moved into a track the queue no longer has: stop rather than show the wrong one.
            nextJob?.cancel()
            output?.stop()
            setWantsPlay(false)
            return
        }
        // The old track's length goes with it: the lyrics lookup takes the first length it sees.
        _state.update { it.copy(current = index, durationMs = 0) }
        showWish()
        _state.value.song?.let(IosHistory::played)
        samplePosition()
        prepareNext()
        topUpAutoplay()
        IosImages.trackChanged()
    }

    /** The current track ended with nothing prepared after it. */
    fun onEnded() {
        val index = nextIndex()
        val filling = autoplayJob
        if (index != null) {
            playQueued(index)
        } else if (filling?.isActive == true) {
            // AutoPlay is still asking for what comes next: on with it once it answers, unless the
            // listener picked something else meanwhile (which cancels this wait).
            endedWait = scope.launch {
                filling.join()
                // On to it even if paused meanwhile: playQueued loads it paused, and Play then plays
                // the new track rather than the one that ended.
                val after = nextIndex()
                if (after != null) playQueued(after) else { setWantsPlay(false); output?.endSession() }
            }
        } else {
            setWantsPlay(false)
            output?.endSession()
        }
    }

    fun seekTo(ms: Long) {
        output?.seekTo(ms / 1000.0)
        position.seeks++
        samplePosition()
    }

    fun seekFraction(fraction: Float) = seekTo((_state.value.durationMs * fraction.coerceIn(0f, 1f)).toLong())

    fun jumpTo(index: Int) {
        if (index !in _state.value.queue.indices) return
        listenerPlays()
        playQueued(index)
    }

    /**
     * Takes out of the queue every song but the playing one that [gone] picks (a removed folder's
     * files): each would otherwise be tried, fail and be skipped in turn.
     */
    fun removeQueued(gone: (Song) -> Boolean) {
        val s = _state.value
        val keep = s.queue.withIndex().filter { (i, song) -> i == s.current || !gone(song) }
        if (keep.size == s.queue.size) return
        _state.update { it.copy(queue = keep.map { k -> k.value }, current = keep.indexOfFirst { k -> k.index == s.current }) }
        queueEdited()
    }

    fun removeAt(index: Int) {
        val s = _state.value
        if (index !in s.queue.indices || index == s.current) return
        _state.update {
            it.copy(queue = it.queue.toMutableList().apply { removeAt(index) }, current = if (index < it.current) it.current - 1 else it.current)
        }
        queueEdited()
    }

    fun move(from: Int, to: Int) {
        val s = _state.value
        if (from !in s.queue.indices || to !in s.queue.indices || from == to) return
        val moved = s.queue.toMutableList().apply { add(to, removeAt(from)) }
        // By position, not by song: the same song can be queued twice.
        val current = when {
            from == s.current -> to
            from < s.current && to >= s.current -> s.current - 1
            from > s.current && to <= s.current -> s.current + 1
            else -> s.current
        }
        _state.update { it.copy(queue = moved, current = current) }
        queueEdited()
    }

    /**
     * After an edit of the queue or its modes: the next track prepared again, and AutoPlay asked
     * again; with the playing track now the last, its seed is forgotten first (as the phone's
     * autoplayQueueNeedsRefresh), or a cleared queue would stay empty.
     */
    private fun queueEdited() {
        prepareNext()
        val s = _state.value
        if (s.current == s.queue.size - 1) s.song?.let { autoplaySeeds -= it.videoId }
        topUpAutoplay()
    }

    /** Everything but the playing track goes. */
    fun clearQueue() {
        val song = _state.value.song ?: return
        _state.update { it.copy(queue = listOf(song), current = 0) }
        queueEdited()
    }

    fun cycleRepeat() {
        _state.update {
            it.copy(repeatMode = when (it.repeatMode) {
                RepeatModes.OFF -> RepeatModes.ALL
                RepeatModes.ALL -> RepeatModes.ONE
                else -> RepeatModes.OFF
            })
        }
        queueEdited()
    }

    /** Shuffles what comes after the playing track; turning it off leaves the order as it is. */
    fun toggleShuffle() {
        val s = _state.value
        if (!s.shuffle && s.current >= 0) {
            val head = s.queue.take(s.current + 1)
            _state.update { it.copy(shuffle = true, queue = head + s.queue.drop(s.current + 1).shuffled()) }
        } else {
            _state.update { it.copy(shuffle = !s.shuffle) }
        }
        queueEdited()
    }

    /** Swift: Play from the lock screen, or iOS saying an interruption is over. */
    fun resume(): Boolean {
        val s = _state.value
        val audio = output
        if (s.current < 0 || audio == null) return false
        listenerPlays()
        if (s.loading) return true // it starts once loaded (invariant 2)
        // AutoPlay's wait at the end decides: the track it brings plays (the ended one would only
        // start over until then).
        if (endedWait?.isActive == true) return true
        if (!audio.isLoaded()) {
            // Nothing loaded (a track that failed, the engine stopped): Play loads it again.
            playQueued(s.current)
            return true
        }
        if (!audio.play()) {
            // Loaded, but iOS would not give the audio: it stays where it is. During a call, the
            // Play still counts: it plays once the call ends.
            setWantsPlay(false)
            status("Paused: the audio could not start")
            return false
        }
        // Sound again: any call is over, whether or not iOS said so.
        clearInterruption()
        // A track readied earlier is heard now (History keeps one entry per song at its top).
        s.song?.let(IosHistory::played)
        // A start that came after the engine had refused one: its next track is readied now.
        if (preparedId == null) prepareNext()
        topUpAutoplay()
        return true
    }

    /** Swift: Pause from the lock screen, an interruption, or headphones unplugged. */
    fun pause() {
        resumeAfterCall = false // a listener's Pause (or headphones out) outlasts a call
        pauseNow()
    }

    private fun clearInterruption() {
        if (!interrupted && !resumeAfterCall) return
        interrupted = false
        resumeAfterCall = false
        showWish()
    }

    /**
     * Swift: iOS stopped the audio and it would not start again (a media-services reset, a route
     * change), with sound wanted: nothing plays, so the wish goes (invariant 2), and Play tries.
     */
    fun outputCouldNotRestart() {
        pauseNow() // the engine too: its rate (the lock screen's clock and glyph) goes to 0
        status("Paused: the audio could not start")
    }

    private fun pauseNow() {
        // AutoPlay's wait at the end goes on: it loads the next track paused (invariant 1).
        output?.pause()
        setWantsPlay(false)
    }

    /** A call (or Siri) took the audio, and whether sound was wanted when it did. */
    private var interrupted = false
    private var resumeAfterCall = false

    /**
     * Swift: iOS interrupted the audio. Whether sound comes back afterwards follows the
     * listener's wish at this moment (a track loading to play counts), not the engine's state;
     * only a Pause or headphones out during the call takes it back, and a Play during it sets it.
     */
    fun interruptionBegan() {
        // A second one before the first ended keeps what the first knew.
        resumeAfterCall = (interrupted && resumeAfterCall) || wantsPlay
        interrupted = true
        pauseNow()
    }

    /** Swift: the interruption ended; iOS says whether resuming is fitting ([shouldResume]). */
    fun interruptionEnded(shouldResume: Boolean) {
        val resume = shouldResume && resumeAfterCall
        interrupted = false
        resumeAfterCall = false
        showWish()
        if (resume) resume()
    }

    private fun status(text: String) = _state.update { it.copy(status = text) }
}
