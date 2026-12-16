package com.music.bitchord.desktop

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricWord
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a desktop download writes into the file's lyrics fields. */
class DesktopDownloadLyricsTest {

    @Test
    fun `line-synced lyrics become plain LRC with no word-timed form`() {
        val lyrics = DesktopDownloadManager.embeddable(
            listOf(LyricLine(1_000, "Hello"), LyricLine(2_500, "World")),
        )
        assertNotNull(lyrics)
        assertTrue(lyrics.plain.contains("Hello") && lyrics.plain.contains("World"))
        assertTrue(lyrics.plain.startsWith("["), "plain form keeps its timestamps")
        assertNull(lyrics.wordTimed)
    }

    @Test
    fun `word-synced lyrics also keep the word-timed form`() {
        val line = LyricLine(
            1_000,
            "Hello world",
            words = listOf(LyricWord(1_000, 1_400, "Hello "), LyricWord(1_400, 1_900, "world")),
        )
        val lyrics = DesktopDownloadManager.embeddable(listOf(line))
        assertNotNull(lyrics)
        assertNotNull(lyrics.wordTimed)
    }

    @Test
    fun `an instrumental with only blank lines writes nothing`() {
        assertNull(DesktopDownloadManager.embeddable(listOf(LyricLine(1_000, ""), LyricLine(2_000, " "))))
    }

    @Test
    fun `an oversized answer is not written`() {
        val huge = List(5_000) { LyricLine(it * 1_000L, "x".repeat(20)) }
        assertNull(DesktopDownloadManager.embeddable(huge))
    }
}
