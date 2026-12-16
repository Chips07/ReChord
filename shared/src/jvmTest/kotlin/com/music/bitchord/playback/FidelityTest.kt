package com.music.bitchord.playback

import kotlin.test.Test
import kotlin.test.assertEquals

class FidelityTest {
    /** The common kHz text reads as the old `"%.1f kHz".format(Locale.ROOT, …)` did. */
    @Test
    fun rateTextMatchesStringFormat() {
        for (hz in 1..400_000) {
            if (hz % 1000 == 0 || hz == 48_000) continue
            val label = Fidelity.assess(Fidelity.Inputs(sourceRateHz = hz, outputRateHz = 48_000)).deductions.single().label
            assertEquals("Resampled ${"%.1f kHz".format(java.util.Locale.ROOT, hz / 1000.0)} -> 48 kHz", label, "at $hz Hz")
        }
    }

    @Test
    fun sharedOutputNamesItsPlatform() {
        assertEquals("Original quality · Handled by iOS", Fidelity.assess(Fidelity.Inputs(platformLabel = "iOS")).detail)
    }
}
