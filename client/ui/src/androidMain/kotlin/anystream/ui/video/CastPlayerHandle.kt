/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.ui.video

import android.content.Context
import android.os.PowerManager
import androidx.core.net.toUri
import anystream.client.AnyStreamClient
import anystream.client.cast.CAST_CONNECTION_LOST
import anystream.client.cast.CAST_UNREACHABLE
import anystream.client.cast.CastSubtitle
import anystream.client.cast.canCastFrom
import anystream.client.cast.castCapabilities
import anystream.client.cast.castMimeType
import anystream.client.cast.castSubtitles
import anystream.models.ClientCapabilities
import anystream.models.PlaybackSource
import anystream.ui.util.MobileData
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val SPEEDS = MediaLoadRequestData.PLAYBACK_RATE_MIN..MediaLoadRequestData.PLAYBACK_RATE_MAX

/** For the title, playback doesn't need it. */
private val NOW_PLAYING_TIMEOUT = 2.seconds

private val RECONNECT_TIMEOUT = 15.seconds

/** Longer than any video, in case it is never released. */
private val MAX_AWAKE = 12.hours

/** For the next episode. */
private val MAX_AWAKE_AT_END = 1.minutes

/** For the next program of a channel. */
private val MAX_AWAKE_IN_BREAK = 1.hours

/**
 * Plays on the TV that is connected with [cast]. This device still has the session with the server,
 * so it reports the position and has to stay awake.
 *
 * It uses the framework directly, because the player of Media3 for it doesn't report any errors.
 */
class CastPlayerHandle(
    context: Context,
    client: AnyStreamClient,
    private val cast: GoogleCastDevices,
    mobileData: MobileData? = null,
) : BasePlayerHandle(client, Dispatchers.Main, mobileData = mobileData) {
    private val device = cast.session.value?.castDevice

    val deviceName: String? = device?.friendlyName
    private val modelName: String? = device?.modelName

    override val isInBackground = MutableStateFlow(false)

    private val nowPlaying = MutableStateFlow<PlayerHandle.NowPlaying?>(null)
    private var subtitles = emptyList<CastSubtitle>()

    /** Null while nothing should play. */
    private var media: MediaInfo? = null

    /** The TV tells nothing useful about [media] until then. */
    private var isLoading = false
    private var isSeeking = false

    private val remote: RemoteMediaClient? get() = cast.session.value?.remoteMediaClient

    private val wakeLock = context
        .getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anystream:cast")
        .apply { setReferenceCounted(false) }

    init {
        isOnOtherDevice.value = true
        showsSubtitles.value = true
        scope.launch {
            // Another client after the connection was lost for a moment.
            cast.session.map { it?.remoteMediaClient }.collectLatest { it?.let { remote -> watch(remote) } }
        }
        tracksFlow
            .map { it.subtitleTrack }
            .distinctUntilChanged()
            .onEach { if (media != null && !isLoading) remote?.setActiveMediaTracks(activeTracks()) }
            .launchIn(scope)
        combine(playWhenReadyFlow, stateFlow) { playWhenReady, state ->
            when {
                !playWhenReady || state == PlayerHandle.State.IDLE || state == PlayerHandle.State.ERROR -> null
                state == PlayerHandle.State.ENDED -> if (channelFlow.value != null) MAX_AWAKE_IN_BREAK else MAX_AWAKE_AT_END
                else -> MAX_AWAKE
            }
        }.distinctUntilChanged()
            .onEach { if (it == null) wakeLock.release() else wakeLock.acquire(it.inWholeMilliseconds) }
            .launchIn(scope)
    }

    private suspend fun watch(remote: RemoteMediaClient) {
        val callback = object : RemoteMediaClient.Callback() {
            override fun onStatusUpdated() = showStatus(remote)
        }
        remote.registerCallback(callback)
        try {
            showStatus(remote)
            while (true) {
                delay(PLAYER_STATE_UPDATE_INTERVAL)
                val isMoving = stateFlow.value == PlayerHandle.State.READY && isPlayingMedia(remote)
                if (isMoving && !isSeeking) emitProgress(remote.approximateStreamPosition.milliseconds)
            }
        } finally {
            remote.unregisterCallback(callback)
        }
    }

    /** Another sender can have loaded something else. */
    private fun isPlayingMedia(remote: RemoteMediaClient): Boolean =
        !isLoading && media != null && remote.mediaInfo?.contentId == media?.contentId

    private fun showStatus(remote: RemoteMediaClient) {
        if (!isPlayingMedia(remote)) return
        when (remote.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> {
                emitState(PlayerHandle.State.READY)
                emitPlayWhenReady(true)
                confirmPlayback()
            }

            MediaStatus.PLAYER_STATE_PAUSED -> {
                emitState(PlayerHandle.State.READY)
                emitPlayWhenReady(false)
            }

            MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> {
                emitState(PlayerHandle.State.BUFFERING)
            }

            MediaStatus.PLAYER_STATE_IDLE -> {
                when (remote.idleReason) {
                    MediaStatus.IDLE_REASON_FINISHED -> emitState(PlayerHandle.State.ENDED)
                    MediaStatus.IDLE_REASON_ERROR -> fail(isUnplayable = true)
                }
            }
        }
    }

    override suspend fun capabilities(): ClientCapabilities = castCapabilities(modelName)

    override fun setNowPlaying(nowPlaying: PlayerHandle.NowPlaying?) {
        this.nowPlaying.value = nowPlaying
    }

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        if (!canCastFrom(source.url)) return fail(CAST_UNREACHABLE)
        val title = withTimeoutOrNull(NOW_PLAYING_TIMEOUT) { nowPlaying.filterNotNull().first() }
        withTimeoutOrNull(RECONNECT_TIMEOUT) { cast.session.filterNotNull().first() } ?: return fail(CAST_CONNECTION_LOST)
        subtitles = source.castSubtitles
        // The user can have moved on meanwhile.
        load(createMedia(source, title), progressFlow.value)
    }

    private fun createMedia(
        source: PlaybackSource,
        nowPlaying: PlayerHandle.NowPlaying?,
    ): MediaInfo {
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            nowPlaying?.title?.let { putString(MediaMetadata.KEY_TITLE, it) }
            nowPlaying?.subtitle?.let { putString(MediaMetadata.KEY_SUBTITLE, it) }
            nowPlaying?.artworkUrl?.let { addImage(WebImage(it.toUri())) }
        }
        val tracks = subtitles.map { subtitle ->
            MediaTrack
                .Builder(subtitle.trackId.toLong(), MediaTrack.TYPE_TEXT)
                .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                .setContentId(subtitle.url)
                .setContentType("text/vtt")
                .setName(subtitle.track.label)
                // Required for subtitles.
                .setLanguage(subtitle.track.language ?: "und")
                .build()
        }
        return MediaInfo
            .Builder(source.url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(source.castMimeType)
            .setMetadata(metadata)
            .setMediaTracks(tracks)
            .build()
    }

    private fun activeTracks(): LongArray =
        subtitles
            .filter { it.track.id == tracksFlow.value.subtitleTrack }
            .map { it.trackId.toLong() }
            .toLongArray()

    private fun load(
        media: MediaInfo,
        position: Duration,
    ) {
        val remote = remote ?: return fail(CAST_CONNECTION_LOST)
        val autoplay = playWhenReadyFlow.value
        this.media = media
        isLoading = true
        emitState(PlayerHandle.State.BUFFERING)
        val tracks = activeTracks()
        val speed = appliedSpeed
        val request = MediaLoadRequestData
            .Builder()
            .setMediaInfo(media)
            .setAutoplay(autoplay)
            .setCurrentTime(position.inWholeMilliseconds)
            .setPlaybackRate(speed.toDouble().coerceIn(SPEEDS))
            .setActiveTrackIds(tracks)
            .build()
        remote.load(request).setResultCallback { result ->
            if (this.media !== media) return@setResultCallback
            isLoading = false
            if (!result.status.isSuccess) {
                fail(isUnplayable = true)
                return@setResultCallback
            }
            // What the user has changed meanwhile.
            if (!activeTracks().contentEquals(tracks)) remote.setActiveMediaTracks(activeTracks())
            if (appliedSpeed != speed) applySpeed(appliedSpeed)
            val playWhenReady = playWhenReadyFlow.value
            when {
                playWhenReady == autoplay -> showStatus(remote)
                playWhenReady -> remote.play()
                else -> remote.pause()
            }
        }
    }

    override fun play() {
        emitPlayWhenReady(true)
        if (!isLoading) remote?.play()
    }

    override fun pause() {
        emitPlayWhenReady(false)
        if (!isLoading) remote?.pause()
    }

    override fun skipTime(time: Duration) = seekTo((progressFlow.value + time).coerceIn(Duration.ZERO, durationFlow.value))

    override fun seekTo(position: Duration) {
        emitProgress(position)
        val media = media ?: return
        // The TV forgets what has ended, and can't change what it hasn't loaded.
        if (stateFlow.value == PlayerHandle.State.ENDED || isLoading) return load(media, position)
        val options = MediaSeekOptions.Builder().setPosition(position.inWholeMilliseconds).build()
        isSeeking = true
        remote?.seek(options)?.setResultCallback { isSeeking = false } ?: run { isSeeking = false }
    }

    override fun applySpeed(speed: Float) {
        if (media != null && !isLoading) remote?.setPlaybackRate(speed.toDouble().coerceIn(SPEEDS))
    }

    override val volume: Float?
        get() = cast.session.value
            ?.takeIf { it.isConnected }
            ?.run { if (isMute) 0f else volume.toFloat() }

    override fun changeVolume(volume: Float) {
        try {
            cast.session.value?.volume = volume.toDouble()
        } catch (_: IOException) {
            // The TV is gone, which is reported.
        } catch (_: IllegalStateException) {
            // It isn't connected yet.
        }
    }

    override fun stopMedia() {
        if (media != null) remote?.stop()
        media = null
        isLoading = false
        isSeeking = false
    }

    /** The TV stays connected for what is played next. */
    override fun dispose() {
        stopMedia()
        super.dispose()
        wakeLock.release()
    }
}
