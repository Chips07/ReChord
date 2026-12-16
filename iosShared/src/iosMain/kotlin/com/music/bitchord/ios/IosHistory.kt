package com.music.bitchord.ios

import com.music.bitchord.data.model.Song
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * What was played lately on this iPhone, newest first: Library's History when not signed in
 * (signed in, YouTube Music's own history is shown). Kept in the app's preferences as a small
 * record per song, not the whole Song, so a change to the model can't make it unreadable.
 */
internal object IosHistory {
    @Serializable
    private data class Played(
        val id: String,
        val title: String,
        val artist: String = "",
        val thumbnailUrl: String? = null,
        val albumId: String? = null,
        val albumName: String? = null,
        /** Kept only so older records still read; the path is never used (see [songs]). */
        val localPath: String? = null,
    ) {
        val local get() = id.startsWith("local:")
        fun song() = Song(videoId = id, title = title, artist = artist, thumbnailUrl = thumbnailUrl,
            albumId = albumId, albumName = albumName)
    }

    private const val KEY = "historyV1"
    private const val MAX = 100
    private val json = Json { ignoreUnknownKeys = true }
    private val records = MutableStateFlow(load())

    /**
     * The songs, newest first. A song from this device's files is found again by its id among
     * [IosLocalMusic.songs] (its path and cover live in the app's container, which an update or a
     * restore can move); one whose file is gone, or not scanned yet, is left out.
     */
    val songs: StateFlow<List<Song>> = combine(records, IosLocalMusic.songs) { list, local ->
        val byId = local.associateBy { it.videoId }
        list.mapNotNull { if (it.local) byId[it.id] else it.song() }
    }.stateIn(MainScope(), SharingStarted.Eagerly, emptyList())

    private fun load(): List<Played> =
        IosPrefs.string(KEY)?.let { runCatching { json.decodeFromString(ListSerializer(Played.serializer()), it) }.getOrNull() }.orEmpty()

    /** [song] started playing: to the top, once. */
    fun played(song: Song) {
        // No container paths kept: a local song's cover and file are looked up again when read.
        val local = song.videoId.startsWith("local:")
        val record = Played(song.videoId, song.title, song.artist, song.thumbnailUrl.takeUnless { local }, song.albumId, song.albumName)
        if (records.value.firstOrNull()?.id == record.id) return
        val next = (listOf(record) + records.value.filterNot { it.id == record.id }).take(MAX)
        records.value = next
        IosPrefs.putString(KEY, json.encodeToString(ListSerializer(Played.serializer()), next))
    }
}
