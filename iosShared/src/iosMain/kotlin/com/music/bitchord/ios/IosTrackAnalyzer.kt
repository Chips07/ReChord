package com.music.bitchord.ios

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.sources.LruRows
import com.music.bitchord.ios.rechord.rc_free
import com.music.bitchord.ios.rechord.rc_resample
import com.music.bitchord.ios.rechord.rc_samples_analyze
import com.music.bitchord.ios.rechord.rc_samples_append
import com.music.bitchord.ios.rechord.rc_samples_count
import com.music.bitchord.ios.rechord.rc_samples_free
import com.music.bitchord.ios.rechord.rc_samples_new
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import com.music.bitchord.data.concurrentMapOf
import com.music.bitchord.data.putIfAbsentAtomic
import com.music.bitchord.data.settings.TrackAnalysisState
import com.music.bitchord.playback.smart.AnalysisStore
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TrackFeatures
import com.music.bitchord.playback.smart.installIosAnalyser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

/**
 * Automix's evidence on iOS: tempo, beat grid, key, structure and where a track can be entered
 * and left, from the native analyser (native/analyzer) over the file that plays.
 *
 * Without the desktop's beat and vocal models (ONNX Runtime has no iOS build to link): the beat
 * grid is the analyser's own autocorrelation, as on the desktop when its model fails, and vocal
 * activity is only the analyser's spectral estimate.
 *
 * iOS plays from whole files, so the analysis reads the very file that plays. A copy from a
 * source (JioSaavn, an addon) is its own recording and is kept under its own [key], never mixed
 * up with YouTube's measurements of the same song.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)
object IosTrackAnalyzer {
    private const val TAG = "IosAnalysis"
    /**
     * Longer tracks (a DJ mix, an hour-long upload) are not analysed at all, as on Android: a
     * truncated analysis would put the track's end, and so the mix-out, at the cap.
     */
    private const val MAX_SECONDS = 20 * 60
    /** Analyses kept in memory; the store keeps the rest. */
    private const val KEPT = 64
    private const val MAX_TRIES = 3
    private val RETRY_AFTER = 60.seconds

    init {
        installIosAnalyser(IosAnalyserNative)
    }

    /** One analysis at a time, never on the audio thread. */
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @kotlin.concurrent.Volatile
    private var store = AnalysisStore {
        NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
    }

    private val results = LruRows<TrackAnalysis>(KEPT)
    private val running = concurrentMapOf<String, Boolean>()
    /**
     * Keys that cannot be measured, left alone for the rest of the session: too long, or
     * measured to nothing usable. The file is whole on disk, so another try would come to the same.
     */
    private val failed = concurrentMapOf<String, String>()
    /** Keys whose last try hit an error that may pass (I/O, memory): tried again after a while. */
    private val retryAfter = concurrentMapOf<String, TimeSource.Monotonic.ValueTimeMark>()
    private val tries = concurrentMapOf<String, Int>()

    /** Tests keep their analyses out of the app's own store. */
    internal fun useStoreIn(directory: String) {
        store = AnalysisStore { directory }
        results.clear()
        failed.clear()
        retryAfter.clear()
        tries.clear()
    }

    /** Why [key] was given up on, for tests and logs; null when it was not. */
    internal fun failureFor(key: String): String? = failed[key]

    /** The key an analysis of [path] is kept under: a source's copy is not YouTube's recording. */
    fun keyFor(id: String, path: String): String = if (".src." in path.substringAfterLast('/')) "$id#src" else id

    /** What is known now, never a computation: the planner asks every block. */
    fun analysisFor(key: String): TrackAnalysis =
        results[key] ?: store.load(key)?.also { results[key] = it } ?: TrackAnalysis(trackId = key)

    fun stateFor(key: String): TrackAnalysisState = when {
        key.isBlank() -> TrackAnalysisState.WAITING
        !TrackFeatures.available -> TrackAnalysisState.FAILED
        analysisFor(key).isUsable -> TrackAnalysisState.ANALYSED
        running.containsKey(key) -> TrackAnalysisState.ANALYSING
        failed.containsKey(key) -> TrackAnalysisState.FAILED
        else -> TrackAnalysisState.WAITING
    }

    /** Measures [path] under [key] unless that is known, running, or failed a moment ago. */
    fun request(key: String, path: String, title: String) {
        if (key.isBlank() || !TrackFeatures.available) return
        if (failed.containsKey(key) || analysisFor(key).isUsable) return
        retryAfter[key]?.let { if (it.hasNotPassedNow()) return }
        if (running.putIfAbsentAtomic(key, true) != null) return
        worker.launch {
            try {
                val outcome = runCatching { analyse(key, path) }
                val analysis = outcome.getOrNull()
                val error = outcome.exceptionOrNull()
                when {
                    analysis?.isUsable == true -> {
                        store.save(key, analysis)
                        results[key] = analysis
                        retryAfter.remove(key)
                        TrackLog.d(TAG, "analysed '$title': ${analysis.bpm} bpm, ${analysis.downbeats.size} downbeats, key ${analysis.key.ifBlank { "unknown" }}")
                    }
                    error is TooLong -> failed[key] = error.message.orEmpty()
                    // A file that is not audio will not be on the next try either; one that could
                    // not be read (locked, I/O) may be.
                    error is IosDecoder.DecodeError && notAudio(error) -> failed[key] = error.message ?: "not audio"
                    error == null -> failed[key] = "no usable tempo"
                    // Something that may pass (the file busy, memory short): a few more tries, spaced out.
                    (tries[key] ?: 0) + 1 >= MAX_TRIES -> failed[key] = error.message ?: "failed"
                    else -> {
                        tries[key] = (tries[key] ?: 0) + 1
                        retryAfter[key] = TimeSource.Monotonic.markNow() + RETRY_AFTER
                    }
                }
                failed[key]?.let { TrackLog.w(TAG, "'$title' not analysed: $it") }
                error?.takeIf { failed[key] == null }?.let { TrackLog.w(TAG, "analysis of '$title' failed, will retry: ${it.message}") }
            } finally {
                running.remove(key)
                IosAudioEngine.analysisChanged()
            }
        }
    }

    /**
     * The decoder's own reasons for a file it cannot play at all, or one that is not there, as
     * opposed to one it could not read just now (locked, I/O).
     */
    private fun notAudio(error: IosDecoder.DecodeError): Boolean {
        val message = error.message.orEmpty()
        return NOT_AUDIO.any { message.startsWith(it) } || "No such file" in message || message.startsWith(INVALID_DATA)
    }

    private val NOT_AUDIO = listOf(
        "no audio", "cannot read the stream", "bad codec parameters", "cannot start the decoder", "no sample rate",
    )

    /** What opening a file that is not media at all gives ("cannot open: Invalid data found…"). */
    private const val INVALID_DATA = "cannot open: Invalid data found"

    /** Nothing being analysed now; tests wait for it before counting open decoders. */
    internal val idle: Boolean get() = running.isEmpty()

    private class TooLong(seconds: Double) : Exception("${seconds.toInt()} s is over the ${MAX_SECONDS / 60} min analysis cap")

    /**
     * The file decoded to mono and brought to the analyser's rate in two-second blocks through
     * the native resampler, exactly as Android's analyser does (TrackAnalyzer's
     * StreamingBlockResampler), into a buffer the analyser reads in place: only the low-rate copy
     * is held, reserved at the cap but committed only as far as it is written.
     */
    private fun analyse(key: String, path: String): TrackAnalysis? {
        val decoder = IosDecoder.open(path, mono = true).getOrThrow()
        val json: String
        val duration: Double
        try {
            val rate = decoder.sampleRate
            if (decoder.durationSeconds > MAX_SECONDS) throw TooLong(decoder.durationSeconds)
            val target = TrackFeatures.sampleRate
            val cap = rate.toLong() * MAX_SECONDS
            val buffer = rc_samples_new((MAX_SECONDS * target).toLong() + 65_536) ?: error("no memory for the analysis buffer")
            try {
                val block = FloatArray(maxOf(rate * 2, 4_096))
                var filled = 0
                var source = 0L
                fun flush() {
                    if (filled == 0) return
                    val ok = block.usePinned { pinned ->
                        memScoped {
                            val produced = alloc<LongVar>()
                            val out = rc_resample(pinned.addressOf(0), filled.toLong(), rate.toDouble(), target, produced.ptr)
                            // Nothing back: a block too short to give any output, or a failure,
                            // which would shift every beat after it; that fails the analysis.
                            if (out == null) {
                                check(produced.value == 0L) { "resampling failed" }
                                return@memScoped 1
                            }
                            try { rc_samples_append(buffer, out, produced.value) } finally { rc_free(out) }
                        }
                    }
                    check(ok == 1) { "the analysis buffer is full" }
                    filled = 0
                }
                while (true) {
                    val n = decoder.read(block, block.size - filled, offset = filled)
                    if (n == 0) break
                    filled += n
                    source += n
                    if (source > cap) throw TooLong(source.toDouble() / rate)
                    if (filled == block.size) flush()
                }
                flush()
                if (rc_samples_count(buffer) == 0L) return null
                duration = source.toDouble() / rate
                val raw = rc_samples_analyze(buffer, target, duration) ?: return null
                json = try { raw.toKString() } finally { rc_free(raw) }
            } finally {
                rc_samples_free(buffer)
            }
        } finally {
            decoder.close()
        }
        val features = runCatching { TrackFeatures.parse(Json.parseToJsonElement(json).jsonObject) }.getOrNull() ?: return null
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = key,
            duration = duration,
            bpm = features.bpm,
            beatInterval = features.beatInterval,
            beatConfidence = features.beatConfidence,
            downbeats = features.downbeats,
            firstBeat = features.firstBeat,
            phraseBoundaries = features.phraseBoundaries,
            key = features.key,
            keyConfidence = features.keyConfidence,
            audibleStartTime = features.audibleStartTime,
            pickupTime = features.pickupTime,
            introEndTime = features.introEndTime,
            contentEndTime = features.contentEndTime,
            outroStartTime = features.outroStartTime,
            mixInTime = features.mixInTime,
            mixOutTime = features.mixOutTime,
            mixInCandidates = features.mixInCandidates,
            mixOutCandidates = features.mixOutCandidates,
            energyCurve = features.energyCurve,
            lowEnergyCurve = features.lowEnergyCurve,
            // The analyser's own spectral estimate, as the desktop passes it; no model refines it.
            vocalActivityMask = features.vocalActivityMask,
            vocalProbability = features.vocalProbability,
        )
    }
}
