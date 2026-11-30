package dev.selfhostedradio.app.data.server

import android.util.Log
import dev.selfhostedradio.app.data.Http
import dev.selfhostedradio.app.data.NetworkMonitor
import dev.selfhostedradio.app.data.NowPlaying
import dev.selfhostedradio.app.data.RadioSource
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.getString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException

/** "Server extraction": everything comes from a selfhosted-radio server. */
class ServerRadioSource(baseUrl: String, private val network: NetworkMonitor? = null) : RadioSource {
    private val base = baseUrl.trimEnd('/').toHttpUrl()
    override val key = "server:$base"

    override suspend fun stations(): List<Station> {
        val body = Http.client.getString(base.resolve("/api/stations")!!.toString())
        // The server returns relative /stream/... URLs; make them absolute.
        return Http.json.decodeFromString<List<Station>>(body).map { s ->
            s.copy(streams = s.streams.map { it.copy(url = base.resolve(it.url)!!.toString()) })
        }
    }

    override fun nowPlaying(): Flow<NowPlaying> = channelFlow {
        var failures = 0
        while (true) {
            try {
                connectOnce().collect { failures = 0; send(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "WebSocket dropped: ${e.message}")
            }
            // Back off 1s, 2s, 4s ... 30s; reset once messages flow again.
            val backoff = (1_000L shl failures.coerceAtMost(5)).coerceAtMost(30_000)
            if (network != null) network.delayOrReconnect(backoff) else delay(backoff)
            failures++
        }
    }

    /** One WebSocket connection; completes exceptionally when it drops. */
    private fun connectOnce(): Flow<NowPlaying> = callbackFlow {
        // http(s)://host:port -> ws(s)://host:port/ws (OkHttp accepts http(s) URLs for WebSockets).
        val request = Request.Builder().url(base.resolve("/ws")!!).build()
        val ws = Http.client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = runCatching { Http.json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return
                when (msg["type"]?.jsonPrimitive?.contentOrNull) {
                    "nowPlaying" -> runCatching { Http.json.decodeFromJsonElement(NowPlaying.serializer(), msg) }
                        .onSuccess { trySend(it) }
                        .onFailure { Log.w(TAG, "bad nowPlaying message", it) }

                    "error" -> {
                        val station = msg["station"]?.jsonPrimitive?.contentOrNull ?: return
                        val message = msg["message"]?.jsonPrimitive?.contentOrNull ?: "server error"
                        trySend(NowPlaying(station, error = message))
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close(IOException("closed by server ($code $reason)"))
            }
        })
        awaitClose { ws.cancel() }
    }

    companion object {
        private const val TAG = "ServerRadioSource"

        /** Confirms [baseUrl] is a selfhosted-radio server. Returns its info or throws. */
        suspend fun probe(baseUrl: String): ServerInfo {
            val url = baseUrl.trimEnd('/').toHttpUrl().resolve("/api/info")!!.toString()
            val info = Http.json.decodeFromString<ServerInfo>(Http.probeClient.getString(url))
            if (info.app != "selfhosted-radio") throw IOException("not a selfhosted-radio server")
            return info
        }
    }
}

@Serializable
data class ServerInfo(
    val app: String = "",
    val version: String = "",
    val api: Int = 0,
    val stations: List<String> = emptyList(),
)
