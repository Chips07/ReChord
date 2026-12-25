package com.music.bitchord.ios

import com.music.bitchord.data.DebugLog
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What ReChord's own card on the lock screen shows, beside iOS's music card. */
data class IosPlayerCardState(
    val songId: String,
    val title: String,
    val artist: String,
    val shuffle: Boolean,
    val liked: Boolean,
    val canLike: Boolean,
    val playing: Boolean,
)

/** The Swift side of that card, a Live Activity. Main thread only. */
interface IosPlayerCard {
    fun show(state: IosPlayerCardState)
    fun end()
}

/** A song's lyrics, kept with its id so a new song never shows the last one's. */
internal class SongLyrics(val videoId: String, val lines: List<LyricLine>)

/** An instrumental at least this long gives the artist's name back; a shorter breath keeps the line. */
private const val LONG_GAP_MS = 8_000L

/**
 * The line being sung at [positionMs], or null: before the first one, in a long instrumental, and
 * for lyrics without times, which can't be followed.
 */
internal fun sungLine(lines: List<LyricLine>, positionMs: Long): String? {
    if (lines.none { it.timeMs > 0 }) return null
    val now = lines.indexOfLast { it.timeMs <= positionMs }
    val line = lines.getOrNull(now) ?: return null
    if (!line.isGap) return line.text
    val next = lines.drop(now).firstOrNull { !it.isGap } ?: return null
    return if (next.timeMs - line.timeMs >= LONG_GAP_MS) null else lines.take(now).lastOrNull { !it.isGap }?.text
}

/** The heart's rule, here and in the player: signed in, and a song YouTube knows. */
internal fun canLike(song: Song, signedIn: Boolean): Boolean = signedIn && song.localPath == null

/** The card for what plays now, or null when nothing does. */
internal fun cardState(playback: IosPlayback.State, likes: Map<String, LikeStatus>, signedIn: Boolean): IosPlayerCardState? {
    val song = playback.song ?: return null
    return IosPlayerCardState(
        songId = song.videoId,
        title = song.title,
        artist = song.artist,
        shuffle = playback.shuffle,
        liked = likes[song.videoId] == LikeStatus.LIKE,
        canLike = canLike(song, signedIn),
        playing = playback.playing,
    )
}

/**
 * The lock screen beyond the transport buttons: the line being sung, in iOS's own music card (a Live
 * Activity's text runs up to half a minute behind there), and a card with Shuffle and Like.
 */
object IosLockScreen {
    private const val TAG = "IosLockScreen"
    private const val TICK_MS = 250L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lyrics = MutableStateFlow<SongLyrics?>(null)

    /** Swift calls this once at launch, after playback and the account. */
    fun install(card: IosPlayerCard) {
        scope.launch {
            combine(IosPlayback.state, LikeState.overrides, IosAccount.state) { playback, likes, account ->
                cardState(playback, likes, account.signedIn)
            }.distinctUntilChanged().collect { if (it == null) card.end() else card.show(it) }
        }
        scope.launch { findEachSongsLyrics() }
        scope.launch {
            // The playhead moves only while something plays; paused, the line stays where it is.
            combine(lyrics, IosPlayback.state.map { it.playing }.distinctUntilChanged()) { found, playing -> found to playing }
                .collectLatest { (found, playing) ->
                    if (found == null) return@collectLatest
                    do {
                        IosAudioEngine.setSungLine(found.videoId, sungLine(found.lines, IosPlayback.position.positionMs + LEAD_MS))
                        delay(TICK_MS)
                    } while (playing)
                }
        }
    }

    private suspend fun findEachSongsLyrics() {
        combine(
            IosPlayback.state.map { it.song }.distinctUntilChanged { a, b -> a?.videoId == b?.videoId },
            IosPlayerSettings.syncedLyrics,
            IosPlayerSettings.lyricsSourceOrder,
        ) { song, synced, order -> Triple(song, synced, order) }.collectLatest { (song, synced, order) ->
            lyrics.value = song?.let { SongLyrics(it.videoId, emptyList()) }
            if (song == null || !synced) return@collectLatest
            val length = IosPlayback.state.map { state ->
                state.durationMs.takeIf { it > 0 } ?: song.durationMillis()
            }.first { it > 0 }
            try {
                findLyrics(song, length, order)?.let { lyrics.value = SongLyrics(song.videoId, it.lines) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.w(TAG, "no lyrics for the lock screen", e)
            }
        }
    }

    /** The card's Shuffle: nothing to shuffle when the app was started by the tap itself. */
    fun toggleShuffle() {
        if (IosPlayback.state.value.song != null) IosPlayback.toggleShuffle()
    }

    /** The card's heart, for the song it showed: a card behind the music never likes another one. */
    fun toggleLike(songId: String) {
        val song = IosPlayback.state.value.song?.takeIf { it.videoId == songId } ?: return
        if (canLike(song, IosAccount.state.value.signedIn)) rate(song, LikeState.overrides.value[songId] == LikeStatus.LIKE)
    }
}
