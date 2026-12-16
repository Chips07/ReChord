package com.music.bitchord.desktop

/** Bit-perfect output on macOS: off, or how much of the device to take. */
internal enum class DesktopBitPerfectMode { OFF, SHARED, EXCLUSIVE }

/** One physical format a CoreAudio output stream offers at a given rate. */
internal data class MacPhysicalFormat(val bits: Int, val isFloat: Boolean, val channels: Int)

/** What the open CoreAudio device is actually doing, read back from it. */
internal data class MacDeviceState(
    val nominalRate: Int,
    val bits: Int,
    val isFloat: Boolean,
    val exclusive: Boolean,
    val transport: Int,
    val underruns: Int,
    val channels: Int,
) {
    val isBuiltIn: Boolean get() = transport == TRANSPORT_BUILT_IN

    /** Re-encodes the samples on the way, whatever is sent. */
    val isWireless: Boolean get() = transport in WIRELESS

    companion object {
        private fun fourCc(code: String): Int = code.fold(0) { value, char -> (value shl 8) or char.code }
        val TRANSPORT_BUILT_IN = fourCc("bltn")
        private val WIRELESS = setOf(fourCc("blue"), fourCc("blea"), fourCc("airp"))
    }
}

/**
 * macOS' CoreAudio output, for bit-perfect playback: the device at the track's own rate, the
 * physical format [chooseFormat] picked, optionally exclusive (hog mode). See `mac_audio_jni.m`.
 *
 * As on Android, the choice of format is made here, as a pure function, and the native side opens
 * exactly the one candidate it is given; the fallback ladder lives in [DesktopAudioSink.open].
 */
internal object DesktopMacAudio {

    private val available: Boolean by lazy {
        DesktopPlatform.isMac &&
            runCatching { DesktopAnalysisRuntime.loadNative(LIBRARY) }
                .onFailure { DesktopTrackLog.log("native macOS audio unavailable: ${it.message}") }
                .isSuccess
    }

    /** Silence after a format change, while an external DAC's clock settles; built-in outputs get none. */
    private const val LEAD_IN_MS = 500

    /**
     * The device format for a track: exactly [rate], at least [channels], integer depths that hold
     * [sourceBits] narrowest first (a 24-bit track tries 24, then 32), the widest integer when the
     * depth is unknown, then float. Null when the device cannot run at [rate] at all.
     */
    fun chooseFormat(offered: List<MacPhysicalFormat>, channels: Int, sourceBits: Int?): MacPhysicalFormat? {
        // The track's own channel count where the device has it; otherwise the first channels of a wider one.
        val usable = offered.filter { it.channels == channels }.ifEmpty {
            offered.filter { it.channels >= channels }.let { wider ->
                wider.filter { it.channels == wider.minOf(MacPhysicalFormat::channels) }
            }
        }
        val integers = usable.filter { !it.isFloat }
        val exact = sourceBits?.let { bits -> integers.filter { it.bits >= bits }.sortedBy { it.bits } }.orEmpty()
        return exact.firstOrNull()
            ?: integers.takeIf { sourceBits == null }?.maxByOrNull { it.bits }
            ?: usable.filter { it.isFloat }.maxByOrNull { it.bits }
            ?: integers.maxByOrNull { it.bits }
    }

    /** What the device offers at [rate]; empty when it is missing, cannot take [rate], or the library is. */
    fun formats(device: String, rate: Int): List<MacPhysicalFormat> {
        if (!available) return emptyList()
        return runCatching {
            nativeFormats(device, rate).toList().chunked(3).map { (bits, float, channels) ->
                MacPhysicalFormat(bits, float == 1, channels)
            }
        }.getOrDefault(emptyList())
    }

    /** Opens (or retunes) [device] for [format] at [rate]; the ring's size in bytes. */
    fun open(device: String, rate: Int, channels: Int, format: MacPhysicalFormat, exclusive: Boolean): Result<Int> =
        runCatching {
            check(available) { "native macOS audio is unavailable" }
            val bytes = nativeOpen(device, rate, channels, format.bits, format.isFloat, format.channels, exclusive, LEAD_IN_MS)
            check(bytes > 0) { nativeLastError().ifBlank { "CoreAudio could not open the device" } }
            bytes
        }

    /** Bytes accepted, or -1 once the device is gone and the output must be reopened. */
    fun write(samples: FloatArray, count: Int, gain: Float): Int =
        if (available) nativeWrite(samples, count, gain) else -1

    fun framesPlayed(): Long = if (available) nativeFramesPlayed() else 0L

    fun pause() {
        if (available) nativePause()
    }

    fun resume() {
        if (available) nativeResume()
    }

    fun flush() {
        if (available) nativeFlush()
    }

    fun drain() {
        if (available) nativeDrain()
    }

    /** Gives the device (and exclusive access) back after a long pause; [resume] takes it again. */
    fun release() {
        if (available) nativeRelease()
    }

    fun close() {
        if (available) nativeClose()
    }

    fun deviceName(): String? = if (available) nativeDeviceName().takeIf(String::isNotBlank) else null

    fun state(): MacDeviceState? {
        if (!available) return null
        val values = runCatching { nativeState() }.getOrNull() ?: return null
        if (values.size < 7 || values[1] <= 0) return null
        return MacDeviceState(values[0], values[1], values[2] == 1, values[3] == 1, values[4], values[5], values[6])
    }

    /** Called from the native side when a device is added or removed. */
    @JvmStatic
    fun onDevicesChanged() = DesktopAudioDevices.systemChanged()

    @JvmStatic private external fun nativeFormats(device: String, rate: Int): IntArray

    @JvmStatic private external fun nativeOpen(
        device: String,
        rate: Int,
        channels: Int,
        bits: Int,
        floating: Boolean,
        deviceChannels: Int,
        exclusive: Boolean,
        leadInMs: Int,
    ): Int

    @JvmStatic private external fun nativeWrite(samples: FloatArray, count: Int, gain: Float): Int
    @JvmStatic private external fun nativeFramesPlayed(): Long
    @JvmStatic private external fun nativePause()
    @JvmStatic private external fun nativeResume()
    @JvmStatic private external fun nativeFlush()
    @JvmStatic private external fun nativeDrain()
    @JvmStatic private external fun nativeRelease()
    @JvmStatic private external fun nativeClose()
    @JvmStatic private external fun nativeDeviceName(): String
    @JvmStatic private external fun nativeState(): IntArray
    @JvmStatic private external fun nativeLastError(): String

    private const val LIBRARY = "bitchord_macaudio"
}
