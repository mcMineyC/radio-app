package dev.selfhostedradio.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsers run against real pages/XML saved from classicalcalifornia.org and Triton (Nov 2026). */
class KuscChannelsTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun `lists every channel on the streams page, flagship first`() {
        val ids = parsePlayerNames(resource("kusc-streams.html"))
        assertEquals("KUSC", ids.first())
        assertEquals(
            setOf("KUSC", "CC1_S01", "CC3_S01", "CC4_S01", "CC5_S01", "CC6_S01", "CC7_S01", "CC8_S01", "CC9_S01"),
            ids.toSet(),
        )
    }

    @Test
    fun `reads a channel's name, description and artwork from its playlist page`() {
        val info = parseInitialStream(resource("kusc-playlist-cc9.html"))!!
        assertEquals("Glissando", info.name)
        assertTrue(info.description!!.startsWith("Glide through musical worlds"))
        assertTrue(info.image!!.startsWith("https://images.ctfassets.net/"))
    }

    @Test
    fun `maps Triton mounts to plain-audio _SC streams`() {
        val kusc = finalizeStreams(parseTritonMounts(resource("triton-kusc.xml")))
        assertEquals(
            listOf("mp3-256", "mp3-128", "aac-96", "mp3-96", "aac-64", "mp3-64", "aac-32", "mp3-32"),
            kusc.map { it.id },
        )
        assertTrue(kusc.all { it.url.endsWith("_SC") })
        assertEquals("https://playerservices.streamtheworld.com/api/livestream-redirect/KUSCMP128_SC", kusc[1].url)

        val cc9 = finalizeStreams(parseTritonMounts(resource("triton-cc9.xml")))
        assertEquals(listOf("aac-96", "aac-32"), cc9.map { it.id })
        assertEquals("audio/aacp", cc9.first().contentType) // HE-AAC served as ADTS
    }

    @Test
    fun `channel ids and names`() {
        val ch = kuscChannel("CC9_S01", ChannelInfo("Glissando", null, null), parseTritonMounts(resource("triton-cc9.xml")))
        assertEquals("cc9-s01", ch.station.id)
        assertEquals("Glissando", ch.station.name)
        assertEquals(KUSC_NETWORK, ch.station.network)
        assertEquals("https://schedule.kusc.org/v3/songs/CC9_S01/now?includeImage=true", (ch.metadata as MetadataSource.Kusc).url)
        // The flagship's page calls it "LIVE RADIO"; we use the station name.
        assertEquals("Classical KUSC", kuscChannel("KUSC", ChannelInfo("LIVE RADIO", null, null), emptyList()).station.name)
    }

    @Test
    fun `parses a non-flagship channel's now-playing, which has no id or media_type`() {
        val t = dev.selfhostedradio.app.data.Http.json
            .decodeFromString<KuscNow>(resource("kusc-now-cc9.json")).toTrack()!!
        assertTrue(t.title.isNotBlank())
        assertTrue(t.id.isNotBlank())          // derived from MMID
        assertTrue(t.isMusic)                  // no media_type -> music
        assertTrue(t.endsAt != null)           // from top-level end.dateTime
    }

    @Test
    fun `built-in fallback matches a real discovery`() {
        val fallback = KUSC_FALLBACK.associate { it.station.id to it.station.streams.map { s -> s.id to s.url } }
        assertEquals(
            finalizeStreams(parseTritonMounts(resource("triton-kusc.xml"))).map { it.id to it.url },
            fallback["kusc"],
        )
        assertEquals(
            finalizeStreams(parseTritonMounts(resource("triton-cc9.xml"))).map { it.id to it.url },
            fallback["cc9-s01"],
        )
        assertEquals(9, KUSC_FALLBACK.size)
    }
}
