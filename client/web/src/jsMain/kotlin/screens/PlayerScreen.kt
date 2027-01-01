/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.PlaybackAttempts
import anystream.client.PlayerTracks
import anystream.client.SeekPreviews
import anystream.client.SkipMode
import anystream.client.api.ChannelStep
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.client.together.connectPlayer
import anystream.components.LocalToaster
import anystream.components.ProblemDialog
import anystream.components.SubtitleFinder
import anystream.components.ToastStack
import anystream.components.activity.BiIcon
import anystream.components.together.GroupMessages
import anystream.components.together.PlayOffer
import anystream.components.together.PlayerTogetherPanel
import anystream.libs.*
import anystream.models.AudioMode
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import anystream.models.MediaMarkerType
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.UserListId
import anystream.models.api.TvPlayback
import anystream.models.api.toPlayedItem
import anystream.models.findCreditsStart
import anystream.models.rewindAfterBreak
import anystream.playFromPlaylist
import anystream.playerMediaLinkId
import anystream.playerPlaylist
import anystream.playerStartOver
import anystream.presentation.media.MediaCardModel
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.presentation.player.SkipOffer
import anystream.presentation.player.SleepTime
import anystream.presentation.player.SleepTimer
import anystream.presentation.player.StillWatching
import anystream.presentation.player.UpNextOffer
import anystream.presentation.player.delayLabel
import anystream.presentation.player.findAdjacentEpisodes
import anystream.presentation.player.findAdjacentTitles
import anystream.presentation.player.findContinueWatching
import anystream.presentation.player.skipLabel
import anystream.presentation.player.skipTarget
import anystream.presentation.player.skippedLabel
import anystream.presentation.player.upNextCards
import anystream.presentation.problem.ProblemTarget
import anystream.presentation.problem.produceProblemForm
import anystream.presentation.subtitles.produceSubtitleFinder
import anystream.tuneChannel
import anystream.util.BrowserMediaSession
import anystream.util.BrowserTitle
import anystream.util.GoogleCast
import anystream.util.PlaybackCheck
import anystream.util.PlayerSeeker
import anystream.util.PlayerShortcut
import anystream.util.SEEK_STEP
import anystream.util.adaptiveStreamOptions
import anystream.util.copyText
import anystream.util.findStreamBandwidth
import anystream.util.loadFrom
import anystream.util.measureBandwidth
import anystream.util.momentLink
import anystream.util.moveTo
import anystream.util.playerShortcut
import anystream.util.rememberBandwidth
import anystream.util.toKeyTarget
import anystream.util.videoJsCapabilities
import js.objects.unsafeJso
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.cursor
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.Node
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.get
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private const val CONTROL_HIDE_DELAY = 2_750L

private const val PLAYBACK_FAILED = "Couldn't play this video"

private const val LARGE_PLAYER = "Large player"

private val HINT_TIME = 1.5.seconds

private val POINTER_EVENTS = listOf("pointerdown", "pointermove", "pointerup")

/** A page in the background starts the next program only when the user is back. After more than this, what is live is on then. */
private val MAX_START_DELAY = 30.seconds

internal const val ERROR_DECODE = 3

/** Also reported when the url can't be loaded, so this only counts as unplayable if the server still delivers it. */
internal const val ERROR_NOT_SUPPORTED = 4

/** True when the browser doesn't tell. */
private fun HTMLVideoElement.hasSound(): Boolean {
    val element = asDynamic()
    return when {
        element.webkitAudioDecodedByteCount != null -> element.webkitAudioDecodedByteCount > 0
        element.mozHasAudio != null -> element.mozHasAudio
        element.audioTracks != null -> element.audioTracks.length > 0
        else -> true
    }.unsafeCast<Boolean>()
}

/** Loading another source goes back to the default speed. */
internal fun HTMLVideoElement.setSpeed(speed: Float) {
    defaultPlaybackRate = speed.toDouble()
    playbackRate = speed.toDouble()
}

/** Calls [onFrame] once a frame is shown. Older browsers only tell if there is a picture. */
private fun HTMLVideoElement.awaitFrame(onFrame: () -> Unit) {
    val element = asDynamic()
    when {
        element.requestVideoFrameCallback != null -> element.requestVideoFrameCallback(onFrame)
        videoWidth > 0 -> onFrame()
    }
}

@Composable
fun PlayerScreen(mediaLinkId: MediaLinkId) {
    // Playing the same file from somewhere else doesn't belong to the playlist.
    val playlistId = playerPlaylist
        .collectAsState()
        .value
        ?.takeIf { it.mediaLinkId == mediaLinkId }
        ?.playlistId
    LaunchedEffect(mediaLinkId) {
        playerPlaylist.update { it?.takeIf { played -> played.mediaLinkId == mediaLinkId } }
    }
    DisposableEffect(Unit) { onDispose { playerPlaylist.value = null } }
    // The next episode stays small, everything else opens large.
    var miniMediaLinkId by remember { mutableStateOf<MediaLinkId?>(null) }
    val isInMiniMode = miniMediaLinkId == mediaLinkId
    LaunchedEffect(mediaLinkId) {
        // Otherwise coming back to it with the previous or next episode would make the player small.
        if (miniMediaLinkId != mediaLinkId) miniMediaLinkId = null
    }
    // Kept for the next episode, but not for something else.
    var speed by remember { mutableStateOf(1f) }
    var speedMediaLinkId by remember { mutableStateOf(mediaLinkId) }
    LaunchedEffect(mediaLinkId) {
        if (speedMediaLinkId == mediaLinkId) return@LaunchedEffect
        speedMediaLinkId = mediaLinkId
        speed = 1f
    }
    // After the sleep timer nothing plays until the user wants it.
    val isAsleep = remember { mutableStateOf(false) }
    val timerScope = rememberCoroutineScope()
    val together = LocalAnyStreamClient.current.together
    val sleepTimer = remember {
        SleepTimer(timerScope) {
            // The others are still awake.
            together.leaveGroup()
            isAsleep.value = true
        }
    }
    val playbackPreferences = LocalAnyStreamClient.current.playbackPreferences
    val stillWatching = remember { StillWatching(isOn = { playbackPreferences.asksIfStillWatching }) }
    WatchInput(stillWatching)
    LaunchedEffect(Unit) { if (playbackPreferences.usesGoogleCast) GoogleCast.turnOn() }
    val connectedPlayer = remember { WebConnectedPlayer(onStop = { playerMediaLinkId.value = null }) }
    LaunchedEffect(Unit) { together.connectPlayer(connectedPlayer) }
    val startOver = playerStartOver.collectAsState().value?.takeIf { it.mediaLinkId == mediaLinkId }
    DisposableEffect(mediaLinkId) {
        onDispose { playerStartOver.update { it?.takeIf { request -> request.mediaLinkId != mediaLinkId } } }
    }
    LaunchedEffect(mediaLinkId, startOver) { isAsleep.value = false }
    // Outside of the attempts, because one that fails must not take what the user has written.
    var problem by remember { mutableStateOf<ProblemTarget?>(null) }
    produceProblemForm(LocalAnyStreamClient.current, problem, onDismiss = { problem = null })?.let { ProblemDialog(it) }
    // Kept for all episodes and attempts, because the browser leaves fullscreen when the element is removed.
    PlayerContainer(isInMiniMode) { container, isFullscreen, setFullscreen ->
        val isInGroup = together.group.collectAsState().value != null
        val live = startOver?.airing
        live?.channel?.takeIf { it.watermark && !isInMiniMode }?.let { ChannelLogo(it) }
        val startsLater = startOver != null && startOver.position > ZERO
        val blocked = live != null || isInMiniMode || isInGroup || startsLater
        val cinema = rememberCinema(mediaLinkId, startOver, isBlocked = blocked)
        if (!cinema.isOver) {
            CinemaPlayer(cinema, isAsleep, container, isFullscreen, setFullscreen, onClose = { playerMediaLinkId.value = null })
            return@PlayerContainer
        }
        key(mediaLinkId, startOver) {
            var attempt by remember { mutableStateOf(0) }
            var resumePosition by remember { mutableStateOf(startOver?.position) }
            var lastToken by remember { mutableStateOf<String?>(null) }
            var attempts by remember { mutableStateOf(PlaybackAttempts()) }
            var playWhenReady by remember { mutableStateOf(true) }
            val client = LocalAnyStreamClient.current
            val scope = rememberCoroutineScope()
            val tracks = remember { PlayerTracks(client.stream, scope, client.playbackPreferences.subtitles.delays) }
            var quality by remember { mutableStateOf(QualityState()) }
            // It can be turned off before the server has told what is possible, as starting can fail because of it.
            var isNightModeOn by remember { mutableStateOf(true.takeIf { client.playbackPreferences.isNightModeOn }) }
            val restart = { position: Duration?, token: String? ->
                resumePosition = position ?: resumePosition
                lastToken = token ?: lastToken
                attempt += 1
            }
            // What follows on a channel is up to its schedule.
            val upNextOffer = remember { UpNextOffer().also { it.isBonusFile = live != null } }
            val skipOffer = remember { SkipOffer() }
            val lastSubtitles = remember { mutableStateOf<String?>(null) }
            val playEpisode = { episode: PlayNext ->
                if (isInMiniMode) miniMediaLinkId = episode.mediaLinkId
                speedMediaLinkId = episode.mediaLinkId
                if (playlistId == null) {
                    playerMediaLinkId.value = episode.mediaLinkId
                } else {
                    playFromPlaylist(episode.mediaLinkId, playlistId)
                }
            }
            val tune: (TvPlayback, Boolean) -> Unit = { playback, isAutomatic ->
                val next = playback.file
                // The answer can come when something else was opened.
                val isCurrent = playerMediaLinkId.value == mediaLinkId && playerStartOver.value === startOver
                if (next != null && isCurrent) {
                    if (miniMediaLinkId == mediaLinkId) miniMediaLinkId = next
                    speedMediaLinkId = next
                    if (isAutomatic) stillWatching.onAutomaticStart()
                    tuneChannel(together, playback)
                }
            }
            LaunchedEffect(Unit) {
                if (live == null || client.liveTv.now() - live.now <= MAX_START_DELAY.inWholeMilliseconds) return@LaunchedEffect
                client.liveTv.live(live.channel.id).collect { if (it is ChannelStep.Play) tune(it.playback, false) }
            }
            // Every attempt gets a new session and video element.
            key(attempt) {
                // Connecting and disconnecting start another attempt, once the position is known.
                val isCasting = remember { GoogleCast.isConnected }
                if (isCasting) {
                    CastPlayer(
                        mediaLinkId = mediaLinkId,
                        live = live,
                        onTune = tune,
                        playlistId = playlistId,
                        resumePosition = resumePosition,
                        replaces = lastToken,
                        isInMiniMode = isInMiniMode,
                        onMiniModeChange = { miniMediaLinkId = mediaLinkId.takeIf { _ -> it } },
                        tracks = tracks,
                        playWhenReady = playWhenReady && !isAsleep.value,
                        sleepTimer = sleepTimer,
                        isAsleep = isAsleep,
                        stillWatching = stillWatching,
                        upNextOffer = upNextOffer,
                        onPlayEpisode = playEpisode,
                        onRestart = { position, token, isPlaying ->
                            attempts = PlaybackAttempts()
                            playWhenReady = isPlaying
                            restart(position, token)
                        },
                    )
                } else {
                    Player(
                        mediaLinkId = mediaLinkId,
                        live = live,
                        onTune = tune,
                        playlistId = playlistId,
                        resumePosition = resumePosition,
                        replaces = lastToken,
                        isInMiniMode = isInMiniMode,
                        onMiniModeChange = {
                            if (it && isFullscreen) setFullscreen?.invoke(false)
                            miniMediaLinkId = mediaLinkId.takeIf { _ -> it }
                        },
                        container = container,
                        isFullscreen = isFullscreen,
                        setFullscreen = setFullscreen,
                        attempts = attempts,
                        tracks = tracks,
                        quality = quality,
                        onQualityChange = { quality = it },
                        isNightModeOn = isNightModeOn,
                        onNightModeChange = { isNightModeOn = it },
                        playWhenReady = playWhenReady && !isAsleep.value,
                        speed = speed,
                        onSpeedChange = { speed = it },
                        sleepTimer = sleepTimer,
                        isAsleep = isAsleep,
                        stillWatching = stillWatching,
                        upNextOffer = upNextOffer,
                        skipOffer = skipOffer,
                        lastSubtitles = lastSubtitles,
                        connectedPlayer = connectedPlayer,
                        onReportProblem = { position -> problem = ProblemTarget(mediaLinkId = mediaLinkId, position = position) },
                        onPlayEpisode = playEpisode,
                        onRetry = { position, token ->
                            attempts = PlaybackAttempts()
                            isAsleep.value = false
                            playWhenReady = true
                            restart(position, token)
                        },
                        onFallback = { position, token, isPlaying ->
                            playWhenReady = isPlaying
                            restart(position, token)
                        },
                        onChoiceChange = { newAttempts, position, token, isPlaying ->
                            attempts = newAttempts
                            // It only plays after the sleep timer when it has failed and the user chooses something else.
                            if (isPlaying) isAsleep.value = false
                            playWhenReady = isPlaying
                            restart(position, token)
                        },
                    )
                }
            }
        }
    }
}

/** @param content gets null instead of a function when the browser can only show the video in fullscreen. */
@Composable
private fun PlayerContainer(
    isInMiniMode: Boolean,
    content: @Composable (container: HTMLElement?, isFullscreen: Boolean, setFullscreen: ((Boolean) -> Unit)?) -> Unit,
) {
    var container by remember { mutableStateOf<HTMLElement?>(null) }
    var isFullscreen by remember { mutableStateOf(document.fullscreenElement != null) }
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { isFullscreen = document.fullscreenElement != null }
        document.addEventListener("fullscreenchange", listener)
        // Usually the button that started playback.
        val previousFocus = document.activeElement as? HTMLElement
        onDispose {
            document.removeEventListener("fullscreenchange", listener)
            // Somewhere else the user has gone on in the meantime.
            val hasFocus = document.activeElement.let { it == null || it == document.body || container?.contains(it) == true }
            if (hasFocus) window.requestAnimationFrame { previousFocus?.focusWithoutScrolling() }
        }
    }
    LaunchedEffect(container, isInMiniMode) {
        // The page behind the large player can't be used, and the button that changed the size is gone.
        container?.focusWithoutScrolling()
    }
    Div({
        classes("as-player", "text-white")
        if (isInMiniMode) classes("as-player-mini")
        tabIndex(-1)
        attr("role", "region")
        attr("aria-label", "Video player")
        ref { element ->
            container = element
            onDispose { container = null }
        }
    }) {
        val setFullscreen = container?.takeIf { document.fullscreenEnabled }?.let { element ->
            { fullscreen: Boolean ->
                if (fullscreen) element.requestFullscreen() else document.exitFullscreen()
                Unit
            }
        }
        if (isFullscreen) FullscreenToasts()
        content(container, isFullscreen, setFullscreen)
    }
}

/** Nothing outside of the player can be seen then. */
@Composable
private fun FullscreenToasts() {
    val toaster = LocalToaster.current
    val id = remember { Any() }
    DisposableEffect(toaster) {
        toaster.dialogs += id
        onDispose { toaster.dialogs -= id }
    }
    if (toaster.dialogs.lastOrNull() === id) ToastStack(toaster)
}

private fun HTMLElement.focusWithoutScrolling() {
    asDynamic().focus(unsafeJso<dynamic> { preventScroll = true })
}

/** @param live what is on when a channel is played. */
@Composable
private fun Player(
    mediaLinkId: MediaLinkId,
    live: TvPlayback?,
    onTune: (TvPlayback, isAutomatic: Boolean) -> Unit,
    playlistId: UserListId?,
    resumePosition: Duration?,
    replaces: String?,
    isInMiniMode: Boolean,
    onMiniModeChange: (Boolean) -> Unit,
    container: HTMLElement?,
    isFullscreen: Boolean,
    setFullscreen: ((Boolean) -> Unit)?,
    attempts: PlaybackAttempts,
    tracks: PlayerTracks,
    quality: QualityState,
    onQualityChange: (QualityState) -> Unit,
    isNightModeOn: Boolean?,
    onNightModeChange: (Boolean?) -> Unit,
    playWhenReady: Boolean,
    speed: Float,
    onSpeedChange: (Float) -> Unit,
    sleepTimer: SleepTimer,
    isAsleep: MutableState<Boolean>,
    stillWatching: StillWatching,
    upNextOffer: UpNextOffer,
    skipOffer: SkipOffer,
    lastSubtitles: MutableState<String?>,
    connectedPlayer: WebConnectedPlayer,
    onReportProblem: (position: Duration?) -> Unit,
    onPlayEpisode: (PlayNext) -> Unit,
    onRetry: (position: Duration?, token: String?) -> Unit,
    onFallback: (position: Duration, token: String?, isPlaying: Boolean) -> Unit,
    onChoiceChange: (PlaybackAttempts, position: Duration?, token: String?, isPlaying: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val channel = rememberChannelPlayback(live, resumePosition, onTune)
    val client = LocalAnyStreamClient.current
    var player: VjsPlayer? by remember { mutableStateOf(null) }
    var videoElement by remember { mutableStateOf<HTMLVideoElement?>(null) }
    var playerIsPlaying by remember { mutableStateOf(false) }
    // Zero until it is known.
    var duration by remember { mutableStateOf(ZERO) }
    var bufferedProgress by remember { mutableStateOf(0.0) }
    // Of the mouse, a finger or the keyboard.
    val activityFlow = remember {
        MutableSharedFlow<Unit>(
            replay = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    }
    val isActive by remember {
        activityFlow
            .transformLatest {
                emit(true)
                delay(CONTROL_HIDE_DELAY)
                emit(false)
            }
    }.collectAsState(false)
    var isOverPills by remember { mutableStateOf(false) }
    LaunchedEffect(isOverPills) {
        // They would move away from the mouse with the controls.
        while (isOverPills && isActive) {
            activityFlow.tryEmit(Unit)
            delay(CONTROL_HIDE_DELAY / 2)
        }
    }
    var openMenu by remember { mutableStateOf<PlayerMenu?>(null) }
    val isMenuOpen = openMenu != null
    var areKeysShown by remember { mutableStateOf(false) }
    var isFindingSubtitles by remember(mediaLinkId) { mutableStateOf(false) }
    var isTogetherOpen by remember { mutableStateOf(false) }
    LaunchedEffect(isInMiniMode) {
        // The small player has no menu, but shows other things only while none is open.
        if (isInMiniMode) {
            openMenu = null
            isTogetherOpen = false
        }
    }
    var sessionHandle by remember { mutableStateOf<PlaybackSessionHandle?>(null) }
    var episodes by remember { mutableStateOf(AdjacentEpisodes()) }
    var areEpisodesKnown by remember { mutableStateOf(false) }
    var areEpisodesReloaded by remember { mutableStateOf(false) }
    var hasEnded by remember { mutableStateOf(false) }
    // For more of the video.
    var isLoading by remember { mutableStateOf(true) }
    // Stays true once enough was there to start.
    var isLoaded by remember { mutableStateOf(false) }
    val mediaItem by produceState<MediaItem?>(null, playlistId) {
        val response = try {
            client.library.findMediaLink(mediaLinkId)
        } catch (e: Throwable) {
            null
        }
        val item = response?.toPlayedItem()
        value = item
        upNextOffer.isBonusFile = live != null || response?.bonusFile != null
        episodes = if (live != null) {
            AdjacentEpisodes()
        } else if (playlistId == null) {
            client.library.findAdjacentEpisodes(response?.metadata)
        } else {
            client.playlists.findAdjacentTitles(playlistId, mediaLinkId, item?.mediaId)
        }
        areEpisodesKnown = true
    }
    LaunchedEffect(playlistId) {
        if (playlistId == null) return@LaunchedEffect
        // The user can change it while the player is small. Again at the end, as there can be more by then.
        snapshotFlow { upNextOffer.isVisible to hasEnded }.collectLatest { (isOffered, isAtEnd) ->
            if (isOffered) episodes = client.playlists.findAdjacentTitles(playlistId, mediaLinkId, mediaItem?.mediaId, episodes)
            areEpisodesReloaded = isAtEnd
        }
    }
    // Browsers neither load nor draw everything in the background.
    var isVisible by remember { mutableStateOf(document["hidden"] != true) }
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { isVisible = document["hidden"] != true }
        document.addEventListener("visibilitychange", listener)
        onDispose { document.removeEventListener("visibilitychange", listener) }
    }
    var hasStarted by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<PlaybackCheck?>(null) }
    // Null until the server has answered.
    var startPosition by remember { mutableStateOf<Duration?>(null) }
    var source by remember { mutableStateOf<PlaybackSource?>(null) }
    // Changes several times a second, so it is only read where it is shown.
    var lastPosition by remember { mutableStateOf<Duration?>(null) }
    val hasPosition by remember { derivedStateOf { lastPosition != null } }
    var pictureSize by remember { mutableStateOf(0 to 0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val seeker = remember {
        PlayerSeeker(
            scope = scope,
            position = { lastPosition ?: ZERO },
            duration = { if (lastPosition == null || errorMessage != null) ZERO else duration },
        ) { position ->
            channel?.onSeek(position)
            player?.currentTime(position.toDouble(SECONDS))
            // The element tells a moment later, until then the old position would be shown.
            lastPosition = position
            connectedPlayer.userSeeks.tryEmit(position)
        }
    }
    val continueWatching by produceState(emptyList<MediaCardModel>()) {
        snapshotFlow { upNextOffer.isVisible }.collectLatest { isOffered ->
            if (isOffered) value = client.library.findContinueWatching(mediaItem?.mediaId)
        }
    }
    val upNext = remember(episodes.next, continueWatching) { upNextCards(episodes.next, continueWatching) }
    val canShowUpNext = upNextOffer.isVisible && errorMessage == null && !isMenuOpen && !isTogetherOpen
    val isUpNext = canShowUpNext && !isInMiniMode && (episodes.next != null || upNext.isNotEmpty())
    val areControlsVisible by remember {
        derivedStateOf {
            isActive || !playerIsPlaying || openMenu != null || isTogetherOpen || seeker.isMoving
        }
    }
    val trackState by tracks.state.collectAsState()
    val currentSpeed by rememberUpdatedState(speed)
    val sleep by sleepTimer.state.collectAsState()
    // Nothing is composed in the background, where the sound continues.
    LaunchedEffect(Unit) {
        launch {
            snapshotFlow { isAsleep.value }.collect {
                if (!it) return@collect
                player?.pause()
                channel?.onAsleep()
            }
        }
        if (channel != null) {
            // It plays again.
            launch { snapshotFlow { hasEnded }.drop(1).collect { if (!it) channel.cancel() } }
            launch {
                snapshotFlow { errorMessage }.filterNotNull().first()
                channel.onFailed(stillWatching.isUnsure, isAsleep.value)
            }
        }
        combine(snapshotFlow { hasEnded }, sleepTimer.state) { ended, _ -> ended }.collect { ended ->
            if (!ended) return@collect
            sleepTimer.onEnded()
            if (channel != null) {
                channel.onEnded(stillWatching.isUnsure, isAsleep.value)
            } else if (stillWatching.isUnsure) {
                upNextOffer.ask()
            }
        }
    }
    CloseAtEndEffect(
        offer = upNextOffer,
        hasEnded = { live == null && hasEnded && errorMessage == null },
        isNextKnown = { areEpisodesKnown && (playlistId == null || areEpisodesReloaded) },
        hasNext = { episodes.next != null },
    )
    val cues by remember {
        tracks.visibleCues(snapshotFlow { lastPosition ?: ZERO }, snapshotFlow { playerIsPlaying }, snapshotFlow { currentSpeed })
    }.collectAsState(emptyList())
    DisposableEffect(Unit) { onDispose { tracks.end() } }
    val onError = { message: String ->
        if (errorMessage == null) {
            errorMessage = message
            player?.pause()
            sessionHandle?.close()
            tracks.fail()
        }
    }
    // Gives the server a moment to report why the stream ended, then tries another method.
    val onPlayerError: suspend (String, Boolean) -> Unit = { message, isUnplayable ->
        val source = attempts.source?.takeIf { isUnplayable && attempts.hasNext }
        val isReachable = source != null && client.stream.isReachable(source)
        // Nothing is wrong on the server when it still delivers an original file.
        val isIntact = isReachable && source.method == PlaybackMethod.DIRECT
        val reason = if (isIntact) null else sessionHandle?.awaitFailure()?.message
        val canContinue = isReachable && reason == null
        if (errorMessage == null) {
            val resumeAt = if (canContinue) attempts.next(lastPosition ?: ZERO) else null
            if (resumeAt == null) {
                onError(reason ?: message)
            } else {
                sessionHandle?.close()
                onFallback(resumeAt, sessionHandle?.token, player?.paused() == false)
            }
        }
    }
    LaunchedEffect(Unit) {
        val session = client.stream.playbackSession(
            scope = this,
            mediaLinkId = mediaLinkId,
            capabilities = ::videoJsCapabilities,
            replaces = replaces,
            failedMethod = attempts.failedMethod,
            streamFormat = attempts.streamFormat,
            tracks = tracks.choice,
            quality = client.playbackPreferences.maxQuality,
            audioMode = AudioMode.NIGHT.takeIf { client.playbackPreferences.isNightModeOn },
            adaptsQuality = client.playbackPreferences.isQualityAutomatic,
            bandwidth = findStreamBandwidth(),
            startPosition = resumePosition,
            channelId = live?.channel?.id,
            airingStart = live?.airing?.start,
        )
        sessionHandle = session
        launch {
            onError(
                session.failure
                    .filterNotNull()
                    .first()
                    .message,
            )
        }
        try {
            val state = session.initialPlaybackState.await()
            val newSource = session.source.await()
            val start = when {
                resumePosition != null -> resumePosition

                // The others are at the same position.
                client.together.group.value != null -> state.position

                else -> rewindAfterBreak(state.position, state.updatedAt, Clock.System.now())
            }
            startPosition = start
            if (attempts.begin(newSource, start)) {
                tracks.begin(mediaLinkId, session.token, newSource) { lastPosition ?: start }
                onQualityChange(QualityState(newSource))
                onNightModeChange(newSource.isNightModeOn)
                check = PlaybackCheck(newSource)
                source = newSource
                attempts.awaitStartTimeout(snapshotFlow { playerIsPlaying && isVisible && !hasStarted })
                onPlayerError(PLAYBACK_FAILED, true)
            } else {
                onError(PLAYBACK_FAILED)
            }
        } catch (_: PlaybackSessionException) {
            // Reported by the failure flow
        }
    }
    val skipTo = { position: Duration ->
        seeker.move(position)
        seeker.commit()
    }
    LaunchedEffect(Unit) {
        snapshotFlow { listOf(lastPosition, duration, hasEnded, source, episodes) }.collect {
            val position = lastPosition ?: ZERO
            val knownDuration = if (lastPosition == null) ZERO else duration
            val markers = source?.markers.orEmpty()
            upNextOffer.update(position, knownDuration, hasEnded, markers.findCreditsStart(knownDuration))
            val skipped = skipOffer.update(
                markers = markers,
                position = position,
                duration = knownDuration,
                hasUpNext = episodes.next != null,
                // A channel would only wait for the next program then.
                mode = if (live == null) client.playbackPreferences.skipMode else SkipMode.OFF,
            )
            if (skipped != null) skipTo(skipped.end)
        }
    }
    val keepWatching = {
        isAsleep.value = false
        channel?.goLive()
        Unit
    }
    val play = {
        val next = episodes.next?.takeIf { upNextOffer.isAsking }
        when {
            errorMessage != null -> Unit
            channel?.isAsking == true -> keepWatching()
            next != null -> onPlayEpisode(next)
            else -> player?.play()
        }
        Unit
    }
    val togglePlayback: () -> Unit = {
        if (player?.paused() == true) {
            play()
        } else if (errorMessage == null) {
            player?.pause()
        }
    }
    val reportProblem = {
        player?.pause()
        onReportProblem(lastPosition)
    }
    val previews by produceState<SeekPreviews?>(null, source?.previewsUrl) {
        val url = source?.previewsUrl ?: return@produceState
        // Until then the video needs the connection for itself.
        snapshotFlow { isLoaded || seeker.target != null }.first { it }
        value = client.stream.getPreviews(url)
    }
    val chapters = remember(source) { source?.markers.orEmpty().filter { it.type == MediaMarkerType.CHAPTER } }
    val currentChapter by remember(chapters) {
        derivedStateOf { lastPosition?.let { position -> chapters.lastOrNull { position >= it.start } } }
    }
    val seekBar = @Composable {
        SeekBar(
            position = lastPosition ?: resumePosition ?: ZERO,
            duration = duration,
            buffered = bufferedProgress,
            chapters = chapters,
            previews = previews,
            seeker = seeker,
        )
    }
    if (isInMiniMode) seekBar()

    val onPictureClick: () -> Unit = {
        if (isMenuOpen || isTogetherOpen) {
            openMenu = null
            isTogetherOpen = false
        } else {
            togglePlayback()
        }
    }
    // Otherwise the finger only shows the controls.
    var isTap by remember { mutableStateOf(false) }
    Div({
        classes("as-player-video")
        if (isUpNext) classes("is-up-next")
    }) {
        if (isInMiniMode) {
            Button({
                classes("as-player-expand")
                title(LARGE_PLAYER)
                attr("aria-label", LARGE_PLAYER)
                onClick { onMiniModeChange(false) }
            }) { BiIcon("bi-chevron-up") }
        } else if (isUpNext) {
            Button({
                classes("as-player-expand")
                title(KEEP_WATCHING)
                attr("aria-label", KEEP_WATCHING)
                onClick { upNextOffer.dismiss() }
            }) { BiIcon("bi-arrows-angle-expand") }
        }
        Video({
            id("player")
            classes("video-js", "h-100", "w-100")
            style {
                cursor(if (areControlsVisible) "pointer" else "none")
            }
            // iPhones would open their own player without subtitles.
            attr("playsinline", "")
            // attr("poster", posterPath)
            onClick { onPictureClick() }
            onTouchStart {
                isTap = areControlsVisible
                activityFlow.tryEmit(Unit)
            }
            onTouchMove {
                isTap = false
                activityFlow.tryEmit(Unit)
            }
            onTouchEnd { event ->
                // video.js does the same in most browsers, so there is no click to rely on.
                event.preventDefault()
                if (isTap) onPictureClick()
            }
            onDoubleClick {
                setFullscreen?.invoke(document.fullscreenElement == null)
            }
            ref { element ->
                player = VideoJs.default(
                    element,
                    VjsOptions {
                        errorDisplay = false
                        controlBar = false
                        loadingSpinner = false
                        html5 = adaptiveStreamOptions()
                    },
                )
                videoElement = element
                player?.measureBandwidth()
                player?.restoreVolume()
                player?.on("error") {
                    val code = player?.error()?.code
                    println("[player] error $code: ${player?.error()?.message}")
                    val message = player?.error()?.message?.ifBlank { null } ?: PLAYBACK_FAILED
                    scope.launch { onPlayerError(message, code == ERROR_DECODE || code == ERROR_NOT_SUPPORTED) }
                }
                element.onprogress = {
                    val timeSpans = List(element.buffered.length) { i ->
                        element.buffered.start(i)..element.buffered.end(i)
                    }

                    val closestBufferProgress = timeSpans
                        .filter { span -> element.currentTime in span }
                        .maxOfOrNull { span -> span.endInclusive }
                        ?.div(element.duration)

                    bufferedProgress = closestBufferProgress ?: 0.0
                    true
                }
                var hasPicture = false
                // Some browsers could forget it with the new source.
                element.onloadstart = {
                    startPosition?.let(element::loadFrom)
                    true
                }
                element.onloadedmetadata = {
                    element.awaitFrame { hasPicture = true }
                    val start = startPosition ?: ZERO
                    element.moveTo(start)
                    lastPosition = start
                    true
                }
                element.onloadeddata = {
                    // Not all browsers load more than the first picture then.
                    if (element.paused) isLoaded = true
                    true
                }
                element.onresize = {
                    pictureSize = element.videoWidth to element.videoHeight
                    true
                }
                element.ondurationchange = {
                    duration = element.duration.takeIf(Double::isFinite)?.seconds ?: ZERO
                    true
                }
                element.ontimeupdate = {
                    // Ignore the element's own position until the start position is applied.
                    if (lastPosition != null) {
                        val position = element.currentTime.seconds
                        // Some browsers stop a moment before the end.
                        lastPosition = if (element.ended && duration.isPositive()) duration else position
                        sessionHandle?.updatePosition(position)
                        check?.update(position, isVisible, hasPicture, element.hasSound())?.also { works ->
                            check = null
                            if (works) {
                                attempts.confirm()
                            } else if (attempts.hasNext) {
                                // Otherwise one missing track is better than an error.
                                scope.launch { onPlayerError(PLAYBACK_FAILED, true) }
                            }
                        }
                    }
                    true
                }
                element.onplay = {
                    isAsleep.value = false
                    playerIsPlaying = true
                    connectedPlayer.playingChanges.tryEmit(true)
                    hasEnded = false
                    sessionHandle?.updatePaused(false)
                    true
                }
                element.onseeking = {
                    val position = element.currentTime.seconds
                    attempts.seekTo(position)
                    // Reported as progress only once the new position has loaded.
                    if (lastPosition != null) lastPosition = position
                    hasEnded = false
                    true
                }
                element.onwaiting = {
                    isLoading = true
                    true
                }
                element.oncanplay = {
                    isLoading = false
                    isLoaded = true
                    true
                }
                element.onplaying = {
                    hasStarted = true
                    isLoading = false
                    true
                }
                element.onpause = {
                    if (!element.ended && errorMessage == null) channel?.onPaused()
                    playerIsPlaying = false
                    // Not reported when a paused player is moved to the end, nothing should start then.
                    hasEnded = element.ended
                    if (!hasEnded && errorMessage == null) connectedPlayer.playingChanges.tryEmit(false)
                    if (!hasEnded) sessionHandle?.updatePaused(true)
                    true
                }

                onDispose {
                    player?.rememberBandwidth()
                    player?.dispose()
                    player = null
                    videoElement = null
                    element.ontimeupdate = null
                    element.onloadstart = null
                    element.onloadedmetadata = null
                    element.onloadeddata = null
                    element.ondurationchange = null
                    element.onresize = null
                    element.onwaiting = null
                    element.oncanplay = null
                    // The next attempt goes on, so the group doesn't have to know.
                    element.onplay = null
                    element.onpause = null
                }
            }
        }) {
            DisposableEffect(speed) {
                scopeElement.setSpeed(speed)
                onDispose { }
            }
            LaunchedEffect(source, player) {
                source?.also { source ->
                    player?.src(source.toVjsSource())
                    // video.js would keep it until the start of the stream has loaded.
                    startPosition?.let { videoElement?.loadFrom(it) }
                    if (playWhenReady) player?.play()
                }
            }
        }
    }

    val restartWith = { newAttempts: PlaybackAttempts ->
        sessionHandle?.close()
        // Nothing was paused by the user when it didn't start or has failed.
        val isPlaying = errorMessage != null || if (source == null) playWhenReady else player?.paused() == false
        onChoiceChange(newAttempts, seeker.target ?: lastPosition ?: startPosition, sessionHandle?.token, isPlaying)
    }
    LaunchedEffect(Unit) {
        snapshotFlow { GoogleCast.isConnected }.first { it }
        restartWith(PlaybackAttempts())
    }
    val selectSubtitles = { id: String? -> if (tracks.chooseSubtitles(id)) restartWith(attempts.forNewVideo()) }
    LaunchedEffect(trackState.subtitleTrack) {
        trackState.subtitleTrack?.also { lastSubtitles.value = it }
    }
    connectedPlayer.Attach(
        AttachedPlayer(
            mediaLinkId = mediaLinkId,
            mediaItem = mediaItem,
            player = player,
            element = videoElement,
            isOpen = hasPosition && errorMessage == null,
            duration = duration,
            tracks = trackState,
            sessionToken = sessionHandle?.token,
            speed = speed,
            onSeek = {
                player?.currentTime(it.toDouble(SECONDS))
                lastPosition = it
            },
            onUserSeek = skipTo,
            onSpeedChange = onSpeedChange,
            onSelectAudio = { if (tracks.chooseAudio(it)) restartWith(attempts.forNewAudio()) },
            onSelectSubtitles = { selectSubtitles(it) },
        ),
    )
    val isConnected by client.together.isConnected.collectAsState()
    GroupMessages(rememberViewingTimeHint(sessionHandle).takeIf { errorMessage == null })
    if (isTogetherOpen && !isInMiniMode) {
        PlayerTogetherPanel(
            offer = PlayOffer(mediaLinkId, position = { lastPosition }, onMoved = { playerMediaLinkId.value = null }),
            onClose = {
                isTogetherOpen = false
                (document.getElementById(TOGETHER_BUTTON) as? HTMLElement)?.focus()
            },
        )
    }
    var hint by remember { mutableStateOf<PlayerHint?>(null) }
    LaunchedEffect(hint) {
        delay(HINT_TIME)
        hint = null
    }
    val onShortcut = { shortcut: PlayerShortcut ->
        when (shortcut) {
            PlayerShortcut.TogglePlayback -> {
                togglePlayback()
            }

            is PlayerShortcut.SeekBy -> {
                seeker.seekBy(shortcut.offset)
            }

            is PlayerShortcut.SeekTo -> {
                seeker.seekTo(duration * shortcut.share)
            }

            is PlayerShortcut.ChangeVolume -> {
                player?.also { hint = PlayerHint("Volume ${it.changeVolume(shortcut.steps)}%") }
            }

            PlayerShortcut.ToggleSound -> {
                player?.also {
                    it.muted(!it.muted())
                    hint = PlayerHint(if (it.muted()) "Muted" else "Unmuted")
                }
            }

            PlayerShortcut.ToggleFullscreen -> {
                setFullscreen?.also {
                    // The small player would stay small on the whole screen.
                    if (isInMiniMode && !isFullscreen) onMiniModeChange(false)
                    it(!isFullscreen)
                }
            }

            PlayerShortcut.ToggleSubtitles -> {
                val usable = trackState.subtitles.filter(trackState::canShow)
                val track = usable.find { it.id == lastSubtitles.value } ?: usable.firstOrNull()
                if (trackState.subtitleTrack != null) {
                    hint = PlayerHint("Subtitles off")
                    selectSubtitles(null)
                } else if (track != null) {
                    hint = PlayerHint("Subtitles: ${track.label}")
                    selectSubtitles(track.id)
                } else {
                    hint = PlayerHint("No subtitles")
                }
            }

            is PlayerShortcut.DelaySubtitles -> {
                // Newer than what was composed last while the key is held down.
                val state = tracks.state.value
                val shown = state.shownSubtitles
                val text = when {
                    shown == null -> {
                        "No subtitles"
                    }

                    shown.isImage -> {
                        "You can't adjust the timing of these subtitles"
                    }

                    else -> {
                        tracks.delaySubtitles(state.subtitleDelay + shortcut.step)
                        "Subtitles: ${tracks.state.value.subtitleDelay.delayLabel}"
                    }
                }
                hint = PlayerHint(text)
            }

            PlayerShortcut.PreviousEpisode -> {
                episodes.previous?.let(onPlayEpisode)
            }

            PlayerShortcut.NextEpisode -> {
                episodes.next?.let(onPlayEpisode)
            }

            PlayerShortcut.ShowKeys -> {
                areKeysShown = true
            }

            PlayerShortcut.Back -> {
                when {
                    isMenuOpen -> {
                        val button = if (openMenu == PlayerMenu.TRACKS) TRACKS_MENU_BUTTON else PLAYER_MENU_BUTTON
                        openMenu = openMenu?.parent
                        if (openMenu == null) (document.getElementById(button) as? HTMLElement)?.focus()
                    }

                    // The browser leaves fullscreen with the same key.
                    !isFullscreen && !isInMiniMode -> {
                        onMiniModeChange(true)
                    }
                }
            }
        }
        Unit
    }
    PlayerInput(
        container = container,
        isInMiniMode = isInMiniMode,
        isMenuOpen = isMenuOpen,
        onActivity = { activityFlow.tryEmit(Unit) },
        onShortcut = onShortcut,
    )
    NowPlaying(
        mediaItem = mediaItem,
        episodes = episodes,
        position = { lastPosition ?: ZERO },
        duration = duration,
        speed = speed,
        isPlaying = playerIsPlaying,
        seeker = seeker,
        onPlay = play,
        onPause = { player?.pause() },
        onPlayEpisode = onPlayEpisode,
        onAction = stillWatching::onInput,
    )

    val marker = skipOffer.marker
    val followed = episodes.next?.takeIf { upNextOffer.isWatchedToEnd && !isInMiniMode }
    // The small player always has controls, there the button leaves when it was seen.
    val arePillsControls = areControlsVisible && !isInMiniMode
    val pills: List<PlayerPill> = when {
        channel != null && live != null -> {
            channel.pills(
                onKeepWatching = keepWatching,
                onStartOver = {
                    if (errorMessage == null && hasPosition && duration.isPositive()) {
                        skipTo(ZERO)
                        player?.play()
                    } else {
                        onTune(live.fromStart(client.liveTv.now()), false)
                    }
                },
            )
        }

        errorMessage != null || isUpNext || (episodes.next != null && upNextOffer.isVisible) -> {
            emptyList()
        }

        marker != null && (!isInMiniMode || skipOffer.reveal.isActive) -> {
            val skip = {
                skipOffer.reveal.end()
                skipTo(marker.skipTarget(duration))
                // Shows for a moment where the video goes on.
                activityFlow.tryEmit(Unit)
                Unit
            }
            listOf(PlayerPill(marker.skipLabel, "bi-fast-forward-fill", skip))
        }

        followed != null -> {
            listOf(PlayerPill("Next ${followed.kind}", "bi-skip-end-fill") { onPlayEpisode(followed) })
        }

        else -> {
            emptyList()
        }
    }
    if (!isInMiniMode && !isUpNext) {
        // Read again when the player gets large, as it can be changed while it is small.
        val subtitleStyle = remember { client.playbackPreferences.subtitles.style }
        SubtitleOverlay(
            cues = cues,
            look = subtitleStyle,
            isRaised = areControlsVisible,
            isAbovePills = pills.isNotEmpty() && !isMenuOpen && (areControlsVisible || skipOffer.reveal.isActive),
        )
        openMenu?.let { menu ->
            PlayerMenuPanel(
                menu = menu,
                onMenuChange = { openMenu = it },
                tracks = trackState,
                quality = quality.copy(automatic = pictureSize.let { (width, height) -> quality.automatic?.showing(width, height) }),
                isNightModeOn = isNightModeOn,
                speed = speed,
                sleep = sleep,
                chapters = chapters,
                currentChapter = currentChapter,
                onSelectAudio = { if (tracks.chooseAudio(it)) restartWith(attempts.forNewAudio()) },
                onSelectSubtitles = { selectSubtitles(it) },
                onSelectQuality = { selected ->
                    if (selected != quality.selected || quality.automatic?.isOn == true) {
                        client.playbackPreferences.isQualityAutomatic = false
                        client.playbackPreferences.chooseQuality(selected, quality.options, quality.limits)
                        val automatic = quality.automatic?.copy(isOn = false, ceiling = selected)
                        onQualityChange(quality.copy(selected = selected, automatic = automatic))
                        restartWith(attempts.forNewVideo())
                    }
                },
                onSelectAutomaticQuality = {
                    if (quality.automatic?.isOn == false) {
                        client.playbackPreferences.isQualityAutomatic = true
                        onQualityChange(quality.copy(automatic = quality.automatic.copy(isOn = true)))
                        restartWith(attempts.forNewVideo())
                    }
                },
                onNightModeChange = { isOn ->
                    client.playbackPreferences.isNightModeOn = isOn
                    onNightModeChange(isOn)
                    restartWith(attempts.forNewVideo())
                },
                onSubtitleDelayChange = tracks::delaySubtitles,
                onSelectSpeed = onSpeedChange,
                onSelectChapter = { skipTo(it.start) },
                onSelectSleep = sleepTimer::choose,
                onFindSubtitles = { isFindingSubtitles = true },
                onShowKeys = { areKeysShown = true },
                onReportProblem = reportProblem,
                previews = previews,
                // Trailers and the like have no page of their own.
                onCopyLink = mediaItem?.mediaId?.takeUnless { upNextOffer.isBonusFile }?.let { id ->
                    {
                        val isCopied = copyText(momentLink(id, lastPosition ?: ZERO))
                        hint = PlayerHint(if (isCopied) "Link copied" else "Couldn't copy the link")
                        openMenu = null
                    }
                },
            )
        }
        if (isFindingSubtitles) {
            // The keys are for the dialog, not for the player behind it.
            Div({ onKeyDown { it.stopPropagation() } }) {
                val finder = produceSubtitleFinder(client.subtitles, mediaLinkId, tracks::token) { track, token ->
                    if (tracks.addSubtitles(track, token)) restartWith(attempts.forNewVideo())
                    isFindingSubtitles = false
                }
                SubtitleFinder(finder, onClose = { isFindingSubtitles = false })
            }
        }
        PlayerTopBar(
            isVisible = areControlsVisible,
            isFullscreen = isFullscreen,
            mediaItem = mediaItem,
            onEnterMiniMode = { onMiniModeChange(true) },
            onShowDevices = {
                isTogetherOpen = !isTogetherOpen
                openMenu = null
            }.takeIf { isConnected && live == null },
            onClose = { playerMediaLinkId.value = null },
        )

        if (errorMessage == null && isLoading && (playerIsPlaying || source == null)) {
            Div({
                classes("as-player-loading")
                attr("role", "status")
                attr("aria-label", "Loading")
            }) { Div({ classes("spinner-border") }) }
        } else if (errorMessage == null && !playerIsPlaying) {
            // The controls have a button that everybody can reach.
            Div({
                classes("as-player-play")
                attr("aria-hidden", "true")
                onClick { togglePlayback() }
            }) {
                BiIcon("bi-play-fill")
            }
        }
    }
    if (areKeysShown) PlayerKeysDialog(onClose = { areKeysShown = false })
    Div({
        classes("as-player-hint")
        attr("role", "status")
    }) {
        val notice = skipOffer.skipped?.skippedLabel
        (hint?.text ?: notice ?: channel?.notice)?.also { Div { Text(it) } }
    }

    errorMessage?.takeUnless { isMenuOpen }?.also { message ->
        PlayerErrorPanel(
            message = message,
            isInMiniMode = isInMiniMode,
            onOpenSettings = { openMenu = PlayerMenu.SETTINGS }
                .takeIf { (trackState.hasChoice || quality.hasChoice || isNightModeOn != null) && !isInMiniMode },
            onReportProblem = reportProblem.takeUnless { isInMiniMode },
            onRetry = { onRetry(lastPosition ?: startPosition, sessionHandle?.token) },
            onClose = { playerMediaLinkId.value = null },
        )
    }

    episodes.next?.also { next ->
        CountDownEffect(
            offer = upNextOffer,
            canCountDown = hasEnded && canShowUpNext && isVisible && !isAsleep.value && sleep?.time != SleepTime.END,
            onPlay = {
                stillWatching.onAutomaticStart()
                onPlayEpisode(next)
            },
        )
        if (isInMiniMode && canShowUpNext) NextEpisodePrompt(upNextOffer, next) { onPlayEpisode(next) }
    }
    if (isUpNext) {
        UpNextScreen(
            next = episodes.next,
            cards = upNext,
            secondsLeft = upNextOffer.secondsLeft,
            startsNext = sleep?.time != SleepTime.END,
            isAsking = upNextOffer.isAsking,
            onPlayNext = { episodes.next?.let(onPlayEpisode) },
            onPlay = { card ->
                val next = episodes.next
                if (next != null && next.mediaLinkId == card.mediaLinkId) {
                    onPlayEpisode(next)
                } else {
                    playerMediaLinkId.value = card.mediaLinkId
                }
            },
            onClose = { playerMediaLinkId.value = null },
        )
    }
    PlayerPills(
        pills = pills,
        reveal = skipOffer.reveal,
        areControlsVisible = arePillsControls,
        isRaised = !isInMiniMode,
        isPlaying = playerIsPlaying && !isLoading,
        isCovered = isMenuOpen,
        isInMiniMode = isInMiniMode,
        onHoverChange = { isOverPills = it },
    )

    player?.takeIf { errorMessage == null && !isUpNext }?.also { currentPlayer ->
        PlaybackControls(
            isVisible = isInMiniMode || areControlsVisible,
            player = currentPlayer,
            isPlaying = playerIsPlaying,
            onTogglePlayback = togglePlayback,
            onSeekBy = seeker::seekBy,
            position = { seeker.target ?: lastPosition ?: resumePosition ?: ZERO },
            duration = duration,
            speed = speed,
            mediaItem = mediaItem,
            episodes = episodes,
            onPlayEpisode = onPlayEpisode,
            onEnterMiniMode = { onMiniModeChange(true) },
            onClose = { playerMediaLinkId.value = null },
            large = if (isInMiniMode) {
                null
            } else {
                LargeControls(
                    openMenu = openMenu,
                    onMenuChange = {
                        openMenu = it
                        isTogetherOpen = false
                    },
                    hasSubtitles = trackState.subtitleTrack != null,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = setFullscreen?.let { { it(!isFullscreen) } },
                    seekBar = seekBar,
                )
            },
        )
    }
}

/** Compared by identity, so the same text is shown for its full time again. */
private class PlayerHint(
    val text: String,
)

/** Listens to the mouse, fingers and the keyboard, also outside of the controls. */
@Composable
internal fun PlayerInput(
    container: HTMLElement?,
    isInMiniMode: Boolean,
    isMenuOpen: Boolean,
    onActivity: () -> Unit,
    onShortcut: (PlayerShortcut) -> Unit,
) {
    val currentIsMenuOpen by rememberUpdatedState(isMenuOpen)
    val currentOnShortcut by rememberUpdatedState(onShortcut)
    DisposableEffect(container, isInMiniMode) {
        fun isInPlayer(event: Event) = container?.contains(event.target as? Node) == true
        val onMouseMove: (Event) -> Unit = { if (!isInMiniMode) onActivity() }
        // A finger doesn't move the mouse. The picture has its own listeners, and the buttons on it would move away.
        val onPointer: (Event) -> Unit = {
            val controls = (it.target as? Element)?.closest(".as-player-controls, .as-player-top-bar")
            if (controls != null && isInPlayer(it)) onActivity()
        }
        // Hidden controls can still get the focus.
        val onFocus: (Event) -> Unit = { if (it.target != container && isInPlayer(it)) onActivity() }
        val onKeyDown = onKeyDown@{ event: Event ->
            event as KeyboardEvent
            // Also when the control uses the key itself.
            if (event.target != container && isInPlayer(event)) onActivity()
            // The page around the small player has its own use for the keys.
            if (event.defaultPrevented || event.isComposing || (isInMiniMode && !isInPlayer(event))) return@onKeyDown
            if (event.ctrlKey || event.altKey || event.metaKey) return@onKeyDown
            val target = (event.target as? Element).toKeyTarget()
            val shortcut = playerShortcut(event.key, target, currentIsMenuOpen) ?: return@onKeyDown
            event.preventDefault()
            onActivity()
            if (!event.repeat || shortcut.isRepeatable) currentOnShortcut(shortcut)
        }
        document.addEventListener("mousemove", onMouseMove)
        POINTER_EVENTS.forEach { document.addEventListener(it, onPointer) }
        document.addEventListener("focusin", onFocus)
        document.addEventListener("keydown", onKeyDown)
        onDispose {
            document.removeEventListener("mousemove", onMouseMove)
            POINTER_EVENTS.forEach { document.removeEventListener(it, onPointer) }
            document.removeEventListener("focusin", onFocus)
            document.removeEventListener("keydown", onKeyDown)
        }
    }
}

/** Shows the media in the title of the page and in the controls of the browser and the system. */
@Composable
private fun NowPlaying(
    mediaItem: MediaItem?,
    episodes: AdjacentEpisodes,
    position: () -> Duration,
    duration: Duration,
    speed: Float,
    isPlaying: Boolean,
    seeker: PlayerSeeker,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onPlayEpisode: (PlayNext) -> Unit,
    onAction: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val session = remember { BrowserMediaSession(onAction = onAction) }
    val currentOnPlay by rememberUpdatedState(onPlay)
    val currentOnPlayEpisode by rememberUpdatedState(onPlayEpisode)
    DisposableEffect(Unit) {
        val offsetOf = { details: dynamic -> (details.seekOffset as? Double)?.seconds ?: SEEK_STEP }
        session.setHandler("play") { currentOnPlay() }
        session.setHandler("pause") { onPause() }
        session.setHandler("stop") { playerMediaLinkId.value = null }
        session.setHandler("seekbackward") { seeker.seekBy(-offsetOf(it)) }
        session.setHandler("seekforward") { seeker.seekBy(offsetOf(it)) }
        session.setHandler("seekto") { details ->
            (details.seekTime as? Double)?.let { seeker.seekTo(it.seconds) }
        }
        onDispose {
            // The music has already set both when it takes over.
            if (session.clear()) BrowserTitle.playing = null
        }
    }
    LaunchedEffect(episodes) {
        session.setHandler("previoustrack", episodes.previous?.let { { _ -> currentOnPlayEpisode(it) } })
        session.setHandler("nexttrack", episodes.next?.let { { _ -> currentOnPlayEpisode(it) } })
    }
    LaunchedEffect(mediaItem) {
        if (mediaItem == null) return@LaunchedEffect
        val title = listOfNotNull(mediaItem.contentTitle, mediaItem.subtitle1, mediaItem.subtitle2)
        BrowserTitle.playing = title.joinToString(" · ")
        session.setMedia(
            title = mediaItem.contentTitle,
            subtitle = title.drop(1).joinToString(" · "),
            artworkUrl = client.images.buildImageUrl("poster", mediaItem.rootMetadataId ?: mediaItem.mediaId, 300),
        )
    }
    LaunchedEffect(duration, speed, isPlaying) {
        snapshotFlow { position().inWholeSeconds }.collect { session.setProgress(position(), duration, speed, isPlaying) }
    }
}

@Composable
internal fun PlayerErrorPanel(
    message: String,
    isInMiniMode: Boolean,
    onOpenSettings: (() -> Unit)?,
    onReportProblem: (() -> Unit)?,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    Div({
        classes("as-player-error")
        if (isInMiniMode) classes("is-mini")
        attr("role", "alert")
    }) {
        if (!isInMiniMode) BiIcon("bi-exclamation-circle")
        Div { Text(message) }
        Div({ classes("as-player-error-actions") }) {
            ErrorButton("Try again", isPrimary = true, onClick = onRetry)
            // Other tracks or another quality can work.
            onOpenSettings?.let { ErrorButton(PLAYER_MENU, onClick = it) }
            onReportProblem?.let { ErrorButton(REPORT_PROBLEM, onClick = it) }
            ErrorButton("Close", onClick = onClose)
        }
    }
}

@Composable
private fun ErrorButton(
    label: String,
    isPrimary: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes(if (isPrimary) "as-btn-primary" else "as-btn-secondary")
        attr("type", "button")
        onClick { onClick() }
    }) { Text(label) }
}
