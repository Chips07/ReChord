package com.music.bitchord.ios

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.model.Song
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import platform.Foundation.NSURLErrorCallIsActive
import platform.Foundation.NSURLErrorCannotConnectToHost
import platform.Foundation.NSURLErrorCannotFindHost
import platform.Foundation.NSURLErrorDNSLookupFailed
import platform.Foundation.NSURLErrorDataNotAllowed
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorInternationalRoamingOff
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSURLErrorNotConnectedToInternet
import platform.Foundation.NSURLErrorTimedOut
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSFileSize
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.Network.nw_path_get_status
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_get_main_queue

/** iOS's background-task budget, from Swift: a download keeps running for a while after the app leaves the screen. */
interface IosBackgroundTasks {
    /**
     * A task id to hand back to [end]. When iOS's time runs out it calls [onExpired] (on the main
     * thread) and ends the task itself.
     */
    fun begin(name: String, onExpired: () -> Unit): Long
    fun end(id: Long)
}

/**
 * The ids that may name a file (a cache or download path, a prefix delete): YouTube's video ids
 * and the like. Anything else (a path separator, "..", a local file's "local:" id) never does.
 */
internal fun isFileSafeId(id: String): Boolean = FILE_SAFE_ID.matches(id)

private val FILE_SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

/**
 * One download in the index: a small versioned record, not the whole Song, so
 * a change to the Song model can't make the list unreadable. [file] is its name
 * in downloads/ (a source's copy is `<id>.src.<ext>`, so a rebuild can tell);
 * [bytes] is its size when written. [rebuilt] marks a record made from a file
 * alone (title = id), which any real record replaces; [removed] is a removal
 * kept in the side index while the main one can't be read.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class Entry(
    @EncodeDefault val v: Int = 1,
    val id: String,
    val title: String,
    val artist: String = "",
    val thumbnailUrl: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val durationText: String? = null,
    val ext: String,
    val source: Boolean = false,
    val file: String? = null,
    val bytes: Long = 0,
    val rebuilt: Boolean = false,
    val removed: Boolean = false,
) {
    val fileName get() = file ?: "$id.$ext"

    fun song() = Song(
        videoId = id, title = title, artist = artist, thumbnailUrl = thumbnailUrl,
        durationText = durationText, albumId = albumId, albumName = albumName,
    )
}

/**
 * A download asked for and not yet done. [tries] counts real errors; [kills]
 * counts launches that found it still [inFlight] (the app was ended mid-run,
 * which iOS does to suspended apps too), so a download that brings the app down
 * stops after [MAX_KILLS] without ordinary terminations using up its tries.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class Pending(
    @EncodeDefault val v: Int = 1,
    val id: String,
    val title: String,
    val artist: String = "",
    val thumbnailUrl: String? = null,
    val albumId: String? = null,
    val albumName: String? = null,
    val durationText: String? = null,
    val tries: Int = 0,
    val kills: Int = 0,
    /** Times it waited for the network in a row; past [IosDownloads.MAX_WAITS] a wait counts as a try. */
    val waits: Int = 0,
    val inFlight: Boolean = false,
) {
    val song get() = Song(
        videoId = id, title = title, artist = artist, thumbnailUrl = thumbnailUrl,
        durationText = durationText, albumId = albumId, albumName = albumName,
    )

    companion object {
        fun of(song: Song) = Pending(
            id = song.videoId, title = song.title, artist = song.artist, thumbnailUrl = song.thumbnailUrl,
            albumId = song.albumId, albumName = song.albumName, durationText = song.durationText,
        )
    }
}

/**
 * A playlist whose songs were downloaded: its name, cover and song order, so the Downloads page
 * can show it. The songs and their files stay the index's own; one song may be in several.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class DownloadedPlaylist(
    @EncodeDefault val v: Int = 1,
    val id: String,
    val title: String,
    val thumbnailUrl: String? = null,
    val songIds: List<String>,
)

/** One playlist, whichever way it was opened: YouTube Music puts "VL" before a playlist's id to browse it. */
internal fun playlistKey(browseId: String): String = browseId.removePrefix("VL")

/** [playlist]'s songs that are downloaded, in the playlist's order. */
internal fun downloadedSongsOf(playlist: DownloadedPlaylist, downloads: List<Song>): List<Song> {
    val byId = downloads.associateBy { it.videoId }
    return playlist.songIds.mapNotNull(byId::get)
}

/** The playlists with at least one of [ids]. */
internal fun List<DownloadedPlaylist>.withAnyOf(ids: Set<String>): List<DownloadedPlaylist> =
    filter { playlist -> playlist.songIds.any { it in ids } }

/** The list with [playlist] in it: over its older record, in the same place, or first when new. */
internal fun List<DownloadedPlaylist>.keeping(playlist: DownloadedPlaylist): List<DownloadedPlaylist> =
    if (none { it.id == playlist.id }) listOf(playlist) + this else map { if (it.id == playlist.id) playlist else it }

/** The first pending format, a whole Song; read once and converted. */
@Serializable
private data class PendingV0(val song: Song, val tries: Int = 0)

/** What launch read from disk. */
private class IndexRead(
    val entries: List<Entry>,
    val mainReadable: Boolean,
    val sideReadable: Boolean,
    val sideExists: Boolean,
)

/**
 * Songs kept for offline play, in Application Support/downloads (not Caches,
 * which iOS may purge; excluded from iCloud backup, since it can be fetched
 * again). A download is the track as playback would fetch it, a source's copy
 * first, copied out of the played-tracks cache to a temporary name and moved
 * into place. State lives on Main; every file operation runs on IO.
 *
 * index.json is never written over unless it was read. While it can't be, the
 * downloads added or removed meanwhile (never rebuilt placeholders) go to
 * index.side.json, which is merged in, then deleted only after the merged
 * index is saved. A side index that can't be read is kept (with a .bad copy)
 * and not written over either.
 */
@OptIn(ExperimentalForeignApi::class)
object IosDownloads {
    private val files get() = NSFileManager.defaultManager
    private val scope = MainScope()
    private val json = Json { ignoreUnknownKeys = true }
    private val io = Mutex() // index and pending writes, one at a time, in order

    private val dir: String by lazy {
        val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
        "$support/downloads".also { path ->
            files.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)
            NSURL.fileURLWithPath(path).setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
        }
    }
    private val indexPath get() = "$dir/index.json"
    private val sidePath get() = "$dir/index.side.json"
    private val pendingPath get() = "$dir/pending.json"
    /** Named as an index, which [readIndex] skips: any other name there is taken for a song's file. */
    private val playlistsPath get() = "$dir/index.playlists.json"

    private val entries = MutableStateFlow<List<Entry>>(emptyList())
    private var mainReadable = false
    private var sideReadable = true
    /** Ids added or removed while index.json couldn't be read: the side index's content. */
    private val changedWhileUnreadable = mutableSetOf<String>()
    private val removedWhileUnreadable = mutableSetOf<String>()

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    /** Downloaded songs, newest first. */
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    /** [id]'s downloaded file size in bytes (0 when unknown); read alongside [songs]. */
    fun bytesOf(id: String): Long = entries.value.firstOrNull { it.id == id }?.bytes ?: 0L

    private val _playlists = MutableStateFlow<List<DownloadedPlaylist>>(emptyList())
    /** Playlists downloaded from their page, newest first; one may have no song on the phone (yet). */
    internal val playlists: StateFlow<List<DownloadedPlaylist>> = _playlists.asStateFlow()

    private val _busy = MutableStateFlow(emptySet<String>())
    /** Video ids being downloaded now. */
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    private val _failed = MutableStateFlow(emptySet<String>())
    /** Video ids whose download gave up; the menu offers Download again. */
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    private val pending = MutableStateFlow<List<Pending>>(emptyList())
    /** iOS's background time, from [install]; tests give a fake one. */
    internal var tasks: IosBackgroundTasks? = null
    /** Until the files are read at launch, nothing is written over them. */
    private var installed = false
    private val removedBeforeInstall = mutableSetOf<String>()

    /**
     * Swift calls this once at launch: the index is read (and rebuilt from the files where it
     * lacks them), then downloads left unfinished start again, now and each time the app
     * comes back to the foreground.
     */
    fun install(backgroundTasks: IosBackgroundTasks) {
        tasks = backgroundTasks
        watchNetwork()
        scope.launch {
            val read = withContext(Dispatchers.IO) { readIndex() }
            val playlistsOnDisk = withContext(Dispatchers.IO) { readPlaylists() }
            _playlists.update { kept -> kept + playlistsOnDisk.filterNot { p -> kept.any { it.id == p.id } } }
            mainReadable = read.mainReadable
            sideReadable = read.sideReadable
            // Merged, not replaced: a download finished or removed before this read stays as it is.
            val mine = entries.value.associateBy { it.id }
            publish(mine.values.toList() + read.entries.filterNot { it.id in mine || it.id in removedBeforeInstall })
            // A download still marked in flight was ended mid-run (a kill, a crash, iOS reclaiming
            // a suspended app): counted as such, not as an error.
            val fromDisk = withContext(Dispatchers.IO) { readPending() }.map { p ->
                if (p.inFlight) p.copy(inFlight = false, kills = p.kills + 1) else p
            }
            val gaveUp = fromDisk.filter { it.kills >= MAX_KILLS }.map { it.id }
            _failed.update { it + gaveUp }
            pending.value = pending.value + fromDisk.filterNot { p ->
                p.id in gaveUp || pending.value.any { it.id == p.id } || p.id in removedBeforeInstall || fileFor(p.id) != null
            }
            installed = true
            saveIndex(afterSave = if (mainReadable && read.sideExists) ::dropSideAfterMerge else null)
            savePending()
            dropEmptyPlaylists()
            savePlaylists()
            resumePending()
        }
        NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue,
        ) { _ -> onForeground() }
    }

    /** Back in front: background time is there again, and what waited goes on. */
    internal fun onForeground() {
        pausedForBackground = false
        resumePending()
    }

    /** The side index, merged and saved: gone (a corrupt one keeps its .bad copy). */
    private fun dropSideAfterMerge() {
        files.removeItemAtPath(sidePath, error = null)
        sideReadable = true
    }

    /** The downloaded file for [id], from the name its entry records. */
    fun fileFor(id: String): String? = entries.value.firstOrNull { it.id == id }?.let { "$dir/${it.fileName}" }

    /** Whether [id]'s download is a source's copy (it may fall back to YouTube's if it won't decode). */
    fun isSourceCopy(id: String): Boolean = entries.value.any { it.id == id && it.source }

    fun download(song: Song) {
        if (!isFileSafeId(song.videoId)) return
        if (song.videoId in _busy.value || fileFor(song.videoId) != null) return
        _failed.update { it - song.videoId }
        if (pending.value.none { it.id == song.videoId }) {
            pending.update { it + Pending.of(song) }
            savePending()
        }
        start(song)
    }

    /** Remembers a playlist whose [songs] are downloaded or being downloaded, for the Downloads page. */
    fun keepPlaylist(browseId: String, title: String, thumbnailUrl: String?, songs: List<Song>) {
        val ids = songs.map { it.videoId }.filter(::isFileSafeId).distinct()
        if (ids.isEmpty()) return
        val kept = _playlists.value.keeping(DownloadedPlaylist(id = playlistKey(browseId), title = title, thumbnailUrl = thumbnailUrl, songIds = ids))
        if (kept == _playlists.value) return
        _playlists.value = kept
        savePlaylists()
    }

    /** A playlist goes with its last song; never while the index is unread, when its songs only seem gone. */
    private fun dropEmptyPlaylists() {
        if (!installed || !mainReadable) return
        val left = _playlists.value.withAnyOf(entries.value.mapTo(HashSet()) { it.id } + pending.value.map { it.id })
        if (left == _playlists.value) return
        _playlists.value = left
        savePlaylists()
    }

    private fun resumePending() {
        // Offline (a flight): nothing to try; the network monitor resumes them when it is back.
        if (!online) return
        pending.value.forEach { if (it.id !in _busy.value) start(it.song) }
    }

    /** Whether iOS has a usable network path, from Network's path monitor (main queue). */
    private var online = true

    /** The same, for other parts of the app (AutoPlay's retries); tests may say otherwise. */
    internal val isOnline: Boolean get() = onlineForTests ?: online
    internal var onlineForTests: Boolean? = null
    /** Kept so the monitor lives as long as the downloads do. */
    private var monitor: Any? = null

    /** Watches the network: a download that waited for it goes on when it is back. */
    private fun watchNetwork() {
        val m = nw_path_monitor_create() ?: return
        nw_path_monitor_set_queue(m, dispatch_get_main_queue())
        nw_path_monitor_set_update_handler(m) { path ->
            val now = nw_path_get_status(path) == nw_path_status_satisfied
            val back = now && !online
            online = now
            if (back && installed) resumePending()
            if (back) IosPlayback.networkBack()
        }
        nw_path_monitor_start(m)
        monitor = m
    }

    /**
     * A failure that says nothing about the song: no network path, or the request could not reach
     * the server (no connection, lost, timed out, no host). A full disk, a TLS refusal or any
     * other error is not one: those count as tries, and end.
     */
    private fun isConnectionFailure(e: Throwable): Boolean =
        !online || generateSequence(e) { it.cause }.any { cause ->
            cause is HttpRequestTimeoutException || cause is ConnectTimeoutException || cause is SocketTimeoutException ||
                (cause is DarwinHttpRequestException && cause.origin.domain == NSURLErrorDomain && cause.origin.code in CONNECTIVITY_CODES)
        }

    /** NSURLError codes that mean the network, not the server or the file. */
    private val CONNECTIVITY_CODES = setOf(
        NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost, NSURLErrorTimedOut,
        NSURLErrorCannotFindHost, NSURLErrorCannotConnectToHost, NSURLErrorDNSLookupFailed,
        NSURLErrorInternationalRoamingOff, NSURLErrorDataNotAllowed, NSURLErrorCallIsActive,
    )

    /** Whether the app is in front and active; tests, which have no app, say so themselves. */
    internal var isAppActive: () -> Boolean = { UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive }

    /** [action] now if the app is in front, else once it is. */
    private fun whenActive(action: () -> Unit) {
        if (isAppActive()) return action()
        var token: NSObjectProtocol? = null
        token = NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationDidBecomeActiveNotification, null, NSOperationQueue.mainQueue,
        ) { _ ->
            token?.let(NSNotificationCenter.defaultCenter::removeObserver)
            token = null
            action()
        }
    }

    private fun updatePending(id: String, change: (Pending) -> Pending?) {
        pending.update { list -> list.mapNotNull { if (it.id == id) change(it) else it } }
    }

    /**
     * At most this many downloads run at once; the rest wait their turn (busy, but not yet
     * pinned or holding background time). "Download all" on a long playlist must not start
     * them all together: parallel resolves trip rate limits, and every pinned copy doubles disk use.
     */
    internal const val MAX_PARALLEL = 2
    private val slots = Semaphore(MAX_PARALLEL)
    private val jobs = mutableMapOf<String, Job>()

    /** Tests stand in for the fetch a download copies from. */
    internal var fetchForTests: (suspend (Song) -> String)? = null

    /** Tests: runs between a run's copy and putting it in place, a step a Stop can't cancel. */
    internal var copyHookForTests: (suspend () -> Unit)? = null

    private fun start(song: Song) {
        val id = song.videoId
        if (id in _busy.value) return
        if (fileFor(id) != null) {
            // Already downloaded (it finished before the pending list was read): nothing to do.
            updatePending(id) { null }
            savePending()
            return
        }
        _busy.update { it + id }
        jobs[id] = scope.launch {
            val me = coroutineContext[Job]
            try {
                slots.withPermit {
                    // Background time ran out: the place freed by a stopped download is not taken
                    // (it would start with no time left). This one stays pending for the return to the app.
                    if (!pausedForBackground) run(song, me)
                }
            } finally {
                // Stopped while still waiting its turn: not busy any more. A run that ended
                // already did this, and may have started the track again (a newer job).
                if (jobs[id] === me) {
                    jobs.remove(id)
                    _busy.update { it - id }
                }
            }
        }
    }

    /**
     * Stops these downloads, queued or running, and forgets them: they are not tried again. A
     * download already copying its file into place finishes (the copy is one step).
     */
    fun stop(ids: Collection<String>) {
        ids.forEach { id ->
            updatePending(id) { null }
            jobs.remove(id)?.cancel()
            _busy.update { it - id }
        }
        savePending()
    }

    /** Set when background time runs out; cleared when the app comes back to the front. */
    private var pausedForBackground = false

    private suspend fun run(song: Song, me: Job?) {
        val id = song.videoId
        coroutineScope {
            var pinned = false
            updatePending(id) { it.copy(inFlight = true) }
            savePending()
            val job = coroutineContext[Job]
            var expired = false
            // Out of background time: the download is stopped (not counted as a try) and starts
            // again once the app is back in front.
            val task = tasks?.begin("download $id") {
                expired = true
                pausedForBackground = true
                job?.cancel()
            }
            var done = false
            var errored = false
            var waits = false
            var offline = false
            try {
                // Pinned: neither a trim, a clear nor a skip (fetch pruning) takes it mid-download.
                IosPlayback.pin(id)
                pinned = true
                val cached = fetchForTests?.invoke(song) ?: IosPlayback.fileFor(song)
                val source = ".src." in cached
                val ext = cached.substringAfterLast('.', "m4a")
                val name = if (source) "$id.src.$ext" else "$id.$ext"
                val dest = "$dir/$name"
                // The copy and its index entry are one step: an expiry (a cancel) during the copy
                // must not leave the file in place without its entry.
                withContext(NonCancellable) {
                // A temporary name of this run's own (a stopped run still copying and a new one may
                // overlap), put in place whole: a half copy is never taken for a download.
                val tmp = "$dest.${platform.Foundation.NSUUID().UUIDString}.part"
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        check(files.copyItemAtPath(cached, toPath = tmp, error = null)) { "could not copy the file" }
                        sizeOf(tmp)
                    }
                    copyHookForTests?.invoke()
                    // Back on the main thread, in turn with every other run: one that a newer run for the
                    // id replaced leaves the files and the index to it.
                    if (jobs[id].let { it != null && it !== me }) {
                        done = true
                        return@withContext
                    }
                    // Atomic on the one volume: the file in place is the old copy or the new, never neither.
                    check(platform.posix.rename(tmp, dest) == 0) { "could not move the file into place" }
                    // A copy under another name (a source's .webm, YouTube's .m4a) would be left unlisted.
                    entries.value.firstOrNull { it.id == id }?.fileName?.takeIf { it != name }
                        ?.let { files.removeItemAtPath("$dir/$it", error = null) }
                    val entry = Entry(
                        id = id, title = song.title, artist = song.artist, thumbnailUrl = song.thumbnailUrl,
                        albumId = song.albumId, albumName = song.albumName, durationText = song.durationText,
                        ext = ext, source = source, file = name, bytes = bytes,
                    )
                    publish(listOf(entry) + entries.value.filterNot { it.id == id })
                    if (!mainReadable) { changedWhileUnreadable += id; removedWhileUnreadable -= id }
                    saveIndex()
                    done = true
                } finally {
                    // Gone once renamed; a copy that failed, or a replaced run's, is not left behind.
                    files.removeItemAtPath(tmp, error = null)
                }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val waited = pending.value.firstOrNull { it.id == id }?.waits ?: 0
                offline = !online
                // No network at all never counts: only a network that is there and fails does.
                if (offline || (isConnectionFailure(e) && waited < MAX_WAITS)) {
                    // Offline, or the connection dropped: not the song's fault, so not a try. It
                    // goes on when the network is back (or at the next return to the app).
                    waits = true
                    TrackLog.d("IosDownloads", "download of '${song.title}' waits for the network: ${e.message}", about = id)
                } else {
                    errored = true
                    TrackLog.w("IosDownloads", "download of '${song.title}' failed: ${e.message}", about = id)
                }
            } finally {
                // Stopped, and Download again started a newer job for the id while this one finished its
                // copy: the pending entry is that job's now, not this one's to undo.
                val superseded = jobs[id].let { it != null && it !== me }
                if (!superseded) when {
                    done -> updatePending(id) { null }
                    waits -> updatePending(id) { it.copy(waits = if (offline) it.waits else it.waits + 1, inFlight = false) }
                    errored -> {
                        // A real error: counted; at the last try it gives up and says so.
                        val tries = (pending.value.firstOrNull { it.id == id }?.tries ?: 0) + 1
                        if (tries >= MAX_TRIES) {
                            updatePending(id) { null }
                            _failed.update { it + id }
                        } else {
                            updatePending(id) { it.copy(tries = tries, waits = 0, inFlight = false) }
                        }
                    }
                    else -> updatePending(id) { it.copy(inFlight = false) }
                }
                savePending()
                if (pinned) IosPlayback.unpin(id) // this run's own pin (they are counted)
                // Still this download's (Stop and Download again may have started another for the id).
                if (jobs[id] === me) {
                    jobs.remove(id)
                    _busy.update { it - id }
                }
                task?.let { tasks?.end(it) }
                if (expired && !waits) whenActive { start(song) }
            }
        }
    }

    fun remove(id: String) {
        if (!installed) removedBeforeInstall += id
        val safe = isFileSafeId(id)
        IosPlayback.releaseFile(id)
        publish(entries.value.filterNot { it.id == id })
        if (installed && !mainReadable) { removedWhileUnreadable += id; changedWhileUnreadable -= id }
        dropEmptyPlaylists()
        scope.launch {
            // Every file of that id, whatever its name (an id that can't name a file has none).
            if (safe) withContext(Dispatchers.IO) {
                (files.contentsOfDirectoryAtPath(dir, error = null) ?: emptyList<Any>()).map { it as String }
                    .filter { it.startsWith("$id.") }
                    .forEach { files.removeItemAtPath("$dir/$it", error = null) }
            }
            saveIndex()
            IosPlayback.prepareAgain()
        }
    }

    private fun publish(list: List<Entry>) {
        entries.value = list
        _songs.value = list.map(Entry::song)
    }

    private fun sizeOf(path: String): Long =
        (files.attributesOfItemAtPath(path, error = null)?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L

    private fun readList(path: String): Pair<List<JsonElement>?, Boolean> {
        val exists = files.fileExistsAtPath(path)
        if (!exists) return emptyList<JsonElement>() to false
        val text = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
        return text?.let { runCatching { json.parseToJsonElement(it) as? JsonArray }.getOrNull() } to true
    }

    /**
     * The index, entry by entry: one that won't decode is skipped, not the whole list; an
     * old-format entry (a whole Song) is converted. The side index's records replace the main
     * one's (removals included). A file on disk with no record gets a rebuilt one, if it holds
     * up; one that doesn't is renamed `.rejected` (kept, never probed again).
     */
    private fun readIndex(): IndexRead {
        val (mainList, mainExists) = readList(indexPath)
        val (sideList, sideExists) = readList(sidePath)
        val mainReadable = mainList != null
        val sideReadable = sideList != null
        if (!mainReadable) {
            TrackLog.w("IosDownloads", "the download index can't be read; it is kept, and changes go to a side index")
            if (!files.fileExistsAtPath("$indexPath.bad")) files.copyItemAtPath(indexPath, toPath = "$indexPath.bad", error = null)
        }
        if (!sideReadable) {
            TrackLog.w("IosDownloads", "the side index can't be read; it is kept and not written over")
            if (!files.fileExistsAtPath("$sidePath.bad")) files.copyItemAtPath(sidePath, toPath = "$sidePath.bad", error = null)
        }
        val merged = LinkedHashMap<String, Entry>()
        mainList.orEmpty().mapNotNull(::entryOf).forEach { merged[it.id] = it }
        sideList.orEmpty().mapNotNull(::entryOf).forEach { e ->
            // A placeholder never replaces a record: flagged, or (written by an older build) one that
            // says nothing but its id.
            val placeholder = e.rebuilt || (e.title == e.id && e.artist.isEmpty() && e.thumbnailUrl == null)
            if (e.removed) merged.remove(e.id) else if (!placeholder || e.id !in merged) merged[e.id] = e
        }
        val listed = (files.contentsOfDirectoryAtPath(dir, error = null) ?: emptyList<Any>()).map { it as String }
        // A copy cut off mid-way (a kill, a crash) before the move into place: nothing to keep.
        // Read before any download starts (they wait for this read).
        listed.filter { it.endsWith(".part") }.forEach { files.removeItemAtPath("$dir/$it", error = null) }
        val onDisk = listed
            .filter { !it.startsWith("index.") && !it.startsWith("pending.") && !it.startsWith(".") &&
                !it.endsWith(".part") && !it.endsWith(".rejected") && !it.endsWith(".bad") }
        // Records whose file is gone are dropped; an old one with no recorded name takes its file's.
        val present = merged.values.mapNotNull { e ->
            val name = if (e.file != null || e.ext.isNotEmpty()) e.fileName.takeIf { it in onDisk }
            else onDisk.firstOrNull { it.substringBefore('.') == e.id }
            name?.let {
                val ext = it.substringAfterLast('.')
                e.copy(file = it, ext = ext, source = e.source || ".src." in it || (e.ext.isEmpty() && ext !in YOUTUBE_EXTENSIONS))
            }
        }
        val known = present.map { it.id }.toSet()
        val rebuilt = onDisk.filter { it.substringBefore('.') !in known && isFileSafeId(it.substringBefore('.')) }.mapNotNull { name ->
            val path = "$dir/$name"
            if (!holdsUp(path)) {
                files.moveItemAtPath(path, toPath = "$path.rejected", error = null)
                return@mapNotNull null
            }
            val ext = name.substringAfterLast('.')
            val id = name.substringBefore('.')
            Entry(id = id, title = id, ext = ext, file = name, source = ".src." in name || ext !in YOUTUBE_EXTENSIONS, rebuilt = true, bytes = sizeOf(path))
        }
        return IndexRead(present + rebuilt, mainReadable, sideReadable, sideExists)
    }

    /**
     * Whether a file with no record looks whole: AVFoundation reads a duration from it, and its
     * size fits at least [MIN_KBPS] over that duration. A fast-start file cut short still
     * reports its full duration, so the size is what catches it (a gross cut, not a few bytes).
     */
    private fun holdsUp(path: String): Boolean {
        val decoder = IosDecoder.open(path).getOrNull() ?: return false
        val seconds = decoder.durationSeconds.also { decoder.close() }
        if (!seconds.isFinite() || seconds <= 0) return false
        return sizeOf(path) >= (seconds * MIN_KBPS * 1000 / 8).toLong()
    }

    private fun entryOf(element: JsonElement): Entry? =
        runCatching { json.decodeFromJsonElement(Entry.serializer(), element) }.getOrNull()
            ?: runCatching {
                val song = json.decodeFromJsonElement(Song.serializer(), element)
                Entry(
                    id = song.videoId, title = song.title, artist = song.artist, thumbnailUrl = song.thumbnailUrl,
                    albumId = song.albumId, albumName = song.albumName, durationText = song.durationText,
                    ext = "", // read from the file on disk
                )
            }.getOrNull()

    /** Entry by entry, as the index: one bad record is skipped, the first format converted. */
    private fun readPending(): List<Pending> {
        val text = NSString.stringWithContentsOfFile(pendingPath, NSUTF8StringEncoding, null) ?: return emptyList()
        val list = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull().orEmpty()
        return list.mapNotNull { element ->
            runCatching { json.decodeFromJsonElement(Pending.serializer(), element) }.getOrNull()
                ?: runCatching { json.decodeFromJsonElement(PendingV0.serializer(), element).let { Pending.of(it.song).copy(tries = it.tries) } }.getOrNull()
        }
    }

    /** Entry by entry, as the index; a file that can't be read at all is copied aside before it is written over. */
    private fun readPlaylists(): List<DownloadedPlaylist> {
        val (list, _) = readList(playlistsPath)
        if (list == null) {
            TrackLog.w("IosDownloads", "the downloaded playlists can't be read; the file is kept as .bad")
            if (!files.fileExistsAtPath("$playlistsPath.bad")) files.copyItemAtPath(playlistsPath, toPath = "$playlistsPath.bad", error = null)
        }
        return list.orEmpty().mapNotNull { runCatching { json.decodeFromJsonElement(DownloadedPlaylist.serializer(), it) }.getOrNull() }
    }

    private fun savePlaylists() {
        if (!installed) return
        write(playlistsPath, json.encodeToString(ListSerializer(DownloadedPlaylist.serializer()), _playlists.value), "the downloaded playlists")
    }

    private fun saveIndex(afterSave: (() -> Unit)? = null) {
        if (!installed) return
        if (mainReadable) {
            val text = json.encodeToString(ListSerializer(Entry.serializer()), entries.value)
            write(indexPath, text, "the download index", afterSave)
        } else if (sideReadable) {
            // Only what changed while index.json couldn't be read: real records and removals.
            val changed = entries.value.filter { it.id in changedWhileUnreadable && !it.rebuilt } +
                removedWhileUnreadable.map { Entry(id = it, title = it, ext = "", removed = true) }
            write(sidePath, json.encodeToString(ListSerializer(Entry.serializer()), changed), "the side index")
        } else {
            TrackLog.w("IosDownloads", "neither index can be written safely; this change is kept until the next launch")
        }
    }

    private fun savePending() {
        if (!installed) return
        write(pendingPath, json.encodeToString(ListSerializer(Pending.serializer()), pending.value), "the pending downloads")
    }

    /** Writes [text] whole and atomically on IO, after any write already queued; [afterSave] runs once it is saved. */
    private fun write(path: String, text: String, what: String, afterSave: (() -> Unit)? = null) {
        scope.launch {
            io.withLock {
                val saved = withContext(Dispatchers.IO) {
                    @Suppress("CAST_NEVER_SUCCEEDS")
                    (text as NSString).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
                }
                if (saved) afterSave?.invoke() else TrackLog.w("IosDownloads", "$what could not be saved")
            }
        }
    }

    private const val MAX_TRIES = 3

    /** Waits for the network in a row before one counts as a try (a network that never works). */
    const val MAX_WAITS = 20
    private const val MAX_KILLS = 10
    /** The lowest plausible bitrate for a whole file with no record: far below any stream iOS plays. */
    private const val MIN_KBPS = 32
    /** What YouTube's own copies are saved as (AAC in MP4, Opus in WebM); older builds wrote only m4a. */
    private val YOUTUBE_EXTENSIONS = setOf("m4a", "webm")
}
