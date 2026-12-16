package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import com.music.bitchord.data.sha1
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSCachesDirectory
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.dataWithBytes
import platform.Foundation.writeToFile

/**
 * Music on this iPhone: audio files in the app's Documents/Music folder, which
 * the Files app and Finder show (UIFileSharingEnabled). Tags and covers are
 * read by librempeg ([IosDecoder]): MP4 atoms, ID3, Vorbis comments and FLAC
 * pictures alike, the file name standing in when there are none. Documents holds only
 * this folder, and only Documents is shared: nothing else of the app's is
 * visible in the Files app, which is why nothing else may be written there.
 */
/** Folders picked outside the app, from Swift (FolderAccess): security-scoped, opened for reading. */
interface IosFolderAccess {
    /** Shows the folder picker; the chosen folder's path, or null when cancelled. Main thread. */
    fun pick(onResult: (String?) -> Unit)
    /** Every folder picked so far, resolved and opened for reading. Any thread (it can be slow). */
    fun folders(): List<String>
    fun remove(path: String)
}

@OptIn(ExperimentalForeignApi::class)
object IosLocalMusic {
    private val files get() = NSFileManager.defaultManager
    /** What native/ffmpeg/build-ios.sh's demuxers read. */
    private val extensions = setOf(
        "m4a", "mp4", "aac", "mp3", "flac", "alac", "wav", "w64", "aif", "aiff", "caf",
        "ogg", "oga", "opus", "webm", "mka", "ape", "wv", "ac3", "eac3", "ec3", "ac4", "dts",
    )

    /** Documents/Music, made on first use so it shows in the Files app ready to fill. */
    val folder: String by lazy {
        val documents = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).first() as String
        "$documents/Music".also { files.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null) }
    }

    private var access: IosFolderAccess? = null
    private val _folders = MutableStateFlow<List<String>>(emptyList())
    /** Picked folders, beside Documents/Music. */
    val folders: StateFlow<List<String>> = _folders.asStateFlow()

    /** Swift calls this once at launch. */
    fun install(access: IosFolderAccess) {
        this.access = access
        // Resolving the bookmarks can take a while (a drive, iCloud): off the main thread, at launch.
        foldersRead = scope.launch { _folders.value = withContext(Dispatchers.IO) { access.folders() } }
    }

    /** The launch read of the folders; a scan waits for it. */
    private var foldersRead: Job? = null

    /** The picker; a chosen folder is scanned at once. */
    fun addFolder(onAdded: () -> Unit) {
        access?.pick { path ->
            if (path != null) {
                // A launch read still under way would bring back the list from before this change.
                foldersRead?.cancel()
                scope.launch {
                    folderEdits.withLock { _folders.value = withContext(Dispatchers.IO) { access?.folders().orEmpty() } }
                    onAdded()
                }
            }
        }
    }

    /** Off the main thread, as every read of the folders (resolving bookmarks can be slow). */
    fun removeFolder(path: String) {
        // Its songs leave the queue too (the playing one finishes), but not those another picked
        // folder still holds (it was inside one, or held one).
        val others = _folders.value.filterNot { it == path }
        IosPlayback.removeQueued { song ->
            val file = song.localPath ?: return@removeQueued false
            file.startsWith("$path/") && others.none { file.startsWith("$it/") }
        }
        foldersRead?.cancel()
        _folders.value = _folders.value.filterNot { it == path }
        scope.launch {
            folderEdits.withLock {
                _folders.value = withContext(Dispatchers.IO) {
                    access?.remove(path)
                    access?.folders() ?: _folders.value
                }
            }
        }
    }

    /** One add or remove at a time, in the order asked: a later one's list is the one that stays. */
    private val folderEdits = Mutex()

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()
    private var scanned = false
    private val scope = MainScope()
    private var scanJob: Job? = null
    private val scanLock = Mutex()

    /** Tags already read, by path and modification time: a rescan reads only new or changed files. */
    private val known = HashMap<String, Pair<Double, Song>>()

    /** The first look, once per launch (in the model's own scope: leaving Library doesn't stop it). */
    fun scanOnce() {
        if (!scanned && scanJob?.isActive != true) scan()
    }

    /** Looks again; results appear as they are read, a few at a time. */
    fun scan() {
        scanJob?.cancel()
        scanJob = scope.launch {
            foldersRead?.join()
            // Documents/Music under "Music", each picked folder under its full path: the id's key, so
            // two folders with the same name never give two songs one id.
            val roots = listOf(folder to "Music") + _folders.value.filterNot { it.startsWith("unavailable:") }.map { it to "picked:$it" }
            // One scan at a time: a cancelled one finishes its batch before the next reads the tag cache.
            scanLock.withLock {
                val found = ArrayList<Song>()
                for ((root, key) in roots) {
                    val names = withContext(Dispatchers.IO) { audioUnder(root) }
                    for (batch in names.chunked(16)) {
                        found += withContext(Dispatchers.IO) {
                            batch.map { ensureActive(); song(root, key, it) }
                        }
                        _songs.value = found.distinctBy { it.localPath }.distinctBy { it.videoId }
                    }
                }
                // The app's own Music folder picked as a folder too: one copy of each file.
                _songs.value = found.distinctBy { it.localPath }.distinctBy { it.videoId }
                withContext(Dispatchers.IO) { pruneArtwork(found) }
                scanned = true // only a scan that finished counts
            }
        }
    }

    /** Audio files under [root], walked lazily, hidden ones (Finder's "._" forks) left out. */
    private fun audioUnder(root: String): List<String> {
        val walker = files.enumeratorAtPath(root) ?: return emptyList()
        val names = ArrayList<String>()
        while (true) {
            val name = walker.nextObject() as? String ?: break
            if (name.split('/').any { it.startsWith(".") }) continue
            if (name.substringAfterLast('.').lowercase() in extensions) names += name
        }
        return names.sorted()
    }

    /** Where embedded pictures are written out, so the image loader and the lock screen can read them. */
    private val artDir: String by lazy {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String
        "$caches/local-art".also { files.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null) }
    }

    /** The file's embedded picture as a file:// URL, or null (the placeholder) when it has none. */
    private fun artwork(id: String, modified: Double, decoder: IosDecoder?): String? {
        // Named for the file's id and modification time: a retagged file gets its new cover.
        val path = "$artDir/${id.removePrefix("local:")}-${modified.toLong()}.img"
        if (!files.fileExistsAtPath(path)) {
            val bytes = decoder?.artwork() ?: return null
            val data = bytes.usePinned { NSData.dataWithBytes(it.addressOf(0), bytes.size.toULong()) }
            if (!data.writeToFile(path, atomically = true)) return null
        }
        return NSURL.fileURLWithPath(path).absoluteString
    }

    /** [relative] is the path under [root]; the id hashes "[key]/[relative]", so it stays when the container moves. */
    private fun song(root: String, key: String, relative: String): Song {
        val path = "$root/$relative"
        val modified = (files.attributesOfItemAtPath(path, error = null)?.get(NSFileModificationDate) as? NSDate)?.timeIntervalSince1970 ?: 0.0
        // A cached read is used only while its cover (if it had one) is still there: pruning may
        // have taken it while the song was out of view (a folder removed and added back).
        known[path]?.takeIf { (at, song) ->
            at == modified && song.thumbnailUrl.let { url -> url == null || NSURL.URLWithString(url)?.path?.let(files::fileExistsAtPath) == true }
        }?.let { return it.second }
        return read(path, key, relative, modified).also { known[path] = modified to it }
    }

    /** Covers no song of the last full scan points at any more (a removed folder, a retagged file). */
    private fun pruneArtwork(songs: List<Song>) {
        // The queue's covers too: the playing song from a removed folder keeps its cover till it ends.
        val used = (songs + IosPlayback.state.value.queue).mapNotNull { it.thumbnailUrl?.substringAfterLast('/') }.toSet()
        (files.contentsOfDirectoryAtPath(artDir, error = null) ?: emptyList<Any>()).map { it as String }
            .filter { it !in used }
            .forEach { files.removeItemAtPath("$artDir/$it", error = null) }
    }

    private fun read(path: String, key: String, relative: String, modified: Double): Song {
        // A file librempeg cannot open is still listed, by name; playing it says why it won't.
        val decoder = IosDecoder.open(path).getOrNull()
        try {
            fun tag(key: String) = decoder?.tag(key)?.trim()?.takeIf { it.isNotEmpty() }
            val seconds = decoder?.durationSeconds?.takeIf { it > 0 }?.toInt()
            val id = "local:" + sha1("$key/$relative".encodeToByteArray()).take(8).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            return Song(
                videoId = id,
                title = tag("title") ?: path.substringAfterLast('/').substringBeforeLast('.'),
                artist = tag("artist") ?: tag("album_artist") ?: "",
                thumbnailUrl = artwork(id, modified, decoder),
                durationText = seconds?.let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" },
                albumName = tag("album"),
                localPath = path,
            )
        } finally {
            decoder?.close()
        }
    }
}
