package com.music.bitchord.playback.smart

/**
 * The analyser's C entry points (native/ios/rechord_analysis.cpp), which the iOS app links and
 * reaches through its own cinterop: it hands them over at launch.
 */
interface IosAnalyser {
    /** The first [count] of [samples]. */
    fun analyze(samples: FloatArray, count: Int, sampleRate: Double, duration: Double): String?
    fun sampleRate(): Double
    fun resample(samples: FloatArray, inputRate: Double, outputRate: Double): FloatArray?
}

/** The iOS app installs the analyser once at launch; without it, nothing is measured. */
fun installIosAnalyser(analyser: IosAnalyser) {
    TrackFeaturesNative.analyser = analyser
}

internal actual object TrackFeaturesNative {
    @kotlin.concurrent.Volatile
    internal var analyser: IosAnalyser? = null

    actual val available: Boolean get() = analyser != null

    actual fun analyze(samples: FloatArray, count: Int, sampleRate: Double, duration: Double): String? =
        analyser?.analyze(samples, count, sampleRate, duration)

    actual fun sampleRate(): Double = analyser?.sampleRate() ?: 11_025.0

    actual fun resample(samples: FloatArray, inputRate: Double, outputRate: Double): FloatArray? =
        analyser?.resample(samples, inputRate, outputRate)
}
