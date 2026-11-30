package dev.selfhostedradio.app.data

import kotlinx.serialization.Serializable

/** One playable audio stream for a station. [url] is absolute. */
@Serializable
data class StreamInfo(
    val id: String,
    val codec: String,
    val bitrate: Int? = null,
    val contentType: String = "audio/mpeg",
    val url: String,
) {
    val label: String get() = codec.uppercase() + (bitrate?.let { " $it" } ?: "")
    val isHls: Boolean get() = "mpegurl" in contentType.lowercase()
}

/** A channel. KSGN and Classical California (KUSC) each run several. */
@Serializable
data class Station(
    val id: String,
    val name: String,
    val homepage: String? = null,
    val streams: List<StreamInfo>,
    /** Which broadcaster this channel belongs to, for grouping ("KSGN", "Classical California"). */
    val network: String? = null,
    val description: String? = null,
    /** Channel artwork, if the broadcaster publishes one. */
    val image: String? = null,
)

/** Default-quality setting: a target bitrate in kbps, or [HIGHEST]. */
object Quality {
    const val HIGHEST = 0
    const val DEFAULT = 128
    val OPTIONS = listOf(32, 64, 96, 128, 256, HIGHEST)
    fun label(q: Int) = if (q == HIGHEST) "Max" else "$q"
}

/**
 * Picks a channel's stream for a target bitrate: exactly that bitrate if offered,
 * otherwise the next higher one, otherwise the channel's highest. At the same
 * bitrate AAC beats MP3, and a plain stream beats HLS.
 */
fun pickStream(streams: List<StreamInfo>, targetKbps: Int): StreamInfo? {
    if (streams.isEmpty()) return null
    val ranked = streams.sortedWith(
        compareBy<StreamInfo> { if (it.codec == "aac") 0 else 1 }.thenBy { if (it.isHls) 1 else 0 },
    )
    val withRate = ranked.filter { it.bitrate != null }
    if (withRate.isEmpty()) return ranked.first()
    val highest = withRate.maxOf { it.bitrate!! }
    if (targetKbps == Quality.HIGHEST) return withRate.first { it.bitrate == highest }
    val chosen = withRate.filter { it.bitrate!! >= targetKbps }.minOfOrNull { it.bitrate!! } ?: highest
    return withRate.first { it.bitrate == chosen }
}

@Serializable
data class Performer(val role: String, val name: String)

/** Same shape the server sends over the WebSocket (see src/metadata.js). */
@Serializable
data class Track(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val composer: String? = null,
    val performers: List<Performer>? = null,
    val label: String? = null,
    val isrc: String? = null,
    val category: String? = null,
    val isMusic: Boolean = false,
    val startedAt: String? = null,
    val endsAt: String? = null,
    val image: String? = null,
    val listeners: Int? = null,
) {
    /** Composer for classical (KUSC), otherwise the artist. */
    val byline: String
        get() = composer?.takeIf { it.isNotBlank() && it != artist } ?: artist
}

@Serializable
data class NowPlaying(
    val station: String,
    val track: Track? = null,
    /** Most recent music item. On KSGN [track] is often a jingle or station ID. */
    val lastSong: Track? = null,
    val updatedAt: String? = null,
    val error: String? = null,
) {
    /** What to show as "the song": the current track if it's music, else the last song. */
    val displayTrack: Track? get() = if (track?.isMusic == true || lastSong == null) track else lastSong
}
