package dev.selfhostedradio.app.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Wide-area (unicast) DNS-SD, RFC 6763. The same PTR/SRV/TXT records mDNS
 * uses, but served by the network's ordinary DNS server, so discovery works
 * across subnets/VLANs without multicast.
 *
 * This class only gathers the network's DNS servers, search domains and
 * subnets; [DnsSdBrowser] does the lookups.
 */
internal class WideAreaDiscovery(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    suspend fun discover(extraDomain: String?): List<DiscoveredServer> = withContext(Dispatchers.IO) {
        val network = cm.activeNetwork ?: return@withContext emptyList()
        val lp = cm.getLinkProperties(network) ?: return@withContext emptyList()
        val servers = lp.dnsServers.filterNot { it.isLoopbackAddress || it.isAnyLocalAddress }
        if (servers.isEmpty()) return@withContext emptyList()

        val searchDomains = buildList {
            extraDomain?.takeIf { it.isNotBlank() }?.let { add(DnsName.parse(it)) }
            lp.domains?.split(' ', ',')?.filter { it.isNotBlank() }?.forEach { add(DnsName.parse(it)) }
        }
        val reverseZones = lp.linkAddresses
            .mapNotNull { la -> (la.address as? Inet4Address)?.let { reverseZone(it, la.prefixLength) } }
            .distinct()
        Log.d(TAG, "DNS-SD: servers=$servers search=$searchDomains reverse=$reverseZones")

        DnsSdBrowser(DnsResolver(DnsClient(network), servers)).discover(searchDomains, reverseZones)
    }

    private companion object {
        const val TAG = "WideAreaDiscovery"
    }
}

/**
 * Browse domains are found by (RFC 6763 §11):
 *  - the reverse zone of each local subnet: lb._dns-sd._udp.0.1.168.192.in-addr.arpa
 *    (needs no client configuration at all)
 *  - b._dns-sd._udp.<domain> / lb._dns-sd._udp.<domain> for each search domain
 *  - the search domains themselves (DHCP-provided, or entered in Settings).
 * Then: PTR _selfhost-radio._tcp.<browse domain> -> SRV/TXT -> A/AAAA.
 */
internal class DnsSdBrowser(private val dns: DnsResolver) {
    suspend fun discover(searchDomains: List<DnsName>, reverseZones: List<DnsName>): List<DiscoveredServer> =
        coroutineScope {
            val browseDomains = findBrowseDomains(searchDomains, reverseZones)
            browseDomains.map { async { browse(it) } }.awaitAll().flatten().distinctBy { it.url }
        }

    private suspend fun findBrowseDomains(searchDomains: List<DnsName>, reverseZones: List<DnsName>): List<DnsName> =
        coroutineScope {
            val queries = (searchDomains + reverseZones).flatMap { zone ->
                listOf("b", "lb").map { kind -> DnsName(listOf(kind, "_dns-sd", "_udp")) + zone }
            }
            val advertised = queries.map { q ->
                async {
                    dns.query(q, DnsType.PTR)?.answers.orEmpty()
                        .filterIsInstance<DnsRecord.Ptr>()
                        .filter { it.name.equalsIgnoreCase(q) }
                        .map { it.target }
                }
            }.awaitAll().flatten()
            (searchDomains + advertised).distinctBy { it.toString().lowercase() }
        }

    private suspend fun browse(domain: DnsName): List<DiscoveredServer> = coroutineScope {
        val serviceName = DnsName.parse(SERVICE_TYPE) + domain
        val ptr = dns.query(serviceName, DnsType.PTR) ?: return@coroutineScope emptyList()
        ptr.answers.filterIsInstance<DnsRecord.Ptr>()
            .filter { it.name.equalsIgnoreCase(serviceName) }
            .map { async { resolveInstance(it.target, domain, ptr.additionals) } }
            .awaitAll()
            .filterNotNull()
    }

    private suspend fun resolveInstance(instance: DnsName, domain: DnsName, hints: List<DnsRecord>): DiscoveredServer? {
        // Servers often include SRV/TXT/A in the additional section; only query what's missing.
        var records = hints
        var srv = records.filterIsInstance<DnsRecord.Srv>().firstOrNull { it.name.equalsIgnoreCase(instance) }
        if (srv == null) {
            val res = dns.query(instance, DnsType.SRV) ?: return null
            records = records + res.all
            srv = res.answers.filterIsInstance<DnsRecord.Srv>().minByOrNull { it.priority } ?: return null
        }
        val txt = records.filterIsInstance<DnsRecord.Txt>().firstOrNull { it.name.equalsIgnoreCase(instance) }
            ?: dns.query(instance, DnsType.TXT)?.answers?.filterIsInstance<DnsRecord.Txt>()?.firstOrNull()

        val addresses = addressesFor(srv.target, records)
        val address = pickAddress(addresses) ?: return null
        return DiscoveredServer(
            name = instance.labels.firstOrNull() ?: srv.target.toString(),
            url = baseUrl(address, srv.port, txt?.entries?.get("path")),
            methods = setOf(DiscoveryMethod.DNS_SD),
            domain = domain.toString(),
        )
    }

    /** Additional-section hints, then the same DNS server, then the system resolver. */
    private suspend fun addressesFor(host: DnsName, hints: List<DnsRecord>): List<InetAddress> {
        fun from(rs: List<DnsRecord>?) = rs.orEmpty().filterIsInstance<DnsRecord.Address>()
            .filter { it.name.equalsIgnoreCase(host) }.map { it.address }
        from(hints).takeIf { it.isNotEmpty() }?.let { return it }
        from(dns.query(host, DnsType.A)?.all).takeIf { it.isNotEmpty() }?.let { return it }
        from(dns.query(host, DnsType.AAAA)?.all).takeIf { it.isNotEmpty() }?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching { InetAddress.getAllByName(host.toString()).toList() }.getOrDefault(emptyList())
        }
    }
}

/** Tries each DNS server in turn. */
internal class DnsResolver(private val client: DnsClient, private val servers: List<InetAddress>) {
    suspend fun query(name: DnsName, type: Int): DnsResponse? {
        for (server in servers) {
            val res = runCatching { client.query(server, name, type) }.getOrNull() ?: continue
            return res // NOERROR or NXDOMAIN: either way this server answered
        }
        return null
    }
}

/** RFC 6763 §11: the subnet address (host bits zeroed) as an in-addr.arpa name. */
internal fun reverseZone(address: Inet4Address, prefixLength: Int): DnsName? {
    if (address.isLoopbackAddress || address.isLinkLocalAddress || prefixLength !in 0..32) return null
    val ip = address.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
    val mask = if (prefixLength == 0) 0L else (0xffffffffL shl (32 - prefixLength)) and 0xffffffffL
    val net = ip and mask
    val octets = (0..3).map { ((net shr (8 * it)) and 0xff).toString() } // least significant first
    return DnsName(octets + listOf("in-addr", "arpa"))
}
