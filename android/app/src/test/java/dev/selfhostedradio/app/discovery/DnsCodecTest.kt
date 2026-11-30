package dev.selfhostedradio.app.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress

class DnsCodecTest {
    private val service = DnsName(listOf("_selfhost-radio", "_tcp", "home", "arpa"))
    // Instance label with a space AND a dot, which a dotted-string API would mangle.
    private val instance = DnsName(listOf("Radio on pi.lan") + service.labels)

    @Test
    fun `query encodes header, labels, type and class`() {
        val q = DnsCodec.query(0x1234, service, DnsType.PTR)
        assertEquals(0x12, q[0].toInt() and 0xff)
        assertEquals(0x34, q[1].toInt() and 0xff)
        assertEquals(0x01, q[2].toInt()) // RD
        assertEquals(1, q[5].toInt()) // QDCOUNT
        assertEquals(15, q[12].toInt()) // "_selfhost-radio"
        assertEquals("_selfhost-radio", String(q, 13, 15))
        // ... "home" "arpa" 0x00, then QTYPE=12, QCLASS=1
        assertEquals(DnsType.PTR, q[q.size - 3].toInt())
        assertEquals(1, q[q.size - 1].toInt())
    }

    @Test
    fun `parses PTR, SRV, TXT and A records with compression pointers`() {
        val msg = Builder().apply {
            header(id = 0xbeef, an = 1, ar = 3)
            val qName = name(service) // question at offset 12
            u16(DnsType.PTR); u16(1)
            // Answer: PTR, owner name = pointer to the question, target = "Radio on pi.lan" + pointer
            pointer(qName); rr(DnsType.PTR) { label("Radio on pi.lan"); pointer(qName) }
            // Additional: SRV for the instance -> target "pi.home.arpa" (pointer into question for home.arpa)
            val inst = mark(); label("Radio on pi.lan"); pointer(qName)
            val homeArpa = qName + 1 + "_selfhost-radio".length + 1 + "_tcp".length
            rr(DnsType.SRV) { u16(0); u16(0); u16(8080); label("pi"); pointer(homeArpa) }
            pointer(inst); rr(DnsType.TXT) { txt("path=/radio"); txt("api=1"); txt("flag") }
            label("pi"); pointer(homeArpa); rr(DnsType.A) { bytes(byteArrayOf(192.toByte(), 168.toByte(), 1, 10)) }
        }.build()

        val res = DnsCodec.parse(msg)
        assertEquals(0xbeef, res.id)
        assertEquals(0, res.rcode)

        val ptr = res.answers.single() as DnsRecord.Ptr
        assertTrue(ptr.name.equalsIgnoreCase(service))
        assertEquals(instance, ptr.target)

        val srv = res.additionals.filterIsInstance<DnsRecord.Srv>().single()
        assertEquals(instance, srv.name)
        assertEquals(8080, srv.port)
        assertEquals(DnsName.parse("pi.home.arpa"), srv.target)

        val txt = res.additionals.filterIsInstance<DnsRecord.Txt>().single()
        assertEquals(mapOf("path" to "/radio", "api" to "1", "flag" to ""), txt.entries)

        val a = res.additionals.filterIsInstance<DnsRecord.Address>().single()
        assertEquals(InetAddress.getByName("192.168.1.10"), a.address)
        assertEquals("http://192.168.1.10:8080/radio", baseUrl(a.address, srv.port, txt.entries["path"]))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects compression loops`() {
        val msg = Builder().apply {
            header(id = 1, an = 1, ar = 0)
            u16(0xC000 or 12) // name at 12 points to itself
        }.build()
        DnsCodec.parse(msg)
    }

    @Test
    fun `baseUrl brackets IPv6 and drops scope`() {
        val v6 = InetAddress.getByName("2001:db8::5")
        assertEquals("http://[2001:db8:0:0:0:0:0:5]:8080", baseUrl(v6, 8080, "/"))
    }

    /** Tiny DNS message writer for tests. */
    private class Builder {
        private val out = ByteArrayOutputStream()
        fun mark() = out.size()
        fun u8(v: Int) = out.write(v and 0xff)
        fun u16(v: Int) { u8(v shr 8); u8(v) }
        fun bytes(b: ByteArray) = out.write(b)
        fun label(s: String) { val b = s.toByteArray(); u8(b.size); bytes(b) }
        fun pointer(offset: Int) = u16(0xC000 or offset)
        fun name(n: DnsName): Int { val at = mark(); n.labels.forEach(::label); u8(0); return at }
        fun txt(s: String) = label(s)
        fun header(id: Int, an: Int, ar: Int) { u16(id); u16(0x8180); u16(1); u16(an); u16(0); u16(ar) }
        fun rr(type: Int, rdata: Builder.() -> Unit) {
            u16(type); u16(1); u16(0); u16(120)
            val lenAt = mark(); u16(0)
            val start = mark(); rdata(); val len = mark() - start
            val arr = out.toByteArray()
            arr[lenAt] = (len shr 8).toByte(); arr[lenAt + 1] = len.toByte()
            out.reset(); out.write(arr)
        }
        fun build(): ByteArray = out.toByteArray()
    }
}
