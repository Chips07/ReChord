package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

/** The playlists the Downloads page shows, from what was downloaded. */
class IosDownloadedPlaylistsTest {
    private fun song(id: String) = Song(id, "Song $id", "Artist", null)
    private fun playlist(id: String, vararg songs: String) = DownloadedPlaylist(id = id, title = "List $id", songIds = songs.toList())

    @Test
    fun songsComeInThePlaylistsOrderWithoutTheMissingOnes() {
        val downloads = listOf(song("c"), song("x"), song("a")) // newest first, as the index has them
        assertEquals(listOf("a", "c"), downloadedSongsOf(playlist("p", "a", "b", "c"), downloads).map { it.videoId })
    }

    @Test
    fun aSongInTwoPlaylistsKeepsBothAndAnEmptyOneGoes() {
        val lists = listOf(playlist("p", "a", "b"), playlist("q", "b"), playlist("r", "c"))
        assertEquals(listOf("p", "q"), lists.withAnyOf(setOf("b")).map { it.id })
    }

    @Test
    fun aNewPlaylistGoesFirstAndAKnownOneStaysInPlace() {
        val lists = listOf(playlist("p", "a"), playlist("q", "b"))
        assertEquals(listOf("r", "p", "q"), lists.keeping(playlist("r", "c")).map { it.id })
        val updated = lists.keeping(playlist("q", "b", "d"))
        assertEquals(listOf("p", "q"), updated.map { it.id })
        assertEquals(listOf("b", "d"), updated[1].songIds)
    }

    @Test
    fun onePlaylistHasOneKeyHoweverItWasOpened() {
        assertEquals(playlistKey("PLabc"), playlistKey("VLPLabc"))
    }

    @Test
    fun aRecordSurvivesSavingAndFieldsAddedLater() {
        val json = Json { ignoreUnknownKeys = true }
        val one = DownloadedPlaylist(id = "p", title = "A \"quoted\" | name", thumbnailUrl = "https://x/y", songIds = listOf("a", "b"))
        assertEquals(one, json.decodeFromString(DownloadedPlaylist.serializer(), json.encodeToString(DownloadedPlaylist.serializer(), one)))
        assertEquals(playlist("p", "a").copy(v = 2), json.decodeFromString(DownloadedPlaylist.serializer(), """{"v":2,"id":"p","title":"List p","songIds":["a"],"later":1}"""))
    }
}
