package com.music.bitchord.desktop

import com.music.bitchord.data.model.Song
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopDownloadFolderTest {

    private val root: Path = Files.createTempDirectory("rechord-downloads")
    private val legacy: Path = root.resolve("BitChord")
    private val target: Path = root.resolve("ReChord")

    private fun saved(name: String, folder: Path = legacy): Song {
        Files.createDirectories(folder)
        val file = folder.resolve(name).also { it.writeText(name) }
        return Song(
            videoId = name,
            title = name,
            artist = "Artist",
            thumbnailUrl = null,
            localPath = file.toString(),
            localUri = file.toUri().toString(),
        )
    }

    @Test
    fun filesMoveAndTheirRecordsFollow() {
        val song = saved("a.webm")

        val moved = DesktopDownloadManager.moveLegacyDownloads(legacy, target, listOf(song)).single()

        val now = target.resolve("a.webm")
        assertEquals(now.toString(), moved.localPath)
        assertEquals(now.toUri().toString(), moved.localUri)
        assertTrue(DesktopDownloadManager.isSaved(moved))
        assertFalse(Files.exists(legacy), "the emptied old folder is removed")
    }

    @Test
    fun aNameTheNewFolderHasIsNotOverwritten() {
        val song = saved("b.flac")
        Files.createDirectories(target)
        target.resolve("b.flac").writeText("already here")

        val kept = DesktopDownloadManager.moveLegacyDownloads(legacy, target, listOf(song)).single()

        assertEquals("already here", target.resolve("b.flac").readText())
        assertEquals(song, kept, "the record still names the file that was not moved")
        assertTrue(Files.exists(legacy.resolve("b.flac")))
    }

    @Test
    fun recordsOutsideTheOldFolderAreLeftAlone() {
        val elsewhere = saved("c.mp3", folder = root.resolve("Elsewhere"))

        val result = DesktopDownloadManager.moveLegacyDownloads(legacy, target, listOf(elsewhere)).single()

        assertEquals(elsewhere, result)
    }

    @Test
    fun runningAgainChangesNothing() {
        val song = saved("d.webm")
        val once = DesktopDownloadManager.moveLegacyDownloads(legacy, target, listOf(song))

        val twice = DesktopDownloadManager.moveLegacyDownloads(legacy, target, once)

        assertEquals(once, twice)
    }
}
