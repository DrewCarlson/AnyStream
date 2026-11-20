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
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.components.LinkedText
import anystream.libs.*
import anystream.models.MediaItem
import anystream.models.MediaLinkId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.UpNext
import anystream.models.toMediaItem
import anystream.playerMediaLinkId
import anystream.playerStartOver
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.NextEpisodeOffer
import anystream.presentation.player.findAdjacentEpisodes
import anystream.util.BifFileReader
import anystream.util.PlaybackCheck
import anystream.util.formatProgressAndRuntime
import anystream.util.formatted
import anystream.util.videoJsCapabilities
import io.ktor.client.fetch.*
import js.objects.unsafeJso
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.Element
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLVideoElement
import org.w3c.dom.events.Event
import org.w3c.dom.get
import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private val playerControlsColor = rgba(35, 36, 38, .45)

private const val CONTROL_HIDE_DELAY = 2_750L

private const val PLAYBACK_FAILED = "This video could not be played"

private const val PLAYER_MENU = "Playback options"

private const val ERROR_DECODE = 3

/** Also reported when the url can't be loaded, so this only counts as unplayable if the server still delivers it. */
private const val ERROR_NOT_SUPPORTED = 4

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
    // The next episode stays small, everything else opens large.
    var miniMediaLinkId by remember { mutableStateOf<MediaLinkId?>(null) }
    val isInMiniMode = miniMediaLinkId == mediaLinkId
    LaunchedEffect(mediaLinkId) {
        // Otherwise coming back to it with the previous or next episode would make the player small.
        if (miniMediaLinkId != mediaLinkId) miniMediaLinkId = null
    }
    val startOver = playerStartOver.collectAsState().value?.takeIf { it.mediaLinkId == mediaLinkId }
    DisposableEffect(mediaLinkId) {
        onDispose { playerStartOver.update { it?.takeIf { request -> request.mediaLinkId != mediaLinkId } } }
    }
    // Kept for all episodes and attempts, because the browser leaves fullscreen when the element is removed.
    PlayerContainer(isInMiniMode) { isFullscreen, setFullscreen ->
        key(mediaLinkId, startOver) {
            var attempt by remember { mutableStateOf(0) }
            var resumePosition by remember { mutableStateOf(startOver?.let { ZERO }) }
            var lastToken by remember { mutableStateOf<String?>(null) }
            var attempts by remember { mutableStateOf(PlaybackAttempts()) }
            var playWhenReady by remember { mutableStateOf(true) }
            val client = LocalAnyStreamClient.current
            val scope = rememberCoroutineScope()
            val tracks = remember { PlayerTracks(client.stream, scope) }
            var quality by remember { mutableStateOf(QualityState()) }
            val restart = { position: Duration?, token: String? ->
                resumePosition = position ?: resumePosition
                lastToken = token ?: lastToken
                attempt += 1
            }
            val nextEpisodeOffer = remember { NextEpisodeOffer() }
            // Every attempt gets a new session and video element.
            key(attempt) {
                Player(
                    mediaLinkId = mediaLinkId,
                    resumePosition = resumePosition,
                    replaces = lastToken,
                    isInMiniMode = isInMiniMode,
                    onMiniModeChange = { miniMediaLinkId = mediaLinkId.takeIf { _ -> it } },
                    isFullscreen = isFullscreen,
                    setFullscreen = setFullscreen,
                    attempts = attempts,
                    tracks = tracks,
                    quality = quality,
                    onQualityChange = { quality = it },
                    playWhenReady = playWhenReady,
                    nextEpisodeOffer = nextEpisodeOffer,
                    onPlayEpisode = { episode ->
                        if (isInMiniMode) miniMediaLinkId = episode.mediaLinkId
                        playerMediaLinkId.value = episode.mediaLinkId
                    },
                    onRetry = { position, token ->
                        attempts = PlaybackAttempts()
                        playWhenReady = true
                        restart(position, token)
                    },
                    onFallback = { position, token, isPlaying ->
                        playWhenReady = isPlaying
                        restart(position, token)
                    },
                    onChoiceChange = { newAttempts, position, token, isPlaying ->
                        attempts = newAttempts
                        playWhenReady = isPlaying
                        restart(position, token)
                    },
                )
            }
        }
    }
}

/** @param content gets null instead of a function when the browser can only show the video in fullscreen. */
@Composable
private fun PlayerContainer(
    isInMiniMode: Boolean,
    content: @Composable (isFullscreen: Boolean, setFullscreen: ((Boolean) -> Unit)?) -> Unit,
) {
    var container by remember { mutableStateOf<Element?>(null) }
    var isFullscreen by remember { mutableStateOf(document.fullscreenElement != null) }
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { isFullscreen = document.fullscreenElement != null }
        document.addEventListener("fullscreenchange", listener)
        onDispose { document.removeEventListener("fullscreenchange", listener) }
    }
    Div({
        classes("w-100")
        if (isInMiniMode) {
            classes("d-flex")
        } else {
            classes("position-absolute", "h-100", "overflow-hidden")
        }
        style {
            property("z-index", 100)
            backgroundColor(playerControlsColor)
        }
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
        content(isFullscreen, setFullscreen)
    }
}

@Composable
private fun Player(
    mediaLinkId: MediaLinkId,
    resumePosition: Duration?,
    replaces: String?,
    isInMiniMode: Boolean,
    onMiniModeChange: (Boolean) -> Unit,
    isFullscreen: Boolean,
    setFullscreen: ((Boolean) -> Unit)?,
    attempts: PlaybackAttempts,
    tracks: PlayerTracks,
    quality: QualityState,
    onQualityChange: (QualityState) -> Unit,
    playWhenReady: Boolean,
    nextEpisodeOffer: NextEpisodeOffer,
    onPlayEpisode: (UpNext) -> Unit,
    onRetry: (position: Duration?, token: String?) -> Unit,
    onFallback: (position: Duration, token: String?, isPlaying: Boolean) -> Unit,
    onChoiceChange: (PlaybackAttempts, position: Duration?, token: String?, isPlaying: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentIsInMiniMode by rememberUpdatedState(isInMiniMode)
    val client = LocalAnyStreamClient.current
    var player: VjsPlayer? by remember { mutableStateOf(null) }
    var playerIsPlaying by remember { mutableStateOf(false) }
    var duration by remember { mutableStateOf(1.0) }
    var bufferedProgress by remember { mutableStateOf(0.0) }
    var progress by remember { mutableStateOf(0.0) }
    val progressScale by remember { derivedStateOf { progress / duration } }
    val mouseMoveFlow = remember {
        MutableSharedFlow<Unit>(
            replay = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    }
    val isMouseOnPlayer by remember {
        mouseMoveFlow
            .transformLatest {
                emit(true)
                delay(CONTROL_HIDE_DELAY)
                emit(false)
            }
    }.collectAsState(false)
    var isChoosingTracks by remember { mutableStateOf(false) }
    LaunchedEffect(isInMiniMode) {
        // The small player has no menu, but shows other things only while none is open.
        if (isInMiniMode) isChoosingTracks = false
    }
    val areControlsVisible by remember {
        derivedStateOf {
            isMouseOnPlayer || !playerIsPlaying || isChoosingTracks
        }
    }
    var sessionHandle by remember { mutableStateOf<PlaybackSessionHandle?>(null) }
    var episodes by remember { mutableStateOf(AdjacentEpisodes()) }
    val mediaItem by produceState<MediaItem?>(null) {
        val metadata = try {
            client.library.findMediaLink(mediaLinkId).metadata
        } catch (e: Throwable) {
            null
        }
        value = (metadata as? MovieResponse)?.toMediaItem()
            ?: (metadata as? EpisodeResponse)?.toMediaItem(concise = true)
        episodes = client.library.findAdjacentEpisodes(metadata)
    }
    // Browsers neither load nor draw everything in the background.
    var isVisible by remember { mutableStateOf(document["hidden"] != true) }
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { isVisible = document["hidden"] != true }
        document.addEventListener("visibilitychange", listener)
        onDispose { document.removeEventListener("visibilitychange", listener) }
    }
    var hasStarted by remember { mutableStateOf(false) }
    var hasEnded by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<PlaybackCheck?>(null) }
    var playbackState by remember { mutableStateOf<PlaybackState?>(null) }
    var source by remember { mutableStateOf<PlaybackSource?>(null) }
    var lastPosition by remember { mutableStateOf<Duration?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val trackState by tracks.state.collectAsState()
    val cues by remember {
        tracks.visibleCues(snapshotFlow { lastPosition ?: ZERO }, snapshotFlow { playerIsPlaying })
    }.collectAsState(emptyList())
    DisposableEffect(Unit) { onDispose { tracks.end() } }
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(lastPosition ?: ZERO, duration.takeIf { lastPosition != null && it.isFinite() }, hasEnded) }
            .collect { (position, duration, hasEnded) ->
                nextEpisodeOffer.update(position, duration?.seconds ?: ZERO, hasEnded)
            }
    }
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
        val isIntact = isReachable && source?.method == PlaybackMethod.DIRECT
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
            tracks = tracks.choice,
            quality = client.playbackPreferences.maxQuality,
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
            playbackState = state
            val startPosition = resumePosition ?: state.position
            if (attempts.begin(newSource, startPosition)) {
                tracks.begin(mediaLinkId, session.token, newSource) { lastPosition ?: startPosition }
                onQualityChange(QualityState(newSource))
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
    if (isInMiniMode) {
        Div({
            classes("position-absolute", "w-100")
            style {
                left(0.px)
            }
        }) {
            player?.also { player ->
                SeekBar(player, mediaLinkId, progressScale, bufferedProgress)
            }
        }
    }

    val miniPlayerHeight by remember { mutableStateOf(100.px) }
    val miniPlayerWidth by remember { derivedStateOf { (miniPlayerHeight * 1.7777f) } }
    Div({
        if (isInMiniMode) {
            classes("flex-shrink-0", "m-2", "shadow")
            style {
                width(miniPlayerWidth)
                height(miniPlayerHeight)
            }
        } else {
            classes("h-100", "w-100")
        }
    }) {
        if (isInMiniMode) {
            MiniModeOverlay(
                width = miniPlayerWidth,
                height = miniPlayerHeight,
                onExitMiniMode = { onMiniModeChange(false) },
            )
        }
        /*val posterPath by remember {
            derivedStateOf {
                "https://image.tmdb.org/t/p/w1920_and_h800_multi_faces${mediaItem.value?.backdropPath}"
            }
        }*/
        Video({
            id("player")
            classes("video-js", "h-100", "w-100")
            style {
                cursor(if (areControlsVisible) "pointer" else "none")
            }
            // iPhones would open their own player without subtitles.
            attr("playsinline", "")
            // attr("poster", posterPath)
            onClick {
                if (isChoosingTracks) {
                    isChoosingTracks = false
                    return@onClick
                }
                if (errorMessage != null) return@onClick
                if (player?.paused() == true) {
                    player?.play()
                } else {
                    player?.pause()
                }
            }
            onTouchStart { mouseMoveFlow.tryEmit(Unit) }
            onTouchMove { mouseMoveFlow.tryEmit(Unit) }
            onDoubleClick {
                setFullscreen?.invoke(document.fullscreenElement == null)
            }
            ref { element ->
                window.document.onmousemove = {
                    if (!currentIsInMiniMode) {
                        mouseMoveFlow.tryEmit(Unit)
                    }
                }
                player = VideoJs.default(
                    element,
                    VjsOptions {
                        errorDisplay = false
                        controlBar = false
                        loadingSpinner = false
                    },
                )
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
                element.onloadedmetadata = {
                    element.awaitFrame { hasPicture = true }
                    duration = player?.duration() ?: 1.0
                    val startPosition = resumePosition ?: playbackState?.position ?: ZERO
                    element.currentTime = startPosition.toDouble(SECONDS)
                    lastPosition = startPosition
                    true
                }
                element.ontimeupdate = {
                    // Ignore the element's own position until the start position is applied.
                    if (lastPosition != null) {
                        val position = element.currentTime.seconds
                        lastPosition = position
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
                    progress = player?.currentTime() ?: 0.0
                    true
                }
                element.onplay = {
                    playerIsPlaying = true
                    hasEnded = false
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
                element.onplaying = {
                    hasStarted = true
                    true
                }
                element.onpause = {
                    playerIsPlaying = false
                    // Not reported when a paused player is moved to the end, nothing should start then.
                    hasEnded = element.ended
                    true
                }

                onDispose {
                    window.document.onmousemove = null
                    player?.dispose()
                    player = null
                    element.ontimeupdate = null
                    element.onloadedmetadata = null
                }
            }
        }) {
            LaunchedEffect(source, player) {
                source?.also { source ->
                    player?.src(source.toVjsSource())
                    if (playWhenReady) player?.play()
                }
            }
        }
    }

    if (!isInMiniMode) {
        SubtitleOverlay(cues, isRaised = areControlsVisible)
        if (isChoosingTracks) {
            val restart = { newAttempts: PlaybackAttempts ->
                sessionHandle?.close()
                // Nothing was paused by the user when it didn't start or has failed.
                val isPlaying = if (source == null) playWhenReady else player?.paused() == false || errorMessage != null
                onChoiceChange(newAttempts, lastPosition, sessionHandle?.token, isPlaying)
            }
            TracksMenu(
                tracks = trackState,
                quality = quality,
                onSelectAudio = { if (tracks.chooseAudio(it)) restart(attempts.forNewAudio()) },
                onSelectSubtitles = { if (tracks.chooseSubtitles(it)) restart(attempts.forNewVideo()) },
                onSelectQuality = { selected ->
                    if (selected != quality.selected) {
                        client.playbackPreferences.maxQuality = selected
                        onQualityChange(quality.copy(selected = selected))
                        restart(attempts.forNewVideo())
                    }
                },
            )
        }
        MaxPlayerTopBar(
            areControlsVisible = areControlsVisible,
            isFullscreen = isFullscreen,
            onToggleFullscreen = setFullscreen?.let { { it(!isFullscreen) } },
            onToggleMiniMode = { onMiniModeChange(!isInMiniMode) },
        )

        if (!playerIsPlaying && errorMessage == null) {
            I({
                classes(
                    "bi",
                    "bi-play-circle-fill",
                    "user-select-none",
                    "position-absolute",
                    "start-50",
                    "top-50",
                )
                onClick { if (player?.paused() == true) player?.play() else player?.pause() }
                style {
                    fontSize(82.px)
                    cursor("pointer")
                    property("transform", "translate(-50%, -50%)")
                    color(rgba(199, 8, 28, 0.8))
                }
            })
            I({
                classes("bi", "bi-play-circle", "user-select-none")
                classes("position-absolute", "start-50", "top-50")
                onClick { if (player?.paused() == true) player?.play() else player?.pause() }
                style {
                    fontSize(82.px)
                    color(Color.white)
                    cursor("pointer")
                    property("transform", "translate(-50%, -50%)")
                }
            })
        }
    }

    val hasChoice = (trackState.hasChoice || quality.hasChoice) && !isInMiniMode
    errorMessage?.takeUnless { isChoosingTracks }?.also { message ->
        PlayerErrorPanel(
            message = message,
            isInMiniMode = isInMiniMode,
            onChooseTracks = { isChoosingTracks = true }.takeIf { hasChoice },
            onRetry = { onRetry(lastPosition, sessionHandle?.token) },
            onClose = { playerMediaLinkId.value = null },
        )
    }

    episodes.next?.takeIf { errorMessage == null && !isChoosingTracks }?.also { next ->
        NextEpisodePrompt(
            offer = nextEpisodeOffer,
            next = next,
            canCountDown = hasEnded && isVisible,
            isInMiniMode = isInMiniMode,
            onPlay = { onPlayEpisode(next) },
        )
    }

    player?.takeIf { errorMessage == null }?.also { currentPlayer ->
        PlaybackControls(
            areControlsVisible = areControlsVisible,
            player = currentPlayer,
            mediaLinkId = mediaLinkId,
            mediaItem = mediaItem,
            episodes = episodes,
            onPlayEpisode = onPlayEpisode,
            progressScale = progressScale,
            bufferedPercent = bufferedProgress,
            overlayMode = !isInMiniMode,
            onChooseTracks = { isChoosingTracks = !isChoosingTracks }.takeIf { hasChoice },
            onEnterMiniMode = { onMiniModeChange(true) },
        )
    }
}

@Composable
private fun PlayerErrorPanel(
    message: String,
    isInMiniMode: Boolean,
    onChooseTracks: (() -> Unit)?,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    Div({
        classes("d-flex", "justify-content-center", "align-items-center", "p-3", "text-white")
        if (isInMiniMode) {
            classes("flex-grow-1")
        } else {
            classes("flex-column", "position-absolute", "top-50", "start-50", "translate-middle", "text-center", "rounded")
        }
        style {
            backgroundColor(rgba(0, 0, 0, .8))
            gap(12.px)
        }
    }) {
        Div { Text(message) }
        Div({
            classes("d-flex", "flex-shrink-0")
            style {
                gap(8.px)
            }
        }) {
            Button({
                classes("btn", "btn-primary")
                onClick { onRetry() }
            }) { Text("Retry") }
            // Other tracks or another quality can work.
            onChooseTracks?.let {
                Button({
                    classes("btn", "btn-secondary")
                    onClick { it() }
                }) { Text(PLAYER_MENU) }
            }
            Button({
                classes("btn", "btn-secondary")
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}

@Composable
private fun MiniModeOverlay(
    width: CSSpxValue,
    height: CSSpxValue,
    onExitMiniMode: () -> Unit,
) {
    var isVisible by remember { mutableStateOf(false) }
    Div({
        classes("position-absolute", "d-flex", "justify-content-center", "align-items-center")
        style {
            property("z-index", "1")
            width(width)
            height(height)
            backgroundColor(rgba(0, 0, 0, .6))
            cursor("pointer")
            opacity(if (isVisible) 100 else 0)
        }
        onMouseEnter { isVisible = true }
        onMouseLeave { isVisible = false }
        onClick { onExitMiniMode() }
    }) {
        I({ classes("bi", "bi-chevron-up", "user-select-none") })
    }
}

@Composable
private fun MaxPlayerTopBar(
    areControlsVisible: Boolean,
    isFullscreen: Boolean,
    onToggleFullscreen: (() -> Unit)?,
    onToggleMiniMode: () -> Unit,
) {
    Div({
        classes(
            "position-absolute",
            "d-flex",
            "flex-row",
            "justify-content-between",
            "align-items-center",
            "w-100",
            "p-3",
            "top-0",
        )
        style {
            height(60.px)
            backgroundColor(playerControlsColor)
            fontSize(20.px)
            property("transition", "transform .2s,background .2s")
            if (!areControlsVisible) {
                property("transform", "translateY(-100%)")
            }
        }
    }) {
        Div({
            style {
                cursor("pointer")
                if (isFullscreen) {
                    opacity(0)
                }
            }
            onClick { onToggleMiniMode() }
        }) {
            I({
                classes("bi", "bi-chevron-down", "user-select-none")
                style {
                    property("pointer-events", "none")
                }
            })
        }
        if (onToggleFullscreen == null) return@Div
        Div({
            style {
                cursor("pointer")
            }
            onClick { onToggleFullscreen() }
        }) {
            I({
                classes(
                    "user-select-none",
                    "bi",
                    if (isFullscreen) {
                        "bi-arrows-angle-contract"
                    } else {
                        "bi-arrows-angle-expand"
                    },
                )
                style {
                    property("pointer-events", "none")
                }
            })
        }
    }
}

@Composable
private fun PlaybackControls(
    areControlsVisible: Boolean,
    player: VjsPlayer,
    mediaLinkId: MediaLinkId,
    mediaItem: MediaItem?,
    episodes: AdjacentEpisodes,
    onPlayEpisode: (UpNext) -> Unit,
    progressScale: Double,
    bufferedPercent: Double,
    onEnterMiniMode: () -> Unit,
    overlayMode: Boolean,
    onChooseTracks: (() -> Unit)?,
) {
    Div({
        classes("d-flex", "justify-content-between", "align-items-center", "w-100", "p-3")
        style {
            if (overlayMode) {
                position(Position.Absolute)
                height(100.px)
                bottom((-100).px)
                backgroundColor(playerControlsColor)
                property("transition", "transform .2s,background .2s")
                if (areControlsVisible) {
                    property("transform", "translateY(-100%)")
                } else {
                    property("transform", "translateY(0)")
                }
            }
        }
    }) {
        Div({
            classes("d-flex", "flex-column", "overflow-hidden")
            style {
                flexBasis(33.percent)
            }
        }) {
            mediaItem?.run {
                LinkedText(
                    url = "/media/${rootMetadataId ?: mediaId}",
                    afterClick = onEnterMiniMode,
                    singleLine = true,
                ) {
                    Text(contentTitle)
                }
            }
            Div({
                classes("d-flex", "justify-content-start", "align-items-center")
                style {
                    gap(10.px)
                }
            }) {
                mediaItem?.apply {
                    if (!subtitle1.isNullOrBlank() && !subtitle2.isNullOrBlank()) {
                        LinkedText(
                            url = "/media/$parentMetadataId",
                            afterClick = onEnterMiniMode,
                            singleLine = true,
                        ) {
                            Text("$subtitle1")
                        }
                        Text(" · ")
                        LinkedText(
                            url = "/media/$mediaId",
                            afterClick = onEnterMiniMode,
                            singleLine = true,
                        ) {
                            Text("$subtitle2")
                        }
                    } else {
                        subtitle1?.also { subtitle ->
                            LinkedText(
                                url = "/media/$mediaId",
                                afterClick = onEnterMiniMode,
                                singleLine = true,
                            ) {
                                Text(subtitle)
                            }
                        }
                        subtitle2?.also { subtitle ->
                            LinkedText(
                                url = "/media/$parentMetadataId",
                                afterClick = onEnterMiniMode,
                                singleLine = true,
                            ) {
                                Text(subtitle)
                            }
                        }
                    }
                }
            }
            val playProgressString = remember(progressScale) {
                if (player.currentTime().isNaN() || player.duration().isNaN()) {
                    return@remember ""
                }
                val currentTime = player.currentTime().seconds
                val duration = player.duration().seconds
                formatProgressAndRuntime(currentTime, duration)
            }
            Div {
                Div { Text(playProgressString) }
            }
        }

        Div({
            classes("d-flex", "justify-content-center", "fs-3")
            style {
                flexBasis(33.percent)
                gap(6.px)
            }
        }) {
            Div({
                style {
                    property("pointer-events", "none")
                    opacity(0)
                }
            }) { I({ classes("bi", "bi-skip-start-fill", "user-select-none") }) }
            EpisodeSkipButton(episodes.previous, isNext = false, onPlayEpisode)

            var isPlaying by remember { mutableStateOf(!player.paused()) }
            Div({
                style {
                    cursor("pointer")
                }
                onClick {
                    if (isPlaying) player.pause() else player.play()
                }
                ref {
                    player.on("play") {
                        isPlaying = true
                    }
                    player.on("pause") {
                        isPlaying = false
                    }
                    onDispose { }
                }
            }) {
                I({
                    classes(
                        "user-select-none",
                        "bi",
                        if (isPlaying) "bi-pause-fill" else "bi-play-fill",
                    )
                    style {
                        property("pointer-events", "none")
                    }
                })
            }

            EpisodeSkipButton(episodes.next, isNext = true, onPlayEpisode)

            Div({
                style {
                    cursor("pointer")
                }
                onClick {
                    playerMediaLinkId.value = null
                }
            }) {
                I({
                    classes("bi", "bi-stop-fill", "user-select-none")
                    style {
                        property("pointer-events", "none")
                    }
                })
            }
        }

        var isPipAvailable by remember { mutableStateOf(false) }
        var isInPipMode by remember { mutableStateOf(false) }
        Div({
            classes("d-flex", "flex-row-reverse", "align-items-center")
            style {
                flexBasis(33.percent)
                fontSize(20.px)
                padding(12.px)
                gap(6.px)
            }
            ref {
                player.on("loadedmetadata") {
                    isPipAvailable = document["pictureInPictureEnabled"] == true
                }
                player.on("enterpictureinpicture") {
                    isInPipMode = true
                }
                player.on("leavepictureinpicture") {
                    isInPipMode = false
                }
                onDispose { }
            }
        }) {
            if (isPipAvailable) {
                Div({
                    style {
                        cursor("pointer")
                    }
                    onClick {
                        if (isInPipMode) {
                            player.exitPictureInPicture()
                        } else {
                            player.requestPictureInPicture()
                        }
                    }
                }) {
                    I({
                        classes(
                            "user-select-none",
                            "bi",
                            if (isInPipMode) "bi-pip-fill" else "bi-pip",
                        )
                        style {
                            property("pointer-events", "none")
                        }
                    })
                }
            }

            if (onChooseTracks != null) {
                Button({
                    classes("btn", "p-0", "border-0", "text-white")
                    title(PLAYER_MENU)
                    attr("aria-label", PLAYER_MENU)
                    style { fontSize(20.px) }
                    onClick { onChooseTracks() }
                }) { I({ classes("bi", "bi-sliders", "user-select-none") }) }
            }

            var muted by remember { mutableStateOf(player.muted()) }
            var volume by remember { mutableStateOf(player.volume()) }
            val volumeScale by derivedStateOf { if (muted) 0f else volume }
            LaunchedEffect(Unit) {
                localStorage
                    .getItem("PLAYER_VOLUME")
                    ?.toFloatOrNull()
                    ?.run(player::volume)
                localStorage
                    .getItem("PLAYER_MUTED")
                    ?.toBoolean()
                    ?.run(player::muted)
            }
            LaunchedEffect(volume, muted) {
                localStorage.setItem("PLAYER_VOLUME", volume.toString())
                localStorage.setItem("PLAYER_MUTED", muted.toString())
            }
            Div({
                style {
                    cursor("pointer")
                    height(50.px)
                    width(2.px)
                    paddingLeft(4.px)
                    paddingRight(4.px)
                }
                onClick { event ->
                    val elementHeight = (event.target as HTMLDivElement).clientHeight
                    val percent = (elementHeight - event.offsetY) / elementHeight
                    player.volume(percent.toFloat())
                    volume = player.volume()
                }
                var isMouseDown by mutableStateOf(false)
                onMouseUp { isMouseDown = false }
                onMouseOut { isMouseDown = false }
                onMouseDown { isMouseDown = true }
                onMouseMove { event ->
                    if (isMouseDown) {
                        val elementHeight = (event.target as HTMLDivElement).clientHeight
                        val percent = (elementHeight - event.offsetY) / elementHeight
                        player.volume(percent.toFloat())
                        volume = player.volume()
                    }
                }
            }) {
                Div({
                    classes("position-absolute")
                    style {
                        height(50.px)
                        backgroundColor(Color.white)
                        width(2.px)
                        property("pointer-events", "none")
                    }
                })
                Div({
                    classes("position-absolute")
                    style {
                        height(50.px)
                        backgroundColor(rgb(199, 8, 28))
                        width(2.px)
                        property("transform", "scaleY($volumeScale)")
                        property("transform-origin", "bottom")
                        property("pointer-events", "none")
                    }
                })
            }

            Div({
                style {
                    cursor("pointer")
                }
                onClick {
                    muted = !player.muted()
                    player.muted(muted)
                }
                ref {
                    player.on("volumechange") {
                        volume = player.volume()
                        muted = player.muted()
                    }
                    onDispose { }
                }
            }) {
                val icon = remember(muted, volume) {
                    when {
                        muted -> "bi-volume-mute-fill"
                        volume == 0f -> "bi-volume-off-fill"
                        volume < 0.5f -> "bi-volume-down-fill"
                        else -> "bi-volume-up-fill"
                    }
                }
                I({
                    classes("bi", icon, "user-select-none", "fs-4")
                    style {
                        property("pointer-events", "none")
                    }
                })
            }
        }

        if (overlayMode) {
            Div({
                classes("position-absolute", "w-100", "h-auto", "top-0", "start-0")
                style {
                    if (!areControlsVisible) {
                        property("transform", "translateY(100%)")
                    }
                }
            }) {
                SeekBar(
                    player = player,
                    mediaLinkId = mediaLinkId,
                    progressScale = progressScale,
                    bufferedPercent = bufferedPercent,
                )
            }
        }
    }
}

@Composable
private fun SeekBar(
    player: VjsPlayer,
    mediaLinkId: MediaLinkId,
    progressScale: Double,
    bufferedPercent: Double,
) {
    val client = LocalAnyStreamClient.current
    var isThumbVisible by remember { mutableStateOf(false) }
    var isMouseDown by remember { mutableStateOf(false) }
    var mouseHoverX by remember { mutableStateOf(0) }
    var mouseHoverProgress by remember { mutableStateOf(ZERO) }
    var popperVirtualElement by remember {
        mutableStateOf(popperFixedPosition(-1000, -1000))
    }
    var bif by remember { mutableStateOf<BifFileReader?>(null) }
    LaunchedEffect(mediaLinkId) {
        bif = client.images
            .getPreviewBif(mediaLinkId)
            ?.run(BifFileReader::open)
    }
    DisposableEffect(mediaLinkId) {
        onDispose {
            bif?.close()
            bif = null
        }
    }
    val previewUrl by remember {
        derivedStateOf {
            val currentBif = bif
            val lastIndex = (currentBif?.header?.imageCount ?: 0) - 1
            if (currentBif == null || lastIndex < 0) {
                ""
            } else {
                val index =
                    (mouseHoverProgress.inWholeSeconds / 5)
                        .coerceIn(0, lastIndex.toLong())
                        .toInt()
                "data:image/webp;base64,${Base64.encode(currentBif.readFrame(index).bytes)}"
            }
        }
    }
    val hasPreview by produceState(false, mediaLinkId) {
        value = try {
            fetch(previewUrl).await().ok
        } catch (_: Throwable) {
            false
        }
    }
    Div({
        classes("w-100")
        style {
            paddingTop(8.px)
            paddingBottom(8.px)
            cursor("pointer")
            property("transform", "translateY(-50%)")
        }
        onClick { event ->
            val percent = event.clientX.toDouble() / (event.target as HTMLDivElement).clientWidth
            player.currentTime(player.duration() * percent.toFloat())
        }

        onMouseUp { isMouseDown = false }
        onMouseDown { isMouseDown = true }
        onMouseEnter {
            isThumbVisible = player.duration() > 0
        }
        onMouseLeave {
            mouseHoverX = 0
            mouseHoverProgress = ZERO
            isThumbVisible = false
            isMouseDown = false
        }
        onMouseMove { event ->
            val percent = event.clientX.toDouble() / (event.target as HTMLDivElement).clientWidth
            val progress = player.duration() * percent
            mouseHoverProgress = if (progress.isNaN()) ZERO else progress.seconds
            mouseHoverX = event.clientX
            isThumbVisible = player.duration() > 0

            if (isMouseDown) {
                player.currentTime(player.duration() * percent.toFloat())
            }
        }
    }) {
        I({
            classes("position-absolute", "bi", "bi-circle-fill", "user-select-none")
            style {
                opacity(if (isThumbVisible) 1 else 0)
                color(Color.white)
                marginLeft((progressScale * 100).percent)
                fontSize(12.px)
                property("z-index", "1")
                property("transform", "translate(-50%, -50%)")
                property("pointer-events", "none")
                property("transition", "opacity 0.15s ease-in-out")
            }
        })
        Div({
            classes("w-100")
            style {
                height(4.px)
                property("transform", "translateY(-50%)")
                backgroundColor(rgba(255, 255, 255, .7))
            }
        }) {
            Div({
                classes("position-absolute", "w-100", "h-100")
                style {
                    backgroundColor(Color("#C7081C"))
                    opacity(.5)
                    property("pointer-events", "none")
                    property("transform", "scaleX($bufferedPercent)")
                    property("transform-origin", "left")
                    property("transition", "transform .1s")
                }
            })
            Div({
                classes("position-absolute", "w-100", "h-100")
                style {
                    backgroundColor(Color("#C7081C"))
                    property("pointer-events", "none")
                    property("transform", "scaleX($progressScale)")
                    property("transform-origin", "left")
                    property("transition", "transform .1s")
                }
            })
        }
        DisposableEffect(Unit) {
            popperVirtualElement = object : PopperVirtualElement {
                override val contextElement: HTMLElement = scopeElement

                override fun getBoundingClientRect(): PopperRect {
                    return unsafeJso {
                        right = mouseHoverX
                        left = mouseHoverX
                        width = 0
                        height = 0
                    }
                }
            }
            onDispose {
                popperVirtualElement = popperFixedPosition(-1000, -1000)
            }
        }
        if (hasPreview) {
            PopperElement(
                popperVirtualElement,
                popperOptions(placement = "top"),
                attrs = {
                    style { property("pointer-events", "none") }
                },
            ) { popper ->
                LaunchedEffect(mouseHoverX) { popper.update() }
                Div({
                    style {
                        property("pointer-events", "none")
                        opacity(if (isThumbVisible) 1 else 0)
                        width(240.px)
                    }
                }) {
                    PreviewImage(previewUrl)
                }
            }
        }
        val timestamp by remember { derivedStateOf { mouseHoverProgress.formatted() } }
        PopperElement(
            popperVirtualElement,
            popperOptions(placement = "top"),
            attrs = {
                style {
                    property("pointer-events", "none")
                    opacity(if (isThumbVisible) 1 else 0)
                }
            },
        ) { popper ->
            LaunchedEffect(mouseHoverX) { popper.update() }
            Div({
                classes("px-2", "py-1", "shadow", "bg-dark-translucent")
                style {
                    property("transform", "translateY(-100%)")
                }
            }) {
                Text(timestamp)
            }
        }
    }
}

@Composable
private fun PreviewImage(src: String) {
    Div({
        classes("position-absolute")
        style {
            property("transform", "translateY(-120%)")
        }
    }) {
        Img(src = src, attrs = {
            style { width(240.px) }
        })
    }
}
