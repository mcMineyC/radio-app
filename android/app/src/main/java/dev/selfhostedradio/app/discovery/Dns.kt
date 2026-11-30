package dev.selfhostedradio.app.discovery

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * Minimal DNS wire-format codec + UDP client: just enough for unicast DNS-SD
 * (PTR, SRV, TXT, A, AAAA). Names are label lists so DNS-SD instance names
 * containing spaces or dots survive intact.
 */
internal data class DnsName(val labels: List<String>) {
    override fun toString() = labels.joinToString(".")
    fun equalsIgnoreCase(other: DnsName) =
        labels.size == other.labels.size && labels.zip(other.labels).all { (a, b) -> a.equals(b, ignoreCase = true) }

    operator fun plus(other: DnsName) = DnsName(labels + other.labels)

    companion object {
        /** Parses a dotted name. Only for names without dots inside labels. */
        fun parse(name: String) = DnsName(name.trim('.').split('.').filter { it.isNotEmpty() })
    }
}

internal object DnsType {
    const val A = 1
    const val PTR = 12
    const val TXT = 16
    const val AAAA = 28
    const val SRV = 33
}

internal sealed interface DnsRecord {
    val name: DnsName

    data class Ptr(override val name: DnsName, val target: DnsName) : DnsRecord
    data class Srv(override val name: DnsName, val priority: Int, val weight: Int, val port: Int, val target: DnsName) : DnsRecord
    data class Txt(override val name: DnsName, val entries: Map<String, String>) : DnsRecord
    data class Address(override val name: DnsName, val address: InetAddress) : DnsRecord
    data class Other(override val name: DnsName, val type: Int) : DnsRecord
}

internal data class DnsResponse(
    val id: Int,
    val rcode: Int,
    val answers: List<DnsRecord>,
    val additionals: List<DnsRecord>,
    val question: DnsQuestion? = null,
) {
    val all get() = answers + additionals
}

internal data class DnsQuestion(val name: DnsName, val type: Int)

internal object DnsCodec {
    fun query(id: Int, name: DnsName, type: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v shr 8 and 0xff); out.write(v and 0xff) }
        u16(id)
        u16(0x0100) // standard query, recursion desired
        u16(1); u16(0); u16(0); u16(0)
        for (label in name.labels) {
            val bytes = label.toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..63) { "bad label: $label" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        u16(type)
        u16(1) // IN
        return out.toByteArray()
    }

    fun parse(buf: ByteArray, length: Int = buf.size): DnsResponse {
        val r = Reader(buf, length)
        val id = r.u16(0)
        val flags = r.u16(2)
        val qd = r.u16(4)
        val an = r.u16(6)
        val ns = r.u16(8)
        val ar = r.u16(10)
        var pos = 12
        var question: DnsQuestion? = null
        repeat(qd) {
            val (name, end) = r.readName(pos)
            if (question == null) question = DnsQuestion(name, r.u16(end))
            pos = end + 4
        }
        fun section(count: Int) = List(count) {
            val (rec, next) = r.readRecord(pos)
            pos = next
            rec
        }
        val answers = section(an)
        section(ns) // authority: unused
        val additionals = section(ar)
        return DnsResponse(id, flags and 0xf, answers, additionals, question)
    }

    private class Reader(val b: ByteArray, val len: Int) {
        fun u8(p: Int): Int {
            if (p >= len) throw IllegalArgumentException("truncated DNS message")
            return b[p].toInt() and 0xff
        }

        fun u16(p: Int) = (u8(p) shl 8) or u8(p + 1)
        fun u32(p: Int) = (u16(p).toLong() shl 16) or u16(p + 2).toLong()

        /** Returns the name and the position just after it (following compression pointers). */
        fun readName(start: Int): Pair<DnsName, Int> {
            val labels = mutableListOf<String>()
            var p = start
            var end = -1
            var jumps = 0
            while (true) {
                val l = u8(p)
                when {
                    l == 0 -> { if (end < 0) end = p + 1; break }
                    l and 0xc0 == 0xc0 -> {
                        if (++jumps > 64) throw IllegalArgumentException("DNS compression loop")
                        if (end < 0) end = p + 2
                        p = ((l and 0x3f) shl 8) or u8(p + 1)
                    }
                    else -> {
                        if (p + 1 + l > len) throw IllegalArgumentException("truncated label")
                        labels += String(b, p + 1, l, Charsets.UTF_8)
                        p += 1 + l
                    }
                }
            }
            return DnsName(labels) to end
        }

        fun readRecord(start: Int): Pair<DnsRecord, Int> {
            val (name, p) = readName(start)
            val type = u16(p)
            val rdLen = u16(p + 8)
            val rd = p + 10
            if (rd + rdLen > len) throw IllegalArgumentException("truncated rdata")
            val rec = when (type) {
                DnsType.PTR -> DnsRecord.Ptr(name, readName(rd).first)
                DnsType.SRV -> DnsRecord.Srv(name, u16(rd), u16(rd + 2), u16(rd + 4), readName(rd + 6).first)
                DnsType.TXT -> DnsRecord.Txt(name, readTxt(rd, rdLen))
                DnsType.A, DnsType.AAAA -> DnsRecord.Address(name, InetAddress.getByAddress(b.copyOfRange(rd, rd + rdLen)))
                else -> DnsRecord.Other(name, type)
            }
            return rec to rd + rdLen
        }

        fun readTxt(start: Int, length: Int): Map<String, String> {
            val out = linkedMapOf<String, String>()
            var p = start
            while (p < start + length) {
                val l = u8(p)
                if (l > 0) {
                    val s = String(b, p + 1, minOf(l, start + length - p - 1), Charsets.UTF_8)
                    val eq = s.indexOf('=')
                    if (eq > 0) out.putIfAbsent(s.substring(0, eq).lowercase(), s.substring(eq + 1))
                    else if (eq < 0) out.putIfAbsent(s.lowercase(), "")
                }
                p += 1 + l
            }
            return out
        }
    }
}

internal class DnsClient(private val network: Network?, private val port: Int = 53) {
    /** Sends [name]/[type] to [server]; returns null on timeout or a malformed reply. */
    suspend fun query(server: InetAddress, name: DnsName, type: Int, timeoutMs: Int = 1_500, tries: Int = 2): DnsResponse? =
        withContext(Dispatchers.IO) {
            DatagramSocket().use { sock ->
                // Route via the Wi-Fi/Ethernet network even if a VPN is the default.
                network?.runCatching { bindSocket(sock) }
                sock.soTimeout = timeoutMs
                val id = Random.nextInt(0, 0x10000)
                val query = DnsCodec.query(id, name, type)
                val target = InetSocketAddress(server, port)
                repeat(tries) {
                    sock.send(DatagramPacket(query, query.size, target))
                    val buf = ByteArray(4096)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        val pkt = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pkt)
                        } catch (_: SocketTimeoutException) {
                            break
                        }
                        val res = runCatching { DnsCodec.parse(buf, pkt.length) }.getOrNull() ?: continue
                        if (res.id == id) return@withContext res
                    }
                }
                null
            }
        }
}
