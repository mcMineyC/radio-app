package dev.selfhostedradio.app.discovery

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.concurrent.thread

/**
 * Drives the real UDP client, codec, and DNS-SD browse logic against a fake
 * unicast DNS server, configured the way the README tells you to set up
 * dnsmasq/Pi-hole for cross-subnet discovery.
 */
class WideAreaDiscoveryTest {
    private lateinit var server: FakeDns
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Before fun start() { server = FakeDns() }
    @After fun stop() = server.close()

    private fun browser() = DnsSdBrowser(DnsResolver(DnsClient(network = null, port = server.port), listOf(loopback)))

    @Test
    fun `reverse zone is the subnet address with host bits zeroed`() {
        val a = InetAddress.getByName("192.168.1.23") as Inet4Address
        assertEquals("0.1.168.192.in-addr.arpa", reverseZone(a, 24).toString())
        assertEquals("0.0.16.172.in-addr.arpa", reverseZone(a.let { InetAddress.getByName("172.16.5.9") as Inet4Address }, 16).toString())
        assertEquals("128.2.0.10.in-addr.arpa", reverseZone(InetAddress.getByName("10.0.2.200") as Inet4Address, 25).toString())
    }

    @Test
    fun `finds a server on another subnet with zero client config via the reverse zone`() = runBlocking {
        // Client is on 10.0.20.0/24; server lives on 192.168.1.0/24. Only the DNS server knows about it.
        server.ptr("lb._dns-sd._udp.0.20.0.10.in-addr.arpa", "home.arpa")
        server.ptr("_selfhost-radio._tcp.home.arpa", listOf("Radio on pi") + "_selfhost-radio._tcp.home.arpa".split('.'))
        server.srv(listOf("Radio on pi") + "_selfhost-radio._tcp.home.arpa".split('.'), 8080, "radio.home.arpa")
        server.txt(listOf("Radio on pi") + "_selfhost-radio._tcp.home.arpa".split('.'), "path=/", "api=1")
        server.a("radio.home.arpa", "192.168.1.10")

        val client = InetAddress.getByName("10.0.20.57") as Inet4Address
        val found = browser().discover(searchDomains = emptyList(), reverseZones = listOfNotNull(reverseZone(client, 24)))

        assertEquals(1, found.size)
        with(found.single()) {
            assertEquals("Radio on pi", name)
            assertEquals("http://192.168.1.10:8080", url)
            assertEquals(setOf(DiscoveryMethod.DNS_SD), methods)
            assertEquals("home.arpa", domain)
        }
    }

    @Test
    fun `browses a configured search domain directly`() = runBlocking {
        val inst = listOf("Living room") + "_selfhost-radio._tcp.lan".split('.')
        server.ptr("_selfhost-radio._tcp.lan", inst)
        server.srv(inst, 9000, "nas.lan")
        server.a("nas.lan", "10.10.0.4")

        val found = browser().discover(listOf(DnsName.parse("lan")), emptyList())
        assertEquals(listOf("http://10.10.0.4:9000"), found.map { it.url })
    }

    @Test
    fun `nothing configured means no results, not an error`() = runBlocking {
        val found = browser().discover(listOf(DnsName.parse("example.invalid")), emptyList())
        assertTrue(found.isEmpty())
        assertTrue(server.queries.isNotEmpty()) // it did ask
    }

    /** Minimal authoritative DNS server over UDP on a random localhost port. */
    private class FakeDns : AutoCloseable {
        private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        private val records = mutableMapOf<Pair<String, Int>, MutableList<ByteArray>>() // owner/type -> rdata
        val queries = mutableListOf<String>()

        private fun key(labels: List<String>, type: Int) = labels.joinToString(".").lowercase() to type
        private fun add(owner: List<String>, type: Int, rdata: ByteArray) {
            records.getOrPut(key(owner, type)) { mutableListOf() } += rdata
        }

        fun ptr(owner: String, target: String) = ptr(owner, target.split('.'))
        fun ptr(owner: String, target: List<String>) = add(owner.split('.'), DnsType.PTR, nameBytes(target))
        fun srv(owner: List<String>, port: Int, target: String) =
            add(owner, DnsType.SRV, byteArrayOf(0, 0, 0, 0, (port shr 8).toByte(), port.toByte()) + nameBytes(target.split('.')))
        fun txt(owner: List<String>, vararg entries: String) =
            add(owner, DnsType.TXT, entries.fold(ByteArray(0)) { acc, e -> acc + byteArrayOf(e.length.toByte()) + e.toByteArray() })
        fun a(owner: String, ip: String) = add(owner.split('.'), DnsType.A, InetAddress.getByName(ip).address)

        private val worker = thread(isDaemon = true) {
            val buf = ByteArray(1500)
            while (!socket.isClosed) {
                val pkt = DatagramPacket(buf, buf.size)
                try { socket.receive(pkt) } catch (_: Exception) { break }
                val q = DnsCodec.parse(buf, pkt.length)
                val question = q.question ?: continue
                synchronized(queries) { queries += "${question.name}/${question.type}" }
                val answers = records[key(question.name.labels, question.type)].orEmpty()
                val reply = response(q.id, question, answers)
                socket.send(DatagramPacket(reply, reply.size, pkt.socketAddress))
            }
        }

        private fun response(id: Int, q: DnsQuestion, answers: List<ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            fun u16(v: Int) { out.write(v shr 8 and 0xff); out.write(v and 0xff) }
            u16(id); u16(if (answers.isEmpty()) 0x8183 else 0x8180) // NXDOMAIN when empty
            u16(1); u16(answers.size); u16(0); u16(0)
            out.write(nameBytes(q.name.labels)); u16(q.type); u16(1)
            for (rdata in answers) {
                out.write(nameBytes(q.name.labels)); u16(q.type); u16(1); u16(0); u16(60)
                u16(rdata.size); out.write(rdata)
            }
            return out.toByteArray()
        }

        private fun nameBytes(labels: List<String>): ByteArray {
            val out = ByteArrayOutputStream()
            labels.filter { it.isNotEmpty() }.forEach { val b = it.toByteArray(); out.write(b.size); out.write(b) }
            out.write(0)
            return out.toByteArray()
        }

        override fun close() {
            socket.close()
            worker.join(1000)
        }
    }
}
