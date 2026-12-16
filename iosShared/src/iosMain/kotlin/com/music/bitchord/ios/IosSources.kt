package com.music.bitchord.ios

import com.music.bitchord.data.concurrentSetOf
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.sources.SourcePlatform
import com.music.bitchord.data.sources.SourcePrefs
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSBundle
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.darwin.NSObjectProtocol
import kotlin.concurrent.Volatile

/** One Keychain read: [value] is null when the key is absent; [ok] is false when the Keychain could not be read at all. */
class IosSecureRead(val value: String?, val ok: Boolean)

/** Strings kept in the Keychain, by key; Swift implements it (SecureStore in iOSApp.swift). */
interface IosSecureStore {
    fun read(key: String): IosSecureRead
    /** Null deletes. False when the Keychain refused it. */
    fun write(key: String, value: String?): Boolean
}

/**
 * The music sources on iOS: iOS's answers to [SourcePlatform] and the
 * registry's preferences, which hold addon addresses (often with a private
 * token in the path) and so live in the Keychain, as the phone keeps them in
 * its encrypted preferences.
 */
object IosSources {
    private val _quality = MutableStateFlow(
        IosPrefs.string("streamQuality")?.let { name -> AudioQuality.entries.firstOrNull { it.name == name } }
            ?: AudioQuality.LOSSLESS,
    )

    /** The stream ceiling: what a source may serve. The phone's default, Lossless. */
    val quality: StateFlow<AudioQuality> = _quality.asStateFlow()

    /** URLs a source said were HLS or DASH manifests; AVAudioFile plays neither. Bounded, as StreamContainer's is. */
    private val declared = concurrentSetOf<String>()

    /** Swift calls this once at launch. */
    fun install(store: IosSecureStore) {
        SourcePlatform.audioCeiling = { _quality.value }
        SourcePlatform.downloadQuality = { DownloadQuality.HIGH } // no downloads on iOS yet
        // A shared, float-mixed session: nothing reaches a DAC exactly, so addons that insist on it stay out.
        SourcePlatform.losslessOutputCapable = { false }
        SourcePlatform.versionName = NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String ?: ""
        SourcePlatform.declareTransport = { url, _ ->
            if (declared.size >= 256) declared.clear()
            declared += url
        }
        SourcePlatform.isManifest = { url ->
            url in declared || url.substringBefore('?').lowercase().let { it.endsWith(".m3u8") || it.endsWith(".mpd") }
        }
        initRegistry(store)
        // Copies cached under one set of sources or one ceiling are not what another would serve.
        scope.launch {
            SourceRegistry.configs.map { list -> list.map { Triple(it.id, it.enabled, it.baseUrl) } }
                .distinctUntilChanged().drop(1)
                .collect { IosPlayback.forgetSourceCopies() }
        }
    }

    private val scope = MainScope()
    private var waitingForUnlock: NSObjectProtocol? = null

    /**
     * Reads the registry from the Keychain. Before the first unlock after a
     * restart the Keychain cannot be read; the registry is then left as it is
     * (writes dropped, see [KeychainPrefs]) and read again once it can be.
     */
    private fun initRegistry(store: IosSecureStore) {
        try {
            SourceRegistry.init(KeychainPrefs(store))
        } catch (e: KeychainUnavailable) {
            if (waitingForUnlock != null) return
            waitingForUnlock = NSNotificationCenter.defaultCenter.addObserverForName(
                UIApplicationProtectedDataDidBecomeAvailable, null, NSOperationQueue.mainQueue,
            ) { _ ->
                waitingForUnlock?.let(NSNotificationCenter.defaultCenter::removeObserver)
                waitingForUnlock = null
                initRegistry(store)
            }
        }
    }

    fun setQuality(quality: AudioQuality) {
        if (quality == _quality.value) return
        _quality.value = quality
        IosPrefs.putString("streamQuality", quality.name)
        IosPlayback.forgetSourceCopies()
    }

    fun cycleQuality() {
        val all = AudioQuality.entries
        val next = all[(all.indexOf(_quality.value) + 1) % all.size]
        _quality.value = next
        IosPrefs.putString("streamQuality", next.name)
        IosPlayback.forgetSourceCopies()
    }

    /** Whether the engine can play [stream] as a file: what librempeg decodes, not manifests or Atmos (stereo is played). */
    fun playable(stream: SourceStream): Boolean {
        val codec = stream.format.codec?.lowercase()
        return !SourcePlatform.isManifest(stream.url) && !stream.format.isDolbyAtmos &&
            (codec == null || codec in PLAYABLE_CODECS)
    }

    /** The cache file's extension: librempeg probes the content, so this only names it. */
    fun extensionFor(stream: SourceStream): String = when (stream.format.codec?.lowercase()) {
        "flac" -> "flac"
        "mp3" -> "mp3"
        "wav" -> "wav"
        "aiff" -> "aiff"
        "opus", "vorbis", "ogg" -> "ogg"
        "ac3", "eac3", "ec-3", "ac4", "ac-4" -> "mka"
        else -> "m4a"
    }

    /** Every extension [extensionFor] gives. */
    val EXTENSIONS = listOf("flac", "m4a", "mp3", "wav", "aiff", "ogg", "mka")

    private val PLAYABLE_CODECS = setOf(
        "aac", "mp4a", "mp4", "m4a", "alac", "flac", "mp3", "wav", "aiff",
        "opus", "vorbis", "ogg", "ac3", "eac3", "ec-3", "ac4", "ac-4",
    )
}

private class KeychainUnavailable : IllegalStateException("The Keychain cannot be read before the first unlock")

/**
 * The registry's keys in the Keychain. Not one transaction as a preferences
 * edit is, so the booleans (the one-time JioSaavn migration flag) are written
 * only once every string has been: a failure part-way can leave the flag
 * unset, which repeats the opt-out, never set over a list that was not saved.
 * After a read the Keychain refused, nothing is written: an empty answer from
 * a locked Keychain must not overwrite the addons it holds.
 */
private class KeychainPrefs(private val store: IosSecureStore) : SourcePrefs {
    @Volatile private var unreadable = false

    private fun read(key: String): String? {
        val result = store.read(key)
        if (!result.ok) {
            unreadable = true
            throw KeychainUnavailable()
        }
        return result.value
    }

    override fun getString(key: String): String? = read(key)
    override fun getBoolean(key: String, default: Boolean): Boolean = read(key)?.toBooleanStrictOrNull() ?: default
    override fun write(strings: Map<String, String>, booleans: Map<String, Boolean>) {
        if (unreadable) return
        val saved = strings.all { (key, value) -> store.write(key, value) }
        if (saved) {
            booleans.forEach { (key, value) -> store.write(key, value.toString()) }
        } else {
            TrackLog.w("IosSources", "the Keychain refused the sources; the migration flag is left as it was")
        }
    }
}
