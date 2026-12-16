package com.music.bitchord.data.sources

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.music.bitchord.BuildConfig
import com.music.bitchord.auth.EncryptedPrefs
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.StreamContainer
import com.music.bitchord.playback.audio.LosslessOutput

/**
 * The sources' own preferences file, opened as AuthStore opens its own (see
 * EncryptedPrefs), after [installAndroidSourceHooks]. Called where
 * `SourceRegistry.init(context)` was, before anything resolves a source.
 */
fun installAndroidSources(context: Context) {
    installAndroidSourceHooks()
    SourceRegistry.init(PreferencesSourcePrefs(EncryptedPrefs.open(context, "bitchord_sources", "bitchord_sources_plain")))
}

/**
 * The phone's answers to [SourcePlatform]: each reads the same app state the
 * sources read directly while they lived in :app. Needs no Context, so the
 * unit tests that steer those settings install it too.
 */
fun installAndroidSourceHooks() {
    SourcePlatform.audioCeiling = { AppSettings.effectiveAudioQuality }
    SourcePlatform.downloadQuality = { AppSettings.downloadQuality.value }
    SourcePlatform.upgradeSlackSeconds = { AppSettings.upgradeLengthSlackSeconds.value }
    SourcePlatform.losslessOutputCapable = { LosslessOutput.capable }
    SourcePlatform.atmosWanted = { DeviceCodecs.atmosWanted }
    SourcePlatform.atmosRefusal = { DeviceCodecs.atmosRefusal() }
    SourcePlatform.cleartextPermitted = ::cleartextPermitted
    SourcePlatform.versionName = BuildConfig.VERSION_NAME
    SourcePlatform.declareTransport = StreamContainer::declare
    SourcePlatform.isManifest = StreamContainer::isManifest
    SourcePlatform.hostOf = { url -> runCatching { Uri.parse(url).host }.getOrNull() }
}

private class PreferencesSourcePrefs(private val prefs: SharedPreferences) : SourcePrefs {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun write(strings: Map<String, String>, booleans: Map<String, Boolean>) {
        prefs.edit().apply {
            strings.forEach { (key, value) -> putString(key, value) }
            booleans.forEach { (key, value) -> putBoolean(key, value) }
        }.apply()
    }
}
