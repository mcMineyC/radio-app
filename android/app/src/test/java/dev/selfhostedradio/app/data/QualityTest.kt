package dev.selfhostedradio.app.data

import dev.selfhostedradio.app.data.local.KSGN_FM
import dev.selfhostedradio.app.data.local.KSGN_STREAM
import dev.selfhostedradio.app.data.local.KUSC_FALLBACK
import org.junit.Assert.assertEquals
import org.junit.Test

class QualityTest {
    private val ksgn = KSGN_FM.station.streams      // aac-128 mp3-128 aac-64 mp3-64
    private val ksgnStream = KSGN_STREAM.station.streams // aac-64 mp3-64
    private val kusc = KUSC_FALLBACK.first { it.station.id == "kusc" }.station.streams // mp3 256/128/96/64/32, aac 96/64/32
    private val cc = KUSC_FALLBACK.first { it.station.id == "cc9-s01" }.station.streams // aac-96 aac-32

    private fun pick(streams: List<StreamInfo>, q: Int) = pickStream(streams, q)?.id

    @Test
    fun `default 128 picks exactly 128 where offered, AAC first`() {
        assertEquals("aac-128", pick(ksgn, Quality.DEFAULT))
        assertEquals("mp3-128", pick(kusc, Quality.DEFAULT))
    }

    @Test
    fun `falls back to the channel's highest when nothing is that high`() {
        assertEquals("aac-96", pick(cc, 128))
        assertEquals("aac-64", pick(ksgnStream, 128))
        assertEquals("mp3-256", pick(kusc, 256))
        assertEquals("aac-128", pick(ksgn, 256))
    }

    @Test
    fun `otherwise takes the next higher bitrate`() {
        assertEquals("aac-64", pick(ksgn, 32)) // KSGN has no 32k: next higher is 64
        assertEquals("aac-96", pick(cc, 64))   // CC has 32 and 96: next higher than 64 is 96
        assertEquals("aac-96", pick(kusc, 96)) // exact, AAC over MP3
    }

    @Test
    fun `Max is the highest, AAC on ties`() {
        assertEquals("mp3-256", pick(kusc, Quality.HIGHEST))
        assertEquals("aac-128", pick(ksgn, Quality.HIGHEST))
        assertEquals("aac-96", pick(cc, Quality.HIGHEST))
    }

    @Test
    fun `a per-channel override wins until it disappears`() {
        val station = KSGN_FM.station
        val s = AppSettings(defaultQuality = 128, preferredStreams = mapOf("ksgn" to "mp3-64"))
        assertEquals("mp3-64", s.streamFor(station)?.id)
        // An override that no longer exists (e.g. old "aac" id) falls back to the default.
        assertEquals("aac-128", s.copy(preferredStreams = mapOf("ksgn" to "aac")).streamFor(station)?.id)
    }
}
