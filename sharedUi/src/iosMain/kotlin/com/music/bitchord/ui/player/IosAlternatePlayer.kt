package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.NowPlayingLayout
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.sharedui.resources.*
import com.music.bitchord.ui.theme.rememberArtworkPlayerAnalysis
import org.jetbrains.compose.resources.stringArrayResource

/**
 * Vinyl and Poster on iOS: the shared [AlternateNowPlaying], with iOS's own lyrics, queue,
 * quality badge and bottom buttons in its slots. iOS owns volume, so there is no volume row.
 */
@Composable
fun AlternatePlayer(
    layout: NowPlayingLayout,
    song: Song,
    previousSong: Song?,
    nextSong: Song?,
    durationMs: Long,
    position: PlaybackPosition,
    isPlaying: Boolean,
    isLoading: Boolean,
    liked: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    lyricLines: List<LyricLine>?,
    lyricsUnavailable: Boolean,
    lyricsOpen: Boolean,
    queueOpen: Boolean,
    landscape: Boolean,
    /** The app's switch or iOS's Reduce Motion, whichever is on. */
    reduceAnimation: Boolean,
    onSeek: (Long) -> Unit,
    onFavorite: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onMenu: () -> Unit,
    onOpenLyrics: () -> Unit,
    onDismissPane: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: (String?, String) -> Unit,
    lyricsPane: @Composable () -> Unit,
    queuePane: @Composable () -> Unit,
    quality: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    // A drag on the seek line holds its fraction; the seek happens when the finger lifts.
    var scrub by remember { mutableStateOf<Float?>(null) }
    val shown = {
        scrub ?: if (durationMs > 0L) (position.positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }
    val accent = rememberArtworkPlayerAnalysis(song.thumbnailUrl).accent ?: Color.White
    val playhead = rememberLyricPlayhead(position, song.videoId)
    val loadingLines = stringArrayResource(Res.array.lyrics_loading_lines)
    val loadingText = remember(song.videoId) { loadingLines.randomOrNull().orEmpty() }
    val lines = lyricLines.orEmpty()
    CompositionLocalProvider(LocalPlayerAccent provides accent) {
        AlternateNowPlaying(
            layout = layout,
            song = song,
            previousSong = previousSong,
            nextSong = nextSong,
            durationMs = durationMs,
            artwork = song.thumbnailUrl,
            isPlaying = isPlaying,
            isLoading = isLoading,
            liked = liked,
            previousEnabled = previousEnabled,
            nextEnabled = nextEnabled,
            canSeek = durationMs > 0L,
            shown = shown,
            onScrub = { scrub = it },
            onScrubFinished = {
                scrub?.let { onSeek((it * durationMs).toLong()) }
                scrub = null
            },
            onScrubCanceled = { scrub = null },
            onFavorite = onFavorite,
            onPrevious = onPrevious,
            onPlayPause = onPlayPause,
            onNext = onNext,
            onMenu = onMenu,
            onOpenPicker = null,
            reduceAnimation = reduceAnimation,
            artworkBackdrop = accent,
            recordPalette = accent,
            statusScrimAlpha = 0f,
            pane = when {
                lyricsOpen -> PlayerPane.Lyrics
                queueOpen -> PlayerPane.Queue
                else -> PlayerPane.Main
            },
            lyricsPane = { lyricsPane() },
            queuePane = { queuePane() },
            lyrics = {
                key(song.videoId) {
                    if (layout == NowPlayingLayout.POSTER) {
                        PosterLyricsSlot(
                            spotlightLines = lines,
                            spotlightSubLines = null,
                            subAlpha = 0.56f,
                            displayedLines = lines,
                            syncedLyricsEnabled = true,
                            hideLyricsPreview = false,
                            title = song.title,
                            trackKey = song.videoId,
                            playhead = playhead,
                            isPlaying = isPlaying && position.advancing,
                            lyricsUnavailable = lyricsUnavailable,
                            loadingText = loadingText,
                            onOpenLyrics = onOpenLyrics,
                            titleTargetCoords = LocalPosterTitleTarget.current,
                            landscape = landscape,
                        )
                    } else {
                        CurrentLyricStrip(
                            lines = lines,
                            trackKey = song.videoId,
                            playhead = playhead,
                            isPlaying = isPlaying && position.advancing,
                            lyricsUnavailable = lyricsUnavailable,
                            loadingText = loadingText,
                            onClick = onOpenLyrics,
                        )
                    }
                }
            },
            volume = null,
            quality = quality,
            actions = { actions() },
            onDismissPane = onDismissPane,
            onOpenAlbum = onOpenAlbum,
            onOpenArtist = onOpenArtist,
            landscape = landscape,
        )
    }
}
