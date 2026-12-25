package com.music.bitchord.ios

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the lock screen shows: the line being sung, and ReChord's card with Shuffle and Like. */
class IosLockScreenTest {
    private val lines = listOf(
        LyricLine(10_000, "one"), LyricLine(14_000, ""), LyricLine(20_000, "two"), LyricLine(25_000, ""), LyricLine(40_000, "three"),
    )
    private val song = Song("a", "Title", "Artist", null)
    private fun playing(vararg songs: Song) = IosPlayback.State(queue = songs.toList(), current = if (songs.isEmpty()) -1 else 0, playing = true)
    private fun state(playback: IosPlayback.State, signedIn: Boolean = true) = cardState(playback, mapOf("a" to LikeStatus.LIKE), signedIn)

    @Test
    fun theLineBeingSungIsShown() {
        assertNull(sungLine(lines, 9_999), "the intro has no line yet")
        assertEquals("one", sungLine(lines, 10_000))
        assertEquals("one", sungLine(lines, 15_000), "a breath keeps the line")
        assertEquals("two", sungLine(lines, 20_000))
        assertNull(sungLine(lines, 25_000), "a long instrumental has none")
        assertEquals("three", sungLine(lines, 90_000))
    }

    @Test
    fun aGapAfterTheLastLineHasNone() {
        assertNull(sungLine(lines + LyricLine(50_000, ""), 55_000))
    }

    @Test
    fun lyricsWithoutTimesAreNotFollowed() {
        assertNull(sungLine(listOf(LyricLine(0, "one"), LyricLine(0, "two")), 5_000))
        assertNull(sungLine(emptyList(), 5_000))
    }

    @Test
    fun likeNeedsAnAccountAndASongYouTubeKnows() {
        assertTrue(state(playing(song))!!.let { it.canLike && it.liked })
        assertFalse(state(playing(song), signedIn = false)!!.canLike)
        assertFalse(state(playing(song.copy(localPath = "/x.flac")))!!.canLike)
    }

    @Test
    fun noSongNoCard() {
        assertNull(state(playing()))
    }
}
