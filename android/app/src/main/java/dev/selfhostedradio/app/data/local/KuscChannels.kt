package dev.selfhostedradio.app.data.local

import dev.selfhostedradio.app.data.Http
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StreamInfo
import dev.selfhostedradio.app.data.getString
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/*
 * Classical California (KUSC) channels, discovered from the site (same as the
 * server's src/kusc.js):
 *  1. /streams lists every channel's Triton station id ("playerName").
 *  2. /playlist?stream=<id> server-renders that channel as `initialStream` with
 *     its name, description and thumbnail.
 *  3. Triton provisioning lists each station's mounts (codec + bitrate).
 *     "<mount>_SC" via livestream-redirect serves plain audio + ICY (the bare
 *     mount is FLV).
 *  4. Now playing: schedule.kusc.org/v3/songs/<id>/now.
 */

internal const val KUSC_NETWORK = "Classical California"
private const val SITE = "https://www.classicalcalifornia.org"
private const val TRITON = "https://playerservices.streamtheworld.com"

/** Next.js embeds page data as escaped JSON inside <script> strings. */
private fun unescapePage(html: String) = html.replace("\\\"", "\"")

private fun cleanText(s: String?) = s
    ?.replace("\\\\n", " ")?.replace("\\n", " ")
    ?.replace(Regex("""\s+"""), " ")?.trim()
    ?.ifEmpty { null }

internal fun parsePlayerNames(html: String): List<String> {
    val ids = Regex(""""playerName":"([A-Za-z0-9_]+)"""").findAll(unescapePage(html)).map { it.groupValues[1] }.distinct().toList()
    // Flagship first, then the rest in site order.
    return if ("KUSC" in ids) listOf("KUSC") + ids.filter { it != "KUSC" } else ids
}

internal data class ChannelInfo(val name: String?, val description: String?, val image: String?)

internal fun parseInitialStream(html: String): ChannelInfo? {
    val s = unescapePage(html)
    val i = s.indexOf("\"initialStream\":{")
    if (i < 0) return null
    val chunk = s.substring(i, minOf(s.length, i + 4000))
    fun field(k: String) = Regex(""""$k":"((?:[^"\\]|\\.)*)"""").find(chunk)?.groupValues?.get(1)
    return ChannelInfo(
        name = cleanText(field("name")),
        description = cleanText(field("description")),
        image = Regex(""""thumbnail":\{[^}]*?"url":"([^"]+)"""").find(chunk)?.groupValues?.get(1),
    )
}

internal fun parseTritonMounts(xml: String): List<StreamInfo> =
    Regex("""<mountpoint\s*>([\s\S]*?)</mountpoint>""").findAll(xml).mapNotNull { m ->
        val mp = m.groupValues[1]
        if ("<status-code>200<" !in mp) return@mapNotNull null
        val mount = Regex("""<mount>([^<]+)</mount>""").find(mp)?.groupValues?.get(1) ?: return@mapNotNull null
        val audio = Regex("""<audio\b[^>]*\bcodec="([^"]+)"[^>]*\bbitrate="(\d+)"""").find(mp) ?: return@mapNotNull null
        val codec = if (audio.groupValues[1].startsWith("mp3")) "mp3" else "aac" // heaacv1/v2 -> aac
        StreamInfo(
            id = "",
            codec = codec,
            bitrate = (audio.groupValues[2].toInt() + 500) / 1000,
            contentType = if (codec == "mp3") "audio/mpeg" else "audio/aacp",
            url = "$TRITON/api/livestream-redirect/${mount}_SC",
        )
    }.toList()

internal fun kuscChannel(playerName: String, info: ChannelInfo?, streams: List<StreamInfo>) = Channel(
    station = Station(
        id = playerName.lowercase().replace('_', '-'), // KUSC -> kusc, CC9_S01 -> cc9-s01
        name = if (playerName == "KUSC") "Classical KUSC" else info?.name ?: playerName,
        network = KUSC_NETWORK,
        description = info?.description,
        image = info?.image,
        homepage = "$SITE/playlist?stream=$playerName",
        streams = finalizeStreams(streams),
    ),
    metadata = MetadataSource.Kusc(playerName),
)

internal suspend fun discoverKuscChannels(): List<Channel> = coroutineScope {
    val ids = parsePlayerNames(Http.client.getString("$SITE/streams", accept = "text/html"))
    require(ids.isNotEmpty()) { "no channels found on /streams" }
    ids.map { id ->
        async {
            val info = async {
                runCatching { parseInitialStream(Http.client.getString("$SITE/playlist?stream=$id", accept = "text/html")) }.getOrNull()
            }
            val xml = runCatching {
                Http.client.getString("$TRITON/api/livestream?station=$id&transports=http&version=1.10", accept = "application/xml")
            }.getOrDefault("")
            val streams = parseTritonMounts(xml)
            if (streams.isEmpty()) null else kuscChannel(id, info.await(), streams)
        }
    }.awaitAll().filterNotNull()
}

/** Snapshot (Nov 2026) used until discovery succeeds, or if it fails. */
internal val KUSC_FALLBACK: List<Channel> = run {
    fun mounts(vararg m: Triple<String, String, Int>) = m.map { (mount, codec, kbps) ->
        StreamInfo("", codec, kbps, if (codec == "mp3") "audio/mpeg" else "audio/aacp", "$TRITON/api/livestream-redirect/${mount}_SC")
    }
    fun cc(id: String) = mounts(Triple("${id}AAC_96", "aac", 96), Triple("${id}AAC_32", "aac", 32))
    listOf(
        kuscChannel(
            "KUSC", null,
            mounts(
                Triple("KUSCMP256", "mp3", 256), Triple("KUSCMP128", "mp3", 128), Triple("KUSCAAC96", "aac", 96),
                Triple("KUSCMP96", "mp3", 96), Triple("KUSCAAC64", "aac", 64), Triple("KUSC", "mp3", 64),
                Triple("KUSCAAC32", "aac", 32), Triple("KUSCMP32", "mp3", 32),
            ),
        ),
    ) + listOf(
        "CC1_S01" to "Ultimate 101", "CC3_S01" to "Movie Magic Radio", "CC4_S01" to "The Great Escape",
        "CC5_S01" to "Classical Americana", "CC6_S01" to "Nuestra Música [Presentado en Español]",
        "CC7_S01" to "Nuestra Música [Hosted in English]", "CC8_S01" to "Arcade", "CC9_S01" to "Glissando",
    ).map { (id, name) -> kuscChannel(id, ChannelInfo(name, null, null), cc(id)) }
}
