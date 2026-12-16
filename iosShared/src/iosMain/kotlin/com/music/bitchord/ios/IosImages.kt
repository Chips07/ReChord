package com.music.bitchord.ios

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import com.music.bitchord.data.platformHttpClient
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import com.music.bitchord.ui.player.trimSharedUiPlayerCaches
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.darwin.dispatch_get_main_queue
import platform.darwin.notify_register_dispatch
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification

/**
 * The image loader the shared screens draw covers with. Coil's own default sizes its memory cache
 * from the device's memory, so on an iPhone it took every cover (and its blurred backdrop) of a
 * listening session and kept them: about 7 MB more with each skip. Here it is the phone's budget
 * ([PlaybackMemoryBudget]'s 48 MB on a device that isn't constrained), and a memory warning empties
 * it and the player's own caches, as the phone's onTrimMemory does.
 */
@OptIn(NativeRuntimeApi::class, ExperimentalNativeApi::class, ExperimentalForeignApi::class, ExperimentalStdlibApi::class)
internal object IosImages {
    private const val MEMORY_CACHE_BYTES = 48L * 1024 * 1024
    private var installed = false

    fun install() {
        if (installed) return
        installed = true
        // The one factory for the app (a second setSafe elsewhere would race this one and win).
        SingletonImageLoader.setSafe { context: PlatformContext ->
            ImageLoader.Builder(context)
                .components { add(KtorNetworkFetcherFactory(platformHttpClient())) }
                .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_CACHE_BYTES).build() }
                .build()
        }
        // Collect once garbage is a quarter of the heap rather than the default half: less headroom
        // kept between collections, for a few more of them.
        GC.targetHeapUtilization = 0.75
        NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationDidReceiveMemoryWarningNotification, null, NSOperationQueue.mainQueue,
        ) { _ -> trim() }
        NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue,
        ) { _ ->
            // Out of sight: half the covers go, and the collector gets a turn.
            memoryCache()?.let { it.trimToSize(it.size / 2) }
            GC.schedule()
        }
        // Debug builds: `notifyutil -p com.rechord.debug.trim` (simctl spawn) trims as a memory
        // warning would and prints the live Kotlin heap after the collection, to tell what a
        // session keeps from what the collector has not given back yet.
        if (Platform.isDebugBinary) {
            memScoped {
                val token = alloc<IntVar>()
                notify_register_dispatch("com.rechord.debug.trim", token.ptr, dispatch_get_main_queue()) { _ ->
                    trim()
                    GC.collect() // the trim only schedules one; this reading needs it done
                    val live = GC.lastGCInfo?.memoryUsageAfter?.values?.sumOf { it.totalObjectsSizeBytes } ?: -1
                    val cache = memoryCache()
                    println(
                        "ReChord memory: live Kotlin heap after a full collection ${live / 1024} KiB; " +
                            "image cache ${(cache?.size ?: -1) / 1024} of ${(cache?.maxSize ?: -1) / 1024} KiB",
                    )
                }
            }
        }
    }

    /** Under memory pressure: the covers, the player's caches, then a full collection of what they let go. */
    fun trim() {
        memoryCache()?.clear()
        trimSharedUiPlayerCaches()
        GC.schedule() // on its own thread: the main thread does not wait for it
    }

    /** A track changed: the last one's garbage is collected now rather than when the heap is fuller. */
    fun trackChanged() = GC.schedule()

    private fun memoryCache() = SingletonImageLoader.get(PlatformContext.INSTANCE).memoryCache
}
