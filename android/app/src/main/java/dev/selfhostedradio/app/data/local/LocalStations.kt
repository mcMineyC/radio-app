package dev.selfhostedradio.app.data.local

import dev.selfhostedradio.app.data.Performer
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StreamInfo
import dev.selfhostedradio.app.data.Track
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// --- Channel model ------------------------------------------------------------------

internal const val HLS_TYPE = "application/vnd.apple.mpegurl"
internal const val RADIOMAST = "https://streams.radiomast.io"

/** Where a channel's now-playing comes from. */
internal sealed interface MetadataSource {
    /** KSGN's static JSON (newest item first). */
    data class Ksgn(val url: String) : MetadataSource

    /** schedule.kusc.org, per Triton station id. */
    data class Kusc(val playerName: String) : MetadataSource {
        val url get() = "https://schedule.kusc.org/v3/songs/$playerName/now?includeImage=true"
    }
}

/** A station-published alias that redirects to the real stream; we keep the URL on [stableHost]. */
internal data class StreamAlias(val url: String, val stableHost: String, val codec: String)

/** Where to discover a channel's streams at runtime (null = streams are already known). */
internal data class StreamSources(
    val pageUrl: String? = null,
    /** Only take <source> tags on these hosts (skips stale aliases on the page). */
    val onlyHosts: Set<String>? = null,
    val tuneInId: String? = null,
    val aliases: List<StreamAlias> = emptyList(),
)

/** [station].streams doubles as the fallback when discovery fails. */
internal data class Channel(
    val station: Station,
    val metadata: MetadataSource,
    val sources: StreamSources? = null,
)

// --- KSGN ------------------------------------------------------------------------
// Two channels:
//  - ksgn: the over-the-air 89.7 FM feed (metadata channel 2: on-air shows, FCC
//    legal IDs; holiday format in season). Streams: live-player2.php (64k), TuneIn
//    s35313 (128k MP3 + AAC/HLS), and ksgn.com/assets/audio/stream/aac/ (128k AAC;
//    linked from live-player.php but carries this channel).
//  - ksgn-stream: a streaming-only channel (metadata channel 1; legal ID "Stream
//    Radio App"). Streams: live-player.php's direct Radiomast sources only.

internal const val KSGN_NETWORK = "KSGN"
internal const val KSGN_PLAYER_PAGE = "https://ksgn.com/live-player2.php"

internal val KSGN_FM = Channel(
    station = Station(
        id = "ksgn",
        name = "89.7 KSGN",
        network = KSGN_NETWORK,
        description = "The 89.7 FM broadcast.",
        homepage = "https://ksgn.com",
        // Fallback (Nov 2026).
        streams = listOf(
            StreamInfo("aac-128", "aac", 128, "audio/aac", "$RADIOMAST/a77faa55-787a-4816-930b-140cc7182e2a"),
            StreamInfo("mp3-128", "mp3", 128, "audio/mpeg", "$RADIOMAST/8b46fb81-8fbb-4d3f-8d02-9ad8025d0062"),
            StreamInfo("aac-64", "aac", 64, "audio/aacp", "$RADIOMAST/9d92cf7f-ff43-4df9-bd8f-63d809bd5704"),
            StreamInfo("mp3-64", "mp3", 64, "audio/mpeg", "$RADIOMAST/164e3642-621e-4789-9943-961376ea3b63"),
        ),
    ),
    metadata = MetadataSource.Ksgn("https://ksgn.com/api/now-playing/now-playing2.json"),
    sources = StreamSources(
        pageUrl = KSGN_PLAYER_PAGE,
        tuneInId = "s35313",
        aliases = listOf(StreamAlias("https://ksgn.com/assets/audio/stream/aac/", "streams.radiomast.io", "aac")),
    ),
)

internal val KSGN_STREAM = Channel(
    station = Station(
        id = "ksgn-stream",
        name = "KSGN Stream",
        network = KSGN_NETWORK,
        description = "Streaming-only channel of Christian contemporary music.",
        homepage = "https://ksgn.com/live-player.php",
        streams = listOf(
            StreamInfo("aac-64", "aac", 64, "audio/aacp", "$RADIOMAST/9a42ad42-0c87-471a-bf03-93d0f5ed8d46"),
            StreamInfo("mp3-64", "mp3", 64, "audio/mpeg", "$RADIOMAST/d33ad286-2842-463d-9f2b-6310e9beb4db"),
        ),
    ),
    metadata = MetadataSource.Ksgn("https://ksgn.com/api/now-playing/now-playing1.json"),
    sources = StreamSources(pageUrl = "https://ksgn.com/live-player.php", onlyHosts = setOf("streams.radiomast.io")),
)

@Serializable
private data class TuneInResponse(val body: List<TuneInStream> = emptyList())

@Serializable
private data class TuneInStream(
    val url: String? = null,
    val bitrate: Int? = null,
    @SerialName("media_type") val mediaType: String? = null,
    @SerialName("is_hls_advanced") val isHlsAdvanced: String? = null,
)

/** TuneIn's public OPML "Tune" API response -> streams (ids assigned later). */
internal fun parseTuneIn(json: String): List<StreamInfo> =
    dev.selfhostedradio.app.data.Http.json.decodeFromString<TuneInResponse>(json).body.mapNotNull { b ->
        val url = b.url?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
        val codec = if (b.mediaType.equals("aac", ignoreCase = true)) "aac" else "mp3"
        val hls = Regex("""\.m3u8(\?|$)""", RegexOption.IGNORE_CASE).containsMatchIn(url) || b.isHlsAdvanced == "true"
        val type = when {
            hls -> HLS_TYPE
            codec == "aac" -> "audio/aac"
            else -> "audio/mpeg"
        }
        StreamInfo(id = "", codec = codec, bitrate = b.bitrate?.takeIf { it > 0 }, contentType = type, url = url)
    }

/**
 * Dedupe by URL, sort best first (bitrate, then AAC before MP3), and assign
 * stable "<codec>-<bitrate>" ids, matching the server's.
 */
internal fun finalizeStreams(streams: List<StreamInfo>): List<StreamInfo> {
    val seen = mutableMapOf<String, Int>()
    val unique = streams.distinctBy { it.url }
    // Prefer a plain stream over HLS at the same codec+bitrate (ICY metadata, proxies fully).
    return unique
        .filter { s -> !s.isHls || unique.none { !it.isHls && it.codec == s.codec && it.bitrate == s.bitrate } }
        .sortedWith(
            compareByDescending<StreamInfo> { it.bitrate ?: 0 }
                .thenBy { if (it.codec == "aac") 0 else 1 }
                .thenBy { if (it.isHls) 1 else 0 },
        )
        .map { s ->
            val base = s.bitrate?.let { "${s.codec}-$it" } ?: s.codec
            val n = seen.merge(base, 1, Int::plus)!!
            s.copy(id = if (n == 1) base else "$base-$n")
        }
}

@Serializable
internal data class KsgnItem(
    val id: Long,
    @SerialName("start_time") val startTime: String? = null,
    val artist: String = "",
    val title: String = "",
    val category: String = "",
    val isrc: String? = null,
    @SerialName("listener_count") val listenerCount: Int? = null,
) {
    val isMusic get() = category == "SONG" || category == "XSONG"

    fun toTrack() = Track(
        id = id.toString(),
        title = title,
        artist = artist,
        isrc = isrc?.takeIf { it.isNotBlank() },
        category = category,
        isMusic = isMusic,
        startedAt = startTime?.let { it.replace(' ', 'T') + "Z" },
        listeners = listenerCount,
    )
}

// --- KUSC now-playing (channel list lives in KuscChannels.kt) ---------------------

@Serializable
internal data class KuscTime(val dateTime: String? = null)

/**
 * The flagship (KUSC) includes id, media_type and AirStart/Stoptime; the other
 * Classical California channels send only summary/start/end/extraInfo.
 */
@Serializable
internal data class KuscNow(
    val id: String? = null,
    val summary: String? = null,
    val start: KuscTime? = null,
    val end: KuscTime? = null,
    val extraInfo: Map<String, JsonElement>? = null,
    val image: JsonElement? = null,
) {
    private fun field(name: String): String? =
        (extraInfo?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("N/A", ignoreCase = true) } // KUSC sends literal "N/A"

    fun toTrack(): Track? {
        if (extraInfo == null) return null
        val title = field("title") ?: summary.orEmpty()
        // Change detection needs a stable id per airing.
        val trackId = id ?: field("MMID") ?: field("MM_ID") ?: "${start?.dateTime}|$title"
        if (title.isBlank() && field("artist") == null) return null
        val performers = listOf("Soloist", "Soloists", "Conductor", "Orchestra", "Ensemble", "Choir", "Chorus")
            .mapNotNull { k -> field(k)?.let { Performer(k.lowercase(), it) } }
        val mediaType = field("media_type")
        return Track(
            id = trackId,
            title = title,
            artist = field("artist").orEmpty(),
            album = field("ALBUM"),
            composer = field("Composer"),
            performers = performers.ifEmpty { null },
            label = field("Record_Company"),
            category = mediaType,
            // Channels without media_type only air music.
            isMusic = mediaType == null || mediaType.equals("song", ignoreCase = true),
            startedAt = field("AirStarttime") ?: start?.dateTime,
            endsAt = field("AirStoptime") ?: end?.dateTime,
            image = imageUrl(),
        )
    }

    private fun imageUrl(): String? = when (val i = image) {
        is JsonPrimitive -> i.contentOrNull
        null -> null
        else -> runCatching { i.jsonObject["url"]?.jsonPrimitive?.contentOrNull }.getOrNull()
    }
}
