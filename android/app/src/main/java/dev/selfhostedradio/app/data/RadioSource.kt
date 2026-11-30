package dev.selfhostedradio.app.data

import kotlinx.coroutines.flow.Flow

/** Where stations, stream URLs, and now-playing metadata come from. */
interface RadioSource {
    /** Stable key; a different key means "reload everything". */
    val key: String

    suspend fun stations(): List<Station>

    /**
     * Live now-playing updates for every station. The flow emits one item per
     * change and keeps running (and reconnecting) until it's cancelled.
     */
    fun nowPlaying(): Flow<NowPlaying>
}
