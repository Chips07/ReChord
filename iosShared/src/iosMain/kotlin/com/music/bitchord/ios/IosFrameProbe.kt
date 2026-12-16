package com.music.bitchord.ios

import androidx.compose.runtime.withFrameNanos
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.coroutines.flow.MutableStateFlow
import platform.darwin.dispatch_get_main_queue
import platform.darwin.notify_register_dispatch

/**
 * Debug builds: `notifyutil -p com.rechord.debug.frames` (simctl spawn) times the next five
 * seconds of frames and prints the gaps between them, to measure a scroll under the glass.
 */
internal object IosFrameProbe {
    /** Bumped by each request; the root measures once per bump. */
    val requests = MutableStateFlow(0)

    @OptIn(ExperimentalNativeApi::class, ExperimentalForeignApi::class)
    fun install() {
        if (!Platform.isDebugBinary) return
        memScoped {
            val token = alloc<IntVar>()
            notify_register_dispatch("com.rechord.debug.frames", token.ptr, dispatch_get_main_queue()) { _ -> requests.value++ }
            // And `com.rechord.debug.signin-sheet` shows the sign-in explainer while signed in, to check it.
            notify_register_dispatch("com.rechord.debug.signin-sheet", token.ptr, dispatch_get_main_queue()) { _ -> IosSignInPrompt.show() }
        }
    }

    /** Asks for every frame for five seconds (so it measures while idle too) and prints the gaps. */
    suspend fun measure() {
        val gaps = ArrayList<Long>()
        var last = withFrameNanos { it }
        val end = last + 5_000_000_000L
        while (last < end) {
            val now = withFrameNanos { it }
            gaps += now - last
            last = now
        }
        gaps.sort()
        fun ms(nanos: Long) = (nanos / 10_000L) / 100.0
        println(
            "ReChord frames: ${gaps.size} in 5 s; p50 ${ms(gaps[gaps.size / 2])} ms, p95 ${ms(gaps[gaps.size * 95 / 100])} ms, " +
                "max ${ms(gaps.last())} ms; over 16.7 ms: ${gaps.count { it > 16_700_000L }}, over 33 ms: ${gaps.count { it > 33_400_000L }}",
        )
    }
}
