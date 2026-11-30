package dev.selfhostedradio.app.data.local

import android.util.Log
import dev.selfhostedradio.app.data.Http
import dev.selfhostedradio.app.data.NetworkMonitor
import dev.selfhostedradio.app.data.NowPlaying
import dev.selfhostedradio.app.data.RadioSource
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StreamInfo
import dev.selfhostedradio.app.data.getString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * "Local extraction": the app does what the server does, directly against
 * KSGN and Classical California. See the server's src/stations.js and kusc.js.
 */
class LocalRadioSource(private val network: NetworkMonitor? = null) : RadioSource {
    override val key = "local"

    // --- Channel list -------------------------------------------------------------
    private val kuscLock = Mutex()
    private var kusc: List<Channel> = KUSC_FALLBACK
    private var kuscDiscovered = false
    private var kuscExpires = 0L

    /** KSGN's two channels + every Classical California channel (cached for a day). */
    private suspend fun channels(): List<Channel> = listOf(KSGN_FM, KSGN_STREAM) + kuscChannels()

    private suspend fun kuscChannels(): List<Channel> = kuscLock.withLock {
        if (System.currentTimeMillis() < kuscExpires) return kusc
        try {
            val found = discoverKuscChannels()
            require(found.isNotEmpty()) { "no channels" }
            kusc = found
            kuscDiscovered = true
            kuscExpires = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "KUSC channel discovery failed; using ${if (kuscDiscovered) "cached" else "built-in"} list", e)
            kuscExpires = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)
        }
        kusc
    }

    // --- Streams ------------------------------------------------------------------
    private val streamLock = Mutex()
    private val streamCache = mutableMapOf<String, Pair<List<StreamInfo>, Long>>() // id -> streams, expiry

    override suspend fun stations(): List<Station> = coroutineScope {
        channels().map { ch -> async { ch.station.copy(streams = streamsFor(ch)) } }.awaitAll()
    }

    /** Discovered streams (cached for an hour); last good list or the built-in one on failure. */
    private suspend fun streamsFor(ch: Channel): List<StreamInfo> {
        val sources = ch.sources ?: return ch.station.streams
        val cached = streamLock.withLock { streamCache[ch.station.id] }
        if (cached != null && System.currentTimeMillis() < cached.second) return cached.first
        val streams = try {
            discoverStreams(sources, known = cached?.first.orEmpty() + ch.station.streams)
                .also { save(ch, it, TimeUnit.HOURS.toMillis(1)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[${ch.station.id}] stream discovery failed; using ${if (cached != null) "cached" else "fallback"} streams", e)
            (cached?.first ?: ch.station.streams).also { save(ch, it, TimeUnit.MINUTES.toMillis(5)) }
        }
        return streams
    }

    private suspend fun save(ch: Channel, streams: List<StreamInfo>, ttlMs: Long) = streamLock.withLock {
        streamCache[ch.station.id] = streams to System.currentTimeMillis() + ttlMs
    }

    // --- Now playing --------------------------------------------------------------
    override fun nowPlaying(): Flow<NowPlaying> = channelFlow {
        for (ch in channels()) launch {
            val id = ch.station.id
            var lastId: String? = null
            var failures = 0
            while (true) {
                val delayMs = try {
                    val result = fetch(id, ch.metadata)
                    failures = 0
                    if (result.nowPlaying.track?.id != lastId) {
                        lastId = result.nowPlaying.track?.id
                        send(result.nowPlaying)
                    }
                    result.nextPollMs
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "[$id] metadata error", e)
                    lastId = null
                    send(NowPlaying(id, error = e.message ?: e.javaClass.simpleName))
                    // 5s, 10s, 20s, then every 30s: recover quickly from a Wi-Fi blip.
                    (5_000L shl failures++.coerceAtMost(3)).coerceAtMost(30_000L)
                }
                // Retry right away if the network comes back mid-wait.
                if (failures > 0 && network != null) network.delayOrReconnect(delayMs) else delay(delayMs)
            }
        }
    }

    private class Fetched(val nowPlaying: NowPlaying, val nextPollMs: Long)

    private suspend fun fetch(stationId: String, source: MetadataSource): Fetched = when (source) {
        is MetadataSource.Ksgn -> {
            val items = Http.json.decodeFromString<List<KsgnItem>>(Http.client.getString(source.url))
            val current = items.firstOrNull()?.toTrack()
            val lastSong = items.firstOrNull { it.isMusic }?.toTrack()
            Fetched(NowPlaying(stationId, current, lastSong, Instant.now().toString()), 15_000)
        }
        is MetadataSource.Kusc -> {
            val track = Http.json.decodeFromString<KuscNow>(Http.client.getString(source.url)).toTrack()
            // Poll again shortly after the track is scheduled to end (5s..30s).
            val next = track?.endsAt
                ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                ?.let { (it - System.currentTimeMillis() + 2_000).coerceIn(5_000, 30_000) }
                ?: 15_000
            Fetched(NowPlaying(stationId, track, track?.takeIf { it.isMusic }, Instant.now().toString()), next)
        }
    }

    companion object {
        private const val TAG = "LocalRadioSource"
    }
}

// --- Stream discovery -------------------------------------------------------------

private val SOURCE_TAG = Regex("""<source\b[^>]*>""", RegexOption.IGNORE_CASE)
private val SRC_ATTR = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val TYPE_ATTR = Regex("""\btype\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val CODECS = mapOf(
    "audio/aac" to "aac", "audio/aacp" to "aac", "audio/x-aac" to "aac", "audio/mp4" to "aac",
    "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/ogg" to "ogg", "audio/opus" to "opus",
)

/** `<source src type>` tags in page order (the order the web player tries them). */
internal fun parseSources(html: String, baseUrl: String): List<Pair<String, String>> {
    val base = java.net.URI(baseUrl)
    return SOURCE_TAG.findAll(html).mapNotNull { m ->
        val tag = m.value
        val src = SRC_ATTR.find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
        val type = TYPE_ATTR.find(tag)?.groupValues?.get(1)?.lowercase()
        if (type != null && !type.startsWith("audio/")) return@mapNotNull null
        val url = runCatching { base.resolve(src.trim()) }.getOrNull() ?: return@mapNotNull null
        if (url.scheme != "https" && url.scheme != "http") return@mapNotNull null
        url.toString() to (type ?: "audio/mpeg")
    }.toList()
}

/** Every configured source in parallel; succeeds if at least one works. */
private suspend fun discoverStreams(sources: StreamSources, known: List<StreamInfo>): List<StreamInfo> = coroutineScope {
    val tasks = buildList {
        sources.pageUrl?.let { add(async { runCatching { fromPlayerPage(it, sources.onlyHosts, known) } }) }
        sources.tuneInId?.let { add(async { runCatching { fromTuneIn(it) } }) }
        sources.aliases.forEach { add(async { runCatching { fromAlias(it) } }) }
    }
    val results = tasks.awaitAll()
    results.mapNotNull { it.exceptionOrNull() }.forEach { Log.w("LocalRadioSource", "stream source failed: ${it.message}") }
    val streams = results.flatMap { it.getOrNull().orEmpty() }
    require(streams.isNotEmpty()) { "no stream source could be read" }
    finalizeStreams(streams)
}

private suspend fun fromPlayerPage(pageUrl: String, onlyHosts: Set<String>?, known: List<StreamInfo>): List<StreamInfo> =
    coroutineScope {
        val html = Http.client.getString(pageUrl, accept = "text/html")
        val sources = parseSources(html, pageUrl)
            .filter { (url, _) -> onlyHosts == null || java.net.URI(url).host in onlyHosts }
        require(sources.isNotEmpty()) { "no usable <source> tags on $pageUrl" }
        sources.map { (url, type) ->
            async(Dispatchers.IO) {
                val bitrate = probeBitrate(url) ?: known.firstOrNull { it.url == url }?.bitrate
                StreamInfo(id = "", codec = CODECS[type] ?: type.removePrefix("audio/"), bitrate = bitrate, contentType = type, url = url)
            }
        }.awaitAll()
    }

private suspend fun fromTuneIn(id: String): List<StreamInfo> {
    val body = Http.client.getString("https://opml.radiotime.com/Tune.ashx?id=$id&render=json&formats=mp3,aac")
    return parseTuneIn(body).also { require(it.isNotEmpty()) { "TuneIn $id: no streams" } }
}

/** Follows the alias's redirects (without downloading audio) until it reaches the stable host. */
private suspend fun fromAlias(alias: StreamAlias): List<StreamInfo> = withContext(Dispatchers.IO) {
    var current = alias.url
    repeat(5) {
        if (java.net.URI(current).host == alias.stableHost) {
            val type = if (alias.codec == "aac") "audio/aac" else "audio/mpeg"
            return@withContext listOf(StreamInfo("", alias.codec, probeBitrate(current), type, current))
        }
        val next = NO_REDIRECTS.newCall(Request.Builder().url(current).build()).execute().use { it.header("Location") }
            ?: error("${alias.url}: no redirect")
        current = java.net.URI(current).resolve(next).toString()
    }
    error("${alias.url} did not lead to ${alias.stableHost}")
}

/** Opens the stream just long enough to read `icy-br`, then hangs up. */
private fun probeBitrate(url: String): Int? = runCatching {
    val req = Request.Builder().url(url).build()
    BITRATE_PROBE.newCall(req).execute().use { res ->
        res.header("icy-br")?.substringBefore(',')?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    }
}.getOrNull()

/** Short timeout: this holds up the first station list, and a miss just falls back to a known bitrate. */
private val BITRATE_PROBE = Http.probeClient.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
private val NO_REDIRECTS = Http.probeClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
