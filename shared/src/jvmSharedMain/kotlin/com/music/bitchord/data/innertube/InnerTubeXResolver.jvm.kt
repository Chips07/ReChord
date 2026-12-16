package com.music.bitchord.data.innertube

import com.metrolist.innertubex.extraction.TokenProvider
import java.io.File
import kotlin.concurrent.thread

/**
 * The phone's and the desktop's call. [filesDir] held preprocessed players
 * until InnerTubeX 0.11 made that cache a no-op; the folder is removed once,
 * and the parameter kept so callers need not change.
 */
fun InnerTubeXResolver.init(filesDir: File, store: InnerTubeXResolver.ConfigStore, poTokenProvider: TokenProvider?) {
    // The players it held are never read again; off the caller's (often the main) thread.
    thread(isDaemon = true, name = "innertubex-players-cleanup") {
        runCatching { File(filesDir, "innertubex_players").deleteRecursively() }
    }
    init(store, poTokenProvider)
}
