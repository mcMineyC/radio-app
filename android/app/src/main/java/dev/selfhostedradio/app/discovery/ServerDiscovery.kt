package dev.selfhostedradio.app.discovery

import android.content.Context
import android.util.Log
import dev.selfhostedradio.app.data.server.ServerRadioSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DiscoveryState(
    val servers: List<DiscoveredServer> = emptyList(),
    val mdnsActive: Boolean = false,
    val wideAreaScanning: Boolean = false,
)

/**
 * Finds selfhosted-radio servers by multicast mDNS (local link, or other
 * subnets via an mDNS reflector) and wide-area DNS-SD (other subnets via
 * unicast DNS), then checks each one answers /api/info.
 */
class ServerDiscovery(context: Context) {
    private val nsd = NsdDiscovery(context.applicationContext)
    private val wideArea = WideAreaDiscovery(context.applicationContext)

    fun discover(extraDomain: String?): Flow<DiscoveryState> = channelFlow {
        val mdns = MutableStateFlow<List<DiscoveredServer>>(emptyList())
        val mdnsActive = MutableStateFlow(true)
        val wide = MutableStateFlow<List<DiscoveredServer>>(emptyList())
        val wideScanning = MutableStateFlow(true)
        val probes = MutableStateFlow<Map<String, ProbeStatus>>(emptyMap())

        launch {
            nsd.discover()
                .catch { Log.w(TAG, "mDNS discovery failed", it) }
                .collect { mdns.value = it }
            mdnsActive.value = false
        }
        launch {
            while (true) {
                wideScanning.value = true
                wide.value = try {
                    wideArea.discover(extraDomain)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "DNS-SD discovery failed", e)
                    wide.value
                }
                wideScanning.value = false
                delay(30_000)
            }
        }

        combine(mdns, wide, probes, mdnsActive, wideScanning) { m, w, p, mActive, wScanning ->
            val merged = (m + w).groupBy { it.url }.map { (url, entries) ->
                entries.first().copy(
                    methods = entries.flatMap { it.methods }.toSet(),
                    domain = entries.firstNotNullOfOrNull { it.domain },
                    status = p[url] ?: ProbeStatus.Checking,
                )
            }
            // Probe anything we haven't checked yet.
            for (s in merged) if (s.url !in p) {
                probes.update { it + (s.url to ProbeStatus.Checking) }
                launch { probes.update { it + (s.url to probe(s.url)) } }
            }
            DiscoveryState(merged.sortedBy { it.name.lowercase() }, mActive, wScanning)
        }.collect { send(it) }
    }

    companion object {
        private const val TAG = "ServerDiscovery"

        suspend fun probe(url: String): ProbeStatus = try {
            ProbeStatus.Ok(ServerRadioSource.probe(url).version)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProbeStatus.Failed(e.message ?: e.javaClass.simpleName)
        }
    }
}
