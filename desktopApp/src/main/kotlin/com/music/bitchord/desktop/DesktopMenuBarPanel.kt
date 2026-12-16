package com.music.bitchord.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.window.Window
import coil3.compose.AsyncImage
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/** The glass panel the menu-bar icon opens on macOS, in place of a menu. */
internal object DesktopMenuBarPanel {

    private val _anchor = MutableStateFlow<Point?>(null)

    /** Where the icon was clicked, in screen points; null while the panel is closed. */
    val anchor: StateFlow<Point?> = _anchor

    /** When a click outside last closed the panel: a click on the icon can be that click. */
    @Volatile
    private var closedOutsideAt = 0L

    /** Whether the native glass is behind the panel; without it the panel draws its own solid card. */
    @Volatile
    internal var glass = false

    /** The panel window while it is up, so a click inside it is not taken for one outside. */
    @Volatile
    internal var window: java.awt.Window? = null

    /** Clicks in this app's other windows close the panel; other apps' clicks come from the native side. */
    private val clicksElsewhere by lazy {
        Toolkit.getDefaultToolkit().addAWTEventListener({ event ->
            val panel = window ?: return@addAWTEventListener
            if (event.id == java.awt.event.MouseEvent.MOUSE_PRESSED) {
                val source = (event as java.awt.event.MouseEvent).component
                val owner = source as? java.awt.Window ?: javax.swing.SwingUtilities.getWindowAncestor(source)
                if (owner !== panel) closedByOutsideClick()
            }
        }, java.awt.AWTEvent.MOUSE_EVENT_MASK)
    }

    fun toggle(at: Point) {
        if (_anchor.value != null) {
            _anchor.value = null
        } else if (System.currentTimeMillis() - closedOutsideAt > REOPEN_GUARD_MS) {
            // The guard: the click that just closed the panel must not open it again.
            clicksElsewhere
            _anchor.value = at
            DesktopTrackLog.log("menu-bar panel: open")
        }
    }

    fun close() {
        _anchor.value = null
    }

    internal fun closedByOutsideClick() {
        if (_anchor.value == null) return
        closedOutsideAt = System.currentTimeMillis()
        close()
    }

    /** What the panel can do, from the app that owns playback. */
    class Actions(
        val playPause: () -> Unit,
        val next: () -> Unit,
        val previous: () -> Unit,
        val seek: (Long) -> Unit,
        val toggleLike: (Song) -> Unit,
        val open: () -> Unit,
        val fullScreen: () -> Unit,
        val settings: () -> Unit,
        val quit: () -> Unit,
    )

    private const val REOPEN_GUARD_MS = 300L
}

private val PANEL_SIZE = DpSize(300.dp, 500.dp)
private val PANEL_SHAPE = RoundedCornerShape(16.dp)
private val ON = Color.White
private val ON_SOFT = Color.White.copy(alpha = 0.75f)

/** The panel window, open while [DesktopMenuBarPanel.anchor] is set. macOS only. */
@Composable
internal fun DesktopMenuBarPanelWindow(
    playback: DesktopPlaybackState,
    song: Song?,
    liked: Boolean,
    actions: DesktopMenuBarPanel.Actions,
) {
    val anchor by DesktopMenuBarPanel.anchor.collectAsState()
    val at = anchor ?: return
    Window(
        visible = true,
        onKeyEvent = { if (it.key == Key.Escape) { DesktopMenuBarPanel.close(); true } else false },
        // Built and styled natively before Compose shows it, so it opens on the space in front
        // (a fullscreen app's too) rather than switching to the desktop.
        create = { panelWindow(at) },
        dispose = { panel ->
            panel.dispose()
            if (DesktopMenuBarPanel.window === panel) DesktopMenuBarPanel.window = null
            DesktopWindowsMedia.menuBarPanelClosed()
        },
    ) {
        PanelContent(playback, song, liked, actions)
    }
}

private fun panelWindow(at: Point): ComposeWindow = ComposeWindow().apply {
    title = "ReChord"
    // A popup is a non-activating panel to AppKit: it opens over the app in front, a fullscreen one
    // too, without pulling the listener back to ReChord's own space.
    type = java.awt.Window.Type.POPUP
    isUndecorated = true
    isTransparent = true
    background = java.awt.Color(0, 0, 0, 0)
    isResizable = false
    isAlwaysOnTop = true
    val position = panelPosition(at)
    setBounds(position.x, position.y, PANEL_SIZE.width.value.toInt(), PANEL_SIZE.height.value.toInt())
    addNotify()
    DesktopMenuBarPanel.glass = DesktopWindowsMedia.styleMenuBarPanel(windowHandle)
    if (!DesktopMenuBarPanel.glass) DesktopTrackLog.log("menu-bar panel: native styling unavailable")
    DesktopMenuBarPanel.window = this
    addWindowListener(object : WindowAdapter() {
        override fun windowOpened(e: WindowEvent) {
            DesktopWindowsMedia.styleMenuBarPanel(windowHandle)
            toFront()
            requestFocus()
        }
    })
}

/** Centred under the icon, kept on the screen the click was on, just below the menu bar. */
private fun panelPosition(at: Point): Point {
    val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .map { it.defaultConfiguration }
        .firstOrNull { it.bounds.contains(at) }
        ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
    val bounds = screen.bounds
    val top = bounds.y + Toolkit.getDefaultToolkit().getScreenInsets(screen).top + GAP
    val width = PANEL_SIZE.width.value.toInt()
    val x = (at.x - width / 2).coerceIn(bounds.x + GAP, bounds.x + bounds.width - width - GAP)
    val height = PANEL_SIZE.height.value.toInt()
    return Point(x, top.coerceAtMost(bounds.y + bounds.height - height - GAP).coerceAtLeast(bounds.y))
}

private const val GAP = 6

@Composable
private fun PanelContent(
    playback: DesktopPlaybackState,
    song: Song?,
    liked: Boolean,
    actions: DesktopMenuBarPanel.Actions,
) {
    Column(
        Modifier.fillMaxSize()
            .clip(PANEL_SHAPE)
            // A whisper of tint over the system glass (a solid card without it), and the glass rim.
            .background(if (DesktopMenuBarPanel.glass) Color.Black.copy(alpha = 0.18f) else Color(0xF21C1C1E))
            .border(1.dp, Color.White.copy(alpha = 0.14f), PANEL_SHAPE)
            .padding(16.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            val art = song?.thumbnailUrl
            if (art != null) {
                AsyncImage(
                    model = art.artworkAt(ART_PX),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = ON_SOFT, modifier = Modifier.size(48.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    song?.title ?: "ReChord", color = ON, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    song?.artist ?: DesktopStrings["d_nothing_playing", "Nothing playing"], color = ON_SOFT,
                    fontSize = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                )
            }
            if (song != null) {
                PanelButton(
                    if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    DesktopStrings["like", "Like"],
                    size = 32,
                ) { actions.toggleLike(song) }
            }
        }
        Spacer(Modifier.height(8.dp))
        SeekLine(playback, enabled = song != null, onSeek = actions.seek)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PanelButton(Icons.Rounded.SkipPrevious, DesktopStrings["widget_previous", "Previous"], size = 40, onClick = actions.previous)
            PanelButton(
                if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                if (playback.isPlaying) DesktopStrings["widget_pause", "Pause"] else DesktopStrings["widget_play", "Play"],
                size = 48,
                filled = true,
                onClick = actions.playPause,
            )
            PanelButton(Icons.Rounded.SkipNext, DesktopStrings["widget_next", "Next"], size = 40, onClick = actions.next)
        }
        Spacer(Modifier.weight(1f))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.10f)))
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PanelButton(Icons.Rounded.OpenInNew, DesktopStrings["widget_open_bitchord", "Open ReChord"], size = 32) {
                DesktopMenuBarPanel.close(); actions.open()
            }
            PanelButton(Icons.Rounded.Fullscreen, DesktopStrings["d_full_screen_player", "Full-screen player"], size = 32) {
                DesktopMenuBarPanel.close(); actions.fullScreen()
            }
            PanelButton(Icons.Rounded.Settings, DesktopStrings["settings", "Settings"], size = 32) {
                DesktopMenuBarPanel.close(); actions.settings()
            }
            PanelButton(Icons.Rounded.PowerSettingsNew, DesktopStrings["d_quit_bitchord", "Quit ReChord"], size = 32, onClick = actions.quit)
        }
    }
}

/** Elapsed and remaining around a thin bar; click or drag to seek. */
@Composable
private fun SeekLine(playback: DesktopPlaybackState, enabled: Boolean, onSeek: (Long) -> Unit) {
    val duration = playback.durationMs
    var dragging by remember { mutableStateOf<Float?>(null) }
    val fraction = dragging ?: if (duration > 0) (playback.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val seekable = enabled && duration > 0
    Box(
        Modifier.fillMaxWidth().height(20.dp)
            .pointerInput(seekable, duration) {
                if (!seekable) return@pointerInput
                detectTapGestures { onSeek(((it.x / size.width).coerceIn(0f, 1f) * duration).toLong()) }
            }
            .pointerInput(seekable, duration) {
                if (!seekable) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { onSeek((it * duration).toLong()) }; dragging = null },
                    onDragCancel = { dragging = null },
                ) { change, _ ->
                    change.consume()
                    dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            }
            .drawBehind {
                val h = 4.dp.toPx()
                val top = (size.height - h) / 2
                drawRoundRect(Color.White.copy(alpha = 0.22f), Offset(0f, top), Size(size.width, h), CornerRadius(h / 2))
                drawRoundRect(ON, Offset(0f, top), Size(size.width * fraction, h), CornerRadius(h / 2))
            },
    )
    Row(Modifier.fillMaxWidth()) {
        Text(clock((fraction * duration).toLong()), color = ON_SOFT, fontSize = 11.sp)
        Spacer(Modifier.weight(1f))
        Text(if (duration > 0) "−" + clock(duration - (fraction * duration).toLong()) else "", color = ON_SOFT, fontSize = 11.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PanelButton(
    icon: ImageVector,
    label: String,
    size: Int,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    TooltipArea(
        tooltip = {
            Text(
                label, color = ON, fontSize = 12.sp, maxLines = 1, softWrap = false,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xE6202020)).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        },
        delayMillis = 500,
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(size.dp).then(if (filled) Modifier.clip(CircleShape).background(ON) else Modifier),
        ) {
            com.music.bitchord.ui.components.SwapIcon(icon) { glyph ->
                Icon(glyph, contentDescription = label, tint = if (filled) Color.Black else ON, modifier = Modifier.size((size * 0.6f).dp))
            }
        }
    }
}

private fun clock(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000).toInt()
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

private const val ART_PX = 600
