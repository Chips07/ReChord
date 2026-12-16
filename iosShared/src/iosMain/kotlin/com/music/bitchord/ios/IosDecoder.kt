@file:OptIn(ExperimentalForeignApi::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package com.music.bitchord.ios

import cnames.structs.rc_decoder
import com.music.bitchord.ios.rechord.rc_decoder_artwork
import com.music.bitchord.ios.rechord.rc_decoder_close
import com.music.bitchord.ios.rechord.rc_decoder_info
import com.music.bitchord.ios.rechord.rc_decoder_open
import com.music.bitchord.ios.rechord.rc_decoder_read
import com.music.bitchord.ios.rechord.rc_decoder_seek
import com.music.bitchord.ios.rechord.rc_decoder_tag
import com.music.bitchord.ios.rechord.rc_decoder_reseeks
import com.music.bitchord.ios.rechord.rc_decoder_linear
import com.music.bitchord.ios.rechord.RC_PENDING
import com.music.bitchord.ios.rechord.rc_decoder_prepare
import com.music.bitchord.ios.rechord.rc_info
import com.music.bitchord.ios.rechord.rc_analysis_rate
import com.music.bitchord.ios.rechord.rc_analyze
import com.music.bitchord.ios.rechord.rc_free
import com.music.bitchord.ios.rechord.rc_resample
import com.music.bitchord.playback.smart.IosAnalyser
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.get
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value

/**
 * One audio file opened for decoding through librempeg (native/ios/rechord_decoder.c):
 * interleaved float at the file's own rate, stereo (or [mono] for the analyser).
 * One thread at a time; [close] once done.
 */
class IosDecoder private constructor(private var handle: CPointer<rc_decoder>?) {
    val sampleRate: Int
    val channels: Int
    val sourceChannels: Int
    /** The source's sample depth for lossless formats, 0 for lossy ones. */
    val bits: Int
    /** Frames at [sampleRate]; 0 when the file does not say. */
    val frames: Long
    val bitRate: Long
    /** librempeg's codec name: "opus", "flac", "aac"… */
    val codec: String

    init {
        memScoped {
            val info = alloc<rc_info>()
            rc_decoder_info(handle, info.ptr)
            sampleRate = info.sample_rate
            channels = info.channels
            sourceChannels = info.source_channels
            bits = info.bits
            frames = info.frames
            bitRate = info.bit_rate
            codec = info.codec.toKString()
        }
    }

    val durationSeconds: Double get() = if (sampleRate > 0) frames.toDouble() / sampleRate else 0.0

    /** Up to [maxFrames] frames into [into] from [offset] (in samples): the frames read, 0 at the end. */
    fun read(into: FloatArray, maxFrames: Int, offset: Int = 0): Int {
        while (true) {
            val n = readSome(into, maxFrames, offset)
            if (n != PENDING) return n
        }
    }

    /**
     * As [read], but [PENDING] while a seek is still being worked toward: each call's work is
     * bounded, so a thread that has other things to do (the audio thread's commands) gets back to
     * them between calls.
     */
    fun readSome(into: FloatArray, maxFrames: Int, offset: Int = 0): Int {
        val h = handle ?: return 0
        val room = minOf(maxFrames, (into.size - offset) / channels)
        if (room <= 0) return 0
        val n = into.usePinned { rc_decoder_read(h, it.addressOf(offset), room) }
        if (n == RC_PENDING) return PENDING
        if (n < 0) throw DecodeError("decoding stopped ($n)")
        return n
    }

    /**
     * One bounded share of a seek's work, keeping what it decodes for the next read: true once
     * the first frames are waiting (or the file ended, or failed: the read says which).
     */
    fun prepare(): Boolean = handle?.let { rc_decoder_prepare(it) != RC_PENDING } ?: true

    /** Seeks count forward from known points (a variable-bitrate MP3 with no index). */
    internal val linear: Boolean get() = handle?.let { rc_decoder_linear(it) != 0 } ?: false

    /** False when the file cannot seek there. */
    fun seek(frame: Long): Boolean {
        if (refuseSeeksForTests) return false
        return handle?.let { rc_decoder_seek(it, frame) == 0 } ?: false
    }

    fun tag(key: String): String? = handle?.let { rc_decoder_tag(it, key)?.toKString() }

    fun artwork(): ByteArray? = memScoped {
        val h = handle ?: return null
        val data = alloc<CPointerVar<UByteVar>>()
        val size = rc_decoder_artwork(h, data.ptr)
        data.value?.takeIf { size > 0 }?.readBytes(size)
    }

    fun close() {
        handle?.let {
            rc_decoder_close(it)
            live.addAndFetch(-1)
        }
        handle = null
    }

    /** The native handle, for tests reaching the test-only entry points. */
    internal val handleForTests: CPointer<rc_decoder>? get() = handle

    /** How often the last seeks had to go back further because the file landed after the target. */
    internal val reseeks: Int get() = handle?.let(::rc_decoder_reseeks) ?: 0

    class DecodeError(message: String) : Exception(message)

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    companion object {
        private val live = kotlin.concurrent.atomics.AtomicInt(0)

        /** [readSome]: a seek is still being worked toward; ask again. */
        const val PENDING = -1

        /** Tests make every seek fail, to see what a file that will not seek does to playback. */
        @kotlin.concurrent.Volatile internal var refuseSeeksForTests = false

        /** Decoders open and not yet closed, across the app: what a leak shows up in. */
        internal val open: Int get() = live.load()

        /** Opens [path]; the failure says why (no audio, a codec this build lacks, a broken file). */
        fun open(path: String, mono: Boolean = false): Result<IosDecoder> = memScoped {
            val error = allocArray<ByteVar>(256)
            val h = rc_decoder_open(path, if (mono) 1 else 0, error, 256)
            if (h == null) {
                Result.failure(DecodeError(error.toKString().ifEmpty { "cannot open" }))
            } else {
                live.addAndFetch(1)
                Result.success(IosDecoder(h))
            }
        }
    }
}

/** The Automix analyser's C entry points (native/ios/rechord_analysis.cpp), for shared code. */
object IosAnalyserNative : IosAnalyser {
    override fun analyze(samples: FloatArray, count: Int, sampleRate: Double, duration: Double): String? {
        if (count <= 0 || count > samples.size) return null
        val json = samples.usePinned { rc_analyze(it.addressOf(0), count.toLong(), sampleRate, duration) } ?: return null
        return try { json.toKString() } finally { rc_free(json) }
    }

    override fun sampleRate(): Double = rc_analysis_rate()

    override fun resample(samples: FloatArray, inputRate: Double, outputRate: Double): FloatArray? = memScoped {
        if (samples.isEmpty()) return null
        val produced = alloc<LongVar>()
        val out = samples.usePinned { rc_resample(it.addressOf(0), samples.size.toLong(), inputRate, outputRate, produced.ptr) }
            ?: return null
        try {
            FloatArray(produced.value.toInt()) { out[it] }
        } finally {
            rc_free(out)
        }
    }
}
