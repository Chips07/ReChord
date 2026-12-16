package com.music.bitchord.ios

import com.music.bitchord.data.settings.TrackAnalysisState
import com.music.bitchord.playback.smart.AnalysisStore
import com.music.bitchord.playback.smart.TrackFeatures
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.dataWithBytes
import platform.Foundation.writeToFile
import platform.posix.usleep

/** The native analyser through cinterop, on a file the decoder reads, as Automix uses it. */
@OptIn(ExperimentalForeignApi::class)
class IosTrackAnalyzerTest {

    @Test
    fun aClickTrackIsMeasuredAndKept() {
        val path = NSTemporaryDirectory() + "click-120.wav"
        writeWav(path, clickTrack(bpm = 120.0, seconds = 40.0, rate = 44_100.0), 44_100)
        val key = "test-click-${(0..1_000_000).random()}"

        IosTrackAnalyzer.useStoreIn(NSTemporaryDirectory() + "analysis-test")
        IosTrackAnalyzer.request(key, path, "click")
        assertEquals(11_025.0, TrackFeatures.sampleRate)
        var waited = 0
        while (IosTrackAnalyzer.stateFor(key) != TrackAnalysisState.ANALYSED && waited < 30_000) {
            usleep(50_000u)
            waited += 50
        }
        val analysis = IosTrackAnalyzer.analysisFor(key)
        assertTrue(analysis.isUsable, "state ${IosTrackAnalyzer.stateFor(key)} after $waited ms")
        // Half or double time is a fair reading of a bare click: the check is modulo octaves.
        val off = listOf(0.25, 0.5, 1.0, 2.0, 4.0).minOf { abs(analysis.bpm * it - 120.0) }
        assertTrue(off < 6.0, "read ${analysis.bpm} bpm from a 120 bpm click track")
        assertTrue(abs(analysis.duration - 40.0) < 0.1, "duration ${analysis.duration}")

        // Stored for the next launch, under its own key.
        val stored = assertNotNull(AnalysisStore { NSTemporaryDirectory() + "analysis-test" }.load(key))
        assertEquals(analysis.bpm, stored.bpm, 0.001)
        assertEquals("abc#src", IosTrackAnalyzer.keyFor("abc", "/x/abc.src.flac"))
        assertEquals("abc", IosTrackAnalyzer.keyFor("abc", "/x/abc.webm"))
    }

    @Test
    fun aFileThatDoesNotDecodeFails() {
        IosTrackAnalyzer.useStoreIn(NSTemporaryDirectory() + "analysis-test")
        val key = "test-missing-${(0..1_000_000).random()}"
        IosTrackAnalyzer.request(key, NSTemporaryDirectory() + "nothing.flac", "nothing")
        var waited = 0
        while (IosTrackAnalyzer.stateFor(key) != TrackAnalysisState.FAILED && waited < 5_000) {
            usleep(20_000u)
            waited += 20
        }
        assertEquals(TrackAnalysisState.FAILED, IosTrackAnalyzer.stateFor(key))
    }

    @Test
    fun aTrackOverTheCapIsNotAnalysed() {
        IosTrackAnalyzer.useStoreIn(NSTemporaryDirectory() + "analysis-test")
        // 21 minutes of clicks at 8 kHz: measurable all through, so only the cap can refuse it.
        val path = NSTemporaryDirectory() + "long-clicks.wav"
        writeWav(path, clickTrack(bpm = 120.0, seconds = 21 * 60.0, rate = 8_000.0), 8_000)
        val key = "test-long-${(0..1_000_000).random()}"
        IosTrackAnalyzer.request(key, path, "long")
        var waited = 0
        while (IosTrackAnalyzer.stateFor(key) != TrackAnalysisState.FAILED && waited < 60_000) {
            usleep(50_000u)
            waited += 50
        }
        assertEquals(TrackAnalysisState.FAILED, IosTrackAnalyzer.stateFor(key))
        val reason = IosTrackAnalyzer.failureFor(key).orEmpty()
        assertTrue("cap" in reason, "refused for '$reason', not the cap")
        assertTrue(AnalysisStore { NSTemporaryDirectory() + "analysis-test" }.load(key) == null, "nothing stored")
    }

    /** Short decaying tone bursts, one per beat: the desktop's analysis test signal. */
    private fun clickTrack(bpm: Double, seconds: Double, rate: Double): FloatArray {
        val total = (seconds * rate).toInt()
        val samples = FloatArray(total)
        val period = (60.0 / bpm * rate).toInt()
        var start = 0
        while (start < total) {
            val length = minOf(period / 4, total - start)
            for (index in 0 until length) {
                val decay = exp(-index / (rate * 0.02))
                samples[start + index] = (sin(2.0 * PI * 1_000.0 * index / rate) * decay).toFloat()
            }
            start += period
        }
        return samples
    }

    /** 16-bit mono PCM WAV. */
    private fun writeWav(path: String, samples: FloatArray, rate: Int) {
        val data = samples.size * 2
        val bytes = ByteArray(44 + data)
        fun put(at: Int, value: Int, size: Int) { for (i in 0 until size) bytes[at + i] = (value shr (8 * i)).toByte() }
        "RIFF".encodeToByteArray().copyInto(bytes, 0)
        put(4, 36 + data, 4)
        "WAVEfmt ".encodeToByteArray().copyInto(bytes, 8)
        put(16, 16, 4); put(20, 1, 2); put(22, 1, 2); put(24, rate, 4); put(28, rate * 2, 4); put(32, 2, 2); put(34, 16, 2)
        "data".encodeToByteArray().copyInto(bytes, 36)
        put(40, data, 4)
        samples.forEachIndexed { i, s -> put(44 + i * 2, (s.coerceIn(-1f, 1f) * 32_767).toInt(), 2) }
        val ok = bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()).writeToFile(path, atomically = true) }
        assertTrue(ok, "could not write $path")
    }
}
