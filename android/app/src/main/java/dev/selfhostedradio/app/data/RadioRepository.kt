package dev.selfhostedradio.app.data

import dev.selfhostedradio.app.data.local.LocalRadioSource
import dev.selfhostedradio.app.data.server.ServerRadioSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn

sealed interface StationsState {
    data object Loading : StationsState
    /** Server mode is selected but no server has been chosen yet. */
    data object NeedsServer : StationsState
    data class Loaded(val stations: List<Station>) : StationsState
    data class Error(val message: String) : StationsState
}

/** Picks the source from settings and exposes stations + live metadata from it. */
class RadioRepository(settingsStore: SettingsStore, scope: CoroutineScope, private val network: NetworkMonitor? = null) {
    private val local = LocalRadioSource(network)

    private class SourceChoice(val source: RadioSource?) {
        val key get() = source?.key ?: "none"
    }

    private val source: Flow<SourceChoice> = settingsStore.settings
        .map { s ->
            SourceChoice(
                when (s.mode) {
                    SourceMode.LOCAL -> local
                    SourceMode.SERVER -> s.serverUrl?.let { ServerRadioSource(it, network) }
                },
            )
        }
        .distinctUntilChangedBy { it.key }

    private val refreshTick = MutableStateFlow(0)

    val stations: StateFlow<StationsState> = combine(source, refreshTick) { choice, _ -> choice }
        .flatMapLatest { choice ->
            flow {
                val src = choice.source
                if (src == null) {
                    emit(StationsState.NeedsServer)
                    return@flow
                }
                emit(StationsState.Loading)
                emit(
                    try {
                        StationsState.Loaded(src.stations())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        StationsState.Error(e.message ?: e.javaClass.simpleName)
                    },
                )
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), StationsState.Loading)

    /**
     * Latest now-playing per station id. Polling / the WebSocket only runs while
     * something (the UI or the playback service) is collecting this.
     */
    val nowPlaying: StateFlow<Map<String, NowPlaying>> = source
        .flatMapLatest { choice ->
            choice.source?.nowPlaying()?.runningFold(emptyMap<String, NowPlaying>()) { acc, np ->
                val prev = acc[np.station]
                // On an error, keep showing the last known track.
                val merged = if (np.error != null && prev?.track != null) prev.copy(error = np.error) else np
                acc + (np.station to merged)
            } ?: flowOf(emptyMap())
        }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun refresh() {
        refreshTick.value++
    }
}
