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
@file:OptIn(UnstableApi::class)

package anystream.ui.video

import android.app.PendingIntent
import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle.State.STARTED
import androidx.lifecycle.ProcessLifecycleOwner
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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import anystream.client.AnyStreamClient
import anystream.client.LeaveAction
import anystream.client.RefreshRateMode
import anystream.client.downloads.Downloads
import anystream.models.ClientCapabilities
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.presentation.music.fade
import anystream.ui.downloads.MediaTransfers
import anystream.ui.util.MobileData
import anystream.ui.util.findSupportedLeaveActions
import anystream.ui.util.isTelevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val TAG = "PlayerHandle"

/** Otherwise surround sound is never selected on devices that play stereo. */
private val trackSelectionParameters = DefaultTrackSelector.Parameters
    .Builder()
    .setConstrainAudioChannelCountToDeviceCapabilities(false)
    .build()

/** Pauses other apps, and this one when they need the sound. */
private fun audioAttributes(
    isMusic: Boolean,
    isBook: Boolean,
) = AudioAttributes
    .Builder()
    .setUsage(C.USAGE_MEDIA)
    .setContentType(
        when {
            // Short sounds of other apps pause it, instead of being heard over the words.
            isBook -> C.AUDIO_CONTENT_TYPE_SPEECH

            isMusic -> C.AUDIO_CONTENT_TYPE_MUSIC

            else -> C.AUDIO_CONTENT_TYPE_MOVIE
        },
    ).build()

/** Replaces the buttons for the previous and next track in the notification. */
internal val bookButtons = listOf(
    CommandButton
        .Builder(CommandButton.ICON_SKIP_BACK_30)
        .setPlayerCommand(Player.COMMAND_SEEK_BACK)
        .setDisplayName("Back 30 seconds")
        .setSlots(CommandButton.SLOT_BACK)
        .build(),
    CommandButton
        .Builder(CommandButton.ICON_SKIP_FORWARD_30)
        .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
        .setDisplayName("Forward 30 seconds")
        .setSlots(CommandButton.SLOT_FORWARD)
        .build(),
)

/** Loads the picture for the notification as the current user. */
private fun createArtworkLoader(
    context: Context,
    client: AnyStreamClient,
): BitmapLoader {
    // Those of downloads are files.
    val anySource = DefaultDataSource.Factory(context, DefaultHttpDataSource.Factory())
    val dataSourceFactory = ResolvingDataSource.Factory(anySource) { spec ->
        spec.withAdditionalHeaders(client.images.headersFor(spec.uri.toString()))
    }
    return CacheBitmapLoader(DataSourceBitmapLoader.Builder(context).setDataSourceFactory(dataSourceFactory).build())
}

/** Opens the app from the notification, with the player that is still there. */
internal fun findAppIntent(context: Context): PendingIntent? {
    val packageManager = context.packageManager
    // Televisions start another activity, and the one for phones would open above it.
    val intent = packageManager
        .takeIf { it.isTelevision }
        ?.getLeanbackLaunchIntentForPackage(context.packageName)
        ?: packageManager.getLaunchIntentForPackage(context.packageName)
    return intent?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
}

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

/** Between two programs of a channel. */
private const val MAX_BREAK_MS = 15 * 60_000L

/** Music also waits for the connection, a little shorter than this. */
private const val MAX_MUSIC_LOADING_MS = 11 * 60_000L

/** An error this close to the end belongs to the next track, which is loaded then. */
private val MAX_NEXT_ERROR_DISTANCE = 3.seconds

/**
 * @param isMusic then there is no screen for it, so it always continues without one.
 * @param isBook which is also played like music.
 */
class Media3PlayerHandle(
    private val context: Context,
    client: AnyStreamClient,
    downloads: Downloads? = null,
    private val transfers: MediaTransfers? = null,
    private val isMusic: Boolean = false,
    internal val isBook: Boolean = false,
    mobileData: MobileData? = null,
) : BasePlayerHandle(client, Dispatchers.Main, downloads, mobileData) {
    /** The settings can't be opened while the player exists. */
    private val refreshRateMode = client.playbackPreferences.refreshRateMode
    internal val refreshRate = RefreshRateMatcher(context, refreshRateMode)

    internal override var audioFeed = if (isMusic) MusicRenderers(context) else null
        private set
    private var nextFeed: MusicRenderers? = null

    /** Another one after two tracks were heard together. */
    var player: ExoPlayer = createPlayer(pausesOthers = true)
        private set

    private fun createPlayer(pausesOthers: Boolean): ExoPlayer =
        ExoPlayer
            .Builder(
                context,
                ((if (pausesOthers) audioFeed else nextFeed) ?: DefaultRenderersFactory(context)).setEnableDecoderFallback(true),
            ).setTrackSelector(DefaultTrackSelector(context, trackSelectionParameters))
            .setAudioAttributes(audioAttributes(isMusic, isBook), pausesOthers)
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

    override val recovers: Boolean get() = isMusic

    // The position in a book must not get lost.
    override val playsWithoutConnection: Boolean get() = isMusic && !isBook

    override val failureMessage: String get() = findFailureMessage(isMusic, isBook)

    // The small window belongs to a visible activity.
    override val isSeen: Flow<Boolean> get() = ProcessLifecycleOwner
        .get()
        .lifecycle.currentStateFlow
        .map { it.isAtLeast(STARTED) }

    override val isInPictureInPicture = MutableStateFlow(false)
    override val isInBackground = MutableStateFlow(false)

    internal var metadata: MediaMetadata = MediaMetadata.EMPTY
        private set

    private var sessionPlayer = SessionPlayer(this)

    // The IDs of all sessions in the process have to differ, and two players can exist for a moment.
    private val mediaSession = MediaSession
        .Builder(context, sessionPlayer)
        .setId(UUID.randomUUID().toString())
        .setBitmapLoader(createArtworkLoader(context, client))
        .apply { findAppIntent(context)?.let(::setSessionActivity) }
        .apply { if (isBook) setMediaButtonPreferences(bookButtons) }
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

    /** Waits behind the current media in [player], or in [nextPlayer]. */
    private var nextSource: PlaybackSource? = null
    private var isNextOffline = false

    /** Only for a crossfade. */
    private var nextPlayer: ExoPlayer? = null
    private var fadingPlayer: ExoPlayer? = null
    private var fadeJob: Job? = null

    private val listener = PlayerListener()

    init {
        player.addListener(listener)
        isLoadingInBackground
            .onEach { isLoading ->
                val longest = when {
                    isMusic -> MAX_MUSIC_LOADING_MS
                    channelFlow.value != null -> MAX_BREAK_MS
                    else -> MAX_LOADING_MS
                }
                if (isLoading) loadingLock.acquire(longest) else loadingLock.release()
            }.launchIn(scope)
        combine(stateFlow, playWhenReadyFlow, mediaLinkIdFlow) { _, _, _ -> sessionPlayer.update() }.launchIn(scope)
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
                        awaitNextUpdate()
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
            // The system only pauses the player that has the sound.
            if (!playWhenReady) endFade()
            emitPlayWhenReady(playWhenReady)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            // Undone for sound that a receiver decodes.
            if (playbackParameters.speed != appliedSpeed) emitSpeed(playbackParameters.speed)
        }

        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            val isInterrupted = reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (isInterrupted) endFade()
            emitInterrupted(isInterrupted)
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "Playback failed: ${error.errorCodeName}", error)
            if (nextSource != null && durationFlow.value - player.currentPosition.milliseconds < MAX_NEXT_ERROR_DISTANCE) {
                // Loading it again tells what is wrong.
                prepareNext(null)
                scope.launch { emitState(PlayerHandle.State.ENDED) }
                return
            }
            // The server can have what is missing or broken on this device.
            fail(isUnplayable = error.isUnplayable || isOffline)
        }

        override fun onMediaItemTransition(
            mediaItem: MediaItem?,
            reason: Int,
        ) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) startQueuedMedia()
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
        endFade()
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
        endFade()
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
            .setAlbumTitle(nowPlaying?.album)
            .setTrackNumber(nowPlaying?.queueIndex?.plus(1))
            .setTotalTrackCount(nowPlaying?.queueSize)
            .setArtworkUri(nowPlaying?.artworkUrl?.toUri())
            .build()
        sessionPlayer.nowPlaying = nowPlaying
        val mediaItem = player.currentMediaItem ?: return
        if (mediaItem.mediaMetadata != metadata) {
            player.replaceMediaItem(player.currentMediaItemIndex, mediaItem.buildUpon().setMediaMetadata(metadata).build())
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
        beginSource(source)
        refreshRate.match(source.frameRate.takeIf { source.hasVideo })
        val mediaItem = createMediaItem(source)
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

    private fun beginSource(source: PlaybackSource) {
        this.source = source
        playsExpectedTracks = false
        hasRenderedFrame = false
    }

    private fun createMediaItem(source: PlaybackSource): MediaItem {
        // Media3 only knows one of the names for HLS.
        val mimeType = if (source.method == PlaybackMethod.DIRECT || source.isDash) source.mimeType else MimeTypes.APPLICATION_M3U8
        return MediaItem
            .Builder()
            .setUri(source.url)
            .setMimeType(mimeType)
            .setMediaMetadata(metadata)
            .build()
    }

    override val canPrepareNext: Boolean get() = isMusic

    override fun applyLoudness(loudness: Float) {
        if (fadingPlayer == null) player.volume = loudness
    }

    override suspend fun prepareNextMedia(
        source: PlaybackSource,
        crossfade: Duration,
    ): Boolean {
        nextSource = source
        val mediaItem = createMediaItem(source)
        val offlineSource = transfers?.createMediaSource(source.url, mediaItem)
        isNextOffline = offlineSource != null
        if (crossfade > ZERO) {
            nextFeed = MusicRenderers(context)
            nextPlayer = createPlayer(pausesOthers = false).apply {
                setPlaybackSpeed(appliedSpeed)
                if (offlineSource == null) setMediaItem(mediaItem) else setMediaSource(offlineSource)
                prepare()
            }
        } else if (offlineSource == null) {
            player.addMediaItem(mediaItem)
        } else {
            player.addMediaSource(offlineSource)
        }
        return true
    }

    /** The player has already gone on to it. */
    private fun startQueuedMedia() {
        val source = nextSource ?: return
        nextSource = null
        player.removeMediaItem(0)
        beginSource(source)
        isOffline = isNextOffline
        advanceToNext()
        checkTracks(player.currentTracks)
    }

    override fun startNextMedia(crossfade: Duration) {
        val source = nextSource ?: return
        val newPlayer = nextPlayer ?: return
        // It is loaded again at the end, which tells what is wrong.
        if (newPlayer.playerError != null) return prepareNext(null)
        endFade()
        nextSource = null
        audioFeed = nextFeed
        nextPlayer = null
        nextFeed = null
        val oldPlayer = player
        val oldLoudness = loudness
        oldPlayer.removeListener(listener)
        fadingPlayer = oldPlayer
        player = newPlayer
        beginSource(source)
        isOffline = isNextOffline
        advanceToNext()
        newPlayer.volume = 0f
        newPlayer.addListener(listener)
        // Only one of them may ask for the sound, or it would pause the other one.
        oldPlayer.setAudioAttributes(audioAttributes(isMusic, isBook), false)
        newPlayer.setAudioAttributes(audioAttributes(isMusic, isBook), true)
        newPlayer.playWhenReady = true
        val oldSessionPlayer = sessionPlayer
        sessionPlayer = SessionPlayer(this).apply {
            nowPlaying = oldSessionPlayer.nowPlaying
            isEnabled = oldSessionPlayer.isEnabled
        }
        mediaSession.player = sessionPlayer
        listener.onPlaybackStateChanged(newPlayer.playbackState)
        checkTracks(newPlayer.currentTracks)
        // The sound can belong to another app, which has ended it already.
        if (fadingPlayer == null) return
        fadeJob = scope.launch {
            fade(crossfade) { outgoing, incoming ->
                oldPlayer.volume = oldLoudness * outgoing
                newPlayer.volume = loudness * incoming
            }
            endFade()
        }
    }

    /** Only the current track is heard from now on. */
    private fun endFade() {
        val oldPlayer = fadingPlayer ?: return
        fadingPlayer = null
        oldPlayer.release()
        player.volume = loudness
        fadeJob?.cancel()
    }

    override fun dropNextMedia() {
        if (nextPlayer == null && nextSource != null) player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount)
        nextSource = null
        nextPlayer?.release()
        nextPlayer = null
        nextFeed = null
    }

    override fun stopMedia() {
        endFade()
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
        endFade()
        nextPlayer?.release()
        player.release()
        loadingLock.release()
    }
}
