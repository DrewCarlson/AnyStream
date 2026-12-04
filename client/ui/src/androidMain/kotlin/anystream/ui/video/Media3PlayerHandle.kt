/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import android.app.PendingIntent
import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import anystream.client.AnyStreamClient
import anystream.client.LeaveAction
import anystream.client.RefreshRateMode
import anystream.client.downloads.Downloads
import anystream.models.ClientCapabilities
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.ui.downloads.MediaTransfers
import anystream.ui.util.findSupportedLeaveActions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

private const val TAG = "PlayerHandle"

/** Otherwise surround sound is never selected on devices that play stereo. */
@OptIn(UnstableApi::class)
private val trackSelectionParameters = DefaultTrackSelector.Parameters
    .Builder()
    .setConstrainAudioChannelCountToDeviceCapabilities(false)
    .build()

/** Pauses other apps, and this one when they need the sound. */
private fun audioAttributes(isMusic: Boolean) =
    AudioAttributes
        .Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(if (isMusic) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

/** Loads the picture for the notification as the current user. */
@OptIn(UnstableApi::class)
private fun createArtworkLoader(
    context: Context,
    client: AnyStreamClient,
): BitmapLoader {
    val dataSourceFactory = ResolvingDataSource.Factory(DefaultHttpDataSource.Factory()) { spec ->
        spec.withAdditionalHeaders(client.images.headersFor(spec.uri.toString()))
    }
    return CacheBitmapLoader(DataSourceBitmapLoader.Builder(context).setDataSourceFactory(dataSourceFactory).build())
}

/** Opens the app from the notification, with the player that is still there. */
internal fun findAppIntent(context: Context): PendingIntent? =
    context.packageManager
        .getLaunchIntentForPackage(context.packageName)
        ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }

private val RefreshRateMode.strategy: Int
    get() = if (this == RefreshRateMode.OFF) {
        C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
    } else {
        C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
    }

/** Like the buttons of the player. */
private const val SYSTEM_SKIP_MS = 10_000L

/** For the next video while the screen is off. */
private const val MAX_LOADING_MS = 60_000L

/** @param isMusic then there is no screen for it, so it always continues without one. */
@OptIn(UnstableApi::class)
class Media3PlayerHandle(
    private val context: Context,
    client: AnyStreamClient,
    downloads: Downloads? = null,
    private val transfers: MediaTransfers? = null,
    isMusic: Boolean = false,
) : BasePlayerHandle(client, Dispatchers.Main, downloads) {
    /** The settings can't be opened while the player exists. */
    private val refreshRateMode = client.playbackPreferences.refreshRateMode
    internal val refreshRate = RefreshRateMatcher(context, refreshRateMode)

    val player = ExoPlayer
        .Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setTrackSelector(DefaultTrackSelector(context, trackSelectionParameters))
        .setAudioAttributes(audioAttributes(isMusic), true)
        .setHandleAudioBecomingNoisy(true)
        // Only the sound plays while the screen is off.
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(SYSTEM_SKIP_MS)
        .setSeekForwardIncrementMs(SYSTEM_SKIP_MS)
        .setVideoChangeFrameRateStrategy(refreshRateMode.strategy)
        // A long call is no error.
        .setStuckSuppressedDetectionTimeoutMs(Int.MAX_VALUE)
        .build()

    /** The settings can't be opened while the player exists. */
    internal val leaveAction = if (isMusic) {
        LeaveAction.SOUND
    } else {
        client.playbackPreferences.findLeaveAction(context.findSupportedLeaveActions())
    }

    override val isInPictureInPicture = MutableStateFlow(false)
    override val isInBackground = MutableStateFlow(false)

    internal var metadata: MediaMetadata = MediaMetadata.EMPTY
        private set

    private val sessionPlayer = SessionPlayer(this)

    // The IDs of all sessions in the process have to differ, and two players can exist for a moment.
    private val mediaSession = MediaSession
        .Builder(context, sessionPlayer)
        .setId(UUID.randomUUID().toString())
        .setBitmapLoader(createArtworkLoader(context, client))
        .apply { findAppIntent(context)?.let(::setSessionActivity) }
        .build()

    private val serviceConnection = if (leaveAction == LeaveAction.SOUND) PlaybackService.connect(context, mediaSession) else null

    private val audioManager = context.getSystemService(AudioManager::class.java)

    private val loadingLock = context
        .getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anystream:loading")
        .apply { setReferenceCounted(false) }

    private var updateStateJob: Job? = null

    private var source: PlaybackSource? = null
    private var isOffline = false
    private var playsExpectedTracks = false
    private var hasRenderedFrame = false

    init {
        player.addListener(PlayerListener())
        isLoadingInBackground
            .onEach { if (it) loadingLock.acquire(MAX_LOADING_MS) else loadingLock.release() }
            .launchIn(scope)
        combine(stateFlow, playWhenReadyFlow) { _, _ -> sessionPlayer.update() }.launchIn(scope)
        if (isMusic) setVisible(false)
    }

    private inner class PlayerListener : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            updateStateJob?.cancel()
            if (state == Player.STATE_READY) {
                updateStateJob = scope.launch {
                    while (true) {
                        emitProgress(player.currentPosition.milliseconds)
                        emitBufferProgress(player.bufferedPosition.milliseconds)
                        delay(PLAYER_STATE_UPDATE_INTERVAL)
                    }
                }
            }
            val handleState = when (state) {
                Player.STATE_READY -> PlayerHandle.State.READY
                Player.STATE_BUFFERING -> PlayerHandle.State.BUFFERING
                Player.STATE_IDLE -> PlayerHandle.State.IDLE
                Player.STATE_ENDED -> PlayerHandle.State.ENDED
                else -> error("[Media3PlayerHandle] unhandled player state: $state")
            }
            emitState(handleState)
            confirmIfPlaying()
        }

        override fun onPlayWhenReadyChanged(
            playWhenReady: Boolean,
            reason: Int,
        ) {
            emitPlayWhenReady(playWhenReady)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            // Undone for sound that a receiver decodes.
            if (playbackParameters.speed != appliedSpeed) emitSpeed(playbackParameters.speed)
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            emitInterrupted(reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Playback failed: ${error.errorCodeName}", error)
            // The server can have what is missing or broken on this device.
            fail(isUnplayable = error.isUnplayable || isOffline)
        }

        override fun onTracksChanged(tracks: Tracks) {
            tracks.groups.forEach { group ->
                repeat(group.length) { i ->
                    if (group.isTrackSelected(i)) {
                        val format = Format.toLogString(group.getTrackFormat(i))
                        Log.i(TAG, "Selected track: $format supported=${group.isTrackSupported(i)}")
                    }
                }
            }
            checkTracks(tracks)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            Log.i(TAG, "Video size: ${videoSize.width}x${videoSize.height}")
            emitVideoSize(videoSize.width, videoSize.height)
        }

        override fun onRenderedFirstFrame() {
            Log.i(TAG, "Rendered first frame")
            hasRenderedFrame = true
            confirmIfPlaying()
        }
    }

    private fun checkTracks(tracks: Tracks) {
        val source = source ?: return
        if (tracks.isEmpty) return
        val audio = tracks.findChosenAudio(source)
        if (audio != null) {
            val parameters = player.trackSelectionParameters
            player.trackSelectionParameters = parameters
                .buildUpon()
                .setOverrideForType(TrackSelectionOverride(audio.mediaTrackGroup, 0))
                .build()
            // The tracks change again once it is selected.
            if (!audio.isSelected && player.trackSelectionParameters != parameters) return
        }
        // Matroska files without an index can only be played from the start.
        val canSeek = source.method != PlaybackMethod.DIRECT || player.isCurrentMediaItemSeekable
        playsExpectedTracks = canSeek && tracks.canPlay(source)
        if (playsExpectedTracks) {
            confirmIfPlaying()
        } else {
            Log.w(TAG, "Can't play every track, seekable=$canSeek")
            player.stop()
            fail(isUnplayable = true)
        }
    }

    private fun confirmIfPlaying() {
        val source = source ?: return
        // The picture is checked once the user is back.
        val showsVideo = hasRenderedFrame || !source.hasVideo || isInBackground.value
        if (player.playbackState == Player.STATE_READY && playsExpectedTracks && showsVideo) confirmPlayback()
    }

    override fun play() {
        player.playWhenReady = true
        // It stays paused during a call.
        emitPlayWhenReady(player.playWhenReady)
    }

    override fun pause() {
        emitPlayWhenReady(false)
        player.playWhenReady = false
    }

    override fun skipTime(time: Duration) {
        // The player has no position before the media is opened, which can wait for the display.
        if (player.playbackState == Player.STATE_IDLE) {
            return seekTo((progressFlow.value + time).coerceIn(ZERO, durationFlow.value))
        }
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val target = (player.currentPosition + time.inWholeMilliseconds).coerceIn(0L, duration)
        seekTo(target.milliseconds)
    }

    override fun seekTo(position: Duration) {
        player.seekTo(position.inWholeMilliseconds)
        emitProgress(position)
    }

    /**
     * Once the player can't be seen anymore it continues without the picture, if the user wants that.
     * Otherwise it pauses, and the system can't start it again until then.
     */
    internal fun setVisible(isVisible: Boolean) {
        val playsSound = !isVisible && leaveAction == LeaveAction.SOUND && source?.hasAudio != false
        isInBackground.value = playsSound
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, playsSound)
            .build()
        if (isVisible && source?.hasVideo == true && !hasRenderedFrame) checkPlaybackAgain()
        sessionPlayer.isEnabled = isVisible || playsSound
        if (!isVisible && !playsSound) pause()
    }

    override val position: Duration
        get() = if (stateFlow.value == PlayerHandle.State.READY) player.currentPosition.milliseconds else progressFlow.value

    override val volume: Float?
        get() = audioManager.takeUnless { it.isVolumeFixed }?.run {
            getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        }

    override fun changeVolume(volume: Float) {
        val index = (volume * audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        } catch (_: SecurityException) {
            // Do not disturb is on.
        }
    }

    override fun applySpeed(speed: Float) = player.setPlaybackSpeed(speed)

    override fun setNowPlaying(nowPlaying: PlayerHandle.NowPlaying?) {
        metadata = MediaMetadata
            .Builder()
            .setTitle(nowPlaying?.title)
            .setArtist(nowPlaying?.subtitle)
            .setArtworkUri(nowPlaying?.artworkUrl?.toUri())
            .build()
        sessionPlayer.nowPlaying = nowPlaying
        val mediaItem = player.currentMediaItem ?: return
        if (mediaItem.mediaMetadata != metadata) {
            player.replaceMediaItem(0, mediaItem.buildUpon().setMediaMetadata(metadata).build())
        }
    }

    override suspend fun capabilities(): ClientCapabilities =
        try {
            findMedia3Capabilities(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to detect the playable formats", e)
            ClientCapabilities()
        }

    /** Media3 leaves the same part unused when it chooses the first quality. The estimate is kept between players. */
    override fun findBandwidth(): Int =
        (DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate * AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION).toInt()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        this.source = source
        playsExpectedTracks = false
        hasRenderedFrame = false
        refreshRate.match(source.frameRate.takeIf { source.hasVideo })
        // Media3 only knows one of the names for HLS.
        val mimeType = if (source.method == PlaybackMethod.DIRECT) source.mimeType else MimeTypes.APPLICATION_M3U8
        val mediaItem = MediaItem
            .Builder()
            .setUri(source.url)
            .setMimeType(mimeType)
            .setMediaMetadata(metadata)
            .build()
        val offlineSource = transfers?.createMediaSource(source.url, mediaItem)
        isOffline = offlineSource != null
        // The user can have moved on while the display was switching.
        val position = progressFlow.value.inWholeMilliseconds
        if (offlineSource == null) {
            player.setMediaItem(mediaItem, position)
        } else {
            player.setMediaSource(offlineSource, position)
        }
        player.playWhenReady = playWhenReadyFlow.value
        player.prepare()
    }

    override fun stopMedia() {
        updateStateJob?.cancel()
        source = null
        player.stop()
        // Without any media the service leaves the foreground, and can't return to it from the background.
        if (!isInBackground.value) player.clearMediaItems()
    }

    override fun dispose() {
        super.dispose()
        serviceConnection?.let { PlaybackService.disconnect(mediaSession, it) }
        mediaSession.release()
        player.release()
        loadingLock.release()
    }
}
