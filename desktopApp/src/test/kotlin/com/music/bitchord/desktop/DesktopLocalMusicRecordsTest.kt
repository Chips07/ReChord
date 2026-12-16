package com.music.bitchord.desktop

import com.music.bitchord.data.model.Song
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A downloaded file in Local Music shows what its download record knows, keeping its own identity. */
class DesktopLocalMusicRecordsTest {
    @Test
    fun aDownloadedFileTakesItsRecordsMetadata() {
        val path = Paths.get("/tmp/rechord-test/Muse - Hysteria.webm").toAbsolutePath().normalize().toString()
        val scanned = listOf(
            Song(videoId = "local:$path", title = "Hysteria", artist = "Muse", thumbnailUrl = null, localPath = path),
            Song(videoId = "local:/tmp/other.mp3", title = "other", artist = "On This Computer", thumbnailUrl = null, localPath = "/tmp/other.mp3"),
        )
        val record = Song(
            videoId = "abc123", title = "Hysteria", artist = "Muse", thumbnailUrl = "https://example.invalid/art.jpg",
            albumName = "Absolution", albumId = "MPREb_x", localPath = path,
        )
        val merged = DesktopLocalMusic.withDownloadRecords(scanned, listOf(record))
        assertEquals("Absolution", merged[0].albumName)
        assertEquals("https://example.invalid/art.jpg", merged[0].thumbnailUrl)
        assertEquals("local:$path", merged[0].videoId)
        assertNull(merged[1].albumName)
    }
}
