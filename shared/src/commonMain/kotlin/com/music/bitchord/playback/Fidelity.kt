package com.music.bitchord.playback

/**
 * The desktop's and iOS's Fidelity Score: what is known to change the decoded PCM on its way to the device.
 *
 * The same rules, points and words as Android's `AudioFidelity` (app/.../playback/audio), which
 * cannot be shared because it is written against Android's routing types. A 100 means no known
 * alteration; "Bit-Perfect" is claimed only for an exclusive CoreAudio output with known formats
 * that hold the source and nothing in the way. A shared path is "Original Quality", never marked
 * down for what macOS might do with it, as Android does not mark down its own mixer.
 */
object Fidelity {

    data class Inputs(
        /** CoreAudio holds the device in hog mode: no other app can mix into it. */
        val exclusive: Boolean = false,
        /** The device is the Mac's own (speakers, headphone jack), which applies Apple's own processing. */
        val builtIn: Boolean = false,
        /** Bluetooth or AirPlay, which re-encode whatever they are sent. */
        val wireless: Boolean = false,
        val sourceRateHz: Int? = null,
        val outputRateHz: Int? = null,
        /** The lossless source's depth; null for lossy or unknown. */
        val sourceBits: Int? = null,
        /** The device's physical depth as read back from it; null when not on CoreAudio. */
        val outputBits: Int? = null,
        val outputIsFloat: Boolean = false,
        val sourceChannels: Int? = null,
        val outputChannels: Int? = null,
        val equalizer: Boolean = false,
        val spatial: Boolean = false,
        val blending: Boolean = false,
        val speed: Float = 1f,
        val gain: Float = 1f,
        /** Who handles a shared output, as the UNVERIFIED detail names it: "macOS", "iOS". */
        val platformLabel: String = "macOS",
    )

    data class Deduction(val label: String, val points: Int)

    enum class Verification { VERIFIED, UNVERIFIED, MODIFIED }

    data class Assessment(
        val score: Int,
        val grade: String,
        val verification: Verification,
        val detail: String,
        val deductions: List<Deduction>,
    )

    private const val WIRELESS_POINTS = 12
    private const val NARROW_POINTS = 12
    private const val RESAMPLE_POINTS = 8
    private const val EFFECT_POINTS = 8
    private const val VOLUME_POINTS = 4

    fun assess(inputs: Inputs): Assessment {
        val deductions = buildList {
            if (inputs.gain <= 0f) add(Deduction("Output muted", 100))
            if (inputs.wireless) add(Deduction("Wireless output re-encodes decoded PCM", WIRELESS_POINTS))
            val source = inputs.sourceRateHz?.takeIf { it > 0 }
            val output = inputs.outputRateHz?.takeIf { it > 0 }
            if (source != null && output != null && source != output) {
                add(Deduction("Resampled ${rateText(source)} -> ${rateText(output)}", RESAMPLE_POINTS))
            }
            val bits = inputs.sourceBits?.takeIf { it > 0 }
            val held = inputs.outputBits?.takeIf { it > 0 }
            // float32 carries up to 24 bits exactly; a wider integer source loses its low bits there.
            if (bits != null && bits > FLOAT_EXACT_BITS) {
                add(Deduction("$bits-bit source carried as 32-bit float", NARROW_POINTS))
            } else if (bits != null && held != null && !inputs.outputIsFloat && held < bits) {
                add(Deduction("DAC output precision is narrower than decoded PCM", NARROW_POINTS))
            }
            val sourceChannels = inputs.sourceChannels?.takeIf { it > 0 }
            val outputChannels = inputs.outputChannels?.takeIf { it > 0 }
            if (sourceChannels != null && outputChannels != null && sourceChannels != outputChannels) {
                add(Deduction("Channels mixed $sourceChannels -> $outputChannels", EFFECT_POINTS))
            }
            if (inputs.equalizer) add(Deduction("Equalizer", EFFECT_POINTS))
            if (inputs.spatial) add(Deduction("Spatial audio", EFFECT_POINTS))
            if (inputs.blending) add(Deduction("Crossfade", EFFECT_POINTS))
            if (inputs.speed != 1f) add(Deduction("Playback speed", EFFECT_POINTS))
            if (inputs.gain > 0f && inputs.gain < 1f) add(Deduction("App volume", VOLUME_POINTS))
        }
        val score = (100 - deductions.sumOf { it.points }).coerceIn(0, 100)
        val known = (inputs.sourceRateHz ?: 0) > 0 && (inputs.outputRateHz ?: 0) > 0 &&
            (inputs.sourceBits ?: 0) > 0 && (inputs.outputBits ?: 0) > 0
        val verified = deductions.isEmpty() && known && inputs.exclusive && !inputs.builtIn
        val verification = when {
            deductions.isNotEmpty() -> Verification.MODIFIED
            verified -> Verification.VERIFIED
            else -> Verification.UNVERIFIED
        }
        return Assessment(
            score = score,
            grade = when {
                verified -> "Bit-Perfect"
                deductions.isEmpty() -> "Original Quality"
                else -> gradeOf(score)
            },
            verification = verification,
            detail = when (verification) {
                Verification.VERIFIED -> "Exact audio sent to DAC"
                Verification.MODIFIED -> "Audio adjusted in playback path"
                Verification.UNVERIFIED -> "Original quality · Handled by ${inputs.platformLabel}"
            },
            deductions = deductions,
        )
    }

    private const val FLOAT_EXACT_BITS = 24

    private fun gradeOf(score: Int): String = when {
        score >= 90 -> "Reference"
        score >= 72 -> "High fidelity"
        score >= 55 -> "Mixed path"
        score >= 35 -> "Processed"
        else -> "Heavily processed"
    }

    /** "44.1 kHz", "48 kHz": the one rate format the readouts share. */
    fun rateText(hz: Int): String = when {
        hz % 1000 == 0 -> "${hz / 1000} kHz"
        // "%.1f kHz" in Locale.ROOT, without java.util: tenths of a kHz, rounded half up.
        else -> ((hz + 50) / 100).let { tenths -> "${tenths / 10}.${tenths % 10} kHz" }
    }
}
