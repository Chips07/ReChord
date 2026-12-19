package com.music.bitchord.desktop

import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.toEnhancedLrc
import com.music.bitchord.data.lyrics.toLrc
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The album or playlist page a track was downloaded from as part of the whole. It decides the folder
 * the track lands in and its number; a track downloaded on its own has none.
 */
data class DownloadPlace(
    val title: String,
    val playlist: Boolean,
    /** The album's credit, for its folder and tag; unused for a playlist. */
    val albumArtist: String?,
    /** 1-based position on the page. */
    val trackNumber: Int,
    /** How many tracks the page lists, so every number is padded to the same width. */
    val trackCount: Int,
    /** The page's own id, so two playlists sharing a title stay apart on the Downloads page. */
    val browseId: String? = null,
)

/** Downloads resolved audio into the user's own ReChord folder. */
object DesktopDownloadManager {
    private val activeJobs = ConcurrentHashMap<String, Job>()

    /** Where downloads are saved: `Music/ReChord` in the user's home. */
    internal val directory: Path get() = Path.of(System.getProperty("user.home"), "Music", "ReChord")

    /** Where downloads went before the app was ReChord. */
    private val legacyDirectory: Path get() = Path.of(System.getProperty("user.home"), "Music", "BitChord")

    /**
     * Moves downloads saved under the old `Music/BitChord` name into [directory] and points their
     * records at the new place. Runs at start-up, before the download list is read: a record whose
     * file is missing is dropped from that list, so moving the files without the records would lose
     * them. Anything that cannot be moved stays where it was with its record untouched, and the next
     * start tries again.
     */
    fun migrateLegacyFolder(persistence: DesktopPersistence = DesktopPersistence()) {
        runCatching {
            val records = persistence.downloads()
            val moved = moveLegacyDownloads(legacyDirectory, directory, records)
            if (moved != records) persistence.saveDownloads(moved)
        }.onFailure { DesktopTrackLog.log("could not move downloads to $directory: ${it.message}") }
    }

    /** The files of [legacy] moved into [target], and [records] that named them pointed there. */
    internal fun moveLegacyDownloads(legacy: Path, target: Path, records: List<Song>): List<Song> {
        if (Files.isDirectory(legacy)) {
            Files.createDirectories(target)
            val files = Files.list(legacy).use { stream -> stream.filter(Files::isRegularFile).toList() }
            for (file in files) {
                val destination = target.resolve(file.fileName)
                // A name the new folder already has is left alone rather than overwritten.
                if (Files.exists(destination)) continue
                runCatching { Files.move(file, destination) }
                    .onFailure { DesktopTrackLog.log("could not move $file: ${it.message}") }
            }
            // Removed only once empty; a non-empty folder throws and stays.
            runCatching { Files.delete(legacy) }
        }
        val from = legacy.toAbsolutePath().normalize()
        return records.map { song ->
            val old = song.localPath?.let { runCatching { Path.of(it).toAbsolutePath().normalize() }.getOrNull() }
            if (old == null || old.parent != from || Files.exists(old)) return@map song
            val now = target.resolve(old.fileName)
            if (!Files.isRegularFile(now)) return@map song
            song.copy(localPath = now.toString(), localUri = now.toUri().toString())
        }
    }

    /** Keeps an interrupted transfer in place and resumes it when the user tries again. */
    suspend fun download(
        requested: Song,
        place: DownloadPlace? = null,
        quality: String = DesktopPersistence().string("download_quality", "LOSSLESS"),
        onProgress: (downloaded: Long, total: Long?) -> Unit = { _, _ -> },
    ): Result<Song> {
        val job = currentCoroutineContext()[Job]
        if (job != null) activeJobs[requested.videoId] = job
        return try {
            require(requested.localPath == null) { "This track is already local" }
            // The record and the file's tags both want the album, which a home or queue row often
            // does not carry; the player fills it the same way.
            val song = withAlbum(requested).let { found ->
                // A track of an album page is that album's: its number and credit go into the tags too.
                if (place == null || place.playlist) found
                else found.copy(
                    albumName = found.albumName ?: place.title.takeIf(String::isNotBlank),
                    trackNumber = place.trackNumber,
                    localAlbumArtist = place.albumArtist ?: found.localAlbumArtist,
                )
            }
            val parts = pathFor(song, place)
            val first = DesktopMusicSources.resolve(song, quality, forDownload = true).getOrThrow()
            try {
                saveFrom(first, song, parts, onProgress, fresh = false)
            } catch (dropped: java.io.IOException) {
                // A source that cannot finish the file (one served ranges of half what it promised and
                // a size it never reached) gives way to the next one, from scratch: the partial file is
                // that source's encode, and another's bytes must never be appended to it.
                val failedSource = first.sourceId ?: throw dropped
                val next = DesktopMusicSources.resolve(song, quality, excludedSourceId = failedSource, forDownload = true)
                    .getOrNull()
                    ?.takeIf { it.sourceId != failedSource }
                    ?: throw dropped
                DesktopTrackLog.log(
                    "download of '${song.title}' from $failedSource stopped (${dropped.message}); " +
                        "taking it from ${next.sourceId ?: "another source"} instead",
                )
                // The first source's partial file is of no use to anyone now.
                runCatching { Files.deleteIfExists(filesFor(first, parts).third) }
                saveFrom(next, song, parts, onProgress, fresh = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        } finally {
            if (job != null) activeJobs.remove(requested.videoId, job)
        }
    }

    /**
     * The folders under [directory] that [song] is saved in, then its file name without extension:
     * the phone's default layout. An album page's tracks go to `Album artist/Album/01 - Artist - Title`,
     * a playlist's to `Playlists/Name/01 - Artist - Title`, a lone track whose album is known to
     * `Artist/Album/Artist - Title`, and one with no album stays at the top as `Artist - Title`.
     */
    internal fun pathFor(song: Song, place: DownloadPlace?): List<String> {
        val name = "${song.artist} - ${song.title}"
        val lead = song.artists.firstOrNull()?.name?.takeIf(String::isNotBlank) ?: song.artist
        val raw = if (place == null) {
            listOfNotNull(song.albumName?.let { lead }, song.albumName, name)
        } else {
            val width = maxOf(2, place.trackCount.toString().length)
            val file = "${place.trackNumber.toString().padStart(width, '0')} - $name"
            listOf(if (place.playlist) "Playlists" else place.albumArtist ?: lead, place.title, file)
        }
        val folders = raw.dropLast(1).map { safeSegment(it, MAX_FOLDER_CHARS) }.filter(String::isNotEmpty)
        return folders + safeSegment(raw.last(), MAX_STEM_CHARS).ifEmpty { song.videoId }
    }

    /**
     * [raw] as one file or folder name: no separators or reserved characters, no trailing dot or
     * space, and none of the device names Windows refuses (an artist called "Con").
     */
    private fun safeSegment(raw: String, max: Int): String =
        raw.replace(ILLEGAL_FILENAME, "_").trim().take(max).trimEnd('.', ' ')
            .let { if (WINDOWS_DEVICE_NAME.matches(it)) "${it}_" else it }

    /** Where [stream] is saved at [parts]: its extension, the finished file and the partial one. */
    private fun filesFor(stream: DesktopStream, parts: List<String>): Triple<String, Path, Path> {
        val folder = parts.dropLast(1).fold(directory, Path::resolve)
        val safeName = parts.last()
        // A manifest is an index of the audio, not the audio: fetched as a file it saved a few
        // KB of XML as `.flac`. Its segments are fMP4, so it can only become FLAC or M4A.
        val manifest = DesktopManifestDownload.isManifest(stream)
        val extension = stream.format.fileExtension().let { if (manifest && it != "flac") "m4a" else it }
        return Triple(extension, folder.resolve("$safeName.$extension"), folder.resolve(".$safeName.$extension.part"))
    }

    /**
     * Fetches [stream] into the downloads folder as [song]'s file and returns the record. [fresh]
     * discards a partial file left by an earlier attempt instead of resuming it.
     */
    private suspend fun saveFrom(
        stream: DesktopStream,
        song: Song,
        parts: List<String>,
        onProgress: (downloaded: Long, total: Long?) -> Unit,
        fresh: Boolean,
    ): Result<Song> {
        val manifest = DesktopManifestDownload.isManifest(stream)
        val (extension, target, temporary) = filesFor(stream, parts)
        Files.createDirectories(target.parent)
        if (Files.isRegularFile(target) && Files.size(target) > 0L) {
            return Result.success(song.copy(localUri = target.toUri().toString(), localPath = target.toString()))
        }
        if (fresh) Files.deleteIfExists(temporary)

        if (manifest) {
            // Segments are fetched and joined whole, so there is no partial file to resume.
            Files.deleteIfExists(temporary)
            Files.newOutputStream(temporary).buffered().use { output ->
                DesktopManifestDownload.save(
                    stream,
                    extension,
                    output,
                    tempDir = java.io.File(System.getProperty("java.io.tmpdir")),
                    userAgent = DOWNLOAD_USER_AGENT,
                ) { done, total -> onProgress(done, total) }
            }
            check(Files.size(temporary) > 0L) { "Download failed: nothing was sent" }
            embedTags(temporary, extension, song, lyricsFor(song, extension))
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            return Result.success(song.copy(localUri = target.toUri().toString(), localPath = target.toString()))
        }

        fetchInChunks(stream.url, stream.headers, temporary, onProgress)
        check(Files.size(temporary) > 0L) { "Download failed: nothing was sent" }
        embedTags(temporary, extension, song, lyricsFor(song, extension))
        runCatching {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.getOrElse {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
        }
        return Result.success(song.copy(localUri = target.toUri().toString(), localPath = target.toString()))
    }

    /** [song] with its album (and artist id) filled from YouTube Music when the row had none. */
    private suspend fun withAlbum(song: Song): Song {
        if (song.albumName != null || song.videoId.startsWith("local:")) return song
        val links = DesktopSearchClient.trackLinks(song.videoId).getOrNull() ?: return song
        return song.copy(
            albumName = links.albumName,
            albumId = song.albumId ?: links.albumId,
            artistId = song.artistId ?: links.artistId,
            artists = song.artists.ifEmpty { links.artists },
        )
    }

    /**
     * Writes the track's title, artist, album and cover into the finished file, as the phone does,
     * so the file describes itself in any player. M4A, WebM and FLAC have writers; anything else is
     * left as it came. A tag or cover that cannot be had leaves the file untagged, never broken: the
     * writers hand back the input unchanged when they fail.
     */
    private fun embedTags(file: Path, extension: String, song: Song, lyrics: EmbeddedLyrics?) {
        if (extension !in TAGGABLE) return
        runCatching {
            val original = Files.readAllBytes(file)
            val cover = coverFor(song)
            val png = cover?.let(::isPng) == true
            val mime = if (png) "image/png" else "image/jpeg"
            val tagged = when (extension) {
                "m4a" -> com.music.bitchord.download.Mp4Tagger.tag(
                    DesktopManifestDownload.Mp4.withSidx(original),
                    song.title, song.artist, song.albumName, lyrics = lyrics?.plain, cover = cover, coverIsPng = png,
                    wordLyrics = lyrics?.wordTimed, albumArtist = song.localAlbumArtist, trackNumber = song.trackNumber,
                )
                "flac" -> com.music.bitchord.download.FlacTagger.tag(
                    original, song.title, song.artist, song.albumName, lyrics = lyrics?.plain, cover = cover, coverMime = mime,
                    wordLyrics = lyrics?.wordTimed, albumArtist = song.localAlbumArtist, trackNumber = song.trackNumber,
                )
                else -> com.music.bitchord.download.WebmTagger.tag(
                    original, song.title, song.artist, song.albumName, lyrics = lyrics?.plain, cover = cover, coverMime = mime,
                    wordLyrics = lyrics?.wordTimed, albumArtist = song.localAlbumArtist, trackNumber = song.trackNumber,
                )
            }
            if (tagged !== original) Files.write(file, tagged)
        }.onFailure { DesktopTrackLog.log("could not tag '${song.title}': ${it.message}") }
    }

    /** A track's lyrics as LRC: [plain] for every player, [wordTimed] (word stamps) for this app only. */
    internal class EmbeddedLyrics(val plain: String, val wordTimed: String?)

    /**
     * The lyrics to write into [song]'s file, from the same lookup the player makes, so the
     * Synced lyrics switch and the ticked sources govern downloads too. Null when lyrics are off,
     * none were found, or the lookup failed: a download never fails over its lyrics.
     */
    // ponytail: looked up after the transfer, not alongside it; a track the player already showed
    // is a cache hit, a cold one adds up to LYRICS_LOOKUP_MS. Start it with the transfer if that bites.
    private suspend fun lyricsFor(song: Song, extension: String): EmbeddedLyrics? {
        if (extension !in TAGGABLE) return null
        val found = try {
            withTimeoutOrNull(LYRICS_LOOKUP_MS) { DesktopLyricsClient.lookup(song).getOrNull() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DesktopTrackLog.log("no lyrics for '${song.title}': ${failure.message}")
            null
        } ?: return null
        return embeddable(found.lines)
    }

    /**
     * [lines] as the two LRC forms the taggers take, or null when there is nothing worth writing:
     * no words at all (an instrumental comes back as blank stamped lines) or a response so large it
     * can only be malformed.
     */
    internal fun embeddable(lines: List<LyricLine>): EmbeddedLyrics? {
        if (lines.none { it.text.isNotBlank() }) return null
        val plain = lines.toLrc().takeIf { it.isNotBlank() && it.length <= MAX_LRC_CHARS } ?: return null
        val wordTimed = lines.takeIf { it.any(LyricLine::isWordSynced) }
            ?.toEnhancedLrc()
            ?.takeIf { it.isNotBlank() && it.length <= MAX_LRC_CHARS * 2 }
        return EmbeddedLyrics(plain, wordTimed)
    }

    /** The track's artwork at up to [COVER_PX] square, as JPEG or PNG bytes; null when there is none. */
    private fun coverFor(song: Song): ByteArray? {
        val url = song.artworkAt(COVER_PX) ?: return null
        val request = okhttp3.Request.Builder().url(url).header("User-Agent", DOWNLOAD_USER_AGENT).build()
        return runCatching {
            DesktopDownloadHttp.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body.bytes().takeIf { isPng(it) || isJpeg(it) }
            }
        }.getOrNull()
    }

    private fun isPng(bytes: ByteArray) =
        bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte()

    private fun isJpeg(bytes: ByteArray) = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()

    /**
     * Fetches [url] into [file] a bounded range at a time, appending to what an earlier attempt left.
     *
     * One open-ended request for the whole file is what YouTube's servers cut off part-way — the
     * "Connection reset" a download used to end on, often close to the end. The player has always
     * read in bounded windows for the same reason ([DesktopRangeStream]); downloads now do too, and
     * a range that drops is asked for again from where it stopped rather than failing the track. A
     * server that ignores Range and sends the whole file is simply read to the end.
     *
     * Some sources answer every range with less than they promised and close the line. A short
     * answer that still moved the file on is taken as it is and the next range asked for at once; only
     * one that brought nothing waits and counts as a failure, and the last of those tries the rest of
     * the file as a single open-ended request, which such a server may finish where it would not
     * finish a bounded one.
     */
    internal suspend fun fetchInChunks(
        url: String,
        headers: Map<String, String>,
        file: Path,
        onProgress: (downloaded: Long, total: Long?) -> Unit,
    ) {
        var downloaded = if (Files.isRegularFile(file)) Files.size(file) else 0L
        var total: Long? = null
        var failures = 0
        var openEnded = false
        onProgress(downloaded, total)
        while (total?.let { downloaded < it } ?: true) {
            currentCoroutineContext().ensureActive()
            val request = DesktopDownloadHttp.request(
                url,
                DOWNLOAD_USER_AGENT,
                headers,
                rangeFrom = downloaded,
                rangeTo = if (openEnded) null else downloaded + DOWNLOAD_CHUNK_BYTES - 1,
            )
            val before = downloaded
            val finished = try {
                DesktopDownloadHttp.client.newCall(request).execute().use { response ->
                    // Asked for a range past the end: what is on disk is the whole file.
                    if (response.code == HTTP_RANGE_NOT_SATISFIABLE && downloaded > 0L) return@use true
                    check(response.isSuccessful) { "Download failed (HTTP ${response.code})" }
                    val partial = response.code == HTTP_PARTIAL
                    if (!partial) {
                        // The whole file, from the start: whatever was kept is replaced.
                        downloaded = 0L
                        total = response.body.contentLength().takeIf { it > 0L }
                    } else {
                        total = response.header("Content-Range")
                            ?.substringAfterLast('/')
                            ?.toLongOrNull()
                            ?.takeIf { it > 0L }
                            ?: total
                    }
                    Files.newOutputStream(
                        file,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE,
                        if (partial) StandardOpenOption.APPEND else StandardOpenOption.TRUNCATE_EXISTING,
                    ).use { output ->
                        response.body.byteStream().use { input ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                output.write(buffer, 0, read)
                                downloaded += read
                                onProgress(downloaded, total)
                            }
                        }
                    }
                    // A whole-file or open-ended answer is read to its end; a range that came back
                    // empty means the server has nothing past here.
                    !partial || openEnded || downloaded == before
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (dropped: java.io.IOException) {
                // What arrived before the drop is on disk; the next request starts after it.
                if (downloaded > before) {
                    failures = 0
                    false
                } else {
                    failures++
                    if (failures > DOWNLOAD_RANGE_RETRIES) {
                        if (openEnded) {
                            DesktopTrackLog.log(
                                "download stopped at $downloaded of ${total ?: "?"} from " +
                                    "${runCatching { URI(url).host }.getOrNull()}: ${dropped.message}",
                            )
                            throw dropped
                        }
                        openEnded = true
                        failures = 0
                    }
                    DesktopTrackLog.log("download range dropped at $downloaded (${dropped.message}); asking again")
                    kotlinx.coroutines.delay(DOWNLOAD_RETRY_DELAY_MS * failures.coerceAtLeast(1))
                    false
                }
            }
            if (finished) break
        }
    }

    fun cancel(videoId: String) {
        activeJobs[videoId]?.cancel(CancellationException("Download cancelled"))
    }

    /**
     * The file saved for [song], or null when the record has outlived it.
     *
     * A download record is a claim about a folder this app does not own: the listener is expected
     * to manage it with a file manager, so an entry can name a file that has since been moved or
     * deleted. Android checks before it answers for the same reason — without it the player is
     * handed a path that is simply not there and the track refuses to play, saying only "could not
     * open stream".
     */
    fun savedFile(song: Song): Path? {
        val path = song.localPath?.let { runCatching { Path.of(it) }.getOrNull() }
            ?: song.localUri?.takeIf { it.startsWith("file:") }
                ?.let { runCatching { Path.of(URI(it)) }.getOrNull() }
            ?: return null
        return path.takeIf { Files.isRegularFile(it) && runCatching { Files.size(it) > 0 }.getOrDefault(false) }
    }

    /** Whether [song] is really on this computer, rather than merely recorded as being. */
    fun isSaved(song: Song): Boolean = savedFile(song) != null

    /**
     * The records that still name a file, with the rest dropped.
     *
     * A claim that has just been shown to be false is not worth keeping to be shown false again on
     * the next play.
     */
    fun verified(downloads: List<Song>): List<Song> = downloads.filter(::isSaved)

    /** Deletes the file saved for [song], and the album or playlist folders it leaves empty. Returns whether there was one to delete. */
    fun delete(song: Song): Boolean {
        val file = savedFile(song) ?: return false
        val deleted = runCatching { Files.deleteIfExists(file) }
            .onFailure { DesktopTrackLog.log("could not delete the download of '${song.title}': ${it.message}") }
            .getOrDefault(false)
        if (deleted) removeEmptyFolders(file.parent, directory)
        return deleted
    }

    /** Removes [from] and its parents while they are empty and inside [root], which itself stays. */
    internal fun removeEmptyFolders(from: Path?, root: Path) {
        val top = root.toAbsolutePath().normalize()
        var folder = from?.toAbsolutePath()?.normalize()
        // A folder with anything left in it refuses to go, which ends the walk.
        while (folder != null && folder != top && folder.startsWith(top)) {
            if (!runCatching { Files.deleteIfExists(folder) }.getOrDefault(false)) break
            folder = folder.parent
        }
    }

    private fun DesktopStreamFormat.fileExtension(): String {
        val codec = codec.orEmpty().substringAfterLast('/').substringBefore(';').lowercase()
        return when (codec) {
            "flac" -> "flac"
            "wav", "wave" -> "wav"
            "alac" -> "m4a"
            "aac" -> "m4a"
            "mp3" -> "mp3"
            "ogg", "opus" -> "ogg"
            "webm" -> "webm"
            else -> "m4a"
        }
    }

    private const val HTTP_PARTIAL = 206
    private val TAGGABLE = setOf("m4a", "webm", "flac")

    /** The phone's cap for embedded covers. */
    private const val COVER_PX = 1000
    private const val LYRICS_LOOKUP_MS = 15_000L
    /** The phone's LyricsTag cap: far above any real song's LRC, a guard against a malformed answer. */
    private const val MAX_LRC_CHARS = 64_000
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416

    /** Bounded like the player's reads, a little larger: well inside what Google serves in one go. */
    private const val DOWNLOAD_CHUNK_BYTES = 2L * 1024 * 1024

    /** How many times one range may drop with nothing gained before the track is given up. */
    private const val DOWNLOAD_RANGE_RETRIES = 3
    private const val DOWNLOAD_RETRY_DELAY_MS = 750L
    private const val DOWNLOAD_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    /** Folder and file name caps, kept well apart so a full path stays near Windows' 260 characters. */
    private const val MAX_FOLDER_CHARS = 64
    private const val MAX_STEM_CHARS = 160
    private val WINDOWS_DEVICE_NAME = Regex("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?")
    private val ILLEGAL_FILENAME = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")
}
