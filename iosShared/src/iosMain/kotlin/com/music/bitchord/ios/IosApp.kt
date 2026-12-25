package com.music.bitchord.ios

import kotlin.native.ref.WeakReference
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.abs
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import com.music.bitchord.ui.screens.CompactTrackRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.zIndex
import com.music.bitchord.ui.player.RepeatModes
import com.music.bitchord.ui.player.NowPlayingScreen
import com.music.bitchord.data.model.LikeStatus
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import platform.UIKit.UIWindowScene
import platform.UIKit.UIWindow
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIApplication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import coil3.compose.AsyncImage
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.platformHttpClient
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.ui.AppUi
import com.music.bitchord.ui.AppUiHost
import com.music.bitchord.ui.screens.HomeScreen
import com.music.bitchord.ui.screens.SearchScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import platform.UIKit.UIViewController
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import kotlinx.coroutines.CoroutineScope
import com.music.bitchord.playback.label
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.CompositionLocalProvider
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** The Xcode app's root view controller. */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
fun MainViewController(): UIViewController {
    IosImages.install()
    IosFrameProbe.install()
    // The saved theme from the first frame (no flash of the system's), in every window's controller.
    return ComposeUIViewController { IosRoot() }.also {
        it.overrideUserInterfaceStyle = interfaceStyle(IosAppearance.theme.value)
        themedControllers += WeakReference(it)
    }
}

/** Each window's Compose controller: a theme change reaches them all (an iPad may have several windows). */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
private val themedControllers = mutableListOf<WeakReference<UIViewController>>()

/** What the shared screens ask of the app; the phone's settings, at their defaults until iOS has Settings. */
private object IosAppUiHost : AppUiHost {
    override val swipeToPlayNext: StateFlow<Boolean> = MutableStateFlow(true)
    override val pinnedPlaylists: StateFlow<List<String>> = MutableStateFlow(emptyList())
    override val librarySort: StateFlow<LibrarySort> = MutableStateFlow(LibrarySort.entries.first())

    @Composable
    override fun downloadedIds(): Set<String> {
        val songs by IosDownloads.songs.collectAsState()
        return remember(songs) { songs.mapTo(HashSet()) { it.videoId } }
    }
}

// Monochrome, like the rest of ReChord: no Material tonal purple.
private val Colors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    secondary = Color.White,
    onSecondary = Color.Black,
    surface = Color.Black,
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1C1C),
    onSurfaceVariant = Color(0xFFB3B3B3),
    surfaceContainer = Color(0xFF121212),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    // Every remaining slot too: left unset they fall back to Material's baseline purple.
    primaryContainer = Color(0xFF2A2A2A),
    onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFF2A2A2A),
    onSecondaryContainer = Color.White,
    tertiary = Color.White,
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF2A2A2A),
    onTertiaryContainer = Color.White,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0C0C0C),
    surfaceContainerHighest = Color(0xFF262626),
    inverseSurface = Color.White,
    inverseOnSurface = Color.Black,
    inversePrimary = Color.Black,
    surfaceTint = Color.White,
    background = Color.Black,
    onBackground = Color.White,
    outline = Color(0xFF5C5C5C),
)

// The light theme's scheme, as monochrome as the dark one.
private val LightColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    secondary = Color.Black,
    onSecondary = Color.White,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F7),
    onSurfaceVariant = Color(0xFF4A4A4F),
    surfaceContainer = Color(0xFFF2F2F7),
    surfaceContainerHigh = Color(0xFFE5E5EA),
    primaryContainer = Color(0xFFE5E5EA),
    onPrimaryContainer = Color.Black,
    secondaryContainer = Color(0xFFE5E5EA),
    onSecondaryContainer = Color.Black,
    tertiary = Color.Black,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE5E5EA),
    onTertiaryContainer = Color.Black,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F7F7),
    surfaceContainerHighest = Color(0xFFD9D9DE),
    inverseSurface = Color.Black,
    inverseOnSurface = Color.White,
    inversePrimary = Color.White,
    surfaceTint = Color.Black,
    background = Color.White,
    onBackground = Color.Black,
    outline = Color(0xFFC7C7CC),
)

/** Settings › Display › Theme, as the window's appearance: the status bar and system sheets follow it. */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
private fun applyTheme(theme: IosTheme) {
    val style = interfaceStyle(theme)
    UIApplication.sharedApplication.connectedScenes.forEach { scene ->
        (scene as? UIWindowScene)?.windows?.forEach { (it as? UIWindow)?.overrideUserInterfaceStyle = style }
    }
    themedControllers.removeAll { it.get() == null }
    themedControllers.forEach { it.get()?.overrideUserInterfaceStyle = style }
}

private fun interfaceStyle(theme: IosTheme) = when (theme) {
    IosTheme.SYSTEM -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
    IosTheme.LIGHT -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
    IosTheme.DARK -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
}

internal enum class Tab(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Home("Home", Icons.Rounded.Home),
    Search("Search", Icons.Rounded.Search),
    Library("Library", Icons.Rounded.LibraryMusic),
}

private val GlassTabs = Tab.entries.map { GlassTab(it.label, it.icon) }

/** The floating chrome's sizes: the mini player and the tab bar, and the gap around them. */
private val MiniPlayerHeight = 64.dp
private val TabBarHeight = 64.dp
private val ChromeGap = 8.dp

@Composable
private fun IosRoot() {
    remember {
        AppUi.install(IosAppUiHost)
        IosAccount.onSessionChanged = { IosHomeModel.reload() }
        com.music.bitchord.ui.player.PlayerPlatform.install(IosPlayerHost)
    }
    var tab by remember { mutableStateOf(Tab.Home) }
    var playerOpen by remember { mutableStateOf(false) }
    // The player's slide, kept to know when it fully covers the screen.
    val player = remember { MutableTransitionState(false) }
    player.targetState = playerOpen
    val reduceAnimation by IosReduce.motion.collectAsState()
    val frameProbe by IosFrameProbe.requests.collectAsState()
    if (frameProbe > 0) LaunchedEffect(frameProbe) { IosFrameProbe.measure() }
    var detail by remember { mutableStateOf<DetailTarget?>(null) }
    // Library's pages, as a stack: Settings › Addons, or a list.
    var libraryPages by remember { mutableStateOf(emptyList<LibraryPage>()) }
    val open: (DetailTarget) -> Unit = { detail = it; playerOpen = false }
    val playback by IosPlayback.state.collectAsState()
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    // What the floating glass blurs: the screen under it.
    val haze = remember { HazeState() }
    val theme by IosAppearance.theme.collectAsState()
    LaunchedEffect(theme) { applyTheme(theme) }
    // With the window's style set from the theme, the system's answer is the theme's.
    val dark = isSystemInDarkTheme()
    val colors = if (dark) DarkIosColors else LightIosColors

    MaterialTheme(colorScheme = if (dark) Colors else LightColors) {
        CompositionLocalProvider(LocalIosColors provides colors, LocalIosHaze provides haze) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                // A wide window (iPad, or a big iPhone's landscape split) puts the tabs in a sidebar.
                val wide = maxWidth >= 700.dp
                val rail = if (wide) 240.dp else 0.dp
                // Room under the content for the floating mini player, and the tab bar when there is one.
                // The keyboard, apart from the home indicator's safe area: while it is up the
                // floating chrome steps aside and the content ends at the keyboard instead.
                val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
                val safeBottom = WindowInsets.safeDrawing.exclude(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
                val keyboardUp = keyboard > safeBottom
                // The status bar, and an iPad window's controls when the app is in a window.
                val topInset = insets.calculateTopPadding() + windowControlsInset()
                val bottomChrome = if (keyboardUp) keyboard + ChromeGap else safeBottom + ChromeGap +
                    (if (playback.song != null) MiniPlayerHeight + ChromeGap else 0.dp) +
                    (if (wide) 0.dp else TabBarHeight + ChromeGap)
                // The side insets (navigation bar and cutout, in landscape) around the content and its bars.
                val sides = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Horizontal).asPaddingValues()
                val layoutDirection = LocalLayoutDirection.current
                Box(
                    Modifier.fillMaxSize().padding(
                        start = (if (wide) rail else 0.dp) + sides.calculateStartPadding(layoutDirection),
                        end = sides.calculateEndPadding(layoutDirection),
                    ),
                ) {
                    val content = PaddingValues(top = topInset, bottom = bottomChrome)
                    // The screens: what the glass chrome floats over and blurs.
                    Box(Modifier.fillMaxSize().hazeSource(haze)) {
                        // Glass inside the screens can't blur the screen it is part of: there it is solid,
                        // with its rim. The floating bars, outside this source, blur it.
                        CompositionLocalProvider(LocalIosHaze provides null) {
                        when (tab) {
                            Tab.Home -> IosHomeScreen(content, playback, open) { tab = Tab.Library; libraryPages = emptyList() }
                            Tab.Search -> IosSearchScreen(content, playback, open)
                            Tab.Library -> when (val page = libraryPages.lastOrNull()) {
                                null -> IosLibraryHome(content, playback, open) { libraryPages = libraryPages + it }
                                LibraryPage.Settings -> IosSettingsScreen(
                                    content, playback,
                                    onBack = { libraryPages = libraryPages.dropLast(1) },
                                    go = { libraryPages = libraryPages + it },
                                )
                                LibraryPage.Addons -> IosAddonsScreen(content) { libraryPages = libraryPages.dropLast(1) }
                                LibraryPage.PlayerStyle -> IosPlayerStyleScreen(content, playback) { libraryPages = libraryPages.dropLast(1) }
                                LibraryPage.VinylLook -> IosVinylLookScreen(content, playback) { libraryPages = libraryPages.dropLast(1) }
                                // Keyed: a list opened from another starts at its own top.
                                else -> key(page) {
                                    IosLibraryList(
                                        page, content, playback,
                                        go = { libraryPages = libraryPages + it },
                                        onBack = { libraryPages = libraryPages.dropLast(1) },
                                    )
                                }
                            }
                        }
                        detail?.let { IosDetailScreen(it, playback, content, open) { detail = null } }
                    }
                    }
                    // The status bar's band: what scrolls up goes under it, not under the clock.
                    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(topInset).background(colors.background))
                    // Large text sizes are capped at 130% here: the bars keep their height, so the
                    // content's padding for them stays right.
                    val density = LocalDensity.current
                    // Hidden under the open player (it covers them; no blur to run) and above the keyboard.
                    if (!keyboardUp && !(player.currentState && player.isIdle)) CompositionLocalProvider(
                        LocalIosColors provides colors,
                        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f)),
                    ) {
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = safeBottom + ChromeGap),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(ChromeGap),
                    ) {
                        playback.song?.let { song ->
                            GlassMiniPlayer(
                                song = song,
                                playing = playback.playing,
                                hasNext = playback.current + 1 < playback.queue.size || playback.repeatMode == RepeatModes.ALL,
                                progress = {
                                    val length = playback.durationMs
                                    if (length > 0) IosPlayback.position.positionMs.toFloat() / length else 0f
                                },
                                onOpen = { playerOpen = true },
                                onToggle = { IosPlayback.toggle() },
                                onNext = { IosPlayback.next() },
                                modifier = Modifier.widthIn(max = 640.dp),
                            )
                        }
                        if (!wide) GlassTabBar(GlassTabs, tab.ordinal) {
                            // The current tab again goes back to its top, as iOS tab bars do.
                            if (Tab.entries[it] == tab) libraryPages = emptyList()
                            tab = Tab.entries[it]
                            detail = null
                        }
                    }
                    }
                }
                if (wide) {
                    IosSideBar(
                        current = tab,
                        top = topInset,
                        bottom = safeBottom, // the keyboard doesn't move the sidebar's foot
                        modifier = Modifier.fillMaxHeight().width(rail + sides.calculateStartPadding(layoutDirection)),
                        onSelect = {
                            if (it == tab) libraryPages = emptyList()
                            tab = it
                            detail = null
                        },
                        onPage = { page ->
                            tab = Tab.Library
                            libraryPages = listOf(page)
                            detail = null
                        },
                    )
                }
                AnimatedVisibility(
                    visibleState = player,
                    enter = if (reduceAnimation) EnterTransition.None else slideInVertically { it },
                    exit = if (reduceAnimation) ExitTransition.None else slideOutVertically { it },
                ) { IosPlayerScreen(playback, open) { playerOpen = false } }
                IosSignInSheet()
            }
        }
        }
    }
}

/** What is being typed into the add-addon field, and how its check went. */
internal class AddonDraft {
    var address by mutableStateOf("")
    var note by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

/** An addon's address, checked as the phone's editor checks it before it is added. */
@Composable
internal fun AddAddonRow(draft: AddonDraft, scope: CoroutineScope) {
    val colors = LocalIosColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = draft.address,
                onValueChange = { draft.address = it; draft.note = null },
                singleLine = true,
                textStyle = TextStyle(color = colors.on, fontSize = 15.sp),
                cursorBrush = SolidColor(colors.on),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                    .background(colors.tile, RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (draft.address.isEmpty()) Text("Addon address", color = colors.on3, fontSize = 15.sp)
                        field()
                    }
                },
            )
            Spacer(Modifier.width(12.dp))
            WhitePill(if (draft.busy) "Checking…" else "Add") {
                val url = draft.address.trim()
                if (draft.busy || url.isEmpty()) return@WhitePill
                draft.busy = true
                scope.launch {
                    draft.note = SourceRegistry.identify(url).fold(
                        onSuccess = { config ->
                            val known = SourceRegistry.duplicateOf(config.baseUrl) != null
                            if (known) {
                                "That addon is already added"
                            } else if (config.kind == SourceKind.ADDON) {
                                SourceRegistry.add(config)
                                draft.address = ""
                                "Added ${config.displayName}"
                            } else {
                                "That is a module index; JavaScript modules aren't available on iOS yet"
                            }
                        },
                        onFailure = { it.message ?: "That address didn't answer as an addon" },
                    )
                    draft.busy = false
                }
            }
        }
        draft.note?.let { Text(it, color = colors.on3, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
    }
}

/**
 * The player follows a downward pull that starts in its upper part (handle, artwork, title) and
 * closes past a fifth of its height or on a flick, as an iOS sheet does; a short pull springs
 * back. Seen after the player's own gestures (the Final pass): a drag that one of them used (the
 * lyrics or queue scrolling, at its top or not, the queue panel's handle) is theirs, and only a
 * downward drag nobody took (the artwork, the title) pulls the player. With a panel up, the
 * handle (a tap) closes it.
 */
@Composable
internal fun Modifier.pullDownToClose(onClose: () -> Unit): Modifier {
    val pull = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    return graphicsLayer { translationY = pull.value }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            if (down.position.y > size.height * PULL_REGION) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            val velocity = VelocityTracker()
            var total = Offset.Zero
            var dragging = false
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                // Already taken by a gesture of the player's own: not a pull.
                if (!dragging && change.isConsumed) return@awaitEachGesture
                val delta = change.positionChange()
                total += delta
                velocity.addPosition(change.uptimeMillis, change.position)
                if (!dragging) {
                    when {
                        total.y > slop && total.y > abs(total.x) * 1.5f -> dragging = true
                        abs(total.x) > slop || total.y < -slop -> return@awaitEachGesture
                    }
                }
                if (dragging) {
                    change.consume()
                    val to = (pull.value + delta.y).coerceAtLeast(0f)
                    scope.launch { pull.snapTo(to) }
                }
            }
            if (!dragging) return@awaitEachGesture
            if (pull.value > size.height * 0.2f || velocity.calculateVelocity().y > 1_500f) {
                onClose()
            } else {
                scope.launch { pull.animateTo(0f) }
            }
        }
    }
}

/** How far down the player a pull may start: above the lyrics and controls. */
private const val PULL_REGION = 0.6f


/** What a shelf card's browse id opens: YouTube Music's id prefixes say. */
internal fun browseTypeOf(browseId: String): BrowseType = when {
    browseId.startsWith("MPRE") -> BrowseType.ALBUM
    browseId.startsWith("UC") -> BrowseType.ARTIST
    browseId.startsWith("VL") || browseId.startsWith("PL") || browseId.startsWith("RD") -> BrowseType.PLAYLIST
    else -> BrowseType.OTHER
}

