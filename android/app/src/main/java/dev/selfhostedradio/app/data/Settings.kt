package dev.selfhostedradio.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

enum class SourceMode {
    /** The app scrapes KSGN/KUSC and polls their metadata itself. */
    LOCAL,

    /** The app uses a selfhosted-radio server for streams and WebSocket metadata. */
    SERVER,
}

/** App brightness ("dark theme") choice. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

data class AppSettings(
    val mode: SourceMode = SourceMode.LOCAL,
    /** Base URL of the selected server, e.g. http://192.168.1.10:8080 */
    val serverUrl: String? = null,
    val serverName: String? = null,
    /** Extra wide-area DNS-SD domain to browse (for cross-subnet discovery). */
    val dnsSdDomain: String? = null,
    /** Target bitrate for every channel (kbps), or [Quality.HIGHEST]. */
    val defaultQuality: Int = Quality.DEFAULT,
    /** Per-channel overrides picked on a channel's card: station id -> stream id. */
    val preferredStreams: Map<String, String> = emptyMap(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Seed color (ARGB) for the generated color scheme; null = wallpaper (Android 12+) or the brand color. */
    val themeSeed: Int? = null,
) {
    /** The stream to play for [station]: its override if still offered, else the default quality. */
    fun streamFor(station: Station): StreamInfo? =
        station.streams.firstOrNull { it.id == preferredStreams[station.id] }
            ?: pickStream(station.streams, defaultQuality)
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private object Keys {
        val MODE = stringPreferencesKey("mode")
        val SERVER_URL = stringPreferencesKey("server_url")
        val SERVER_NAME = stringPreferencesKey("server_name")
        val DNSSD_DOMAIN = stringPreferencesKey("dnssd_domain")
        val DEFAULT_QUALITY = intPreferencesKey("default_quality")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val THEME_SEED = intPreferencesKey("theme_seed")
        const val STREAM_PREFIX = "stream_"
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p -> p.toSettings() }.distinctUntilChanged()

    private fun Preferences.toSettings() = AppSettings(
        mode = this[Keys.MODE]?.let { runCatching { SourceMode.valueOf(it) }.getOrNull() } ?: SourceMode.LOCAL,
        serverUrl = this[Keys.SERVER_URL],
        serverName = this[Keys.SERVER_NAME],
        dnsSdDomain = this[Keys.DNSSD_DOMAIN],
        defaultQuality = this[Keys.DEFAULT_QUALITY] ?: Quality.DEFAULT,
        themeMode = this[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM,
        themeSeed = this[Keys.THEME_SEED],
        preferredStreams = asMap().entries
            .filter { it.key.name.startsWith(Keys.STREAM_PREFIX) }
            .associate { it.key.name.removePrefix(Keys.STREAM_PREFIX) to it.value.toString() },
    )

    suspend fun setMode(mode: SourceMode) = context.dataStore.edit { it[Keys.MODE] = mode.name }

    suspend fun setServer(url: String, name: String?) = context.dataStore.edit {
        it[Keys.SERVER_URL] = url
        if (name != null) it[Keys.SERVER_NAME] = name else it.remove(Keys.SERVER_NAME)
        it[Keys.MODE] = SourceMode.SERVER.name
    }

    suspend fun setDnsSdDomain(domain: String?) = context.dataStore.edit {
        val d = domain?.trim()?.trim('.')
        if (d.isNullOrEmpty()) it.remove(Keys.DNSSD_DOMAIN) else it[Keys.DNSSD_DOMAIN] = d
    }

    /** Sets the default quality and clears per-channel overrides so it takes effect everywhere. */
    suspend fun setDefaultQuality(kbps: Int) = context.dataStore.edit { p ->
        p[Keys.DEFAULT_QUALITY] = kbps
        p.asMap().keys.filter { it.name.startsWith(Keys.STREAM_PREFIX) }.forEach { p.remove(it) }
    }

    suspend fun setThemeMode(mode: ThemeMode) = context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }

    /** null = wallpaper colors (Android 12+) or the brand color. */
    suspend fun setThemeSeed(argb: Int?) = context.dataStore.edit {
        if (argb == null) it.remove(Keys.THEME_SEED) else it[Keys.THEME_SEED] = argb
    }

    suspend fun setPreferredStream(stationId: String, streamId: String) = context.dataStore.edit {
        it[stringPreferencesKey(Keys.STREAM_PREFIX + stationId)] = streamId
    }
}
