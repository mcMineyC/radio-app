package dev.selfhostedradio.app.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Multicast DNS-SD browsing through Android's NsdManager.
 *
 * Multicast never crosses a router by itself, but this also picks up services
 * from other subnets/VLANs when the network runs an mDNS reflector or gateway
 * (Avahi enable-reflector, UniFi "Multicast DNS", OpenWrt umdns, Cisco/Aruba
 * mDNS gateway...). Those re-announce the server on this link with its real,
 * routable address.
 */
internal class NsdDiscovery(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    fun discover(): Flow<List<DiscoveredServer>> = callbackFlow {
        val found = ConcurrentHashMap<String, DiscoveredServer>()
        // Before API 34, NsdManager can only resolve one service at a time, so queue them.
        val toResolve = Channel<NsdServiceInfo>(Channel.UNLIMITED)

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                toResolve.trySend(info)
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                if (found.remove(info.serviceName) != null) trySend(found.values.toList())
            }

            override fun onDiscoveryStarted(serviceType: String) {
                Log.d(TAG, "mDNS browse started")
            }

            override fun onDiscoveryStopped(serviceType: String) {
                Log.d(TAG, "mDNS browse stopped")
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS browse failed: $errorCode")
                close()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        launch {
            for (info in toResolve) {
                val resolved = withTimeoutOrNull(10_000) { resolve(info) } ?: continue
                val server = resolved.toServer() ?: continue
                found[info.serviceName] = server
                trySend(found.values.toList())
            }
        }

        trySend(emptyList())
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            toResolve.close()
        }
    }

    @Suppress("DEPRECATION") // resolveService is deprecated on 34+, but works everywhere back to 9.
    private suspend fun resolve(info: NsdServiceInfo): NsdServiceInfo? = suspendCancellableCoroutine { cont ->
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                if (cont.isActive) cont.resume(resolved)
            }

            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "resolve ${info.serviceName} failed: $errorCode")
                if (cont.isActive) cont.resume(null)
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.toServer(): DiscoveredServer? {
        val addresses = if (Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
        val address = pickAddress(addresses) ?: return null
        val path = attributes["path"]?.toString(Charsets.UTF_8)
        return DiscoveredServer(
            name = serviceName,
            url = baseUrl(address, port, path),
            methods = setOf(DiscoveryMethod.MDNS),
        )
    }

    private companion object {
        const val TAG = "NsdDiscovery"
    }
}
