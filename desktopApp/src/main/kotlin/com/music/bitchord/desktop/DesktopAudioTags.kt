package com.music.bitchord.desktop

import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avformat.AV_DISPOSITION_ATTACHED_PIC
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.av_dict_get
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * What a music file says about itself: the tags and cover a tagger wrote into it.
 *
 * Read with the FFmpeg the player already ships, which knows every format Local Music lists (ID3,
 * MP4 atoms, Vorbis comments, RIFF INFO). Only the header is read, never the audio, so a library
 * scan stays quick.
 */
internal object DesktopAudioTags {

    data class Tags(
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long?,
        val cover: Path?,
    )

    /** Where embedded covers are kept, beside the media cache. */
    internal var coverDirectory: Path = DesktopMediaCache.directory.resolveSibling("covers")

    // The folder watcher rescans everything on any change; an unchanged file is not reopened.
    private val known = ConcurrentHashMap<String, Tags>()
    private val NONE = Tags(null, null, null, null, null)

    /** The file's tags, or null when it has none FFmpeg can read. */
    fun read(path: Path): Tags? {
        val identity = runCatching {
            "$path|${Files.getLastModifiedTime(path).toMillis()}|${Files.size(path)}"
        }.getOrNull() ?: return null
        val tags = known.getOrPut(identity) { runCatching { open(path, identity) }.getOrNull() ?: NONE }
        return tags.takeIf { it != NONE }
    }

    private fun open(path: Path, identity: String): Tags? {
        val context = AVFormatContext(null)
        if (avformat_open_input(context, path.toString(), null, null as AVDictionary?) < 0) return null
        try {
            val audio = (0 until context.nb_streams()).map(context::streams)
                .firstOrNull { it.codecpar().codec_type() == AVMEDIA_TYPE_AUDIO }
            // Ogg keeps its Vorbis comments on the stream, the rest on the container.
            fun tag(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
                listOfNotNull(context.metadata(), audio?.metadata()).firstNotNullOfOrNull { dict ->
                    av_dict_get(dict, key, null, 0)?.value()?.getString(StandardCharsets.UTF_8)
                        ?.trim()?.takeIf(String::isNotEmpty)
                }
            }
            val cover = (0 until context.nb_streams()).map(context::streams)
                .firstOrNull { it.disposition() and AV_DISPOSITION_ATTACHED_PIC != 0 }
                ?.attached_pic()
                ?.takeIf { it.size() > 0 && it.data() != null }
                ?.let { packet -> ByteArray(packet.size()).also { packet.data().get(it) } }
                ?.let { saveCover(identity, it) }
            return Tags(
                title = tag("title"),
                artist = tag("artist", "album_artist"),
                album = tag("album"),
                durationMs = durationMs(context, audio, path),
                cover = cover,
            ).takeIf { it != NONE }
        } finally {
            avformat_close_input(context)
        }
    }

    /**
     * The container's length when the header states it, else the stream's, else size over bitrate
     * (a plain CBR mp3 states neither without decoding the whole file).
     */
    private fun durationMs(
        context: AVFormatContext,
        audio: org.bytedeco.ffmpeg.avformat.AVStream?,
        path: Path,
    ): Long? {
        context.duration().takeIf { it > 0 }?.let { return it / 1000 }
        audio ?: return null
        val base = audio.time_base()
        if (audio.duration() > 0 && base.den() > 0) {
            return audio.duration() * 1000 * base.num() / base.den()
        }
        val bitrate = audio.codecpar().bit_rate().takeIf { it > 0 } ?: return null
        return runCatching { Files.size(path) * 8 * 1000 / bitrate }.getOrNull()
    }

    private fun saveCover(identity: String, bytes: ByteArray): Path? = runCatching {
        Files.createDirectories(coverDirectory)
        val name = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
        coverDirectory.resolve("$name.img").also { target ->
            if (!Files.exists(target)) Files.write(target, bytes)
        }
    }.getOrNull()
}
