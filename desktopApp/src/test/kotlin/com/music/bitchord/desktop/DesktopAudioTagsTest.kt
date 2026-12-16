package com.music.bitchord.desktop

import com.music.bitchord.data.model.Song
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Local Music reads a file's own tags and cover, and falls back to its name when it has none. */
class DesktopAudioTagsTest {
    private val dir: Path = Files.createTempDirectory("rechord-tags").also {
        DesktopAudioTags.coverDirectory = it.resolve("covers")
    }

    @Test
    fun aTaggedFlacGivesItsTitleArtistAlbumLengthAndCover() {
        val png = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it) }
            .toByteArray()
        val file = dir.resolve("track01.flac")
        Files.write(file, flac(listOf("TITLE=Hysteria", "ARTIST=Muse", "ALBUM=Absolution"), png))

        val tags = assertNotNull(DesktopAudioTags.read(file))
        assertEquals("Hysteria", tags.title)
        assertEquals("Muse", tags.artist)
        assertEquals("Absolution", tags.album)
        assertEquals(10_000L, tags.durationMs)
        assertContentEquals(png, Files.readAllBytes(assertNotNull(tags.cover)))

        val song = DesktopLocalMusic.withTags(listOf(local(file, "track01", "On This Computer"))).single()
        assertEquals("Hysteria", song.title)
        assertEquals("Muse", song.artist)
        assertEquals("Absolution", song.albumName)
        assertEquals("0:10", song.durationText)
        assertEquals(tags.cover!!.toUri().toString(), song.thumbnailUrl)
    }

    @Test
    fun aFileWithoutReadableTagsKeepsWhatItsNameGave() {
        val file = dir.resolve("Muse - Uprising.mp3")
        Files.write(file, ByteArray(4096) { (it * 31).toByte() })

        assertNull(DesktopAudioTags.read(file))
        val song = local(file, "Uprising", "Muse")
        assertEquals(song, DesktopLocalMusic.withTags(listOf(song)).single())
    }

    private fun local(file: Path, title: String, artist: String): Song {
        val path = file.toAbsolutePath().normalize().toString()
        return Song(videoId = "local:$path", title = title, artist = artist, thumbnailUrl = null, localPath = path)
    }

    /** A FLAC header with no audio: 10 s at 44.1 kHz stereo, Vorbis comments and a front cover. */
    private fun flac(comments: List<String>, cover: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        fun block(type: Int, last: Boolean, body: ByteArray) {
            out.write((if (last) 0x80 else 0) or type)
            out.write(byteArrayOf((body.size shr 16).toByte(), (body.size shr 8).toByte(), body.size.toByte()))
            out.write(body)
        }
        val info = ByteBuffer.allocate(34).order(ByteOrder.BIG_ENDIAN)
            .putShort(4096).putShort(4096)
            .put(ByteArray(6))
            .putLong((44_100L shl 44) or (1L shl 41) or (15L shl 36) or 441_000L)
            .put(ByteArray(16))
        block(0, false, info.array())

        val vendor = "rechord-test".toByteArray()
        val entries = comments.map(String::toByteArray)
        val vorbis = ByteBuffer.allocate(8 + vendor.size + entries.sumOf { 4 + it.size }).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(vendor.size).put(vendor).putInt(entries.size)
        entries.forEach { vorbis.putInt(it.size).put(it) }
        block(4, false, vorbis.array())

        val mime = "image/png".toByteArray()
        val picture = ByteBuffer.allocate(32 + mime.size + cover.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(3).putInt(mime.size).put(mime).putInt(0)
            .putInt(2).putInt(2).putInt(24).putInt(0)
            .putInt(cover.size).put(cover)
        block(6, true, picture.array())
        return out.toByteArray()
    }
}
