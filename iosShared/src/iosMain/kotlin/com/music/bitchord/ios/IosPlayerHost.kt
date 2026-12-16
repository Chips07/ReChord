package com.music.bitchord.ios

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.LastPlayerScreen
import com.music.bitchord.data.settings.NowPlayingLayout
import com.music.bitchord.data.settings.PlayerTheme
import com.music.bitchord.data.settings.SmartAnalysis
import com.music.bitchord.data.settings.VinylAppearance
import com.music.bitchord.data.settings.VinylColorMode
import com.music.bitchord.data.settings.VinylFinish
import com.music.bitchord.ui.player.AudioOutputDevice
import com.music.bitchord.ui.player.CanvasVideoSpec
import com.music.bitchord.ui.player.LyricsRomanizationResult
import com.music.bitchord.ui.player.LyricsTranslationResult
import com.music.bitchord.ui.player.OutputFormatUi
import com.music.bitchord.ui.player.PartyUi
import com.music.bitchord.ui.player.PlayerHost
import com.music.bitchord.ui.player.PlayerSettingsSource
import com.music.bitchord.ui.player.SystemVolume
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The player's settings on iOS: the desktop's defaults (DesktopPlayerSettings)
 * the ones iOS's Settings show are kept in NSUserDefaults (IosPrefs).
 */
object IosPlayerSettings : PlayerSettingsSource {
    override val animatedCanvas = MutableStateFlow(true)
    override val audioQualityCellular = MutableStateFlow(AudioQuality.MEDIUM)
    override val audioQualityWifi = MutableStateFlow(AudioQuality.MEDIUM)
    override val canvasOverCellular = MutableStateFlow(true)
    override val fullBleedArtwork = MutableStateFlow(false)
    override val hideSongStatus = MutableStateFlow(false)
    override val showQueueHistory = MutableStateFlow(false)
    override val hideVolumeBar = MutableStateFlow(true) // iOS owns volume: hardware keys and Control Center
    override val hideStatusBar = MutableStateFlow(false)
    override val lastPlayerScreen = MutableStateFlow(LastPlayerScreen.entries.first())
    override val playerTheme = MutableStateFlow(PlayerTheme.entries.first())
    override val lyricsBlur = IosPrefs.bool("lyricsBlur", true)
    override val lyricsOffsetMs = MutableStateFlow(0)
    override val lyricsSourceOrder = MutableStateFlow<List<LyricsSource>>(LyricsSource.offered)
    override val meteredConnection = MutableStateFlow<Boolean?>(false)
    override val streamCeilingOverride = MutableStateFlow<AudioQuality?>(null)
    override val prioritizeSpotifyCanvas = MutableStateFlow(false)
    override val reduceAnimation = IosPrefs.bool("reduceAnimation", false)
    override val reduceDynamicBlur = IosPrefs.bool("reduceDynamicBlur", false)
    override val disableBlendEffects = MutableStateFlow(false)
    override val showNerdStats = IosPrefs.bool("showNerdStats", false)
    override val smartAnalysis = IosAudioEngine.analysis
    override val automixDetail = MutableStateFlow<String?>(null)
    override val smartFadeEnabled: StateFlow<Boolean> =
        IosPlayback.state.map { it.automix }.distinctUntilChanged().stateIn(CoroutineScope(SupervisorJob() + Dispatchers.Main), SharingStarted.Eagerly, false)
    override val smartMixInProgress = IosAudioEngine.mixing
    override val smartMixBlend = MutableStateFlow(null)
    override val smartMixView = MutableStateFlow(null)
    override val smartMixProgress = MutableStateFlow(0f)
    override val smartMixPreview = MutableStateFlow(null)
    override val smartTransitionWindow = IosAudioEngine.transitionWindow
    override val spotifyCanvasAutoHide = MutableStateFlow(true)
    override val syncedLyrics = IosPrefs.bool("syncedLyrics", true)
    override val translationLanguage = MutableStateFlow("")
    override val versionAlignmentInProgress = MutableStateFlow(false)

    /** The player's style: the default player, Vinyl or Poster. Saved as the enum's name. */
    val nowPlayingLayout = MutableStateFlow(
        NowPlayingLayout.entries.firstOrNull { it.name == IosPrefs.string("nowPlayingLayout") } ?: NowPlayingLayout.DEFAULT,
    )

    fun setNowPlayingLayout(value: NowPlayingLayout) {
        nowPlayingLayout.value = value
        IosPrefs.putString("nowPlayingLayout", value.name)
    }

    override val vinylAppearance = MutableStateFlow(
        VinylAppearance().let { default ->
            VinylAppearance(
                colorMode = VinylColorMode.entries.firstOrNull { it.name == IosPrefs.string("vinylColorMode") } ?: default.colorMode,
                finish = VinylFinish.entries.firstOrNull { it.name == IosPrefs.string("vinylFinish") } ?: default.finish,
                customColor = IosPrefs.int("vinylCustomColor", default.customColor),
                secondaryColor = IosPrefs.string("vinylSecondaryColor")?.toIntOrNull(),
            )
        },
    )

    fun setVinylAppearance(value: VinylAppearance) {
        if (vinylAppearance.value == value) return
        vinylAppearance.value = value
        IosPrefs.putString("vinylColorMode", value.colorMode.name)
        IosPrefs.putString("vinylFinish", value.finish.name)
        IosPrefs.putInt("vinylCustomColor", value.customColor)
        // A string, so "no second colour" is the key's absence, not a colour that happens to be 0.
        IosPrefs.putString("vinylSecondaryColor", value.secondaryColor?.toString())
    }

    override fun setLastPlayerScreen(value: LastPlayerScreen) {
        lastPlayerScreen.value = value
    }

    override fun setLyricsOffsetMs(value: Int) {
        lyricsOffsetMs.value = value
    }

    override fun setMixViewOpen(open: Boolean) = Unit
}

/** Where the host's derived flows run. */
private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/**
 * What the shared player asks of iOS. Canvas video, lyrics translation and the
 * output picker are not there yet; each says so by doing nothing, as the
 * desktop's did before it had them.
 */

object IosPlayerHost : PlayerHost {
    override val settings: PlayerSettingsSource = IosPlayerSettings

    override fun cachedCanvas(song: Song): CanvasArtwork? = null

    override suspend fun canvasFor(song: Song): CanvasArtwork? = null

    @Composable
    override fun CanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) = Unit

    @Composable
    override fun rememberRemoteArtworkUrl(song: Song?): String? = song?.thumbnailUrl

    override val volume: SystemVolume = object : SystemVolume {
        override val level: StateFlow<Float> = MutableStateFlow(1f)
        override fun set(level: Float) = Unit
        override fun refresh() = Unit
    }

    @Composable
    override fun rememberAudioOutputs(): List<AudioOutputDevice> = emptyList()

    @Composable
    override fun rememberOutputPicker(onOpen: () -> Unit): () -> Unit = onOpen

    override fun selectAudioOutput(id: Int?) = Unit

    override val outputFormat: StateFlow<OutputFormatUi> =
        IosPlayback.route.map(::iosOutputFormat).stateIn(hostScope, SharingStarted.Eagerly, OutputFormatUi())

    override val party: StateFlow<PartyUi> = MutableStateFlow(PartyUi())

    override suspend fun translateLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsTranslationResult = LyricsTranslationResult.Unavailable

    override suspend fun romanizeLyrics(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): LyricsRomanizationResult = LyricsRomanizationResult.Unavailable

    override fun showMessage(message: String) {
        println("ReChord: $message")
    }

    @Composable
    override fun AudioPipelineDialog(hazeState: HazeState, isPlaying: Boolean, onDismiss: () -> Unit) =
        IosAudioPipelineDrawer(hazeState, onDismiss)
}
