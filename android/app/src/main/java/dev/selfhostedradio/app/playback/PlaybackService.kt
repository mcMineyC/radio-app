package dev.selfhostedradio.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.selfhostedradio.app.MainActivity
import dev.selfhostedradio.app.RadioApp
import dev.selfhostedradio.app.data.Http
import dev.selfhostedradio.app.data.NowPlaying
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StreamInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Hosts ExoPlayer in a MediaSession so playback keeps going in the background
 * and shows up in the notification, lock screen, Bluetooth, and Android Auto.
 * Also pushes live now-playing metadata into the session.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private lateinit var exo: ExoPlayer
    private val currentStation = MutableStateFlow<String?>(null)
    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0

    override fun onCreate() {
        super.onCreate()
        val dataSource = OkHttpDataSource.Factory(Http.client)
        exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exo.addListener(listener)

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, LivePlayer(exo))
            .setSessionActivity(openApp)
            .setCallback(callback)
            .build()

        // Keep the session's metadata in sync with the live now-playing feed.
        val repo = (application as RadioApp).container.repository
        scope.launch {
            combine(currentStation, repo.nowPlaying) { id, all -> id?.let { all[it] } }
                .distinctUntilChanged()
                .collect { np -> if (np != null) applyNowPlaying(np) }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Stop the service when the app is swiped away and nothing is playing. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!exo.playWhenReady || exo.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private fun applyNowPlaying(np: NowPlaying) {
        val index = exo.currentMediaItemIndex
        val item = exo.currentMediaItem ?: return
        if (stationIdOf(item) != np.station) return
        val track = np.displayTrack ?: return
        val base = item.mediaMetadata
        val meta = base.buildUpon()
            .setTitle(track.title.ifBlank { base.station })
            .setArtist(track.byline.ifBlank { null })
            .setAlbumTitle(track.album)
            .setDisplayTitle(track.title.ifBlank { base.station })
            .setSubtitle(listOfNotNull(track.byline.ifBlank { null }, base.station).joinToString(" · "))
            // Track art if KUSC has it, else the channel's artwork.
            .setArtworkUri((track.image ?: base.extras?.getString(EXTRA_STATION_IMAGE))?.toUri())
            .build()
        // Same URI, new metadata: ExoPlayer updates this in place without rebuffering.
        exo.replaceMediaItem(index, item.buildUpon().setMediaMetadata(meta).build())
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            currentStation.value = mediaItem?.let(::stationIdOf)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) retries = 0
        }

        /** Live streams drop now and then; reconnect a few times before giving up. */
        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "playback error", error)
            if (retries >= MAX_RETRIES) return
            val delayMs = 2_000L * (1 shl retries++)
            handler.postDelayed({
                if (exo.playbackState == Player.STATE_IDLE && exo.mediaItemCount > 0) {
                    exo.prepare()
                    exo.play()
                }
            }, delayMs)
        }
    }

    private val callback = object : MediaSession.Callback {
        /**
         * Items from a MediaController can arrive without their URI (it's
         * stripped across process boundaries), so rebuild it from requestMetadata.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            mediaItems.map { item ->
                val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
                val mime = item.localConfiguration?.mimeType ?: item.requestMetadata.extras?.getString(EXTRA_MIME)
                item.buildUpon().setUri(uri).setMimeType(mime).build()
            }.toMutableList(),
        )
    }

    /** Pause on a live stream = stop (drop the connection), so play resumes at "now". */
    @OptIn(UnstableApi::class)
    private class LivePlayer(player: Player) : ForwardingPlayer(player) {
        override fun play() {
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) prepare()
            super.play()
        }

        override fun pause() {
            super.pause()
            super.stop()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) play() else pause()
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
        private const val MAX_RETRIES = 5

        /** mediaId is "<stationId>/<streamId>". */
        fun mediaId(stationId: String, streamId: String) = "$stationId/$streamId"
        fun stationIdOf(item: MediaItem) = item.mediaId.substringBefore('/')
        fun streamIdOf(item: MediaItem) = item.mediaId.substringAfter('/', "")

        private const val EXTRA_MIME = "mime"

        /**
         * [hls] must be set for HLS streams: proxied /stream/... URLs have no
         * .m3u8 extension for ExoPlayer to infer the format from.
         */
        private const val EXTRA_STATION_IMAGE = "stationImage"

        fun mediaItem(station: Station, stream: StreamInfo): MediaItem {
            val url = stream.url
            val mime = if (stream.isHls) MimeTypes.APPLICATION_M3U8 else null
            return MediaItem.Builder()
                .setMediaId(mediaId(station.id, stream.id))
                .setUri(url)
                .setMimeType(mime)
                .setRequestMetadata(
                    MediaItem.RequestMetadata.Builder()
                        .setMediaUri(url.toUri())
                        .setExtras(mime?.let { Bundle().apply { putString(EXTRA_MIME, it) } })
                        .build(),
                )
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setStation(station.name)
                        .setTitle(station.name)
                        .setArtist(station.network)
                        .setArtworkUri(station.image?.toUri())
                        .setExtras(station.image?.let { Bundle().apply { putString(EXTRA_STATION_IMAGE, it) } })
                        .setIsPlayable(true)
                        .setIsBrowsable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                        .build(),
                )
                .build()
        }
    }
}
