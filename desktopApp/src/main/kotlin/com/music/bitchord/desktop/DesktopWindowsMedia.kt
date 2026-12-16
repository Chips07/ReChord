package com.music.bitchord.desktop

import java.util.concurrent.atomic.AtomicBoolean

/**
 * The system media controls: on Windows the System Media Transport Controls (the
 * volume flyout's media card, the lock screen, the media keys); on macOS Now Playing
 * in Control Center and the menu bar, and the F7/F8/F9 keys (`bitchord_macmedia`,
 * built from `native/macmedia/mac_media_jni.m` with the same natives).
 *
 * The Windows counterpart of [DesktopMprisController], and the same contract:
 * the player hands it state, it hands back button presses. What it talks to is
 * WinRT, which the JVM cannot reach, so the work happens in `bitchord_smtc.dll`
 * beside the analyser.
 *
 * Absent, everything here is a no-op. The library is only built by MSVC, so a
 * Linux cross-build of the Windows archive has no SMTC in it — the installers,
 * which CI builds on Windows, do.
 */
internal object DesktopWindowsMedia {

    private val started = AtomicBoolean(false)

    private val shutdownHookAdded = AtomicBoolean(false)

    @Volatile
    private var controller: Controller? = null

    /** What a media key does, filled in by the player. */
    internal class Controller(
        val onPlay: () -> Unit,
        val onPause: () -> Unit,
        val onNext: () -> Unit,
        val onPrevious: () -> Unit,
        val onStop: () -> Unit,
        /** Moves playback to a position the shell's scrubber was dragged to, in milliseconds. */
        val onSeek: (Long) -> Unit,
    )

    private val available: Boolean by lazy {
        val library = when {
            DesktopPlatform.isWindows -> LIBRARY
            DesktopPlatform.isMac -> MAC_LIBRARY
            else -> return@lazy false
        }
        runCatching { DesktopAnalysisRuntime.loadNative(library) }
            .onFailure { DesktopTrackLog.log("System media controls unavailable: ${it.message}") }
            .isSuccess
    }

    fun start(controller: Controller) {
        // Held whether or not the library is there, so what a button does is
        // decided in one place and can be checked without Windows.
        this.controller = controller
        if (!available || !started.compareAndSet(false, true)) return
        if (!nativeStart()) {
            started.set(false)
            DesktopTrackLog.log("Windows media controls could not be created")
            return
        }
        // Quitting from the tray is exitProcess, which never reaches the window's onDispose. The
        // library's pump thread was then still running when the DLL unloaded, and destroying a
        // joinable std::thread aborts the process — every quit ended in a native crash.
        if (shutdownHookAdded.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(Thread(::stop, "bitchord-smtc-stop"))
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        controller = null
        runCatching { nativeStop() }
    }

    /** Publishes the current track. Called on every change the shell would show. */
    fun publish(state: DesktopPlaybackState) {
        if (!started.get()) return
        val song = state.song
        runCatching {
            nativeUpdate(
                song?.title.orEmpty(),
                song?.artist.orEmpty(),
                song?.albumName.orEmpty(),
                song?.thumbnailUrl.orEmpty(),
                state.isPlaying,
                state.positionMs,
                state.durationMs,
            )
        }
    }

    /** Called from the native side when a media key or the shell's card is used. */
    @JvmStatic
    fun onButton(button: Int) {
        val target = controller ?: return
        when (button) {
            BUTTON_PLAY -> target.onPlay()
            BUTTON_PAUSE -> target.onPause()
            BUTTON_NEXT -> target.onNext()
            BUTTON_PREVIOUS -> target.onPrevious()
            BUTTON_STOP -> target.onStop()
        }
    }

    /** Called from the native side when the shell's scrubber is dragged to a new position. */
    @JvmStatic
    fun onSeek(positionMs: Long) {
        controller?.onSeek(positionMs)
    }

    /**
     * macOS: makes an undecorated, transparent window the menu-bar panel — a glass card that opens over
     * any space, a fullscreen app's too. Call before the window is shown; false when it could not be done.
     */
    fun styleMenuBarPanel(windowHandle: Long): Boolean =
        DesktopPlatform.isMac && available && runCatching { nativeStylePanel(windowHandle) }.getOrDefault(false)

    private external fun nativeStylePanel(window: Long): Boolean

    /** The panel is gone: stop watching clicks in other apps. */
    fun menuBarPanelClosed() {
        if (DesktopPlatform.isMac && available) runCatching { nativePanelClosed() }
    }

    private external fun nativePanelClosed()

    /** Called from the native side on a click in another app while the panel is open. */
    @JvmStatic
    fun onPanelOutsideClick() {
        java.awt.EventQueue.invokeLater(DesktopMenuBarPanel::closedByOutsideClick)
    }

    private external fun nativeStart(): Boolean
    private external fun nativeStop()
    private external fun nativeUpdate(
        title: String,
        artist: String,
        album: String,
        artUrl: String,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
    )

    private const val LIBRARY = "bitchord_smtc"
    private const val MAC_LIBRARY = "bitchord_macmedia"

    private const val BUTTON_PLAY = 0
    private const val BUTTON_PAUSE = 1
    private const val BUTTON_NEXT = 2
    private const val BUTTON_PREVIOUS = 3
    private const val BUTTON_STOP = 4
}
