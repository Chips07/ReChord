package com.music.bitchord.ios

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song

/** An album, playlist or artist to open. */
data class DetailTarget(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val type: BrowseType,
)

private sealed interface DetailState {
    data object Loading : DetailState
    data class Loaded(val songs: List<Song>, val title: String, val subtitle: String, val art: String?) : DetailState
    data object Failed : DetailState
}

/**
 * An album, playlist or artist, as designed: its cover over a blurred copy of itself, the name,
 * a line of facts, Download / Play / Shuffle, and the numbered tracks.
 */
@Composable
fun IosDetailScreen(
    target: DetailTarget,
    playback: IosPlayback.State,
    padding: PaddingValues,
    open: (DetailTarget) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalIosColors.current
    var state by remember(target.browseId) { mutableStateOf<DetailState>(DetailState.Loading) }
    // Try again: one more load of the same page.
    var attempt by remember(target.browseId) { mutableStateOf(0) }
    LaunchedEffect(target.browseId, attempt) {
        state = DetailState.Loading
        state = if (target.type == BrowseType.ARTIST) {
            YtMusicRepository.artistPage(target.browseId).fold(
                { page -> DetailState.Loaded(page.songs, page.name ?: target.title, "Artist", page.thumbnailUrl ?: target.thumbnailUrl) },
                { DetailState.Failed },
            )
        } else {
            YtMusicRepository.browseSongs(target.browseId).fold(
                { page -> DetailState.Loaded(page.songs, target.title, target.subtitle, target.thumbnailUrl) },
                { DetailState.Failed },
            )
        }
    }
    val reduceBlur by IosReduce.blur.collectAsState()
    // The page takes every touch it is over, loading or failed included: none reaches the list beneath.
    Box(Modifier.fillMaxSize().background(colors.background).pointerInput(Unit) {
        awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
    }) {
        val list = rememberLazyListState()
        // The backdrop: the cover, blurred (or only dimmed with Reduce dynamic blur), fading into the page.
        val art = (state as? DetailState.Loaded)?.art ?: target.thumbnailUrl
        if (art != null && list.firstVisibleItemIndex == 0) {
            Box(Modifier.fillMaxWidth().height(460.dp)) {
                AsyncImage(
                    model = art, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().alpha(0.55f).let { if (reduceBlur) it else it.blur(60.dp) },
                )
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.background.copy(alpha = 0.35f), colors.background))))
            }
        }
        when (val s = state) {
            DetailState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = colors.on)
            DetailState.Failed -> Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (IosDownloads.isOnline) "This page couldn't load." else "You're offline. Your downloads still play.",
                    color = colors.on3, fontSize = 15.sp, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                OutlinePill(null, "Try again") { attempt++ }
            }
            is DetailState.Loaded -> LazyColumn(
                Modifier.fillMaxSize(),
                state = list,
                contentPadding = PaddingValues(top = padding.calculateTopPadding() + 60.dp, bottom = padding.calculateBottomPadding()),
            ) {
                item { DetailHeader(s, target) }
                if (s.songs.isEmpty()) {
                    item {
                        Text(
                            "No songs here yet.", color = colors.on3, fontSize = 15.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                        )
                    }
                }
                itemsIndexed(s.songs, key = { i, song -> "${song.videoId}#$i" }) { i, song ->
                    DetailTrack(song, i, s, target.type, playback, open)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = padding.calculateTopPadding() + 4.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassRoundButton(Icons.AutoMirrored.Rounded.ArrowBackIos, "Back", onClick = onBack)
            Spacer(Modifier.weight(1f))
            (state as? DetailState.Loaded)?.let { DetailMenu(it, open) }
        }
    }
}

@Composable
private fun DetailHeader(s: DetailState.Loaded, target: DetailTarget) {
    val type = target.type
    val colors = LocalIosColors.current
    val downloaded by IosDownloads.songs.collectAsState()
    val busy by IosDownloads.busy.collectAsState()
    val ids = remember(downloaded) { downloaded.mapTo(HashSet()) { it.videoId } }
    // Local files are already on the phone; only streamed tracks can be downloaded.
    val downloadable = s.songs.filter { it.localPath == null }
    val missing = downloadable.filter { it.videoId !in ids }
    val inFlight = downloadable.any { it.videoId in busy }
    // As facts() has it: what is neither an album nor an artist is a playlist.
    val isPlaylist = type != BrowseType.ALBUM && type != BrowseType.ARTIST
    val keep = { IosDownloads.keepPlaylist(target.browseId, s.title, s.art, downloadable) }
    if (isPlaylist) {
        // One downloaded before playlists were remembered is listed once its page is opened, and one
        // already listed follows the page's order and new songs.
        val playlists by IosDownloads.playlists.collectAsState()
        val listed = playlists.any { it.id == playlistKey(target.browseId) }
        val whole = downloadable.isNotEmpty() && missing.isEmpty()
        LaunchedEffect(s, listed, whole) { if (listed || whole) keep() }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AsyncImage(
            model = s.art, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(250.dp)
                .clip(if (type == BrowseType.ARTIST) CircleShape else RoundedCornerShape(14.dp))
                .background(colors.tile),
        )
        Spacer(Modifier.height(20.dp))
        Text(s.title, color = colors.on, fontSize = 26.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (s.subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(s.subtitle, color = colors.on2, fontSize = 18.sp, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        facts(s.songs, type, s.subtitle)?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = colors.on3, fontSize = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        if (s.songs.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            // At most 560pt wide: on a wide iPad Play and Shuffle stay buttons, not bars.
            Row(Modifier.widthIn(max = 560.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    downloadable.isEmpty() -> Unit
                    // Downloading (a few at a time, the rest queued): a tap stops this page's downloads.
                    inFlight -> Box(
                        Modifier.size(44.dp).glass(CircleShape)
                            .clickable(onClickLabel = "Stop downloading", role = Role.Button) {
                                IosDownloads.stop(downloadable.map { it.videoId }.filter { it in busy })
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(Modifier.size(32.dp), color = colors.on, strokeWidth = 2.dp)
                        Icon(Icons.Rounded.Stop, "Stop downloading", tint = colors.on, modifier = Modifier.size(16.dp))
                    }
                    // All downloaded: a mark, not a button (the page's "…" removes them).
                    missing.isEmpty() -> Box(Modifier.size(44.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.DownloadDone, "Downloaded", tint = colors.on, modifier = Modifier.size(22.dp))
                    }
                    else -> GlassRoundButton(Icons.Rounded.Download, "Download") {
                        if (isPlaylist) keep()
                        missing.forEach(IosDownloads::download)
                    }
                }
                PlayButton(Icons.Rounded.PlayArrow, "Play", white = true, modifier = Modifier.weight(1f)) {
                    IosPlayback.play(s.songs, 0, s.title)
                }
                PlayButton(Icons.Rounded.Shuffle, "Shuffle", white = false, modifier = Modifier.weight(1f)) {
                    IosPlayback.play(s.songs.shuffled(), 0, s.title)
                }
            }
        }
    }
}

/** "Album · 12 songs · 44 min", from what the tracks say; the kind only when the subtitle lacks it. */
private fun facts(songs: List<Song>, type: BrowseType, subtitle: String): String? {
    if (songs.isEmpty()) return null
    val kind = when (type) {
        BrowseType.ALBUM -> "Album"
        BrowseType.ARTIST -> "Top songs"
        else -> "Playlist"
    }
    val seconds = songs.sumOf { secondsOf(it.durationText) }
    val count = if (songs.size == 1) "1 song" else "${songs.size} songs"
    return listOfNotNull(kind.takeUnless { subtitle.contains(it, ignoreCase = true) }, count, if (seconds >= 60) "${seconds / 60} min" else null).joinToString(" · ")
}

private fun secondsOf(text: String?): Int =
    text?.split(':')?.mapNotNull { it.trim().toIntOrNull() }?.fold(0) { acc, part -> acc * 60 + part } ?: 0

@Composable
private fun DetailTrack(song: Song, index: Int, s: DetailState.Loaded, type: BrowseType, playback: IosPlayback.State, open: (DetailTarget) -> Unit) {
    val downloaded by IosDownloads.songs.collectAsState()
    val isDownloaded = downloaded.any { it.videoId == song.videoId }
    IosTrackRow(
        song = song,
        subtitle = song.artist,
        playback = playback,
        // An album's tracks share its cover: a number reads better. A playlist's have their own.
        number = if (type == BrowseType.ALBUM) index + 1 else null,
        downloaded = isDownloaded,
        duration = song.durationText,
        onClick = { IosPlayback.play(s.songs, index, s.title) },
        menu = buildList {
            if (song.localPath == null) {
                if (isDownloaded) add("Remove download" to { IosDownloads.remove(song.videoId) })
                else add("Download" to { IosDownloads.download(song) })
            }
            song.artistId?.takeIf { type != BrowseType.ARTIST }?.let { id ->
                add("Go to artist" to { open(DetailTarget(id, song.artist, "", null, BrowseType.ARTIST)) })
            }
        },
    )
}

/** The page's "…": what can be done with all of it, shown only when there is something. */
@Composable
private fun DetailMenu(s: DetailState.Loaded, open: (DetailTarget) -> Unit) {
    val downloaded by IosDownloads.songs.collectAsState()
    val ids = remember(downloaded) { downloaded.mapTo(HashSet()) { it.videoId } }
    val removable = s.songs.filter { it.videoId in ids }
    val artist = s.songs.firstOrNull()?.takeIf { s.subtitle != "Artist" }?.let { first ->
        first.artistId?.takeIf { id -> s.songs.all { it.artistId == id } }?.let { it to first.artist }
    }
    val items = buildList {
        if (removable.isNotEmpty()) add("Remove downloads" to { removable.forEach { IosDownloads.remove(it.videoId) } })
        artist?.let { (id, name) -> add("Go to artist" to { open(DetailTarget(id, name, "", null, BrowseType.ARTIST)) }) }
    }
    if (items.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlassRoundButton(Icons.Rounded.MoreHoriz, "More") { expanded = true }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            items.forEach { (label, act) -> DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; act() }) }
        }
    }
}
