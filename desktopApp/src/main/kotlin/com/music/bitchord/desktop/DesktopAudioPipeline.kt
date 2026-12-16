package com.music.bitchord.desktop

import com.music.bitchord.playback.Fidelity

/**
 * The playback signal chain as it stands right now — what the engine can say about each stage
 * between the stream arriving and the samples reaching the device.
 *
 * Every field is nullable because the chain is only partly built until something is playing.
 */
internal data class DesktopAudioPipeline(
    /** What the engine is actually playing, which the screen's own copy can lag behind. */
    val sourceFormat: DesktopStreamFormat? = null,
    val decoderName: String? = null,
    val decodedSampleRateHz: Int? = null,
    val decodedChannels: Int? = null,
    val outputSampleRateHz: Int? = null,
    val outputChannels: Int? = null,
    val outputIsFloat: Boolean? = null,
    val outputBytesPerSample: Int? = null,
    val deviceName: String? = null,
    val bufferBytes: Int = 0,
    val equalizerEnabled: Boolean = false,
    val skipSilence: Boolean = false,
    /** The output path: "CoreAudio · exclusive", "CoreAudio · shared", "javax.sound" or "WASAPI shared". */
    val transport: String? = null,
    /** What the CoreAudio device is running at, read back from it; null on any other output. */
    val device: MacDeviceState? = null,
    val spatialEnabled: Boolean = false,
    val blending: Boolean = false,
    val speed: Float = 1f,
    val gain: Float = 1f,
) {
    /** The score and its reasons, on the same rules as Android's. */
    val fidelity: Fidelity.Assessment
        get() = Fidelity.assess(
            Fidelity.Inputs(
                exclusive = device?.exclusive == true,
                builtIn = device?.isBuiltIn == true,
                wireless = device?.isWireless == true,
                sourceRateHz = decodedSampleRateHz,
                outputRateHz = device?.nominalRate ?: outputSampleRateHz,
                sourceBits = sourceFormat?.bitDepth,
                outputBits = device?.bits ?: outputBytesPerSample?.times(8),
                outputIsFloat = device?.isFloat ?: (outputIsFloat == true),
                sourceChannels = sourceFormat?.channels,
                outputChannels = outputChannels,
                equalizer = equalizerEnabled,
                spatial = spatialEnabled,
                blending = blending,
                speed = speed,
                gain = gain,
                platformLabel = OS_LABEL,
            ),
        )

    /** The decoder under its usual name, the same one the quality badge shows. */
    val decoderLabel: String?
        get() = decoderName?.let { DesktopStreamFormat(codec = it).codecLabel }

    /** Whether the decoder's rate had to be converted to reach the device. */
    val resampling: Boolean
        get() {
            val output = device?.nominalRate ?: outputSampleRateHz
            return decodedSampleRateHz != null && output != null && decodedSampleRateHz != output
        }
}

/** Who handles a shared output on this machine, as the Fidelity detail names it. */
private val OS_LABEL: String = System.getProperty("os.name").orEmpty().let { name ->
    when {
        name.startsWith("Mac", ignoreCase = true) -> "macOS"
        name.startsWith("Windows", ignoreCase = true) -> "Windows"
        else -> "Linux"
    }
}
