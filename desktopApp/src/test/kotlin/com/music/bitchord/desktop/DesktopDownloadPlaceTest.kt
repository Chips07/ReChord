package com.music.bitchord.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopDownloadPlaceTest {

    @Test
    fun playlistPlaceSurvivesSaveAndLoad() {
        val place = DownloadPlace(
            title = "Lagu | Galau #1",
            playlist = true,
            albumArtist = null,
            trackNumber = 7,
            trackCount = 120,
            browseId = "VLPL123",
        )
        assertEquals("vid123" to place, decodeDownloadPlace(encodeDownloadPlace("vid123", place)))
    }

    @Test
    fun albumPlaceWithoutIdSurvivesSaveAndLoad() {
        val place = DownloadPlace(
            title = "Menari dengan Bayangan",
            playlist = false,
            albumArtist = "Hindia",
            trackNumber = 3,
            trackCount = 12,
        )
        assertEquals("vid456" to place, decodeDownloadPlace(encodeDownloadPlace("vid456", place)))
    }

    @Test
    fun unreadableLineIsSkipped() {
        assertNull(decodeDownloadPlace(""))
        assertNull(decodeDownloadPlace("only|three|fields"))
        val good = encodeDownloadPlace("vid", DownloadPlace("T", true, null, 1, 1))
        // A number that no longer reads as one.
        val broken = good.split("|").toMutableList().also { it[5] = "bm90LWEtbnVtYmVy" }.joinToString("|")
        assertNull(decodeDownloadPlace(broken))
    }
}
