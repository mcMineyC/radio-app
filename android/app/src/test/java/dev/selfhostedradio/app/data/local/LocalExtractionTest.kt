package dev.selfhostedradio.app.data.local

import dev.selfhostedradio.app.data.Http
import dev.selfhostedradio.app.data.NowPlaying
import dev.selfhostedradio.app.data.StreamInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalExtractionTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun `finds Radiomast streams on the real KSGN player page in page order`() {
        val sources = parseSources(resource("ksgn-live-player2.html"), KSGN_PLAYER_PAGE)
        assertEquals(
            listOf(
                "https://streams.radiomast.io/9d92cf7f-ff43-4df9-bd8f-63d809bd5704" to "audio/aacp",
                "https://streams.radiomast.io/164e3642-621e-4789-9943-961376ea3b63" to "audio/mpeg",
            ),
            sources,
        )
    }

    @Test
    fun `parses TuneIn's real listing, flagging the AAC stream as HLS`() {
        val streams = parseTuneIn(resource("tunein-s35313.json"))
        assertEquals(listOf("aac" to 128, "mp3" to 128), streams.map { it.codec to it.bitrate })
        assertTrue(streams[0].isHls)
        assertFalse(streams[1].isHls)
    }

    @Test
    fun `merges page, TuneIn and the 128k alias best-first, dropping the HLS duplicate`() {
        val page = parseSources(resource("ksgn-live-player2.html"), KSGN_PLAYER_PAGE).map { (url, type) ->
            StreamInfo("", if ("aac" in type) "aac" else "mp3", 64, type, url)
        }
        val tuneIn = parseTuneIn(resource("tunein-s35313.json")) // AAC 128 (HLS) + MP3 128
        val alias = StreamInfo("", "aac", 128, "audio/aac", "https://streams.radiomast.io/a77faa55-787a-4816-930b-140cc7182e2a")
        val merged = finalizeStreams(page + tuneIn + alias + page.first())
        assertEquals(listOf("aac-128", "mp3-128", "aac-64", "mp3-64"), merged.map { it.id })
        assertFalse("plain AAC 128 should win over HLS", merged.first().isHls)
        // Matches the built-in fallback, so preferences survive discovery failures.
        assertEquals(KSGN_FM.station.streams.map { it.id to it.url }, merged.map { it.id to it.url })
    }

    @Test
    fun `HLS is kept when it's the only stream at that quality`() {
        val merged = finalizeStreams(parseTuneIn(resource("tunein-s35313.json")))
        assertEquals(listOf("aac-128", "mp3-128"), merged.map { it.id })
        assertTrue(merged.first().isHls)
    }

    @Test
    fun `KSGN Stream channel ignores the page's ksgn_com aliases`() {
        val all = parseSources(resource("ksgn-live-player.html"), "https://ksgn.com/live-player.php")
        assertEquals(4, all.size)
        val kept = all.filter { (url, _) -> java.net.URI(url).host in KSGN_STREAM.sources!!.onlyHosts!! }
        assertEquals(
            KSGN_STREAM.station.streams.map { it.url },
            kept.map { it.first },
        )
    }

    @Test
    fun `source parsing resolves relative URLs and skips non-audio`() {
        val html = """<source src="/live.mp3" type="audio/mpeg"><source src="v.mp4" type="video/mp4"><source type="audio/aac">"""
        assertEquals(listOf("https://ksgn.com/live.mp3" to "audio/mpeg"), parseSources(html, "https://ksgn.com/x/p.php"))
    }

    @Test
    fun `maps the real KSGN now-playing feed`() {
        val items = Http.json.decodeFromString<List<KsgnItem>>(resource("ksgn-now-playing.json"))
        assertTrue(items.isNotEmpty())
        val t = items.first().toTrack()
        assertTrue(t.title.isNotBlank())
        assertTrue(t.startedAt!!.matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ""")))
    }

    @Test
    fun `KSGN shows the last song while a jingle is on`() {
        val json = """[
          {"id":2,"start_time":"2026-11-29 20:52:52","artist":"89.7 KSGN","title":"XVAL-Long Strings","category":"XIMAGE","isrc":""},
          {"id":1,"start_time":"2026-11-29 20:49:12","artist":"CeCe Winans","title":"It's Christmas","category":"XSONG","isrc":"USM2C2409094"}
        ]"""
        val items = Http.json.decodeFromString<List<KsgnItem>>(json)
        val np = NowPlaying("ksgn", items.first().toTrack(), items.first { it.isMusic }.toTrack())
        assertFalse(np.track!!.isMusic)
        assertEquals("It's Christmas", np.displayTrack!!.title)
        assertEquals("USM2C2409094", np.displayTrack!!.isrc)
        assertEquals(null, np.track!!.isrc) // blank -> null
    }

    @Test
    fun `maps the real KUSC now-playing response`() {
        val t = Http.json.decodeFromString<KuscNow>(resource("kusc-now.json")).toTrack()
        assertNotNull(t)
        assertTrue(t!!.title.isNotBlank())
        assertNotNull(t.endsAt)
        assertNotNull(t.composer)
    }

    @Test
    fun `KUSC performers, composer byline and image object`() {
        val json = """{"id":"x","summary":"s","extraInfo":{"title":"Four Seasons","artist":"Vivaldi","Composer":"Antonio Vivaldi",
            "media_type":"Song","Soloist":"Itzhak Perlman, violin","Conductor":"","Orchestra":"Israel PO","ALBUM":"Seasons",
            "AirStoptime":"2026-11-29T21:02:29Z"},"image":{"url":"https://img/x.jpg"}}"""
        val t = Http.json.decodeFromString<KuscNow>(json).toTrack()!!
        assertEquals("Antonio Vivaldi", t.byline)
        assertEquals(listOf("Itzhak Perlman, violin", "Israel PO"), t.performers!!.map { it.name })
        assertEquals("https://img/x.jpg", t.image)
        assertTrue(t.isMusic)
    }
}
