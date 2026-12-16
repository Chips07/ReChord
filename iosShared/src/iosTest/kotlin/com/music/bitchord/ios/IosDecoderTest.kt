package com.music.bitchord.ios

import com.music.bitchord.ios.rechordtests.rc_decoder_test_decoded
import com.music.bitchord.ios.rechordtests.rc_decoder_test_clean_from
import com.music.bitchord.ios.rechordtests.rc_decoder_test_packets
import com.music.bitchord.ios.rechordtests.rc_decoder_test_land_late
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

/** librempeg through native/ios/rechord_decoder.c, on 440 Hz sines made with the ffmpeg CLI. */
@OptIn(ExperimentalForeignApi::class)
class IosDecoderTest {
    private val dir = getenv("RECHORD_FIXTURES")?.toKString() ?: error("RECHORD_FIXTURES is not set")

    private fun decodeAll(name: String, mono: Boolean = false): Pair<IosDecoder, FloatArray> {
        val d = IosDecoder.open("$dir/$name", mono).getOrThrow()
        val out = ArrayList<Float>()
        val block = FloatArray(1024 * d.channels)
        while (true) {
            val n = d.read(block, 1024)
            if (n == 0) break
            for (i in 0 until n * d.channels) out += block[i]
        }
        return d to out.toFloatArray()
    }

    /** Rising zero crossings of channel 0 per second: the tone's frequency. */
    private fun pitch(samples: FloatArray, channels: Int, rate: Int): Double {
        var crossings = 0
        var first = -1
        var last = -1
        val frames = samples.size / channels
        for (i in 1 until frames) {
            if (samples[(i - 1) * channels] < 0 && samples[i * channels] >= 0) {
                if (first < 0) first = i
                last = i
                crossings++
            }
        }
        return (crossings - 1) * rate.toDouble() / (last - first)
    }

    @Test
    fun opusInWebm() {
        val (d, pcm) = decodeAll("sine.webm")
        assertEquals("opus", d.codec)
        assertEquals(48_000, d.sampleRate)
        assertEquals(2, d.channels)
        assertEquals(0, d.bits)
        // Exactly the second encoded: the 312-sample pre-skip trimmed, nothing else.
        assertEquals(48_000, pcm.size / 2, "frames")
        val hz = pitch(pcm, 2, 48_000)
        assertTrue(abs(hz - 440) < 2, "pitch $hz")
        d.close()
    }

    @Test
    fun vorbisInOgg() {
        val (d, pcm) = decodeAll("sine.ogg")
        assertEquals("vorbis", d.codec)
        assertEquals(44_100, d.sampleRate)
        assertTrue(abs(pcm.size / 2 - 44_100) < 1_024, "frames ${pcm.size / 2}")
        val hz = pitch(pcm, 2, 44_100)
        assertTrue(abs(hz - 440) < 2, "pitch $hz")
        d.close()
    }

    @Test
    fun flacKeepsItsDepthAndRate() {
        val (d, pcm) = decodeAll("sine-96k-24.flac")
        assertEquals("flac", d.codec)
        assertEquals(96_000, d.sampleRate)
        assertEquals(24, d.bits)
        assertEquals(9_600L, d.frames)
        assertEquals(9_600, pcm.size / 2)
        val peak = pcm.maxOf { abs(it) }
        // The ffmpeg sine's 1/8 amplitude, upmixed to stereo at -3 dB.
        assertTrue(abs(peak - 0.0884f) < 0.002f, "peak $peak")
        d.close()
    }

    @Test
    fun seekIsSampleExact() {
        val (whole, pcm) = decodeAll("sine-96k-24.flac")
        whole.close()
        val d = IosDecoder.open("$dir/sine-96k-24.flac").getOrThrow()
        assertTrue(d.seek(5_003))
        val block = FloatArray(200)
        assertEquals(100, d.read(block, 100))
        for (i in 0 until 200) assertEquals(pcm[5_003 * 2 + i], block[i], "sample $i")
        d.close()
    }

    @Test
    fun surroundMixesToStereoAndMono() {
        val (d, pcm) = decodeAll("sine-5.1.flac")
        assertEquals(6, d.sourceChannels)
        assertEquals(2, d.channels)
        val peak = pcm.maxOf { abs(it) }
        // Every channel carries the same tone: each side sums to the tone, never past it.
        assertTrue(peak <= 0.126f && peak > 0.1f, "peak $peak")
        d.close()
        val (m, mono) = decodeAll("sine-5.1.flac", mono = true)
        assertEquals(1, m.channels)
        assertEquals(mono.size, pcm.size / 2)
        assertTrue(abs(mono.maxOf { abs(it) } - 0.125f) < 0.01f)
        m.close()
    }

    @Test
    fun aMissingFileSaysSo() {
        val r = IosDecoder.open("$dir/nothing-here.opus")
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.startsWith("cannot open"))
    }

    /** A 2 s chirp at 44.1 kHz (AAC, MP3) or 48 kHz (Opus): the ffmpeg CLI decodes each to exactly 2 s. */
    @Test
    fun lossyFilesDecodeToTheirExactLength() {
        for ((name, frames) in listOf("chirp.m4a" to 88_200, "chirp.mp3" to 88_200, "chirp.webm" to 96_000)) {
            val (d, pcm) = decodeAll(name)
            assertEquals(frames, pcm.size / 2, "$name frames (codec ${d.codec})")
            d.close()
        }
    }

    /** A seek lands on its sample in lossy files too: what follows matches a decode from the start. */
    @Test
    fun lossySeeksAreSampleExact() {
        for (name in listOf("chirp.m4a", "chirp.mp3", "chirp.webm")) {
            val (whole, pcm) = decodeAll(name)
            whole.close()
            for (target in listOf(0L, 1_000L, 30_007L, 61_111L)) {
                val d = IosDecoder.open("$dir/$name").getOrThrow()
                assertTrue(d.seek(target), "$name seek $target")
                val block = FloatArray(4_096)
                assertEquals(2_048, d.read(block, 2_048), "$name read after $target")
                var worst = 0f
                for (i in 0 until 4_096) worst = maxOf(worst, abs(pcm[(target * 2 + i).toInt()] - block[i]))
                // A one-sample slip on this chirp is ~0.05; settled decoding differs by far less.
                assertTrue(worst < 1e-3f, "$name at $target differs by $worst")
                d.close()
            }
        }
    }

    /** 1.5 KB of noise in the middle of an Opus/WebM file: what follows is still played. */
    @Test
    fun aDamagedStretchIsReadPast() {
        val (d, pcm) = decodeAll("chirp-damaged.webm")
        d.close()
        val frames = pcm.size / 2
        assertTrue(frames > 96_000 * 9 / 10, "only $frames of 96000 frames decoded")
    }

    /**
     * A VBR MP3 without a Xing index has only guessed timestamps after a jump (the ffmpeg CLI
     * lands far off on it too): seeks decode forward instead, back and forth, and are exact.
     */
    @Test
    fun anUnindexedVbrMp3SeeksExactly() {
        val (whole, pcm) = decodeAll("vbr-noxing.mp3")
        whole.close()
        val d = IosDecoder.open("$dir/vbr-noxing.mp3").getOrThrow()
        assertTrue(d.linear, "a VBR MP3 with no index counts its seeks")
        for (target in listOf(123_457L, 300_000L, 5_000L, 200_000L, 60_000L)) {
            assertTrue(d.seek(target), "seek $target")
            val block = FloatArray(4_096)
            assertEquals(2_048, d.read(block, 2_048), "read after $target")
            var worst = 0f
            for (i in 0 until 4_096) worst = maxOf(worst, abs(pcm[(target * 2 + i).toInt()] - block[i]))
            assertTrue(worst < 1e-3f, "at $target differs by $worst")
        }
        d.close()
    }

    /** A landing after the target is sought again further back, and still ends on the sample. */
    @Test
    fun aLateLandingIsSoughtAgainEarlier() {
        for (name in listOf("chirp.webm", "chirp.m4a")) {
            val (whole, pcm) = decodeAll(name)
            whole.close()
            val d = IosDecoder.open("$dir/$name").getOrThrow()
            rc_decoder_test_land_late(d.handleForTests, 1)
            val target = 40_000L
            assertTrue(d.seek(target), "$name seek")
            val block = FloatArray(4_096)
            assertEquals(2_048, d.read(block, 2_048))
            assertTrue(d.reseeks >= 1, "$name did not seek again (${d.reseeks})")
            var worst = 0f
            for (i in 0 until 4_096) worst = maxOf(worst, abs(pcm[(target * 2 + i).toInt()] - block[i]))
            assertTrue(worst < 1e-3f, "$name after a re-seek differs by $worst")
            d.close()
        }
    }

    /** A constant-bitrate MP3 without a Xing header seeks by its timestamps, exactly, as before. */
    @Test
    fun aCbrMp3WithoutAHeaderSeeksByTimestamp() {
        val (whole, pcm) = decodeAll("cbr-noxing.mp3")
        whole.close()
        val d = IosDecoder.open("$dir/cbr-noxing.mp3").getOrThrow()
        assertTrue(!d.linear, "a CBR MP3 is not counted")
        for (target in listOf(200_000L, 5_000L, 123_457L)) {
            assertTrue(d.seek(target), "seek $target")
            val block = FloatArray(4_096)
            assertEquals(2_048, d.read(block, 2_048))
            var worst = 0f
            for (i in 0 until 4_096) worst = maxOf(worst, abs(pcm[(target * 2 + i).toInt()] - block[i]))
            assertTrue(worst < 1e-3f, "at $target differs by $worst")
        }
        d.close()
    }

    /**
     * In a long header-less VBR MP3 a seek costs about a second of decoding, not the file up to
     * it: back from the end goes from the index the decode built, forward is counted past.
     */
    @Test
    fun countedSeeksInALongMp3StayCheap() {
        val (whole, pcm) = decodeAll("long-vbr-noxing.mp3")
        whole.close()
        val rate = 22_050L
        val total = pcm.size / 2L
        val d = IosDecoder.open("$dir/long-vbr-noxing.mp3").getOrThrow()
        assertTrue(d.linear)
        val block = FloatArray(4_096)
        // Forward from the start to near the end: counted past, not decoded.
        var before = rc_decoder_test_decoded(d.handleForTests)
        val far = total - 10 * rate
        assertTrue(d.seek(far))
        assertEquals(2_048, d.read(block, 2_048))
        var cost = rc_decoder_test_decoded(d.handleForTests) - before
        assertTrue(cost < 2 * rate, "a forward seek over ${far / rate} s decoded $cost samples")
        for (i in 0 until 4_096) assertTrue(abs(pcm[(far * 2 + i).toInt()] - block[i]) < 1e-3f, "forward seek, sample $i")
        // Play on to the end (the index grows), then back five seconds from it: as a reset after
        // the write-ahead does, only further.
        while (d.read(block, 2_048) > 0) Unit
        val back = total - 5 * rate
        before = rc_decoder_test_decoded(d.handleForTests)
        assertTrue(d.seek(back))
        assertEquals(2_048, d.read(block, 2_048))
        cost = rc_decoder_test_decoded(d.handleForTests) - before
        assertTrue(cost < 3 * rate, "a seek back near the end decoded $cost samples")
        for (i in 0 until 4_096) assertTrue(abs(pcm[(back * 2 + i).toInt()] - block[i]) < 1e-3f, "backward seek, sample $i")
        d.close()
    }

    /**
     * A second seek while the first is still counting forward (RC_PENDING): behind where the
     * skip has got, it goes from the index; ahead of it, the skip carries on. Both land exactly.
     */
    @Test
    fun aSeekDuringAPendingSkipLandsExactly() {
        val (whole, pcm) = decodeAll("long-vbr-noxing.mp3")
        whole.close()
        val rate = 22_050L
        val block = FloatArray(4_096)
        for (second in listOf(60 * rate, 150 * rate)) {
            val d = IosDecoder.open("$dir/long-vbr-noxing.mp3").getOrThrow()
            assertTrue(d.linear)
            assertTrue(d.seek(170 * rate))
            assertEquals(IosDecoder.PENDING, d.readSome(block, 2_048), "the far seek is still under way")
            assertTrue(d.seek(second), "second seek to ${second / rate} s")
            assertEquals(2_048, d.read(block, 2_048))
            for (i in 0 until 4_096) {
                assertTrue(abs(pcm[(second * 2 + i).toInt()] - block[i]) < 1e-3f, "to ${second / rate} s mid-skip, sample $i")
            }
            // And the count stays right: a backward seek after it from the index it built.
            assertTrue(d.seek(30 * rate))
            assertEquals(2_048, d.read(block, 2_048))
            for (i in 0 until 4_096) {
                assertTrue(abs(pcm[(30 * rate * 2 + i).toInt()] - block[i]) < 1e-3f, "back to 30 s after it, sample $i")
            }
            d.close()
        }
    }

    /** A VBR MP3 whose first frames are all one size (a silent intro) is still counted. */
    @Test
    fun aVbrMp3WithAConstantIntroIsCounted() {
        val (whole, pcm) = decodeAll("silent-intro-vbr-noxing.mp3")
        whole.close()
        val d = IosDecoder.open("$dir/silent-intro-vbr-noxing.mp3").getOrThrow()
        assertTrue(d.linear, "taken for constant bitrate by its intro")
        val block = FloatArray(4_096)
        for (target in listOf(300_000L, 150_000L, 400_000L)) {
            assertTrue(d.seek(target))
            assertEquals(2_048, d.read(block, 2_048))
            for (i in 0 until 4_096) assertTrue(abs(pcm[(target * 2 + i).toInt()] - block[i]) < 1e-3f, "at $target, sample $i")
        }
        d.close()
    }

    /**
     * After the probe at open, a header-less CBR MP3 seeks back by FFmpeg's own index, which grew
     * as it played: a few packets read, not the file from the start.
     */
    @Test
    fun aCbrMp3SeeksBackWithoutReadingFromTheStart() {
        val (whole, pcm) = decodeAll("cbr-noxing.mp3")
        whole.close()
        val d = IosDecoder.open("$dir/cbr-noxing.mp3").getOrThrow()
        assertTrue(!d.linear)
        val block = FloatArray(4_096)
        var read = 0L
        while (read < 6 * 44_100L) read += d.read(block, 2_048)
        val before = rc_decoder_test_packets(d.handleForTests)
        val target = 5 * 44_100L
        assertTrue(d.seek(target))
        assertEquals(2_048, d.read(block, 2_048))
        val packets = rc_decoder_test_packets(d.handleForTests) - before
        // From the start it would be about 190 packets; from the index, the pre-roll's few dozen.
        assertTrue(packets < 80, "a seek back read $packets packets")
        for (i in 0 until 4_096) assertTrue(abs(pcm[(target * 2 + i).toInt()] - block[i]) < 1e-3f, "sample $i")
        d.close()
    }

    /**
     * A seek just after a clean start from the index (before anything was read) is too close for
     * the decoder to have settled: it goes back through the index, with its pre-roll.
     */
    @Test
    fun aSeekJustAfterAnIndexRestartPreRolls() {
        val (whole, pcm) = decodeAll("long-vbr-noxing.mp3")
        whole.close()
        val rate = 22_050L
        val preroll = 32 * 1_152L
        val d = IosDecoder.open("$dir/long-vbr-noxing.mp3").getOrThrow()
        assertTrue(d.linear)
        val block = FloatArray(4_096)
        var read = 0L
        while (read < 70 * rate) read += d.read(block, 2_048)
        // Back to 60 s: a clean start at an index point a second or so before 60 s less pre-roll.
        val first = 60 * rate
        assertTrue(d.seek(first))
        val clean = rc_decoder_test_clean_from(d.handleForTests)
        assertTrue(clean in (first - preroll - 3 * rate)..(first - preroll), "restarted at $clean")
        // Then, before any read, a target three MP3 frames past that clean start: decoded from
        // there, the bit reservoir would not have settled.
        val second = clean + 3 * 576
        assertTrue(d.seek(second))
        assertEquals(2_048, d.read(block, 2_048))
        for (i in 0 until 4_096) {
            assertTrue(abs(pcm[(second * 2 + i).toInt()] - block[i]) < 1e-3f, "sample $i")
        }
        d.close()
    }

    /** A seek during a pending skip to before where decoding had got (position > 0) lands exactly. */
    @Test
    fun aSeekBackDuringAPendingSkipLandsExactly() {
        val (whole, pcm) = decodeAll("long-vbr-noxing.mp3")
        whole.close()
        val rate = 22_050L
        val d = IosDecoder.open("$dir/long-vbr-noxing.mp3").getOrThrow()
        val block = FloatArray(4_096)
        var read = 0L
        while (read < 20 * rate) read += d.read(block, 2_048)
        assertTrue(d.seek(170 * rate))
        assertEquals(IosDecoder.PENDING, d.readSome(block, 2_048), "the far seek is still under way")
        val back = 10 * rate
        assertTrue(d.seek(back))
        assertEquals(2_048, d.read(block, 2_048))
        for (i in 0 until 4_096) assertTrue(abs(pcm[(back * 2 + i).toInt()] - block[i]) < 1e-3f, "sample $i")
        d.close()
    }
}
