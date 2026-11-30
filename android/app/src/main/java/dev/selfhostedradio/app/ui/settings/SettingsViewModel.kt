package dev.selfhostedradio.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.selfhostedradio.app.AppContainer
import dev.selfhostedradio.app.data.AppSettings
import dev.selfhostedradio.app.data.SourceMode
import dev.selfhostedradio.app.data.ThemeMode
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.sample
import dev.selfhostedradio.app.discovery.DiscoveredServer
import dev.selfhostedradio.app.discovery.DiscoveryState
import dev.selfhostedradio.app.discovery.ProbeStatus
import dev.selfhostedradio.app.discovery.ServerDiscovery
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.URI

sealed interface ManualState {
    data object Idle : ManualState
    data object Checking : ManualState
    data class Failed(val message: String) : ManualState
}

class SettingsViewModel(private val c: AppContainer) : ViewModel() {
    val settings: StateFlow<AppSettings> = c.settings.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    /** Discovery runs only while this screen is visible and server mode is on. */
    val discovery: StateFlow<DiscoveryState> = c.settings.settings
        .map { if (it.mode == SourceMode.SERVER) it.dnsSdDomain.orEmpty() else null }
        .distinctUntilChanged()
        .flatMapLatest { domain -> if (domain == null) flowOf(DiscoveryState()) else c.discovery.discover(domain) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiscoveryState())

    // Custom-hue slider: preview live while dragging without writing to disk every frame.
    private val hueDrafts = MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        viewModelScope.launch {
            @OptIn(kotlinx.coroutines.FlowPreview::class)
            hueDrafts.sample(120).collect { c.settings.setThemeSeed(it) }
        }
        // If the selected server is re-advertised under a new name, keep the saved name current.
        viewModelScope.launch {
            discovery.collect { d ->
                val s = settings.value
                val match = d.servers.firstOrNull { it.url == s.serverUrl && it.status is ProbeStatus.Ok }
                if (match != null && match.name != s.serverName) c.settings.setServer(match.url, match.name)
            }
        }
    }

    private val _manual = MutableStateFlow<ManualState>(ManualState.Idle)
    val manual: StateFlow<ManualState> = _manual.asStateFlow()

    fun setMode(mode: SourceMode) = viewModelScope.launch {
        if (mode != settings.value.mode) c.player.stop() // stream URLs differ per source
        c.settings.setMode(mode)
    }

    fun select(server: DiscoveredServer) = viewModelScope.launch {
        if (server.url != settings.value.serverUrl) c.player.stop()
        c.settings.setServer(server.url, server.name)
    }

    fun connectManual(input: String) = viewModelScope.launch {
        val url = normalizeUrl(input) ?: run {
            _manual.value = ManualState.Failed("That doesn't look like an address")
            return@launch
        }
        _manual.value = ManualState.Checking
        when (val r = ServerDiscovery.probe(url)) {
            is ProbeStatus.Ok -> {
                if (url != settings.value.serverUrl) c.player.stop()
                c.settings.setServer(url, null)
                _manual.value = ManualState.Idle
            }
            is ProbeStatus.Failed -> _manual.value = ManualState.Failed("No server at $url (${r.reason})")
            ProbeStatus.Checking -> Unit
        }
    }

    fun setDnsSdDomain(domain: String) = viewModelScope.launch { c.settings.setDnsSdDomain(domain) }

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { c.settings.setThemeMode(mode) }

    /** null = wallpaper colors (Android 12+) / brand color. */
    fun setThemeSeed(argb: Int?) = viewModelScope.launch { c.settings.setThemeSeed(argb) }

    fun previewSeed(argb: Int) {
        hueDrafts.tryEmit(argb)
    }

    /** Applies to every channel; takes effect on the next play (and live, if one is playing). */
    fun setDefaultQuality(kbps: Int) = viewModelScope.launch {
        c.settings.setDefaultQuality(kbps)
        c.replayWithCurrentSettings()
    }

    companion object {
        /** "192.168.1.10" -> "http://192.168.1.10:8080"; keeps an explicit scheme/port/path. */
        fun normalizeUrl(input: String): String? {
            val raw = input.trim()
            if (raw.isEmpty()) return null
            val withScheme = if ("://" in raw) raw else "http://$raw"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            if (uri.host.isNullOrEmpty() || uri.scheme !in setOf("http", "https")) return null
            val port = if (uri.port == -1 && uri.scheme == "http") 8080 else uri.port
            val path = uri.path?.trimEnd('/')?.ifEmpty { null }
            return URI(uri.scheme, null, uri.host, port, path, null, null).toString()
        }
    }
}
