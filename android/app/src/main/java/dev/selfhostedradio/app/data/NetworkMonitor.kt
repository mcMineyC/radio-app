package dev.selfhostedradio.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Signals when a (new) default network becomes available, so pollers and the
 * WebSocket can retry immediately after a Wi-Fi drop instead of sitting out
 * their backoff.
 */
class NetworkMonitor(context: Context) {
    private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val available: SharedFlow<Unit> = events.asSharedFlow()

    init {
        context.getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    events.tryEmit(Unit)
                }
            })
    }

    /** Waits [ms], returning early if the network comes (back) up meanwhile. */
    suspend fun delayOrReconnect(ms: Long) {
        withTimeoutOrNull(ms) { available.first() }
    }
}
