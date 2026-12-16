package com.music.bitchord.data.sources

import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import kotlin.concurrent.Volatile

/**
 * What the music sources need from the app around them. The phone installs
 * its own at startup (BitChordApplication), before [SourceRegistry.init]:
 * its settings, its codec probe, its output's capabilities, its build's
 * version and cleartext policy, and its media layer's manifest handling. The
 * settings default as the phone's do (Lossless ceiling and downloads, 5 s of
 * upgrade slack); the rest as a platform without those answers: no lossless
 * output, no Dolby Atmos, cleartext refused.
 */
object SourcePlatform {
    /** The stream ceiling in force (the phone's AppSettings.effectiveAudioQuality). */
    @Volatile var audioCeiling: () -> AudioQuality = { AudioQuality.LOSSLESS }

    /** The download rung (AppSettings.downloadQuality). */
    @Volatile var downloadQuality: () -> DownloadQuality = { DownloadQuality.LOSSLESS }

    /** How far an upgrade's length may stray from the track's (AppSettings.upgradeLengthSlackSeconds). */
    @Volatile var upgradeSlackSeconds: () -> Int = { 5 }

    /** Whether an output that carries lossless audio exactly is available (LosslessOutput.capable). */
    @Volatile var losslessOutputCapable: () -> Boolean = { false }

    /** Whether Dolby Atmos is wanted and playable here (DeviceCodecs.atmosWanted). */
    @Volatile var atmosWanted: () -> Boolean = { false }

    /** Why Atmos is refused here, for the log (DeviceCodecs.atmosRefusal). */
    @Volatile var atmosRefusal: () -> String = { "no Dolby Atmos decoder" }


    /** Whether this build lets cleartext HTTP reach [url]. */
    @Volatile var cleartextPermitted: (url: String) -> Boolean = { false }

    /** The app's version name, for the addon User-Agent. */
    @Volatile var versionName: String = ""

    /** Records that [url] is an HLS or DASH manifest, as its source said (StreamContainer.declare). */
    @Volatile var declareTransport: (url: String, transport: String) -> Unit = { _, _ -> }

    /** Whether [url] is a manifest rather than the audio (StreamContainer.isManifest). */
    @Volatile var isManifest: (url: String) -> Boolean = { false }

    /** [url]'s host as the phone's Uri.parse reads it; null when it has none. */
    @Volatile var hostOf: (url: String) -> String? = ::platformHostOf
}

/** The keys the sources keep, as the phone's encrypted preferences file holds them. */
interface SourcePrefs {
    fun getString(key: String): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    /** One write, as one SharedPreferences edit: all of it lands or none of it. */
    fun write(strings: Map<String, String> = emptyMap(), booleans: Map<String, Boolean> = emptyMap())
}
