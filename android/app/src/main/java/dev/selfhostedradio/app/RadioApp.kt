package dev.selfhostedradio.app

import android.app.Application
import dev.selfhostedradio.app.data.NetworkMonitor
import dev.selfhostedradio.app.data.RadioRepository
import dev.selfhostedradio.app.data.SettingsStore
import dev.selfhostedradio.app.data.StationsState
import dev.selfhostedradio.app.discovery.ServerDiscovery
import dev.selfhostedradio.app.playback.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

class RadioApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Hand-rolled DI: one instance of each, shared by the UI and the playback service. */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(app)
    val network = NetworkMonitor(app)
    val repository = RadioRepository(settings, scope, network)
    val discovery = ServerDiscovery(app)
    val player = PlayerConnection(app)

    /**
     * After a quality change: if a channel is playing and the settings now pick a
     * different stream for it, switch to that stream. Call on the main thread.
     */
    suspend fun replayWithCurrentSettings() {
        val p = player.state.value
        if (!p.active || p.stationId == null) return
        val station = (repository.stations.value as? StationsState.Loaded)?.stations
            ?.firstOrNull { it.id == p.stationId } ?: return
        val stream = settings.settings.first().streamFor(station) ?: return
        if (stream.id != p.streamId) player.play(station, stream)
    }
}
