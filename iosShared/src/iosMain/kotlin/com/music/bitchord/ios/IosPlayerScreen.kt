package com.music.bitchord.ios

import com.music.bitchord.ui.LyricsProviderState
import coil3.request.ImageRequest
import coil3.compose.LocalPlatformContext
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Airplay
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.settings.NowPlayingLayout
import com.music.bitchord.ui.player.AlternatePlayer
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.playerArtPx
import com.music.bitchord.ui.player.RepeatModes
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import platform.AVKit.AVRoutePickerView
import platform.UIKit.UIColor
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitView
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** What the player shows over its controls: the cover, the lyrics, or the queue. */
private enum class PlayerView { MAIN, LYRICS, QUEUE }

/**
 * The player, as designed: a blurred copy of the cover behind it, the grabber and a close button,
 * "Playing from", the cover (or the lyrics, or the queue on a glass panel), the song with its
 * heart, the progress line with the stream's quality, the Automix line, the controls, and
 * Lyrics / Output / Queue along the bottom.
 */
@Composable
internal fun IosPlayerScreen(playback: IosPlayback.State, open: (DetailTarget) -> Unit, onClose: () -> Unit) {
    val song = playback.song
    LaunchedEffect(song == null) { if (song == null) onClose() } // the queue went away under the player
    if (song == null) return
    val colors = LocalIosColors.current
    val reduceBlur by IosReduce.blur.collectAsState()
    var view by remember { mutableStateOf(PlayerView.MAIN) }
    var pipelineOpen by remember { mutableStateOf(false) }
    // The drawer frosts the player under it.
    val pipelineHaze = remember { HazeState() }
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    // The side insets too (an iPad in landscape, a cutout): the player sits outside the tabs' inset box.
    val sides = WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal).asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.background).pullDownToClose(onClose)) {
        val windowWidth = maxWidth
        // The width the player's content has, inside the side insets and its own margins.
        val contentWidth = maxWidth - sides.calculateStartPadding(layoutDirection) - sides.calculateEndPadding(layoutDirection) - 48.dp
        val short = maxHeight < SHORT_HEIGHT
        // A window too short for the cover above the controls (a short, wide iPad window; the iPhone
        // app is portrait only): the cover or panel goes beside them, if both columns have room.
        val twoColumns = short && maxWidth > maxHeight && (contentWidth - 24.dp) / 2 >= MIN_COLUMN
        // Short and narrow too (the smallest iPad window): one column that scrolls, the cover sized to fit.
        val scrolls = short && !twoColumns
        val landscapeWide = !short && maxWidth > maxHeight && maxWidth >= 900.dp
        val sideways = maxWidth > maxHeight
        Box(Modifier.fillMaxSize().hazeSource(pipelineHaze)) {
        val layout by IosPlayerSettings.nowPlayingLayout.collectAsState()
        if (layout != NowPlayingLayout.DEFAULT) {
            CompositionLocalProvider(LocalOpenPipeline provides { pipelineOpen = true }) {
                StyledPlayer(layout, song, playback, view, { view = it }, landscape = sideways, open, onClose)
            }
        } else {
        Backdrop(song, reduceBlur)
        // Large text grows only so far, as in the bars: the controls keep their room.
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f)),
            // The player's glass tints the backdrop, already blurred: no blur of the screen hidden under the player.
            LocalGlassOverBlur provides true,
            LocalOpenPipeline provides { pipelineOpen = true },
        ) {
            Column(
                Modifier.fillMaxSize()
                    .padding(top = insets.calculateTopPadding() + windowControlsInset(), bottom = insets.calculateBottomPadding() + 8.dp)
                    .padding(start = sides.calculateStartPadding(layoutDirection), end = sides.calculateEndPadding(layoutDirection))
                    .padding(horizontal = 24.dp),
            ) {
                // The grabber: a tap closes the player, as the pull does.
                Box(
                    Modifier.fillMaxWidth().height(32.dp)
                        .semantics { onClick(label = "Close the player") { onClose(); true } }
                        .pointerInput(Unit) { detectTapGestures { onClose() } },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(width = 36.dp, height = 5.dp).clip(CircleShape).background(colors.on.copy(alpha = 0.35f))) }
                val toggle = { it: PlayerView -> view = if (view == it) PlayerView.MAIN else it }
                if (twoColumns) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            when (view) {
                                PlayerView.MAIN -> Cover(song, windowWidth / 2)
                                PlayerView.LYRICS -> LyricsView(song, playback)
                                PlayerView.QUEUE -> QueuePanel(playback)
                            }
                        }
                        // Scrolls when a small window and large text leave too little height for it all.
                        Column(Modifier.weight(1f).fillMaxHeight().scrollsIfOverflowing(), verticalArrangement = Arrangement.Center) {
                            if (view == PlayerView.MAIN) TopBar(song, open, onClose) else CompactHeader(song, open)
                            Spacer(Modifier.height(12.dp))
                            if (view == PlayerView.MAIN) TitleRow(song, open)
                            PlayerControls(playback, view, toggle)
                        }
                    }
                } else if (landscapeWide && view != PlayerView.MAIN) {
                    // A wide landscape iPad: the player on the left, the lyrics or queue beside it.
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                        Column(Modifier.width(minOf(460.dp, windowWidth * 0.4f)).fillMaxHeight()) {
                            TopBar(song, open, onClose)
                            Spacer(Modifier.height(12.dp))
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Cover(song, 460.dp) }
                            Spacer(Modifier.height(16.dp))
                            TitleRow(song, open)
                            PlayerControls(playback, view, toggle, full = true)
                        }
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            if (view == PlayerView.LYRICS) LyricsView(song, playback) else QueuePanel(playback)
                        }
                    }
                } else if (scrolls) {
                    // Short and narrow (the smallest iPad window): one column. The cover, or the lyrics
                    // or queue, gets the height the rest leaves (the controls always show), down to a
                    // floor; past that (large text) it all scrolls.
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val region = maxHeight
                        Column(Modifier.fillMaxSize().scrollsIfOverflowing()) {
                            if (view == PlayerView.MAIN) {
                                FitMiddle(
                                    region, MIN_COVER, contentWidth,
                                    top = { Column { TopBar(song, open, onClose); Spacer(Modifier.height(8.dp)) } },
                                    middle = { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Cover(song, contentWidth) } },
                                    bottom = {
                                        Column {
                                            Spacer(Modifier.height(10.dp))
                                            TitleRow(song, open)
                                            PlayerControls(playback, view, toggle, tight = true)
                                        }
                                    },
                                )
                            } else {
                                FitMiddle(
                                    region, MIN_PANEL, region,
                                    top = { Column { CompactHeader(song, open); Spacer(Modifier.height(12.dp)) } },
                                    middle = {
                                        Box(Modifier.fillMaxSize()) {
                                            if (view == PlayerView.LYRICS) LyricsView(song, playback) else QueuePanel(playback)
                                        }
                                    },
                                    bottom = {
                                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            Column(Modifier.widthIn(max = CONTROLS_MAX)) { PlayerControls(playback, view, toggle, tight = true) }
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else {
                    if (view == PlayerView.MAIN) {
                        TopBar(song, open, onClose)
                        Spacer(Modifier.height(16.dp))
                        // The cover, as large as the room left for it allows.
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Cover(song, windowWidth) }
                        Spacer(Modifier.height(20.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(Modifier.widthIn(max = CONTROLS_MAX)) { TitleRow(song, open) }
                        }
                    } else {
                        CompactHeader(song, open)
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (view == PlayerView.LYRICS) LyricsView(song, playback) else QueuePanel(playback)
                        }
                    }
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(Modifier.widthIn(max = CONTROLS_MAX)) { PlayerControls(playback, view, toggle) }
                    }
                }
            }
        }
        }
        }
        if (pipelineOpen) IosAudioPipelineDrawer(pipelineHaze) { pipelineOpen = false }
    }
}

/**
 * Vinyl or Poster: the shared layout, with this player's lyrics, queue, quality badge and
 * Lyrics / Output / Queue row in it, and the same "…" menu.
 */
@Composable
private fun StyledPlayer(
    layout: NowPlayingLayout,
    song: Song,
    playback: IosPlayback.State,
    view: PlayerView,
    setView: (PlayerView) -> Unit,
    landscape: Boolean,
    open: (DetailTarget) -> Unit,
    onClose: () -> Unit,
) {
    val lyrics = rememberIosLyrics(song, playback.durationMs, playback.loading)
    val reduceAnimation by IosReduce.motion.collectAsState()
    val account by IosAccount.state.collectAsState()
    val overrides by LikeState.overrides.collectAsState()
    val liked = overrides[song.videoId] == LikeStatus.LIKE
    val menu = songMenuItems(song, open)
    var menuOpen by remember { mutableStateOf(false) }
    val hasNext = playback.current + 1 < playback.queue.size || playback.repeatMode == RepeatModes.ALL
    val toggle = { it: PlayerView -> setView(if (view == it) PlayerView.MAIN else it) }
    // Vinyl and Poster are always dark, over the cover's colour: this player's own pieces in them
    // (lyrics, queue, the bottom row) take the dark theme's colours, in Light too.
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalIosColors provides DarkIosColors) {
        AlternatePlayer(
            layout = layout,
            song = song,
            previousSong = playback.queue.getOrNull(playback.current - 1),
            nextSong = playback.queue.getOrNull(playback.current + 1),
            durationMs = playback.durationMs,
            position = IosPlayback.position,
            isPlaying = playback.playing,
            isLoading = playback.loading,
            liked = liked,
            previousEnabled = true,
            nextEnabled = hasNext,
            lyricLines = lyrics.lines?.filterNot { it.isGap },
            lyricsUnavailable = lyrics.unavailable,
            lyricsOpen = view == PlayerView.LYRICS,
            queueOpen = view == PlayerView.QUEUE,
            landscape = landscape,
            reduceAnimation = reduceAnimation,
            onSeek = { IosPlayback.seekTo(it) },
            // A like means something only signed in, and only for a song YouTube knows.
            onFavorite = { if (canLike(song, account.signedIn)) rate(song, liked) },
            onPrevious = { IosPlayback.previous() },
            onPlayPause = { IosPlayback.toggle() },
            onNext = { IosPlayback.next() },
            onMenu = { if (menu.isNotEmpty()) menuOpen = true },
            onOpenLyrics = { setView(PlayerView.LYRICS) },
            onDismissPane = { setView(PlayerView.MAIN) },
            onOpenAlbum = { id -> open(DetailTarget(id, song.albumName.orEmpty(), song.artist, song.thumbnailUrl, BrowseType.ALBUM)) },
            onOpenArtist = { id, name -> id?.let { open(DetailTarget(it, name, "", null, BrowseType.ARTIST)) } },
            lyricsPane = { LyricsView(song, playback) },
            queuePane = { QueuePanel(playback) },
            quality = { QualityBadge() },
            // These layouts have no Shuffle of their own; the queue, when open, shows its toggle.
            // Large text grows only so far here, as in the default player: the row keeps its room.
            actions = {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))) {
                    BottomRow(view, toggle, shuffle = playback.shuffle.takeIf { view != PlayerView.QUEUE })
                }
            },
        )
        }
        if (view == PlayerView.MAIN) {
            // The record takes drags, up to the top: this band over the handle is the grabber, as in
            // the default player. A tap closes; a pull, not taken here, reaches pullDownToClose.
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            Box(
                Modifier.align(Alignment.TopCenter).width(if (landscape) 96.dp else GRABBER_WIDTH).height(top + 44.dp)
                    .semantics { onClick(label = "Close the player") { onClose(); true } }
                    .pointerInput(Unit) { detectTapGestures { onClose() } },
            )
        }
        // The menu opens beside the "…" button, which sits on the right, around the middle.
        Box(Modifier.align(Alignment.CenterEnd).padding(end = 16.dp)) {
            SongMenu(menu, menuOpen) { menuOpen = false }
        }
    }
}

/** Narrower than the record's tonearm leaves free at the top right; sideways, the layout's own 96dp handle. */
private val GRABBER_WIDTH = 200.dp

/** Opens the audio pipeline drawer; the quality badge, deep in the seek bar, calls it. */
private val LocalOpenPipeline = staticCompositionLocalOf<() -> Unit> { {} }

/** Below this height the cover can't sit above the controls: two columns, or one that scrolls. */
private val SHORT_HEIGHT = 520.dp

/**
 * Scrolls only when its content is taller than it: a column that fits takes no drags, so the
 * player's pull down to close still works from it.
 */
@Composable
private fun Modifier.scrollsIfOverflowing(): Modifier {
    val scroll = rememberScrollState()
    return verticalScroll(scroll, enabled = scroll.maxValue > 0)
}

/** The smallest the cover gets in a short, narrow window before the player scrolls instead. */
private val MIN_COVER = 64.dp

/** The same for the lyrics or the queue there: room for a row or two. */
private val MIN_PANEL = 120.dp

/**
 * [top], [middle] and [bottom] down a column [region] tall: the middle gets the height the other
 * two leave, kept within [min]..[max]. Measured in one pass (no frame drawn with an old guess).
 * Taller than [region] when the middle is at [min]: the caller scrolls then. It has no intrinsic
 * measurements: never put it under IntrinsicSize (a lazy list in the middle would throw).
 */
@Composable
private fun FitMiddle(
    region: androidx.compose.ui.unit.Dp,
    min: androidx.compose.ui.unit.Dp,
    max: androidx.compose.ui.unit.Dp,
    top: @Composable () -> Unit,
    middle: @Composable () -> Unit,
    bottom: @Composable () -> Unit,
) {
    androidx.compose.ui.layout.Layout(
        content = { Box { top() }; Box { middle() }; Box { bottom() } },
        modifier = Modifier.fillMaxWidth(),
    ) { parts, constraints ->
        val width = constraints.maxWidth
        val loose = androidx.compose.ui.unit.Constraints(minWidth = width, maxWidth = width)
        val upper = parts[0].measure(loose)
        val lower = parts[2].measure(loose)
        val low = min.roundToPx()
        val height = (region.roundToPx() - upper.height - lower.height).coerceIn(low, max.roundToPx().coerceAtLeast(low))
        val mid = parts[1].measure(androidx.compose.ui.unit.Constraints.fixed(width, height))
        layout(width, upper.height + height + lower.height) {
            upper.place(0, 0)
            mid.place(0, upper.height)
            lower.place(0, upper.height + height)
        }
    }
}

/** Each of the two columns needs this much: the controls' row is about 300 wide, and the titles some more. */
private val MIN_COLUMN = 320.dp

/** The seek bar and controls never stretch past this on a wide iPad. */
private val CONTROLS_MAX = 560.dp

/** The seek bar, the Automix line, the controls, and Lyrics / Output / Queue. */
@Composable
private fun ColumnScope.PlayerControls(
    playback: IosPlayback.State,
    view: PlayerView,
    toggle: (PlayerView) -> Unit,
    full: Boolean = view == PlayerView.MAIN,
    // A short, narrow window: no room kept for an Automix line that isn't there, and less air.
    tight: Boolean = false,
) {
    Spacer(Modifier.height(4.dp))
    SeekBar(playback.durationMs, showQuality = full)
    AutomixLine(playback, keepRoom = !tight && view == PlayerView.MAIN)
    Controls(playback, full = full)
    Spacer(Modifier.height(if (tight) 4.dp else 12.dp))
    BottomRow(view, toggle)
}

/**
 * The backdrop: the cover, blurred (only dimmed with Reduce dynamic blur), under a veil of the
 * theme. Decoded small (it is blurred anyway: a local file's 3000px cover would cost ~30 MB at
 * screen size), and on its own layer so the seek bar's ticks never redraw the blur.
 */
@Composable
private fun Backdrop(song: Song, reduceBlur: Boolean) {
    val colors = LocalIosColors.current
    val context = LocalPlatformContext.current
    val request = remember(song.thumbnailUrl) { ImageRequest.Builder(context).data(song.thumbnailUrl).size(BACKDROP_PX).build() }
    // Light veils more: dark text must read over a dark cover.
    val veil = if (colors.dark) listOf(0.45f, 0.7f) else listOf(0.65f, 0.85f)
    Box(Modifier.fillMaxSize().graphicsLayer()) {
        AsyncImage(
            model = request, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().alpha(if (reduceBlur) 0.35f else 0.8f).let { if (reduceBlur) it else it.blur(90.dp) },
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(veil.map { colors.background.copy(alpha = it) })))
    }
}

private const val BACKDROP_PX = 128

/** The cover at the size it is drawn; the blurred backdrop makes do with the small one. */
@Composable
private fun Cover(song: Song, width: androidx.compose.ui.unit.Dp) {
    val colors = LocalIosColors.current
    val density = LocalDensity.current.density
    val art = remember(song.videoId, width) { song.artworkAt(playerArtPx(width.value, density)) ?: song.thumbnailUrl }
    AsyncImage(
        model = art, contentDescription = song.title, contentScale = ContentScale.Crop,
        // Square, as large as the box allows either way (a narrow column or a short one).
        modifier = Modifier.aspectRatio(1f)
            .shadow(24.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(colors.tile),
    )
}

@Composable
private fun TopBar(song: Song, open: (DetailTarget) -> Unit, onClose: () -> Unit) {
    val colors = LocalIosColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlassRoundButton(Icons.Rounded.ExpandMore, "Close the player", onClick = onClose)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            song.playbackSource?.takeIf { it.isNotBlank() }?.let { from ->
                Text("PLAYING FROM", color = colors.on2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                Text(from, color = colors.on, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SongMenuButton(song, open)
    }
}

/** The song's "…": Download or Remove, Go to album, Go to artist. */
@Composable
private fun SongMenuButton(song: Song, open: (DetailTarget) -> Unit) {
    val items = songMenuItems(song, open)
    if (items.isEmpty()) {
        Spacer(Modifier.size(44.dp)) // keeps "Playing from" centred
        return
    }
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlassRoundButton(Icons.Rounded.MoreHoriz, "More") { expanded = true }
        SongMenu(items, expanded) { expanded = false }
    }
}

/** The song's menu, anchored to whatever holds it. */
@Composable
private fun SongMenu(items: List<Pair<String, () -> Unit>>, expanded: Boolean, onDismiss: () -> Unit) {
    CountPopup(expanded)
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        items.forEach { (label, act) -> DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); act() }) }
    }
}

/** Download or remove it, go to its album, go to its artist: what applies to this song. */
@Composable
private fun songMenuItems(song: Song, open: (DetailTarget) -> Unit): List<Pair<String, () -> Unit>> {
    val downloaded by IosDownloads.songs.collectAsState()
    val busy by IosDownloads.busy.collectAsState()
    val failed by IosDownloads.failed.collectAsState()
    val isDownloaded = downloaded.any { it.videoId == song.videoId }
    return buildList {
        if (song.localPath == null) when {
            song.videoId in busy -> Unit
            isDownloaded -> add("Remove download" to { IosDownloads.remove(song.videoId) })
            // The last try failed: said so, and the item tries again.
            song.videoId in failed -> add("Download again (last try failed)" to { IosDownloads.download(song) })
            else -> add("Download" to { IosDownloads.download(song) })
        }
        song.albumId?.let { id -> add("Go to album" to { open(DetailTarget(id, song.albumName.orEmpty(), song.artist, song.thumbnailUrl, BrowseType.ALBUM)) }) }
        song.artistId?.let { id -> add("Go to artist" to { open(DetailTarget(id, song.artist, "", null, BrowseType.ARTIST)) }) }
    }
}

@Composable
private fun TitleRow(song: Song, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The song's lines as one target (taller than the artist line alone): they lead to the artist.
        Column(
            Modifier.weight(1f).heightIn(min = 44.dp).then(
                song.artistId?.let { id ->
                    Modifier.clickable(onClickLabel = "Go to ${song.artist}") { open(DetailTarget(id, song.artist, "", null, BrowseType.ARTIST)) }
                } ?: Modifier,
            ),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(song.title, color = colors.on, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, color = colors.on2, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LikeButton(song)
    }
}

/** The heart: a like on YouTube Music. Only signed in, where it means something. */
@Composable
private fun LikeButton(song: Song) {
    val account by IosAccount.state.collectAsState()
    val overrides by LikeState.overrides.collectAsState()
    if (!canLike(song, account.signedIn)) return
    val liked = overrides[song.videoId] == LikeStatus.LIKE
    GlassRoundButton(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, if (liked) "Remove like" else "Like") { rate(song, liked) }
}

/** Turns [song]'s like on, or off when it is [liked]; the lock screen's heart too. */
internal fun rate(song: Song, liked: Boolean) {
    val next = if (liked) LikeStatus.INDIFFERENT else LikeStatus.LIKE
    LikeState.set(song.videoId, next)
    likeScope.launch {
        // A rating YouTube refused is put back, so the heart never shows what the account lacks.
        YtMusicRepository.rate(song.videoId, next).onFailure { LikeState.set(song.videoId, if (liked) LikeStatus.LIKE else LikeStatus.INDIFFERENT) }
    }
}

/** Ratings outlive the player being closed mid-request. */
private val likeScope = MainScope()

/** The lyrics' and queue's header: a small cover, the song, its heart and "…". */
@Composable
private fun CompactHeader(song: Song, open: (DetailTarget) -> Unit) {
    val colors = LocalIosColors.current
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(
            model = song.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(colors.tile),
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(song.title, color = colors.on, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, color = colors.on2, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LikeButton(song)
        Spacer(Modifier.width(10.dp))
        SongMenuButton(song, open)
    }
}

/**
 * The progress line: drag or tap to seek; elapsed and remaining under it, with the stream's
 * quality between them on the main view. Reads the position itself, so a tick redraws only this.
 */
@Composable
private fun SeekBar(durationMs: Long, showQuality: Boolean) {
    val colors = LocalIosColors.current
    var dragging by remember { mutableStateOf<Float?>(null) }
    val positionMs = IosPlayback.position.positionMs
    val fraction = dragging ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val track = colors.on.copy(alpha = 0.25f)
    val done = colors.on
    Column(Modifier.fillMaxWidth().graphicsLayer()) {
    Box(
        Modifier.fillMaxWidth().height(44.dp)
            // VoiceOver: the position as a value, and adjustable.
            .semantics {
                contentDescription = "Position"
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { IosPlayback.seekFraction(it.coerceIn(0f, 1f)); true }
            }
            .pointerInput(durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let(IosPlayback::seekFraction); dragging = null },
                    onDragCancel = { dragging = null },
                ) { change, _ ->
                    change.consume()
                    dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            }
            .pointerInput(durationMs) { detectTapGestures { IosPlayback.seekFraction((it.x / size.width).coerceIn(0f, 1f)) } }
            .drawBehind {
                val h = if (dragging != null) 8.dp.toPx() else 5.dp.toPx()
                val top = (size.height - h) / 2
                drawRoundRect(track, Offset(0f, top), Size(size.width, h), CornerRadius(h / 2))
                drawRoundRect(done, Offset(0f, top), Size(size.width * fraction, h), CornerRadius(h / 2))
            },
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(if (durationMs > 0) (fraction * durationMs).toLong() else positionMs), color = colors.on2, fontSize = 12.sp, maxLines = 1, softWrap = false)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { if (showQuality) QualityBadge() }
        Text(
            if (durationMs > 0) "−" + clock(durationMs - (fraction * durationMs).toLong()) else "",
            color = colors.on2, fontSize = 12.sp, maxLines = 1, softWrap = false,
        )
    }
    if (showQuality) NerdStats()
    }
}

/** What the file playing is, as the engine reports it: "AAC · 44.1 kHz", "FLAC · 24-bit · 96 kHz". */
@Composable
private fun QualityBadge() {
    val colors = LocalIosColors.current
    val route by IosPlayback.route.collectAsState()
    val r = route ?: return
    if (r.sourceCodec.isBlank()) return
    val text = listOfNotNull(
        r.sourceCodec,
        r.sourceBits.takeIf { it > 0 }?.let { "$it-bit" },
        r.sourceRateHz.takeIf { it > 0 }?.let { khz(it) },
    ).joinToString(" · ")
    Text(
        text, color = colors.on2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = 6.dp).clip(CircleShape)
            .clickable(onClickLabel = "Audio details", role = Role.Button, onClick = LocalOpenPipeline.current)
            .border(1.dp, colors.on.copy(alpha = 0.25f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** Settings' "Stats for nerds": the path the sound takes, in one line under the time. */
@Composable
private fun NerdStats() {
    val on by IosPlayerSettings.showNerdStats.collectAsState()
    val route by IosPlayback.route.collectAsState()
    val r = route
    if (!on || r == null || r.sourceCodec.isBlank()) return
    fun side(rate: Int, channels: Int) = listOfNotNull(rate.takeIf { it > 0 }?.let(::khz), channels.takeIf { it > 0 }?.let { "${it}ch" }).joinToString(" ")
    val text = listOfNotNull(
        "${r.sourceCodec} ${side(r.sourceRateHz, r.sourceChannels)} → ${side(r.outputRateHz, r.outputChannels)}".trim(),
        r.ioBufferMs.takeIf { it > 0 }?.let { "buffer ${(it * 10).toInt() / 10.0} ms" },
        r.portName.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    Text(
        text, color = LocalIosColors.current.on2, fontSize = 11.sp, maxLines = 1, softWrap = false,
        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
    )
}

private fun khz(hz: Int): String {
    val tenths = (hz + 50) / 100
    return if (tenths % 10 == 0) "${tenths / 10} kHz" else "${tenths / 10}.${tenths % 10} kHz"
}

private fun clock(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000).toInt()
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/** What happens at the end of this song: Automix or a crossfade into the next, named. */
@Composable
private fun AutomixLine(playback: IosPlayback.State, keepRoom: Boolean = true) {
    val colors = LocalIosColors.current
    val next = playback.queue.getOrNull(playback.current + 1)
        ?: playback.queue.firstOrNull()?.takeIf { playback.repeatMode == RepeatModes.ALL && playback.queue.size > 1 }
    val text = when {
        next == null || playback.repeatMode == RepeatModes.ONE -> null
        playback.automix -> "AutoMix · blends into “${next.title}”"
        playback.crossfadeSeconds > 0 -> "Crossfade ${playback.crossfadeSeconds} s into “${next.title}”"
        else -> null
    }
    if (text == null && !keepRoom) return
    Box(Modifier.fillMaxWidth().heightIn(min = 28.dp), contentAlignment = Alignment.Center) {
        if (text != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = colors.on2, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(text, color = colors.on2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Shuffle, previous, play/pause, next, repeat; the lyrics and queue views keep only the middle three. */
@Composable
private fun Controls(playback: IosPlayback.State, full: Boolean) {
    val colors = LocalIosColors.current
    val hasNext = playback.current + 1 < playback.queue.size || playback.repeatMode == RepeatModes.ALL
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    // Too narrow for all five (Slide Over): Shuffle and Repeat stay in the queue's toggles, and
    // Previous, Play and Next always show.
    val full = full && maxWidth >= FULL_CONTROLS
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = if (full) Arrangement.SpaceBetween else Arrangement.spacedBy(if (maxWidth >= 260.dp) 28.dp else 12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (full) ControlIcon(Icons.Rounded.Shuffle, if (playback.shuffle) "Shuffle on" else "Shuffle off", 26.dp, active = playback.shuffle) { IosPlayback.toggleShuffle() }
        ControlIcon(Icons.Rounded.SkipPrevious, "Previous", 44.dp) { IosPlayback.previous() }
        val size = if (full) 80.dp else 64.dp
        Box(
            Modifier.size(size).clip(CircleShape).background(colors.on)
                .clickable(onClickLabel = if (playback.playing) "Pause" else "Play", role = Role.Button) { IosPlayback.toggle() },
            contentAlignment = Alignment.Center,
        ) {
            if (playback.loading) {
                CircularProgressIndicator(Modifier.size(size / 2.5f), color = colors.background, strokeWidth = 3.dp)
            } else {
                Icon(
                    if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (playback.playing) "Pause" else "Play", tint = colors.background, modifier = Modifier.size(size / 2),
                )
            }
        }
        ControlIcon(Icons.Rounded.SkipNext, "Next", 44.dp, enabled = hasNext) { IosPlayback.next() }
        if (full) {
            val repeat = playback.repeatMode
            ControlIcon(
                if (repeat == RepeatModes.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                when (repeat) { RepeatModes.ONE -> "Repeat one"; RepeatModes.ALL -> "Repeat all"; else -> "Repeat off" },
                26.dp, active = repeat != RepeatModes.OFF,
            ) { IosPlayback.cycleRepeat() }
        }
    }
    }
}

/** Shuffle 44, Previous 60, Play 80, Next 60, Repeat 44, and some air between. */
private val FULL_CONTROLS = 300.dp

/** A bare control icon; a toggle is full strength when on and dim when off; a dead end is faded. */
@Composable
private fun ControlIcon(icon: ImageVector, label: String, size: androidx.compose.ui.unit.Dp, active: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Box(
        Modifier.size((size + 16.dp).coerceAtLeast(44.dp)).clip(CircleShape)
            .then(if (enabled) Modifier.clickable(onClickLabel = label, role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = if (!enabled) colors.on.copy(alpha = 0.25f) else if (active) colors.on else colors.on.copy(alpha = 0.5f), modifier = Modifier.size(size))
    }
}

/**
 * Lyrics, the output and the queue; the view shown has its button filled. With [shuffle] (on or
 * off), Shuffle too, for the players whose controls lack it.
 */
@Composable
private fun BottomRow(view: PlayerView, toggle: (PlayerView) -> Unit, shuffle: Boolean? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ViewButton(Icons.Rounded.Lyrics, "Lyrics", view == PlayerView.LYRICS) { toggle(PlayerView.LYRICS) }
        if (shuffle == null) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { OutputPill() }
        } else {
            BoxWithConstraints(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                // Too narrow beside Shuffle for even a short name (a small iPad window): the icon alone.
                OutputPill(iconOnly = maxWidth < 64.dp + 56.dp * LocalDensity.current.fontScale)
            }
            ShuffleButton(shuffle)
            Spacer(Modifier.width(8.dp))
        }
        ViewButton(Icons.AutoMirrored.Rounded.QueueMusic, "Queue", view == PlayerView.QUEUE) { toggle(PlayerView.QUEUE) }
    }
}

@Composable
private fun ShuffleButton(on: Boolean) {
    val colors = LocalIosColors.current
    Box(
        Modifier.size(44.dp).then(if (on) Modifier.clip(CircleShape).background(colors.on) else Modifier.glass(CircleShape))
            .toggleable(value = on, role = Role.Switch) { IosPlayback.toggleShuffle() },
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.Shuffle, "Shuffle", tint = if (on) colors.background else colors.on, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun ViewButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Box(
        Modifier.size(44.dp).then(if (selected) Modifier.clip(CircleShape).background(colors.on) else Modifier.glass(CircleShape))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { onClick(label = if (selected) "Hide ${label.lowercase()}" else label) { onClick(); true } },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = if (selected) colors.background else colors.on, modifier = Modifier.size(22.dp)) }
}

/**
 * Where the sound goes, named ("iPhone", "AirPods"…). The tap lands on iOS's own route picker
 * (the one Control Center shows), laid unseen over the pill: it opens only from a real touch.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun OutputPill(iconOnly: Boolean = false) {
    val colors = LocalIosColors.current
    val route by IosPlayback.route.collectAsState()
    val name = route?.let { if (it.builtIn) deviceName else it.portName.ifBlank { null } } ?: deviceName
    // The picker lies above Compose: while a menu is open over the pill it would take that menu's taps.
    val popups by PlayerPopups.open.collectAsState()
    Box {
        Row(
            Modifier.height(44.dp).glass(CircleShape).padding(horizontal = if (iconOnly) 12.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Airplay, if (iconOnly) name else null, tint = colors.on, modifier = Modifier.size(20.dp))
            if (!iconOnly) Spacer(Modifier.width(8.dp))
            if (!iconOnly) Text(name, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
        }
        if (popups == 0) UIKitView(
            factory = {
                AVRoutePickerView().apply {
                    setBackgroundColor(UIColor.clearColor)
                    setTintColor(UIColor.clearColor)
                    setActiveTintColor(UIColor.clearColor)
                }
            },
            modifier = Modifier.matchParentSize(),
            // Its own touches straight away: it is a button, nothing under it scrolls.
            properties = UIKitInteropProperties(
                interactionMode = UIKitInteropInteractionMode.NonCooperative,
                isNativeAccessibilityEnabled = true,
                placedAsOverlay = true,
            ),
        )
    }
}

/** Menus open over the player now: the output picker stands aside while there are any. */
private object PlayerPopups {
    val open = kotlinx.coroutines.flow.MutableStateFlow(0)
}

/** Counts [expanded] as an open popup for as long as it is. */
@Composable
private fun CountPopup(expanded: Boolean) {
    if (expanded) DisposableEffect(Unit) {
        PlayerPopups.open.value++
        onDispose { PlayerPopups.open.value-- }
    }
}

// ---- Lyrics ----------------------------------------------------------------------------------

/**
 * The lyrics: the line being sung bright, the others dimmed (and, with Blur lyrics on, blurred by
 * their distance from it); the list keeps the current line in view. A tap on a line seeks to it.
 */
@Composable
private fun LyricsView(song: Song, playback: IosPlayback.State) {
    val colors = LocalIosColors.current
    val lyrics = rememberIosLyrics(song, playback.durationMs, playback.loading)
    val blurLines by IosPlayerSettings.lyricsBlur.collectAsState()
    val reduceBlur by IosReduce.blur.collectAsState()
    val lines = lyrics.lines?.filterNot { it.isGap }
    Column(Modifier.fillMaxSize()) {
        lyrics.source?.let { source ->
            Row(
                Modifier.clip(CircleShape).glass(CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Lyrics, null, tint = colors.on, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                val synced = lines.orEmpty().any { it.timeMs > 0 }
                Text(if (synced) "Synced lyrics · ${source.label}" else "Lyrics · ${source.label}", color = colors.on, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
        }
        when {
            lines == null && !lyrics.unavailable -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = colors.on) }
            lines.isNullOrEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                // Every provider asked failed to answer: not the same as a song with no lyrics.
                val failed = lyrics.providerStates.isNotEmpty() && lyrics.providerStates.values.all {
                    it == LyricsProviderState.UNAVAILABLE || it == LyricsProviderState.API_KEY_REQUIRED
                }
                Text(
                    when {
                        failed && lyrics.providerStates.values.all { it == LyricsProviderState.API_KEY_REQUIRED } ->
                            "Lyrics for this song need a lyrics source that isn't set up yet."
                        failed -> "Lyrics couldn't be loaded. Check the connection."
                        else -> "No lyrics for this song."
                    },
                    color = colors.on2, fontSize = 17.sp, textAlign = TextAlign.Center,
                )
            }
            else -> SyncedLines(lines, blur = blurLines && !reduceBlur)
        }
    }
}

@Composable
private fun SyncedLines(lines: List<LyricLine>, blur: Boolean) {
    val colors = LocalIosColors.current
    val synced = remember(lines) { lines.any { it.timeMs > 0 } }
    val list = rememberLazyListState()
    val current by remember(lines) {
        derivedStateOf { if (!synced) -1 else lines.indexOfLast { it.timeMs <= IosPlayback.position.positionMs + LEAD_MS } }
    }
    val reduceAnimation by IosReduce.motion.collectAsState()
    // The current line rides a little below the top, as Apple Music's does (a jump with Reduce animation).
    LaunchedEffect(current) {
        if (current < 0) return@LaunchedEffect
        val to = (current - 1).coerceAtLeast(0)
        if (reduceAnimation) list.scrollToItem(to) else list.animateScrollToItem(to)
    }
    LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(lines) { i, line ->
            val distance = if (current < 0) 0 else abs(i - current)
            val now = i == current || !synced
            Text(
                line.text,
                color = if (now) colors.on else colors.on.copy(alpha = 0.4f),
                fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth()
                    .then(if (blur && !now) Modifier.blur((distance.coerceAtMost(3) * 1.5f).dp) else Modifier)
                    .then(if (synced) Modifier.clickable(onClickLabel = "Play from this line") { IosPlayback.seekTo(line.timeMs) } else Modifier),
            )
        }
        item { Spacer(Modifier.height(160.dp)) }
    }
}

/** Lines light up this much before their time: the eye leads the ear. */
internal const val LEAD_MS = 250L

// ---- Queue -----------------------------------------------------------------------------------

/**
 * Up next on a glass panel: Shuffle, Repeat and Autoplay, the playing song first, then the rest.
 * A tap plays one; its handle drags it to a new place; a long press removes it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueuePanel(playback: IosPlayback.State) {
    val colors = LocalIosColors.current
    val list = rememberLazyListState()
    val rowPx = with(LocalDensity.current) { QUEUE_ROW.toPx() }
    var dragIndex by remember { mutableIntStateOf(-1) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // The row a menu is open for, by place and song: both must still hold when it acts.
    var menuFor by remember { mutableStateOf<Pair<Int, String>?>(null) }
    // The playing track moved: a menu open for a row may now be over another song.
    LaunchedEffect(playback.current) { menuFor = null }
    CountPopup(menuFor != null)
    val start = playback.current.coerceAtLeast(0)
    val upcoming = playback.queue.drop(start)
    // Up next, the toggles and where it plays from: above the rows, or (a short window) the
    // list's first item, so the rows get the panel's little height once it scrolls away.
    val header = @Composable {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Up next", color = colors.on, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (upcoming.size > 1) {
                Box(
                    Modifier.heightIn(min = 44.dp).clip(CircleShape).clickable(onClickLabel = "Clear the queue", role = Role.Button) { IosPlayback.clearQueue() }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("Clear", color = colors.on2, fontSize = 16.sp) }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Too narrow for three labels (Slide Over, a small window, large text): icons alone.
        val iconsOnly = maxWidth < 340.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QueueToggle(Icons.Rounded.Shuffle, "Shuffle", playback.shuffle, iconsOnly, Modifier.weight(1f)) { IosPlayback.toggleShuffle() }
            QueueToggle(
                if (playback.repeatMode == RepeatModes.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                if (playback.repeatMode == RepeatModes.ONE) "Repeat one" else "Repeat",
                playback.repeatMode != RepeatModes.OFF, iconsOnly, Modifier.weight(1f),
            ) { IosPlayback.cycleRepeat() }
            QueueToggle(Icons.Rounded.AutoAwesome, "Autoplay", playback.autoplay, iconsOnly, Modifier.weight(1f)) { IosPlayback.toggleAutoplay() }
        }
        }
        playback.song?.playbackSource?.takeIf { it.isNotBlank() }?.let {
            Text(
                "PLAYING FROM ${it.uppercase()}", color = colors.on3, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // A short panel (a small window): the header would leave no room for a single row.
    val compact = maxHeight < COMPACT_QUEUE
    Column(Modifier.fillMaxSize().glass(RoundedCornerShape(28.dp)).padding(top = 16.dp)) {
        if (!compact) Column { header() }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 8.dp, bottom = 12.dp)) {
            if (compact) item(key = "header") { Column { header() } }
            itemsIndexed(upcoming, key = { i, s -> "${s.videoId}#${start + i}" }) { i, song ->
                val index = start + i
                val now = i == 0
                val dragged = index == dragIndex
                Box(
                    Modifier.fillMaxWidth().height(QUEUE_ROW).zIndex(if (dragged) 1f else 0f)
                        .graphicsLayer { translationY = if (dragged) dragOffset else 0f }
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (now || dragged) colors.glassIndicator else Color.Transparent)
                        .combinedClickable(
                            onClickLabel = song.title,
                            onLongClickLabel = "More",
                            onLongClick = { if (!now) menuFor = index to song.videoId },
                            onClick = { if (!now) IosPlayback.jumpTo(index) },
                        )
                        // VoiceOver can't drag a handle: Move up and Move down do the same.
                        .semantics {
                            if (!now) customActions = listOf(
                                CustomAccessibilityAction("Move up") { moveQueued(index, song.videoId, -1) },
                                CustomAccessibilityAction("Move down") { moveQueued(index, song.videoId, +1) },
                            )
                        },
                ) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(
                            model = song.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop,
                            modifier = Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).background(colors.tile),
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(song.title, color = colors.on, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(song.artist.ifBlank { null }, if (now) "now playing" else song.durationText).joinToString(" · "),
                                color = colors.on3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (now) {
                            if (playback.playing) Icon(Icons.Rounded.GraphicEq, "Playing", tint = colors.on, modifier = Modifier.size(20.dp))
                        } else {
                            // The handle: drag up or down; the row lands where it is let go.
                            // A 44dp touch area round the glyph (the padding comes after the gesture).
                            Icon(
                                Icons.Rounded.DragHandle, "Move", tint = colors.on3,
                                modifier = Modifier.size(44.dp).pointerInput(index) {
                                    // The row may leave mid-drag (it became the playing one): its drag
                                    // state goes with it, or the next row drawn at that place would float.
                                    try { detectDragGestures(
                                        onDragStart = { dragIndex = index; dragOffset = 0f },
                                        onDragEnd = {
                                            // The queue as it is now (a track may have ended during the drag).
                                            val live = IosPlayback.state.value
                                            val to = queueDropTarget(index, (dragOffset / rowPx).roundToInt(), live.current, live.queue.lastIndex)
                                            if (to != index && live.queue.getOrNull(index)?.videoId == song.videoId) IosPlayback.move(index, to)
                                            dragIndex = -1; dragOffset = 0f
                                        },
                                        onDragCancel = { dragIndex = -1; dragOffset = 0f },
                                    ) { change, amount -> change.consume(); dragOffset += amount.y } } finally {
                                        if (dragIndex == index) { dragIndex = -1; dragOffset = 0f }
                                    }
                                }.padding(10.dp),
                            )
                        }
                    }
                    DropdownMenu(expanded = menuFor == index to song.videoId, onDismissRequest = { menuFor = null }) {
                        // Acted on only if that place still holds that song, and it is not the playing one.
                        fun stillThere() = IosPlayback.state.value.let { it.queue.getOrNull(index)?.videoId == song.videoId && index != it.current }
                        DropdownMenuItem(text = { Text("Play now") }, onClick = { menuFor = null; if (stillThere()) IosPlayback.jumpTo(index) })
                        DropdownMenuItem(text = { Text("Remove from queue") }, onClick = { menuFor = null; if (stillThere()) IosPlayback.removeAt(index) })
                    }
                }
            }
        }
    }
    }
}

/** Below this the queue panel's header scrolls with its rows. */
private val COMPACT_QUEUE = 320.dp

// Fixed, for the drag's arithmetic; the player caps text at 130%, which still fits.
private val QUEUE_ROW = 64.dp

/**
 * Where a row dragged [rows] places from [from] lands: never on or above the playing track
 * ([current]), never past the end. Given the queue as it is at the drop, not at the drag's start:
 * a row that is now the playing one, or above it, stays where it is.
 */
internal fun queueDropTarget(from: Int, rows: Int, current: Int, lastIndex: Int): Int =
    if (lastIndex <= current || from <= current) from else (from + rows).coerceIn(current + 1, lastIndex)

/** VoiceOver's Move up / Move down: one place, for that song if it is still at [index]. */
private fun moveQueued(index: Int, id: String, by: Int): Boolean {
    val live = IosPlayback.state.value
    if (live.queue.getOrNull(index)?.videoId != id) return false
    val to = queueDropTarget(index, by, live.current, live.queue.lastIndex)
    if (to == index) return false
    IosPlayback.move(index, to)
    return true
}

@Composable
private fun QueueToggle(icon: ImageVector, label: String, on: Boolean, iconOnly: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Row(
        modifier.heightIn(min = 44.dp).then(if (on) Modifier.clip(CircleShape).background(colors.on) else Modifier.clip(CircleShape).border(1.dp, colors.on.copy(alpha = 0.2f), CircleShape))
            .toggleable(value = on, role = Role.Switch) { onClick() },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (on) colors.background else colors.on
        Icon(icon, if (iconOnly) label else null, tint = tint, modifier = Modifier.size(18.dp))
        if (!iconOnly) {
            Spacer(Modifier.width(6.dp))
            Text(label, color = tint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        }
    }
}
