package dev.selfhostedradio.app.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StreamInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await

data class PlayerState(
    val stationId: String? = null,
    val streamId: String? = null,
    /** User wants audio (play pressed and not stopped). */
    val active: Boolean = false,
    val buffering: Boolean = false,
    val error: String? = null,
)

/** UI-side handle to the PlaybackService's session. */
class PlayerConnection(private val context: Context) {
    private var controller: MediaController? = null
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    suspend fun connect() {
        if (controller != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val c = MediaController.Builder(context, token).buildAsync().await()
        controller = c
        c.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish(player)
        })
        publish(c)
    }

    fun disconnect() {
        controller?.release()
        controller = null
    }

    fun play(station: Station, stream: StreamInfo) {
        val c = controller ?: return
        c.setMediaItem(PlaybackService.mediaItem(station, stream))
        c.prepare()
        c.play()
    }

    fun stop() {
        controller?.pause() // the service's LivePlayer turns this into a full stop
    }

    private fun publish(p: Player) {
        val item = p.currentMediaItem
        _state.value = PlayerState(
            stationId = item?.let(PlaybackService::stationIdOf),
            streamId = item?.let(PlaybackService::streamIdOf),
            active = p.playWhenReady && item != null,
            buffering = p.playWhenReady && p.playbackState == Player.STATE_BUFFERING,
            error = p.playerError?.let(::describe),
        )
    }

    private fun describe(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Can't reach the stream"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The stream returned an error"
        else -> e.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
    }
}
