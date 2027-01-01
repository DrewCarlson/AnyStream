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

import anystream.client.AnyStreamClient
import anystream.client.PlaybackAttempts
import anystream.client.PlaybackOrigin
import anystream.client.PlayerTracks
import anystream.client.SeekPreviews
import anystream.client.api.PlaybackFailure
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.client.automaticQuality
import anystream.client.downloads.Downloads
import anystream.client.viewingTimeHints
import anystream.models.AudioMode
import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.VideoQuality
import anystream.models.api.TvPlayback
import anystream.models.rewindAfterBreak
import anystream.presentation.music.NEXT_TRACK_LEAD
import anystream.ui.music.visualizer.AudioFeed
import anystream.ui.util.MobileData
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What the player has loaded besides the current media. */
private class PreparedMedia(
    val next: PlayerHandle.Next,
    val session: PlaybackSessionHandle,
    val attempts: PlaybackAttempts,
    val source: PlaybackSource,
    val duration: Duration,
)

@Suppress("MemberVisibilityCanBePrivate")
abstract class BasePlayerHandle(
    private val client: AnyStreamClient,
    // Must run one task at a time, it guards the current session.
    dispatcher: CoroutineDispatcher,
    /** Null when this platform can't download. */
    private val downloads: Downloads? = null,
    /** Null when this device has none. */
    private val mobileData: MobileData? = null,
) : PlayerHandle {
    internal open val audioFeed: AudioFeed? get() = null

    private val skipInterval = 10.seconds

    protected val scope = CoroutineScope(dispatcher + SupervisorJob() + CoroutineName("PlayerHandle"))

    @Volatile
    private var session: PlaybackSessionHandle? = null
    private var sessionJob: Job? = null
    private var previewsJob: Job? = null

    private var next: PlayerHandle.Next? = null

    /** Prepares [next], and starts it when it is faded in. */
    private var nextJob: Job? = null
    private var nextSession: PlaybackSessionHandle? = null

    /** Null until the player has [next]. */
    private var preparedMedia: PreparedMedia? = null

    /** Of the last session for the current media that was started. */
    private var lastToken: String? = null

    @Volatile
    private var attempts = PlaybackAttempts()

    @Volatile
    private var recovery = PlaybackRecovery()

    /** Where the user wants to start, needed as long as no session has told where that is. */
    private var requestedStart: Duration? = null

    /** The server has to stream the current media, although it is on this device. */
    private var skipsDownload = false

    private val tracks = PlayerTracks(client.stream, scope, client.playbackPreferences.subtitles.delays)

    /** What the sessions belong to, [channelFlow] follows once it is loading. */
    private var channel: TvPlayback? = null

    private val _mediaLinkIdFlow = MutableStateFlow<MediaLinkId?>(null)
    private val _channelFlow = MutableStateFlow<TvPlayback?>(null)
    private val _progressFlow = MutableStateFlow(0.seconds)
    private val _durationFlow = MutableStateFlow(0.seconds)
    private val _bufferProgressFlow = MutableStateFlow(0.seconds)
    private val _playWhenReadyFlow = MutableStateFlow(true)
    private val _isInterruptedFlow = MutableStateFlow(false)
    private val _stateFlow = MutableStateFlow(PlayerHandle.State.IDLE)
    private val _speedFlow = MutableStateFlow(1f)
    private val _errorMessageFlow = MutableStateFlow<String?>(null)
    private val _qualitiesFlow = MutableStateFlow(PlayerHandle.Qualities())
    private val _nightModeFlow = MutableStateFlow(initialNightMode())
    private val _markersFlow = MutableStateFlow(emptyList<MediaMarker>())
    private val _previewsFlow = MutableStateFlow<SeekPreviews?>(null)
    private val _userSeeks = MutableSharedFlow<Duration>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val _viewingTimeHints = MutableSharedFlow<String>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    @Volatile
    private var speedFactor = 1f

    final override val mediaLinkIdFlow: StateFlow<MediaLinkId?> = _mediaLinkIdFlow.asStateFlow()
    final override val channelFlow: StateFlow<TvPlayback?> = _channelFlow.asStateFlow()
    final override val progressFlow: StateFlow<Duration> = _progressFlow.asStateFlow()
    final override val durationFlow: StateFlow<Duration> = _durationFlow.asStateFlow()
    final override val bufferProgressFlow: StateFlow<Duration> = _bufferProgressFlow.asStateFlow()
    final override val playWhenReadyFlow: StateFlow<Boolean> = _playWhenReadyFlow.asStateFlow()
    final override val isInterruptedFlow: StateFlow<Boolean> = _isInterruptedFlow.asStateFlow()
    final override val stateFlow: StateFlow<PlayerHandle.State> = _stateFlow.asStateFlow()
    final override val speedFlow: StateFlow<Float> = _speedFlow.asStateFlow()
    final override val errorMessageFlow: StateFlow<String?> = _errorMessageFlow.asStateFlow()

    @Volatile
    final override var failure = PlaybackFailure.MEDIA
        private set

    final override val progressPercentFlow: StateFlow<Float> =
        combine(progressFlow, durationFlow) { progress, duration ->
            if (progress == ZERO || duration == ZERO) {
                0f
            } else {
                (progress / duration).toFloat()
            }
        }.stateIn(scope, SharingStarted.Eagerly, 0f)

    final override val bufferProgressPercentFlow: StateFlow<Float> =
        combine(bufferProgressFlow, durationFlow) { progress, duration ->
            if (progress == ZERO || duration == ZERO) {
                0f
            } else {
                (progress / duration).toFloat()
            }
        }.stateIn(scope, SharingStarted.Eagerly, 0f)

    final override val qualitiesFlow: StateFlow<PlayerHandle.Qualities> = _qualitiesFlow.asStateFlow()
    final override val nightModeFlow: StateFlow<Boolean?> = _nightModeFlow.asStateFlow()
    final override val markersFlow: StateFlow<List<MediaMarker>> = _markersFlow.asStateFlow()
    final override val previewsFlow: StateFlow<SeekPreviews?> = _previewsFlow.asStateFlow()

    final override val tracksFlow: StateFlow<PlayerTracks.State> = tracks.state

    private val canAdvanceFlow: Flow<Boolean> =
        combine(playWhenReadyFlow, isInterruptedFlow) { playWhenReady, isInterrupted -> playWhenReady && !isInterrupted }

    /**
     * Whether the picture is shown by another device, where nothing can be drawn over it. Keeps its last value
     * between two sources, as the next one is chosen for it.
     */
    protected val isOnOtherDevice = MutableStateFlow(false)

    /** Whether the player shows the subtitles itself, so they must not be drawn too. */
    protected val showsSubtitles = MutableStateFlow(false)

    final override val cuesFlow: StateFlow<List<SubtitleCue>> =
        tracks
            .visibleCues(
                positions = progressFlow,
                isAdvancing = combine(canAdvanceFlow, stateFlow) { canAdvance, state -> canAdvance && state == PlayerHandle.State.READY },
                speeds = speedFlow,
            ).combine(showsSubtitles) { cues, areShown -> if (areShown) emptyList() else cues }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val canSkipBackward: StateFlow<Boolean> =
        _progressFlow
            .map { it > ZERO }
            .stateIn(scope, SharingStarted.Eagerly, false)

    override val canSkipForward: StateFlow<Boolean> =
        combine(_durationFlow, _progressFlow) { duration, progress -> duration - progress }
            .map { remaining -> remaining >= skipInterval }
            .stateIn(scope, SharingStarted.Eagerly, false)

    /** For sound without a screen, where nobody may be there to try it again. */
    protected open val recovers: Boolean get() = false

    /** Plays what it has loaded before it tries again. The server doesn't learn the position until then. */
    protected open val playsWithoutConnection: Boolean get() = false

    protected open val failureMessage: String get() = PLAYBACK_FAILED

    /** Whether somebody looks at what this player reports, for [awaitNextUpdate]. */
    protected open val isSeen: Flow<Boolean> = flowOf(true)

    private val updateInterval: StateFlow<Duration> by lazy {
        combine(canAdvanceFlow, isSeen) { canAdvance, isSeen -> findUpdateInterval(canAdvance, isSeen) }
            .stateIn(scope, SharingStarted.Eagerly, PLAYER_STATE_UPDATE_INTERVAL.milliseconds)
    }

    private val updateRequests = Channel<Unit>(Channel.CONFLATED)

    /** Ends [awaitNextUpdate]. */
    protected fun requestUpdate() {
        updateRequests.trySend(Unit)
    }

    /** Has to be called between two reports of the position. Returns at once when more or fewer of them are needed. */
    protected suspend fun awaitNextUpdate() {
        val interval = updateInterval.value
        withTimeoutOrNull(interval) {
            merge(updateInterval.filter { it != interval }, updateRequests.receiveAsFlow()).first()
        }
    }

    /** What this player can play, called on a background thread and it must not throw. */
    protected abstract suspend fun capabilities(): ClientCapabilities

    /** What a stream should need at most when it starts, as far as earlier streams have shown it. In bits per second. */
    protected open fun findBandwidth(): Int? = null

    /**
     * Prepare [source] at [startPosition], returning once the player is positioned.
     * It starts playing only if that is wanted by [playWhenReadyFlow].
     */
    protected abstract suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    )

    /** Has to be kept for sources that are opened later, which start with [appliedSpeed]. */
    protected abstract fun applySpeed(speed: Float)

    /** Stop playing and drop the current media, the player must stay usable. */
    protected abstract fun stopMedia()

    /** Only known for music, 1 plays it as it is. */
    protected var loudness = 1f
        private set

    protected open fun applyLoudness(loudness: Float) = Unit

    /** Whether [prepareNextMedia] and the functions after it are implemented. */
    protected open val canPrepareNext: Boolean get() = false

    /**
     * Load [source] while the current media still plays. Without a [crossfade] the player then starts it by itself at
     * the end, and has to call [advanceToNext]. Otherwise it waits for [startNextMedia].
     *
     * @return false when it isn't possible.
     */
    protected open suspend fun prepareNextMedia(
        source: PlaybackSource,
        crossfade: Duration,
    ): Boolean = false

    /** Play what was prepared while the current media fades out, and call [advanceToNext]. */
    protected open fun startNextMedia(crossfade: Duration) = Unit

    /** Forget what was prepared, if there is anything. */
    protected open fun dropNextMedia() = Unit

    final override fun loadMediaLink(
        mediaLinkId: MediaLinkId,
        startAt: Duration?,
    ) {
        scope.launch {
            if (mediaLinkId != _mediaLinkIdFlow.value) load(mediaLinkId, startAt, channel = null)
        }
    }

    final override fun loadChannel(playback: TvPlayback) {
        val mediaLinkId = playback.file ?: return
        scope.launch {
            if (playback != _channelFlow.value) load(mediaLinkId, playback.position.milliseconds, playback)
        }
    }

    private fun load(
        mediaLinkId: MediaLinkId,
        startAt: Duration?,
        channel: TvPlayback?,
    ) {
        endSession()
        next = null
        forgetMedia()
        this.channel = channel
        attempts = PlaybackAttempts()
        requestedStart = startAt
        emitDuration(ZERO)
        emitPlayWhenReady(true)
        startSession(mediaLinkId, resumeAt = startAt)
        _mediaLinkIdFlow.value = mediaLinkId
        _channelFlow.value = channel
    }

    private fun forgetMedia() {
        lastToken = null
        recovery = PlaybackRecovery()
        requestedStart = null
        skipsDownload = false
        tracks.reset()
        _qualitiesFlow.value = PlayerHandle.Qualities()
        _nightModeFlow.value = initialNightMode()
        _markersFlow.value = emptyList()
        previewsJob?.cancel()
        _previewsFlow.value = null
    }

    final override fun setLoudness(loudness: Float) {
        scope.launch {
            this@BasePlayerHandle.loudness = loudness
            applyLoudness(loudness)
        }
    }

    final override fun prepareNext(next: PlayerHandle.Next?) {
        scope.launch {
            if (next == this@BasePlayerHandle.next) return@launch
            dropNext()
            this@BasePlayerHandle.next = next
            scheduleNext()
        }
    }

    /** The server only has to convert two tracks for a short time, and the user can still choose another one. */
    private fun scheduleNext() {
        val next = next?.takeIf { canPrepareNext } ?: return
        nextJob = scope.launch {
            combine(stateFlow, progressFlow, durationFlow) { state, progress, duration ->
                state == PlayerHandle.State.READY && duration > ZERO && duration - progress <= NEXT_TRACK_LEAD + next.crossfade
            }.first { it }
            val token = tracks.token ?: return@launch
            val attempts = PlaybackAttempts()
            val newSession = createSession(next.mediaLinkId, attempts, choice = null, follows = token)
            nextSession = newSession
            launch {
                newSession.failure.filterNotNull().first()
                dropNext()
            }
            try {
                val state = newSession.initialPlaybackState.await()
                val source = newSession.source.await()
                attempts.begin(source, ZERO)
                if (!prepareNextMedia(source, next.crossfade)) return@launch dropNext()
                preparedMedia = PreparedMedia(next, newSession, attempts, source, state.runtime)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                println("[player] failed to prepare the next media: $e")
                return@launch dropNext()
            }
            if (next.crossfade > ZERO) startNextMedia(awaitCrossfade(next.crossfade))
        }
    }

    /** Returns the remaining time once it isn't longer than [crossfade], a seek can make it shorter. */
    private suspend fun awaitCrossfade(crossfade: Duration): Duration {
        while (true) {
            combine(canAdvanceFlow, stateFlow) { canAdvance, state -> canAdvance && state == PlayerHandle.State.READY }.first { it }
            val remaining = durationFlow.value - position
            if (remaining <= crossfade) return remaining.coerceAtLeast(ZERO)
            delay((remaining - crossfade).coerceAtMost(HIDDEN_UPDATE_INTERVAL))
        }
    }

    private fun dropNext() {
        val wasRequested = nextSession != null
        nextSession?.close()
        nextSession = null
        preparedMedia = null
        if (wasRequested) dropNextMedia()
        nextJob?.cancel()
    }

    /** Has to be called when the player has started what it prepared, it is the current media from then on. */
    protected fun advanceToNext() {
        val prepared = preparedMedia ?: return
        nextJob?.cancel()
        nextSession = null
        preparedMedia = null
        next = null
        sessionJob?.cancel()
        session?.close()
        tracks.end()
        forgetMedia()
        loudness = prepared.next.loudness
        applyLoudness(loudness)
        attempts = prepared.attempts
        session = prepared.session
        emitDuration(prepared.duration)
        emitProgress(ZERO)
        emitBufferProgress(ZERO)
        val mediaLinkId = prepared.next.mediaLinkId
        _mediaLinkIdFlow.value = mediaLinkId
        sessionJob = scope.launch {
            launch { failWith(prepared.session) }
            showSource(prepared.source, prepared.session.origin)
            watchSource(mediaLinkId, prepared.session, prepared.source, streamsSubtitles = false)
            reportPosition(prepared.session)
        }
    }

    final override fun retry() {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            emitPlayWhenReady(true)
            // The connection can be gone.
            skipsDownload = false
            recovery = PlaybackRecovery()
            restartSession(mediaLinkId, PlaybackAttempts())
        }
    }

    final override fun selectAudioTrack(index: Int) {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            if (!tracks.chooseAudio(index)) return@launch
            restartSession(mediaLinkId, attempts.forNewAudio())
        }
    }

    final override fun selectSubtitleTrack(id: String?) {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            if (tracks.chooseSubtitles(id)) restartSession(mediaLinkId, attempts.forNewVideo())
        }
    }

    final override val sessionToken: String? get() = tracks.token

    final override fun addSubtitleTrack(
        track: SubtitleTrack,
        token: String?,
    ) {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            if (tracks.addSubtitles(track, token)) restartSession(mediaLinkId, attempts.forNewVideo())
        }
    }

    final override fun delaySubtitles(delay: Duration) {
        scope.launch { tracks.delaySubtitles(delay) }
    }

    override val audioDelayFlow: StateFlow<Duration?> = MutableStateFlow(null)

    override fun delayAudio(delay: Duration) = Unit

    final override fun setSpeed(speed: Float) {
        emitSpeed(speed)
        applySpeed(appliedSpeed)
    }

    protected val appliedSpeed: Float get() = speedFlow.value * speedFactor

    final override fun adjustSpeed(factor: Float) {
        speedFactor = factor
        applySpeed(appliedSpeed)
    }

    final override val viewingTimeHints: Flow<String> = _viewingTimeHints.asSharedFlow()

    final override val userSeeks: Flow<Duration> = _userSeeks.asSharedFlow()

    override val isReady: Boolean get() = super.isReady && !isInterruptedFlow.value

    override val isInPictureInPicture: StateFlow<Boolean> = MutableStateFlow(false)

    override val isInBackground: StateFlow<Boolean> = MutableStateFlow(false)

    /** Nothing is heard then, so the system would suspend the app before the next video starts. */
    internal val isLoadingInBackground: Flow<Boolean>
        get() = combine(isInBackground, playWhenReadyFlow, stateFlow) { isInBackground, playWhenReady, state ->
            isInBackground && playWhenReady && (state == PlayerHandle.State.BUFFERING || state == PlayerHandle.State.ENDED)
        }.distinctUntilChanged()

    override fun setNowPlaying(nowPlaying: PlayerHandle.NowPlaying?) = Unit

    final override fun selectQuality(quality: VideoQuality?) {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            val qualities = _qualitiesFlow.value
            if (quality == qualities.selected && qualities.automatic?.isOn != true) return@launch
            client.playbackPreferences.isQualityAutomatic = false
            qualities.run { client.playbackPreferences.chooseQuality(quality, options, limits, isOnMobileData) }
            _qualitiesFlow.value =
                qualities.copy(selected = quality, automatic = qualities.automatic?.copy(isOn = false, ceiling = quality))
            restartSession(mediaLinkId, attempts.forNewVideo())
        }
    }

    final override fun selectAutomaticQuality() {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            val automatic = _qualitiesFlow.value.automatic?.takeUnless { it.isOn } ?: return@launch
            client.playbackPreferences.isQualityAutomatic = true
            _qualitiesFlow.update { it.copy(automatic = automatic.copy(isOn = true)) }
            restartSession(mediaLinkId, attempts.forNewVideo())
        }
    }

    final override fun setNightMode(isOn: Boolean) {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            if (isOn == _nightModeFlow.value) return@launch
            client.playbackPreferences.isNightModeOn = isOn
            _nightModeFlow.value = isOn
            restartSession(mediaLinkId, attempts.forNewVideo())
        }
    }

    /** A session keeps its quality when this changes, the next one uses the other. */
    private val isOnMobileData: Boolean get() = mobileData?.isActive() == true

    /** It can be turned off before the server has told what is possible, as starting can fail because of it. */
    private fun initialNightMode(): Boolean? = true.takeIf { client.playbackPreferences.isNightModeOn }

    /** Continue the current media at the same position. */
    private fun restartSession(
        mediaLinkId: MediaLinkId,
        newAttempts: PlaybackAttempts,
    ) {
        // Until the duration is known, no session has told where to start.
        val resumeAt = progressFlow.value.takeIf { durationFlow.value > ZERO } ?: requestedStart
        endSession()
        attempts = newAttempts
        startSession(mediaLinkId, resumeAt)
    }

    /** Has to be called when the player lost what it had loaded. It continues at the same position, or stays paused there. */
    protected fun reload() {
        scope.launch {
            val mediaLinkId = _mediaLinkIdFlow.value ?: return@launch
            when (stateFlow.value) {
                PlayerHandle.State.BUFFERING, PlayerHandle.State.READY -> {
                    restartSession(mediaLinkId, PlaybackAttempts())
                }

                // It must not start again by itself.
                PlayerHandle.State.ENDED -> {
                    emitPlayWhenReady(false)
                    restartSession(mediaLinkId, PlaybackAttempts())
                }

                PlayerHandle.State.IDLE, PlayerHandle.State.ERROR -> {}
            }
        }
    }

    private fun startSession(
        mediaLinkId: MediaLinkId,
        resumeAt: Duration?,
    ) {
        _errorMessageFlow.value = WAITING_FOR_CONNECTION.takeIf { recovery.isWaiting }
        _stateFlow.value = PlayerHandle.State.BUFFERING
        emitProgress(resumeAt ?: ZERO)
        emitBufferProgress(ZERO)

        val streamsSubtitles = isOnOtherDevice.value
        val newSession = createSession(
            mediaLinkId = mediaLinkId,
            attempts = attempts,
            choice = tracks.choice,
            replaces = lastToken,
            streamsSubtitles = streamsSubtitles,
            skipsDownload = skipsDownload,
            startPosition = resumeAt,
        )
        session = newSession
        sessionJob = scope.launch {
            launch { failWith(newSession) }
            launch { newSession.viewingMinutesLeft.viewingTimeHints().collect(_viewingTimeHints) }
            try {
                val state = newSession.initialPlaybackState.await()
                val startPosition = when {
                    resumeAt != null -> resumeAt

                    // The others are at the same position.
                    client.together.group.value != null -> state.position

                    else -> rewindAfterBreak(state.position, state.updatedAt, Clock.System.now())
                }
                recovery.onConnected()
                _errorMessageFlow.value = null
                emitDuration(state.runtime)
                emitProgress(startPosition)
                val source = newSession.source.await()
                showSource(source, newSession.origin)
                if (!attempts.begin(source, startPosition)) return@launch fail(failureMessage)
                watchSource(mediaLinkId, newSession, source, streamsSubtitles)
                openMedia(source, startPosition)
            } catch (e: CancellationException) {
                throw e
            } catch (_: PlaybackSessionException) {
                // Reported by the failure flow
                return@launch
            } catch (e: Throwable) {
                println("[player] failed to open media: $e")
                fail(failureMessage)
                return@launch
            }
            reportPosition(newSession)
        }
        scheduleNext()
    }

    private fun createSession(
        mediaLinkId: MediaLinkId,
        attempts: PlaybackAttempts,
        choice: TrackChoice?,
        replaces: String? = null,
        follows: String? = null,
        streamsSubtitles: Boolean = false,
        skipsDownload: Boolean = false,
        startPosition: Duration? = null,
    ): PlaybackSessionHandle {
        // The server can convert a file that couldn't be played.
        val offlineSession = downloads
            ?.takeIf { channel == null && attempts.failedMethod == null && !skipsDownload }
            ?.playbackSession(scope, mediaLinkId, choice)
        return offlineSession ?: client.stream.playbackSession(
            scope = scope,
            mediaLinkId = mediaLinkId,
            capabilities = ::capabilities,
            replaces = replaces,
            failedMethod = attempts.failedMethod,
            streamFormat = attempts.streamFormat,
            tracks = choice,
            quality = client.playbackPreferences.qualityFor(isOnMobileData),
            audioMode = AudioMode.NIGHT.takeIf { client.playbackPreferences.isNightModeOn },
            streamsSubtitles = streamsSubtitles,
            adaptsQuality = client.playbackPreferences.isQualityAutomatic,
            bandwidth = findBandwidth(),
            follows = follows,
            startPosition = startPosition,
            channelId = channel?.channel?.id,
            airingStart = channel?.airing?.start,
        )
    }

    private suspend fun failWith(session: PlaybackSessionHandle) {
        val failure = session.failure.filterNotNull().first()
        if (playsWithoutConnection && failure.kind == PlaybackFailure.CONNECTION) stateFlow.first { it == PlayerHandle.State.BUFFERING }
        endAttempt(failure.message, isUnplayable = false, failure = failure.kind)
    }

    private fun showSource(
        source: PlaybackSource,
        origin: PlaybackOrigin,
    ) {
        _qualitiesFlow.value = PlayerHandle.Qualities(
            options = source.qualities,
            selected = source.quality,
            original = source.originalQuality,
            limits = source.limits,
            automatic = source.automaticQuality,
        )
        _nightModeFlow.value = source.isNightModeOn
        _markersFlow.value = source.markers
        source.previewsUrl?.let { showPreviews(it, origin) }
    }

    /** Continue with another session when [source] can't be used any longer. */
    private fun CoroutineScope.watchSource(
        mediaLinkId: MediaLinkId,
        session: PlaybackSessionHandle,
        source: PlaybackSource,
        streamsSubtitles: Boolean,
    ) {
        // The server is the origin of everything else.
        val isDownload = session.origin !== client.stream
        tracks.begin(mediaLinkId, session.token, source, session.origin) { progressFlow.value }
        launch {
            // At the end nothing plays until the user starts it again.
            attempts.awaitStartTimeout(
                combine(canAdvanceFlow, stateFlow) { canAdvance, state -> canAdvance && state != PlayerHandle.State.ENDED },
            )
            endAttempt(isUnplayable = true, isTimeout = true)
        }
        launch {
            // Older servers and some videos can't have it in the stream.
            val missing = source.subtitleTrack.takeIf { streamsSubtitles && !isDownload }
            // Those that are added later aren't part of the stream.
            val streamed = source.subtitleTracks.takeIf { source.method != PlaybackMethod.DIRECT }.orEmpty()
            awaitStreamedSubtitle(except = streamed.map { it.id } + listOfNotNull(missing))
            if (isDownload) {
                // Only the server can put them into the stream.
                if (!session.origin.isReachable(source)) return@launch
                skipsDownload = true
            }
            restartSession(mediaLinkId, attempts.forNewVideo())
        }
    }

    private suspend fun CoroutineScope.reportPosition(session: PlaybackSessionHandle) {
        launch { canAdvanceFlow.collect { session.updatePaused(!it) } }
        progressFlow.collect(session::updatePosition)
    }

    /** Returns when another device has to show a text subtitle that isn't one of [except]. */
    private suspend fun awaitStreamedSubtitle(except: List<String>) {
        combine(isOnOtherDevice, tracksFlow) { isOnOtherDevice, tracks ->
            isOnOtherDevice && tracks.subtitles.any { it.id == tracks.subtitleTrack && it.id !in except && it.url != null }
        }.first { it }
    }

    /** They are the same in every session of the current media, which plays without them, too. */
    private fun showPreviews(
        url: String,
        origin: PlaybackOrigin,
    ) {
        if (_previewsFlow.value != null) return
        previewsJob?.cancel()
        previewsJob = scope.launch {
            // Until then the video needs the connection for itself.
            merge<Any>(stateFlow.filter { it == PlayerHandle.State.READY }, _userSeeks).first()
            _previewsFlow.value = origin.getPreviews(url)
        }
    }

    private fun endSession() {
        dropNext()
        sessionJob?.cancel()
        session?.close()
        lastToken = session?.token ?: lastToken
        session = null
        tracks.end()
        stopMedia()
    }

    /**
     * Has to be called for every opened source once a frame was shown and the expected tracks play,
     * original files are given up without it. Can be called more than once and from any thread.
     */
    protected fun confirmPlayback() {
        attempts.confirm()
        recovery.onPlaying()
    }

    /** Has to be called when the user is back after playback was confirmed in the background without a picture. */
    protected fun checkPlaybackAgain() = attempts.checkAgain(progressFlow.value)

    /**
     * End playback and show [message] until the user retries or closes the player.
     * Without a message the server gets a moment to report why the stream ended.
     *
     * @param isUnplayable the player can't handle the format, so another method is tried before
     * showing an error. Not for network problems.
     */
    protected fun fail(
        message: String? = null,
        isUnplayable: Boolean = false,
    ) = endAttempt(message, isUnplayable)

    private fun endAttempt(
        message: String? = null,
        isUnplayable: Boolean,
        isTimeout: Boolean = false,
        failure: PlaybackFailure = PlaybackFailure.MEDIA,
    ) {
        val failedSession = session ?: return
        // Player callbacks may not call back into the player.
        scope.launch {
            if (isUnplayable && !isTimeout && session === failedSession) emitState(PlayerHandle.State.BUFFERING)
            val source = attempts.source?.takeIf { message == null && isUnplayable && attempts.hasNext }
            val isReachable = source != null && failedSession.origin.isReachable(source)
            // Nothing is wrong on the server when it still delivers an original file.
            val isIntact = isReachable && source.method == PlaybackMethod.DIRECT
            val sessionFailure = if (message != null || isIntact) null else failedSession.awaitFailure()
            val reason = message ?: sessionFailure?.message
            val canContinue = isReachable && reason == null
            val kind = sessionFailure?.kind ?: if (reason == null && !isUnplayable) failedSession.findFailure() else failure
            if (session !== failedSession) return@launch
            // It started after all while the server was asked.
            if (isTimeout && attempts.isConfirmed) return@launch
            val resumeAt = if (canContinue) attempts.next(progressFlow.value) else null
            val mediaLinkId = _mediaLinkIdFlow.value
            if (resumeAt != null && mediaLinkId != null) {
                endSession()
                startSession(mediaLinkId, resumeAt)
            } else {
                val delay = if (recovers && playWhenReadyFlow.value) recovery.next(kind, progressFlow.value) else null
                if (delay != null && mediaLinkId != null) return@launch tryAgain(mediaLinkId, delay)
                this@BasePlayerHandle.failure = kind
                _errorMessageFlow.value = reason ?: failureMessage
                _stateFlow.value = PlayerHandle.State.ERROR
                tracks.fail()
                endSession()
            }
        }
    }

    /** The session doesn't always notice that the connection is lost. */
    private suspend fun PlaybackSessionHandle.findFailure(): PlaybackFailure {
        val source = attempts.source?.takeIf { recovers && origin === client.stream } ?: return PlaybackFailure.MEDIA
        return if (client.stream.isConnected(source)) PlaybackFailure.MEDIA else PlaybackFailure.CONNECTION
    }

    private fun tryAgain(
        mediaLinkId: MediaLinkId,
        delay: Duration,
    ) {
        endSession()
        if (recovery.isWaiting) _errorMessageFlow.value = WAITING_FOR_CONNECTION
        _stateFlow.value = PlayerHandle.State.BUFFERING
        sessionJob = scope.launch {
            delay(delay)
            restartSession(mediaLinkId, PlaybackAttempts())
        }
    }

    override fun seekToPercent(percent: Float) {
        val duration = durationFlow.value
        if (duration <= ZERO) return
        val durationMs = duration.inWholeMilliseconds
        val target = (durationMs * percent).toDouble().milliseconds
        seekByUser(target.coerceIn(ZERO, duration))
    }

    override fun seekByUser(position: Duration) {
        attempts.seekTo(position)
        if (requestedStart != null) requestedStart = position
        seekTo(position)
        _userSeeks.tryEmit(position)
    }

    override fun skipBackward() {
        if (canSkipBackward.value) {
            skip(-skipInterval)
        }
    }

    override fun skipForward() {
        if (canSkipForward.value) {
            skip(skipInterval)
        }
    }

    private fun skip(time: Duration) {
        val target = (progressFlow.value + time).coerceAtLeast(ZERO)
        attempts.seekTo(target)
        skipTime(time)
        // The player can still tell the old position.
        _userSeeks.tryEmit(target)
    }

    protected fun emitProgress(progress: Duration) {
        _progressFlow.update { progress }
    }

    protected fun emitDuration(duration: Duration) {
        _durationFlow.update { duration }
    }

    protected fun emitBufferProgress(bufferProgress: Duration) {
        _bufferProgressFlow.update { bufferProgress }
    }

    protected fun emitState(state: PlayerHandle.State) {
        // Stopping a failed player reports idle, keep showing the error.
        _stateFlow.update { if (it == PlayerHandle.State.ERROR) it else state }
    }

    protected fun emitPlayWhenReady(playWhenReady: Boolean) {
        _playWhenReadyFlow.update { playWhenReady }
    }

    /** The size of the picture, which changes during a stream with automatic quality. */
    protected fun emitVideoSize(
        width: Int,
        height: Int,
    ) {
        _qualitiesFlow.update { it.copy(automatic = it.automatic?.showing(width, height)) }
    }

    protected fun emitSpeed(speed: Float) {
        _speedFlow.update { speed }
    }

    protected fun emitInterrupted(isInterrupted: Boolean) {
        _isInterruptedFlow.update { isInterrupted }
    }

    override fun dispose() {
        scope.cancel()
    }
}
