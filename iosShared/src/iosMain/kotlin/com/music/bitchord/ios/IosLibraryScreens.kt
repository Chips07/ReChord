package com.music.bitchord.ios

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ViewCarousel
import com.music.bitchord.data.settings.NowPlayingLayout
import com.music.bitchord.ui.player.NowPlayingLayoutPicker
import com.music.bitchord.ui.player.VinylAppearanceEditor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBackIos
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MotionPhotosOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TabletMac
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material.icons.rounded.WbSunny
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.playback.label
import kotlinx.coroutines.launch

/** A page under Library: Settings and its Addons, or one of Library's lists. */
internal sealed interface LibraryPage {
    data object Settings : LibraryPage
    data object Addons : LibraryPage
    /** Settings' player style: the default player, Vinyl or Poster. */
    data object PlayerStyle : LibraryPage
    /** Settings' Vinyl look: the record's colour and finish. */
    data object VinylLook : LibraryPage
    data object Liked : LibraryPage
    data object Downloads : LibraryPage
    /** A downloaded playlist's songs, under Downloads: read from the phone, so it opens offline. */
    data class DownloadedPlaylist(val id: String, val title: String) : LibraryPage
    data object History : LibraryPage
    /** Songs on this iPhone: all of them, or one folder's ([folder], a path). */
    data class OnThisPhone(val folder: String? = null, val title: String = "On this $deviceName") : LibraryPage
}

// ---- Library -------------------------------------------------------------------------------

/**
 * Library, as designed: the account, four tiles (Liked songs, Downloads, On this iPhone,
 * History), the latest downloads, the music folders, and the way into Settings.
 */
@Composable
internal fun IosLibraryHome(
    padding: PaddingValues,
    playback: IosPlayback.State,
    open: (DetailTarget) -> Unit,
    go: (LibraryPage) -> Unit,
) {
    val colors = LocalIosColors.current
    val account by IosAccount.state.collectAsState()
    val downloads by IosDownloads.songs.collectAsState()
    val localSongs by IosLocalMusic.songs.collectAsState()
    val folders by IosLocalMusic.folders.collectAsState()
    LaunchedEffect(Unit) { IosLocalMusic.scanOnce() }
    var cacheBytes by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) { cacheBytes = IosPlayback.cacheSizeBytes() }
    val quality by IosSources.quality.collectAsState()
    val pickedFolders = folders.distinct()
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
    ) {
        item {
            LargeTitle("Library") {
                GlassRoundButton(Icons.Rounded.Tune, "Settings") { go(LibraryPage.Settings) }
            }
        }
        item { AccountCard(account) }
        item {
            Column(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LibraryTile(
                        Icons.Rounded.FavoriteBorder, "Liked songs",
                        when {
                            !account.signedIn -> "Sign in to see them"
                            account.liked.isEmpty() -> "Your liked music"
                            else -> countText(account.liked.size, "song")
                        },
                        Modifier.weight(1f),
                    ) {
                        when {
                            !account.signedIn -> IosSignInPrompt.show()
                            account.liked.isNotEmpty() -> go(LibraryPage.Liked)
                            // The likes kept as YouTube Music's Liked Music playlist.
                            else -> open(DetailTarget("VLLM", "Liked songs", "", null, BrowseType.PLAYLIST))
                        }
                    }
                    LibraryTile(
                        Icons.Rounded.Download, "Downloads",
                        countText(downloads.size, "song") + downloadsSize(downloads).let { if (it > 0) " · ${sizeLabel(it)}" else "" },
                        Modifier.weight(1f),
                    ) { go(LibraryPage.Downloads) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LibraryTile(
                        if (deviceName == "iPad") Icons.Rounded.TabletMac else Icons.Rounded.PhoneIphone, "On this $deviceName",
                        countText(localSongs.size, "song") + if (pickedFolders.isNotEmpty()) " · ${countText(pickedFolders.size + 1, "folder")}" else "",
                        Modifier.weight(1f),
                    ) { go(LibraryPage.OnThisPhone()) }
                    LibraryTile(Icons.Rounded.History, "History", "Played lately", Modifier.weight(1f)) { go(LibraryPage.History) }
                }
            }
        }
        if (account.signedIn && account.playlists.isNotEmpty()) {
            item { SectionHeader("Playlists") }
            itemsIndexed(account.playlists, key = { i, p -> "pl:${p.browseId}#$i" }) { _, item ->
                PlaylistRow(item.title, item.subtitle, item.thumbnailUrl) {
                    item.browseId?.let { open(DetailTarget(it, item.title, item.subtitle, item.thumbnailUrl, BrowseType.PLAYLIST)) }
                }
            }
        }
        if (downloads.isNotEmpty()) {
            item { SectionHeader("Downloads", action = "See all" to { go(LibraryPage.Downloads) }) { go(LibraryPage.Downloads) } }
            itemsIndexed(downloads.take(3), key = { _, s -> "dl:${s.videoId}" }) { i, song ->
                DownloadRow(song, downloads, i, playback)
            }
        }
        // Rescan: files put in with Files or Finder while the app runs show up without a relaunch.
        item { SectionHeader("On this $deviceName", action = "Rescan" to { IosLocalMusic.scan() }) { go(LibraryPage.OnThisPhone()) } }
        item {
            FolderRow("Music", "${countText(songsIn(localSongs, IosLocalMusic.folder), "song")} · Files › On My $deviceName") {
                go(LibraryPage.OnThisPhone(IosLocalMusic.folder, "Music"))
            }
        }
        pickedFolders.forEach { path ->
            item(key = "folder:$path") {
                val unavailable = path.startsWith("unavailable:")
                val name = if (unavailable) "Unavailable folder" else path.substringAfterLast('/')
                // Picked again: the new pick replaces this entry; Remove forgets it (its files stay where they are).
                val pickAgain = { IosLocalMusic.addFolder { IosLocalMusic.removeFolder(path); IosLocalMusic.scan() } }
                val remove = { IosLocalMusic.removeFolder(path); IosLocalMusic.scan() }
                FolderRow(
                    name, if (unavailable) "Tap to pick it again" else countText(songsIn(localSongs, path), "song"),
                    menu = if (unavailable) listOf("Pick again" to pickAgain, "Remove" to remove) else listOf("Remove from ReChord" to remove),
                ) {
                    if (unavailable) pickAgain() else go(LibraryPage.OnThisPhone(path, name))
                }
            }
        }
        item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinePill(Icons.Rounded.Add, "Add a folder") { IosLocalMusic.addFolder { IosLocalMusic.scan() } }
            }
        }
        item {
            SettingsGroup("Settings") {
                SettingLine(Icons.Rounded.GraphicEq, "Playback", if (playback.automix) "Automix on" else "Automix off", chevron = true, onClick = { go(LibraryPage.Settings) })
                GroupDivider()
                SettingLine(Icons.Rounded.Language, "Sources", quality.label, chevron = true, onClick = { go(LibraryPage.Settings) })
                GroupDivider()
                SettingLine(Icons.Rounded.Storage, "Storage", sizeLabel(cacheBytes), chevron = true, onClick = { go(LibraryPage.Settings) })
                GroupDivider()
                SettingLine(Icons.Rounded.Contrast, "Display", null, chevron = true, onClick = { go(LibraryPage.Settings) })
            }
        }
    }
}

@Composable
private fun AccountCard(account: IosAccount.State) {
    val colors = LocalIosColors.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.card).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(colors.tile), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Person, null, tint = colors.on, modifier = Modifier.size(26.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text("YouTube Music", color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    !account.signedIn -> "Sign in for your likes and mixes"
                    account.busy -> "Loading your library…"
                    account.error != null -> account.error
                    else -> "Signed in · in sync"
                },
                color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (account.signedIn) {
            Box {
                OutlinePill(null, "Manage") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Sign out") }, onClick = { menu = false; IosAccount.signOut() })
                }
            }
        } else {
            WhitePill("Sign in") { IosSignInPrompt.show() }
        }
    }
}

@Composable
private fun LibraryTile(icon: ImageVector, title: String, subtitle: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(colors.card).clickable(onClickLabel = title, onClick = onClick).padding(16.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(colors.tile), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = colors.on, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        Text(subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/** A section's title (tappable to its list, with a chevron), and an action on the right. */
@Composable
internal fun SectionHeader(title: String, action: Pair<String, () -> Unit>? = null, onTitle: (() -> Unit)? = null) {
    val colors = LocalIosColors.current
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).let { if (onTitle != null) it.clickable(onClickLabel = title, onClick = onTitle) else it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, color = colors.on, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            if (onTitle != null) Icon(Icons.Rounded.ChevronRight, null, tint = colors.on2, modifier = Modifier.size(24.dp))
        }
        action?.let { (label, act) -> Text(label, color = colors.on2, fontSize = 15.sp, modifier = Modifier.clickable(onClick = act)) }
    }
}

@Composable
private fun DownloadRow(song: Song, all: List<Song>, index: Int, playback: IosPlayback.State, source: String = "Downloads") {
    var confirm by remember { mutableStateOf(false) }
    val size = IosDownloads.bytesOf(song.videoId)
    IosTrackRow(
        song = song,
        subtitle = song.artist + if (size > 0) " · ${sizeLabel(size)}" else "",
        downloaded = true,
        playback = playback,
        onClick = { IosPlayback.play(all, index, source) },
        menu = listOf("Remove download" to { confirm = true }),
    )
    if (confirm) {
        val colors = LocalIosColors.current
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Remove this download?", Modifier.weight(1f), color = colors.on2, fontSize = 14.sp)
            OutlinePill(null, "Cancel") { confirm = false }
            Spacer(Modifier.width(8.dp))
            WhitePill("Remove") { IosDownloads.remove(song.videoId); confirm = false }
        }
    }
}

/**
 * A song row: the cover, the title, a line under it, and "…" with what can be done to it (only
 * when there is something). The playing song shows it.
 */
@Composable
internal fun IosTrackRow(
    song: Song,
    subtitle: String,
    playback: IosPlayback.State,
    onClick: () -> Unit,
    downloaded: Boolean = false,
    number: Int? = null,
    duration: String? = null,
    menu: List<Pair<String, () -> Unit>> = emptyList(),
) {
    val colors = LocalIosColors.current
    val current = song.videoId == playback.playingId
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClickLabel = song.title, onClick = onClick).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text(
                "$number", color = if (current) colors.on else colors.on3, fontSize = 15.sp,
                modifier = Modifier.width(28.dp), maxLines = 1, softWrap = false,
            )
        } else {
            AsyncImage(
                model = song.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(colors.tile),
            )
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                song.title, color = colors.on, fontSize = 16.sp,
                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (downloaded) {
                    Icon(Icons.Rounded.Download, null, tint = colors.on3, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (current && playback.playing) {
            Icon(Icons.Rounded.GraphicEq, "Playing", tint = colors.on, modifier = Modifier.padding(start = 8.dp).size(18.dp))
        }
        duration?.let {
            Text(it, color = colors.on3, fontSize = 13.sp, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp))
        }
        if (menu.isNotEmpty()) {
            Box {
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "More") { open = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.MoreHoriz, contentDescription = "More", tint = colors.on2)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    menu.forEach { (label, act) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; act() }) }
                }
            }
        }
    }
}

@Composable
private fun PlaylistRow(title: String, subtitle: String, art: String?, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = title, onClick = onClick).padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = art, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(colors.tile),
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = colors.on3)
    }
}

@Composable
private fun FolderRow(name: String, subtitle: String, menu: List<Pair<String, () -> Unit>> = emptyList(), onClick: () -> Unit) {
    val colors = LocalIosColors.current
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = name, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(colors.card), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Folder, null, tint = colors.on, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(name, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (menu.isEmpty()) {
            Icon(Icons.Rounded.ChevronRight, null, tint = colors.on3)
        } else {
            Box {
                Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "More") { open = true }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.MoreHoriz, contentDescription = "More", tint = colors.on2)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    menu.forEach { (label, act) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; act() }) }
                }
            }
        }
    }
}

// ---- Song lists (Liked, Downloads, On this iPhone, History) --------------------------------

/** One of Library's lists, with Play and Shuffle over it. */
@Composable
internal fun IosLibraryList(
    page: LibraryPage,
    padding: PaddingValues,
    playback: IosPlayback.State,
    go: (LibraryPage) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalIosColors.current
    val account by IosAccount.state.collectAsState()
    val downloads by IosDownloads.songs.collectAsState()
    val localSongs by IosLocalMusic.songs.collectAsState()
    val playlists by IosDownloads.playlists.collectAsState()
    // Downloads' playlists, each with its songs on the phone; one with none is not shown.
    val downloadedPlaylists = remember(page, playlists, downloads) {
        if (page != LibraryPage.Downloads) emptyList()
        else playlists.map { it to downloadedSongsOf(it, downloads) }.filter { (_, songs) -> songs.isNotEmpty() }
    }
    val localHistory by IosHistory.songs.collectAsState()
    // Signed in, History is YouTube Music's own (every device); otherwise what this iPhone played.
    // Signed in: the account's history, or null while it loads; a failure says so. Signed out
    // (or signed out on this page), this device's own list.
    var remoteHistory by remember(account.signedIn) { mutableStateOf<List<Song>?>(null) }
    var remoteFailed by remember(account.signedIn) { mutableStateOf(false) }
    if (page == LibraryPage.History && account.signedIn) {
        LaunchedEffect(account.signedIn) {
            YtMusicRepository.history().onSuccess { remoteHistory = it }.onFailure { remoteFailed = true }
        }
    }
    if (page == LibraryPage.History || page is LibraryPage.OnThisPhone) LaunchedEffect(Unit) { IosLocalMusic.scanOnce() }
    val (title, songs, source) = when (page) {
        LibraryPage.Liked -> Triple("Liked songs", account.liked, "Liked songs")
        LibraryPage.Downloads -> Triple("Downloads", downloads, "Downloads")
        is LibraryPage.DownloadedPlaylist -> Triple(
            page.title,
            playlists.firstOrNull { it.id == page.id }?.let { downloadedSongsOf(it, downloads) }.orEmpty(),
            page.title,
        )
        LibraryPage.History -> Triple("History", if (account.signedIn) remoteHistory.orEmpty() else localHistory, "History")
        is LibraryPage.OnThisPhone -> Triple(
            page.title,
            page.folder?.let { folder -> localSongs.filter { it.localPath?.startsWith("$folder/") == true } } ?: localSongs,
            page.title,
        )
        else -> Triple("", emptyList(), null)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
        item { BackRow(if (page is LibraryPage.DownloadedPlaylist) "Downloads" else "Library", onBack) }
        item { LargeTitle(title) }
        if (page == LibraryPage.History && account.signedIn && remoteHistory == null) {
            item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    if (remoteFailed) Text("Your history could not be loaded.", color = colors.on3, fontSize = 15.sp)
                    else androidx.compose.material3.CircularProgressIndicator(color = colors.on)
                }
            }
        } else if (songs.isNotEmpty()) {
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PlayButton(Icons.Rounded.PlayArrow, "Play", white = true, modifier = Modifier.weight(1f)) { IosPlayback.play(songs, 0, source) }
                    PlayButton(Icons.Rounded.Shuffle, "Shuffle", white = false, modifier = Modifier.weight(1f)) { IosPlayback.play(songs.shuffled(), 0, source) }
                }
            }
        } else {
            item {
                Text(
                    when (page) {
                        LibraryPage.Downloads, is LibraryPage.DownloadedPlaylist -> "Songs you download play without a connection. Download from a song's menu in the player."
                        LibraryPage.History -> if (account.signedIn) "Songs you play on YouTube Music show up here." else "Songs you play show up here."
                        LibraryPage.Liked -> "Songs you like on YouTube Music show up here."
                        else -> "Put music in the Files app under On My $deviceName › ReChord › Music, or add a folder."
                    },
                    color = colors.on3, fontSize = 15.sp, modifier = Modifier.padding(20.dp),
                )
            }
        }
        if (downloadedPlaylists.isNotEmpty()) {
            item { SectionHeader("Playlists") }
            itemsIndexed(downloadedPlaylists, key = { _, (p, _) -> "playlist:${p.id}" }) { _, (playlist, inIt) ->
                PlaylistRow(
                    playlist.title,
                    countText(inIt.size, "song") + downloadsSize(inIt).let { if (it > 0) " · ${sizeLabel(it)}" else "" },
                    playlist.thumbnailUrl ?: inIt.first().thumbnailUrl,
                ) { go(LibraryPage.DownloadedPlaylist(playlist.id, playlist.title)) }
            }
            item { SectionHeader("Songs") }
        }
        itemsIndexed(songs, key = { i, s -> "${s.videoId}#$i" }) { i, song ->
            if (page == LibraryPage.Downloads || page is LibraryPage.DownloadedPlaylist) {
                DownloadRow(song, songs, i, playback, source ?: "Downloads")
            } else {
                IosTrackRow(
                    song = song,
                    subtitle = song.artist.ifEmpty { song.albumName.orEmpty() },
                    playback = playback,
                    onClick = { IosPlayback.play(songs, i, source) },
                )
            }
        }
    }
}

// ---- Settings --------------------------------------------------------------------------------

/** Settings, in its groups: Playback, Display, Sources, Storage. Every row does what it says. */
@Composable
internal fun IosSettingsScreen(padding: PaddingValues, playback: IosPlayback.State, onBack: () -> Unit, go: (LibraryPage) -> Unit) {
    val colors = LocalIosColors.current
    val settings = IosPlayerSettings
    val theme by IosAppearance.theme.collectAsState()
    val liquidGlass by IosAppearance.liquidGlass.collectAsState()
    val reduceAnimation by settings.reduceAnimation.collectAsState()
    val reduceBlur by settings.reduceDynamicBlur.collectAsState()
    val systemMotion by IosReduce.systemMotion.collectAsState()
    val systemBlur by IosReduce.systemBlur.collectAsState()
    val lyricsBlur by settings.lyricsBlur.collectAsState()
    val nerdStats by settings.showNerdStats.collectAsState()
    val playerStyle by settings.nowPlayingLayout.collectAsState()
    val quality by IosSources.quality.collectAsState()
    val sources by SourceRegistry.configs.collectAsState()
    val cacheLimitMb by IosMediaCache.limitMb.collectAsState()
    var cacheBytes by remember { mutableStateOf(0L) }
    LaunchedEffect(cacheLimitMb) { cacheBytes = IosPlayback.cacheSizeBytes() }
    val scope = rememberCoroutineScope()
    val jioSaavn = sources.firstOrNull { it.kind == SourceKind.JIOSAAVN }
    val addons = sources.filter { it.kind == SourceKind.ADDON }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
        item { BackRow("Library", onBack) }
        item { LargeTitle("Settings") }
        item {
            SettingsGroup("Playback", footer = "Automix blends songs at the end of a musical phrase. Mix on skip blends when you skip, even with Automix off.") {
                SettingLine(Icons.Rounded.Equalizer, "Equalizer", trailing = {
                    MenuValue(playback.equalizer, IosPlayback.equalizerPresets, { it.label }) { IosPlayback.setEqualizer(it) }
                })
                GroupDivider()
                SettingLine(Icons.Rounded.SwapHoriz, "Crossfade", trailing = {
                    Stepper(
                        if (playback.crossfadeSeconds == 0) "Off" else "${playback.crossfadeSeconds} s",
                        canDown = playback.crossfadeSeconds > 0, canUp = playback.crossfadeSeconds < IosPlayback.MAX_CROSSFADE_SECONDS,
                        onDown = { IosPlayback.setCrossfade(playback.crossfadeSeconds - 1) },
                        onUp = { IosPlayback.setCrossfade(playback.crossfadeSeconds + 1) },
                    )
                })
                GroupDivider()
                SettingLine(Icons.Rounded.AutoAwesome, "Automix", trailing = { IosSwitch(playback.automix) { IosPlayback.toggleAutomix() } })
                if (playback.automix) {
                    GroupDivider()
                    SettingLine(null, "Phrase length", trailing = {
                        MenuValue(playback.phraseBars, listOf(0, 8, 16), { if (it == 0) "Adaptive" else "$it bars" }) { IosPlayback.choosePhraseBars(it) }
                    })
                }
                GroupDivider()
                SettingLine(Icons.Rounded.SkipNext, "Mix on skip", trailing = { IosSwitch(playback.mixOnSkip) { IosPlayback.toggleMixOnSkip() } })
            }
        }
        item {
            SettingsGroup("Display", footer = "Reduce dynamic blur swaps glass for solid surfaces. Stats for nerds shows codec, bitrate and buffer on the player.") {
                SettingLine(Icons.Rounded.WbSunny, "Theme", trailing = { MenuValue(theme, IosTheme.entries, { it.label }) { IosAppearance.setTheme(it) } })
                GroupDivider()
                SettingLine(Icons.Rounded.Contrast, "Liquid Glass", trailing = { IosSwitch(liquidGlass) { IosAppearance.liquidGlass.value = !liquidGlass } })
                GroupDivider()
                SettingLine(Icons.Rounded.ViewCarousel, "Player style", playerStyle.label, chevron = true, onClick = { go(LibraryPage.PlayerStyle) })
                if (playerStyle == NowPlayingLayout.VINYL) {
                    GroupDivider()
                    SettingLine(Icons.Rounded.Album, "Vinyl look", null, chevron = true, onClick = { go(LibraryPage.VinylLook) })
                }
                GroupDivider()
                // iOS's Reduce Motion / Reduce Transparency turn these on: shown on, and fixed, while they do.
                SettingLine(
                    Icons.Rounded.MotionPhotosOff, "Reduce animation", note = if (systemMotion) "On in iOS Settings" else null,
                    trailing = { IosSwitch(reduceAnimation || systemMotion, enabled = !systemMotion) { settings.reduceAnimation.value = !reduceAnimation } },
                )
                GroupDivider()
                SettingLine(
                    Icons.Rounded.BlurOn, "Reduce dynamic blur", note = if (systemBlur) "On in iOS Settings" else null,
                    trailing = { IosSwitch(reduceBlur || systemBlur, enabled = !systemBlur) { settings.reduceDynamicBlur.value = !reduceBlur } },
                )
                GroupDivider()
                SettingLine(Icons.Rounded.Lyrics, "Blur lyrics around the line", trailing = { IosSwitch(lyricsBlur) { settings.lyricsBlur.value = !lyricsBlur } })
                GroupDivider()
                SettingLine(Icons.Rounded.BarChart, "Stats for nerds", trailing = { IosSwitch(nerdStats) { settings.showNerdStats.value = !nerdStats } })
            }
        }
        item {
            SettingsGroup("Sources", footer = "Addons are added by address.") {
                SettingLine(Icons.Rounded.GraphicEq, "Stream quality", trailing = {
                    MenuValue(quality, AudioQuality.entries, { it.label }) { IosSources.setQuality(it) }
                })
                jioSaavn?.let { config ->
                    GroupDivider()
                    SettingLine(Icons.Rounded.Language, config.displayName, trailing = { IosSwitch(config.enabled) { SourceRegistry.setEnabled(config.id, !config.enabled) } })
                }
                GroupDivider()
                SettingLine(Icons.Rounded.Extension, "Addons", if (addons.isEmpty()) "None" else "${addons.size} added", chevron = true, onClick = { go(LibraryPage.Addons) })
            }
        }
        item {
            SettingsGroup("Storage", footer = "Downloads are kept when the cache is cleared.") {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Cache", Modifier.weight(1f), color = colors.on, fontSize = 17.sp)
                        Text("${sizeLabel(cacheBytes)} of ${sizeLabel(cacheLimitMb.toLong() * 1024 * 1024)}", color = colors.on3, fontSize = 15.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    val share = (cacheBytes.toFloat() / (cacheLimitMb.toLong() * 1024 * 1024)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.tile)) {
                        Box(Modifier.fillMaxWidth(share).fillMaxHeight().clip(CircleShape).background(colors.on))
                    }
                }
                GroupDivider(inset = 16.dp)
                SettingLine(null, "Cache limit", trailing = {
                    Stepper(
                        sizeLabel(cacheLimitMb.toLong() * 1024 * 1024),
                        canDown = cacheLimitMb > IosMediaCache.MIN_LIMIT_MB, canUp = cacheLimitMb < IosMediaCache.MAX_LIMIT_MB,
                        onDown = { scope.launch { IosPlayback.stepCacheLimit(up = false); cacheBytes = IosPlayback.cacheSizeBytes() } },
                        onUp = { scope.launch { IosPlayback.stepCacheLimit(up = true); cacheBytes = IosPlayback.cacheSizeBytes() } },
                    )
                })
                GroupDivider(inset = 16.dp)
                Text(
                    "Clear cache", color = IosAccentRed, fontSize = 17.sp,
                    modifier = Modifier.fillMaxWidth()
                        .clickable { scope.launch { IosPlayback.clearCache(); cacheBytes = IosPlayback.cacheSizeBytes() } }
                        .padding(16.dp),
                )
            }
        }
    }
}

private val NowPlayingLayout.label: String
    get() = when (this) {
        NowPlayingLayout.DEFAULT -> "Default"
        NowPlayingLayout.VINYL -> "Vinyl"
        NowPlayingLayout.POSTER -> "Poster"
    }

/** The player's style, picked from live previews of the three; Apply keeps it. */
@Composable
internal fun IosPlayerStyleScreen(padding: PaddingValues, playback: IosPlayback.State, onBack: () -> Unit) {
    val style by IosPlayerSettings.nowPlayingLayout.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxHeight
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
            BackRow("Settings", onBack)
            LargeTitle("Player style")
            NowPlayingLayoutPicker(
                selected = style,
                onApply = { IosPlayerSettings.setNowPlayingLayout(it); onBack() },
                onDismiss = onBack,
                modifier = Modifier.fillMaxWidth().weight(1f),
                artwork = playback.song?.thumbnailUrl,
                showTitle = false,
                availableHeight = room,
            )
        }
    }
}

/** The record's colour and finish, previewed on the playing song's cover. */
@Composable
internal fun IosVinylLookScreen(padding: PaddingValues, playback: IosPlayback.State, onBack: () -> Unit) {
    val look by IosPlayerSettings.vinylAppearance.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = maxHeight
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            BackRow("Settings", onBack)
            LargeTitle("Vinyl look")
            VinylAppearanceEditor(
                look, IosPlayerSettings::setVinylAppearance, playback.song?.thumbnailUrl,
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                availableHeight = room,
                bottomContentPadding = padding.calculateBottomPadding(),
            )
        }
    }
}

/** Addons, by address: each one on or off, or removed; a new one checked before it is added. */
@Composable
internal fun IosAddonsScreen(padding: PaddingValues, onBack: () -> Unit) {
    val sources by SourceRegistry.configs.collectAsState()
    val addons = sources.filter { it.kind == SourceKind.ADDON }
    val draft = remember { AddonDraft() }
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
        item { BackRow("Settings", onBack) }
        item { LargeTitle("Addons") }
        if (addons.isNotEmpty()) {
            item {
                SettingsGroup(null) {
                    addons.forEachIndexed { i, config ->
                        if (i > 0) GroupDivider()
                        SettingLine(Icons.Rounded.Extension, config.displayName, trailing = {
                            Text(
                                "Remove", color = LocalIosColors.current.on2, fontSize = 15.sp,
                                modifier = Modifier.clickable { SourceRegistry.remove(config.id) }.padding(horizontal = 10.dp),
                            )
                            IosSwitch(config.enabled) { SourceRegistry.setEnabled(config.id, !config.enabled) }
                        })
                    }
                }
            }
        }
        item {
            SettingsGroup("Add an addon", footer = "Paste the addon's address. It is checked before it is added.") {
                Box(Modifier.padding(horizontal = 16.dp)) { AddAddonRow(draft, scope) }
            }
        }
    }
}

// ---- Pieces ----------------------------------------------------------------------------------

@Composable
internal fun BackRow(label: String, onBack: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        Modifier.padding(start = 12.dp, top = 4.dp).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Back to $label", onClick = onBack)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBackIos, null, tint = colors.on, modifier = Modifier.size(18.dp))
        Text(label, color = colors.on, fontSize = 17.sp)
    }
}

/** A titled group of rows on a card, with a note under it. */
@Composable
internal fun SettingsGroup(header: String?, footer: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalIosColors.current
    Column(Modifier.fillMaxWidth().padding(top = if (header != null) 22.dp else 8.dp)) {
        header?.let {
            Text(it.uppercase(), color = colors.on3, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 32.dp, bottom = 8.dp))
        }
        Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.card), content = content)
        footer?.let {
            Text(it, color = colors.on3, fontSize = 13.sp, modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 8.dp))
        }
    }
}

@Composable
internal fun GroupDivider(inset: androidx.compose.ui.unit.Dp = 66.dp) {
    Box(Modifier.padding(start = inset).fillMaxWidth().height(0.5.dp).background(LocalIosColors.current.glassRim))
}

/**
 * A row of a group: an icon, the name, and what is on the right ([value] text, a chevron when it
 * leads somewhere, or a control in [trailing]).
 */
@Composable
internal fun SettingLine(
    icon: ImageVector?,
    title: String,
    value: String? = null,
    chevron: Boolean = false,
    // A second line under the title (why a control is fixed, say): kept off the control's row.
    note: String? = null,
    // The control goes in [trailing], named; a trailing lambda is the click. (Reversed, a link
    // row's `{ go(…) }` was composed as content and navigated on every composition.)
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalIosColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp)
            .let { if (onClick != null) it.clickable(onClickLabel = title, onClick = onClick) else it }
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(colors.tile), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = colors.on, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(14.dp))
        } else {
            Spacer(Modifier.width(48.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.on, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            note?.let { Text(it, color = colors.on3, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        value?.let { Text(it, color = colors.on3, fontSize = 15.sp, maxLines = 1, softWrap = false) }
        if (chevron) Icon(Icons.Rounded.ChevronRight, null, tint = colors.on3, modifier = Modifier.padding(start = 4.dp))
        trailing?.let {
            Spacer(Modifier.width(8.dp))
            it()
        }
    }
}

/** An iOS switch: white track with a black knob when on, a dark one with a white knob when off. */
@Composable
internal fun IosSwitch(checked: Boolean, enabled: Boolean = true, onToggle: () -> Unit) {
    val colors = LocalIosColors.current
    val track = if (checked) colors.on else colors.tile
    val knob = if (checked) colors.background else Color.White
    Box(
        Modifier.size(width = 51.dp, height = 31.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(track)
            .clickable(enabled = enabled, onClickLabel = if (checked) "Turn off" else "Turn on", onClick = onToggle).padding(2.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(27.dp).clip(CircleShape).background(knob))
    }
}

/** A value that opens a menu of the others (the up-and-down chevron). */
@Composable
internal fun <T> MenuValue(value: T, options: List<T>, label: (T) -> String, onPick: (T) -> Unit) {
    val colors = LocalIosColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Change") { open = true }.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label(value), color = colors.on3, fontSize = 15.sp, maxLines = 1, softWrap = false)
            Icon(Icons.Rounded.UnfoldMore, null, tint = colors.on3, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(label(option)) },
                    trailingIcon = if (option == value) ({ Icon(Icons.Rounded.Check, null) }) else null,
                    onClick = { open = false; onPick(option) },
                )
            }
        }
    }
}

/** An iOS stepper: − value +; an end it can't go past is dimmed and does nothing. */
@Composable
internal fun Stepper(value: String, canDown: Boolean, canUp: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        Modifier.heightIn(min = 44.dp).clip(CircleShape).border(1.dp, colors.outline, CircleShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepperEnd("−", canDown, onDown)
        Text(value, color = colors.on, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
            modifier = Modifier.padding(horizontal = 4.dp))
        StepperEnd("+", canUp, onUp)
    }
}

@Composable
private fun StepperEnd(symbol: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Box(
        Modifier.width(44.dp).heightIn(min = 44.dp).let { if (enabled) it.clickable(onClick = onClick) else it },
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = if (enabled) colors.on else colors.on3.copy(alpha = 0.5f), fontSize = 20.sp)
    }
}

@Composable
internal fun OutlinePill(icon: ImageVector?, label: String, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        Modifier.heightIn(min = 44.dp).clip(CircleShape).border(1.dp, colors.outline, CircleShape).clickable(onClickLabel = label, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(it, null, tint = colors.on, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)) }
        Text(label, color = colors.on, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun WhitePill(label: String, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Box(
        Modifier.heightIn(min = 44.dp).clip(CircleShape).background(colors.on).clickable(onClickLabel = label, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = colors.background, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

/** A wide Play (white) or Shuffle (glass) button. */
@Composable
internal fun PlayButton(icon: ImageVector, label: String, white: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        modifier.heightIn(min = 48.dp).let { if (white) it.clip(CircleShape).background(colors.on) else it.glass(CircleShape) }
            .clickable(onClickLabel = label, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (white) colors.background else colors.on
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = tint, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

private fun countText(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"

private fun songsIn(songs: List<Song>, folder: String) = songs.count { it.localPath?.startsWith("$folder/") == true }

private fun downloadsSize(songs: List<Song>) = songs.sumOf { IosDownloads.bytesOf(it.videoId) }

/** "512 MB", "1.5 GB". */
internal fun sizeLabel(bytes: Long): String {
    val mb = bytes / (1024 * 1024)
    return if (mb < 1024) "$mb MB" else "${mb / 1024}.${(mb % 1024) * 10 / 1024} GB".replace(".0 GB", " GB")
}
