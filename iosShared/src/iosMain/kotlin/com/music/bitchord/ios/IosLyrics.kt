package com.music.bitchord.ios

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.ui.LyricsProviderState

/** What the shared player shows for lyrics. */
internal class IosLyricsUi(
    val lines: List<LyricLine>?,
    val source: LyricsSource?,
    val providerStates: Map<LyricsSource, LyricsProviderState>,
    val unavailable: Boolean,
    val selectProvider: (LyricsSource) -> Unit,
)

/** An answer, and what each provider asked for it said, so a cache hit can show both again. */
internal class Found(
    val source: LyricsSource,
    val lines: List<LyricLine>,
    val results: Map<LyricsSource, LyricsProviderState> = emptyMap(),
)

// ponytail: in-memory, the last 32 answers; reopening the player or going back a track costs nothing.
private val recent = LinkedHashMap<String, Found>()

/** One lookup at a time: the player and the lock screen's card ask for the same song together. */
private val looking = Mutex()

/**
 * [song]'s lyrics from the providers in [asked], or from [recent]. [onSource] hears each provider
 * asked, on the caller's own; nothing is asked, and so nothing heard, when the answer was kept.
 */
internal suspend fun findLyrics(
    song: Song,
    lengthMs: Long,
    asked: List<LyricsSource>,
    onSource: (LyricsSource, LyricsProviderState) -> Unit = { _, _ -> },
): Found? = looking.withLock {
    val key = "${song.videoId}|${asked.joinToString(",") { it.name }}"
    recent[key]?.let { return@withLock it }
    coroutineScope {
        val ui = this // the provider callbacks run on IO; what they said is gathered back here
        val results = LinkedHashMap<LyricsSource, LyricsProviderState>()
        val answer = LyricsRepository.lyrics(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            durationMs = lengthMs,
            album = song.albumName,
            sources = asked.toSet(),
            order = asked,
            onSourceResult = { source, lines ->
                val state = if (lines != null) LyricsProviderState.FOUND else LyricsProviderState.NOT_FOUND
                ui.launch {
                    results[source] = state
                    onSource(source, state)
                }
            },
        )
        yield() // the last provider reports hopped here first, so the remembered results are whole
        // Only answers are kept: a miss may be the network, and the next look should ask again.
        answer?.let { Found(it.source, it.lines, results.toMap()) }?.also {
            recent[key] = it
            while (recent.size > 32) recent.remove(recent.keys.first())
        }
    }
}

/**
 * The playing track's lyrics from the phone's own [LyricsRepository], as the desktop asks it:
 * only once a duration is known (a database match is made on it), not at all with Synced
 * lyrics off, and from one provider when the listener picks it in the player.
 */
@Composable
internal fun rememberIosLyrics(song: Song, durationMs: Long, playerLoading: Boolean): IosLyricsUi {
    val synced by IosPlayerSettings.syncedLyrics.collectAsState()
    val order by IosPlayerSettings.lyricsSourceOrder.collectAsState()
    var only by remember(song.videoId) { mutableStateOf<LyricsSource?>(null) }
    var found by remember(song.videoId) { mutableStateOf<Found?>(null) }
    var loading by remember(song.videoId) { mutableStateOf(false) }
    var results by remember(song.videoId) { mutableStateOf(emptyMap<LyricsSource, LyricsProviderState>()) }
    var asking by remember(song.videoId) { mutableStateOf(emptySet<LyricsSource>()) }
    // The first length the track reports; later precision upgrades don't start the lookup over.
    var length by remember(song.videoId) { mutableStateOf(0L) }
    if (length <= 0L) length = durationMs.takeIf { it > 0 } ?: song.durationMillis()

    LaunchedEffect(song.videoId, length > 0, synced, order, only, playerLoading && length <= 0L) {
        found = null
        results = emptyMap()
        asking = emptySet()
        if (!synced || length <= 0L) {
            // No length yet: worth waiting for only while the player is still loading the track.
            loading = synced && playerLoading
            return@LaunchedEffect
        }
        val asked = only?.let(::listOf) ?: order
        asking = asked.toSet()
        loading = true
        val result = findLyrics(song, length, asked) { source, state -> results = results + (source to state) }
        // A kept answer reported nothing just now: what the providers said when it was found.
        if (result != null) results = result.results
        found = result
        loading = false
    }

    val states = order.associateWith { source ->
        when {
            source == found?.source -> LyricsProviderState.FOUND
            results[source] != null -> results.getValue(source)
            loading && source in asking -> LyricsProviderState.FETCHING
            else -> LyricsProviderState.NOT_FETCHED
        }
    }
    return IosLyricsUi(
        lines = found?.lines,
        source = found?.source,
        providerStates = states,
        unavailable = !loading && found?.lines.isNullOrEmpty(),
        selectProvider = { only = it },
    )
}
