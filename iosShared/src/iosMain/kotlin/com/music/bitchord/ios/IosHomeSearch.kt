package com.music.bitchord.ios

import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.withoutVideos
import com.music.bitchord.data.model.UiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

// ---- Home ------------------------------------------------------------------------------------

/** Home's feed, its mood chips, and the shelves of the chip picked (null: For you). */
internal object IosHomeModel {
    val state = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    val refreshing = MutableStateFlow(false)
    val moods = MutableStateFlow<List<MoodGenre>>(emptyList())
    val mood = MutableStateFlow<MoodGenre?>(null)
    val moodState = MutableStateFlow<UiState<List<HomeShelf>>>(UiState.Loading)
    /** "Not now" on the sign-in card, kept: the account button and Library still sign in. */
    val signInDismissed = IosPrefs.bool("homeSignInDismissed", false)

    /** Set by a load that succeeded, so leaving Home mid-load doesn't leave it Loading for good. */
    private var loaded = false
    /** Bumped by each load: an older one finishing late (a guest Home after sign-in) is dropped. */
    private var generation = 0
    private var job: Job? = null
    private var moodJob: Job? = null

    // Its own scope: a load outlives the tab that asked for it.
    private val scope = MainScope()

    /** A new account means new personal shelves. */
    fun reload() = load(force = true)

    fun load(force: Boolean = false) {
        if (moods.value.isEmpty()) loadMoods()
        if (!force && (loaded || job?.isActive == true)) return
        job?.cancel()
        val mine = ++generation
        if (force) refreshing.value = true
        job = scope.launch {
            try {
                val home = YtMusicRepository.home()
                if (mine != generation) return@launch
                home.onSuccess { loaded = true; state.value = UiState.Success(it.shelves.withoutVideos()) }
                    .onFailure { state.value = UiState.Error(it.message ?: "Could not load Home") }
            } finally {
                if (mine == generation) refreshing.value = false
            }
            mood.value?.let { pick(it) } // a refresh refreshes the chip shown too
        }
    }

    private var moodsJob: Job? = null

    /** Once at a time: Home's first load and a refresh may both ask. */
    private fun loadMoods() {
        if (moodsJob?.isActive == true) return
        moodsJob = scope.launch { readMoods() }
    }

    private suspend fun readMoods() {
        YtMusicRepository.moodAndGenres().onSuccess { sections ->
            // The moods group (Relax, Energize, Focus…) when it is there, else the first group.
            val group = sections.firstOrNull { it.title.contains("mood", ignoreCase = true) } ?: sections.firstOrNull()
            moods.value = group?.items.orEmpty().take(MAX_MOODS)
        }
    }

    /** Picks a chip: null is For you (the feed); a mood loads its own shelves. */
    fun pick(value: MoodGenre?) {
        mood.value = value
        moodJob?.cancel()
        if (value == null) return
        moodState.value = UiState.Loading
        moodJob = scope.launch {
            YtMusicRepository.moodGenreShelves(value.browseId, value.params)
                .onSuccess { moodState.value = UiState.Success(it.withoutVideos()) }
                .onFailure { moodState.value = UiState.Error(it.message ?: "Could not load ${value.title}") }
        }
    }

    private const val MAX_MOODS = 8
}

/**
 * Home, as designed: a large title with the account button, mood chips, the sign-in card when
 * signed out, then the shelves: mixes as big cards, track shelves as rows, the rest as cards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IosHomeScreen(
    padding: PaddingValues,
    playback: IosPlayback.State,
    open: (DetailTarget) -> Unit,
    onAccount: () -> Unit,
) {
    val colors = LocalIosColors.current
    val feed by IosHomeModel.state.collectAsState()
    val refreshing by IosHomeModel.refreshing.collectAsState()
    val moods by IosHomeModel.moods.collectAsState()
    val mood by IosHomeModel.mood.collectAsState()
    val moodState by IosHomeModel.moodState.collectAsState()
    val account by IosAccount.state.collectAsState()
    val dismissed by IosHomeModel.signInDismissed.collectAsState()
    LaunchedEffect(Unit) { IosHomeModel.load() }
    val shown = if (mood == null) feed else moodState
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { IosHomeModel.load(force = true) },
        state = pull,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pull, isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = padding.calculateTopPadding()),
                containerColor = colors.card, color = colors.on,
            )
        },
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
        ) {
            item {
                LargeTitle("Home") {
                    GlassRoundButton(Icons.Rounded.Person, if (account.signedIn) "Account" else "Sign in") {
                        if (account.signedIn) onAccount() else IosSignInPrompt.show()
                    }
                }
            }
            if (moods.isNotEmpty()) {
                item {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item { Chip("For you", mood == null) { IosHomeModel.pick(null) } }
                        items(moods, key = { it.browseId + it.params }) { m -> Chip(m.title, mood == m) { IosHomeModel.pick(m) } }
                    }
                }
            }
            if (!account.signedIn && !dismissed && mood == null) item { SignInCard() }
            when (val s = shown) {
                UiState.Loading -> item { Centered { CircularProgressIndicator(color = colors.on) } }
                is UiState.Error -> item {
                    Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (IosDownloads.isOnline) "Home couldn't load." else "You're offline. Your downloads still play.",
                                color = colors.on3, fontSize = 15.sp, textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(12.dp))
                            OutlinePill(null, "Try again") { if (mood == null) IosHomeModel.load(force = true) else IosHomeModel.pick(mood) }
                        }
                    }
                }
                is UiState.Success -> if (s.data.isEmpty()) {
                    item {
                        Centered {
                            Text(
                                if (mood == null) "Nothing here yet. Pull down to refresh." else "Nothing for ${mood?.title} right now.",
                                color = colors.on3, fontSize = 15.sp, textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    s.data.forEachIndexed { i, shelf -> shelf(i, shelf, playback, open) }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) { content() }
}

/**
 * Calls [dismiss] for a tap (a touch let go without moving far) that did not start on the field
 * ([onField]: the id of the touch the field saw go down, before this does). It only watches,
 * after the rows and buttons under it have had the touch, and takes nothing from them.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.dismissKeyboardOnTap(onField: Array<PointerId?>, dismiss: () -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
        val fromField = onField[0] == down.id
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Final)
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) return@awaitEachGesture
            if (!change.pressed) {
                if (!fromField) dismiss()
                return@awaitEachGesture
            }
        }
    }
}

/** A selectable pill: white with black text when picked, outlined when not. */
@Composable
internal fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Box(
        Modifier.heightIn(min = 44.dp).clip(CircleShape)
            .then(if (selected) Modifier.background(colors.on) else Modifier.border(1.dp, colors.outline, CircleShape))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = if (selected) colors.background else colors.on, fontSize = 15.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
        )
    }
}

@Composable
private fun SignInCard() {
    val colors = LocalIosColors.current
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth()
            .clip(RoundedCornerShape(24.dp)).background(colors.card).border(0.5.dp, colors.glassRim, RoundedCornerShape(24.dp))
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(colors.tile), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Person, null, tint = colors.on, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Sign in to YouTube Music", color = colors.on, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Your mixes, likes and playlists come with you. Playing and downloading work without it.",
                    color = colors.on2, fontSize = 14.sp,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        val signIn = @Composable { modifier: Modifier ->
            Box(
                modifier.heightIn(min = 48.dp).clip(CircleShape).background(colors.on)
                    .clickable(onClickLabel = "Sign in with Google", role = Role.Button) { IosSignInPrompt.show() },
                contentAlignment = Alignment.Center,
            ) {
                Text("Sign in with Google", color = colors.background, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
        val notNow = @Composable { modifier: Modifier ->
            Box(
                modifier.heightIn(min = 48.dp).glass(CircleShape)
                    .clickable(onClickLabel = "Not now", role = Role.Button) { IosHomeModel.signInDismissed.value = true }
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Not now", color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // A narrow phone or large text: the two buttons, one above the other, at full width.
            if (maxWidth < 290.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    signIn(Modifier.fillMaxWidth())
                    notNow(Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    signIn(Modifier.weight(1f))
                    notNow(Modifier)
                }
            }
        }
    }
}

/** One shelf, as the items it holds call for. */
private fun LazyListScope.shelf(index: Int, shelf: HomeShelf, playback: IosPlayback.State, open: (DetailTarget) -> Unit) {
    val songs = shelf.items.mapNotNull { it.song() }
    when {
        shelf.layout == ShelfLayout.LIST -> {
            item(key = "h:$index") {
                SectionHeader(
                    shelf.title,
                    action = songs.takeIf { it.isNotEmpty() }?.let { "Play all" to { IosPlayback.play(it, 0, shelf.title) } },
                )
            }
            item(key = "l:$index") { ShelfRows(shelf, songs, playback, open) }
        }
        shelf.title.contains("mix", ignoreCase = true) -> {
            item(key = "h:$index") { SectionHeader(shelf.title) }
            item(key = "m:$index") {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(shelf.items) { MixCard(it, shelf, open) }
                }
            }
        }
        else -> {
            item(key = "h:$index") { SectionHeader(shelf.title) }
            item(key = "c:$index") {
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(shelf.items) { Card(it, shelf, songs, open) }
                }
            }
        }
    }
}

/** A track shelf's rows: the first four, and the rest on "Show all". */
@Composable
private fun ShelfRows(shelf: HomeShelf, songs: List<Song>, playback: IosPlayback.State, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    var all by rememberSaveable(shelf.title) { mutableStateOf(false) }
    BoxWithConstraints {
    // A wide window (iPad) shows the rows two abreast, twice as many before "Show all".
    val columns = if (maxWidth >= 560.dp) 2 else 1
    val rows = if (all) shelf.items else shelf.items.take(ROWS * columns)
    Column {
        rows.chunked(columns).forEach { pair ->
            Row {
                pair.forEach { item ->
                    Box(Modifier.weight(1f)) {
                        val song = item.song()
                        if (song != null) {
                            SongRow(song, item.subtitle, playback, open) { IosPlayback.play(songs, songs.indexOf(song).coerceAtLeast(0), shelf.title) }
                        } else {
                            BrowseRow(item.browseItem(), open)
                        }
                    }
                }
                if (pair.size < columns) Spacer(Modifier.weight(1f))
            }
        }
        if (shelf.items.size > ROWS * columns) {
            Row(
                Modifier.fillMaxWidth().clickable(onClickLabel = if (all) "Show less" else "Show all") { all = !all }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (all) "Show less" else "Show all ${shelf.items.size}", color = colors.on2, fontSize = 15.sp)
                Icon(if (all) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = colors.on2)
            }
        }
    }
    }
}

/** A song row with its menu (Download or Remove, Go to album, Go to artist). */
@Composable
internal fun SongRow(song: Song, subtitle: String, playback: IosPlayback.State, open: (DetailTarget) -> Unit, onClick: () -> Unit) {
    val downloaded by IosDownloads.songs.collectAsState()
    val isDownloaded = downloaded.any { it.videoId == song.videoId }
    IosTrackRow(
        song = song,
        subtitle = subtitle,
        playback = playback,
        downloaded = isDownloaded,
        onClick = onClick,
        menu = buildList {
            if (song.localPath == null) {
                if (isDownloaded) add("Remove download" to { IosDownloads.remove(song.videoId) })
                else add("Download" to { IosDownloads.download(song) })
            }
            song.albumId?.let { id -> add("Go to album" to { open(DetailTarget(id, song.albumName.orEmpty(), song.artist, song.thumbnailUrl, BrowseType.ALBUM)) }) }
            song.artistId?.let { id -> add("Go to artist" to { open(DetailTarget(id, song.artist, "", null, BrowseType.ARTIST)) }) }
        },
    )
}

/** An album, playlist or artist as a row; artists round. */
@Composable
internal fun BrowseRow(item: BrowseItem?, open: (DetailTarget) -> Unit) {
    item ?: return
    val colors = LocalIosColors.current
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = item.title) { open(item.target()) }.padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = item.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(52.dp).clip(if (item.type == BrowseType.ARTIST) CircleShape else RoundedCornerShape(8.dp)).background(colors.tile),
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(item.title, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = colors.on3)
    }
}

/** A mix: a big cover with its name over it and a round Play that starts it straight away. */
@Composable
private fun MixCard(item: ShelfItem, shelf: HomeShelf, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf(false) }
    Column(Modifier.width(200.dp)) {
        Box(
            Modifier.size(200.dp).clip(RoundedCornerShape(18.dp)).background(colors.tile)
                .clickable(onClickLabel = item.title) { item.browseItem()?.let { open(it.target()) } ?: item.song()?.let { IosPlayback.play(listOf(it), 0, shelf.title) } },
        ) {
            AsyncImage(model = item.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f))))
            Text(
                item.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).padding(14.dp),
            )
            Box(
                Modifier.align(Alignment.TopEnd).padding(10.dp).size(40.dp).clip(CircleShape).background(Color.White)
                    .clickable(onClickLabel = "Play ${item.title}", role = Role.Button) {
                        val song = item.song()
                        when {
                            song != null -> IosPlayback.play(listOf(song), 0, shelf.title)
                            starting -> Unit
                            else -> item.browseId?.let { id ->
                                starting = true
                                scope.launch {
                                    YtMusicRepository.browseSongs(id).onSuccess { page ->
                                        if (page.songs.isNotEmpty()) IosPlayback.play(page.songs, 0, item.title)
                                    }
                                    starting = false
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (starting) CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp)
                else Icon(Icons.Rounded.PlayArrow, "Play", tint = Color.Black, modifier = Modifier.size(24.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(item.subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** An album, playlist or song card: the cover, its name, and the line under it. */
@Composable
private fun Card(item: ShelfItem, shelf: HomeShelf, songs: List<Song>, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    val browse = item.browseItem()
    Column(
        Modifier.width(150.dp).clickable(onClickLabel = item.title) {
            val song = item.song()
            when {
                song != null -> IosPlayback.play(songs, songs.indexOf(song).coerceAtLeast(0), shelf.title)
                browse != null -> open(browse.target())
            }
        },
    ) {
        AsyncImage(
            model = item.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(150.dp).clip(if (browse?.type == BrowseType.ARTIST) CircleShape else RoundedCornerShape(12.dp)).background(colors.tile),
        )
        Spacer(Modifier.height(8.dp))
        Text(item.title, color = colors.on, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(item.subtitle, color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private const val ROWS = 4

private fun ShelfItem.song(): Song? = videoId?.let {
    Song(it, title, subtitle.substringBefore(" • ").substringBefore(" · "), thumbnailUrl, isVideo = isVideo)
}

private fun ShelfItem.browseItem(): BrowseItem? = browseId?.let { BrowseItem(it, title, subtitle, thumbnailUrl, browseTypeOf(it)) }

internal fun BrowseItem.target() = DetailTarget(browseId, title, subtitle, thumbnailUrl, type)

// ---- Search ----------------------------------------------------------------------------------

internal object IosSearchModel {
    val query = MutableStateFlow("")
    val filter = MutableStateFlow(SearchFilter.ALL)
    val results = MutableStateFlow<UiState<List<SearchResult>>?>(null)
    val suggestions = MutableStateFlow<List<String>>(emptyList())
    /** The text last searched; suggestions are for typing, not for what was just submitted. */
    var submitted: String? = null
    /** Search has opened with the keyboard up once; it doesn't again by itself. */
    var focusedOnce = false
    private var job: Job? = null

    // Its own scope, as Home's: a search outlives the tab that asked for it, so leaving Search
    // mid-search never leaves it Loading.
    private val scope = MainScope()

    fun submit(text: String = query.value) {
        val q = text.trim().ifEmpty { return }
        submitted = q
        query.value = q
        suggestions.value = emptyList()
        job?.cancel()
        job = scope.launch {
            results.value = UiState.Loading
            YtMusicRepository.search(q, filter.value)
                .onSuccess { results.value = UiState.Success(it) }
                .onFailure { results.value = UiState.Error(it.message ?: "Search failed") }
        }
    }
}

/**
 * Search, as designed: a large title, the glass search field, filter chips, a Top result card
 * with Play and Shuffle, then the rows. Suggestions show while typing.
 */
@Composable
internal fun IosSearchScreen(padding: PaddingValues, playback: IosPlayback.State, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    val query by IosSearchModel.query.collectAsState()
    val filter by IosSearchModel.filter.collectAsState()
    val results by IosSearchModel.results.collectAsState()
    val suggestions by IosSearchModel.suggestions.collectAsState()
    val account by IosAccount.state.collectAsState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val list = rememberLazyListState()
    // Search opens ready to type the first time; later visits leave the keyboard down till a tap.
    LaunchedEffect(Unit) {
        if (query.isEmpty() && !IosSearchModel.focusedOnce) focus.requestFocus()
        IosSearchModel.focusedOnce = true
    }
    // A drag through the results puts the keyboard away, as iOS lists do.
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { if (it) focusManager.clearFocus() }
    }
    LaunchedEffect(query) {
        if (query.isBlank() || query == IosSearchModel.submitted) {
            IosSearchModel.suggestions.value = emptyList()
            return@LaunchedEffect
        }
        delay(250) // typing pause, as the phone's search box waits
        YtMusicRepository.searchSuggestions(query).onSuccess {
            // A submit during the wait or the fetch means the typing is over.
            if (query != IosSearchModel.submitted) IosSearchModel.suggestions.value = it
        }
    }
    val rows = (results as? UiState.Success)?.data.orEmpty()
    LaunchedEffect(rows) { list.scrollToItem(0) }
    val submit = { text: String -> focusManager.clearFocus(); IosSearchModel.submit(text) }
    // The touch that went down on the search pill: that tap is for typing, not for putting the keyboard away.
    val onField = remember { arrayOfNulls<PointerId>(1) }
    LazyColumn(
        // A tap anywhere but the pill puts the keyboard away, as on iOS; a row or button still gets its tap.
        Modifier.fillMaxSize().pointerInput(Unit) { dismissKeyboardOnTap(onField) { focusManager.clearFocus() } },
        state = list,
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
    ) {
        item { LargeTitle("Search") }
        item {
            Row(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 48.dp).glass(CircleShape)
                    .pointerInput(Unit) {
                        awaitEachGesture { onField[0] = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).id }
                    }
                    // A tap anywhere on the pill types in it, not only on the words.
                    .pointerInput(Unit) { detectTapGestures { focus.requestFocus() } }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = colors.on2, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Artists, songs, albums", color = colors.on3, fontSize = 17.sp, maxLines = 1)
                    BasicTextField(
                        value = query,
                        onValueChange = {
                            IosSearchModel.query.value = it
                            if (it.isBlank()) IosSearchModel.results.value = null
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.on, fontSize = 17.sp),
                        cursorBrush = SolidColor(colors.on),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit(query) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Clear", role = Role.Button) {
                            IosSearchModel.query.value = ""
                            IosSearchModel.results.value = null
                            focus.requestFocus()
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Cancel, "Clear", tint = colors.on3, modifier = Modifier.size(20.dp)) }
                }
            }
        }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(SearchFilter.entries.filter { !it.requiresAuth || account.signedIn }) { f ->
                    Chip(f.label, f == filter) {
                        IosSearchModel.filter.value = f
                        if (IosSearchModel.submitted != null) submit(query)
                    }
                }
            }
        }
        if (suggestions.isNotEmpty()) {
            items(suggestions, key = { "s:$it" }) { text ->
                Row(
                    Modifier.fillMaxWidth().clickable(onClickLabel = text) { submit(text) }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = colors.on3, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(text, color = colors.on, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            return@LazyColumn
        }
        when (val r = results) {
            null -> item {
                Text(
                    "Search millions of songs on YouTube Music.", color = colors.on3, fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                )
            }
            UiState.Loading -> item { Centered { CircularProgressIndicator(color = colors.on) } }
            is UiState.Error -> item {
                Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (IosDownloads.isOnline) "Search didn't go through." else "You're offline.",
                            color = colors.on3, fontSize = 15.sp, textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinePill(null, "Try again") { submit(query) }
                    }
                }
            }
            is UiState.Success -> searchResults(r.data, playback, open)
            else -> Unit
        }
    }
}

private fun LazyListScope.searchResults(rows: List<SearchResult>, playback: IosPlayback.State, open: (DetailTarget) -> Unit) {
    val songs = rows.mapNotNull {
        when (it) {
            is SearchResult.TopTrack -> it.song
            is SearchResult.Track -> it.song
            else -> null
        }
    }
    if (rows.isEmpty()) {
        item { Centered { Text("Nothing found.", color = LocalIosColors.current.on3, fontSize = 15.sp) } }
        return
    }
    // The top result: the promoted song, or an artist at the head of the list.
    val top = rows.first().let { it as? SearchResult.TopTrack ?: (it as? SearchResult.Browse)?.takeIf { b -> b.item.type == BrowseType.ARTIST } }
    if (top != null) {
        item { Label("Top result") }
        item { TopResult(top, songs, open) }
    }
    val rest = if (top != null) rows.drop(1) else rows
    if (rest.isNotEmpty() && top != null) item { Label(if (rest.all { it !is SearchResult.Browse }) "Songs" else "Results") }
    itemsIndexed(rest, key = { i, row -> "r:$i:" + row.hashCode() }) { _, row ->
        when (row) {
            is SearchResult.TopTrack -> Unit
            is SearchResult.Track -> SongRow(row.song, songLine(row.song), playback, open) {
                IosPlayback.play(songs, songs.indexOf(row.song).coerceAtLeast(0), "Search")
            }
            is SearchResult.Browse -> BrowseRow(row.item, open)
        }
    }
}

private fun songLine(song: Song) =
    listOfNotNull(if (song.isVideo) "Video" else "Song", song.artist.ifBlank { null }, song.durationText).joinToString(" · ")

@Composable
private fun Label(text: String) {
    Text(
        text, color = LocalIosColors.current.on3, fontSize = 15.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
    )
}

/** The top result's card: its cover, name and kind, with Play and Shuffle. */
@Composable
private fun TopResult(top: SearchResult, songs: List<Song>, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    val scope = rememberCoroutineScope()
    val artist = (top as? SearchResult.Browse)?.item
    val song = (top as? SearchResult.TopTrack)?.song
    var busy by remember { mutableStateOf(false) }
    // An artist plays their top songs; a song plays itself, then the other songs found.
    fun start(shuffle: Boolean) {
        if (artist != null) {
            if (busy) return
            busy = true
            scope.launch {
                YtMusicRepository.artistPage(artist.browseId).onSuccess { page ->
                    val list = if (shuffle) page.songs.shuffled() else page.songs
                    if (list.isNotEmpty()) IosPlayback.play(list, 0, artist.title)
                }
                busy = false
            }
        } else if (song != null) {
            val list = if (shuffle) listOf(song) + (songs - song).shuffled() else songs
            IosPlayback.play(list, list.indexOf(song).coerceAtLeast(0), "Search")
        }
    }
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(colors.card)
            .clickable(onClickLabel = artist?.title ?: song?.title) {
                if (artist != null) open(artist.target()) else start(shuffle = false)
            }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = artist?.thumbnailUrl ?: song?.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(96.dp).clip(if (artist != null) CircleShape else RoundedCornerShape(12.dp)).background(colors.tile),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(artist?.title ?: song?.title.orEmpty(), color = colors.on, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                if (artist != null) artist.subtitle.ifBlank { "Artist" } else listOfNotNull("Song", song?.artist).joinToString(" · "),
                color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallPill(Icons.Rounded.PlayArrow, "Play", white = true) { start(shuffle = false) }
                SmallPill(Icons.Rounded.Shuffle, "Shuffle", white = false) { start(shuffle = true) }
            }
        }
    }
}

@Composable
private fun SmallPill(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, white: Boolean, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        Modifier.heightIn(min = 44.dp).let { if (white) it.clip(CircleShape).background(colors.on) else it.glass(CircleShape) }
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (white) colors.background else colors.on
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}
