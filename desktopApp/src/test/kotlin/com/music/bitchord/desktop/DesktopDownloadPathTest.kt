package com.music.bitchord.desktop

import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.Song
import com.music.bitchord.download.FlacTagger
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopDownloadPathTest {

    private fun song(album: String? = null, artist: String = "Hindia", title: String = "Rumah ke Rumah") = Song(
        videoId = "vid123",
        title = title,
        artist = artist,
        artists = listOf(ArtistRef(artist.substringBefore(",").trim())),
        thumbnailUrl = null,
        albumName = album,
    )

    private fun place(playlist: Boolean, number: Int = 3, count: Int = 12, title: String = "Menari dengan Bayangan") =
        DownloadPlace(title = title, playlist = playlist, albumArtist = "Hindia", trackNumber = number, trackCount = count)

    @Test
    fun albumPageTracksGoToAlbumArtistAndAlbumWithNumbers() {
        assertEquals(
            listOf("Hindia", "Menari dengan Bayangan", "03 - Hindia - Rumah ke Rumah"),
            DesktopDownloadManager.pathFor(song(album = "Menari dengan Bayangan"), place(playlist = false)),
        )
    }

    @Test
    fun playlistTracksGoToPlaylistsFolderPaddedToTheLongestNumber() {
        assertEquals(
            listOf("Playlists", "Road Trip", "007 - Hindia - Rumah ke Rumah"),
            DesktopDownloadManager.pathFor(song(), place(playlist = true, number = 7, count = 120, title = "Road Trip")),
        )
    }

    @Test
    fun loneTrackUsesItsAlbumWhenKnownElseStaysAtTheTop() {
        assertEquals(
            listOf("Hindia", "Lagipula Hidup Akan Berakhir", "Hindia, Rachel - Rumah ke Rumah"),
            DesktopDownloadManager.pathFor(song(album = "Lagipula Hidup Akan Berakhir", artist = "Hindia, Rachel"), null),
        )
        assertEquals(listOf("Hindia - Rumah ke Rumah"), DesktopDownloadManager.pathFor(song(), null))
    }

    @Test
    fun namesWindowsRefusesAreMadeSafe() {
        val parts = DesktopDownloadManager.pathFor(
            song(album = "Vol. 2: A/B...", artist = "Con"),
            null,
        )
        assertEquals(listOf("Con_", "Vol. 2_ A_B", "Con - Rumah ke Rumah"), parts)
    }

    @Test
    fun deletingTheLastTrackRemovesItsEmptyFoldersButNotTheRoot() {
        val root = Files.createTempDirectory("rechord-root")
        val album = Files.createDirectories(root.resolve("Hindia").resolve("Album"))
        val other = Files.createDirectories(root.resolve("Hindia").resolve("Other"))
        Files.writeString(other.resolve("keep.flac"), "x")

        DesktopDownloadManager.removeEmptyFolders(album, root)

        assertFalse(Files.exists(album))
        assertTrue(Files.exists(other), "a folder with files stays, and so does its parent")
        assertTrue(Files.exists(root))
    }

    @Test
    fun creditSkipsTypeYearAndCount() {
        assertEquals("Hindia", collectionCredit("Album • Hindia • 2019 • 15 songs"))
        assertEquals("", collectionCredit("Playlist • 120 songs"))
    }

    @Test
    fun flacGetsTheTrackNumber() {
        // fLaC, then one STREAMINFO block (flagged last) of 34 zero bytes, then a little "audio".
        val flac = "fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + ByteArray(34) + ByteArray(16) { 1 }
        val tagged = FlacTagger.tag(flac, "T", "A", "Album", lyrics = null, cover = null, coverMime = "image/jpeg", trackNumber = 7)
        assertTrue("TRACKNUMBER=7" in String(tagged, Charsets.ISO_8859_1))
    }
}
