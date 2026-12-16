package com.music.bitchord.playback.smart

/** The analyser through JNI (app/src/main/cpp/jni/analysis_jni.cpp), loaded by [NativeAnalysisLibrary]. */
internal actual object TrackFeaturesNative {
    actual val available: Boolean get() = NativeAnalysisLibrary.available

    actual fun analyze(samples: FloatArray, count: Int, sampleRate: Double, duration: Double): String? =
        nativeAnalyze(if (count == samples.size) samples else samples.copyOf(count), sampleRate, duration)

    actual fun sampleRate(): Double = nativeSampleRate()

    actual fun resample(samples: FloatArray, inputRate: Double, outputRate: Double): FloatArray? =
        nativeResample(samples, inputRate, outputRate)

    @JvmStatic private external fun nativeAnalyze(
        samples: FloatArray,
        sampleRate: Double,
        duration: Double,
    ): String?

    @JvmStatic private external fun nativeSampleRate(): Double

    @JvmStatic private external fun nativeResample(
        samples: FloatArray,
        inputRate: Double,
        outputRate: Double,
    ): FloatArray?
}
