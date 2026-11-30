package dev.selfhostedradio.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.selfhostedradio.app.AppContainer
import dev.selfhostedradio.app.data.AppSettings
import dev.selfhostedradio.app.data.NowPlaying
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StationsState
import dev.selfhostedradio.app.data.StreamInfo
import dev.selfhostedradio.app.playback.PlayerState
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val settings: AppSettings = AppSettings(),
    val stations: StationsState = StationsState.Loading,
    val nowPlaying: Map<String, NowPlaying> = emptyMap(),
    val player: PlayerState = PlayerState(),
) {
    fun selectedStream(station: Station): StreamInfo =
        settings.streamFor(station) ?: station.streams.first()

    /** Channels grouped by broadcaster, in list order. */
    val groups: List<Pair<String, List<Station>>>
        get() = (stations as? StationsState.Loaded)?.stations.orEmpty()
            .groupBy { it.network ?: "" }.toList()
}

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val state: StateFlow<HomeUiState> = combine(
        c.settings.settings,
        c.repository.stations,
        c.repository.nowPlaying,
        c.player.state,
        ::HomeUiState,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    fun togglePlay(station: Station) {
        val s = state.value
        if (s.player.active && s.player.stationId == station.id) c.player.stop()
        else c.player.play(station, s.selectedStream(station))
    }

    fun selectStream(station: Station, stream: StreamInfo) {
        viewModelScope.launch { c.settings.setPreferredStream(station.id, stream.id) }
        val p = state.value.player
        // Switch live if this station is playing.
        if (p.active && p.stationId == station.id && p.streamId != stream.id) c.player.play(station, stream)
    }

    fun refresh() = c.repository.refresh()
}
