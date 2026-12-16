package com.music.bitchord.ios

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.components.optimizedHazeEffect
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.cinterop.useContents

/**
 * ReChord's iOS palette, as the approved design draws it (ios-ui-design.md): monochrome, glass
 * the phone's Liquid Glass values (LiquidGlass.kt), AccentRed only where something is destroyed.
 */
@Immutable
internal data class IosColors(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val card: Color,
    val tile: Color,
    val on: Color,
    val on2: Color,
    val on3: Color,
    val outline: Color,
    /** Glass: the tint over the blur, its rim, and the selected item's pill on it. */
    val glassTint: Color,
    val glassRim: Color,
    val glassIndicator: Color,
    /** What glass is drawn as with Reduce dynamic blur on: solid, the same rim. */
    val solidGlass: Color,
)

internal val DarkIosColors = IosColors(
    dark = true,
    background = Color.Black,
    surface = Color(0xFF121212),
    card = Color(0xFF1C1C1E),
    tile = Color(0xFF2C2C2E),
    on = Color.White,
    on2 = Color(0xFFB3B3B3),
    on3 = Color(0xFF8A8A8A),
    outline = Color(0xFF5C5C5C),
    glassTint = Color(0xFF121212).copy(alpha = 0.55f),
    glassRim = Color.White.copy(alpha = 0.10f),
    glassIndicator = Color.White.copy(alpha = 0.14f),
    solidGlass = Color(0xFF1C1C1E),
)

internal val LightIosColors = IosColors(
    dark = false,
    background = Color.White,
    surface = Color(0xFFF2F2F7),
    card = Color(0xFFF2F2F7),
    tile = Color(0xFFE5E5EA),
    on = Color.Black,
    on2 = Color(0xFF4A4A4F),
    on3 = Color(0xFF6E6E73),
    outline = Color(0xFFC7C7CC),
    glassTint = Color(0xFFFAFAFA).copy(alpha = 0.62f),
    glassRim = Color.Black.copy(alpha = 0.08f),
    // The design's white 50% vanished on the light glass; a faint black shows the selection.
    glassIndicator = Color.Black.copy(alpha = 0.07f),
    solidGlass = Color(0xFFF2F2F7),
)

/** Settings › Display › Theme: the system's appearance, or always light or dark. */
internal enum class IosTheme(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark") }

/** How the app looks, as Settings › Display sets it; kept in the app's preferences. */
internal object IosAppearance {
    val theme = MutableStateFlow(IosPrefs.string("theme")?.let { n -> IosTheme.entries.firstOrNull { it.name == n } } ?: IosTheme.SYSTEM)

    /** Liquid Glass off: plain solid surfaces, no blur and no rim. */
    val liquidGlass = IosPrefs.bool("liquidGlass", true)

    fun setTheme(value: IosTheme) {
        theme.value = value
        IosPrefs.putString("theme", value.name)
    }
}

/**
 * Reduce dynamic blur and Reduce animation as the app goes by: the app's own toggle, or the
 * system's Reduce Transparency and Reduce Motion (Settings › Accessibility), followed live.
 */
internal object IosReduce {
    /** iOS's own Reduce Transparency and Reduce Motion: Settings shows the app's toggles as on and fixed while these are. */
    private val _systemBlur = MutableStateFlow(platform.UIKit.UIAccessibilityIsReduceTransparencyEnabled())
    private val _systemMotion = MutableStateFlow(platform.UIKit.UIAccessibilityIsReduceMotionEnabled())
    val systemBlur: StateFlow<Boolean> = _systemBlur.asStateFlow()
    val systemMotion: StateFlow<Boolean> = _systemMotion.asStateFlow()
    private val scope = kotlinx.coroutines.MainScope()

    val blur: StateFlow<Boolean> = combine(IosPlayerSettings.reduceDynamicBlur, systemBlur) { app, system -> app || system }
        .stateIn(scope, SharingStarted.Eagerly, IosPlayerSettings.reduceDynamicBlur.value || systemBlur.value)
    val motion: StateFlow<Boolean> = combine(IosPlayerSettings.reduceAnimation, systemMotion) { app, system -> app || system }
        .stateIn(scope, SharingStarted.Eagerly, IosPlayerSettings.reduceAnimation.value || systemMotion.value)

    init {
        // The observers' tokens are dropped on purpose: this object lives as long as the app.
        val center = platform.Foundation.NSNotificationCenter.defaultCenter
        val main = platform.Foundation.NSOperationQueue.mainQueue
        center.addObserverForName(platform.UIKit.UIAccessibilityReduceTransparencyStatusDidChangeNotification, null, main) { _ ->
            _systemBlur.value = platform.UIKit.UIAccessibilityIsReduceTransparencyEnabled()
        }
        center.addObserverForName(platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification, null, main) { _ ->
            _systemMotion.value = platform.UIKit.UIAccessibilityIsReduceMotionEnabled()
        }
    }
}

/** "iPhone" or "iPad": what the app calls the device it runs on ("On this iPad"). */
internal val deviceName: String =
    if (platform.UIKit.UIDevice.currentDevice.userInterfaceIdiom == platform.UIKit.UIUserInterfaceIdiomPad) "iPad" else "iPhone"

/** iPadOS 26 and later put window controls (the three dots) in a window's top-leading corner. */
private val hasWindowControls: Boolean =
    deviceName == "iPad" && (platform.UIKit.UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull() ?: 0) >= 26

/**
 * Room for iPadOS's window controls, which the safe area leaves out: some when the app runs in a
 * window smaller than its screen (Stage Manager, Split View), none full screen or on an iPhone.
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun windowControlsInset(): androidx.compose.ui.unit.Dp {
    if (!hasWindowControls) return 0.dp
    val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    // The screen the app's window scene is on (an external display included), in points as the
    // interface is turned; Display Zoom changes the points and the window's alike.
    val screen = platform.UIKit.UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<platform.UIKit.UIWindowScene>()
        .let { scenes -> scenes.firstOrNull { it.activationState == platform.UIKit.UISceneActivationStateForegroundActive } ?: scenes.firstOrNull() }
        ?.screen ?: return 0.dp
    val (w, h) = screen.bounds.useContents { size.width to size.height }
    val full = window.width / density >= w - 1 && window.height / density >= h - 1
    return if (full) 0.dp else 28.dp
}

/** AccentRed: only for an action that destroys something (Clear cache). */
internal val IosAccentRed = Color(0xFFFA2D48)

internal val LocalIosColors = staticCompositionLocalOf { DarkIosColors }

/**
 * Glass drawn over a backdrop that is blurred already (the player's): the tint and rim alone,
 * with no blur pass of its own (and nothing of the screen hidden under the player in it).
 */
internal val LocalGlassOverBlur = staticCompositionLocalOf { false }

/** What the glass blurs: the screen content under the floating chrome. Null where there is none. */
internal val LocalIosHaze = staticCompositionLocalOf<HazeState?> { null }

/**
 * A Liquid Glass surface in [shape]: the content behind blurred under the glass tint, with its
 * rim. With Reduce dynamic blur on (or nothing behind to blur) it is solid, with the same rim.
 */
@Composable
internal fun Modifier.glass(shape: Shape): Modifier {
    val colors = LocalIosColors.current
    val reduceBlur by IosReduce.blur.collectAsState()
    val liquidGlass by IosAppearance.liquidGlass.collectAsState()
    val haze = LocalIosHaze.current
    val clipped = clip(shape)
    if (!liquidGlass) return clipped.background(colors.card, shape)
    val filled = if (reduceBlur || haze == null) {
        clipped.background(colors.solidGlass, shape)
    } else if (LocalGlassOverBlur.current) {
        clipped.background(colors.glassTint, shape)
    } else {
        clipped.optimizedHazeEffect(
            haze,
            HazeStyle(
                backgroundColor = colors.background,
                tints = listOf(HazeTint(colors.glassTint)),
                // 16dp reads as glass and costs less than 24 per pass; each glass piece is one pass.
                blurRadius = 16.dp,
                noiseFactor = 0f,
                fallbackTint = HazeTint(colors.solidGlass),
            ),
        )
    }
    return filled.border(0.5.dp, colors.glassRim, shape)
}

/** A round glass button with one icon (the large title's actions, the player's corners). */
@Composable
internal fun GlassRoundButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalIosColors.current
    Box(
        modifier.size(44.dp).glass(CircleShape).clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = colors.on, modifier = Modifier.size(22.dp))
    }
}

/** An iOS large title, with its round buttons on the right. */
@Composable
internal fun LargeTitle(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    val colors = LocalIosColors.current
    Row(
        modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = colors.on,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** One tab of the floating tab bar. */
internal data class GlassTab(val label: String, val icon: ImageVector)

/** The floating glass tab bar: icons over one-line labels, the current one on a lighter pill. */
@Composable
internal fun GlassTabBar(tabs: List<GlassTab>, current: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val colors = LocalIosColors.current
    Row(
        // As wide as the tabs want (96dp each), never wider than the window lets it be.
        modifier.widthIn(max = 96.dp * tabs.size + 8.dp).fillMaxWidth().height(64.dp)
            .glass(RoundedCornerShape(32.dp)).padding(4.dp).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEachIndexed { i, tab ->
            val selected = i == current
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .clip(RoundedCornerShape(28.dp))
                    .background(if (selected) colors.glassIndicator else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab) { onSelect(i) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(tab.icon, contentDescription = null, tint = if (selected) colors.on else colors.on2, modifier = Modifier.size(24.dp))
                Text(
                    tab.label,
                    color = if (selected) colors.on else colors.on2,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

/**
 * The floating glass mini player: the cover, the song, Play/Pause and Next, and a thin line of
 * how far it has got. Next is shown only when there is a next track (no dead button).
 */
@Composable
internal fun GlassMiniPlayer(
    song: Song,
    playing: Boolean,
    hasNext: Boolean,
    progress: () -> Float,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalIosColors.current
    Box(
        modifier.fillMaxWidth().height(64.dp).glass(RoundedCornerShape(22.dp))
            .clickable(onClickLabel = "Open the player", role = Role.Button, onClick = onOpen),
    ) {
        Row(Modifier.fillMaxWidth().fillMaxHeight().padding(start = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = song.thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).background(colors.tile),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(song.title, color = colors.on, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(song.artist, color = colors.on2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val toggleLabel = if (playing) "Pause" else "Play"
            Box(
                Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = toggleLabel, role = Role.Button, onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = toggleLabel, tint = colors.on, modifier = Modifier.size(30.dp))
            }
            // Next's place is kept when there is none, so the title does not jump in width.
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .then(if (hasNext) Modifier.clickable(onClickLabel = "Next", role = Role.Button, onClick = onNext) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (hasNext) Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = colors.on, modifier = Modifier.size(30.dp))
            }
        }
        // How far the song has got, along the bottom edge. Read while drawing, so a position
        // tick only redraws this line; the card (and its glass) is not recomposed.
        val track = colors.on.copy(alpha = 0.18f)
        val done = colors.on.copy(alpha = 0.85f)
        Box(
            Modifier.align(Alignment.BottomStart).padding(horizontal = 22.dp).padding(bottom = 3.dp).fillMaxWidth().height(2.dp)
                .drawBehind {
                    drawRect(track)
                    drawRect(done, size = Size(size.width * progress().coerceIn(0f, 1f), size.height))
                },
        )
    }
}
