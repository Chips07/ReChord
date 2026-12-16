package com.music.bitchord.desktop

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.music.bitchord.playback.Fidelity

/** The pieces of bit-perfect macOS output that can be checked without a device. */
class DesktopBitPerfectTest {

    private val scratch = mutableListOf<File>()

    @AfterTest
    fun cleanUp() = scratch.forEach { it.delete() }

    // ---- the device format planner ----------------------------------------

    private val int16 = MacPhysicalFormat(16, isFloat = false, channels = 2)
    private val int24 = MacPhysicalFormat(24, isFloat = false, channels = 2)
    private val int32 = MacPhysicalFormat(32, isFloat = false, channels = 2)
    private val float32 = MacPhysicalFormat(32, isFloat = true, channels = 2)

    @Test
    fun `the narrowest integer depth that holds the source is chosen`() {
        val all = listOf(float32, int32, int24, int16)
        assertEquals(int16, DesktopMacAudio.chooseFormat(all, 2, sourceBits = 16))
        assertEquals(int24, DesktopMacAudio.chooseFormat(all, 2, sourceBits = 24))
        assertEquals(int32, DesktopMacAudio.chooseFormat(listOf(float32, int32, int16), 2, sourceBits = 24))
    }

    @Test
    fun `an unknown depth gets the widest integer, and float when no integer holds the source`() {
        assertEquals(int32, DesktopMacAudio.chooseFormat(listOf(int16, int32, float32), 2, sourceBits = null))
        assertEquals(float32, DesktopMacAudio.chooseFormat(listOf(int16, float32), 2, sourceBits = 24))
        assertEquals(float32, DesktopMacAudio.chooseFormat(listOf(float32), 2, sourceBits = 16))
    }

    @Test
    fun `no format at the rate, or too few channels, is no candidate`() {
        assertNull(DesktopMacAudio.chooseFormat(emptyList(), 2, sourceBits = 16))
        assertNull(DesktopMacAudio.chooseFormat(listOf(MacPhysicalFormat(24, false, 1)), 2, sourceBits = 16))
        assertEquals(
            MacPhysicalFormat(24, false, 4),
            DesktopMacAudio.chooseFormat(listOf(MacPhysicalFormat(24, false, 4)), 2, sourceBits = 16),
        )
    }

    @Test
    fun `the track's own channel count is preferred over a wider device format`() {
        val eight24 = MacPhysicalFormat(24, false, 8)
        assertEquals(int24, DesktopMacAudio.chooseFormat(listOf(eight24, int24), 2, sourceBits = 24))
        // Mono on a stereo-only device: the pair, which the native side fills with the same samples.
        assertEquals(int16, DesktopMacAudio.chooseFormat(listOf(int16), 1, sourceBits = 16))
    }

    // ---- the Fidelity Score -----------------------------------------------------

    private val exact = Fidelity.Inputs(
        exclusive = true,
        sourceRateHz = 96_000,
        outputRateHz = 96_000,
        sourceBits = 24,
        outputBits = 24,
        sourceChannels = 2,
        outputChannels = 2,
    )

    @Test
    fun `only an exclusive external device with exact formats is Bit-Perfect`() {
        val verified = Fidelity.assess(exact)
        assertEquals("Bit-Perfect", verified.grade)
        assertEquals(100, verified.score)
        assertEquals(Fidelity.Verification.VERIFIED, verified.verification)

        val shared = Fidelity.assess(exact.copy(exclusive = false))
        assertEquals("Original Quality", shared.grade)
        assertEquals(100, shared.score)
        assertEquals(Fidelity.Verification.UNVERIFIED, shared.verification)

        // Apple's speaker processing sits after the device, whatever is sent to it.
        assertEquals("Original Quality", Fidelity.assess(exact.copy(builtIn = true)).grade)
        // Lossy: no source depth, so nothing to verify against.
        assertEquals("Original Quality", Fidelity.assess(exact.copy(sourceBits = null)).grade)
    }

    @Test
    fun `every known change is named and scored as on Android`() {
        val resampled = Fidelity.assess(exact.copy(outputRateHz = 48_000, sourceRateHz = 44_100))
        assertEquals(92, resampled.score)
        assertEquals("Resampled 44.1 kHz -> 48 kHz", resampled.deductions.single().label)
        assertEquals(Fidelity.Verification.MODIFIED, resampled.verification)

        assertEquals(92, Fidelity.assess(exact.copy(equalizer = true)).score)
        assertEquals(96, Fidelity.assess(exact.copy(gain = 0.5f)).score)
        assertEquals("App volume", Fidelity.assess(exact.copy(gain = 0.5f)).deductions.single().label)
        assertEquals(88, Fidelity.assess(exact.copy(outputBits = 16)).score)
        assertEquals(88, Fidelity.assess(exact.copy(sourceBits = 32, outputBits = 32)).score)
        assertEquals(92, Fidelity.assess(exact.copy(sourceChannels = 1)).score)
        // A float device holds a 24-bit source exactly.
        assertEquals(100, Fidelity.assess(exact.copy(outputBits = 32, outputIsFloat = true)).score)
    }

    // ---- the decoder's float samples carry the source's integers -----------

    @Test
    fun `16-bit PCM decodes to floats that are exactly its integers`() = assertExact(bits = 16)

    @Test
    fun `24-bit PCM decodes to floats that are exactly its integers`() = assertExact(bits = 24)

    /** Decodes a WAV of random full-range integers as the engine does and checks every sample. */
    private fun assertExact(bits: Int) {
        val max = (1 shl (bits - 1)) - 1
        val min = -(1 shl (bits - 1))
        val random = Random(bits)
        val written = IntArray(2 * 4_096) { index ->
            when (index) {
                0 -> min
                1 -> max
                else -> random.nextInt(min, max + 1)
            }
        }
        val file = wav(written, bits, rate = 96_000)
        val decoder = DesktopAudioDecoder()
        decoder.open(file.absolutePath, requested = DesktopPcmFormat(44_100, 2, bytesPerSample = 4, isFloat = true))
            .getOrThrow()
        try {
            assertEquals(96_000, decoder.outputFormat.sampleRate)
            val scale = (1 shl (bits - 1)).toFloat()
            var at = 0
            while (true) {
                val block = decoder.readSamples() ?: break
                for (index in 0 until decoder.sampleCount) {
                    val back = block[index] * scale
                    assertEquals(written[at].toFloat(), back, "sample $at")
                    at++
                }
            }
            assertEquals(written.size, at, "every sample decoded")
        } finally {
            decoder.close()
        }
        assertTrue(written.contains(min) && written.contains(max))
    }

    private fun wav(samples: IntArray, bits: Int, rate: Int): File {
        val bytesPerSample = bits / 8
        val data = ByteBuffer.allocate(samples.size * bytesPerSample).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { value -> repeat(bytesPerSample) { data.put((value shr (8 * it)).toByte()) } }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.capacity()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(2); putInt(rate)
            putInt(rate * 2 * bytesPerSample); putShort((2 * bytesPerSample).toShort()); putShort(bits.toShort())
            put("data".toByteArray()); putInt(data.capacity())
        }
        return File.createTempFile("bitperfect-$bits", ".wav").also {
            scratch += it
            it.writeBytes(header.array() + data.array())
        }
    }
}
