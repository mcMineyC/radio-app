package dev.selfhostedradio.app.discovery

import java.net.Inet6Address
import java.net.InetAddress

const val SERVICE_TYPE = "_selfhost-radio._tcp"

enum class DiscoveryMethod(val label: String) {
    /** Multicast DNS on this link, or relayed from other subnets by an mDNS reflector/gateway. */
    MDNS("mDNS"),

    /** Unicast (wide-area) DNS-SD via the network's DNS server; crosses subnets. */
    DNS_SD("DNS-SD"),
}

sealed interface ProbeStatus {
    data object Checking : ProbeStatus
    data class Ok(val version: String) : ProbeStatus
    data class Failed(val reason: String) : ProbeStatus
}

data class DiscoveredServer(
    val name: String,
    val url: String,
    val methods: Set<DiscoveryMethod>,
    /** Where a DNS-SD result came from, e.g. "home.arpa". */
    val domain: String? = null,
    val status: ProbeStatus = ProbeStatus.Checking,
)

internal fun baseUrl(address: InetAddress, port: Int, path: String?): String {
    val host = when (address) {
        // Drop the %scope: link-local scopes aren't valid in URLs and global v6 doesn't need one.
        is Inet6Address -> "[" + address.hostAddress!!.substringBefore('%') + "]"
        else -> address.hostAddress!!
    }
    val p = path?.trim()?.trim('/')?.takeIf { it.isNotEmpty() }?.let { "/$it" } ?: ""
    return "http://$host:$port$p"
}

/** Prefer IPv4, then global IPv6; link-local v6 needs a scope that URLs can't carry. */
internal fun pickAddress(addresses: List<InetAddress>): InetAddress? =
    addresses.firstOrNull { it is java.net.Inet4Address }
        ?: addresses.firstOrNull { it is Inet6Address && !it.isLinkLocalAddress }
